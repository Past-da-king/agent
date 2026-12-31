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
        url.routeRank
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
    /// Plumbing rows (routines, desks, helpers, workers, the app itself) fold away like on Android. Mirrors the desktop list.
    public var isBackground: Bool {
        if isPendingApproval || isPendingQuestion { return false }
        let m = metadata
        // Helper rows (build 18.72's "WORKING ..." / "DONE Check helper ..." cards, and the routine check-ins that arrive as
        // them) and another agent's step lines are plumbing whatever else the row says. They only ever live in the strip.
        if kind == "helper" { return true }
        if kind == "activity", m["helper"] != nil || m["by"] as? String == "routine" { return true }
        if let stored = m["visibility"] as? String {
            if stored == "background" { return true }
            if stored == "foreground" { return false }
        }
        let senders: Set<String> = ["main", "project", "helper", "routine", "desk", "worker", "system"]
        let via = (m["via"] as? [String: Any])?["from"] as? String ?? m["from"] as? String ?? ""
        if senders.contains(via) { return true }
        if m["routine"] != nil, ["failed", "error"].contains(m["state"] as? String ?? "") { return true }
        if kind == "notice" && m["workers"] as? Bool == true { return true }
        let head = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return ["[From project ", "[Helper #", "[Helpers finished"].contains { head.hasPrefix($0) }
            || (head.hasPrefix("[From ") && head.contains(", the main agent]"))
    }
    /// A background row the "N background updates" fold stands for: it must have something to show. Empty bodies and
    /// the agent's own QUIET reply count for nothing, and never draw, so the fold cannot be a pill over nothing.
    public var isFoldedBackground: Bool {
        guard belongsToMain, isBackground else { return false }
        let body = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return !body.isEmpty && body.uppercased() != "QUIET"
    }
    /// Main chat whitelist (Ayanda, 20 Dec 2026): with "Show Agent background messages" off the main chat draws only his
    /// own messages, the main agent's replies to him, what waits on him (approval, question) and the media and reports
    /// the main agent hands him. Any other kind, including kinds added later, is hidden until it is listed here.
    public var showsInMainChat: Bool {
        guard belongsToMain else { return false }
        if isPendingApproval || isPendingQuestion { return true }
        if isBackground { return false }
        let m = metadata
        switch kind {
        case "user", "agent", "media", "voice_note", "report", "call", "card", "question", "approval":
            return true
        case "activity":
            // The agent's own plain step lines are live only (ChatExtras.liveStep); never persisted in the thread.
            // A step that carries a picture or a file is the media he was handed, so it stays.
            return !ChatExtras.isPlainStep(m) && m["helper"] == nil && m["branch"] == nil && m["by"] as? String != "routine"
        case "notice":
            // A helper he started from his own message answers him here, and he can answer it back.
            if m["helperAnswer"] != nil || m["toHelper"] != nil { return true }
            // His own "new chat" style notices stay; anything a worker, routine, helper or desk wrote does not.
            return !["workers", "routine", "helper", "worker", "desk", "project"].contains { m[$0] != nil }
                && !(text.hasPrefix("Worker ") || text.hasPrefix("Routine "))
        default:
            return false
        }
    }
    /// One of the main agent's own plain step lines: drawn only as the single live line while its turn runs.
    public var isLiveStepCandidate: Bool {
        kind == "activity" && belongsToMain && !isBackground && ChatExtras.isPlainStep(metadata)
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

public extension URL {
    /// Route ranking shared by PairOffer and PairedNode:
    /// known impetix public IP (-1) -> public IPv4/domains (0) -> LAN (1) -> Tailscale IPv4 (2) -> IPv6 (3) -> Docker 172.16/12 (4).
    var routeRank: Int {
        if absoluteString == ServerHint.address { return -1 }
        let host = (self.host ?? "").lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if host.contains(":") { return 3 }
        if host.hasSuffix(".local") { return 1 }
        let octets = host.split(separator: ".").compactMap { Int($0) }
        if octets.count == 4 {
            if octets[0] == 100 && (64...127).contains(octets[1]) { return 2 }
            if octets[0] == 172 && (16...31).contains(octets[1]) { return 4 }
            if octets[0] == 10 || (octets[0] == 192 && octets[1] == 168) { return 1 }
        }
        return 0
    }

    var isPublicAddress: Bool {
        let host = (self.host ?? "").lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if host.isEmpty || host == "localhost" || host == "::1" || host.hasSuffix(".local") { return false }
        if host.hasPrefix("fd7a:115c:") || host.hasPrefix("fc") || host.hasPrefix("fd") || host.hasPrefix("fe80") { return false }
        let octets = host.split(separator: ".").compactMap { Int($0) }
        if octets.count == 4 {
            if octets[0] == 127 || octets[0] == 10 { return false }
            if octets[0] == 192 && octets[1] == 168 { return false }
            if octets[0] == 172 && (16...31).contains(octets[1]) { return false }
            if octets[0] == 100 && (64...127).contains(octets[1]) { return false }
            if octets[0] == 169 && octets[1] == 254 { return false }
        }
        return true
    }
}

public struct RouteFailure: Equatable, Sendable {
    public let index: Int
    public let address: URL
    public let message: String
    public let code: Int
    public let isTimeout: Bool

    public init(index: Int, address: URL, message: String, code: Int, isTimeout: Bool) {
        self.index = index
        self.address = address
        self.message = message
        self.code = code
        self.isTimeout = isTimeout
    }

    /// Surfaces the first real error (TLS, refused, cert mismatch) ahead of trailing timeouts on unreachable bridges.
    public static func prioritized(_ failures: [RouteFailure]) -> [RouteFailure] {
        failures.sorted { lhs, rhs in
            if lhs.isTimeout != rhs.isTimeout { return !lhs.isTimeout }
            return lhs.index < rhs.index
        }
    }

    public static func summary(_ failures: [RouteFailure]) -> String {
        let ordered = prioritized(failures)
        guard let primary = ordered.first else { return "Could not reach the node." }
        let lines = ordered.prefix(3).map { "\($0.address.absoluteString) · \($0.message) (\($0.code))" }
        if !primary.address.isPublicAddress {
            return lines.joined(separator: "\n") + "\nAllow Local Network in Settings and use the same Wi-Fi as the computer. Tailnet addresses require Tailscale."
        }
        return lines.joined(separator: "\n")
    }
}
