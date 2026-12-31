// Phone control for iPhone: tap, type, swipe, read the screen and open apps by tool call.
//
// This follows how Stardive (https://github.com/DanielOu1208/stardive, Apache-2.0) does it. An
// XCUITest "runner" (iCTRL, https://github.com/OpenMinis/iCTRL, Apache-2.0) runs on the phone and
// serves sealed JSON-RPC on 127.0.0.1:8200; the app talks to it. The sealing envelope below is a
// compact re-implementation of Stardive's RunnerClient/Envelope.swift (see THIRD-PARTY-NOTICES.md).
import AgentProtocol
import CryptoKit
import Foundation
import Security
import SwiftUI

enum PhoneControlError: LocalizedError {
    case notPaired
    case unreachable(String)
    case rpc(Int, String)
    case denied(String)
    case bad(String)

    var errorDescription: String? {
        switch self {
        case .notPaired: "Phone control is not paired. Open Agent, then Settings, Quick launch, Phone control, and tap Pair."
        case .unreachable(let d): "The phone runner is not running (\(d)). Start the iCTRL runner on the phone, then try again."
        case .rpc(let c, let m): "The runner reported an error (\(c)): \(m)"
        case .denied(let m): "Pairing was not allowed on the phone: \(m)"
        case .bad(let m): "The runner's reply could not be read: \(m)"
        }
    }
}

/// Sealed request envelope, byte-compatible with the iCTRL runner's protocol v1.
enum RunnerEnvelope {
    static func hmac(_ key: Data, _ message: Data) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: message, using: SymmetricKey(data: key)))
    }

    static func tokenBytes(_ key: Data) -> Data { Data(SHA256.hash(data: key).prefix(4)) }

    static func xor(key: Data, nonce: Data, data: Data) -> Data {
        let keyed = HMAC<SHA256>(key: SymmetricKey(data: key))
        var out = [UInt8](data)
        var block = [UInt8](nonce) + [0, 0, 0, 0]
        var counter: UInt32 = 0
        var offset = 0
        while offset < out.count {
            let c = counter
            block.replaceSubrange(nonce.count..., with: [UInt8(c >> 24 & 0xff), UInt8(c >> 16 & 0xff), UInt8(c >> 8 & 0xff), UInt8(c & 0xff)])
            var mac = keyed
            mac.update(data: block)
            let end = min(offset + 32, out.count)
            let stream = Array(mac.finalize())
            for i in offset..<end { out[i] ^= stream[i - offset] }
            offset = end
            counter += 1
        }
        return Data(out)
    }

    static func seal(_ body: Data, key: Data, nonce: Data, ts: Int) -> [String: Any] {
        let token = tokenBytes(key)
        let ct = xor(key: hmac(key, Data("ictrl-v1|enc-req".utf8) + nonce), nonce: nonce, data: body)
        let tsBytes = Data((0..<8).map { UInt8((UInt64(ts) >> UInt64((7 - $0) * 8)) & 0xff) })
        let macKey = hmac(key, Data("ictrl-v1|mac".utf8) + nonce)
        let tag = hmac(macKey, Data("v1".utf8) + token + tsBytes + nonce + ct)
        return ["v": 1, "tok": token.hex, "ts": ts, "nonce": nonce.hex, "ct": ct.base64EncodedString(), "tag": tag.hex]
    }

    static func open(ct: String, tag: String, key: Data, nonce: Data) throws -> Data {
        guard let cipher = Data(base64Encoded: ct), let tagData = Data(hex: tag) else { throw PhoneControlError.bad("envelope") }
        let macKey = hmac(key, Data("ictrl-v1|mac".utf8) + nonce)
        guard HMAC<SHA256>.isValidAuthenticationCode(tagData, authenticating: Data("resp".utf8) + nonce + cipher,
                                                     using: SymmetricKey(data: macKey)) else {
            throw PhoneControlError.bad("MAC mismatch")
        }
        return xor(key: hmac(key, Data("ictrl-v1|enc-resp".utf8) + nonce), nonce: nonce, data: cipher)
    }
}

private extension Data {
    var hex: String { map { String(format: "%02x", $0) }.joined() }
    init?(hex: String) {
        let chars = Array(hex.utf8)
        guard chars.count % 2 == 0 else { return nil }
        func nib(_ c: UInt8) -> UInt8? {
            switch c {
            case 48...57: return c - 48
            case 97...102: return c - 87
            case 65...70: return c - 55
            default: return nil
            }
        }
        var bytes = [UInt8]()
        for i in stride(from: 0, to: chars.count, by: 2) {
            guard let a = nib(chars[i]), let b = nib(chars[i + 1]) else { return nil }
            bytes.append(a << 4 | b)
        }
        self.init(bytes)
    }
}

/// Keeps the pairing key in the Keychain (never in defaults or logs).
enum RunnerKeychain {
    private static let account = "agent.phonecontrol.runner.key"
    static func load() -> Data? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: account,
                                kSecReturnData as String: true]
        var item: CFTypeRef?
        return SecItemCopyMatching(q as CFDictionary, &item) == errSecSuccess ? item as? Data : nil
    }
    static func save(_ key: Data) {
        clear()
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: account,
                                kSecValueData as String: key,
                                kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        SecItemAdd(q as CFDictionary, nil)
    }
    static func clear() {
        SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: account] as CFDictionary)
    }
}

/// Talks to the on-phone runner and carries out the `phone_*` agent tools.
@MainActor
final class PhoneControl: ObservableObject {
    enum State: Equatable { case unknown, runnerOff, needsPairing, ready }

    @Published private(set) var state: State = .unknown
    @Published private(set) var busy = false
    @Published private(set) var note = ""

    private let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.connectionProxyDictionary = [:]
        c.urlCache = nil
        return URLSession(configuration: c)
    }()
    private let base = URL(string: "http://127.0.0.1:8200")!
    private var key: Data? = RunnerKeychain.load()

    // MARK: Setup

    func refresh() async {
        do {
            _ = try await get("whoami")
            state = key == nil ? .needsPairing : .ready
            if state == .ready { _ = try await call("device_info", timeout: 8) }
            note = state == .ready ? "Connected to the runner." : "Runner is running. Pair to allow control."
        } catch let e as PhoneControlError {
            if case .unreachable = e { state = .runnerOff; note = "Runner is not running." }
            else if case .rpc = e { state = .ready } else { key = nil; RunnerKeychain.clear(); state = .needsPairing; note = e.localizedDescription }
        } catch { state = .runnerOff; note = error.localizedDescription }
    }

    func pair() async {
        busy = true
        defer { busy = false }
        note = "Approve the request in the runner's notification."
        do {
            let (status, data) = try await post("pair", ["client_name": "Agent", "plain": true], timeout: 90)
            guard status == 200, let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let token = obj["token"] as? String, let k = Data(hex: token), k.count == 32 else {
                let msg = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])
                    .flatMap { ($0["error"] as? [String: Any])?["message"] as? String } ?? "HTTP \(status)"
                throw PhoneControlError.denied(msg)
            }
            RunnerKeychain.save(k)
            key = k
            state = .ready
            note = "Paired. The agent can now control this phone."
        } catch {
            note = error.localizedDescription
            await refresh()
        }
    }

    func forget() {
        RunnerKeychain.clear()
        key = nil
        state = .needsPairing
        note = "Pairing removed."
    }

    // MARK: Transport

    private func get(_ path: String) async throws -> Data {
        var req = URLRequest(url: base.appendingPathComponent(path), timeoutInterval: 4)
        req.httpMethod = "GET"
        do { return try await session.data(for: req).0 } catch { throw PhoneControlError.unreachable(error.localizedDescription) }
    }

    private func post(_ path: String, _ body: [String: Any], timeout: TimeInterval) async throws -> (Int, Data) {
        var req = URLRequest(url: base.appendingPathComponent(path), timeoutInterval: timeout)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        do {
            let (data, resp) = try await session.data(for: req)
            return ((resp as? HTTPURLResponse)?.statusCode ?? 0, data)
        } catch { throw PhoneControlError.unreachable(error.localizedDescription) }
    }

    /// One sealed JSON-RPC call. Never retried: a repeated tap would tap twice.
    @discardableResult
    func call(_ method: String, _ params: [String: Any] = [:], timeout: TimeInterval = 30) async throws -> [String: Any] {
        guard let key else { throw PhoneControlError.notPaired }
        let rpc: [String: Any] = ["jsonrpc": "2.0", "method": method, "params": params, "id": Int.random(in: 1...1_000_000)]
        var nonceBytes = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, 16, &nonceBytes)
        let nonce = Data(nonceBytes)
        let sealed = RunnerEnvelope.seal(try JSONSerialization.data(withJSONObject: rpc), key: key, nonce: nonce,
                                         ts: Int(Date().timeIntervalSince1970))
        let (status, data) = try await post("rpc", sealed, timeout: timeout)
        guard status == 200 else {
            let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
            let err = obj?["error"] as? [String: Any]
            if status == 401 { self.key = nil; RunnerKeychain.clear(); state = .needsPairing }
            throw PhoneControlError.rpc(status, (err?["message"] as? String) ?? "HTTP \(status)")
        }
        guard let reply = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let ct = reply["ct"] as? String, let tag = reply["tag"] as? String else { throw PhoneControlError.bad("not an envelope") }
        let plain = try RunnerEnvelope.open(ct: ct, tag: tag, key: key, nonce: nonce)
        guard let obj = try? JSONSerialization.jsonObject(with: plain) as? [String: Any] else { throw PhoneControlError.bad("not JSON-RPC") }
        if let err = obj["error"] as? [String: Any] {
            throw PhoneControlError.rpc(err["code"] as? Int ?? 0, err["message"] as? String ?? "failed")
        }
        return obj["result"] as? [String: Any] ?? [:]
    }

    // MARK: Agent tools

    static let toolManifest: [[String: Any]] = {
        func tool(_ name: String, _ text: String, readOnly: Bool = false, _ props: [String: Any] = [:], required: [String] = []) -> [String: Any] {
            ["name": name, "group": "phone", "description": text, "readOnly": readOnly,
             "params": ["type": "object", "properties": props, "required": required] as [String: Any]]
        }
        return [
            tool("phone_look", "Read the iPhone screen: the visible element tree (labels and frames in points) and, with image true, a screenshot. Call before tapping.", readOnly: true,
                 ["image": ["type": "boolean", "description": "Also return a screenshot."]]),
            tool("phone_tap", "Tap a point on the iPhone screen, in points, from the frames in phone_look.",
                 ["x": ["type": "number"], "y": ["type": "number"]], required: ["x", "y"]),
            tool("phone_type", "Type text into the focused field. submit true presses Return/Search/Send afterwards.",
                 ["text": ["type": "string"], "submit": ["type": "boolean"]], required: ["text"]),
            tool("phone_swipe", "Scroll or swipe. up reveals content below; down reveals content above.",
                 ["direction": ["type": "string", "enum": ["up", "down", "left", "right"]]], required: ["direction"]),
            tool("phone_open_app", "Open an app on the iPhone by name or bundle id.",
                 ["app": ["type": "string"]], required: ["app"]),
            tool("phone_home", "Go to the iPhone home screen."),
            tool("phone_status", "Check whether phone control (the on-phone runner) is running and paired.", readOnly: true)
        ]
    }()

    static func handles(_ tool: String) -> Bool { tool.hasPrefix("phone_") }

    func execute(tool: String, args: [String: Any], model: ChatModel) async throws -> Any {
        if tool == "phone_status" {
            await refresh()
            return ["ok": state == .ready, "state": "\(state)", "note": note] as [String: Any]
        }
        guard SendToChat.agentMayTouch(tool, hinaInFront: UIApplication.shared.applicationState == .active) else {
            throw WireError.rejected("This app is in front. Only the person can press or type in it. Open another app first.")
        }
        busy = true
        defer { busy = false }
        switch tool {
        case "phone_look":
            let tree = try await call("page_source", ["visible_only": true])
            var text = (tree["source"] as? String) ?? ""
            if text.count > 9000 { text = String(text.prefix(9000)) + "\n[tree cut]" }
            var out = "App: \(tree["bundle_id"] as? String ?? "unknown")\n\(text)"
            if args["image"] as? Bool == true,
               let shot = try? await call("screenshot", ["format": "jpeg", "scale": 1, "quality": 0.5]),
               let b64 = shot["data"] as? String, let jpeg = Data(base64Encoded: b64) {
                let up = try ChatAttachment.upload(name: "iphone-screen.jpg", mime: "image/jpeg", bytes: jpeg)
                if let saved = try await model.request("files.savePasted", up) as? [String: Any],
                   let path = saved["path"] as? String, !path.isEmpty { out += "\n[[image:\(path)]]" }
            }
            return out
        case "phone_tap":
            guard let x = (args["x"] as? NSNumber)?.doubleValue, let y = (args["y"] as? NSNumber)?.doubleValue else {
                throw PhoneControlError.bad("x and y are required")
            }
            do { try await call("tap_points", ["points": [[x, y]]]) }
            catch PhoneControlError.rpc(let c, _) where c == -32601 { try await call("tap", ["x": x, "y": y, "settle": false]) }
            return ["ok": true]
        case "phone_type":
            let text = args["text"] as? String ?? ""
            try await call("type", ["text": text, "submit": args["submit"] as? Bool ?? false, "settle": false])
            return ["ok": true]
        case "phone_swipe":
            let dir = args["direction"] as? String ?? "up"
            switch dir {
            case "up": try await call("page", ["direction": "down", "settle": false])
            case "down": try await call("page", ["direction": "up", "settle": false])
            default:
                let info = try await call("device_info", timeout: 8)
                let w = info["point_width"] as? Double ?? 390, h = info["point_height"] as? Double ?? 844
                try await call("swipe", ["direction": dir, "x": dir == "left" ? w * 0.8 : w * 0.2, "y": h / 2,
                                         "distance": w * 0.6, "settle": false])
            }
            return ["ok": true]
        case "phone_home":
            try await call("home")
            return ["ok": true]
        case "phone_open_app":
            let name = args["app"] as? String ?? ""
            var bundle = name
            if let r = try? await call("resolve_app", ["text": name]),
               let apps = r["apps"] as? [[String: Any]] {
                let hit = apps.first { ($0["name"] as? String)?.caseInsensitiveCompare(name) == .orderedSame } ?? apps.first
                if let b = hit?["bundle_id"] as? String, !b.isEmpty { bundle = b }
            }
            do { try await call("launch_app", ["bundle_id": bundle]) }
            catch {
                if (try? await call("is_locked"))?["locked"] as? Bool == true {
                    throw PhoneControlError.bad("The phone is locked. Unlock it, then ask again.")
                }
                throw error
            }
            return ["ok": true, "bundle_id": bundle]
        default:
            throw WireError.rejected("Unsupported phone tool: \(tool)")
        }
    }
}

/// Settings block: status, Pair, and a short setup path. Follows the Quick launch list style.
struct PhoneControlSection: View {
    @ObservedObject var control: PhoneControl
    let palette: Palette

    private var title: String {
        switch control.state {
        case .ready: "Phone control is on"
        case .needsPairing: "Runner found, not paired"
        case .runnerOff: "Runner is not running"
        case .unknown: "Checking the runner"
        }
    }

    var body: some View {
        Section {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 10) {
                    Circle().fill(control.state == .ready ? Color.green : palette.muted).frame(width: 9, height: 9)
                    Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(palette.ink)
                    Spacer()
                    if control.busy { ProgressView() }
                }
                Text("Lets Hina tap, type, swipe, read the screen and open apps by voice, the way Stardive does. It needs the iCTRL runner (a small test app, Apache-2.0) signed and running on this phone running on this phone.")
                    .font(.footnote).foregroundStyle(palette.muted)
                if !control.note.isEmpty {
                    Text(control.note).font(.footnote).foregroundStyle(palette.ink)
                        .accessibilityIdentifier("phone-control-note")
                }
                HStack(spacing: 10) {
                    Button { Task { await control.pair() } } label: {
                        Text(control.state == .ready ? "Pair again" : "Pair")
                            .font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 42)
                            .foregroundStyle(palette.onAccent).background(palette.accent, in: Capsule())
                    }
                    .buttonStyle(.plain).disabled(control.busy || control.state == .runnerOff)
                    .opacity(control.state == .runnerOff ? 0.45 : 1)
                    .accessibilityIdentifier("phone-control-pair")
                    Button { Task { await control.refresh() } } label: {
                        Text("Check")
                            .font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 42)
                            .foregroundStyle(palette.ink).background(palette.quiet, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("phone-control-check")
                }
                if control.state == .ready {
                    Button("Remove pairing", role: .destructive) { control.forget() }.font(.footnote)
                }
            }
            .padding(.vertical, 4)
            .task { await control.refresh() }
        } header: {
            Text("Phone control")
        } footer: {
            Text("Install iCTRLUITests-Runner.ipa with the same tool you used for Agent, launch it once, allow notifications and Local Network, then tap Pair here and Allow on the notification. iOS shows an Automation Running banner while it works.")
        }
    }
}
