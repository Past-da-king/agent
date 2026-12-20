import Foundation
import AgentProtocol
#if canImport(UIKit)
import UIKit
#endif

/// What the Home Screen and Lock Screen widgets show, written by the app into the App Group and read by the widget
/// extension. Small, Codable, and never touches the network from the widget.
struct HomeSnapshot: Codable, Equatable {
    struct Need: Codable, Equatable, Hashable, Identifiable {
        var id: String
        /// approval or question
        var kind: String
        var title: String
        var detail: String
        var by: String
        /// Approve and Decline may run from the widget. False for anything that sends as him, costs money or deletes.
        var safe: Bool
        var options: [String]
        var at: Date?
    }
    struct Todo: Codable, Equatable, Hashable, Identifiable {
        var id: String
        var title: String
        var due: Date?
        var done: Bool
    }
    struct Meeting: Codable, Equatable, Hashable, Identifiable {
        var id: String
        var title: String
        var start: Date
        var end: Date
        var place: String
        var join: String?
    }
    struct Place: Codable, Equatable, Hashable, Identifiable {
        var id: String
        var name: String
        var lat: Double
        var lon: Double
    }
    struct Fix: Codable, Equatable {
        var lat: Double
        var lon: Double
        var at: Date
    }

    var updated: Date
    var agentName: String = "Hina"
    var online: Bool = false
    var nodeName: String = ""
    var needs: [Need] = []
    var todos: [Todo] = []
    var todosOpen: Int = 0
    var doneToday: Int = 0
    var meetings: [Meeting] = []
    var calendar: Bool = false
    var places: [Place] = []
    var fix: Fix?
    var stayConnected: Bool = false
    var copied: String?
    var copiedAt: Date?
    /// Walking directions he started (agent://walk): Hina Now shows the walk until he arrives or two hours pass.
    var walking: Walking?

    struct Walking: Codable, Equatable {
        var place: Place
        var started: Date
        func active(at date: Date) -> Bool { date.timeIntervalSince(started) < 2 * 3600 && date >= started }
    }

    static let empty = HomeSnapshot(updated: .distantPast)
    var fresh: Bool { updated != .distantPast }
    var nextMeeting: Meeting? { meetings.filter { $0.end > Date() }.min { $0.start < $1.start } }
}

/// Approvals the widget may answer by itself: never one that sends as him, pays, deletes or deploys.
enum NeedSafety {
    static let risky = ["send", "email", "message", "whatsapp", "slack", "post", "publish", "tweet", "reply",
                        "pay ", "payment", "buy", "purchase", "invoice", "charge", "transfer", "refund", "price",
                        "zar", "$", "€", "£", "delete", "remove", "wipe", "drop", "deploy", "release", "promote",
                        "dns", "domain", "secret", "password", "key", "token", "sign ", "signature", "contract"]

    static func safe(kind: String, text: String, recipient: String) -> Bool {
        guard kind == "approval", recipient.trimmingCharacters(in: .whitespaces).isEmpty else { return false }
        let t = " " + text.lowercased() + " "
        if t.range(of: #"\d[\d,. ]*\s?(zar|usd|r|\$|€|£)|(r|\$|€|£)\s?\d"#, options: .regularExpression) != nil { return false }
        return !risky.contains { t.contains($0) }
    }
}

enum HomeStore {
    static let group = "group.com.past9.agent.ios"
    private static var container: URL? { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) }
    private static var url: URL? { container?.appending(path: "home.json") }
    private static var pendingURL: URL? { container?.appending(path: "home-pending.json") }
    private static let lock = NSLock()
    private static let coder: (JSONEncoder, JSONDecoder) = {
        let e = JSONEncoder(), d = JSONDecoder()
        e.dateEncodingStrategy = .millisecondsSince1970
        d.dateDecodingStrategy = .millisecondsSince1970
        return (e, d)
    }()

    static func read() -> HomeSnapshot {
        guard let url, let data = try? Data(contentsOf: url),
              let value = try? coder.1.decode(HomeSnapshot.self, from: data) else { return .empty }
        return value
    }

    @discardableResult
    static func write(_ snapshot: HomeSnapshot) -> Bool {
        guard let url, let data = try? coder.0.encode(snapshot) else { return false }
        return (try? data.write(to: url, options: .atomic)) != nil
    }

    /// Read, change and write in one step, so the app and a widget button never undo each other.
    @discardableResult
    static func update(_ change: (inout HomeSnapshot) -> Void) -> HomeSnapshot {
        lock.lock(); defer { lock.unlock() }
        var snap = read()
        change(&snap)
        write(snap)
        return snap
    }

    /// A widget answer that has not reached the node yet: decide|<row>|approve, answer|<row>|<text>, done|<task>|.
    struct Pending: Codable, Equatable, Hashable {
        var kind: String
        var id: String
        var value: String
    }
    static var pending: [Pending] {
        guard let pendingURL, let data = try? Data(contentsOf: pendingURL) else { return [] }
        return (try? JSONDecoder().decode([Pending].self, from: data)) ?? []
    }
    static func setPending(_ items: [Pending]) {
        guard let pendingURL else { return }
        if items.isEmpty { try? FileManager.default.removeItem(at: pendingURL); return }
        try? JSONEncoder().encode(Array(Set(items))).write(to: pendingURL, options: .atomic)
    }
    static func queue(_ item: Pending) { lock.lock(); setPending(pending.filter { $0 != item } + [item]); lock.unlock() }
    static func settle(_ item: Pending) { lock.lock(); setPending(pending.filter { $0 != item }); lock.unlock() }

    // MARK: Places (his own, kept apart from the snapshot the app rewrites)

    static func savePlace(name: String, lat: Double, lon: Double) {
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, (-90...90).contains(lat), (-180...180).contains(lon) else { return }
        update { snap in
            snap.places.removeAll { $0.name.caseInsensitiveCompare(clean) == .orderedSame }
            snap.places.insert(.init(id: UUID().uuidString, name: clean, lat: lat, lon: lon), at: 0)
            snap.places = Array(snap.places.prefix(12))
        }
    }

    static func recordFix(lat: Double, lon: Double) {
        update { $0.fix = .init(lat: lat, lon: lon, at: Date()) }
    }
}

/// Authenticator codes for the widget. The file is written with complete protection: while the iPhone is locked it
/// cannot be read at all, so no code can reach a locked screen even if a view forgot to hide it.
struct CodeItem: Codable, Equatable, Identifiable {
    struct Window: Codable, Equatable { var code: String; var ends: Date; var period: Int }
    var id: String
    var title: String
    var brand: String
    /// An account whose secret lives on this iPhone: codes are made here for any time.
    var otp: OTPAccount?
    /// A Vault account: the node sent this code and the next one only.
    var windows: [Window]

    func live(at date: Date) -> (code: String, ends: Date, period: Int)? {
        if let otp {
            return (otp.code(at: date), date.addingTimeInterval(otp.remaining(at: date)), otp.period)
        }
        guard let window = windows.sorted(by: { $0.ends < $1.ends }).first(where: { $0.ends > date }) else { return nil }
        return (window.code, window.ends, window.period)
    }
}

enum CodesStore {
    private static var url: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: HomeStore.group)?.appending(path: "codes.json")
    }

    /// nil when the file cannot be read: the iPhone is locked, or there are no codes yet.
    static func read() -> [CodeItem]? {
        guard let url, let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode([CodeItem].self, from: data)
    }

    static func write(_ items: [CodeItem]) {
        guard let url, let data = try? JSONEncoder().encode(items) else { return }
        try? data.write(to: url, options: [.atomic, .completeFileProtection])
    }

    static func clear() {
        guard let url else { return }
        try? FileManager.default.removeItem(at: url)
    }
}

/// The app installs these at launch. Widget buttons run their intents inside the app's process (LiveActivityIntent),
/// so they reach the node at once; anywhere else the answer waits in `HomeStore.pending` for the next sync.
enum SuiteActions {
    @MainActor static var decide: (@MainActor (String, Bool) async -> Bool)?
    @MainActor static var answer: (@MainActor (String, String) async -> Bool)?
    @MainActor static var setStay: (@MainActor (Bool) -> Void)?
    @MainActor static var open: (@MainActor (URL) -> Void)?
}

enum SuiteKind {
    static let talk = "AgentTalkToHina"
    static let agents = "HinaAgents"
    static let needs = "HinaNeedsYou"
    static let today = "HinaToday"
    static let walk = "HinaWalk"
    static let codes = "HinaCodes"
    static let quick = "HinaQuick"
    static let now = "HinaNow"
    static let all = [now, talk, agents, needs, today, walk, codes, quick, "HinaLive", "AgentLauncher"]
}

/// Walking distance and time from where he is to a place, without a network: straight line times a street factor at
/// an ordinary walking pace. The widget says "about"; Walk with Hina gets the real route from the node.
enum WalkEstimate {
    static func metres(from a: HomeSnapshot.Fix, to b: HomeSnapshot.Place) -> Double {
        let r = 6_371_000.0, p1 = a.lat * .pi / 180, p2 = b.lat * .pi / 180
        let dp = (b.lat - a.lat) * .pi / 180, dl = (b.lon - a.lon) * .pi / 180
        let h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h)) * 1.3
    }
    static func minutes(_ metres: Double) -> Int { max(1, Int((metres / 1.35 / 60).rounded())) }
    static func distance(_ metres: Double) -> String {
        metres < 1000 ? "\(Int((metres / 10).rounded()) * 10) m" : String(format: "%.1f km", metres / 1000)
    }
}

/// Hina Now: the one card that matters right now, chosen again on every timeline entry.
/// 1 something waiting for him, 2 a meeting within 30 minutes, 3 a walk he started, 4 helpers working,
/// 5 a task due today, 6 Hina idle with a greeting and the next thing.
enum HinaNow {
    enum Card: Equatable {
        case need(HomeSnapshot.Need)
        case meeting(HomeSnapshot.Meeting)
        case walk(HomeSnapshot.Walking)
        case helpers
        case todo(HomeSnapshot.Todo)
        case idle

        var score: Float {
            switch self {
            case .need: return 100
            case .meeting: return 90
            case .walk: return 80
            case .helpers: return 45
            case .todo: return 30
            case .idle: return 5
            }
        }
        var name: String {
            switch self {
            case .need: return "need"
            case .meeting: return "meeting"
            case .walk: return "walk"
            case .helpers: return "helpers"
            case .todo: return "todo"
            case .idle: return "idle"
            }
        }
    }

    static let meetingLead: TimeInterval = 30 * 60

    static func meetingSoon(_ home: HomeSnapshot, at date: Date) -> HomeSnapshot.Meeting? {
        home.meetings.filter { $0.end > date && $0.start.timeIntervalSince(date) <= meetingLead }.min { $0.start < $1.start }
    }

    static func dueToday(_ home: HomeSnapshot, at date: Date) -> HomeSnapshot.Todo? {
        let end = Calendar.current.startOfDay(for: date).addingTimeInterval(86_400)
        return home.todos.filter { !$0.done && ($0.due.map { $0 < end } ?? false) }.min { ($0.due ?? .distantFuture) < ($1.due ?? .distantFuture) }
    }

    static func pick(home: HomeSnapshot, pulse: PulseSnapshot, at date: Date) -> Card {
        if let need = home.needs.first { return .need(need) }
        if let meeting = meetingSoon(home, at: date) { return .meeting(meeting) }
        if let walk = home.walking, walk.active(at: date) { return .walk(walk) }
        if !pulse.running.isEmpty, date.timeIntervalSince(pulse.updated) < 30 * 60 { return .helpers }
        if let todo = dueToday(home, at: date) { return .todo(todo) }
        return .idle
    }

    /// The moments the card can change by itself: a meeting coming inside its 30 minutes or ending, a walk timing out,
    /// a due time passing, midnight. The timeline puts an entry at each.
    static func switchTimes(home: HomeSnapshot, from date: Date, until end: Date) -> [Date] {
        var times: [Date] = []
        for meeting in home.meetings {
            times.append(meeting.start.addingTimeInterval(-meetingLead))
            times.append(meeting.start)
            times.append(meeting.end)
        }
        if let walk = home.walking { times.append(walk.started.addingTimeInterval(2 * 3600)) }
        times += home.todos.compactMap(\.due)
        times.append(Calendar.current.startOfDay(for: date).addingTimeInterval(86_400))
        return Array(Set(times.filter { $0 > date && $0 < end })).sorted()
    }

    /// What Hina says when nothing needs him: the next thing on his day, if there is one.
    static func nextThing(home: HomeSnapshot, at date: Date) -> String? {
        if let meeting = home.meetings.filter({ $0.start > date }).min(by: { $0.start < $1.start }),
           Calendar.current.isDate(meeting.start, inSameDayAs: date) {
            return "Next: \(meeting.title) at \(meeting.start.formatted(date: .omitted, time: .shortened))"
        }
        if let todo = home.todos.first(where: { !$0.done }) { return "Next: \(todo.title)" }
        return nil
    }
}
