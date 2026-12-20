import Foundation
import Testing
@testable import AgentProtocol

struct VaultRefTests {
    private let items = [
        VaultMeta(id: "v_aa11", ref: "github-main", name: "GitHub Personal", kind: "login", hasValue: true),
        VaultMeta(id: "v_bb22", ref: "openai-key", name: "OpenAI key", kind: "api_key", hasValue: true)
    ]

    @Test func splitsBracketAndBraceForms() {
        let runs = VaultRef.split("Use [vault:github-main] then {{VAULT:openai-key.key}} ok")
        #expect(runs == [.plain("Use "), .key(VaultRef("github-main")), .plain(" then "), .key(VaultRef("openai-key.key")), .plain(" ok")])
    }

    @Test func backticksAroundATokenAreConsumed() {
        let runs = VaultRef.split("pass: `{{vault:github-main}}`!")
        #expect(runs == [.plain("pass: "), .key(VaultRef("github-main")), .plain("!")])
    }

    @Test func plainTextIsNotAReference() {
        #expect(!VaultRef.contains("the vault: is locked"))
        #expect(VaultRef.contains("[vault:x1]"))
    }

    @Test func findsByRefNameAndField() {
        let ref = VaultRef("github-main.password")
        #expect(ref.field == "password")
        #expect(ref.find(in: items)?.id == "v_aa11")
        #expect(VaultRef("OpenAI key").find(in: items)?.id == "v_bb22")
        #expect(VaultRef("nope").find(in: items) == nil)
    }

    @Test func labelsAndRequestedField() {
        let item = items[0]
        #expect(VaultRef("github-main").label(item) == "GitHub Personal")
        #expect(VaultRef("github-main").requestField(item) == "password")
        #expect(VaultRef("github-main.token").label(item) == "GitHub Personal - token")
        #expect(VaultRef("github-main.token").requestField(item) == "token")
        #expect(VaultRef("openai-key").requestField(items[1]) == "key")
    }

    @Test func noticeNeverLeaksTheReference() {
        #expect(VaultRef.notice("code {{vault:github-main}}") == "Vault item · Open chat to view")
    }
}

struct ChatExtrasTests {
    @Test func longCommandsCollapse() {
        let long = "Ran wsl -d Ubuntu -- bash -lc \"ssh impetix 'cat /etc/hosts && uptime'\""
        #expect(ChatExtras.stepLabel(long) == "Ran a command")
        #expect(ChatExtras.stepLabel("Read " + String(repeating: "x", count: 60)) == "Read a file")
        #expect(ChatExtras.stepLabel("Short step") == "Short step")
    }

    @Test func onlyPlainStepsAreShownInChat() {
        #expect(ChatExtras.isPlainStep(["tool": "web"]))
        #expect(!ChatExtras.isPlainStep(["helper": 4]))
        #expect(!ChatExtras.isPlainStep(["image": "/tmp/a.png"]))
        #expect(!ChatExtras.isPlainStep(["by": "routine"]))
    }

    @Test func callTitleReadsNaturally() {
        #expect(ChatExtras.callTitle(durationMs: 180_000, lines: 1) == "Voice call · 3 min · 1 message")
        #expect(ChatExtras.callTitle(durationMs: 0, lines: 0) == "Voice call")
    }
}
