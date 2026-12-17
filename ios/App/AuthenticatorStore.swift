import AgentProtocol
import Foundation
import LocalAuthentication
import Security

/// An account whose secret lives on this iPhone. Codes are made here, so it works offline.
struct SavedAccount: Codable, Identifiable, Equatable {
    var otp: OTPAccount
    var label: String?
    var added: Date
    /// Fingerprints of the nodes whose Vault already holds this account.
    var savedTo: [String]
    var id: String { otp.id }
}

/// The code on screen right now and when it stops working.
struct LiveCode: Equatable {
    let code: String
    let ends: Date
    let period: Int
}

/// One row in the list: an account on this iPhone, in the Vault, or both (matched by issuer and account).
struct AuthEntry: Identifiable {
    let id: String
    let local: SavedAccount?
    let vault: AuthenticatorCode?

    var title: String {
        if let name = vault?.name, !name.isEmpty { return name }
        if let label = local?.label, !label.isEmpty { return label }
        let issuer = local?.otp.issuer ?? ""
        return issuer.isEmpty ? (local?.otp.account ?? "Account") : issuer
    }

    var subtitle: String {
        let account = local?.otp.account ?? vault?.account ?? ""
        return account == title ? "" : account
    }

    var brand: String {
        let issuer = local?.otp.issuer ?? vault?.issuer ?? ""
        return issuer.isEmpty ? title : issuer
    }

    /// Only Vault rows the node keeps biometric-locked need a signed reveal.
    var needsProof: Bool { local == nil && vault?.locked == true }

    func live(at now: Date, revealed: AuthenticatorCode?) -> LiveCode? {
        if let otp = local?.otp {
            return LiveCode(code: otp.code(at: now), ends: now.addingTimeInterval(otp.remaining(at: now)), period: otp.period)
        }
        guard let row = revealed ?? vault, let value = row.rolling.value(at: now) else { return nil }
        return LiveCode(code: value.code, ends: value.ends, period: row.period)
    }

    func matches(_ term: String) -> Bool {
        [title, subtitle, brand].contains { $0.localizedCaseInsensitiveContains(term) }
    }
}

enum AuthenticatorKeychain {
    private static let service = "com.past9.agent.ios.authenticator"

    static func load<Value: Decodable>(_ key: String, as type: Value.Type) -> Value? {
        var query = base(key)
        query[kSecReturnData as String] = true
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess, let data = item as? Data else { return nil }
        return try? JSONDecoder().decode(type, from: data)
    }

    static func save<Value: Encodable>(_ value: Value, _ key: String) throws {
        let data = try JSONEncoder().encode(value)
        let update = SecItemUpdate(base(key) as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if update == errSecSuccess { return }
        guard update == errSecItemNotFound else { throw WireError.credentialStore }
        var query = base(key)
        query[kSecValueData as String] = data
        query[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(query as CFDictionary, nil) == errSecSuccess else { throw WireError.credentialStore }
    }

    private static func base(_ key: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: key]
    }
}

enum DeviceUnlock {
    /// Face ID (or Touch ID) with the passcode as fallback. True when the device has no passcode at
    /// all, because there is nothing to check against and locking the user out helps no one.
    static func verify(_ reason: String) async -> Bool {
        let context = LAContext()
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) else { return true }
        return (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)) ?? false
    }

    static var available: Bool { LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) }

    /// Biometry never changes while the app runs, so read it once. Cards render every second.
    static let name: String = {
        switch biometry {
        case .faceID: return "Face ID"
        case .touchID: return "Touch ID"
        case .opticID: return "Optic ID"
        default: return "your passcode"
        }
    }()

    static let symbol: String = {
        switch biometry {
        case .touchID: return "touchid"
        case .opticID: return "opticid"
        default: return "faceid"
        }
    }()

    private static var biometry: LABiometryType {
        let context = LAContext()
        _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
        return context.biometryType
    }
}

@MainActor
final class AuthenticatorStore: ObservableObject {
    static let shared = AuthenticatorStore()
    static let lockKey = "authenticator.requireUnlock"

    enum VaultStatus: Equatable { case idle, loading, live, offline, outdated, failed }

    @Published private(set) var saved: [SavedAccount]
    @Published private(set) var vault: [AuthenticatorCode] = []
    @Published private(set) var revealed: [String: AuthenticatorCode] = [:]
    @Published private(set) var status = VaultStatus.idle
    @Published private(set) var fresh: Set<String> = []
    /// Shown while a first-time Authenticator enrollment waits for approval on another device.
    @Published private(set) var setupCode: String?
    @Published private(set) var syncing = false

    private var node: String?
    private var fixture = false
    private var inFlight = false

    private init() {
        saved = AuthenticatorKeychain.load("accounts", as: [SavedAccount].self) ?? []
    }

    var entries: [AuthEntry] {
        var unmatched = saved
        var rows = [AuthEntry]()
        for row in vault {
            let key = OTPAccount.matchKey(issuer: row.issuer, account: row.account)
            let blank = row.issuer.isEmpty && row.account.isEmpty
            let index: Int? = blank ? nil : unmatched.firstIndex(where: { $0.otp.matchKey == key })
            rows.append(AuthEntry(id: row.id, local: index.map { unmatched[$0] }, vault: row))
            if let index { unmatched.remove(at: index) }
        }
        rows += unmatched.map { AuthEntry(id: "local-" + $0.id, local: $0, vault: nil) }
        return rows.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
    }

    var pending: Int {
        guard let node else { return 0 }
        return saved.filter { !$0.savedTo.contains(node) }.count
    }

    /// When the list should next ask the node for codes.
    var nextRefresh: Date {
        switch status {
        case .offline, .outdated: return .now.addingTimeInterval(60)
        case .failed: return .now.addingTimeInterval(8)
        default:
            let due = vault.filter { !$0.locked }.map(\.rolling.refreshAt).min()
            return due ?? .now.addingTimeInterval(30)
        }
    }

    /// Binds the store to the node the phone is paired with. Vault rows from another node never show.
    func attach(_ model: ChatModel) {
        if model.fixture {
            #if DEBUG
            if !fixture { loadFixture() }
            #endif
            return
        }
        let current = model.link?.fingerprint
        guard current != node else { return }
        node = current
        revealed = [:]
        let cached = current.flatMap { AuthenticatorKeychain.load("vault." + $0, as: [AuthenticatorCode.Cached].self) } ?? []
        vault = cached.map(AuthenticatorCode.init(cached:))
        status = .idle
    }

    func refresh(_ model: ChatModel) async {
        guard !fixture, !inFlight else { return }
        attach(model)
        guard model.online, let node else { status = .offline; return }
        inFlight = true
        defer { inFlight = false }
        if vault.isEmpty { status = .loading }
        await loadVault(model, node: node)
        if await sync(model, node: node) { await loadVault(model, node: node) }
    }

    private func loadVault(_ model: ChatModel, node: String) async {
        do {
            let received = Date()
            let reply = try await model.request("vault.totp.list", [["paired": true]])
            guard node == self.node else { return }
            guard let rows = reply as? [[String: Any]] else {
                // Nodes before 0.2.204 answer with a challenge instead of codes.
                status = reply is [String: Any] ? .outdated : .failed
                return
            }
            vault = rows.compactMap { AuthenticatorCode($0, received: received) }
            revealed = revealed.filter { $0.value.rolling.value(at: .now) != nil }
            status = .live
            try? AuthenticatorKeychain.save(vault.map(\.cached), "vault." + node)
        } catch {
            guard node == self.node else { return }
            status = model.online ? .failed : .offline
        }
    }

    /// Best effort: copies accounts added on this iPhone into the node's Vault. Returns true if any were sent.
    private func sync(_ model: ChatModel, node: String) async -> Bool {
        let known = Set(vault.map { OTPAccount.matchKey(issuer: $0.issuer, account: $0.account) })
        var sent = false
        syncing = true
        defer { syncing = false }
        for item in saved where !item.savedTo.contains(node) {
            if !known.contains(item.otp.matchKey) {
                // The argument carries the secret. It is never logged.
                guard let reply = try? await model.request("vault.totp.add", [["paired": true, "uri": item.otp.uri] as [String: Any]]),
                      (reply as? [String: Any])?["ref"] is String || reply is [[String: Any]] else { break }
                sent = true
            }
            guard node == self.node, let index = saved.firstIndex(where: { $0.id == item.id }) else { break }
            saved[index].savedTo.append(node)
            persist()
        }
        return sent
    }

    /// Adds or updates accounts on this iPhone, then copies them to the Vault in the background.
    @discardableResult
    func add(_ accounts: [OTPAccount], model: ChatModel) throws -> [String] {
        var next = saved
        var ids = [String]()
        for var account in accounts {
            if let index = next.firstIndex(where: { $0.otp.matchKey == account.matchKey }) {
                account.id = next[index].otp.id
                next[index].otp = account
                next[index].savedTo = []
            } else {
                next.append(SavedAccount(otp: account, label: nil, added: .now, savedTo: []))
            }
            ids.append(account.id)
        }
        if !fixture { try AuthenticatorKeychain.save(next, "accounts") }
        saved = next
        let entryIDs = entries.filter { ids.contains($0.local?.id ?? "") }.map(\.id)
        fresh.formUnion(entryIDs)
        Task {
            try? await Task.sleep(for: .seconds(4))
            fresh.subtract(entryIDs)
        }
        Task { await refresh(model) }
        return entryIDs
    }

    func reveal(_ entry: AuthEntry, model: ChatModel) async throws {
        guard let item = entry.vault else { return }
        let requested = Date()
        let result = try await signed(model, method: "vault.totp.list", args: ["ref": item.id], action: "authenticator-list", item: item)
        guard let rows = result as? [[String: Any]], rows.count == 1,
              let row = rows.first.flatMap({ AuthenticatorCode($0, received: requested) }), row.id == item.id else {
            throw WireError.invalidResponse
        }
        revealed[item.id] = row
    }

    func rename(_ entry: AuthEntry, to name: String, model: ChatModel) async throws {
        if let item = entry.vault, !fixture {
            let result = try await signed(model, method: "vault.totp.rename", args: ["ref": item.id, "name": name],
                                          action: "authenticator-rename", item: item, newName: name)
            guard (result as? [String: Any])?["ref"] as? String == item.id else { throw WireError.invalidResponse }
        }
        if let local = entry.local, let index = saved.firstIndex(where: { $0.id == local.id }) {
            var next = saved
            next[index].label = name
            if !fixture { try AuthenticatorKeychain.save(next, "accounts") }
            saved = next
        }
        if fixture, let item = entry.vault, let index = vault.firstIndex(where: { $0.id == item.id }) {
            let row = item.cached
            vault[index] = AuthenticatorCode(cached: AuthenticatorCode.Cached(
                ref: row.ref, id: row.id, name: name, issuer: row.issuer, account: row.account,
                digits: row.digits, period: row.period, locked: row.locked))
        }
        if entry.vault != nil, !fixture { await refresh(model) }
    }

    func remove(_ entry: AuthEntry, model: ChatModel) async throws {
        if let item = entry.vault {
            if !fixture {
                let result = try await signed(model, method: "vault.totp.remove", args: ["ref": item.id],
                                              action: "authenticator-remove", item: item)
                guard (result as? [String: Any])?["ref"] as? String == item.id else { throw WireError.invalidResponse }
            }
            vault.removeAll { $0.id == item.id }
            revealed[item.id] = nil
            if let node, !fixture { try? AuthenticatorKeychain.save(vault.map(\.cached), "vault." + node) }
        }
        if let local = entry.local {
            let next = saved.filter { $0.id != local.id }
            if !fixture { try AuthenticatorKeychain.save(next, "accounts") }
            saved = next
        }
    }

    /// Codes revealed with a signed proof never outlive the screen being in front.
    func forgetRevealed() { revealed = [:] }

    /// Item-bound proof from build 12: challenge, Secure Enclave signature, then the signed call.
    /// A phone that has never enrolled is enrolled first, showing the setup code while it waits.
    private func signed(_ model: ChatModel, method: String, args: [String: String], action: String,
                        item: AuthenticatorCode, newName: String? = nil) async throws -> Any {
        let client = AuthenticatorClient(model: model)
        var reply = try await model.request(method, [args])
        if (reply as? [String: Any])?["needsEnrolment"] as? Bool == true {
            defer { setupCode = nil }
            try await client.enrol { setupCode = $0 }
            try Task.checkCancellation()
            reply = try await model.request(method, [args])
        }
        try Task.checkCancellation()
        var proof = args
        proof.merge(try await client.authorize(reply, action: action, item: item, newName: newName)) { _, signed in signed }
        try Task.checkCancellation()
        return try await model.request(method, [proof])
    }

    private func persist() {
        guard !fixture else { return }
        try? AuthenticatorKeychain.save(saved, "accounts")
    }

    #if DEBUG
    private func loadFixture() {
        fixture = true
        node = "fixture"
        status = .live
        let args = ProcessInfo.processInfo.arguments
        guard !args.contains("--preview-auth-empty") else { saved = []; vault = []; return }
        let now = Date()
        func row(_ ref: String, _ name: String, _ issuer: String, _ account: String, _ code: String, _ next: String, _ left: Int) -> AuthenticatorCode? {
            AuthenticatorCode(["ref": ref, "id": "fixture-" + ref, "name": name, "issuer": issuer, "account": account,
                               "code": code, "next_code": next, "digits": 6, "period": 30, "remaining_s": left], received: now)
        }
        vault = [
            row("example-github", "GitHub", "GitHub", "demo@example.com", "024891", "551203", 24),
            row("example-bank", "Business banking", "Bank", "Treasury", "", "", 24),
            row("example-aws", "AWS root", "Amazon Web Services", "ops@example.com", "730115", "118042", 4),
        ].compactMap { $0 }
        func local(_ issuer: String, _ account: String, _ key: String, synced: Bool) -> SavedAccount {
            SavedAccount(otp: OTPAccount(issuer: issuer, account: account, secret: Base32.decode(key) ?? Data([1])),
                         label: nil, added: now, savedTo: synced ? ["fixture"] : [])
        }
        saved = [
            local("Google", "demo@example.com", "JBSWY3DPEHPK3PXP", synced: true),
            local("Cloudflare", "studio@example.com", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", synced: true),
            local("Stripe", "billing@example.com", "MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U", synced: false),
        ]
    }
    #endif
}
