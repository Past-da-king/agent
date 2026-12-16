import Foundation

public struct SharedManifest: Codable, Equatable {
    public struct FileItem: Codable, Equatable {
        public let filename: String
        public let mime: String

        public init(filename: String, mime: String) {
            self.filename = SharePayload.safeFilename(filename)
            self.mime = mime.isEmpty ? "application/octet-stream" : mime
        }
    }

    public let text: String?
    public let url: String?
    public let note: String?
    public let files: [FileItem]

    public init(text: String? = nil, url: String? = nil, note: String? = nil, files: [FileItem] = []) {
        self.text = Self.clean(text)
        self.url = Self.clean(url)
        self.note = Self.clean(note)
        self.files = files
    }

    public var combinedText: String {
        SharePayload.combine(note: note, text: text, url: url)
    }

    private static func clean(_ raw: String?) -> String? {
        guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        return value
    }
}

public struct SharePayload: Equatable {
    public static let inlineLimit = 96 * 1024

    public let id: String?
    public let text: String?
    public let url: String?
    public let note: String?
    public let inlineName: String?
    public let inlineMime: String?
    public let inlineData: Data?
    public let usesPasteboard: Bool
    public let pasteName: String?
    public let pasteMime: String?

    public init(
        id: String? = nil,
        text: String? = nil,
        url: String? = nil,
        note: String? = nil,
        inlineName: String? = nil,
        inlineMime: String? = nil,
        inlineData: Data? = nil,
        usesPasteboard: Bool = false,
        pasteName: String? = nil,
        pasteMime: String? = nil
    ) {
        self.id = Self.validID(id)
        self.text = Self.clean(text)
        self.url = Self.clean(url)
        self.note = Self.clean(note)
        if let inlineData, !inlineData.isEmpty, inlineData.count <= Self.inlineLimit {
            self.inlineData = inlineData
            self.inlineName = Self.safeFilename(inlineName ?? "SharedFile")
            self.inlineMime = Self.clean(inlineMime) ?? "application/octet-stream"
        } else {
            self.inlineData = nil
            self.inlineName = nil
            self.inlineMime = nil
        }
        self.usesPasteboard = usesPasteboard
        self.pasteName = usesPasteboard ? Self.safeFilename(pasteName ?? "SharedFile") : nil
        self.pasteMime = usesPasteboard ? (Self.clean(pasteMime) ?? "application/octet-stream") : nil
    }

    public var combinedText: String {
        Self.combine(note: note, text: text, url: url)
    }

    public var isEmpty: Bool {
        id == nil && combinedText.isEmpty && inlineData == nil && !usesPasteboard
    }

    public var shareURL: URL? {
        guard !isEmpty else { return nil }
        var parts = URLComponents()
        parts.scheme = "agent"
        parts.host = "share"
        var items: [URLQueryItem] = []
        if let id { items.append(URLQueryItem(name: "id", value: id)) }
        if let note { items.append(URLQueryItem(name: "note", value: String(note.prefix(4000)))) }
        if let text { items.append(URLQueryItem(name: "text", value: String(text.prefix(12000)))) }
        if let url { items.append(URLQueryItem(name: "url", value: String(url.prefix(4000)))) }
        if let inlineData, let inlineName {
            items.append(URLQueryItem(name: "name", value: inlineName))
            if let inlineMime { items.append(URLQueryItem(name: "mime", value: inlineMime)) }
            items.append(URLQueryItem(name: "d", value: Self.encodeBase64URL(inlineData)))
        } else if usesPasteboard {
            items.append(URLQueryItem(name: "paste", value: "1"))
            if let pasteName { items.append(URLQueryItem(name: "name", value: pasteName)) }
            if let pasteMime { items.append(URLQueryItem(name: "mime", value: pasteMime)) }
        }
        parts.queryItems = items
        return parts.url
    }

    public init?(shareURL: URL) {
        guard let parts = URLComponents(url: shareURL, resolvingAgainstBaseURL: false),
              parts.scheme?.lowercased() == "agent",
              parts.host?.lowercased() == "share" else { return nil }
        let query = parts.queryItems ?? []
        func field(_ name: String) -> String? { query.first { $0.name == name }?.value }

        let id = Self.validID(field("id"))
        let note = Self.clean(field("note"))
        let text = Self.clean(field("text"))
        let url = Self.clean(field("url"))
        let paste = field("paste") == "1"
        let name = field("name")
        let mime = field("mime")
        var decoded: Data?
        if let encoded = field("d"), !encoded.isEmpty {
            guard let raw = Self.decodeBase64URL(encoded), raw.count <= Self.inlineLimit else { return nil }
            decoded = raw
        }

        self.init(
            id: id,
            text: text,
            url: url,
            note: note,
            inlineName: decoded == nil ? nil : name,
            inlineMime: decoded == nil ? nil : mime,
            inlineData: decoded,
            usesPasteboard: paste && decoded == nil,
            pasteName: paste && decoded == nil ? name : nil,
            pasteMime: paste && decoded == nil ? mime : nil
        )
        if isEmpty { return nil }
    }

    public static func combine(note: String?, text: String?, url: String?) -> String {
        var parts: [String] = []
        if let note = clean(note) { parts.append(note) }
        if let text = clean(text) { parts.append(text) }
        if let url = clean(url), !parts.contains(where: { $0.contains(url) }) { parts.append(url) }
        return parts.joined(separator: "\n\n")
    }

    public static func safeFilename(_ raw: String, fallback: String = "SharedFile") -> String {
        let last = raw.replacingOccurrences(of: "\\", with: "/")
            .split(separator: "/")
            .last
            .map(String.init) ?? ""
        let stripped = last.replacingOccurrences(of: "\0", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .drop(while: { $0 == "." })
        let result = String(stripped.prefix(180))
        return result.isEmpty ? fallback : result
    }

    private static func validID(_ raw: String?) -> String? {
        guard let value = clean(raw),
              value.range(of: "^[A-Za-z0-9_-]{1,64}$", options: .regularExpression) != nil else { return nil }
        return value
    }

    private static func clean(_ raw: String?) -> String? {
        guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        return value
    }

    private static func encodeBase64URL(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private static func decodeBase64URL(_ text: String) -> Data? {
        var base = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        let remainder = base.count % 4
        if remainder > 0 { base += String(repeating: "=", count: 4 - remainder) }
        return Data(base64Encoded: base)
    }
}
