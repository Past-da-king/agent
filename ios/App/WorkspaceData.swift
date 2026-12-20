import SwiftUI
import AgentProtocol

typealias Fields = [String: Any]
struct Entry: Identifiable {
    let raw: Fields
    var id: String { first("id", "ref", "slug", "name", "app", "title", "label") }
    subscript(_ key: String) -> String { raw[key] as? String ?? "" }
    func first(_ names: String...) -> String {
        names.map { self[$0] }.first { !$0.isEmpty } ?? ""
    }
    var title: String { first("label", "title", "name", "appName", "slug", "app", "ref", "id") }
    var subtitle: String { first("line", "description", "why", "notes", "summary", "about", "prompt", "topics", "status", "platform", "body") }
    var chats: [String] { raw["chats"] as? [String] ?? [] }
    var due: Date? { (raw["dueAt"] as? NSNumber).map { Date(timeIntervalSince1970: $0.doubleValue / 1000) } }
    var tint: Color {
        switch self["color"].lowercased() {
        case "green", "mint", "sage", "emerald", "forest": return .green
        case "rose", "pink", "berry", "magenta": return .pink
        case "gold", "orange", "amber", "peach": return .orange
        case "blue", "sky", "ocean": return .blue
        case "red", "coral", "ember": return .red
        case "purple", "plum", "violet": return .purple
        case "teal", "aqua": return .teal
        case "slate", "gray", "graphite": return .gray
        default:
            if self["color"].hasPrefix("#"), let hex = Int(self["color"].dropFirst(), radix: 16) {
                return Color(red: Double(hex >> 16 & 255) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255)
            }
            return .accentColor
        }
    }
}

@MainActor final class WorkspaceData: ObservableObject {
    @Published var pages: [String: [Entry]] = [:]
    @Published var failures: [String: String] = [:]
    @Published var loading = Set<String>()
    @Published var catalogLogos: [String: URL] = [:]
    @Published var user = ""
    @Published var issue: String?
    private var catalogLoaded = false

    subscript(_ key: String) -> [Entry] { pages[key] ?? [] }

    func logoURL(for entry: Entry) -> URL? {
        if let direct = URL(string: entry["logo"]), direct.scheme?.hasPrefix("http") == true { return direct }
        let candidates = [entry["slug"], entry["toolkit"], entry["app"], entry["appName"], entry.title]
        for raw in candidates where !raw.isEmpty {
            let norm = raw.lowercased().replacingOccurrences(of: " ", with: "")
                .replacingOccurrences(of: "-", with: "").replacingOccurrences(of: "_", with: "")
            if let hit = catalogLogos[norm] { return hit }
        }
        return nil
    }

    func receiveHelpers(_ snapshot: Fields?) {
        guard let cards = snapshot?["cards"] as? [Fields] else { return }
        var seen = Set<String>()
        pages["helpers"] = cards.map(Entry.init).filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
        failures["helpers"] = nil
    }

    func load(_ keys: [String], _ model: ChatModel) async {
        for key in keys {
            if Task.isCancelled { return }
            await fetch(key, model)
        }
        if keys.contains("accounts") || keys.contains("profiles") {
            await loadCatalogIfNeeded(model)
        }
    }

    private func loadCatalogIfNeeded(_ model: ChatModel) async {
        guard !catalogLoaded, model.online, !model.fixture else { return }
        catalogLoaded = true
        guard let records = try? await model.request("apps.catalog", []) as? [Fields] else {
            catalogLoaded = false
            return
        }
        var logos = catalogLogos
        for rec in records {
            guard let logo = rec["logo"] as? String, let url = URL(string: logo), url.scheme?.hasPrefix("http") == true else { continue }
            for k in [rec["slug"] as? String, rec["name"] as? String].compactMap({ $0 }) where !k.isEmpty {
                let norm = k.lowercased().replacingOccurrences(of: " ", with: "")
                    .replacingOccurrences(of: "-", with: "").replacingOccurrences(of: "_", with: "")
                logos[norm] = url
            }
        }
        catalogLogos = logos
    }

    func fetch(_ key: String, _ model: ChatModel) async {
        guard loading.insert(key).inserted else { return }
        defer { loading.remove(key) }
        failures[key] = nil
        do {
            #if DEBUG
            if model.fixture {
                pages[key] = (samples[key] ?? []).map(Entry.init)
                if key == "project" { model.updateProjects(samples["project"] ?? []) }
                if key == "helpers" && model.liveHelpers.isEmpty {
                    model.updateHelpers(["seq": 1, "cards": samples["helpers"] ?? []])
                }
                user = ProcessInfo.processInfo.arguments.contains("--build6") ? "Ayanda" : "Alex"
                return
            }
            #endif
            guard model.online else { return }
            let methods = [
                "helpers": "helpers.cards",
                "profiles": "profiles.list",
                "accounts": "apps.status",
                "learned": "apps.learned",
                "devices": "devices.list",
                "browser": "browser.people",
                "settings": "settings.get"
            ]
            let value = try await model.request(methods[key] ?? "data.list", methods[key] == nil ? [key] : [])
            let object = value as? Fields
            if key == "helpers", let object {
                model.updateHelpers(object, fromPush: false)
                receiveHelpers(model.helperSnapshot)
                return
            }
            if key == "settings" {
                user = object?["userName"] as? String ?? ""
                pages[key] = ["agentName", "userName", "provider", "model", "language", "voice"].compactMap { k in
                    guard let text = object?[k] as? String, !text.isEmpty else { return nil }
                    return Entry(raw: ["name": k, "description": text])
                }
                return
            }
            if key == "accounts", let problem = object?["message"] as? String, !problem.isEmpty {
                throw WireError.rejected(problem)
            }
            let field = ["helpers": "cards", "browser": "people"][key] ?? key
            guard let records = value as? [Fields] ?? object?[field] as? [Fields] else { throw WireError.invalidResponse }
            var seen = Set<String>()
            let filtered = records.filter {
                $0["hidden"] as? Bool != true && $0["revoked"] as? Bool != true &&
                !Entry(raw: $0).id.isEmpty && seen.insert(Entry(raw: $0).id).inserted
            }
            pages[key] = filtered.map(Entry.init)
            if key == "project" {
                model.updateProjects(filtered)
            }
        } catch {
            if !Task.isCancelled { failures[key] = error.localizedDescription }
        }
    }

    func stop(_ info: HelperInfo, _ model: ChatModel) async throws {
        guard info.running, model.online else { throw WireError.disconnected }
        #if DEBUG
        if model.fixture {
            let updatedRaw: [Fields] = self["helpers"].map { entry in
                let candidate = HelperInfo(entry.raw, projects: model.liveProjects)
                guard candidate.stopMethod == info.stopMethod && candidate.stopID == info.stopID else { return entry.raw }
                var updated = entry.raw
                updated["state"] = "stopped"
                return updated
            }
            pages["helpers"] = updatedRaw.map(Entry.init)
            model.updateHelpers(["seq": Int.random(in: 20...9999), "cards": updatedRaw], fromPush: false)
            return
        }
        #endif
        let value = model.isServerHelper(info)
            ? try await model.serverRequest(info.stopMethod, [info.stopID])
            : try await model.request(info.stopMethod, [info.stopID])
        if value as? Bool == false { throw WireError.rejected("This run could not be stopped.") }
        await fetch("helpers", model)
    }

    func write(_ key: String, _ patch: Fields, _ model: ChatModel) async throws {
        guard let _ = try await model.request("data.upsert", [key, patch]) as? Fields else { throw WireError.invalidResponse }
        await fetch(key, model)
    }

    #if DEBUG
    private var samples: [String: [Fields]] {
        let today = Date().timeIntervalSince1970 * 1000
        return [
            "task": [
                ["id": "t1", "title": "Review the launch brief", "status": "doing", "dueAt": today, "goalId": "g"],
                ["id": "t2", "title": "Choose the cover image", "status": "todo", "dueAt": today],
                ["id": "t3", "title": "Send the agenda", "status": "done"]
            ],
            "goal": [["id": "g", "title": "Launch the studio", "why": "Publish the first collection this month."]],
            "helpers": [
                ["id": "a", "label": "Venue research", "state": "working", "parentChat": "pc123", "line": "Comparing venue availability"],
                ["id": "b", "label": "Studio planner", "state": "working", "parentChat": "pc123", "steps": [["text": "Checking the speaker schedule"]]],
                ["id": "c", "label": "Travel assistant", "state": "working", "parentChat": "pc456", "line": "Looking for direct flights"]
            ],
            "project": [
                ["id": "p", "name": "Studio launch", "description": "The first collection", "icon": ["glyph": "palette", "color": "violet"], "chats": ["pc123"]],
                ["id": "s", "name": "Summer trip", "description": "Travel plans", "icon": ["glyph": "✈️", "color": "ocean"], "chats": ["pc456"]]
            ],
            "memory": [
                ["id": "m", "title": "Editorial style", "body": "Keep captions short and conversational.", "topics": "Studio", "pinned": true],
                ["id": "a", "title": "Maya Chen", "kind": "person", "body": "Photography and art direction."]
            ],
            "profiles": [
                ["id": "guavas", "name": "Guavas", "color": "teal", "accounts": [["id": "a1"], ["id": "a2"], ["id": "a3"]]],
                ["id": "personal", "name": "Personal", "color": "iris", "accounts": [["id": "a4"], ["id": "a5"]]],
                ["id": "work", "name": "Strat Edge", "color": "blue", "accounts": [["id": "a6"]]]
            ],
            "accounts": [
                ["id": "a1", "label": "Studio Gmail", "appName": "Gmail", "slug": "gmail", "profileId": "guavas", "status": "Active"],
                ["id": "a2", "label": "Team Slack", "appName": "Slack", "slug": "slack", "profileId": "guavas", "status": "Active"],
                ["id": "a3", "label": "Release ClickUp", "appName": "ClickUp", "slug": "clickup", "profileId": "guavas", "status": "Active"],
                ["id": "a4", "label": "YouTube Channel", "appName": "YouTube", "slug": "youtube", "profileId": "personal", "status": "Active"],
                ["id": "a5", "label": "Personal Calendar", "appName": "Google Calendar", "slug": "googlecalendar", "profileId": "personal", "status": "Active"],
                ["id": "a6", "label": "GitHub Repos", "appName": "GitHub", "slug": "github", "profileId": "work", "status": "Active"]
            ],
            "learned": [["name": "Portfolio", "description": "Review new enquiries"]],
            "trigger": [["name": "Morning briefing", "kind": "daily", "spec": "08:00", "prompt": "Summarise the day ahead.", "enabled": true]],
            "devices": [["name": "impetix", "platform": "linux"], ["name": "DESKTOP-MSHPVRG", "platform": "windows"], ["name": "iPhone", "platform": "iOS"]],
            "miniapp": [["name": "Week planner", "description": "Meetings and tasks for the week"]],
            "settings": [["name": "Assistant", "description": "Hina"]],
            "browser": [["name": "Studio"]]
        ]
    }
    #endif
}
