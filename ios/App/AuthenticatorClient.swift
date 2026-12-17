import AgentProtocol
import CryptoKit
import Foundation
import LocalAuthentication
import Security

/// One Vault account as `vault.totp.list` returns it. Codes tick locally from `code`/`next_code`.
struct AuthenticatorCode: Identifiable {
    let id: String
    let vaultID: String
    let name: String
    let issuer: String
    let account: String
    let digits: Int
    let period: Int
    /// Biometric-locked in the Vault: the list never carries its code, a signed reveal does.
    let locked: Bool
    let rolling: RollingCode

    init?(_ row: [String: Any], received: Date) {
        guard let ref = row["ref"] as? String, !ref.isEmpty,
              let vaultID = row["id"] as? String, !vaultID.isEmpty,
              let name = row["name"] as? String,
              let code = row["code"] as? String,
              let period = row["period"] as? Int, period > 0,
              let digits = row["digits"] as? Int, (6...10).contains(digits),
              let remaining = row["remaining_s"] as? Int, (0...period).contains(remaining),
              Self.valid(code, digits)
        else { return nil }
        let next = row["next_code"] as? String ?? ""
        self.id = ref
        self.vaultID = vaultID
        self.name = name
        self.issuer = row["issuer"] as? String ?? ""
        self.account = row["account"] as? String ?? ""
        self.digits = digits
        self.period = period
        self.locked = code.isEmpty
        rolling = RollingCode(code: code, next: Self.valid(next, digits) ? next : "",
                              received: received, remaining: remaining, period: period)
    }

    /// A row restored from the on-device cache: names only, codes arrive with the next refresh.
    init(cached: Cached) {
        id = cached.ref
        vaultID = cached.id
        name = cached.name
        issuer = cached.issuer
        account = cached.account
        digits = cached.digits
        period = cached.period
        locked = cached.locked
        rolling = RollingCode(code: "", next: "", received: .distantPast, remaining: 0, period: cached.period)
    }

    var cached: Cached {
        Cached(ref: id, id: vaultID, name: name, issuer: issuer, account: account, digits: digits, period: period, locked: locked)
    }

    struct Cached: Codable {
        let ref: String
        let id: String
        let name: String
        let issuer: String
        let account: String
        let digits: Int
        let period: Int
        let locked: Bool
    }

    private static func valid(_ code: String, _ digits: Int) -> Bool {
        code.isEmpty || (code.utf8.count == digits && code.utf8.allSatisfy { (48...57).contains($0) })
    }
}

@MainActor
struct AuthenticatorClient {
    let model: ChatModel

    func list(_ args: [String: Any] = [:]) async throws -> Any {
        try await model.request("vault.totp.list", [args])
    }

    func enrol(showCode: (String) -> Void) async throws {
        let reply = try await model.request("vault.totp.enrol", [[:]])
        let (challenge, nonce) = try checked(reply, action: nil)
        let (signature, publicKey) = try await sign(challenge, reason: "Set up Authenticator on this iPhone", enrol: true)
        try Task.checkCancellation()
        guard let spki = Data(base64Encoded: publicKey) else { throw WireError.invalidResponse }
        let prefix = SHA256.hash(data: spki).prefix(4).reduce(UInt32(0)) { ($0 << 8) | UInt32($1) }
        let code = String(format: "%06u", prefix % 1_000_000)
        showCode(String(code.prefix(3)) + " " + String(code.suffix(3)))
        let result = try await model.request("vault.totp.enrol", [["nonce": nonce, "signature": signature, "publicKey": publicKey]])
        guard (result as? [String: Any])?["enrolled"] as? Bool == true else { throw WireError.invalidResponse }
    }

    func authorize(_ reply: Any, action: String, item: AuthenticatorCode? = nil, newName: String? = nil) async throws -> [String: String] {
        let (challenge, nonce) = try checked(reply, action: action, item: item, newName: newName)
        let reason: String
        switch action {
        case "authenticator-remove": reason = "Remove the code for " + (item?.name ?? "")
        case "authenticator-rename": reason = "Rename the account to " + (newName ?? "")
        default: reason = item.map { "Show the code for " + $0.name } ?? "Show your Authenticator codes"
        }
        let (signature, _) = try await sign(challenge, reason: reason)
        return ["nonce": nonce, "signature": signature]
    }

    /// Saved logins from the Vault: names, sites and usernames only. Passwords never travel in the list.
    func logins() async throws -> Any {
        try await model.request("vault.login.list", [[:]])
    }

    /// One password, only for this enrolled iPhone and only after a fresh Face ID signature over the node's challenge.
    func revealPassword(_ login: LoginEntry) async throws -> String {
        let reply = try await model.request("vault.login.reveal", [["id": login.id]])
        if (reply as? [String: Any])?["needsEnrolment"] as? Bool == true {
            throw WireError.rejected("Link this iPhone first: open Authenticator settings and turn on Vault codes, then try again.")
        }
        let prefix = "agent-vault-gate-v1\n"
        guard let device = model.link?.deviceID,
              let challenge = (reply as? [String: Any])?["challenge"] as? String, challenge.hasPrefix(prefix),
              let fields = try JSONSerialization.jsonObject(with: Data(challenge.dropFirst(prefix.count).utf8)) as? [String: Any],
              fields["v"] as? Int == 1, let nonce = fields["nonce"] as? String, !nonce.isEmpty,
              fields["kind"] as? String == "use", fields["fields"] as? [String] == ["password"],
              fields["action"] as? String == "passwords-reveal",
              fields["requester"] as? String == "phone:" + device,
              fields["itemId"] as? String == login.id else { throw WireError.invalidResponse }
        let (signature, _) = try await sign(challenge, reason: "Show the password for " + login.title)
        try Task.checkCancellation()
        let result = try await model.request("vault.login.reveal", [["id": login.id, "nonce": nonce, "signature": signature]])
        guard let password = (result as? [String: Any])?["password"] as? String else { throw WireError.invalidResponse }
        return password
    }

    private func checked(_ reply: Any, action: String?, item: AuthenticatorCode? = nil, newName: String? = nil) throws -> (String, String) {
        let prefix = action == nil ? "agent-vault-gate-enrol-v1\n" : "agent-vault-gate-v1\n"
        guard let device = model.link?.deviceID,
              let challenge = (reply as? [String: Any])?["challenge"] as? String, challenge.hasPrefix(prefix),
              let fields = try JSONSerialization.jsonObject(with: Data(challenge.dropFirst(prefix.count).utf8)) as? [String: Any],
              fields["v"] as? Int == 1, let nonce = fields["nonce"] as? String, !nonce.isEmpty else {
            throw WireError.invalidResponse
        }
        if let action {
            guard fields["kind"] as? String == "use", fields["host"] as? String == "Authenticator",
                  fields["fields"] as? [String] == ["totp"], fields["action"] as? String == action,
                  fields["requester"] as? String == "phone:" + device,
                  fields["itemId"] as? String == (item?.vaultID ?? "authenticator"),
                  item == nil || fields["itemName"] as? String == item?.name,
                  newName == nil || fields["purpose"] as? String == newName else { throw WireError.invalidResponse }
        } else {
            guard fields["deviceId"] as? String == device else { throw WireError.invalidResponse }
        }
        return (challenge, nonce)
    }

    private func sign(_ challenge: String, reason: String, enrol: Bool = false) async throws -> (String, String) {
        guard let device = model.link?.deviceID else { throw WireError.disconnected }
        let auth = LAContext()
        return try await withTaskCancellationHandler {
            let job = Task.detached {
                try Self.sign(challenge, reason: reason, device: device, enrol: enrol, auth: auth)
            }
            return try await job.value
        } onCancel: {
            auth.invalidate()
        }
    }

    private nonisolated static func sign(_ challenge: String, reason: String, device: String,
                                         enrol: Bool, auth: LAContext) throws -> (String, String) {
        defer { auth.invalidate() }
        auth.localizedReason = reason
        auth.localizedFallbackTitle = ""
        auth.touchIDAuthenticationAllowableReuseDuration = 0
        guard auth.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil) else {
            throw WireError.rejected("Set up Face ID in Settings to use Authenticator.")
        }

        let tag = Data(("com.past9.agent.authenticator." + device).utf8)
        let keyMatch: [String: Any] = [
            kSecClass as String: kSecClassKey,
            kSecAttrApplicationTag as String: tag,
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeyClass as String: kSecAttrKeyClassPrivate,
            kSecUseAuthenticationContext as String: auth,
            kSecReturnRef as String: true
        ]
        var match: CFTypeRef?
        let status = SecItemCopyMatching(keyMatch as CFDictionary, &match)
        let key: SecKey
        if status == errSecSuccess, let match {
            key = match as! SecKey
        } else {
            guard status == errSecItemNotFound, enrol,
                  let access = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly,
                                                                [.privateKeyUsage, .biometryCurrentSet], nil),
                  let created = SecKeyCreateRandomKey([
                    kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
                    kSecAttrKeySizeInBits as String: 256,
                    kSecAttrTokenID as String: kSecAttrTokenIDSecureEnclave,
                    kSecPrivateKeyAttrs as String: [
                        kSecAttrIsPermanent as String: true,
                        kSecAttrApplicationTag as String: tag,
                        kSecAttrAccessControl as String: access,
                        kSecUseAuthenticationContext as String: auth
                    ]
                  ] as CFDictionary, nil) else {
                throw WireError.rejected("The Authenticator key is unavailable on this iPhone.")
            }
            key = created
        }
        var error: Unmanaged<CFError>?
        guard let signature = SecKeyCreateSignature(key, .ecdsaSignatureMessageX962SHA256,
                                                     Data(challenge.utf8) as CFData, &error) else {
            if let error { throw error.takeRetainedValue() as Error }
            throw WireError.invalidResponse
        }
        guard enrol else { return ((signature as Data).base64EncodedString(), "") }
        guard let publicKey = SecKeyCopyPublicKey(key),
              let point = SecKeyCopyExternalRepresentation(publicKey, nil) as Data?,
              point.count == 65, point.first == 4 else { throw WireError.invalidResponse }
        let prefix: [UInt8] = [0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
                               0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00]
        return ((signature as Data).base64EncodedString(), (Data(prefix) + point).base64EncodedString())
    }
}
