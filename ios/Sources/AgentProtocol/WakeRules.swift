import Foundation

/// One wake-up as the node sends it (event `wakeups.changed`, RPC `wakeups.list`), with every time moved onto this
/// phone's clock. Same contract as Android `wakeup/WakeModel.kt` and desktop `shared/wakeups.ts`.
public struct WakeItem: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    public var severity: String
    public var title: String
    public var whatToDo: String
    public var link: String
    public var sourceKind: String
    public var state: String
    /// When it rings, on THIS phone's clock.
    public var ringAt: Date
    public var cancelled: Bool
    public var targets: [String]
    public var seen: [String]
    public var firedBy: String

    public init(id: String, severity: String = "urgent", title: String, whatToDo: String = "", link: String = "",
                sourceKind: String = "", state: String = "pending", ringAt: Date, cancelled: Bool = false,
                targets: [String] = [], seen: [String] = [], firedBy: String = "") {
        self.id = id; self.severity = severity; self.title = title; self.whatToDo = whatToDo; self.link = link
        self.sourceKind = sourceKind; self.state = state; self.ringAt = ringAt; self.cancelled = cancelled
        self.targets = targets; self.seen = seen; self.firedBy = firedBy
    }
}

public struct WakeSnapshotData: Codable, Equatable, Sendable {
    public var wakes: [WakeItem]
    public var snoozeMinutes: Int
    public var quietHours: String
    public var from: String

    public init(wakes: [WakeItem] = [], snoozeMinutes: Int = 5, quietHours: String = "", from: String = "") {
        self.wakes = wakes; self.snoozeMinutes = snoozeMinutes; self.quietHours = quietHours; self.from = from
    }

    public static let empty = WakeSnapshotData()

    /// What the node sent, with its clock (`now`, ms): every `ringAt` is shifted by the clock difference.
    public static func fromWire(_ object: [String: Any], phoneNow: Date = Date()) -> WakeSnapshotData {
        let phoneMs = phoneNow.timeIntervalSince1970 * 1000
        let senderNow = number(object["now"]) ?? phoneMs
        let shift = phoneMs - senderNow
        let rows = object["wakes"] as? [[String: Any]] ?? []
        let wakes = rows.compactMap { row -> WakeItem? in
            guard let id = row["id"] as? String, !id.isEmpty else { return nil }
            let ring = (number(row["ringAt"]) ?? senderNow) + shift
            let severity = row["severity"] as? String ?? "urgent"
            return WakeItem(
                id: id,
                severity: ["critical", "urgent", "heads_up"].contains(severity) ? severity : "urgent",
                title: row["title"] as? String ?? "",
                whatToDo: row["whatToDo"] as? String ?? "",
                link: row["link"] as? String ?? "",
                sourceKind: row["sourceKind"] as? String ?? "",
                state: row["state"] as? String ?? "pending",
                ringAt: Date(timeIntervalSince1970: ring / 1000),
                cancelled: row["cancelled"] as? Bool ?? false,
                targets: (row["targets"] as? [Any] ?? []).compactMap { $0 as? String }.filter { !$0.isEmpty },
                seen: ((row["seen"] as? [String: Any])?.keys).map { Array($0).sorted() } ?? [],
                firedBy: row["firedBy"] as? String ?? ""
            )
        }
        let snooze = Int(number(object["snoozeMinutes"]) ?? 5)
        return WakeSnapshotData(wakes: wakes, snoozeMinutes: min(120, max(1, snooze)),
                                quietHours: object["quietHours"] as? String ?? "", from: object["from"] as? String ?? "")
    }

    private static func number(_ value: Any?) -> Double? {
        if let value = value as? Double { return value }
        if let value = value as? Int { return Double(value) }
        if let value = value as? NSNumber { return value.doubleValue }
        return nil
    }
}

/// The ring rules every device applies for itself, so the phone rings correctly even when the link has dropped.
public enum WakeRules {
    public static let deliveryWait: TimeInterval = 30
    public static let escalateAfter: TimeInterval = 60
    /// Fallback notification repeat while unanswered, and how many repeats are booked ahead.
    public static let repeatEvery: TimeInterval = 30
    public static let repeatCount = 20

    /// nil: not ringing here now; true/false: ringing, with or without sound.
    public static func decide(_ wake: WakeItem, selfID: String, now: Date, quiet: Bool) -> Bool? {
        if now < wake.ringAt { return nil }
        let sound = !(wake.severity == "heads_up" && quiet)
        if wake.severity == "critical" { return true }
        let targeted = wake.targets.isEmpty || wake.targets.contains(selfID)
        if targeted { return sound }
        let since = now.timeIntervalSince(wake.ringAt)
        if since >= deliveryWait && wake.targets.contains(where: { !wake.seen.contains($0) }) { return sound }
        if wake.severity == "urgent" && since >= escalateAfter { return true }
        return nil
    }

    /// The moment this phone starts ringing for it if nothing else changes (nil: it never rings here).
    /// This is what gets booked as a real alarm, so it fires with the app closed or the link down.
    public static func ringTime(_ wake: WakeItem, selfID: String) -> Date? {
        if wake.severity == "critical" || wake.targets.isEmpty || wake.targets.contains(selfID) { return wake.ringAt }
        if wake.targets.contains(where: { !wake.seen.contains($0) }) { return wake.ringAt.addingTimeInterval(deliveryWait) }
        if wake.severity == "urgent" { return wake.ringAt.addingTimeInterval(escalateAfter) }
        return nil
    }

    public static func ringing(_ snapshot: WakeSnapshotData, selfID: String, now: Date, answered: Set<String>,
                               minuteOfDay: (Date) -> Int) -> [(wake: WakeItem, sound: Bool)] {
        let quiet = inQuiet(snapshot.quietHours, minute: minuteOfDay(now))
        return snapshot.wakes.filter { !answered.contains($0.id) }
            .compactMap { wake in decide(wake, selfID: selfID, now: now, quiet: quiet).map { (wake: wake, sound: $0) } }
            .sorted { a, b in rank(a.wake.severity) != rank(b.wake.severity) ? rank(a.wake.severity) > rank(b.wake.severity) : a.wake.ringAt < b.wake.ringAt }
    }

    public static func rank(_ severity: String) -> Int {
        switch severity { case "critical": 3; case "urgent": 2; default: 1 }
    }

    public static func label(_ severity: String) -> String {
        switch severity { case "critical": "Critical"; case "heads_up": "Heads-up"; default: "Urgent" }
    }

    /// The app's light tokens (--err, --tert, --ok), as Android uses edge to edge with white text.
    public static func colour(_ severity: String) -> UInt32 {
        switch severity { case "critical": 0xB3261E; case "heads_up": 0x1E6B3A; default: 0x8A5100 }
    }

    /// "22:00-07:00" ('' none); `minute` is the local minute of the day.
    public static func inQuiet(_ spec: String, minute: Int) -> Bool {
        let parts = spec.trimmingCharacters(in: .whitespaces).split(separator: "-")
        guard parts.count == 2, let start = minutes(parts[0]), let end = minutes(parts[1]), start != end else { return false }
        return start < end ? (minute >= start && minute < end) : (minute >= start || minute < end)
    }

    private static func minutes(_ text: Substring) -> Int? {
        let hm = text.split(separator: ":")
        guard hm.count == 2, hm[1].count == 2, let h = Int(hm[0]), let m = Int(hm[1]), (0..<24).contains(h), (0..<60).contains(m) else { return nil }
        return h * 60 + m
    }

    public static func shownTitle(_ wake: WakeItem) -> String {
        wake.cancelled && !wake.title.hasPrefix("Cancelled: ") ? "Cancelled: " + wake.title : wake.title
    }

    /// A stable alarm id for a wake id: the id itself when it is a UUID, else a deterministic one from its bytes.
    public static func alarmID(_ wakeID: String) -> UUID {
        if let uuid = UUID(uuidString: wakeID) { return uuid }
        var a: UInt64 = 0xcbf29ce484222325
        var b: UInt64 = 0x84222325cbf29ce4
        for byte in wakeID.utf8 {
            a = (a ^ UInt64(byte)) &* 0x100000001b3
            b = (b ^ UInt64(byte)) &* 0x100000001b3 &+ 0x9E3779B97F4A7C15
        }
        var bytes = [UInt8](repeating: 0, count: 16)
        for i in 0..<8 { bytes[i] = UInt8((a >> (8 * UInt64(i))) & 0xFF); bytes[8 + i] = UInt8((b >> (8 * UInt64(i))) & 0xFF) }
        bytes[6] = (bytes[6] & 0x0F) | 0x50
        bytes[8] = (bytes[8] & 0x3F) | 0x80
        return UUID(uuid: (bytes[0], bytes[1], bytes[2], bytes[3], bytes[4], bytes[5], bytes[6], bytes[7],
                           bytes[8], bytes[9], bytes[10], bytes[11], bytes[12], bytes[13], bytes[14], bytes[15]))
    }
}
