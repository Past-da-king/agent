import XCTest
@testable import AgentProtocol

final class OutgoingQueueTests: XCTestCase {
    private let dir = URL(fileURLWithPath: "/tmp/Recordings")

    func testVoiceNoteSurvivesRelaunch() {
        let clip = dir.appending(path: "abc.wav")
        let item = OutgoingMessage(id: "s1", text: "", voiceClipURL: clip, voiceDurationSeconds: 4.5, voiceTakeID: "abc", voiceUploaded: true)
        let saved = OutgoingQueue.encode([item])
        XCTAssertEqual(saved.count, 1)
        let back = OutgoingQueue.decode(saved, clipDirectory: dir, fileExists: { _ in true })
        XCTAssertEqual(back.count, 1)
        XCTAssertEqual(back[0].voiceClipURL, clip)
        XCTAssertEqual(back[0].voiceTakeID, "abc")
        XCTAssertTrue(back[0].voiceUploaded)
        XCTAssertEqual(back[0].state, .failed("Offline"))
    }

    func testVoiceNoteWithoutAudioFileIsDropped() {
        let item = OutgoingMessage(id: "s1", text: "", voiceClipURL: dir.appending(path: "gone.wav"))
        XCTAssertTrue(OutgoingQueue.decode(OutgoingQueue.encode([item]), clipDirectory: dir, fileExists: { _ in false }).isEmpty)
    }

    func testTextAndConfirmedRules() {
        let text = OutgoingMessage(id: "t", text: "hi")
        var done = OutgoingMessage(id: "c", text: "x"); done.confirmed = true
        XCTAssertEqual(OutgoingQueue.encode([text, done]).count, 1)
        XCTAssertEqual(OutgoingQueue.decode(OutgoingQueue.encode([text]), clipDirectory: dir)[0].text, "hi")
    }

    func testPendingImageSurvivesRelaunch() {
        let root = URL(fileURLWithPath: "/tmp/pending")
        let kept = root.appending(path: "s2/Photo.jpg")
        let up: [String: Any] = ["path": "/server/Photo.jpg", "name": "Photo.jpg", "mime": "image/jpeg", "size": 1200]
        let item = OutgoingMessage(id: "s2", text: "", attachments: [
            OutgoingAttachment(localURL: kept, name: "Photo.jpg", mime: "image/jpeg", size: 1200, uploadedDescriptor: up)
        ])
        let saved = OutgoingQueue.encode([item])
        XCTAssertEqual(saved.count, 1)
        let back = OutgoingQueue.decode(saved, clipDirectory: dir, attachmentDirectory: root, fileExists: { $0 == kept })
        XCTAssertEqual(back.count, 1)
        XCTAssertEqual(back[0].attachments.count, 1)
        XCTAssertEqual(back[0].attachments[0].localURL, kept)
        XCTAssertEqual(back[0].attachments[0].name, "Photo.jpg")
        XCTAssertEqual(back[0].attachments[0].mime, "image/jpeg")
        XCTAssertEqual(back[0].attachments[0].size, 1200)
        XCTAssertEqual(back[0].attachments[0].uploadedDescriptor?["path"] as? String, "/server/Photo.jpg")
        XCTAssertEqual(back[0].state, .failed("Offline"))
    }

    func testImageWithoutKeptFileIsDropped() {
        let root = URL(fileURLWithPath: "/tmp/pending")
        let item = OutgoingMessage(id: "s3", text: "", attachments: [
            OutgoingAttachment(localURL: root.appending(path: "s3/Photo.jpg"), name: "Photo.jpg", mime: "image/jpeg", size: 10)
        ])
        XCTAssertTrue(OutgoingQueue.decode(OutgoingQueue.encode([item]), clipDirectory: dir, attachmentDirectory: root, fileExists: { _ in false }).isEmpty)
    }

    func testImageWithCaptionKeepsWordsWhenFileIsGone() {
        let root = URL(fileURLWithPath: "/tmp/pending")
        let item = OutgoingMessage(id: "s4", text: "Look at this", attachments: [
            OutgoingAttachment(localURL: root.appending(path: "s4/Photo.jpg"), name: "Photo.jpg", mime: "image/jpeg", size: 10)
        ])
        let back = OutgoingQueue.decode(OutgoingQueue.encode([item]), clipDirectory: dir, attachmentDirectory: root, fileExists: { _ in false })
        XCTAssertEqual(back.count, 1)
        XCTAssertTrue(back[0].attachments.isEmpty)
        XCTAssertEqual(back[0].text, "Look at this")
    }

    func testAttachmentNamesCannotEscapeTheOutboxFolder() {
        let root = URL(fileURLWithPath: "/tmp/pending")
        let item = OutgoingMessage(id: "s5", text: "", attachments: [
            OutgoingAttachment(localURL: root.appending(path: "s5/x.png"), name: "../secret", mime: "image/png", size: 5)
        ])
        let back = OutgoingQueue.decode(OutgoingQueue.encode([item]), clipDirectory: dir, attachmentDirectory: root, fileExists: { _ in true })
        XCTAssertTrue(back.isEmpty)
    }
}
