import Foundation

/// Lightweight references to completed media downloads. Images are decoded only while visible.
public final class SessionMediaFiles {
    private var files: [String: URL] = [:]
    public init() {}

    public func file(for source: String) -> URL? {
        guard let url = files[source], FileManager.default.fileExists(atPath: url.path) else {
            files.removeValue(forKey: source)
            return nil
        }
        return url
    }

    public func remember(_ file: URL, for source: String) {
        files[source] = file
    }
}
