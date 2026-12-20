import Foundation

/// A Vault reference written in chat: `[vault:REF]` or `{{vault:REF}}`, optionally `REF.field`, optionally in backticks.
/// Mirrors Android VaultRefs.kt. Only public metadata ever reaches the renderer; the value is fetched on a tap.
public struct VaultMeta: Equatable {
    public let id, ref, name, kind: String
    public let hasValue: Bool
    public init(id: String, ref: String, name: String, kind: String, hasValue: Bool) {
        self.id = id; self.ref = ref; self.name = name; self.kind = kind; self.hasValue = hasValue
    }
    public init?(raw: [String: Any]) {
        guard let id = raw["id"] as? String, let name = raw["name"] as? String else { return nil }
        self.init(id: id, ref: raw["ref"] as? String ?? id, name: name, kind: raw["kind"] as? String ?? "login",
                  hasValue: (raw["fields"] as? [Any]).map { !$0.isEmpty } ?? true)
    }
}

public struct VaultRef: Equatable, Hashable {
    public let text: String
    public init(_ text: String) { self.text = text }

    public enum Run: Equatable {
        case plain(String)
        case key(VaultRef)
    }

    private static let fieldName = try! NSRegularExpression(pattern: "^[A-Za-z][A-Za-z0-9_-]{0,31}$")
    private static let defaults = ["login": "password", "api_key": "key", "token": "token", "note": "text", "passkey": "privateKey"]
    private static let token = try! NSRegularExpression(pattern: #"(?:(`+)[ \t]*)?(?:\[vault:([A-Za-z0-9][A-Za-z0-9._-]{0,96})\]|\{\{vault:([A-Za-z0-9][A-Za-z0-9._-]{0,96})\}\})(?:[ \t]*\1)?"#, options: [.caseInsensitive])

    public var field: String? {
        guard let dot = text.lastIndex(of: ".") else { return nil }
        let name = String(text[text.index(after: dot)...])
        let range = NSRange(name.startIndex..., in: name)
        return Self.fieldName.firstMatch(in: name, range: range) != nil ? name : nil
    }

    public var ref: String {
        guard field != nil, let dot = text.lastIndex(of: ".") else { return text }
        return String(text[..<dot])
    }

    public func find(in items: [VaultMeta]) -> VaultMeta? {
        func exact(_ s: String) -> VaultMeta? {
            items.first { $0.ref.caseInsensitiveCompare(s) == .orderedSame }
                ?? items.first { $0.id == text || $0.id == s.lowercased() }
                ?? items.first { $0.name.caseInsensitiveCompare(s) == .orderedSame }
        }
        if let hit = exact(text) ?? exact(ref) { return hit }
        let loose = items.filter { $0.name.localizedCaseInsensitiveContains(text) || $0.ref.localizedCaseInsensitiveContains(text) }
        return loose.count == 1 ? loose[0] : nil
    }

    /// The field to ask for: empty means the item's main secret.
    public func fieldFor(_ item: VaultMeta) -> String {
        if item.ref.caseInsensitiveCompare(text) == .orderedSame || item.name.caseInsensitiveCompare(text) == .orderedSame { return "" }
        return field ?? ""
    }

    /// What the node is asked for: the named field, else the main secret of the item's kind.
    public func requestField(_ item: VaultMeta) -> String {
        let named = fieldFor(item)
        return named.isEmpty ? (Self.defaults[item.kind] ?? "password") : named
    }

    public func label(_ item: VaultMeta?) -> String {
        let base = item?.name ?? ref
        guard let field, let item else { return base }
        if fieldFor(item).isEmpty || field == Self.defaults[item.kind] { return base }
        return base + " - " + field
    }

    public static func contains(_ text: String) -> Bool {
        guard text.range(of: "vault:", options: .caseInsensitive) != nil else { return false }
        return token.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil
    }

    public static func split(_ text: String) -> [Run] {
        let whole = NSRange(text.startIndex..., in: text)
        var runs: [Run] = []
        var cursor = text.startIndex
        for hit in token.matches(in: text, range: whole) {
            guard let all = Range(hit.range, in: text) else { continue }
            if all.lowerBound > cursor { runs.append(.plain(String(text[cursor..<all.lowerBound]))) }
            let inner = [2, 3].compactMap { Range(hit.range(at: $0), in: text).map { String(text[$0]) } }.first ?? ""
            runs.append(.key(VaultRef(inner)))
            cursor = all.upperBound
        }
        if cursor < text.endIndex { runs.append(.plain(String(text[cursor...]))) }
        return runs
    }

    /// Notification surfaces cannot hold controls: say it plainly instead of leaking the reference.
    public static func notice(_ text: String) -> String { contains(text) ? "Vault item · Open chat to view" : text }
}
