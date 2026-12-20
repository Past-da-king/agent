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
}
