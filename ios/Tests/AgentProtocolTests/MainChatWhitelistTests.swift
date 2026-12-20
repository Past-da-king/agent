import Foundation
import Testing
@testable import AgentProtocol

struct MainChatWhitelistTests {
    private func row(_ kind: String, _ text: String = "x", _ meta: String = "{}") -> ChatRow {
        ChatRow(id: "r", kind: kind, text: text, createdAt: 1, meta: meta)
    }

    @Test func helperAndCheckInRowsNeverDraw() {
        #expect(!row("helper", "Check helper #2c664fe4 (iOS parity round 2). If stalled or dead", #"{"routine":"rt","state":"done"}"#).showsInMainChat)
        #expect(!row("helper", "Independently handle native iOS visual proof", #"{"state":"working"}"#).showsInMainChat)
        #expect(!row("activity", "Ran /bin/bash -lc gh api", #"{"helper":"23f314f3"}"#).showsInMainChat)
        #expect(!row("activity", "Check", #"{"by":"routine"}"#).showsInMainChat)
        #expect(row("helper").isFoldedBackground)
    }

    @Test func otherAgentsRowsNeverDraw() {
        for from in ["helper", "routine", "desk", "project", "worker", "main", "system"] {
            #expect(!row("user", "report", "{\"via\":{\"from\":\"\(from)\"},\"visibility\":\"background\"}").showsInMainChat)
        }
        #expect(!row("notice", "Worker \"x\" keeps failing", #"{"workers":true}"#).showsInMainChat)
        #expect(!row("user", "x", #"{"chat":"pc123"}"#).showsInMainChat)
        #expect(!row("agent", "QUIET", #"{"visibility":"background"}"#).showsInMainChat)
    }

    @Test func unknownKindsAreHidden() {
        #expect(!row("brand_new_kind").showsInMainChat)
        #expect(!row("").showsInMainChat)
    }

    @Test func hisChatStays() {
        #expect(row("user", "hi").showsInMainChat)
        #expect(row("agent", "Done.", #"{"visibility":"foreground"}"#).showsInMainChat)
        #expect(row("approval", "Store a key", "{}").showsInMainChat)
        #expect(row("media", "The widget").showsInMainChat)
        #expect(row("activity", "delegate", #"{"tool":"delegate"}"#).showsInMainChat)
        #expect(row("notice", "New chat", "{}").showsInMainChat)
    }
}
