import SwiftUI
import AgentProtocol
import LocalAuthentication
import UserNotifications

struct Wake: Identifiable {
    let id, title, action, severity: String
    let at: Date
    static func parse(_ snapshot: [String: Any], device: String?) -> [Wake] {
        let now = Date()
        let server = snapshot["now"] as? Double ?? now.timeIntervalSince1970 * 1000
        return (snapshot["wakes"] as? [[String: Any]] ?? []).compactMap { row -> Wake? in
            guard let id = row["id"] as? String, let title = row["title"] as? String,
                  let ring = row["ringAt"] as? Double else { return nil }
            let targets = row["targets"] as? [String] ?? []
            let severity = row["severity"] as? String ?? "urgent"
            let targeted = targets.isEmpty || targets.contains(device ?? "") || severity == "critical"
            if !targeted && severity == "heads_up" { return nil }
            return Wake(id: id, title: title, action: row["whatToDo"] as? String ?? "", severity: severity,
                        at: now.addingTimeInterval((ring - server) / 1000 + (targeted ? 0 : 60)))
        }.sorted { $0.at < $1.at }
    }

    static func schedule(_ wakes: [Wake]) async {
        let center = UNUserNotificationCenter.current()
        let old = await center.pendingNotificationRequests().map(\.identifier).filter { $0.hasPrefix("wake.") }
        guard !Task.isCancelled else { return }
        center.removePendingNotificationRequests(withIdentifiers: old)
        for wake in wakes.prefix(60) where wake.at.timeIntervalSinceNow > 1 {
            guard !Task.isCancelled else { return }
            let content = UNMutableNotificationContent()
            content.title = "Agent"
            content.body = "Open Agent to review a wake-up."
            if wake.severity != "heads_up" {
                content.sound = .default
                #if !SIDELOAD
                content.interruptionLevel = .timeSensitive
                #endif
            }
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, wake.at.timeIntervalSinceNow), repeats: false)
            try? await center.add(UNNotificationRequest(identifier: "wake." + wake.id, content: content, trigger: trigger))
        }
    }
}

struct WakeStrip: View {
    @ObservedObject var model: ChatModel
    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            if let wake = model.wakes.first, wake.at <= context.date {
                VStack(alignment: .leading) {
                    Label(wake.title, systemImage: "alarm.fill").font(.headline)
                    Text(wake.action)
                    HStack {
                        Button("I'm on it") { Task { await model.respond(wake, snooze: false) } }
                        Button("Snooze") { Task { await model.respond(wake, snooze: true) } }
                    }.buttonStyle(.bordered).controlSize(.large).disabled(!model.online)
                }.padding().frame(maxWidth: .infinity, alignment: .leading).background(.regularMaterial)
            }
        }
    }
}

struct NodeList: View {
    @ObservedObject var model: ChatModel
    let method: String
    @State private var names: [String] = []
    @State private var problem: String?
    @State private var loaded = false
    var body: some View {
        List {
            if let problem { Text(problem) }
            else if !loaded { ProgressView() }
            else if names.isEmpty { Text("No entries") }
            ForEach(names.indices, id: \.self) { i in Text(names[i]) }
        }.task {
            do {
                let value = try await model.request(method, [])
                let entries = value as? [[String: Any]] ?? (value as? [String: Any])?["devices"] as? [[String: Any]]
                guard let entries else { throw WireError.invalidResponse }
                names = entries.compactMap { $0["name"] as? String }
                loaded = true
            } catch { problem = error.localizedDescription }
        }
    }
}

struct VaultPicker: View {
    @ObservedObject var model: ChatModel
    @Environment(\.dismiss) var dismiss
    @State private var items: [[String: String]] = []
    @State private var problem: String?
    @State private var unlocked = false
    @Environment(\.scenePhase) var phase
    var body: some View {
        List {
            if let problem { Text(problem) }
            if !unlocked && problem == nil { Label("Unlock with Face ID",systemImage:"faceid") }
            if unlocked && items.isEmpty { Text("No items in the Vault") }
            ForEach(items.indices, id: \.self) { i in
                Button(items[i]["name"] ?? "Vault item", systemImage: "key") {
                    model.vaultRef = items[i]["ref"]
                    dismiss()
                }
            }
        }.navigationTitle("Vault")
        .onChange(of: phase) { _, value in if value == .background { items = []; dismiss() } }
        .task {
            do {
                let auth = LAContext()
                guard try await auth.evaluatePolicy(.deviceOwnerAuthenticationWithBiometrics,
                    localizedReason: "Choose a Vault reference for this message") else { return }
                guard let rows = try await model.request("vault.list", []) as? [[String: Any]] else { throw WireError.invalidResponse }
                items = rows.compactMap { row -> [String: String]? in
                    guard let ref = row["ref"] as? String, let name = row["name"] as? String else { return nil }
                    return ["ref": ref, "name": name]
                }
                unlocked = true
            } catch { problem = error.localizedDescription }
        }
    }
}
