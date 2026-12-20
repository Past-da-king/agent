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
}
