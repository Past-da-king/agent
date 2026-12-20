import Foundation
import Testing
@testable import AgentProtocol

struct ThreadDedupeTests {
    private func row(_ id: String, _ kind: String, _ text: String, _ at: Int64, meta: String? = nil) -> ChatRow {
        ChatRow(id: id, kind: kind, text: text, createdAt: at, meta: meta)
    }

    @Test func sameIDDeliveredTwiceDrawsOnce() {
        let rows = [row("a", "user", "Cool make it", 1), row("a", "user", "Cool make it", 1), row("b", "agent", "Done", 2)]
        #expect(ThreadDedupe.collapse(rows).map(\.id) == ["a", "b"])
    }

    @Test func retriedSendStoredTwiceIsOneMessage() {
        let meta = #"{"sendId":"ABC-1"}"#
        let rows = [row("u1", "user", "Cool make it", 1000, meta: meta), row("u2", "user", "Cool make it", 4000, meta: meta.lowercased())]
        #expect(ThreadDedupe.collapse(rows).count == 1)
    }

    @Test func streamedReplyAndItsFinalCopyAreOneReply() {
        let rows = [row("q", "user", "Cool make it", 1000), row("r1", "agent", "On it.", 2000), row("r2", "agent", "On it.", 3500)]
        #expect(ThreadDedupe.collapse(rows).map(\.id) == ["q", "r1"])
    }

    @Test func realRepeatsStay() {
        // Same words after a new question, or long after, are different replies; two identical short user texts stay.
        let rows = [row("q1", "user", "ok", 1000), row("r1", "agent", "Done", 2000), row("q2", "user", "ok", 3000),
                    row("r2", "agent", "Done", 4000), row("q3", "user", "ok", 4500)]
        #expect(ThreadDedupe.collapse(rows).count == 5)
        let later = [row("r1", "agent", "Done", 1000), row("r2", "agent", "Done", 30_000)]
        #expect(ThreadDedupe.collapse(later).count == 2)
    }
}
