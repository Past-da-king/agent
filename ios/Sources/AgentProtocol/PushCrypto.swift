import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif
#if canImport(Security)
import Security
#endif

/// End-to-end encrypted push previews. The node seals the lock-screen words with AES-256-GCM under a 32-byte key this
/// phone made and sent over the paired link (push.register); Apple's push service only carries the sealed blob in the
/// payload's `enc` field. The notification service extension opens it with the same key, read from the App Group.
/// Layout of `enc`: base64 of nonce(12) || ciphertext || tag(16) (CryptoKit's `SealedBox.combined`), plaintext JSON
/// {"t": title, "b": body}.
public enum PushCrypto {
    public static let group = "group.com.past9.agent.ios"
    static let service = "com.past9.agent.push.preview"
    static let account = "key"
    static let defaultsKey = "pushPreviewKey"

    #if canImport(CryptoKit)
    /// Open `enc`. Nil for anything that does not authenticate, so the extension leaves the generic text alone.
    public static func open(_ enc: String, key: Data) -> (title: String, body: String)? {
        guard key.count == 32, let raw = Data(base64Encoded: enc),
              let box = try? AES.GCM.SealedBox(combined: raw),
              let plain = try? AES.GCM.open(box, using: SymmetricKey(data: key)),
              let object = try? JSONSerialization.jsonObject(with: plain) as? [String: Any],
              let title = object["t"] as? String, let body = object["b"] as? String else { return nil }
        return (title, body)
    }

    /// Test and tooling seam: the same seal the node does.
    public static func seal(title: String, body: String, key: Data, nonce: Data? = nil) -> String? {
        guard key.count == 32, let plain = try? JSONSerialization.data(withJSONObject: ["t": title, "b": body], options: [.sortedKeys]) else { return nil }
        let box: AES.GCM.SealedBox?
        if let nonce, let n = try? AES.GCM.Nonce(data: nonce) {
            box = try? AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: n)
        } else {
            box = try? AES.GCM.seal(plain, using: SymmetricKey(data: key))
        }
        return box?.combined?.base64EncodedString()
    }
    #endif

    /// The key shared with the extension, made once on this phone.
    public static func loadOrCreateKey() -> Data {
        if let held = loadKey() { return held }
        var bytes = [UInt8](repeating: 0, count: 32)
        #if canImport(Security)
        if SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) != errSecSuccess {
            for i in bytes.indices { bytes[i] = UInt8.random(in: 0...255) }
        }
        #else
        for i in bytes.indices { bytes[i] = UInt8.random(in: 0...255) }
        #endif
        let key = Data(bytes)
        storeKey(key)
        return key
    }

    public static func loadKey() -> Data? {
        #if canImport(Security)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account,
            kSecAttrAccessGroup as String: group, kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var out: CFTypeRef?
        if SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess, let data = out as? Data, data.count == 32 { return data }
        #endif
        if let text = UserDefaults(suiteName: group)?.string(forKey: defaultsKey), let data = Data(base64Encoded: text), data.count == 32 { return data }
        return nil
    }

    static func storeKey(_ key: Data) {
        #if canImport(Security)
        let item: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account,
            kSecAttrAccessGroup as String: group, kSecValueData as String: key,
            // The extension runs while the phone is locked: readable after the first unlock, never leaves this phone.
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let status = SecItemAdd(item as CFDictionary, nil)
        if status == errSecSuccess { return }
        #endif
        // Keychain sharing unavailable (unsigned simulator build): the App Group container is the next-best shared place.
        UserDefaults(suiteName: group)?.set(key.base64EncodedString(), forKey: defaultsKey)
    }
}
