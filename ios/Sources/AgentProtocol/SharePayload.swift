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
    public struct InlineFile: Equatable {
        public let name: String
        public let mime: String
        public let data: Data

        public init(name: String, mime: String, data: Data) {
            self.name = SharePayload.safeFilename(name)
            self.mime = mime.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "application/octet-stream" : mime
            self.data = data
        }
    }

    public struct PasteFile: Codable, Equatable {
        public let name: String
        public let mime: String

        public init(name: String, mime: String) {
            self.name = SharePayload.safeFilename(name)
            self.mime = mime.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "application/octet-stream" : mime
        }
    }

    public static let inlineLimit = 192 * 1024

    public let id: String?
    public let text: String?
    public let url: String?
    public let note: String?
    public let inlineFiles: [InlineFile]
    public let pasteFiles: [PasteFile]

    // Convenience accessors for single-file callers and tests.
    public var inlineName: String? { inlineFiles.first?.name }
    public var inlineMime: String? { inlineFiles.first?.mime }
    public var inlineData: Data? { inlineFiles.first?.data }
    public var usesPasteboard: Bool { !pasteFiles.isEmpty }
    public var pasteName: String? { pasteFiles.first?.name }
    public var pasteMime: String? { pasteFiles.first?.mime }

    public init(
        id: String? = nil,
        text: String? = nil,
        url: String? = nil,
        note: String? = nil,
        inlineFiles: [InlineFile] = [],
        pasteFiles: [PasteFile] = []
    ) {
        self.id = Self.validID(id)
        self.text = Self.clean(text)
        self.url = Self.clean(url)
        self.note = Self.clean(note)
        let totalBytes = inlineFiles.reduce(0) { $0 + $1.data.count }
        if !inlineFiles.isEmpty && totalBytes > 0 && totalBytes <= Self.inlineLimit && inlineFiles.allSatisfy({ !$0.data.isEmpty }) {
            self.inlineFiles = inlineFiles
            self.pasteFiles = []
        } else {
            self.inlineFiles = []
            self.pasteFiles = pasteFiles
        }
    }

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
        let inlines: [InlineFile] = if let inlineData, !inlineData.isEmpty, inlineData.count <= Self.inlineLimit {
            [InlineFile(name: inlineName ?? "SharedFile", mime: inlineMime ?? "application/octet-stream", data: inlineData)]
        } else { [] }
        let pastes: [PasteFile] = (usesPasteboard && inlines.isEmpty)
            ? [PasteFile(name: pasteName ?? "SharedFile", mime: pasteMime ?? "application/octet-stream")]
            : []
        self.init(id: id, text: text, url: url, note: note, inlineFiles: inlines, pasteFiles: pastes)
    }

    public var combinedText: String {
        Self.combine(note: note, text: text, url: url)
    }

    public var isEmpty: Bool {
        id == nil && combinedText.isEmpty && inlineFiles.isEmpty && pasteFiles.isEmpty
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
        if inlineFiles.count == 1, let single = inlineFiles.first {
            items.append(URLQueryItem(name: "name", value: single.name))
            items.append(URLQueryItem(name: "mime", value: single.mime))
            items.append(URLQueryItem(name: "d", value: Self.encodeBase64URL(single.data)))
        } else if inlineFiles.count > 1 {
            struct WireInline: Codable { let n, m, d: String }
            let encoded = inlineFiles.map { WireInline(n: $0.name, m: $0.mime, d: Self.encodeBase64URL($0.data)) }
            if let blob = try? JSONEncoder().encode(encoded) {
                items.append(URLQueryItem(name: "inline", value: Self.encodeBase64URL(blob)))
            }
        } else if !pasteFiles.isEmpty {
            items.append(URLQueryItem(name: "paste", value: String(pasteFiles.count)))
            if let first = pasteFiles.first {
                items.append(URLQueryItem(name: "name", value: first.name))
                items.append(URLQueryItem(name: "mime", value: first.mime))
            }
            if let blob = try? JSONEncoder().encode(pasteFiles) {
                items.append(URLQueryItem(name: "pfiles", value: Self.encodeBase64URL(blob)))
            }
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

        var inlines: [InlineFile] = []
        if let multiRaw = field("inline"), !multiRaw.isEmpty {
            struct WireInline: Codable { let n, m, d: String }
            guard let json = Self.decodeBase64URL(multiRaw),
                  let entries = try? JSONDecoder().decode([WireInline].self, from: json) else { return nil }
            var total = 0
            for entry in entries {
                guard let bytes = Self.decodeBase64URL(entry.d), !bytes.isEmpty else { return nil }
                total += bytes.count
                guard total <= Self.inlineLimit else { return nil }
                inlines.append(InlineFile(name: entry.n, mime: entry.m, data: bytes))
            }
        } else if let encoded = field("d"), !encoded.isEmpty {
            guard let raw = Self.decodeBase64URL(encoded), !raw.isEmpty, raw.count <= Self.inlineLimit else { return nil }
            inlines = [InlineFile(name: field("name") ?? "SharedFile", mime: field("mime") ?? "application/octet-stream", data: raw)]
        }

        var pastes: [PasteFile] = []
        if inlines.isEmpty, let pasteFlag = field("paste"), (Int(pasteFlag) ?? 0) > 0 {
            if let pRaw = field("pfiles"), let json = Self.decodeBase64URL(pRaw),
               let decoded = try? JSONDecoder().decode([PasteFile].self, from: json), !decoded.isEmpty {
                pastes = decoded
            } else {
                pastes = [PasteFile(name: field("name") ?? "SharedFile", mime: field("mime") ?? "application/octet-stream")]
            }
        }

        self.init(id: id, text: text, url: url, note: note, inlineFiles: inlines, pasteFiles: pastes)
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
