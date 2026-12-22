import XCTest
@testable import AgentProtocol

final class SessionMediaFilesTests: XCTestCase {
    func testCompletedDownloadIsAvailableToRecreatedRowWithoutFetching() throws {
        let cache = SessionMediaFiles()
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try Data([1, 2, 3]).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let source = "agent-media://f/0123456789abcdef0123456789abcdef"
        XCTAssertNil(cache.file(for: source))
        cache.remember(file, for: source)
        XCTAssertEqual(cache.file(for: source), file)
        XCTAssertNil(cache.file(for: source + "other"))
        try FileManager.default.removeItem(at: file)
        XCTAssertNil(cache.file(for: source))
    }
}
