import Foundation
import Testing
@testable import AgentProtocol

struct BuildNineTests {
    @Test func liveCallPhaseLabelsMatchSpec() {
        #expect(LiveCallPhase.connecting.statusText(agentName: "Hina") == "Connecting")
        #expect(LiveCallPhase.listening.statusText(agentName: "Hina") == "Listening")
        #expect(LiveCallPhase.speaking.statusText(agentName: "Hina") == "Hina speaking")
        #expect(LiveCallPhase.reconnecting.statusText(agentName: "Hina") == "Reconnecting")
        #expect(LiveCallPhase.ended.statusText(agentName: "Hina") == "Call ended")
    }

    @Test func audioRouteRespectsEarphonesAndUserToggle() {
        // Connected Bluetooth or wired earphones must NEVER be forced to built-in speaker.
        #expect(LiveAudioRoute.shouldForceSpeaker(currentOutputKind: .bluetooth, userForcedSpeaker: nil) == false)
        #expect(LiveAudioRoute.shouldForceSpeaker(currentOutputKind: .wired, userForcedSpeaker: nil) == false)
        // Hands-free without earphones defaults to speaker instead of earpiece.
        #expect(LiveAudioRoute.shouldForceSpeaker(currentOutputKind: .earpiece, userForcedSpeaker: nil) == true)
        #expect(LiveAudioRoute.shouldForceSpeaker(currentOutputKind: .speaker, userForcedSpeaker: nil) == true)
        // Explicit user override works both ways.
        #expect(LiveAudioRoute.shouldForceSpeaker(currentOutputKind: .bluetooth, userForcedSpeaker: true) == true)
        #expect(LiveAudioRoute.shouldForceSpeaker(currentOutputKind: .speaker, userForcedSpeaker: false) == false)
    }

    @Test func liveTokenParsingValidatesGoogleEndpointAndErrors() throws {
        let valid: [String: Any] = [
            "ok": true,
            "url": "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained",
            "token": "auth_tokens/abc123",
            "model": "gemini-4-live",
            "voice": "Kore"
        ]
        let parsed = try LiveTokenResponse.parse(valid)
        #expect(parsed.model == "gemini-4-live")
        #expect(parsed.voice == "Kore")
        #expect(parsed.endpoint.absoluteString.contains("access_token=auth_tokens/abc123"))

        let spoofed: [String: Any] = [
            "ok": true,
            "url": "wss://evil.example/BidiGenerateContentConstrained",
            "token": "auth_tokens/abc123",
            "model": "gemini-4-live"
        ]
        #expect(throws: Error.self) { _ = try LiveTokenResponse.parse(spoofed) }

        let refused: [String: Any] = ["ok": false, "error": "Calls use the Google (Gemini) key on your computer."]
        #expect(throws: Error.self) { _ = try LiveTokenResponse.parse(refused) }
    }

    @Test func liveSetupMatchesAndroidAndNodeContract() {
        let targets: [[String: Any]] = [
            ["kind": "main", "id": "main", "name": "Hina", "running": false, "doing": ""],
            ["kind": "project", "id": "p1", "name": "Agent iPhone", "running": true, "doing": "Building v9",
             "chats": [["id": "c1", "title": "Live call fix", "running": true]]],
            ["kind": "helper", "id": "h1", "name": "CI Watcher", "running": true, "doing": "Watching run"]
        ]
        let envelope = LiveCallWire.setupMessage(
            modelName: "gemini-4-live",
            voice: "Kore",
            agentName: "Hina",
            userName: "Ayanda",
            targets: targets
        )
        let setup = envelope["setup"] as? [String: Any]
        #expect(setup?["model"] as? String == "models/gemini-4-live")
        #expect(setup?["realtimeInputConfig"] != nil)
        #expect(setup?["sessionResumption"] != nil)
        #expect(setup?["contextWindowCompression"] != nil)
        #expect(setup?["inputAudioTranscription"] != nil)
        #expect(setup?["outputAudioTranscription"] != nil)
        let instruction = ((setup?["systemInstruction"] as? [String: Any])?["parts"] as? [[String: Any]])?.first?["text"] as? String ?? ""
        #expect(instruction.contains("Agent iPhone"))
        #expect(instruction.contains("CI Watcher"))

        // 1007 fallback strips resumption and realtimeInputConfig cleanly.
        let fallback = LiveCallWire.setupMessage(
            modelName: "models/gemini-4-live",
            voice: "Kore",
            agentName: "Hina",
            userName: "Ayanda",
            targets: nil,
            includeRealtimeConfig: false,
            includeResumption: false
        )
        let fbSetup = fallback["setup"] as? [String: Any]
        #expect(fbSetup?["model"] as? String == "models/gemini-4-live")
        #expect(fbSetup?["sessionResumption"] == nil)
        #expect(fbSetup?["realtimeInputConfig"] == nil)
    }

    @Test func liveServerFrameParsingHandlesAudioTranscriptsAndCloseReasons() throws {
        let setupFrame = try JSONSerialization.data(withJSONObject: ["setupComplete": [:]])
        let setupEvents = LiveCallWire.parseServerFrame(setupFrame)
        #expect(setupEvents.count == 1)

        let pcm = Data([0x10, 0x00, 0x20, 0x00, 0x30, 0x00])
        let audioFrame = try JSONSerialization.data(withJSONObject: [
            "serverContent": [
                "modelTurn": [
                    "parts": [["inlineData": ["mimeType": "audio/pcm;rate=24000", "data": pcm.base64EncodedString()]]]
                ],
                "outputTranscription": ["text": "Hello Ayanda"],
                "turnComplete": true
            ]
        ])
        let events = LiveCallWire.parseServerFrame(audioFrame)
        guard case .serverContent(let sc)? = events.first else {
            Issue.record("Expected serverContent event")
            return
        }
        #expect(sc.audioChunks.count == 1)
        #expect(sc.audioChunks.first == pcm)
        #expect(sc.outputTranscript == "Hello Ayanda")
        #expect(sc.turnComplete == true)

        #expect(LiveCallWire.describeClose(code: 1007, reason: "Invalid field").contains("1007"))
        #expect(LiveCallWire.describeClose(code: 1007, reason: "Invalid field").contains("Invalid field"))
    }

    @Test func liveAudioFramesAndHandoffMatchWireSpec() {
        let pcm = Data(repeating: 0x01, count: LiveCallWire.inputChunkBytes)
        let frame = LiveCallWire.audioFrame(pcm: pcm)
        let audio = (frame["realtimeInput"] as? [String: Any])?["audio"] as? [String: Any]
        #expect(audio?["mimeType"] as? String == "audio/pcm;rate=16000")
        #expect(audio?["data"] as? String == pcm.base64EncodedString())

        let endFrame = LiveCallWire.audioStreamEndFrame()
        #expect((endFrame["realtimeInput"] as? [String: Any])?["audioStreamEnd"] as? Bool == true)

        let handoff = LiveCallWire.handoffPayload(task: "Check CI", target: "", newChat: false)
        #expect(handoff["target"] as? String == "main")
        #expect(handoff["message"] as? String == "Check CI")
    }

    @Test func optimisticOutgoingMatchesServerEchoAndResumes() {
        let now: Int64 = 1_797_440_000_000
        let fileURL = URL(fileURLWithPath: "/tmp/Hero.png")
        let attachment = OutgoingAttachment(localURL: fileURL, name: "Hero.png", mime: "image/png", size: 4096)
        var msg = OutgoingMessage(
            id: "send-123",
            chat: "main",
            text: "Check this photo",
            attachments: [attachment],
            createdAt: now,
            state: .sending(progress: 0.4)
        )

        // Exact sendId match works even before confirmed flips.
        let bySendID = ChatRow(id: "r1", kind: "user", text: "Check this photo", createdAt: now + 500, meta: #"{"sendId":"send-123"}"#)
        #expect(msg.matchesServerRow(bySendID))

        // Different chat must never match.
        let otherChat = ChatRow(id: "r2", kind: "user", text: "Check this photo", createdAt: now + 500, meta: #"{"chat":"proj-9","sendId":"send-123"}"#)
        #expect(!msg.matchesServerRow(otherChat))

        // Once confirmed, matching by attachment filename deduplicates cleanly.
        msg.confirmed = true
        let byAttachment = ChatRow(id: "r3", kind: "user", text: "Check this photo", createdAt: now + 800,
                                   meta: #"{"attachments":[{"path":"/uploads/Hero.png","name":"Hero.png","mime":"image/png"}]}"#)
        #expect(msg.matchesServerRow(byAttachment))

        // Voice note matches by dictation ID.
        let voiceMsg = OutgoingMessage(
            id: "send-v1",
            chat: "main",
            text: "",
            voiceClipURL: URL(fileURLWithPath: "/tmp/take1.wav"),
            voiceTakeID: "take1",
            createdAt: now
        )
        let voiceRow = ChatRow(id: "r4", kind: "user", text: "Hello", createdAt: now + 900,
                               meta: #"{"dictation":{"id":"take1","pending":true},"voice":{"file":"take-take1.wav"}}"#)
        #expect(voiceMsg.matchesServerRow(voiceRow))
    }

    @Test func markdownBlocksParsesCodeFencesListsTablesAndHeadings() {
        let md = """
        ## Summary

        Check `LiveCall.swift` first:

        - Mic route respects earphones
        - Uploads stay in background

        1. First step
        2. Second step

        > Quote line one
        > Quote line two

        | Item | Status |
        | --- | --- |
        | Live Call | Fixed |
        | Code Blocks | Styled |

        ```swift
        let rate = 16_000
        print("Ready \\(rate)")
        ```
        """
        let blocks = MarkdownBlocks.parse(md)
        #expect(blocks.contains(.heading(level: 2, text: "Summary")))
        #expect(blocks.contains(.paragraph("Check `LiveCall.swift` first:")))
        #expect(blocks.contains(.bulletList(["Mic route respects earphones", "Uploads stay in background"])))
        #expect(blocks.contains(.numberedList([
            MarkdownNumberedItem(number: "1.", text: "First step"),
            MarkdownNumberedItem(number: "2.", text: "Second step")
        ])))
        #expect(blocks.contains(.quote("Quote line one\nQuote line two")))
        #expect(blocks.contains(.table(MarkdownTableData(
            headers: ["Item", "Status"],
            rows: [["Live Call", "Fixed"], ["Code Blocks", "Styled"]]
        ))))
        #expect(blocks.contains(.codeBlock(language: "swift", code: "let rate = 16_000\nprint(\"Ready \\(rate)\")")))

        // Unclosed fence while streaming still parses cleanly.
        let streaming = MarkdownBlocks.parse("```bash\necho hello")
        #expect(streaming == [.codeBlock(language: "bash", code: "echo hello")])
    }
}
