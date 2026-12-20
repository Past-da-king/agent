import AgentProtocol
import EventKit
import Foundation
import Photos
import UIKit
import WidgetKit

/// Writes home.json, codes.json and look.json for the Hina widget suite, answers widget buttons from the app's process,
/// and sends widget answers that waited (no node at the time) on the next sync. Fed by PulseWriter, which already sees
/// every helpers.cards update, chat row change, task list and Background App Refresh.
@MainActor
final class HomeWriter {
    static let shared = HomeWriter()
    private var needs: [HomeSnapshot.Need]?
    private var lastWritten: HomeSnapshot?
    private let events = EKEventStore()

    /// Once at launch: widget buttons reach the node through these, and the icon and widget look follow Settings.
    static func install() {
        SuiteActions.decide = { id, approve in await HomeWriter.shared.respond("chat.decide", id, approve ? "approve" : "decline") }
        SuiteActions.answer = { id, option in await HomeWriter.shared.respond("chat.answer", id, option) }
        SuiteActions.setStay = { on in
            StayConnected.shared.set(on)
            HomeStore.update { $0.stayConnected = on }
        }
        LookFile.sync()
        AppIconSwitcher.apply()
        HomeStore.update { $0.stayConnected = StayConnected.shared.on }
        // A Stay connected tap that ran outside the app waits here.
        for item in HomeStore.pending where item.kind == "stay" {
            StayConnected.shared.set(item.value == "on")
            HomeStore.settle(item)
        }
    }

    private func respond(_ method: String, _ id: String, _ value: String) async -> Bool {
        guard let node = await BackgroundRefresh.shared.openNode() else { return false }
        defer { node.close() }
        return (try? await node.call(method, [id, value], timeoutSeconds: 8)) != nil
    }

    /// Widget answers that have not reached the node yet.
    func flushPending(_ call: (String, [Any]) async -> Bool) async {
        for item in HomeStore.pending {
            switch item.kind {
            case "decide": if await call("chat.decide", [item.id, item.value]) { HomeStore.settle(item) }
            case "answer": if await call("chat.answer", [item.id, item.value]) { HomeStore.settle(item) }
            default: break
            }
        }
    }

    /// The chat rows changed: the open approvals and questions for him.
    func rowsChanged(_ rows: [ChatRow]) {
        let answered = Set(HomeStore.pending.filter { $0.kind == "decide" || $0.kind == "answer" }.map(\.id))
        needs = rows.filter { ($0.isPendingApproval || $0.isPendingQuestion) && !answered.contains($0.id) }
            .sorted { $0.createdAt > $1.createdAt }
            .map(Self.need)
    }

    static func need(_ row: ChatRow) -> HomeSnapshot.Need {
        let m = row.metadata
        let title = (m["summary"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? firstLine(row.text)
        let details = m["details"] as? String ?? ""
        let recipient = ["recipient", "to"].compactMap { m[$0] as? String }.first ?? ""
        let created = Double(row.createdAt)
        return HomeSnapshot.Need(
            id: row.id, kind: row.kind, title: firstLine(title), detail: firstLine(m["why"] as? String ?? ""),
            by: m["by"] as? String ?? "",
            safe: NeedSafety.safe(kind: row.kind, text: [title, details, row.text].joined(separator: " "), recipient: recipient),
            options: m["options"] as? [String] ?? [],
            at: created > 0 ? Date(timeIntervalSince1970: created > 1e11 ? created / 1000 : created) : nil)
    }

    private static func firstLine(_ text: String) -> String {
        let line = text.split(whereSeparator: \.isNewline).first.map(String.init) ?? text
        let clean = line.replacingOccurrences(of: "**", with: "").trimmingCharacters(in: .whitespaces)
        return clean.count > 140 ? String(clean.prefix(139)) + "…" : clean
    }

    /// Writes the snapshot from what PulseWriter knows, keeping his places, last fix and walk as they are.
    func publish(tasks: [[String: Any]], online: Bool, needCount: Int) {
        let now = Date()
        let done = Set(PulseStore.pending)
        func due(_ row: [String: Any]) -> Date? {
            (row["dueAt"] as? NSNumber).map { Date(timeIntervalSince1970: $0.doubleValue / 1000) }
        }
        func updated(_ row: [String: Any]) -> Date? {
            ["updatedAt", "doneAt", "completedAt"].compactMap { (row[$0] as? NSNumber).map { Date(timeIntervalSince1970: $0.doubleValue / 1000) } }.first
        }
        let mine = tasks.filter { ($0["owner"] as? String ?? "user") != "agent" }
        let open = mine.filter { ($0["status"] as? String ?? "todo") != "done" && !done.contains($0["id"] as? String ?? "") }
            .sorted { (due($0) ?? .distantFuture) < (due($1) ?? .distantFuture) }
        let finished = mine.filter {
            (($0["status"] as? String) == "done" || done.contains($0["id"] as? String ?? ""))
                && (updated($0).map { Calendar.current.isDateInToday($0) } ?? done.contains($0["id"] as? String ?? ""))
        }
        func todo(_ row: [String: Any], _ isDone: Bool) -> HomeSnapshot.Todo? {
            guard let id = row["id"] as? String, let title = row["title"] as? String, !title.isEmpty else { return nil }
            return .init(id: id, title: title, due: due(row), done: isDone)
        }

        var snap = HomeStore.read()
        snap.updated = now
        snap.agentName = UserDefaults.standard.string(forKey: "assistantName") ?? "Hina"
        snap.online = online
        snap.nodeName = LinkStore.load()?.first?.name ?? snap.nodeName
        if let needs { snap.needs = needs } else if needCount == 0 { snap.needs = [] }
        if !tasks.isEmpty {
            snap.todos = Array(open.prefix(6).compactMap { todo($0, false) } + finished.prefix(3).compactMap { todo($0, true) })
            snap.todosOpen = open.count
            snap.doneToday = finished.count
        }
        snap.calendar = EKEventStore.authorizationStatus(for: .event) == .fullAccess
        snap.meetings = snap.calendar ? meetings(from: now) : []
        snap.stayConnected = StayConnected.shared.on
        if let walk = snap.walking, !walk.active(at: now) { snap.walking = nil }

        var compare = snap; compare.updated = lastWritten?.updated ?? snap.updated
        writeCodes()
        guard compare != lastWritten else { return }
        lastWritten = snap
        HomeStore.update { current in
            // Places, the last fix and a copy flag can change from elsewhere while this was built: keep the newest.
            snap.places = current.places
            snap.fix = current.fix
            snap.copied = current.copied
            snap.copiedAt = current.copiedAt
            snap.walking = current.walking.flatMap { $0.active(at: now) ? $0 : nil }
            current = snap
        }
        WidgetCenter.shared.reloadAllTimelines()
    }

    // MARK: Calendar (on this iPhone only)

    func requestCalendar() async -> Bool {
        let ok = (try? await events.requestFullAccessToEvents()) ?? false
        HomeStore.update { $0.calendar = ok; $0.meetings = ok ? self.meetings(from: Date()) : [] }
        WidgetCenter.shared.reloadAllTimelines()
        return ok
    }

    private func meetings(from now: Date) -> [HomeSnapshot.Meeting] {
        let end = Calendar.current.startOfDay(for: now).addingTimeInterval(2 * 86_400)
        let predicate = events.predicateForEvents(withStart: now.addingTimeInterval(-3600), end: end, calendars: nil)
        return events.events(matching: predicate)
            .filter { !$0.isAllDay && $0.endDate > now && $0.status != .canceled }
            .sorted { $0.startDate < $1.startDate }
            .prefix(8)
            .map { event in
                HomeSnapshot.Meeting(id: event.eventIdentifier ?? UUID().uuidString, title: event.title ?? "Meeting",
                                     start: event.startDate, end: event.endDate, place: Self.place(event), join: Self.joinLink(event))
            }
    }

    private static func place(_ event: EKEvent) -> String {
        let text = (event.location ?? "") + " " + (event.notes ?? "") + " " + (event.url?.absoluteString ?? "")
        if text.localizedCaseInsensitiveContains("teams.microsoft") { return "Teams" }
        if text.localizedCaseInsensitiveContains("meet.google") { return "Google Meet" }
        if text.localizedCaseInsensitiveContains("zoom.us") { return "Zoom" }
        return (event.location ?? "").split(whereSeparator: \.isNewline).first.map(String.init) ?? ""
    }

    static func joinLink(_ event: EKEvent) -> String? {
        let hosts = ["teams.microsoft.com", "teams.live.com", "meet.google.com", "zoom.us", "webex.com", "whereby.com"]
        if let url = event.url, hosts.contains(where: { url.host?.contains($0) == true }) { return url.absoluteString }
        let text = (event.location ?? "") + "\n" + (event.notes ?? "")
        guard let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue) else { return nil }
        let links = detector.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap(\.url)
        return links.first { link in hosts.contains { link.host?.contains($0) == true } }?.absoluteString
    }

    // MARK: Codes (never while locked: the file has complete protection)

    func writeCodes() {
        // Locked: the Keychain and the protected file cannot be read or written, so leave the last good file alone.
        guard UIApplication.shared.isProtectedDataAvailable else { return }
        let store = AuthenticatorStore.shared
        if UserDefaults.standard.bool(forKey: AuthenticatorStore.lockKey) {
            // He asked for Face ID before codes show: the widget must not show them either.
            CodesStore.clear()
            return
        }
        let now = Date()
        let items: [CodeItem] = store.entries.prefix(6).compactMap { entry in
            if let otp = entry.local?.otp {
                return CodeItem(id: entry.id, title: entry.title, brand: entry.brand, otp: otp, windows: [])
            }
            guard let vault = entry.vault, !vault.locked, let first = vault.rolling.value(at: now) else { return nil }
            var windows = [CodeItem.Window(code: first.code, ends: first.ends, period: vault.period)]
            if let next = vault.rolling.value(at: first.ends.addingTimeInterval(1)) {
                windows.append(.init(code: next.code, ends: next.ends, period: vault.period))
            }
            return CodeItem(id: entry.id, title: entry.title, brand: entry.brand, otp: nil, windows: windows)
        }
        if items.isEmpty { CodesStore.clear() } else { CodesStore.write(items) }
    }

    // MARK: Places and walks

    /// Saves where he is now under a name, for the Walk home widget.
    func saveHere(named name: String) async -> Bool {
        _ = try? await PhoneLocationService.shared.phoneLocation(maxAge: 60, timeout: 10)
        guard let fix = PhoneLocationService.shared.lastFix else { return false }
        HomeStore.savePlace(name: name, lat: fix.coordinate.latitude, lon: fix.coordinate.longitude)
        WidgetCenter.shared.reloadAllTimelines()
        return true
    }

    func startWalk(placeID: String) -> HomeSnapshot.Place? {
        let snap = HomeStore.read()
        guard let place = snap.places.first(where: { $0.id == placeID }) ?? snap.places.first else { return nil }
        HomeStore.update { $0.walking = .init(place: place, started: Date()) }
        WidgetCenter.shared.reloadTimelines(ofKind: SuiteKind.now)
        return place
    }

    /// His newest photo, ready to attach.
    func lastPhoto() async -> UIImage? {
        let status = await PHPhotoLibrary.requestAuthorization(for: .readWrite)
        guard status == .authorized || status == .limited else { return nil }
        let options = PHFetchOptions()
        options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        options.fetchLimit = 1
        guard let asset = PHAsset.fetchAssets(with: .image, options: options).firstObject else { return nil }
        let request = PHImageRequestOptions()
        request.isNetworkAccessAllowed = true
        request.deliveryMode = .highQualityFormat
        request.isSynchronous = false
        return await withCheckedContinuation { continuation in
            var resumed = false
            PHImageManager.default().requestImage(for: asset, targetSize: CGSize(width: 2048, height: 2048), contentMode: .aspectFit,
                                                  options: request) { image, info in
                let degraded = (info?[PHImageResultIsDegradedKey] as? Bool) ?? false
                guard !degraded, !resumed else { return }
                resumed = true
                continuation.resume(returning: image)
            }
        }
    }
}

/// The Home Screen icon is his mascot in his colour, the same pairs Android uses (Icon_<mascot>_<accent>). The ghost in
/// iris is the primary icon. iOS shows its own one-line notice when an icon changes, so this only runs on a real change.
@MainActor
enum AppIconSwitcher {
    static func apply() {
        guard UIApplication.shared.supportsAlternateIcons else { return }
        let mascot = Look.mascotID
        let accent = Look.store.string(forKey: "accent") ?? "iris"
        let wanted: String? = (mascot == "ghost" && accent == "iris") ? nil : "Icon_\(mascot)_\(accent)"
        if let wanted, !available.contains(wanted) { return }
        guard UIApplication.shared.alternateIconName != wanted else { return }
        UIApplication.shared.setAlternateIconName(wanted) { _ in }
    }

    /// The alternate icon names compiled into this build.
    static var available: Set<String> {
        let icons = Bundle.main.object(forInfoDictionaryKey: "CFBundleIcons") as? [String: Any]
        let alternates = icons?["CFBundleAlternateIcons"] as? [String: Any] ?? [:]
        return Set(alternates.keys)
    }
}
