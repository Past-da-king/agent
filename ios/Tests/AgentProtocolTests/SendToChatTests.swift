import XCTest
@testable import AgentProtocol

final class SendToChatTests: XCTestCase {
    private func row(_ id: String, _ kind: String = "user", _ text: String = "Fix the header", at: Int64 = 1, meta: String? = nil) -> ChatRow {
        ChatRow(id: id, kind: kind, text: text, createdAt: at, meta: meta)
    }
    private let projects: [[String: Any]] = [
        ["id": "p", "name": "Studio", "chats": ["pcstudio1", "pcstudio2"], "railAt": 5],
        ["id": "r", "name": "RANDOM", "chats": ["pcrandom1"], "ai": ["main": ["account": "a", "model": "deepseek-v4.1-flash"]]],
        ["id": "h", "name": "Hidden one", "chats": ["pchidden1"], "hidden": true],
        ["id": "earlier-chats", "name": "Earlier chats", "chats": ["pcold1"]],
        ["id": "n", "name": "Brand new", "chats": [String]()]
    ]

    func testOnlyHisOwnWordsCanBeSent() {
        XCTAssertTrue(SendToChat.isOwn(row("a")))
        XCTAssertTrue(SendToChat.isOwn(row("a", meta: #"{"own":true}"#)))
        XCTAssertFalse(SendToChat.isOwn(row("a", "agent")))
        for from in ["main", "project", "helper", "routine", "desk", "worker", "system", "call"] {
            XCTAssertFalse(SendToChat.isOwn(row("a", meta: #"{"via":{"from":"\#(from)","name":"X"}}"#)), from)
        }
        XCTAssertFalse(SendToChat.isOwn(row("a", meta: #"{"live":{"spoken":"x","session":"s"}}"#)))
        XCTAssertFalse(SendToChat.isOwn(row("a", "user", "[Helper #12 \"Venue\"] done")))
        XCTAssertFalse(SendToChat.isOwn(row("a", meta: #"{"visibility":"background"}"#)))
    }

    func testPayloadIsWordForWordWithEveryFile() throws {
        let words = "  Fix\n\nthe *header*  {{vault:key}} "
        let sent = try XCTUnwrap(SendToChat.payload(row("a", "user", words,
            meta: #"{"attachments":[{"path":"/f/a.pdf","name":"a.pdf","mime":"application/pdf","size":12}]}"#)))
        XCTAssertEqual(sent.text, words)
        XCTAssertEqual(sent.files.count, 1)
        XCTAssertEqual(sent.files[0]["path"] as? String, "/f/a.pdf")
        XCTAssertEqual(sent.files[0]["size"] as? Int, 12)
    }

    func testVoiceMessageTakesItsTranscriptAndItsRecording() throws {
        let sent = try XCTUnwrap(SendToChat.payload(row("a", "user", "Book the hall",
            meta: #"{"voice":{"file":"take-t1.wav"},"dictation":{"id":"t1","pending":false,"final":true},"attachments":[{"path":"/takes/t1.wav","name":"t1.wav","mime":"audio/wav","size":900,"durationMs":4200}]}"#)))
        XCTAssertEqual(sent.text, "Book the hall")
        XCTAssertEqual(sent.files.count, 1)
        XCTAssertEqual(sent.files[0]["durationMs"] as? Int, 4200)
    }

    func testVoiceMessageStillBeingWrittenDownWaits() {
        let pending = row("a", "user", "Listen to this voice note.", meta: #"{"dictation":{"id":"t1","pending":true}}"#)
        XCTAssertNil(SendToChat.payload(pending))
        XCTAssertTrue(SendToChat.isWritingDown(pending))
        XCTAssertNil(SendToChat.payload(row("a", "user", "  ")))
    }

    func testFailedTranscriptNeedsItsRecordingButTypedWordsAreNeverDoubted() {
        XCTAssertNil(SendToChat.payload(row("a", "user", "[voice note, not transcribed]", meta: #"{"dictation":{"id":"t1","pending":false,"failed":true}}"#)))
        XCTAssertNotNil(SendToChat.payload(row("a", "user", "[voice note, not transcribed]",
            meta: #"{"dictation":{"id":"t1"},"attachments":[{"path":"/takes/t1.wav","name":"t1.wav","mime":"audio/wav"}]}"#)))
        XCTAssertNotNil(SendToChat.payload(row("a", "user", "We hit the rate limit again, look into it")))
    }

    func testListPutsTheLastUsedFirstAndLeavesOutWhatHeCannotSee() {
        let list = SendToChat.targets(projects, main: "Hina", source: "main", recent: ["r"])
        XCTAssertEqual(list.map(\.project), ["r", "p", "n"])
        XCTAssertEqual(list[0].chat, "pcrandom1")
        XCTAssertEqual(list[1].chat, "pcstudio2")
        XCTAssertTrue(list[2].isNew)
        XCTAssertTrue(list[2].chat.hasPrefix("pc"))
        let back = SendToChat.targets(projects, main: "Hina", source: "pcrandom1", recent: ["r", ""])
        XCTAssertEqual(back.map(\.project), ["", "p", "n"])
        XCTAssertEqual(back[0].chat, "main")
        XCTAssertEqual(back[0].name, "Hina")
    }

    func testOtherChatsOfTheSameProjectStayReachable() {
        let list = SendToChat.targets(projects, main: "Hina", source: "pcstudio1", recent: [])
        let studio = list.first { $0.project == "p" }
        XCTAssertEqual(studio?.chat, "pcstudio2")
        XCTAssertEqual(studio?.others, [])
        let fromMain = SendToChat.targets(projects, main: "Hina", source: "main", recent: []).first { $0.project == "p" }
        XCTAssertEqual(fromMain?.others, ["pcstudio1"])
    }

    func testDirectItemFollowsTheLastUseOrHisPick() {
        XCTAssertEqual(SendToChat.direct(projects, main: "Hina", source: "main", recent: ["r"], pick: "")?.name, "RANDOM")
        XCTAssertEqual(SendToChat.direct(projects, main: "Hina", source: "main", recent: ["r"], pick: "p")?.name, "Studio")
        XCTAssertNil(SendToChat.direct(projects, main: "Hina", source: "main", recent: [], pick: ""))
        // Hidden, deleted, or the chat he is in: the next one he used, never a dead button.
        XCTAssertEqual(SendToChat.direct(projects, main: "Hina", source: "main", recent: ["h", "gone", "r"], pick: "gone")?.name, "RANDOM")
        XCTAssertEqual(SendToChat.direct(projects, main: "Hina", source: "pcrandom1", recent: ["r", "p"], pick: "")?.name, "Studio")
    }

    func testChipSitsUnderTheNewestMessageOnceTheReplyIsIn() {
        let asked = row("u1", at: 1)
        XCTAssertNil(SendToChat.chipRow([asked], working: false))
        XCTAssertNil(SendToChat.chipRow([asked, row("s", "activity", at: 2)], working: false))
        XCTAssertEqual(SendToChat.chipRow([asked, row("g", "agent", "Anything at all", at: 2)], working: false), "u1")
        XCTAssertEqual(SendToChat.chipRow([asked, row("g", "voice_note", "", at: 2)], working: false), "u1")
        XCTAssertNil(SendToChat.chipRow([asked, row("g", "agent", at: 2)], working: true))
        XCTAssertNil(SendToChat.chipRow([asked, row("g", "agent", at: 2), row("u2", at: 3)], working: false))
        let background = row("b", meta: #"{"via":{"from":"helper","name":"H"}}"#)
        XCTAssertEqual(SendToChat.chipRow([asked, row("g", "agent", at: 2), background], working: false), "u1")
    }

    func testDoubleTapSendsOnce() {
        let one = SentCopy(id: "s1", source: "u1", chat: "pcrandom1", project: "r", name: "RANDOM", at: 1_000, state: .waiting)
        XCTAssertFalse(SendToChat.maySend([one], source: "u1", chat: "pcrandom1", now: 900_000))
        var sent = one; sent.state = .sent
        XCTAssertFalse(SendToChat.maySend([sent], source: "u1", chat: "pcrandom1", now: 2_000))
        XCTAssertTrue(SendToChat.maySend([sent], source: "u1", chat: "pcrandom1", now: 60_000))
        XCTAssertTrue(SendToChat.maySend([one], source: "u1", chat: "pcstudio1", now: 1_100))
        XCTAssertTrue(SendToChat.maySend([one], source: "u2", chat: "pcrandom1", now: 1_100))
    }

    func testOneNameForAMessageBeforeAndAfterItsEcho() {
        XCTAssertEqual(SendToChat.key("send-abc"), "abc")
        XCTAssertEqual(SendToChat.key("abc"), "abc")
        XCTAssertEqual(SendToChat.key("a2f0-row"), "a2f0-row")
    }

    func testCopiesSurviveARelaunchAndStayBounded() throws {
        let many = (0..<500).map { SentCopy(id: "s\($0)", source: "u\($0)", chat: "c", project: "p", name: "N", at: Int64($0), state: .sent) }
        let back = SendToChat.load(SendToChat.save(many))
        XCTAssertEqual(back.count, SendToChat.kept)
        XCTAssertEqual(back.last?.id, "s499")
        XCTAssertEqual(SendToChat.load(nil), [])
        XCTAssertEqual(SendToChat.load(Data("junk".utf8)), [])
    }

    func testWhereTheChatStandsWhenItIsTimeToSend() {
        XCTAssertEqual(SendToChat.place("main", project: "", in: projects), .ready)
        XCTAssertEqual(SendToChat.place("pcrandom1", project: "r", in: projects), .ready)
        XCTAssertEqual(SendToChat.place("pchidden1", project: "h", in: projects), .ready)
        XCTAssertEqual(SendToChat.place("pcgone1", project: "gone", in: projects), .gone)
        XCTAssertEqual(SendToChat.place("pcremoved", project: "p", in: projects), .gone)
        XCTAssertEqual(SendToChat.place("pcfresh", project: "n", in: projects), .create)
    }

    func testTwoMessagesToAProjectWithoutChatsShareItsFirstOne() {
        let picked = SendTarget(project: "n", chat: "pcsecond", name: "New", isNew: true)
        let first = SentCopy(id: "s1", source: "u1", chat: "pcfirst", project: "n", name: "New", at: 1000, state: .waiting)
        XCTAssertEqual(SendToChat.settled(picked, copies: [first], now: 9_000_000).chat, "pcfirst")
        var done = first
        done.state = .sent
        XCTAssertEqual(SendToChat.settled(picked, copies: [done], now: 2000).chat, "pcfirst")
        // Long after it went, a project shown without chats has lost that one: it starts a new one.
        XCTAssertEqual(SendToChat.settled(picked, copies: [done], now: 9_000_000).chat, "pcsecond")
        XCTAssertEqual(SendToChat.settled(picked, copies: [], now: 0).chat, "pcsecond")
        let known = SendTarget(project: "n", chat: "pcthird", name: "New")
        XCTAssertEqual(SendToChat.settled(known, copies: [first], now: 0).chat, "pcthird")
    }

    func testModelNameReadsPlainly() {
        XCTAssertEqual(SendToChat.modelName("deepseek-v4.1-flash"), "DeepSeek V4.1 Flash")
        XCTAssertEqual(SendToChat.modelName("claude-opus-5-6"), "Claude Opus 5.6")
        XCTAssertEqual(SendToChat.modelName("gpt-6.1-terra"), "GPT 6.1 Terra")
        XCTAssertEqual(SendToChat.modelName("vendor/some-model:free"), "Some Model")
        XCTAssertEqual(SendToChat.modelName(""), "")
    }

    func testCopyIDIsMarkedAndTheComputerTakesIt() {
        let id = SendToChat.newCopyID()
        XCTAssertNotNil(id.range(of: "^copy-[0-9a-f-]{36}$", options: .regularExpression))
        XCTAssertNotEqual(id, SendToChat.newCopyID())
        // The row it becomes is still his own message, and sending that one on works like any other.
        XCTAssertEqual(SendToChat.key("send-" + id), id)
        let back = OutgoingQueue.decode(OutgoingQueue.encode([OutgoingMessage(id: id, chat: "pcrandom1", text: "Fix it", copyOf: "u1", copyProject: "r")]), clipDirectory: URL(fileURLWithPath: "/tmp"))
        XCTAssertEqual(back.first?.id, id, "a relaunch repeats the same id, so it lands once")
    }

    func testQueuedCopyKeepsItsChatAcrossARelaunch() {
        let item = OutgoingMessage(id: "s1", chat: "pcrandom1", text: "Fix it", copyOf: "u1", copyProject: "r")
        let back = OutgoingQueue.decode(OutgoingQueue.encode([item]), clipDirectory: URL(fileURLWithPath: "/tmp"))
        XCTAssertEqual(back.first?.chat, "pcrandom1")
        XCTAssertEqual(back.first?.copyOf, "u1")
        XCTAssertEqual(back.first?.copyProject, "r")
        // A queue written by an older build has no chat: it was always the main one.
        let old = OutgoingQueue.decode([["id": "x", "text": "hi"]], clipDirectory: URL(fileURLWithPath: "/tmp"))
        XCTAssertEqual(old.first?.chat, "main")
        XCTAssertNil(old.first?.copyOf)
    }

    func testFileKnownOnlyByItsPathStaysInTheQueue() {
        let gone = URL(fileURLWithPath: "/tmp/none/a.pdf")
        let item = OutgoingMessage(id: "s1", chat: "pcrandom1", text: "", attachments: [
            OutgoingAttachment(localURL: gone, name: "a.pdf", mime: "application/pdf", size: 1, uploadedDescriptor: ["path": "/f/a.pdf", "name": "a.pdf", "mime": "application/pdf"])
        ], copyOf: "u1", copyProject: "r")
        let back = OutgoingQueue.decode(OutgoingQueue.encode([item]), clipDirectory: gone, attachmentDirectory: URL(fileURLWithPath: "/tmp/none"), fileExists: { _ in false })
        XCTAssertEqual(back.first?.attachments.first?.uploadedDescriptor?["path"] as? String, "/f/a.pdf")
    }

    func testAnEchoSettlesTheCopyEvenWhenTheAnswerToTheSendIsLost() {
        // The computer keeps a message under `send-<id>` and writes no send id into the row.
        let mine = OutgoingMessage(id: "copy-1", text: "ok", createdAt: 10_000, state: .failed("Offline"), copyOf: "u1")
        XCTAssertTrue(mine.matchesServerRow(row("send-copy-1", "user", "ok", at: 10_500)))
        let copy = SentCopy(id: "copy-1", source: "u1", chat: "main", project: "", name: "Hina", at: 1, state: .waiting)
        let other = SentCopy(id: "copy-2", source: "u2", chat: "main", project: "", name: "Hina", at: 1, state: .waiting)
        XCTAssertEqual(SendToChat.landed([copy, other], ids: ["copy-1"]).map(\.state), [.sent, .waiting])
    }

    func testTheSameWordsFromAnotherSendNeverStandInForThisOne() {
        // He typed "ok" in the main chat and then sent an "ok" from a project there: the second must still go out.
        let mine = OutgoingMessage(id: "copy-1", text: "ok", createdAt: 10_000, state: .sending(progress: 0.1), copyOf: "u1")
        XCTAssertFalse(mine.matchesServerRow(row("send-typed-1", "user", "ok", at: 9_000)))
        XCTAssertFalse(mine.matchesServerRow(row("r1", "user", "ok", at: 9_000, meta: #"{"sendId":"typed-1"}"#)))
        // A computer that gives neither still hands the bubble over by its words.
        XCTAssertTrue(mine.matchesServerRow(row("r1", "user", "ok", at: 10_500)))
    }

    func testQueueCanBeSavedWhenAFileHasEmptyFields() throws {
        let file: [String: Any] = ["path": "/f/a.pdf", "name": "a.pdf", "mime": "application/pdf", "durationMs": NSNull(), "more": ["x": NSNull(), "y": 1] as [String: Any]]
        let item = OutgoingMessage(id: "s1", chat: "pcrandom1", text: "Look", attachments: [
            OutgoingAttachment(localURL: URL(fileURLWithPath: "/tmp/none/a.pdf"), name: "a.pdf", mime: "application/pdf", size: 1, uploadedDescriptor: file)
        ], copyOf: "u1", copyProject: "r")
        let saved = OutgoingQueue.encode([item])
        // The settings store ends the app on a value like this.
        XCTAssertTrue(PropertyListSerialization.propertyList(saved, isValidFor: .binary))
        let up = try XCTUnwrap((saved[0]["files"] as? [[String: Any]])?[0]["up"] as? [String: Any])
        XCTAssertEqual(up["path"] as? String, "/f/a.pdf")
        XCTAssertEqual((up["more"] as? [String: Any])?["y"] as? Int, 1)
    }

    func testVoiceCopyGoesUpAgainForAnotherComputerAndKeepsItsWords() {
        let clip = URL(fileURLWithPath: "/tmp/take-1.wav")
        let copy = OutgoingMessage(id: "copy-1", chat: "pcrandom1", text: "Book the hall", voiceClipURL: clip, voiceTakeID: "take-1", voiceUploaded: true, copyOf: "u1", copyProject: "r")
        let typed = OutgoingMessage(id: "s2", text: "hello")
        let moved = OutgoingMessage.movedToAnotherComputer([copy, typed])
        XCTAssertEqual(moved.map(\.id), ["copy-1"], "only what he sent to a chat of his follows him")
        XCTAssertFalse(moved[0].voiceUploaded)
        // Sent again after its recording was already up: still his words, not an empty message.
        XCTAssertEqual(copy.voiceRetryText, "Book the hall")
        XCTAssertEqual(OutgoingMessage(text: "x", voiceClipURL: clip).voiceRetryText, "")
    }

    func testAnAgentCannotTapInsideHina() {
        for tool in ["phone_tap", "phone_type"] {
            XCTAssertFalse(SendToChat.agentMayTouch(tool, hinaInFront: true), tool)
            XCTAssertTrue(SendToChat.agentMayTouch(tool, hinaInFront: false), tool)
        }
        for tool in ["phone_look", "phone_swipe", "phone_open_app", "phone_home"] {
            XCTAssertTrue(SendToChat.agentMayTouch(tool, hinaInFront: true), tool)
        }
    }

    func testCallWordsAreNotHisAndAReportIsAnAnswer() {
        XCTAssertFalse(SendToChat.isOwn(row("a", meta: #"{"call":true}"#)))
        XCTAssertEqual(SendToChat.chipRow([row("u1", at: 1), row("g", "report", "", at: 2)], working: false), "u1")
    }
}
