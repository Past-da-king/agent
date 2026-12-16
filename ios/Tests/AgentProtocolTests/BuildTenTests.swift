import Foundation
import Testing
@testable import AgentProtocol

struct BuildTenTests {
    @Test func backgroundDeltaExtractsOnlyNewRepliesApprovalsAndQuestions() {
        let rows: [ChatRow] = [
            ChatRow(id: "old-agent", kind: "agent", text: "Old reply", createdAt: 1000),
            ChatRow(id: "new-user", kind: "user", text: "My own message", createdAt: 2000),
            ChatRow(id: "already-notified", kind: "agent", text: "Already alerted", createdAt: 2100),
            ChatRow(id: "bg-hidden", kind: "agent", text: "Hidden worker chatter", createdAt: 2200,
                    meta: #"{"visibility":"background"}"#),
            ChatRow(id: "new-reply", kind: "agent", text: """
            **Build 10** is ready!

            ```openui-lang
            root = Card([])
            ```
            """, createdAt: 2300),
            ChatRow(id: "new-approval", kind: "approval", text: "Send the invoice to Shey?", createdAt: 2400),
            ChatRow(id: "closed-approval", kind: "approval", text: "Old approval", createdAt: 2500,
                    meta: #"{"decision":"approve"}"#),
            ChatRow(id: "new-question", kind: "question", text: "Which server should I use?", createdAt: 2600),
            ChatRow(id: "new-voice", kind: "voice_note", text: "", createdAt: 2700, meta: #"{"file":"reply.wav"}"#)
        ]

        let alerts = BackgroundDelta.extract(
            rows: rows,
            lastSeenAt: 1500,
            notifiedIDs: ["already-notified"],
            agentName: "Hina"
        )

        #expect(alerts.map(\.id) == ["new-reply", "new-approval", "new-question", "new-voice"])
        #expect(alerts[0].kind == "reply")
        #expect(alerts[0].title == "Hina")
        #expect(alerts[0].body == "Build 10 is ready!")
        #expect(!alerts[0].body.contains("openui-lang"))
        #expect(alerts[1].kind == "approval")
        #expect(alerts[1].title == "Approval needed")
        #expect(alerts[2].kind == "question")
        #expect(alerts[2].title == "Hina has a question")
        #expect(alerts[3].kind == "reply")
        #expect(alerts[3].body == "Sent a voice note.")
    }

    @Test func pushCapabilityGateDisablesAPNsOnSideloadAndEnablesOnPaidBuild() {
        #expect(PushCapabilityGate.isEnabled(isSideloadBuild: true, infoPlistAPNsEnabled: false) == false)
        #expect(PushCapabilityGate.isEnabled(isSideloadBuild: true, infoPlistAPNsEnabled: true) == false)
        #expect(PushCapabilityGate.isEnabled(isSideloadBuild: false, infoPlistAPNsEnabled: false) == false)
        #expect(PushCapabilityGate.isEnabled(isSideloadBuild: false, infoPlistAPNsEnabled: true) == true)
    }
}
