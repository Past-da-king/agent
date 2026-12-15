import AgentProtocol
import CryptoKit
import Foundation
import Security
import UIKit

struct Link: Codable {
    let address: URL
    let fingerprint: String
    let pass: String
    let name: String
    var deviceID: String? = nil
}

enum LinkStore {
    private static let key: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "com.past9.agent.ios",
        kSecAttrAccount as String: "node-link"
    ]

    static func load() -> Link? {
        var query = key
        query[kSecReturnData as String] = true
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data else { return nil }
        return try? JSONDecoder().decode(Link.self, from: data)
    }

    static func save(_ link: Link) throws {
        let data = try JSONEncoder().encode(link)
        let changes = [kSecValueData as String: data]
        let result = SecItemUpdate(key as CFDictionary, changes as CFDictionary)
        if result == errSecSuccess { return }
        guard result == errSecItemNotFound else { throw WireError.credentialStore }
        var query = key
        query[kSecValueData as String] = data
        query[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(query as CFDictionary, nil) == errSecSuccess else { throw WireError.credentialStore }
    }
}

private final class NodeTrust: NSObject, URLSessionTaskDelegate {
    private let expected: String?
    private let host: String
    private let lock = NSLock()
    private var observed: String?

    init(address: URL, fingerprint: String?) {
        self.host = address.host ?? ""
        expected = fingerprint
    }

    var fingerprint: String? { lock.withLock { observed } }

    private func answer(_ challenge: URLAuthenticationChallenge,
                        _ completion: (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              challenge.protectionSpace.host.caseInsensitiveCompare(host) == .orderedSame,
              let trust = challenge.protectionSpace.serverTrust,
              let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
              let leaf = chain.first else {
            completion(.cancelAuthenticationChallenge, nil)
            return
        }
        let hash = Data(SHA256.hash(data: SecCertificateCopyData(leaf) as Data)).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        guard expected == nil || hash == expected else {
            completion(.cancelAuthenticationChallenge, nil)
            return
        }
        lock.withLock { observed = hash }
        completion(.useCredential, URLCredential(trust: trust))
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        answer(challenge, completionHandler)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        answer(challenge, completionHandler)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

@MainActor
final class NodeClient {
    private let session: URLSession
    private var socket: URLSessionWebSocketTask?
    private var pending: [String: CheckedContinuation<Any, Error>] = [:]
    var onEvent: ((String, [String: Any]) -> Void)?
    var onClose: (() -> Void)?

    init(link: Link) {
        session = Self.session(NodeTrust(address: link.address, fingerprint: link.fingerprint))
    }

    private static func session(_ trust: NodeTrust) -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.timeoutIntervalForRequest = 20
        return URLSession(configuration: configuration, delegate: trust, delegateQueue: nil)
    }

    static func inspect(_ address: URL) async throws -> String {
        let trust = NodeTrust(address: address, fingerprint: nil)
        let session = session(trust)
        defer { session.finishTasksAndInvalidate() }
        let request = URLRequest(url: address.appendingPathComponent("v1/health"), timeoutInterval: 8)
        let (_, response) = try await session.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200, let fingerprint = trust.fingerprint else {
            throw WireError.invalidResponse
        }
        return fingerprint
    }

    static func pair(_ offer: PairOffer, checkedFingerprint: String? = nil, progress: (String) -> Void) async throws -> Link {
        guard let fingerprint = offer.fingerprint ?? checkedFingerprint else { throw WireError.invalidOffer }
        var failures: [String] = []
        for address in offer.addresses {
            progress("Connecting to " + address.absoluteString + "…")
            let client = session(NodeTrust(address: address, fingerprint: fingerprint))
            defer { client.finishTasksAndInvalidate() }
            var request = URLRequest(url: address.appendingPathComponent("v1/pair"))
            request.timeoutInterval = 8
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject: [
                "code": offer.code, "device": facts(), "wantRoles": ["screen"]
            ])
            let (data, response): (Data, URLResponse)
            do { (data, response) = try await client.data(for: request) }
            catch {
                let reason = (error as NSError)
                failures.append("\(address.absoluteString) · \(reason.localizedDescription) (\(reason.code))")
                progress(failures.joined(separator: "\n"))
                continue
            }
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            guard status == 200 else {
                let reason = status == 410 ? "Offer expired or already used. Create a fresh offer." :
                    status == 403 ? "The code did not match this node." : "The node refused pairing."
                throw WireError.rejected("\(address.absoluteString) · HTTP \(status). \(reason)")
            }
            guard let reply = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let pass = reply["pass"] as? String, !pass.isEmpty else { throw WireError.invalidResponse }
            let node = reply["node"] as? [String: Any]
            return Link(address: address, fingerprint: fingerprint, pass: pass, name: node?["name"] as? String ?? "Agent node", deviceID: reply["deviceId"] as? String)
        }
        throw WireError.rejected(failures.joined(separator: "\n") + "\nAllow Local Network in Settings and use the same Wi-Fi as the computer. Tailnet addresses require Tailscale.")
    }

    private static func facts() -> [String: Any] {
        let screen = UIScreen.main.bounds
        return ["name": "iPhone", "kind": "phone", "platform": "ios", "appVersion": Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.1.1",
                "screen": ["width": Int(screen.width), "height": Int(screen.height)],
                "canOpenLinks": false, "canReceiveFiles": true, "canShowMedia": true, "fingerprint": "", "urls": [String]()]
    }

    func connect(_ link: Link) async throws {
        guard var url = URLComponents(url: link.address, resolvingAgainstBaseURL: false) else { throw WireError.invalidOffer }
        url.scheme = "wss"
        url.path = "/v1/rpc"
        guard let endpoint = url.url else { throw WireError.invalidOffer }
        var request = URLRequest(url: endpoint)
        request.setValue("Bearer " + link.pass, forHTTPHeaderField: "Authorization")
        let socket = session.webSocketTask(with: request)
        socket.maximumMessageSize = 32 * 1024 * 1024
        self.socket = socket
        socket.resume()
        Task { await receive(socket) }
        try await send(["type": "hello", "device": Self.facts(), "tools": [["name": "receive_file", "group": "files", "description": "Receive a file in ordered chunks."]]], on: socket)
    }

    private func send(_ frame: [String: Any], on task: URLSessionWebSocketTask) async throws {
        let bytes = try JSONSerialization.data(withJSONObject: frame)
        try await task.send(.string(String(decoding: bytes, as: UTF8.self)))
    }

    func call(_ method: String, _ arguments: [Any]) async throws -> Any {
        guard let socket else { throw WireError.disconnected }
        let id = UUID().uuidString
        return try await withCheckedThrowingContinuation { continuation in
            pending[id] = continuation
            Task {
                do {
                    try await send(["type": "call", "id": id, "method": method, "args": arguments], on: socket)
                    try await Task.sleep(for: .seconds(method == "apps.catalog" || method == "apps.connectLink" ? 65 : 30))
                    pending.removeValue(forKey: id)?.resume(throwing: WireError.disconnected)
                } catch {
                    pending.removeValue(forKey: id)?.resume(throwing: error)
                }
            }
        }
    }

    private func receive(_ task: URLSessionWebSocketTask) async {
        do {
            while socket === task {
                let message = try await task.receive()
                let bytes: Data
                switch message {
                case .string(let value): bytes = Data(value.utf8)
                case .data(let value): bytes = value
                @unknown default: continue
                }
                guard let frame = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] else { continue }
                if frame["type"] as? String == "event", let name = frame["name"] as? String,
                   let payload = frame["payload"] as? [String: Any] { onEvent?(name, payload) }
                if frame["type"] as? String == "result", let id = frame["id"] as? String,
                   let call = pending.removeValue(forKey: id) {
                    if frame["ok"] as? Bool == true { call.resume(returning: frame["value"] ?? NSNull()) }
                    else { call.resume(throwing: WireError.rejected(frame["error"] as? String ?? "The node refused the request.")) }
                }
            }
        } catch {
            if socket === task {
                close()
                onClose?()
            }
        }
    }

    func close() {
        socket?.cancel(with: .normalClosure, reason: nil)
        socket = nil
        for continuation in pending.values { continuation.resume(throwing: WireError.disconnected) }
        pending.removeAll()
        session.invalidateAndCancel()
    }
}
