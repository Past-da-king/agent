import Foundation
import Testing
@testable import AgentProtocol

struct BuildSixteenTests {
    private func row(_ kind: String, _ text: String, _ meta: String) -> ChatRow {
        ChatRow(id: "r", kind: kind, text: text, createdAt: 1, meta: meta)
    }

    @Test func routinePlumbingFolds() {
        #expect(row("notice", "Routine x failed", #"{"routine":"x","state":"failed"}"#).isBackground)
        #expect(row("user", "hello", #"{"via":{"from":"helper"}}"#).isBackground)
        #expect(row("user", "[Helper #4] done", "{}").isBackground)
    }

    @Test func ordinaryRowsStay() {
        #expect(!row("agent", "Done.", "{}").isBackground)
        #expect(!row("user", "hi", #"{"via":{"from":"user"}}"#).isBackground)
        #expect(!row("agent", "Routine list I pulled", #"{"visibility":"foreground"}"#).isBackground)
    }
}
