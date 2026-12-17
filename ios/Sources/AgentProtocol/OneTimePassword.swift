import CryptoKit
import Foundation

// Authenticator logic that needs no UI: RFC 4648 Base32, RFC 6238 TOTP, otpauth:// links and
// Google Authenticator otpauth-migration:// exports. Kept here so `swift test` covers it.

public enum Base32 {
    private static let alphabet = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".utf8)
    private static let lookup: [UInt8: UInt8] = {
        var table = [UInt8: UInt8]()
        for (index, char) in alphabet.enumerated() { table[char] = UInt8(index) }
        return table
    }()

    /// Decodes a setup key the way people type it: any case, spaces, hyphens and padding ignored.
    /// Returns nil for any other character or an empty key.
    public static func decode(_ text: String) -> Data? {
        var buffer: UInt32 = 0
        var bits = 0
        var output = [UInt8]()
        for raw in text.uppercased().utf8 {
            if raw == 0x20 || raw == 0x2D || raw == 0x3D || raw == 0x09 || raw == 0x0A || raw == 0x0D { continue }
            guard let value = lookup[raw] else { return nil }
            buffer = (buffer << 5) | UInt32(value)
            bits += 5
            if bits >= 8 {
                bits -= 8
                output.append(UInt8((buffer >> UInt32(bits)) & 0xFF))
            }
        }
        return output.isEmpty ? nil : Data(output)
    }

    public static func encode(_ data: Data) -> String {
        var buffer: UInt32 = 0
        var bits = 0
        var output = [UInt8]()
        for byte in data {
            buffer = (buffer << 8) | UInt32(byte)
            bits += 8
            while bits >= 5 {
                bits -= 5
                output.append(alphabet[Int((buffer >> UInt32(bits)) & 31)])
            }
        }
        if bits > 0 { output.append(alphabet[Int((buffer << UInt32(5 - bits)) & 31)]) }
        return String(decoding: output, as: UTF8.self)
    }
}

public enum OTPAlgorithm: String, Codable, CaseIterable, Sendable {
    case sha1 = "SHA1", sha256 = "SHA256", sha512 = "SHA512"

    public var label: String {
        switch self {
        case .sha1: "SHA-1"
        case .sha256: "SHA-256"
        case .sha512: "SHA-512"
        }
    }

    init?(loose: String) {
        let key = loose.uppercased().replacingOccurrences(of: "-", with: "")
        guard let value = OTPAlgorithm(rawValue: key) else { return nil }
        self = value
    }
}

public enum TOTP {
    public static func code(secret: Data, time: Date, algorithm: OTPAlgorithm = .sha1, digits: Int = 6, period: Int = 30) -> String {
        let seconds = max(0, time.timeIntervalSince1970)
        let counter = UInt64(seconds) / UInt64(max(1, period))
        return code(secret: secret, counter: counter, algorithm: algorithm, digits: digits)
    }

    public static func code(secret: Data, counter: UInt64, algorithm: OTPAlgorithm, digits: Int) -> String {
        var big = counter.bigEndian
        let message = withUnsafeBytes(of: &big) { Data($0) }
        let key = SymmetricKey(data: secret)
        let mac: [UInt8]
        switch algorithm {
        case .sha1: mac = Array(HMAC<Insecure.SHA1>.authenticationCode(for: message, using: key))
        case .sha256: mac = Array(HMAC<SHA256>.authenticationCode(for: message, using: key))
        case .sha512: mac = Array(HMAC<SHA512>.authenticationCode(for: message, using: key))
        }
        let offset = Int(mac[mac.count - 1] & 0x0F)
        let binary = (UInt32(mac[offset] & 0x7F) << 24) | (UInt32(mac[offset + 1]) << 16)
            | (UInt32(mac[offset + 2]) << 8) | UInt32(mac[offset + 3])
        let width = min(max(digits, 6), 9)
        var modulus: UInt32 = 1
        for _ in 0..<width { modulus *= 10 }
        let value = String(binary % modulus)
        return String(repeating: "0", count: max(0, width - value.count)) + value
    }

    /// Seconds left in the period containing `time`, in (0, period].
    public static func remaining(at time: Date, period: Int) -> Double {
        let length = Double(max(1, period))
        let into = time.timeIntervalSince1970.truncatingRemainder(dividingBy: length)
        return length - into
    }
}

public struct OTPAccount: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    public var issuer: String
    public var account: String
    public var secret: Data
    public var algorithm: OTPAlgorithm
    public var digits: Int
    public var period: Int

    public init(id: String = UUID().uuidString, issuer: String, account: String, secret: Data,
                algorithm: OTPAlgorithm = .sha1, digits: Int = 6, period: Int = 30) {
        self.id = id
        self.issuer = issuer.trimmingCharacters(in: .whitespacesAndNewlines)
        self.account = account.trimmingCharacters(in: .whitespacesAndNewlines)
        self.secret = secret
        self.algorithm = algorithm
        self.digits = digits
        self.period = period
    }

    public func code(at time: Date) -> String {
        TOTP.code(secret: secret, time: time, algorithm: algorithm, digits: digits, period: period)
    }

    public func remaining(at time: Date) -> Double { TOTP.remaining(at: time, period: period) }

    /// Issuer plus account, case- and space-insensitive, for spotting the same login twice.
    public var matchKey: String { Self.matchKey(issuer: issuer, account: account) }

    public static func matchKey(issuer: String, account: String) -> String {
        func clean(_ text: String) -> String {
            text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        }
        return clean(issuer) + "\u{1F}" + clean(account)
    }

    /// A standard otpauth link for this account. It contains the secret: never log it.
    public var uri: String {
        let label = issuer.isEmpty ? account : issuer + ":" + account
        var query = ["secret=" + Base32.encode(secret)]
        if !issuer.isEmpty { query.append("issuer=" + Self.escape(issuer)) }
        query.append("algorithm=" + algorithm.rawValue)
        query.append("digits=" + String(digits))
        query.append("period=" + String(period))
        return "otpauth://totp/" + Self.escape(label, keep: ":@") + "?" + query.joined(separator: "&")
    }

    static func escape(_ text: String, keep: String = "") -> String {
        var allowed = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        allowed.insert(charactersIn: keep)
        return text.addingPercentEncoding(withAllowedCharacters: allowed) ?? text
    }
}

public enum OTPImportError: Error, Equatable, Sendable {
    case notAuthenticator
    case counterBased
    case missingSecret
    case invalidSecret
    case unsupportedAlgorithm
    case unsupportedDigits
    case unsupportedPeriod
    case damagedExport
    case emptyExport

    /// Copy shown inside the scanner and add sheets. Says what happened and what to do next.
    public var message: String {
        switch self {
        case .notAuthenticator: "That QR code isn't a sign-in code. Look for the one shown when you turn on an authenticator app."
        case .counterBased: "This site uses counter codes (HOTP). Choose its time-based option instead."
        case .missingSecret: "This QR code has no setup key in it. Ask the site to show a new one."
        case .invalidSecret: "The setup key in this QR code is damaged. Ask the site to show a new one."
        case .unsupportedAlgorithm: "This code uses an algorithm Authenticator doesn't support."
        case .unsupportedDigits: "Codes must be 6, 7 or 8 digits long."
        case .unsupportedPeriod: "This code refreshes at an interval Authenticator doesn't support."
        case .damagedExport: "This export QR code couldn't be read. Export it again and rescan."
        case .emptyExport: "This export has no time-based accounts in it."
        }
    }
}

public struct OTPImport: Equatable, Sendable {
    public var accounts: [OTPAccount]
    /// Counter-based (HOTP) entries in a migration export that were left behind.
    public var skipped: Int
    /// For a multi-QR Google export: this batch (zero-based) and how many there are.
    public var batch: Int
    public var batches: Int
}

public enum OTPAuthLink {
    public static let periods = 1...3600
    public static let digitRange = 6...8

    /// True when the text at least claims to be a setup or export link, so the scanner can
    /// tell "wrong kind of QR" apart from "right kind, but damaged".
    public static func looksLikeLink(_ text: String) -> Bool {
        let lower = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return lower.hasPrefix("otpauth://") || lower.hasPrefix("otpauth-migration://")
    }

    public static func parse(_ text: String) throws -> OTPImport {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        // Some generators leave spaces in labels; URLComponents rejects those.
        let sanitized = trimmed.replacingOccurrences(of: " ", with: "%20")
        guard let link = URLComponents(string: sanitized), let scheme = link.scheme?.lowercased() else {
            throw OTPImportError.notAuthenticator
        }
        let host = link.host?.lowercased() ?? ""
        switch (scheme, host) {
        case ("otpauth", "totp"):
            return OTPImport(accounts: [try account(link)], skipped: 0, batch: 0, batches: 1)
        case ("otpauth", "hotp"):
            throw OTPImportError.counterBased
        case ("otpauth-migration", "offline"):
            return try migration(link)
        default:
            throw OTPImportError.notAuthenticator
        }
    }

    private static func account(_ link: URLComponents) throws -> OTPAccount {
        var values = [String: String]()
        for item in link.queryItems ?? [] where values[item.name.lowercased()] == nil {
            values[item.name.lowercased()] = item.value ?? ""
        }
        guard let rawSecret = values["secret"], !rawSecret.isEmpty else { throw OTPImportError.missingSecret }
        guard let secret = Base32.decode(rawSecret) else { throw OTPImportError.invalidSecret }

        var algorithm = OTPAlgorithm.sha1
        if let name = values["algorithm"], !name.isEmpty {
            guard let chosen = OTPAlgorithm(loose: name) else { throw OTPImportError.unsupportedAlgorithm }
            algorithm = chosen
        }
        var digits = 6
        if let text = values["digits"], !text.isEmpty {
            guard let value = Int(text), digitRange.contains(value) else { throw OTPImportError.unsupportedDigits }
            digits = value
        }
        var period = 30
        if let text = values["period"], !text.isEmpty {
            guard let value = Int(text), periods.contains(value) else { throw OTPImportError.unsupportedPeriod }
            period = value
        }

        var label = link.path
        if label.hasPrefix("/") { label.removeFirst() }
        let (prefix, name) = split(label)
        let issuer = values["issuer"].flatMap { $0.isEmpty ? nil : $0 } ?? prefix
        return OTPAccount(issuer: issuer, account: name, secret: secret, algorithm: algorithm, digits: digits, period: period)
    }

    /// "Issuer:account" → ("Issuer", "account"); "account" → ("", "account").
    static func split(_ label: String) -> (String, String) {
        guard let colon = label.firstIndex(of: ":") else {
            return ("", label.trimmingCharacters(in: .whitespaces))
        }
        return (String(label[..<colon]).trimmingCharacters(in: .whitespaces),
                String(label[label.index(after: colon)...]).trimmingCharacters(in: .whitespaces))
    }

    private static func migration(_ link: URLComponents) throws -> OTPImport {
        guard let raw = link.queryItems?.first(where: { $0.name.lowercased() == "data" })?.value, !raw.isEmpty,
              let data = base64(raw) else { throw OTPImportError.damagedExport }
        return try MigrationPayload.decode(data)
    }

    /// Accepts standard or URL-safe Base64, padded or not, with "+" possibly turned into a space.
    static func base64(_ text: String) -> Data? {
        var value = text.replacingOccurrences(of: " ", with: "+")
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        if value.contains("%") { value = value.removingPercentEncoding ?? value }
        value = value.trimmingCharacters(in: CharacterSet(charactersIn: "="))
        let remainder = value.count % 4
        if remainder == 1 { return nil }
        if remainder > 0 { value += String(repeating: "=", count: 4 - remainder) }
        return Data(base64Encoded: value)
    }
}

/// Google Authenticator's export format: protobuf `MigrationPayload` with repeated `OtpParameters`.
public enum MigrationPayload {
    public static func decode(_ data: Data) throws -> OTPImport {
        var reader = ProtoReader(Array(data))
        var accounts = [OTPAccount]()
        var skipped = 0
        var batchSize = 1
        var batchIndex = 0
        while !reader.done {
            let (field, wire) = try reader.key()
            switch (field, wire) {
            case (1, 2):
                let entry = try reader.bytes()
                if let account = try parameters(entry) { accounts.append(account) } else { skipped += 1 }
            case (3, 0): batchSize = Int(clamping: try reader.varint())
            case (4, 0): batchIndex = Int(clamping: try reader.varint())
            default: try reader.skip(wire)
            }
        }
        guard !accounts.isEmpty else { throw skipped > 0 ? OTPImportError.counterBased : OTPImportError.emptyExport }
        return OTPImport(accounts: accounts, skipped: skipped, batch: batchIndex, batches: max(1, batchSize))
    }

    /// nil means a valid entry this app does not take (HOTP).
    private static func parameters(_ bytes: [UInt8]) throws -> OTPAccount? {
        var reader = ProtoReader(bytes)
        var secret = Data()
        var name = ""
        var issuer = ""
        var algorithm = OTPAlgorithm.sha1
        var digits = 6
        var type: UInt64 = 2
        while !reader.done {
            let (field, wire) = try reader.key()
            switch (field, wire) {
            case (1, 2): secret = Data(try reader.bytes())
            case (2, 2): name = String(decoding: try reader.bytes(), as: UTF8.self)
            case (3, 2): issuer = String(decoding: try reader.bytes(), as: UTF8.self)
            case (4, 0):
                switch try reader.varint() {
                case 2: algorithm = .sha256
                case 3: algorithm = .sha512
                case 0, 1: algorithm = .sha1
                default: throw OTPImportError.unsupportedAlgorithm
                }
            case (5, 0): digits = try reader.varint() == 2 ? 8 : 6
            case (6, 0): type = try reader.varint()
            default: try reader.skip(wire)
            }
        }
        if type == 1 { return nil }
        guard !secret.isEmpty else { throw OTPImportError.missingSecret }
        var account = name
        let (prefix, rest) = OTPAuthLink.split(name)
        if !prefix.isEmpty && (issuer.isEmpty || prefix.caseInsensitiveCompare(issuer) == .orderedSame) {
            if issuer.isEmpty { issuer = prefix }
            account = rest
        }
        return OTPAccount(issuer: issuer, account: account, secret: secret, algorithm: algorithm, digits: digits)
    }
}

struct ProtoReader {
    private let buffer: [UInt8]
    private var index = 0
    init(_ bytes: [UInt8]) { buffer = bytes }
    var done: Bool { index >= buffer.count }

    mutating func varint() throws -> UInt64 {
        var result: UInt64 = 0
        var shift: UInt64 = 0
        while true {
            guard index < buffer.count, shift < 64 else { throw OTPImportError.damagedExport }
            let byte = buffer[index]
            index += 1
            result |= UInt64(byte & 0x7F) << shift
            if byte & 0x80 == 0 { return result }
            shift += 7
        }
    }

    mutating func key() throws -> (Int, Int) {
        let raw = try varint()
        guard raw >> 3 > 0, raw >> 3 < UInt64(Int32.max) else { throw OTPImportError.damagedExport }
        return (Int(raw >> 3), Int(raw & 7))
    }

    mutating func bytes() throws -> [UInt8] {
        let length = try varint()
        guard length <= UInt64(buffer.count - index) else { throw OTPImportError.damagedExport }
        let end = index + Int(length)
        defer { index = end }
        return Array(buffer[index..<end])
    }

    mutating func skip(_ wire: Int) throws {
        switch wire {
        case 0: _ = try varint()
        case 1: try advance(8)
        case 2: _ = try bytes()
        case 5: try advance(4)
        default: throw OTPImportError.damagedExport
        }
    }

    private mutating func advance(_ count: Int) throws {
        guard buffer.count - index >= count else { throw OTPImportError.damagedExport }
        index += count
    }
}

/// A Vault code pair as the node sends it: the current code, the one after it, and when the
/// current one ends. Lets the phone keep ticking between refreshes without the secret.
public struct RollingCode: Equatable, Sendable {
    public let code: String
    public let next: String
    public let expiry: Date
    public let period: Int

    public init(code: String, next: String, received: Date, remaining: Int, period: Int) {
        self.code = code
        self.next = next
        self.period = max(1, period)
        expiry = received.addingTimeInterval(Double(remaining))
    }

    /// The code to show at `time` and when it stops being valid, or nil once both have expired.
    public func value(at time: Date) -> (code: String, ends: Date)? {
        if time < expiry {
            if code.isEmpty { return nil }
            return (code: code, ends: expiry)
        }
        let after = expiry.addingTimeInterval(Double(period))
        if time < after, !next.isEmpty { return (code: next, ends: after) }
        return nil
    }

    /// When to ask the node for a fresh pair: just after the current code rolls over, which
    /// leaves a whole period (showing `next`) to get an answer before anything goes blank.
    public var refreshAt: Date { expiry.addingTimeInterval(1) }
}
