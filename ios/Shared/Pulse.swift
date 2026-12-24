import Foundation
#if canImport(ActivityKit)
import ActivityKit
#endif

/// Compact picture of what Hina and her helpers are doing, written by the app into the App Group and read by the
/// Hina Live widget. Kept small and Codable so the widget never touches the network.
struct PulseSnapshot: Codable, Equatable {
    struct Helper: Codable, Equatable, Hashable, Identifiable {
        var id: String
        var title: String
        var line: String
        var project: String
        var color: String
        var started: Date?
        var waiting: Bool
    }
    struct Move: Codable, Equatable {
        var id: String
        var title: String
        var due: Date?
    }

    var updated: Date
    var online: Bool
    var agentName: String
    var helpers: [Helper]
    var move: Move?
    var movesLeft: Int
    var lastDone: String?
    var doneAt: Date?
    /// Real open approval and question cards waiting on him (the Approvals list), never a helper's own flag.
    var needs: Int? = nil

    static let empty = PulseSnapshot(updated: .distantPast, online: false, agentName: "Hina", helpers: [], move: nil, movesLeft: 0)

    var running: [Helper] { helpers.filter { !$0.waiting } }
    var waiting: [Helper] { helpers.filter(\.waiting) }

    /// Hina's mood, read from the facts: something needs him, helpers are working, a job just landed, or nothing at all.
    enum Mood: String { case alert, busy, happy, sleep }
    func mood(at now: Date = Date()) -> Mood {
        if !waiting.isEmpty || move.map({ ($0.due ?? .distantFuture) < now.addingTimeInterval(3 * 3600) }) == true { return .alert }
        if !running.isEmpty { return .busy }
        if let doneAt, now.timeIntervalSince(doneAt) < 20 * 60 { return .happy }
        return .sleep
    }

    /// The helper that has been running the longest, which is the one worth a timer.
    var longest: Helper? { running.filter { $0.started != nil }.min { ($0.started ?? .now) < ($1.started ?? .now) } ?? running.first }
}

enum PulseStore {
    static let group = "group.com.past9.agent.ios"
    private static var url: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)?.appending(path: "pulse.json")
    }
    private static var pendingURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)?.appending(path: "pulse-pending.json")
    }
    private static let coder: (JSONEncoder, JSONDecoder) = {
        let e = JSONEncoder(), d = JSONDecoder()
        e.dateEncodingStrategy = .millisecondsSince1970
        d.dateDecodingStrategy = .millisecondsSince1970
        return (e, d)
    }()

    static func read() -> PulseSnapshot {
        guard let url, let data = try? Data(contentsOf: url),
              let value = try? coder.1.decode(PulseSnapshot.self, from: data) else { return .empty }
        return value
    }

    @discardableResult
    static func write(_ snapshot: PulseSnapshot) -> Bool {
        guard let url, let data = try? coder.0.encode(snapshot) else { return false }
        return (try? data.write(to: url, options: .atomic)) != nil
    }

    /// Task ids he ticked on the widget that the node has not confirmed yet.
    static var pending: [String] {
        guard let pendingURL, let data = try? Data(contentsOf: pendingURL) else { return [] }
        return (try? JSONDecoder().decode([String].self, from: data)) ?? []
    }

    static func setPending(_ ids: [String]) {
        guard let pendingURL else { return }
        if ids.isEmpty { try? FileManager.default.removeItem(at: pendingURL); return }
        try? JSONEncoder().encode(Array(Set(ids))).write(to: pendingURL, options: .atomic)
    }

    /// Optimistic tick: the widget shows it done at once, and the id waits until the node confirms it.
    static func markDone(_ id: String) {
        var snap = read()
        if snap.move?.id == id {
            snap.lastDone = snap.move?.title
            snap.doneAt = Date()
            snap.move = nil
            snap.movesLeft = max(0, snap.movesLeft - 1)
            write(snap)
        }
        setPending(pending + [id])
    }
}

/// The app installs these at launch. A widget button runs its intent inside the app's process (LiveActivityIntent),
/// so the tick reaches the node straight away; in any other process the tick waits in `PulseStore.pending`.
enum PulseActions {
    @MainActor static var complete: (@MainActor (String) async -> Bool)?
}

#if canImport(ActivityKit)
/// Live Activity for helper work: Hina in the Dynamic Island while helpers run.
struct HelperRunActivity: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var title: String
        var line: String
        var started: Date
        var running: Int
        var waiting: Int
        var color: String
        // Hina in the Dynamic Island, Elastik vocabulary. All optional so an activity stored by an older build still decodes.
        /// PulseSnapshot.Mood raw value: busy, alert, happy (landed). Nil means read it from running and waiting.
        var mood: String? = nil
        /// The second helper running in parallel, drawn as a bud inside the expanded island and as its own activity.
        var otherTitle: String? = nil
        var otherLine: String? = nil
        var otherStarted: Date? = nil
        /// True when this activity is the bud that split off the lead.
        var bud: Bool? = nil
    }
}
#endif
