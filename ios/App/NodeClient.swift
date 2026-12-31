import AgentProtocol
import CryptoKit
import Foundation
import Security
import UIKit

typealias Link = PairedNode

enum LinkStore {
    private static let key: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "com.past9.agent.ios",
        kSecAttrAccount as String: "node-link"
    ]

    static func load() -> [Link]? {
        if let nodes = LinkProof.nodes { return nodes }
        var query = key
        query[kSecReturnData as String] = true
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data else { return nil }
        return PairedNode.restore(data)
    }

    static func save(_ link: [Link]) throws {
        if LinkProof.on { return }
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

private typealias NodeTrust = PinnedTrust

@MainActor
final class NodeClient {
    private let session: URLSession
    private let trust: NodeTrust
    let address: URL
    private(set) var startedAt = Date()
    private var socket: URLSessionWebSocketTask?
    private var helloSent = false
    private var tooSilent = false
    var open: Bool { socket != nil }
    /// When the node last sent us anything (a reply, an event or a pong). A link that spoke recently is alive.
    private(set) var lastFrameAt = Date.distantPast
    private var spoke: Bool { lastFrameAt > .distantPast }
    func heardWithin(_ seconds: TimeInterval) -> Bool { Date().timeIntervalSince(lastFrameAt) < seconds }
    private var pending: [String: CheckedContinuation<Any, Error>] = [:]
    var onEvent: ((String, [String: Any]) -> Void)?
    var onClose: (() -> Void)?

    init(link: Link) {
        address = link.address
        let trust = NodeTrust(address: link.address, fingerprint: link.fingerprint)
        self.trust = trust
        session = Self.session(trust)
    }

    /// How far this connection got.
    var stage: LinkStage {
        if spoke { return .signedIn }
        if helloSent { return .open }
        return trust.fingerprint == nil ? .opening : .certificate
    }

    private nonisolated static func session(_ trust: NodeTrust, timeout: TimeInterval = 20) -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.timeoutIntervalForRequest = timeout
        configuration.timeoutIntervalForResource = timeout
        return URLSession(configuration: configuration, delegate: trust, delegateQueue: nil)
    }

    nonisolated static func inspect(_ address: URL, timeout: TimeInterval = 5) async throws -> String {
        let trust = NodeTrust(address: address, fingerprint: nil)
        let session = session(trust, timeout: timeout)
        defer { session.invalidateAndCancel() }
        let request = URLRequest(url: address.appendingPathComponent("v1/health"), timeoutInterval: timeout)
        let (_, response) = try await session.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200, let fingerprint = trust.fingerprint else {
            throw WireError.invalidResponse
        }
        return fingerprint
    }

    enum ProbeResult: Sendable {
        case reachable(URL)
        case failed([RouteFailure])
    }

    /// Probes all candidate addresses in parallel with a short timeout and strict certificate pinning.
    /// Returns the first reachable address, or all failures ordered with the first real error ahead of timeouts.
    nonisolated static func probeReachable(_ addresses: [URL], fingerprint: String, timeout: TimeInterval = 5) async -> ProbeResult {
        guard !addresses.isEmpty else { return .failed([]) }
        guard !fingerprint.isEmpty else {
            return .failed([RouteFailure(index: 0, address: addresses[0], message: "Missing certificate fingerprint.", code: 0, isTimeout: false)])
        }
        enum Outcome: Sendable {
            case ok(URL)
            case failed(RouteFailure)
        }
        return await withTaskGroup(of: Outcome.self) { group in
            for (index, address) in addresses.enumerated() {
                group.addTask {
                    let trust = NodeTrust(address: address, fingerprint: fingerprint)
                    let client = session(trust, timeout: timeout)
                    defer { client.invalidateAndCancel() }
                    let request = URLRequest(url: address.appendingPathComponent("v1/health"), timeoutInterval: timeout)
                    do {
                        let (_, response) = try await client.data(for: request)
                        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
                        if status == 200 {
                            return .ok(address)
                        }
                        return .failed(RouteFailure(index: index, address: address, message: "HTTP \(status)", code: status, isTimeout: false))
                    } catch {
                        let ns = error as NSError
                        let isTimeout = ns.domain == NSURLErrorDomain && ns.code == NSURLErrorTimedOut
                        return .failed(RouteFailure(index: index, address: address, message: ns.localizedDescription, code: ns.code, isTimeout: isTimeout))
                    }
                }
            }
            var failures: [RouteFailure] = []
            for await outcome in group {
                switch outcome {
                case .ok(let winner):
                    group.cancelAll()
                    return .reachable(winner)
                case .failed(let failure):
                    failures.append(failure)
                }
            }
            return .failed(RouteFailure.prioritized(failures))
        }
    }

    static func pairMesh(_ offer: PairOffer, checkedFingerprint: String? = nil, progress: (String) -> Void) async throws -> [Link] {
        guard let fingerprint = offer.fingerprint ?? checkedFingerprint, !fingerprint.isEmpty else { throw WireError.invalidOffer }
        guard offer.addresses.allSatisfy({ ServerHint.matches($0, pin: fingerprint) }) else {
            throw WireError.rejected("The fingerprint does not match impetix. Check the offer on your server.")
        }
        let target: URL
        if offer.addresses.count == 1 {
            target = offer.addresses[0]
            progress("Connecting to " + target.absoluteString + "…")
        } else {
            progress("Connecting to " + offer.addresses[0].absoluteString + "…")
            switch await probeReachable(offer.addresses, fingerprint: fingerprint, timeout: 5) {
            case .reachable(let winner):
                target = winner
                progress("Pairing with " + winner.absoluteString + "…")
            case .failed(let failures):
                throw WireError.rejected(RouteFailure.summary(failures))
            }
        }
        let client = session(NodeTrust(address: target, fingerprint: fingerprint), timeout: 8)
        defer { client.invalidateAndCancel() }
        var request = URLRequest(url: target.appendingPathComponent("v1/pair"))
        request.timeoutInterval = 8
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: [
            "code": offer.code,
            "device": facts(),
            "wantRoles": ["screen", "hands", "brain"]
        ])
        let (data, response): (Data, URLResponse)
        do { (data, response) = try await client.data(for: request) }
        catch {
            let reason = (error as NSError)
            let failure = RouteFailure(
                index: 0,
                address: target,
                message: reason.localizedDescription,
                code: reason.code,
                isTimeout: reason.domain == NSURLErrorDomain && reason.code == NSURLErrorTimedOut
            )
            throw WireError.rejected(RouteFailure.summary([failure]))
        }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 200 else {
            let reason = status == 410 ? "Offer expired or already used. Create a fresh offer." :
                status == 403 ? "The code did not match this node." : "The node refused pairing."
            throw WireError.rejected("\(target.absoluteString) · HTTP \(status). \(reason)")
        }
        guard let reply = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let pass = reply["pass"] as? String, !pass.isEmpty else { throw WireError.invalidResponse }
        let node = reply["node"] as? [String: Any]
        let answered = Link(
            id: node?["id"] as? String,
            address: target,
            fingerprint: fingerprint,
            pass: pass,
            name: node?["name"] as? String ?? "Agent node",
            deviceID: reply["deviceId"] as? String,
            alternatives: offer.addresses.filter { $0 != target }
        )
        return PairedNode.fromMeshReply(reply, answered: answered)
    }

    static func pair(_ offer: PairOffer, checkedFingerprint: String? = nil, progress: (String) -> Void) async throws -> Link {
        let brains = try await pairMesh(offer, checkedFingerprint: checkedFingerprint, progress: progress)
        guard let first = brains.first else { throw WireError.invalidResponse }
        return first
    }

    private static func facts() -> [String: Any] {
        let screen = UIScreen.main.bounds
        return [
            "name": "iPhone",
            "kind": "phone",
            "platform": "ios",
            "appVersion": Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.2.0",
            "screen": ["width": Int(screen.width), "height": Int(screen.height)],
            "canOpenLinks": true,
            "canReceiveFiles": true,
            "canShowMedia": true,
            "fingerprint": "",
            "urls": [String]()
        ]
    }

    private static func advertisedTools() -> [[String: Any]] {
        let receiveFile: [String: Any] = [
            "name": "receive_file",
            "group": "files",
            "description": "Receive a file in ordered chunks.",
            "readOnly": false,
            "params": ["type": "object", "properties": [String: Any]()]
        ]
        var legacyFile = receiveFile
        legacyFile["name"] = "file_receive"
        legacyFile["description"] = "Receive a file up to 16 MB in one request."
        let vaultConfirm: [String: Any] = [
            "name": "vault_confirm", "group": "vault", "readOnly": false,
            "description": "The computer's Vault asks the person to confirm one use of a locked item with Face ID. Shows a slide-up sheet with exactly what is asked. Agents never call this themselves.",
            "params": ["type": "object", "properties": ["payload": ["type": "string", "description": "The exact request text from the Vault"]], "required": ["payload"]] as [String: Any]]
        let vaultEnrol: [String: Any] = [
            "name": "vault_enrol", "group": "vault", "readOnly": false,
            "description": "Set this iPhone up to confirm locked Vault uses: makes a Secure Enclave key and signs the challenge after Face ID. Started only from Settings > Vault on the computer.",
            "params": ["type": "object", "properties": ["challenge": ["type": "string", "description": "The set-up challenge text"]], "required": ["challenge"]] as [String: Any]]
        var all: [[String: Any]] = [receiveFile, legacyFile, vaultConfirm, vaultEnrol]
        all.append(contentsOf: AgentBrowser.toolManifest)
        all.append(contentsOf: ScreenShareManager.toolManifest)
        all.append(contentsOf: PhoneControl.toolManifest)
        all.append(contentsOf: LocationTools.toolManifest)
        all.append(contentsOf: PhoneFileTools.toolManifest)
        return all
    }

    func attachment(_ path: String, on link: Link) async throws -> Data {
        guard var parts = URLComponents(url: link.address.appendingPathComponent("v1/file"), resolvingAgainstBaseURL: false) else { throw WireError.invalidOffer }
        parts.queryItems = [URLQueryItem(name: "path", value: path)]
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let url = parts.url else { throw WireError.invalidOffer }
        var request = URLRequest(url: url)
        request.setValue("Bearer " + link.pass, forHTTPHeaderField: "Authorization")
        let (bytes, response) = try await session.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw WireError.invalidResponse }
        return bytes
    }

    /// Whether the computer still has a file, without downloading it.
    func hasFile(_ path: String, on link: Link) async throws -> Bool {
        guard var parts = URLComponents(url: link.address.appendingPathComponent("v1/file"), resolvingAgainstBaseURL: false) else { throw WireError.invalidOffer }
        parts.queryItems = [URLQueryItem(name: "path", value: path)]
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let url = parts.url else { throw WireError.invalidOffer }
        var request = URLRequest(url: url)
        request.setValue("Bearer " + link.pass, forHTTPHeaderField: "Authorization")
        let (stream, response) = try await session.bytes(for: request)
        stream.task.cancel()
        switch (response as? HTTPURLResponse)?.statusCode {
        case 200: return true
        case 404: return false
        default: throw WireError.invalidResponse
        }
    }

    func connect(_ link: Link) async throws {
        guard !link.fingerprint.isEmpty else { throw WireError.invalidOffer }
        guard var url = URLComponents(url: link.address, resolvingAgainstBaseURL: false) else { throw WireError.invalidOffer }
        url.scheme = "wss"
        url.path = "/v1/rpc"
        guard let endpoint = url.url else { throw WireError.invalidOffer }
        startedAt = Date()
        var request = URLRequest(url: endpoint, timeoutInterval: LinkAttempts.limit)
        request.setValue("Bearer " + link.pass, forHTTPHeaderField: "Authorization")
        let socket = session.webSocketTask(with: request)
        socket.maximumMessageSize = 80 * 1024 * 1024
        self.socket = socket
        socket.resume()
        Task { await receive(socket) }
        // The road can take the connection and then carry nothing: no certificate, no error, no end. So it is ended here.
        let silent = Task { [weak self] in
            try? await Task.sleep(for: .seconds(LinkAttempts.silentLimit))
            guard !Task.isCancelled, let self, self.stage == .opening else { return }
            self.tooSilent = true
            self.abort()
        }
        defer { silent.cancel() }
        do {
            try await limited(LinkAttempts.limit) {
                try await self.send(["type": "hello", "device": Self.facts(), "tools": Self.advertisedTools()], on: socket)
            }
            helloSent = true
        } catch {
            abort()
            throw tooSilent ? StepTimedOut() : error
        }
    }

    private func send(_ frame: [String: Any], on task: URLSessionWebSocketTask) async throws {
        let bytes = try JSONSerialization.data(withJSONObject: frame)
        try await task.send(.string(String(decoding: bytes, as: UTF8.self)))
    }

    func call(_ method: String, _ arguments: [Any], timeoutSeconds: Int? = nil) async throws -> Any {
        guard let socket else { throw WireError.disconnected }
        let id = UUID().uuidString
        let timeout: Int
        if let timeoutSeconds {
            timeout = timeoutSeconds
        } else {
            switch method {
            case "files.savePasted": timeout = 120
            case "voice.noteAudio": timeout = 180
            case "vault.totp.enrol": timeout = 150
            case "voice.takeChunk": timeout = 60
            case "apps.catalog", "apps.connectLink": timeout = 65
            default: timeout = 30
            }
        }
        let bytes = try JSONSerialization.data(withJSONObject: ["type": "call", "id": id, "method": method, "args": arguments])
        // A small request that cannot even leave the phone is on a dead link, so its time runs from the start: waiting
        // for the send to finish first left it, and the heartbeat, with no limit at all. A file may take long to leave.
        let large = bytes.count > 64 * 1024
        let giveUp: @MainActor () -> Void = { [weak self] in
            self?.pending.removeValue(forKey: id)?.resume(throwing: WireError.disconnected)
        }
        return try await withCheckedThrowingContinuation { continuation in
            pending[id] = continuation
            if !large {
                Task {
                    try? await Task.sleep(for: .seconds(timeout))
                    giveUp()
                }
            }
            Task {
                do {
                    try await socket.send(.string(String(decoding: bytes, as: UTF8.self)))
                    if large {
                        try await Task.sleep(for: .seconds(timeout))
                        giveUp()
                    }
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
                lastFrameAt = Date()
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
        // Nobody there to say goodbye to: a wait for the goodbye is what kept a half-open connection on the network.
        guard spoke else { abort(); return }
        drop(saying: .normalClosure)
        // Invalidating at once killed the TCP connection before the close frame left: the node logged 1006 for our
        // own close. Let the close handshake finish, then drop the session.
        // Off screen iOS may freeze the app before two seconds are over, so the goodbye is short there.
        let session = self.session
        let goodbye = UIApplication.shared.applicationState == .background ? 0.3 : 2
        Task { try? await Task.sleep(for: .seconds(goodbye)); session.invalidateAndCancel() }
    }

    /// Ends it now, with nothing left on the network and no `onClose`: for a connection that never got through.
    func abort() {
        drop(saying: nil)
        session.invalidateAndCancel()
    }

    /// `close` that returns once nothing is left of the connection, for work iOS freezes the moment it says it is done.
    func shut() async {
        guard spoke else { abort(); return }
        drop(saying: .normalClosure)
        try? await Task.sleep(for: .milliseconds(500))
        session.invalidateAndCancel()
    }

    private func drop(saying code: URLSessionWebSocketTask.CloseCode?) {
        let old = socket
        socket = nil
        if let code { old?.cancel(with: code, reason: nil) } else { old?.cancel() }
        let waiting = Array(pending.values)
        pending.removeAll()
        for continuation in waiting { continuation.resume(throwing: WireError.disconnected) }
    }
}

extension NodeClient {
    func upload(_ take: VoiceTake, onProgress: (@MainActor (Double) -> Void)? = nil) async throws {
        func checked(_ method: String, _ body: [String: Any]) async throws -> (received: Int, done: Bool) {
            guard let reply = try await call(method, [body]) as? [String: Any],
                  reply["ok"] as? Bool == true else {
                let reason = (try? JSONSerialization.data(withJSONObject: body)) != nil
                    ? "The node could not confirm the recording. Your audio is still here. Try sending again."
                    : "The node could not confirm the recording."
                throw WireError.rejected(reason)
            }
            if reply["state"] as? String == "done" {
                return (take.pcm.count, true)
            }
            guard let count = (reply["received"] as? NSNumber)?.intValue,
                  (0...take.pcm.count).contains(count) else {
                throw WireError.rejected("The node could not confirm the recording. Your audio is still here. Try sending again.")
            }
            return (count, false)
        }

        let startReply = try await checked("voice.takeStart", take.start)
        if startReply.done {
            onProgress?(1.0)
            return
        }
        var offset = startReply.received
        onProgress?(min(0.95, Double(offset) / Double(max(1, take.pcm.count))))
        var retries = 0
        while offset < take.pcm.count {
            do {
                let next = try await checked("voice.takeChunk", take.chunk(at: offset))
                if next.done {
                    onProgress?(1.0)
                    return
                }
                guard next.received > offset else { throw WireError.invalidResponse }
                offset = next.received
                onProgress?(min(0.95, Double(offset) / Double(max(1, take.pcm.count))))
                retries = 0
            } catch {
                retries += 1
                if retries >= 3 || !open { throw error }
                try? await Task.sleep(for: .milliseconds(350 * retries))
                let resync = try await checked("voice.takeStart", take.start)
                if resync.done {
                    onProgress?(1.0)
                    return
                }
                offset = resync.received
            }
        }
        let endReply = try await checked("voice.takeEnd", take.finish)
        guard endReply.done || endReply.received == take.pcm.count else { throw WireError.invalidResponse }
        onProgress?(1.0)
    }
}
