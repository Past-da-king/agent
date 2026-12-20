import Foundation
import Testing
@testable import AgentProtocol

struct HelperLineTests {
    @Test func rawStepsAreNeverShown() {
        let now = Date(timeIntervalSince1970: 10_000)
        let started = now.addingTimeInterval(-12 * 60)
        #expect(HelperLine.line(latest: "Ran sleep 55; gh run view 50666...", waiting: false, started: started, now: now) == "Working, 12 min")
        #expect(HelperLine.line(latest: "Ran /bin/bash -lc gh api", waiting: false, started: started, now: now) == "Working, 12 min")
        #expect(HelperLine.line(latest: "", waiting: false, started: nil, now: now) == "Working")
    }

    @Test func plainNotesAndWaitingShow() {
        #expect(HelperLine.line(latest: "Fixing the chat filter", waiting: false, started: nil) == "Fixing the chat filter")
        #expect(HelperLine.line(latest: "Ran ls", waiting: true, started: nil) == "Waiting for you")
        #expect(HelperLine.title("iOS: hide helper cards in chat") == "iOS: hide helper cards in chat")
        #expect(HelperLine.title("Ran cd ~/x && ls") == "Helper")
        #expect(HelperLine.title("   ") == "Helper")
        #expect(HelperLine.title(String(repeating: "a", count: 80)).count == 38)
    }

    @Test func elapsedReadsLikePeopleTalk() {
        let now = Date(timeIntervalSince1970: 100_000)
        #expect(HelperLine.elapsed(since: now.addingTimeInterval(-12 * 60), now: now) == "12 min")
        #expect(HelperLine.elapsed(since: now.addingTimeInterval(-72 * 60), now: now) == "1 h 12 min")
        #expect(HelperLine.elapsed(since: now.addingTimeInterval(-7 * 3600 - 30 * 60), now: now) == "7 h 30 min")
        #expect(HelperLine.line(latest: "", waiting: false, started: now.addingTimeInterval(-72 * 60), now: now) == "Working, 1 h 12 min")
    }

    @Test func rawStepsBecomePlainLabels() {
        #expect(HelperLine.plain("Ran gh run view 50666 --log") == "Checked GitHub")
        #expect(HelperLine.plain("Ran sleep 55; ls /tmp") == "Waited")
        #expect(HelperLine.plain("Read /home/impetix/x.swift") == "Read a file")
        #expect(HelperLine.plain("Checking the release notes") == "Checking the release notes")
    }

    /// 18.78 bug: a project chat that finished hours ago showed in the Dynamic Island with a 7:30:24 timer and "Waiting for you".
    @Test func finishedProjectChatIsIdleNotWorkingOrWaiting() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let ms = { (secondsAgo: Double) in NSNumber(value: (now.timeIntervalSince1970 - secondsAgo) * 1000) }
        let stale: [String: Any] = ["id": "pa-1", "kind": "project-chat", "projectChat": "c1", "state": "working",
                                    "startedAt": ms(7.5 * 3600), "activityAt": ms(3 * 3600), "waiting": true,
                                    "done": "Hina Agent build 18.55 is ready", "steps": [["text": "Build ready", "at": ms(3 * 3600)]] as [[String: Any]]]
        let info = HelperInfo(stale, projects: [], now: now)
        #expect(!info.running)
        #expect(!info.waiting)
        #expect(info.idle)
        #expect(info.status == "Done")

        let busy: [String: Any] = ["id": "pa-2", "kind": "project-chat", "projectChat": "c2", "state": "working",
                                   "startedAt": ms(7.5 * 3600), "activityAt": ms(30),
                                   "steps": [["text": "old", "at": ms(5 * 3600)], ["text": "a", "at": ms(20 * 60)], ["text": "b", "at": ms(12 * 60)], ["text": "c", "at": ms(30)]] as [[String: Any]]]
        let live = HelperInfo(busy, projects: [], now: now)
        #expect(live.running)
        #expect(live.status == "Working")
        // This run began 20 minutes ago, not when the chat was made.
        #expect(abs((live.since ?? .distantPast).timeIntervalSince(now.addingTimeInterval(-20 * 60))) < 1)
    }
}
