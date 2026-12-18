import Foundation
import Testing
@testable import AgentProtocol

struct WakeRulesTests {
    let now = Date(timeIntervalSince1970: 1_800_000_000)

    @Test func wireShiftsRingTimeOntoPhoneClockAndReadsSeenKeys() {
        let wire: [String: Any] = [
            "now": 1_000_000.0, "from": "dev_pc", "snoozeMinutes": 7, "quietHours": "22:00-07:00",
            "wakes": [["id": "8732d2c2-a9b8-47fa-85db-57122a6533c1", "severity": "urgent", "title": "Call Vuyisani",
                       "whatToDo": "Call him now", "ringAt": 1_060_000.0, "targets": ["dev_pc"],
                       "seen": ["dev_pc": 1_000_100.0], "link": "", "state": "pending", "firedBy": "main"]],
        ]
        let snap = WakeSnapshotData.fromWire(wire, phoneNow: now)
        #expect(snap.snoozeMinutes == 7)
        #expect(snap.quietHours == "22:00-07:00")
        #expect(snap.wakes.count == 1)
        #expect(abs(snap.wakes[0].ringAt.timeIntervalSince(now) - 60) < 0.001)
        #expect(snap.wakes[0].seen == ["dev_pc"])
    }

    @Test func ringRulesMatchAndroid() {
        let w = WakeItem(id: "a", severity: "urgent", title: "T", ringAt: now, targets: ["pc"])
        #expect(WakeRules.decide(w, selfID: "phone", now: now, quiet: false) == nil)
        #expect(WakeRules.decide(w, selfID: "phone", now: now.addingTimeInterval(31), quiet: false) == true)
        var seen = w; seen.seen = ["pc"]
        #expect(WakeRules.decide(seen, selfID: "phone", now: now.addingTimeInterval(31), quiet: false) == nil)
        #expect(WakeRules.decide(seen, selfID: "phone", now: now.addingTimeInterval(61), quiet: false) == true)
        let heads = WakeItem(id: "b", severity: "heads_up", title: "T", ringAt: now, targets: [])
        #expect(WakeRules.decide(heads, selfID: "phone", now: now, quiet: true) == false)
        #expect(WakeRules.decide(heads, selfID: "phone", now: now, quiet: false) == true)
        let critical = WakeItem(id: "c", severity: "critical", title: "T", ringAt: now, targets: ["pc"])
        #expect(WakeRules.decide(critical, selfID: "phone", now: now, quiet: true) == true)
    }

    @Test func ringTimeBooksTheEscalationMoment() {
        let mine = WakeItem(id: "a", title: "T", ringAt: now, targets: ["phone"])
        #expect(WakeRules.ringTime(mine, selfID: "phone") == now)
        let other = WakeItem(id: "b", title: "T", ringAt: now, targets: ["pc"])
        #expect(WakeRules.ringTime(other, selfID: "phone") == now.addingTimeInterval(30))
        var seenOther = other; seenOther.seen = ["pc"]
        #expect(WakeRules.ringTime(seenOther, selfID: "phone") == now.addingTimeInterval(60))
        var heads = seenOther; heads.severity = "heads_up"
        #expect(WakeRules.ringTime(heads, selfID: "phone") == nil)
    }

    @Test func quietHoursWrapMidnight() {
        #expect(WakeRules.inQuiet("22:00-07:00", minute: 23 * 60))
        #expect(WakeRules.inQuiet("22:00-07:00", minute: 6 * 60 + 59))
        #expect(!WakeRules.inQuiet("22:00-07:00", minute: 7 * 60))
        #expect(WakeRules.inQuiet("13:00-14:00", minute: 13 * 60 + 30))
        #expect(!WakeRules.inQuiet("", minute: 0))
    }

    @Test func alarmIDsAreStable() {
        #expect(WakeRules.alarmID("8732d2c2-a9b8-47fa-85db-57122a6533c1").uuidString.lowercased() == "8732d2c2-a9b8-47fa-85db-57122a6533c1")
        #expect(WakeRules.alarmID("not-a-uuid") == WakeRules.alarmID("not-a-uuid"))
        #expect(WakeRules.alarmID("x") != WakeRules.alarmID("y"))
    }
}
