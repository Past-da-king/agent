import AgentProtocol
import CryptoKit
import LocalAuthentication
import Security
import SwiftUI

/// The key that confirms locked Vault uses: EC P-256 in the Secure Enclave, usable only after Face ID for each single
/// signature, and dropped by iOS when a new face or fingerprint is enrolled. Same protocol as Android's Keystore key.
enum VaultGateKey {
    private static let service = "com.past9.agent.ios.vaultgate"
    private static let account = "p256-v1"

    struct Failure: LocalizedError { let errorDescription: String? }

    static var available: Bool { SecureEnclave.isAvailable }

    private static var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }

    private static func load() -> Data? {
        var q = query
        q[kSecReturnData as String] = true
        var item: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &item) == errSecSuccess else { return nil }
        return item as? Data
    }

    static func exists() -> Bool { load() != nil }

    static func delete() { SecItemDelete(query as CFDictionary) }

    /// A new key replacing any old one. Returns its public key, SubjectPublicKeyInfo DER.
    static func create() throws -> Data {
        guard available else { throw Failure(errorDescription: "This iPhone has no Secure Enclave to hold the key.") }
        delete()
        var error: Unmanaged<CFError>?
        guard let access = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly,
                                                           [.privateKeyUsage, .biometryCurrentSet], &error) else {
            throw Failure(errorDescription: "Face ID must be set up on this iPhone to hold the key.")
        }
        let key = try SecureEnclave.P256.Signing.PrivateKey(accessControl: access)
        var q = query
        q[kSecValueData as String] = key.dataRepresentation
        q[kSecAttrAccessible as String] = kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
        guard SecItemAdd(q as CFDictionary, nil) == errSecSuccess else { throw Failure(errorDescription: "The key could not be saved.") }
        return key.publicKey.derRepresentation
    }

    /// SHA256withECDSA, DER, base64, over the exact text. Face ID is asked by the Secure Enclave for this one signature.
    static func sign(_ text: String, reason: String) async throws -> String {
        guard let stored = load() else { throw Failure(errorDescription: "No confirmation key on this iPhone. Set it up again in Settings > Vault on the computer.") }
        return try await Task.detached(priority: .userInitiated) {
            let context = LAContext()
            context.localizedReason = reason
            let key = try SecureEnclave.P256.Signing.PrivateKey(dataRepresentation: stored, authenticationContext: context)
            return try key.signature(for: Data(text.utf8)).derRepresentation.base64EncodedString()
        }.value
    }

    /// Six digits from the public key, grouped 3 3: the same on the computer's screen.
    static func code(_ spki: Data) -> String {
        let digest = Array(SHA256.hash(data: spki))
        let n = (UInt32(digest[0]) << 24 | UInt32(digest[1]) << 16 | UInt32(digest[2]) << 8 | UInt32(digest[3])) % 1_000_000
        let six = String(format: "%06d", n)
        return String(six.prefix(3)) + " " + String(six.suffix(3))
    }
}

/// One thing waiting for his face: the node's request, and the way back to it.
final class GatePending: ObservableObject, Identifiable {
    let id = UUID()
    let payload: String
    let request: VaultGateLogic.Request?
    let challenge: [String: Any]?
    @Published var code: String?
    @Published var note = ""
    @Published var working = false
    private var continuation: CheckedContinuation<String, Never>?

    init(payload: String, request: VaultGateLogic.Request?, challenge: [String: Any]?, continuation: CheckedContinuation<String, Never>) {
        self.payload = payload; self.request = request; self.challenge = challenge; self.continuation = continuation
    }

    var isEnrol: Bool { request == nil }
    var answered: Bool { continuation == nil }

    func finish(_ answer: String) {
        guard let continuation else { return }
        self.continuation = nil
        continuation.resume(returning: answer)
    }
}

@MainActor
final class VaultGate: ObservableObject {
    static let shared = VaultGate()
    @Published var pending: GatePending?

    /// vault_confirm: the node asks him to confirm one use of a locked item. Answers with the node's JSON text.
    func confirm(payload: String) async -> String {
        let now = Date().timeIntervalSince1970 * 1000
        let request: VaultGateLogic.Request
        switch VaultGateLogic.parse(payload, now: now) {
        case .failure(.refused(let reason)): return VaultGateLogic.refused(reason)
        case .success(let parsed): request = parsed
        }
        guard VaultGateKey.exists() else {
            return VaultGateLogic.refused("This iPhone is not set up to confirm. Set it up in Settings > Vault on the computer.")
        }
        let wait = max(1, min(request.expiresAt + VaultGateLogic.skew - now, VaultGateLogic.maxTTL + VaultGateLogic.skew)) / 1000
        return await present(payload: payload, request: request, challenge: nil, seconds: wait)
    }

    /// vault_enrol: the computer's Settings > Vault sets this iPhone up with a new key.
    func enrol(challenge: String) async -> String {
        switch VaultGateLogic.parseEnrol(challenge) {
        case .failure(.refused(let reason)): return VaultGateLogic.refused(reason)
        case .success(let parsed): return await present(payload: challenge, request: nil, challenge: parsed, seconds: 300)
        }
    }

    private func present(payload: String, request: VaultGateLogic.Request?, challenge: [String: Any]?, seconds: Double) async -> String {
        pending?.finish(VaultGateLogic.declined("Another confirmation came first."))
        let answer = await withCheckedContinuation { (continuation: CheckedContinuation<String, Never>) in
            let item = GatePending(payload: payload, request: request, challenge: challenge, continuation: continuation)
            pending = item
            Task { @MainActor [weak self, weak item] in
                try? await Task.sleep(for: .seconds(seconds))
                guard let item, !item.answered else { return }
                item.finish(request == nil ? VaultGateLogic.refused("He did not set it up in time.") : VaultGateLogic.expired())
                if self?.pending === item { self?.pending = nil }
            }
        }
        return answer
    }

    /// The person dragged the sheet away without answering.
    func dismissed() {
        guard let item = pending else { return }
        if item.isEnrol, item.code != nil { pending = nil; return }
        item.finish(VaultGateLogic.declined("He closed it without answering."))
        pending = nil
    }

    func approve(_ item: GatePending) async {
        item.working = true
        defer { item.working = false }
        do {
            if let request = item.request {
                let reason = request.isPayment ? "Pay \(request.currency) \(request.amount) to \(request.merchant)" : "Use " + request.itemName
                let signature = try await VaultGateKey.sign(item.payload, reason: reason)
                item.finish(VaultGateLogic.approved(nonce: request.nonce, signature: signature))
                pending = nil
            } else {
                let spki = try VaultGateKey.create()
                let signature = try await VaultGateKey.sign(item.payload, reason: "Set up this iPhone to confirm Vault uses")
                item.code = VaultGateKey.code(spki)
                item.finish(VaultGateLogic.enrolled(publicKey: spki.base64EncodedString(), signature: signature))
            }
        } catch let error as LAError where error.code == .userCancel || error.code == .appCancel || error.code == .systemCancel {
            item.note = "Cancelled. Tap to try again."
        } catch {
            item.note = error.localizedDescription
            if item.isEnrol { item.finish(VaultGateLogic.refused(error.localizedDescription)); }
        }
    }

    func decline(_ item: GatePending) {
        item.finish(VaultGateLogic.declined("He said no."))
        pending = nil
    }
}

/// The slide-up sheet: exactly what is asked, who asks, and Face ID to answer.
struct VaultGateSheet: View {
    @ObservedObject var item: GatePending
    let palette: Palette
    @ObservedObject private var gate = VaultGate.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 12) {
                Image(systemName: item.isEnrol ? "faceid" : "lock.shield.fill").font(.title3).foregroundStyle(palette.accent)
                    .frame(width: 44, height: 44).background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text("Vault").font(.caption.weight(.semibold)).foregroundStyle(palette.muted)
                    Text(title).font(.title3.bold()).lineLimit(2)
                }
                Spacer()
            }
            if let request = item.request {
                VStack(alignment: .leading, spacing: 8) {
                    row("Asked by", VaultGateLogic.who(request.requester))
                    row("Item", request.itemName)
                    if !request.fields.isEmpty { row("Field", request.fields.joined(separator: ", ")) }
                    if request.isPayment {
                        row("Pay", request.currency + " " + request.amount + " to " + request.merchant)
                        row("For", request.purpose)
                    } else if request.isUnlock {
                        row("Does", "Removes the lock from this item")
                    } else {
                        row("Does", request.action.capitalized)
                    }
                }
                .padding(14).frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.inset, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            } else if let code = item.code {
                VStack(spacing: 6) {
                    Text(code).font(.system(size: 40, weight: .bold, design: .monospaced)).foregroundStyle(palette.accent)
                        .accessibilityIdentifier("vault-gate-code")
                    Text("Check this code matches the one in Settings > Vault on your computer, then press Codes match there.")
                        .font(.footnote).foregroundStyle(palette.muted).multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity).padding(14)
                .background(palette.inset, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            } else {
                Text("Creates a key that never leaves this iPhone and signs only after Face ID. The computer will ask you to compare a six digit code.")
                    .font(.subheadline).foregroundStyle(palette.muted)
            }
            if !item.note.isEmpty { Text(item.note).font(.footnote).foregroundStyle(palette.danger) }
            Spacer(minLength: 0)
            HStack(spacing: 12) {
                if item.code != nil {
                    Button("Done") { gate.dismissed() }.buttonStyle(.borderedProminent).controlSize(.large)
                } else {
                    Button("Decline") { gate.decline(item) }.buttonStyle(.bordered).controlSize(.large)
                    Button {
                        Task { await gate.approve(item) }
                    } label: {
                        Label(item.isEnrol ? "Set up with Face ID" : "Approve with Face ID", systemImage: "faceid")
                    }
                    .buttonStyle(.borderedProminent).controlSize(.large).disabled(item.working)
                    .accessibilityIdentifier("vault-gate-approve")
                }
            }
        }
        .padding(22)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(palette.canvas.ignoresSafeArea())
        .interactiveDismissDisabled(item.working)
    }

    private var title: String {
        if item.isEnrol { return item.code == nil ? "Set up this iPhone" : "This iPhone is set up" }
        guard let request = item.request else { return "Confirm" }
        return request.isPayment ? "Confirm a payment" : request.isUnlock ? "Remove a lock" : "Confirm one use"
    }

    private func row(_ label: String, _ value: String) -> some View {
        HStack(alignment: .firstTextBaseline) {
            Text(label).font(.caption).foregroundStyle(palette.muted).frame(width: 70, alignment: .leading)
            Text(value).font(.subheadline.weight(.medium)).frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
