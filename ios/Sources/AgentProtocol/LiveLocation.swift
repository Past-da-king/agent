import Foundation

/// Rules and wire shapes for the phone's location tools. Same contract as Android
/// (`phone_location`, `location_live_start`, `location_live_stop`, node RPC `device.location_live`).
public enum LiveLocationRules {
    public static let maxPending = 15_000
    public static let defaultMaxAgeSeconds = 120
    public static let defaultTimeoutSeconds = 20

    /// Interval 1 to 60 seconds, duration 1 to 120 minutes.
    public static func bounds(interval: Int, minutes: Int) -> (interval: Int, minutes: Int) {
        (min(max(interval, 1), 60), min(max(minutes, 1), 120))
    }

    /// CoreLocation reports -1 for an unknown speed or course.
    public static func kmh(metersPerSecond: Double) -> Double? { metersPerSecond >= 0 ? metersPerSecond * 3.6 : nil }
    public static func bearing(course: Double) -> Double? { course >= 0 ? course : nil }
    public static func accuracy(horizontal: Double) -> Double? { horizontal >= 0 ? horizontal : nil }

    /// A fix goes out every `interval` seconds, or sooner once the phone has moved 10 metres.
    public static func shouldEmit(lastEmit: Date?, now: Date, interval: Int, movedMeters: Double) -> Bool {
        guard let lastEmit else { return true }
        let elapsed = now.timeIntervalSince(lastEmit)
        return elapsed >= Double(interval) || (movedMeters >= 10 && elapsed >= 1)
    }

    public static func iso(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.string(from: date)
    }

    private static func number(_ value: Double?) -> Any { value.map { $0 as Any } ?? NSNull() }

    /// The pushed event: { event_id, lat, lng, accuracy_m, speed_kmh, bearing, timestamp }.
    public static func eventPayload(eventID: String, lat: Double, lng: Double, accuracy: Double?, speedKmh: Double?, bearing: Double?, timestamp: Date) -> [String: Any] {
        ["event_id": eventID, "lat": lat, "lng": lng, "accuracy_m": number(accuracy),
         "speed_kmh": number(speedKmh), "bearing": number(bearing), "timestamp": iso(timestamp)]
    }

    /// The phone_location answer, the same keys Android returns.
    public static func phoneLocationResult(lat: Double, lng: Double, accuracy: Double?, speedKmh: Double?, bearing: Double?, timestamp: Date,
                                           now: Date, source: String, suburb: String?, city: String?, province: String?, country: String?, address: String?) -> [String: Any] {
        func r6(_ v: Double) -> Double { (v * 1e6).rounded() / 1e6 }
        var out: [String: Any] = [
            "lat": r6(lat), "lng": r6(lng),
            "accuracy_m": accuracy.map { Int($0.rounded()) as Any } ?? NSNull(),
            "speed_kmh": number(speedKmh), "bearing": number(bearing),
            "timestamp": iso(timestamp), "age_s": max(0, Int(now.timeIntervalSince(timestamp))),
            "provider": "corelocation", "source": source,
            "suburb": suburb ?? NSNull(), "city": city ?? NSNull(), "province": province ?? NSNull(),
            "country": country ?? NSNull(), "address": address ?? NSNull(),
            "map": "https://maps.google.com/?q=\(lat),\(lng)"
        ]
        if suburb == nil && city == nil && address == nil { out["note"] = "No place name (the phone's geocoder had no answer); coordinates only." }
        return out
    }

    /// Drop the oldest when the offline queue is full.
    public static func enqueue(_ queue: inout [[String: Any]], _ item: [String: Any]) {
        if queue.count >= maxPending { queue.removeFirst() }
        queue.append(item)
    }
}
