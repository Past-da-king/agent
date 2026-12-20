import AgentProtocol
import Foundation
import XCTest

final class BuildSixTests: XCTestCase {
    func testMeshAutoLinkPrefersImpetixServerFromPCPairReply() throws {
        let pcPin = String(repeating: "B", count: 43)
        let serverPin = "Ay0pHVtuDfktuMQelJ_munqSGexdFbs8nhaawFC_Df0"
        let answered = PairedNode(
            id: "dev_pc",
            address: try XCTUnwrap(URL(string: "https://192.168.1.36:7787")),
            fingerprint: pcPin,
            pass: "mesh-pass-123",
            name: "DESKTOP-MSHPVRG",
            deviceID: "dev_iphone"
        )
        let reply: [String: Any] = [
            "deviceId": "dev_iphone",
            "pass": "mesh-pass-123",
            "node": ["id": "dev_pc", "name": "DESKTOP-MSHPVRG"],
            "brains": [
                ["id": "dev_pc", "name": "DESKTOP-MSHPVRG", "urls": ["https://192.168.1.36:7787"], "fp": pcPin, "priority": 1],
                ["id": "dev_srv", "name": "impetix", "urls": ["https://172.20.0.1:7787", ServerHint.address, "https://100.79.115.21:7787"], "fp": serverPin, "priority": 0]
            ]
        ]
        let order = PairedNode.fromMeshReply(reply, answered: answered)
        XCTAssertEqual(order.map(\.displayName), ["impetix", "DESKTOP-MSHPVRG"])
        XCTAssertEqual(order[0].address.absoluteString, ServerHint.address)
        XCTAssertEqual(order[0].fingerprint, serverPin)
        XCTAssertEqual(order[0].pass, "mesh-pass-123")
        XCTAssertEqual(order[1].fingerprint, pcPin)
    }

    func testMergeMeshDevicesAutoDiscoversServer() throws {
        let pcPin = String(repeating: "C", count: 43)
        let serverPin = "Ay0pHVtuDfktuMQelJ_munqSGexdFbs8nhaawFC_Df0"
        let pc = PairedNode(
            id: "dev_pc",
            address: try XCTUnwrap(URL(string: "https://192.168.1.36:7787")),
            fingerprint: pcPin,
            pass: "mesh-pass-xyz",
            name: "DESKTOP-MSHPVRG",
            deviceID: "dev_iphone",
            priority: 1
        )
        let devices: [[String: Any]] = [
            ["id": "dev_srv", "name": "impetix", "roles": ["brain", "hands"], "priority": 0, "fp": serverPin, "urls": [ServerHint.address], "revoked": false],
            ["id": "dev_old", "name": "Revoked", "roles": ["brain"], "priority": 0, "fp": String(repeating: "Z", count: 43), "urls": ["https://old.example:7787"], "revoked": true]
        ]
        let merged = PairedNode.mergeMeshDevices(devices, current: [pc])
        XCTAssertEqual(merged.map(\.displayName), ["impetix", "DESKTOP-MSHPVRG"])
        XCTAssertEqual(merged[0].pass, "mesh-pass-xyz")
    }

    func testHelperCountsWorkingQueuedAndEmptyState() {
        let projects: [[String: Any]] = [
            ["id": "p1", "name": "Alpha", "chats": ["pc1"], "icon": ["glyph": "code", "color": "ocean"]]
        ]
        let cards: [[String: Any]] = [
            ["id": "h1", "state": "working", "projectChat": "pc1"],
            ["id": "h2", "state": "", "queued": true, "parentChat": "pc1"],
            ["id": "h3", "state": "running"],
            ["id": "h4", "state": "working", "waiting": true],
            ["id": "h5", "state": "done", "endedAt": 123456789]
        ]
        XCTAssertEqual(HelperGroup.totalRunning(cards, projects: projects), 3)
        let active = HelperGroup.activeGroups(cards, projects: projects)
        XCTAssertEqual(active.map(\.name), ["Main chat", "Alpha"])
        XCTAssertEqual(active[0].running, 1)
        XCTAssertEqual(active[0].waiting, 1)
        XCTAssertEqual(active[1].running, 2)
    }

    func testMultiFileSideloadShareRoundTrip() throws {
        let f1 = SharePayload.InlineFile(name: "One.txt", mime: "text/plain", data: Data("hello".utf8))
        let f2 = SharePayload.InlineFile(name: "Two.pdf", mime: "application/pdf", data: Data("pdf".utf8))
        let multiInline = SharePayload(note: "Both files", inlineFiles: [f1, f2])
        let url1 = try XCTUnwrap(multiInline.shareURL)
        let parsed1 = try XCTUnwrap(SharePayload(shareURL: url1))
        XCTAssertEqual(parsed1.inlineFiles, [f1, f2])
        XCTAssertEqual(parsed1.combinedText, "Both files")

        let pastes = [
            SharePayload.PasteFile(name: "Photo1.jpg", mime: "image/jpeg"),
            SharePayload.PasteFile(name: "Photo2.jpg", mime: "image/jpeg"),
            SharePayload.PasteFile(name: "Report.pdf", mime: "application/pdf")
        ]
        let multiPaste = SharePayload(text: "Three attachments", pasteFiles: pastes)
        let url2 = try XCTUnwrap(multiPaste.shareURL)
        let parsed2 = try XCTUnwrap(SharePayload(shareURL: url2))
        XCTAssertTrue(parsed2.usesPasteboard)
        XCTAssertEqual(parsed2.pasteFiles, pastes)
    }

    func testPairOfferOrdersPublicFirstAndDockerLast() throws {
        let pin = "Ay0pHVtuDfktuMQelJ_munqSGexdFbs8nhaawFC_Df0"
        let rawURLs = [
            "https://172.20.0.1:7787",
            "https://192.168.192.1:7787",
            "https://[2a0a:4cc0:60:109:d8e8:d5ff:fe74:d0aa]:7787",
            "https://100.79.115.21:7787",
            "https://159.195.109.117:7787"
        ].joined(separator: ",")
        var parts = URLComponents()
        parts.scheme = "agent"
        parts.host = "pair"
        parts.queryItems = [
            URLQueryItem(name: "v", value: "1"),
            URLQueryItem(name: "c", value: "YYEW-26BU"),
            URLQueryItem(name: "fp", value: pin),
            URLQueryItem(name: "u", value: rawURLs)
        ]
        let link = try XCTUnwrap(parts.string)
        let offer = try PairOffer(link: link)
        XCTAssertEqual(offer.addresses.map(\.absoluteString), [
            "https://159.195.109.117:7787",
            "https://192.168.192.1:7787",
            "https://100.79.115.21:7787",
            "https://[2a0a:4cc0:60:109:d8e8:d5ff:fe74:d0aa]:7787",
            "https://172.20.0.1:7787"
        ])
    }

    func testRouteFailurePrioritizesFirstRealErrorOverDockerTimeouts() throws {
        let pub = try XCTUnwrap(URL(string: "https://159.195.109.117:7787"))
        let docker = try XCTUnwrap(URL(string: "https://172.20.0.1:7787"))
        let failures = [
            RouteFailure(index: 4, address: docker, message: "The request timed out.", code: -1001, isTimeout: true),
            RouteFailure(index: 0, address: pub, message: "A TLS error caused the secure connection to fail.", code: -1200, isTimeout: false)
        ]
        let ordered = RouteFailure.prioritized(failures)
        XCTAssertEqual(ordered.first?.address, pub)
        let summary = RouteFailure.summary(failures)
        XCTAssertTrue(summary.hasPrefix("https://159.195.109.117:7787 · A TLS error"))
        XCTAssertFalse(summary.contains("Allow Local Network"))
    }

    func testPinnedTrustMatchesLivePublicNodeAndRejectsWrongPin() async throws {
        // This integration check targets a user-managed node and requires network reachability.
        try XCTSkipUnless(ProcessInfo.processInfo.environment["HINA_TEST_LIVE_NODE"] == "1",
                          "Set HINA_TEST_LIVE_NODE=1 to check the live public node")
        let url = try XCTUnwrap(URL(string: ServerHint.address))
        let expectedPin = "Ay0pHVtuDfktuMQelJ_munqSGexdFbs8nhaawFC_Df0"

        // 1. TOFU inspect captures the real leaf SHA-256 fingerprint.
        let tofu = PinnedTrust(address: url, fingerprint: nil)
        let tofuConfig = URLSessionConfiguration.ephemeral
        tofuConfig.timeoutIntervalForRequest = 8
        let tofuSession = URLSession(configuration: tofuConfig, delegate: tofu, delegateQueue: nil)
        defer { tofuSession.invalidateAndCancel() }
        let (_, tofuRes) = try await tofuSession.data(from: url.appendingPathComponent("v1/health"))
        XCTAssertEqual((tofuRes as? HTTPURLResponse)?.statusCode, 200)
        XCTAssertEqual(tofu.fingerprint, expectedPin)
        XCTAssertEqual(ServerHint.display(tofu.fingerprint ?? ""), ServerHint.words)

        // 2. Pinned connection with exact fingerprint succeeds.
        let pinned = PinnedTrust(address: url, fingerprint: expectedPin)
        let pinnedSession = URLSession(configuration: tofuConfig, delegate: pinned, delegateQueue: nil)
        defer { pinnedSession.invalidateAndCancel() }
        let (_, pinnedRes) = try await pinnedSession.data(from: url.appendingPathComponent("v1/health"))
        XCTAssertEqual((pinnedRes as? HTTPURLResponse)?.statusCode, 200)

        // 3. Wrong fingerprint is strictly refused.
        let wrong = PinnedTrust(address: url, fingerprint: String(repeating: "A", count: 43))
        let wrongSession = URLSession(configuration: tofuConfig, delegate: wrong, delegateQueue: nil)
        defer { wrongSession.invalidateAndCancel() }
        do {
            _ = try await wrongSession.data(from: url.appendingPathComponent("v1/health"))
            XCTFail("Wrong pin must never be accepted")
        } catch {
            // Expected TLS cancellation
        }
    }

    func testVoiceNoteHidesRawWavAttachmentAndKeepsOtherFiles() {
        let meta = """
        {"attachments":[{"path":"/home/impetix/.local/share/agent-node/voice-notes/pending-takes/032e92d5-1570-4502-aad1-9c67a9f5a97a.wav","name":"Recording 032e92d5-1570-4502-aad1-9c67a9f5a97a.wav","mime":"audio/wav","size":709536,"durationMs":22171.625}],"dictation":{"id":"032e92d5-1570-4502-aad1-9c67a9f5a97a","pending":false,"final":true},"voice":{"file":"take-032e92d5-1570-4502-aad1-9c67a9f5a97a.wav"}}
        """
        let sent = ChatRow(id: "v1", kind: "user", text: "Hello from iPhone", createdAt: 1, meta: meta)
        XCTAssertEqual(sent.voiceSource, .note("take-032e92d5-1570-4502-aad1-9c67a9f5a97a.wav"))
        XCTAssertTrue(sent.attachments.isEmpty)

        let withPDF = """
        {"attachments":[{"path":"/tmp/pending-takes/abc.wav","name":"Recording abc.wav","mime":"audio/wav","size":1000},{"path":"/tmp/Brief.pdf","name":"Brief.pdf","mime":"application/pdf","size":2048}],"voice":{"file":"take-abc.wav"}}
        """
        let mixed = ChatRow(id: "v2", kind: "user", text: "Check this PDF", createdAt: 2, meta: withPDF)
        XCTAssertEqual(mixed.attachments.map(\.name), ["Brief.pdf"])

        let echoed = ChatRow(id: "v3", kind: "voice_note", text: "Done", createdAt: 3, meta: """
        {"file":"reply-1.wav","attachments":[{"path":"/tmp/voice-notes/reply-1.wav","name":"reply-1.wav","mime":"audio/wav"}]}
        """)
        XCTAssertEqual(echoed.voiceSource, .note("reply-1.wav"))
        XCTAssertTrue(echoed.attachments.isEmpty)
    }
}
