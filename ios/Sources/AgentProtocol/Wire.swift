import Foundation

public struct PairOffer {
    public let addresses: [URL]
    public let code: String
    public let fingerprint: String?

    public init(link: String) throws {
        guard let parts = URLComponents(string: link.trimmingCharacters(in: .whitespacesAndNewlines)),
              parts.scheme?.lowercased() == "agent", parts.host?.lowercased() == "pair" else {
            throw WireError.invalidOffer
        }
        let query = parts.queryItems ?? []
        func field(_ name: String) -> String? { query.first { $0.name == name }?.value }
        let addresses = (field("u") ?? "").split(separator: ",").compactMap { Self.address(String($0), link: true) }
        guard field("v") ?? "1" == "1", let code = Self.linkCode(field("c") ?? ""),
              let fingerprint = field("fp"), !addresses.isEmpty,
              fingerprint.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil else {
            throw WireError.invalidOffer
        }
        self.addresses = addresses.enumerated().sorted {
            (Self.priority($0.element), $0.offset) < (Self.priority($1.element), $1.offset)
        }.map(\.element)
        self.code = code
        self.fingerprint = fingerprint
    }

    public init(address: String, code: String) throws {
        guard let address = Self.address(address), let code = Self.shortCode(code) else {
            throw WireError.invalidOffer
        }
        addresses = [address]
        self.code = code
        fingerprint = nil
    }

    private static func address(_ raw: String, link: Bool = false) -> URL? {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if link, !value.lowercased().hasPrefix("https://") { return nil }
        let absolute = value.contains("://") ? value : "https://" + value
        guard var parts = URLComponents(string: absolute), parts.scheme?.lowercased() == "https",
              let host = parts.host, !host.isEmpty, parts.user == nil, parts.password == nil,
              parts.query == nil, parts.fragment == nil, ["", "/"].contains(parts.path) else { return nil }
        if !link, parts.port == nil { parts.port = 7787 }
        if let port = parts.port, !(1...65535).contains(port) { return nil }
        parts.path = ""
        return parts.url
    }

    // Desktop pairUri carries 16 random bytes as unpadded base64url. Never normalize that value.
    private static func linkCode(_ raw: String) -> String? {
        if raw.utf8.count == 22, raw.range(of: "^[A-Za-z0-9_-]{22}$", options: .regularExpression) != nil { return raw }
        return shortCode(raw)
    }

    private static func priority(_ url: URL) -> Int {
        if url.absoluteString == ServerHint.address { return -1 }
        let host = (url.host ?? "").lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        let octets = host.split(separator: ".").compactMap { Int($0) }
        if host.hasPrefix("fd7a:115c:") { return 2 }
        if host.hasSuffix(".local") { return 0 }
        if octets.count == 4 {
            if octets[0] == 100 && (64...127).contains(octets[1]) { return 2 }
            if octets[0] == 10 || (octets[0] == 192 && octets[1] == 168) ||
                (octets[0] == 172 && (16...31).contains(octets[1])) { return 0 }
        }
        return 1
    }

    private static func shortCode(_ raw: String) -> String? {
        let value = raw.uppercased().filter { !$0.isWhitespace && $0 != "-" }
        return value.count == 8 && value.allSatisfy { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".contains($0) } ? value : nil
    }
}

public enum WireError: LocalizedError {
    case invalidOffer, disconnected, invalidResponse, rejected(String), credentialStore
    public var errorDescription: String? {
        switch self {
        case .invalidOffer: return "Enter a valid pairing link or a node address and eight-character code."
        case .disconnected: return "The connection closed. Reconnect and check the conversation before sending again."
        case .invalidResponse: return "The node returned an unexpected response."
        case .rejected(let text): return text
        case .credentialStore: return "The iPhone could not save the pairing in Keychain."
        }
    }
}

public struct ChatRow: Decodable, Identifiable {
    public let id: String
    public let kind: String
    public let text: String
    public let createdAt: Int64
    public let meta: String?

    public var metadata: [String: Any] {
        guard let meta, let result = try? JSONSerialization.jsonObject(with: Data(meta.utf8)) as? [String: Any] else { return [:] }
        return result
    }
    public var belongsToMain: Bool { ["", "main"].contains(metadata["chat"] as? String ?? "") }
    public var isPendingApproval: Bool {
        kind == "approval" && !closed && (metadata["decision"] as? String ?? "").isEmpty
    }

    public init(id: String, kind: String, text: String, createdAt: Int64, meta: String? = nil) {
        self.id = id
        self.kind = kind
        self.text = text
        self.createdAt = createdAt
        self.meta = meta
    }
}

public enum ServerHint {
    public static let address = "https://159.195.109.117:7787"
    public static let words = "032D 291D 5B6E 0DF9"

    // Mirrors devices/service.ts fingerprintWords. Only the full digest is a TLS pin.
    public static func display(_ pin: String) -> String {
        let base = pin.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        guard let bytes = Data(base64Encoded: base + "="), bytes.count == 32 else { return "" }
        return stride(from: 0, to: 8, by: 2).map {
            String(format: "%02X%02X", bytes[$0], bytes[$0+1])
        }.joined(separator: " ")
    }

    public static func matches(_ url: URL, pin: String) -> Bool {
        url.absoluteString != address || display(pin) == words
    }
}
