import AgentProtocol
import XCTest

final class LiveLocationTests: XCTestCase {
    func testBoundsMatchAndroid() {
        XCTAssertTrue(LiveLocationRules.bounds(interval: 5, minutes: 15) == (5, 15))
        XCTAssertTrue(LiveLocationRules.bounds(interval: 0, minutes: -1) == (1, 1))
        XCTAssertTrue(LiveLocationRules.bounds(interval: 999, minutes: 999) == (60, 120))
    }

    func testUnknownReadingsBecomeNull() {
        XCTAssertNil(LiveLocationRules.kmh(metersPerSecond: -1))
        XCTAssertEqual(LiveLocationRules.kmh(metersPerSecond: 1.5)!, 5.4, accuracy: 0.0001)
        XCTAssertNil(LiveLocationRules.bearing(course: -1))
        XCTAssertNil(LiveLocationRules.accuracy(horizontal: -1))
    }

    func testEmitOnIntervalOrAfterTenMetres() {
        let t0 = Date(timeIntervalSince1970: 1000)
        XCTAssertTrue(LiveLocationRules.shouldEmit(lastEmit: nil, now: t0, interval: 5, movedMeters: 0))
        XCTAssertFalse(LiveLocationRules.shouldEmit(lastEmit: t0, now: t0.addingTimeInterval(2), interval: 5, movedMeters: 3))
        XCTAssertTrue(LiveLocationRules.shouldEmit(lastEmit: t0, now: t0.addingTimeInterval(2), interval: 5, movedMeters: 12))
        XCTAssertTrue(LiveLocationRules.shouldEmit(lastEmit: t0, now: t0.addingTimeInterval(5), interval: 5, movedMeters: 0))
    }

    func testEventPayloadKeys() {
        let p = LiveLocationRules.eventPayload(eventID: "e1", lat: -29.8, lng: 31.0, accuracy: 6, speedKmh: nil, bearing: 90, timestamp: Date(timeIntervalSince1970: 0))
        XCTAssertEqual(Set(p.keys), ["event_id", "lat", "lng", "accuracy_m", "speed_kmh", "bearing", "timestamp"])
        XCTAssertTrue(p["speed_kmh"] is NSNull)
        XCTAssertEqual(p["timestamp"] as? String, "1970-01-01T00:00:00.000Z")
    }

    func testPhoneLocationResultShape() {
        let now = Date(timeIntervalSince1970: 100)
        let r = LiveLocationRules.phoneLocationResult(lat: -29.8123456789, lng: 31.0, accuracy: 4.6, speedKmh: 3.2, bearing: nil,
            timestamp: Date(timeIntervalSince1970: 70), now: now, source: "fix", suburb: "Umdloti", city: "eThekwini", province: "KwaZulu-Natal", country: "South Africa", address: "1 Beach Rd")
        XCTAssertEqual(r["lat"] as? Double, -29.812346)
        XCTAssertEqual(r["accuracy_m"] as? Int, 5)
        XCTAssertEqual(r["age_s"] as? Int, 30)
        XCTAssertNil(r["note"])
        XCTAssertEqual(r["source"] as? String, "fix")
    }

    func testQueueDropsOldest() {
        var q: [[String: Any]] = []
        for i in 0..<(LiveLocationRules.maxPending + 3) { LiveLocationRules.enqueue(&q, ["i": i]) }
        XCTAssertEqual(q.count, LiveLocationRules.maxPending)
        XCTAssertEqual(q.first?["i"] as? Int, 3)
    }
}
