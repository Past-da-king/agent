import AgentProtocol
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
}
