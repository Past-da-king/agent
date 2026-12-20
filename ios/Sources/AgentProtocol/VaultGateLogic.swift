import Foundation

/// The phone half of the Vault's biometric lock. Mirrors Android VaultGateLogic.kt: the node sends the exact text to
/// sign; this checks it is a well formed, live request and turns it into what the sheet shows. The phone signs that
/// same text, byte for byte, never a copy it rebuilt.
public enum VaultGateLogic {
    public static let prefix = "agent-vault-gate-v1\n"
    public static let enrolPrefix = "agent-vault-gate-enrol-v1\n"
    public static let maxTTL: Double = 120_000
    public static let skew: Double = 30_000

    public struct Request: Equatable {
        public let kind, itemId, itemName, action, host, merchant, amount, currency, purpose, requester, nonce: String
        public let fields: [String]
        public let issuedAt, expiresAt: Double
        public var isPayment: Bool { kind == "payment" }
        public var isUnlock: Bool { kind == "unlock" }
    }

    public enum Failure: Error, Equatable { case refused(String) }

    private static func object(_ text: String) -> [String: Any]? {
        (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any]
    }

    private static func number(_ value: Any?) -> Double { (value as? NSNumber)?.doubleValue ?? 0 }

    /// The request, or why it is refused. `now` is the phone's clock in milliseconds.
    public static func parse(_ payload: String, now: Double) -> Result<Request, Failure> {
        guard payload.hasPrefix(prefix) else { return .failure(.refused("Not a Vault confirmation.")) }
        guard let o = object(String(payload.dropFirst(prefix.count))) else { return .failure(.refused("Not a Vault confirmation.")) }
        guard (o["v"] as? NSNumber)?.intValue == 1 else { return .failure(.refused("Unknown confirmation version.")) }
        let kind = o["kind"] as? String ?? ""
        guard ["use", "payment", "unlock"].contains(kind) else { return .failure(.refused("Unknown confirmation kind.")) }
        func s(_ key: String) -> String { o[key] as? String ?? "" }
        let r = Request(kind: kind, itemId: s("itemId"), itemName: s("itemName"), action: s("action"), host: s("host"),
                        merchant: s("merchant"), amount: s("amount"), currency: s("currency"), purpose: s("purpose"),
                        requester: s("requester"), nonce: s("nonce"), fields: o["fields"] as? [String] ?? [],
                        issuedAt: number(o["issuedAt"]), expiresAt: number(o["expiresAt"]))
        guard !r.itemId.isEmpty, r.nonce.count >= 16 else { return .failure(.refused("Incomplete confirmation.")) }
        guard r.expiresAt > r.issuedAt, r.expiresAt - r.issuedAt <= maxTTL else { return .failure(.refused("The confirmation lasts too long.")) }
        guard now <= r.expiresAt + skew, now >= r.issuedAt - skew else { return .failure(.refused("This confirmation has expired.")) }
        if r.isPayment, r.merchant.isEmpty || r.amount.isEmpty || r.currency.count != 3 || r.purpose.isEmpty {
            return .failure(.refused("A payment must say merchant, amount and purpose."))
        }
        return .success(r)
    }

    /// The enrolment challenge: its device id and nonce, or why it is refused.
    public static func parseEnrol(_ challenge: String) -> Result<[String: Any], Failure> {
        guard challenge.hasPrefix(enrolPrefix), let o = object(String(challenge.dropFirst(enrolPrefix.count))) else {
            return .failure(.refused("Not a set-up challenge."))
        }
        guard !(o["deviceId"] as? String ?? "").isEmpty, (o["nonce"] as? String ?? "").count >= 16 else {
            return .failure(.refused("Incomplete set-up challenge."))
        }
        return .success(o)
    }

    /// A request for one field of one item, for one use, that the Vault chip itself started (the only kind it may sign).
    public static func matchesReveal(_ r: Request, itemId: String, itemName: String, action: String, field: String) -> Bool {
        r.kind == "use" && r.itemId == itemId && r.itemName == itemName && r.action == action && r.fields.count == 1
            && (field.isEmpty || r.fields[0] == field)
    }

    /// Who asked, in his words: "helper:abc (chat main)" becomes "A helper".
    public static func who(_ requester: String) -> String {
        if requester == "person" { return "You" }
        if requester.hasPrefix("helper") { return "A helper (\(requester))" }
        if requester.hasPrefix("main") { return "Your main agent" }
        if requester.hasPrefix("routine") { return "A routine" }
        if requester.hasPrefix("phone:") { return "This iPhone" }
        return requester.isEmpty ? "An agent" : requester
    }

    private static func json(_ value: [String: Any]) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: value, options: [.sortedKeys]) else { return "{}" }
        return String(decoding: data, as: UTF8.self)
    }
    public static func approved(nonce: String, signature: String) -> String { json(["decision": "approved", "nonce": nonce, "signature": signature]) }
    public static func declined(_ reason: String) -> String { json(["decision": "declined", "reason": reason]) }
    public static func refused(_ reason: String) -> String { json(["decision": "refused", "reason": reason]) }
    public static func expired() -> String { json(["decision": "expired", "reason": "He did not answer in time."]) }
    public static func enrolled(publicKey: String, signature: String) -> String { json(["decision": "enrolled", "publicKey": publicKey, "signature": signature]) }
}
