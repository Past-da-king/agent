import AgentProtocol
import AVFoundation
import UIKit
import CryptoKit
import UniformTypeIdentifiers
import Foundation

@MainActor
final class ChatModel: ObservableObject {
    @Published private(set) var link: Link?
    @Published private(set) var rows: [ChatRow] = []
    @Published private(set) var online = false
    @Published private(set) var thinking = false
    @Published private(set) var busy = false
    @Published var error: String?
    @Published var pairingStatus: String?
    @Published var openComposer = false
    @Published var revision = 0
    @Published var threadRevision = 0
    @Published var draft = ""
    @Published private(set) var recording = false
    @Published private(set) var audio: URL?
    @Published var vaultRef: String? { didSet { draftChanged() } }
    @Published var wakes: [Wake] = []
    @Published var received = Inbox.files
    private var schedule: Task<Void, Never>?
    func request(_ name: String, _ args: [Any]) async throws -> Any {
        #if DEBUG
        if fixture, name == "media.fetch", let ask = args.first as? [String: Any],
           let token = ask["token"] as? String, let data = UIImage(named: "AgentMark")?.pngData() {
            return ["chat": "main", "token": token, "mime": "image/png", "size": data.count,
                    "offset": 0, "length": data.count, "bytes": ["$b64": data.base64EncodedString()]] as [String: Any]
        }
        #endif
        guard let client, online else { throw WireError.disconnected }
        return try await client.call(name, args)
    }

    private func applyWakes(_ snapshot: [String: Any]) {
        wakes = Wake.parse(snapshot, device: link?.deviceID)
        schedule?.cancel()
        schedule = Task { await Wake.schedule(wakes) }
    }

    func respond(_ wake: Wake, snooze: Bool) async {
        do {
            _ = try await request(snooze ? "wakeups.snooze" : "wakeups.ack", [wake.id])
            if let snapshot = try await request("wakeups.list", []) as? [String: Any] { applyWakes(snapshot) }
        } catch { self.error = error.localizedDescription }
    }

    let library = AudioLibrary()
    @Published var file: URL? { didSet { draftChanged() } }

    func registerPush() async {
        guard online, !fixture, let client, let token = UserDefaults.standard.string(forKey: "pushToken") else { return }
        do { _ = try await client.call("push.register", [token]) }
        catch { self.error = "Push registration failed. Check node support and reconnect." }
    }

    func answer(_ row: ChatRow, _ option: String) async {
        if fixture {
            fixtureReply(row, key: "answer", value: option)
            return
        }
        guard online, !busy, let client, (row.metadata["options"] as? [String])?.contains(option) == true else { return }
        busy = true
        defer { busy = false }
        do { _ = try await client.call("chat.answer", [row.id, option]) }
        catch { self.error = error.localizedDescription }
    }

    func playNote(_ row: ChatRow) async {
        guard let client, !recording, let name = row.metadata["file"] as? String else { return }
        let key = URL(fileURLWithPath: "/remote").appendingPathComponent(name)
        if library.playing == key { library.stop(); return }
        do {
            guard let reply = try await client.call("voice.noteAudio", [name]) as? [String: Any],
                  let encoded = reply["$b64"] as? String, let bytes = Data(base64Encoded: encoded),
                  !recording else { throw WireError.invalidResponse }
            try library.play(key, bytes: bytes)
        } catch { self.error = error.localizedDescription }
    }

    @Published var agentName = UserDefaults.standard.string(forKey: "assistantName") ?? "Agent"
    func meter() -> (Double, Int) {
        guard let recorder else { return (0,0) }
        recorder.updateMeters()
        return (min(1, pow(10, Double(recorder.averagePower(forChannel: 0))/35)), Int(recorder.currentTime))
    }
    private var recorder: AVAudioRecorder?
    private var client: NodeClient?
    private var changedIDs: Set<String> = []
    private var snapshotInProgress = false
    private var retryID: String?
    private var retryContent: [String] = []
    private var uncertainSend = false
    #if DEBUG
    let fixture = ProcessInfo.processInfo.arguments.contains("--ui-fixture")
    #else
    let fixture = false
    #endif

    func consumeDraft() {
        guard link != nil, draft.isEmpty, let text = UserDefaults.standard.string(forKey: "shortcutDraft") else { return }
        draft = text
        openComposer = true
        UserDefaults.standard.removeObject(forKey: "shortcutDraft")
    }

    func start() async {
        if fixture { agentName = "Iris" }
        #if DEBUG
        if fixture && ProcessInfo.processInfo.arguments.contains("--preview-media") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "MacBook Air")
            online = true
            let token = String(repeating: "a", count: 32)
            rows = [
                ChatRow(id: "media-request", kind: "user", text: "Show me the new icon.", createdAt: 1),
                ChatRow(id: "media", kind: "media", text: "Agent for iPhone", createdAt: 2,
                        meta: #"{"kind":"image","src":"agent-media://f/\#(token)"}"#)
            ]
            if let data = UIImage(named: "AgentMark")?.pngData() {
                let hash = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
                do {
                    let result = try await Inbox.shared.receive(["name":"Agent.png", "size":data.count, "total":1,
                        "transferId":"sample-icon", "index":0, "sha256":hash, "dataBase64":data.base64EncodedString()])
                    if result["status"] as? String == "received" { received = Inbox.files }
                } catch { self.error = error.localizedDescription }
            }
            return
        }
        #endif
        if fixture && ProcessInfo.processInfo.arguments.contains("--preview-empty") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "MacBook Air")
            online = true
            return
        }
        if fixture, ProcessInfo.processInfo.arguments.contains("--preview-review") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "Demo node")
            online = true
            rows = [
                ChatRow(id: "question", kind: "question", text: "Which week should I compare?", createdAt: 1,
                        meta: #"{"options":["Last week","This week"]}"#),
                ChatRow(id: "approval", kind: "approval", text: "Share the weekly report?", createdAt: 2,
                        meta: #"{"details":"Share a read-only copy with the project team."}"#)
            ]
            return
        }
        if fixture, ProcessInfo.processInfo.arguments.contains("--preview-chart") {
            link = Link(address: URL(string: "https://node.example")!, fingerprint: "", pass: "", name: "Demo node")
            online = true
            rows = [ChatRow(id: "chart", kind: "agent", text: """
            ```openui-lang
            root = Card([title, chart, note])
            title = CardHeader("Tasks completed", "Monday to Friday")
            chart = BarChart(["Mon","Tue","Wed","Thu","Fri"], [Series("Tasks", [5,8,6,9,4])])
            note = MarkDownRenderer("Thursday was the busiest day with nine tasks completed.", "clear")
            ```
            """, createdAt: 1)]
            return
        }
        if fixture, ProcessInfo.processInfo.arguments.contains("--preview-chat"), let offer = try? PairOffer(address: "node.example", code: "ABCD2345") {
            await pair(offer, checkedFingerprint: nil)
            await send("Check the link")
            return
        }
        guard !fixture, link == nil, let saved = LinkStore.load() else { return }
        link = saved
        consumeDraft()
        await connect()
    }

    func pair(_ offer: PairOffer, checkedFingerprint: String?) async {
        guard !busy else { return }
        busy = true
        error = nil
        defer { busy = false }
        do {
            if fixture {
                link = Link(address: offer.addresses[0], fingerprint: "", pass: "", name: "Demo node")
                online = true
                draft = ProcessInfo.processInfo.environment["FIXTURE_TEXT"] ?? ""
                return
            }
            defer { pairingStatus = nil }
            let paired = try await NodeClient.pair(offer, checkedFingerprint: checkedFingerprint) { self.pairingStatus = $0 }
            try LinkStore.save(paired)
            if link != nil {
                client?.close()
                client = nil
                online = false
                rows = []
                wakes = []
                library.stop()
                vaultRef = nil
                draft = ""
                audio = nil
                file = nil
                agentName = "Agent"
                UserDefaults.standard.set(agentName, forKey: "assistantName")
            }
            link = paired
            consumeDraft()
            await connect()
        } catch { self.error = error.localizedDescription }
    }

    private var connecting = false
    func resume() async {
        guard !fixture, !connecting, link != nil else { return }
        if online, let client {
            do {
                try await refresh(client)
                if let snapshot = try await client.call("wakeups.list", []) as? [String: Any] { applyWakes(snapshot) }
                return
            } catch { if self.client !== client { return } }
        }
        await connect()
    }

    func connect() async {
        guard !connecting, !fixture else { return }
        connecting = true
        defer { connecting = false }
        guard let link else { return }
        client?.close()
        online = false
        thinking = false
        error = nil
        let node = NodeClient(link: link)
        client = node
        node.onEvent = { [weak self, weak node] name, payload in
            guard let self, self.client === node else { return }
            self.handle(name, payload)
        }
        node.onClose = { [weak self, weak node] in
            guard let self, self.client === node else { return }
            self.online = false
            self.thinking = false
        }
        do {
            try await node.connect(link)
            try await refresh(node)
            let state = try await node.call("chat.state", ["main"]) as? [String: Any]
            guard client === node else { return }
            thinking = state?["running"] as? Bool ?? false
            online = true
            if let snapshot = try? await node.call("wakeups.list", []) as? [String: Any], client === node { applyWakes(snapshot) }
            Task {
                if let settings = try? await node.call("settings.get", []) as? [String: Any],
                   let name = (settings["agentName"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                   !name.isEmpty, client === node {
                    agentName = name
                    UserDefaults.standard.set(name, forKey: "assistantName")
                }
            }
            await registerPush()
        } catch {
            if client === node {
                node.close()
                self.error = error.localizedDescription
            }
        }
    }

    private func refresh(_ node: NodeClient) async throws {
        guard !snapshotInProgress else { return }
        snapshotInProgress = true
        changedIDs.removeAll()
        defer { snapshotInProgress = false }
        let page = try await node.call("data.list", ["chat_item", ["v": 2, "limit": 100]])
        guard let snapshot = page as? [[String: Any]], client === node else { throw WireError.invalidResponse }
        let merged = snapshot.compactMap(decode).filter { !changedIDs.contains($0.id) && visible($0) }
        rows = (merged + rows.filter { changedIDs.contains($0.id) }).sorted(by: chronological)
    }

    private func visible(_ row: ChatRow) -> Bool {
        guard ["user", "agent", "notice", "media", "question", "approval", "voice_note"].contains(row.kind) else { return false }
        if row.isPendingApproval || (row.kind == "question" && (row.metadata["answer"] as? String ?? "").isEmpty) { return true }
        return row.belongsToMain && row.metadata["visibility"] as? String != "background"
    }

    private func chronological(_ lhs: ChatRow, _ rhs: ChatRow) -> Bool {
        (lhs.createdAt, lhs.id) < (rhs.createdAt, rhs.id)
    }

    private func decode(_ object: [String: Any]) -> ChatRow? {
        guard let data = try? JSONSerialization.data(withJSONObject: object) else { return nil }
        return try? JSONDecoder().decode(ChatRow.self, from: data)
    }

    private func handle(_ name: String, _ payload: [String: Any]) {
        if name.hasSuffix("helpers.cards") || name.hasSuffix("apps.changed") || name.hasSuffix("profiles.changed") || (name.hasSuffix("data.changed") && payload["entity"] as? String != "chat_item") { revision += 1 }
        if name == "wakeups.changed" { applyWakes(payload) }
        if name == "device.command", payload["kind"] as? String == "tool", payload["tool"] as? String == "receive_file",
           let id = payload["id"] as? String, let args = payload["args"] as? [String: Any], let client {
            Task {
                do {
                    let result = try await Inbox.shared.receive(args)
                    if result["status"] as? String == "received" { received = Inbox.files }
                    _ = try? await client.call("device.result", [id, true, result])
                } catch { _ = try? await client.call("device.result", [id, false, error.localizedDescription]) }
            }
        }
        if name == "agent:evt:data.changed" {
            if payload["reset"] as? Bool == true, let node = client {
                Task { try? await refresh(node) }
                return
            }
            guard payload["entity"] as? String == "chat_item" else { return }
            threadRevision += 1
            let row = (payload["row"] as? [String: Any]).flatMap(decode)
            guard let id = row?.id ?? payload["id"] as? String else { return }
            if snapshotInProgress { changedIDs.insert(id) }
            rows.removeAll { $0.id == id }
            if payload["deleted"] as? Bool != true, let row, visible(row) {
                rows.append(row)
                rows.sort(by: chronological)
            }
        }
        if name == "agent:evt:chat.event", ["", "main"].contains(payload["chat"] as? String ?? "") {
            switch payload["type"] as? String {
            case "run_started": thinking = true
            case "run_finished":
                thinking = false
                if let error = payload["error"] as? String, !error.isEmpty { self.error = error }
            default: break
            }
        }
    }

    var canSend: Bool {
        online && !busy && !recording && (!draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || audio != nil || file != nil)
    }

    func send(_ text: String? = nil) async {
        let words = (text ?? draft).trimmingCharacters(in: .whitespacesAndNewlines)
        let clip = text == nil ? audio : nil
        let document = text == nil ? file : nil
        guard online, !busy, !recording, !words.isEmpty || clip != nil || document != nil else { return }
        if fixture {
            draft = ""
            let time = Int64(Date().timeIntervalSince1970 * 1000)
            rows = [ChatRow(id: "fixture-user", kind: "user", text: words, createdAt: time)]
            thinking = true
            try? await Task.sleep(for: .milliseconds(500))
            handle("agent:evt:data.changed", ["entity": "chat_item", "row": [
                "id": "fixture-agent", "kind": "agent", "text": "The node is reachable.", "createdAt": time + 1]])
            try? await Task.sleep(for: .milliseconds(750))
            handle("agent:evt:data.changed", ["entity": "chat_item", "row": [
                "id": "fixture-agent", "kind": "agent", "createdAt": time + 1,
                "text": """
                The node is reachable.

                ```openui-lang
                root = Stack([report])
                report = Card([title, summary, checks])
                title = CardHeader("Link check", "Demo node")
                summary = Callout("success", "Connected", "The node answered the simulated request.")
                checks = EntityList([{left:"Transport", right:"WebSocket"}, {left:"Result", right:"Ready"}])
                ```
                """]])
            thinking = false
            return
        }

        guard let client else { return }
        busy = true
        error = nil
        defer { busy = false }
        do {
            var attachments: [[String: Any]] = []
            for clip in [clip, document].compactMap({ $0 }) {
                let scoped = clip.startAccessingSecurityScopedResource()
                defer { if scoped { clip.stopAccessingSecurityScopedResource() } }
                guard let size = try clip.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= 20_000_000 else {
                    throw WireError.rejected("Choose a file under 20 MB.")
                }
                let bytes = try Data(contentsOf: clip)
                let saved = try await client.call("files.savePasted", [
                    clip == document ? clip.lastPathComponent : "Voice note.m4a", UTType(filenameExtension: clip.pathExtension)?.preferredMIMEType ?? "application/octet-stream", ["$b64": bytes.base64EncodedString()]
                ])
                guard let attachment = saved as? [String: Any], attachment["path"] is String else { throw WireError.invalidResponse }
                attachments.append(attachment)
            }
            let content = [words, clip?.path ?? "", document?.path ?? "", text == nil ? (vaultRef ?? "") : ""]
            let id = (retryContent == content ? retryID : nil) ?? UUID().uuidString.lowercased()
            retryContent = content
            retryID = id
            let suffix = text == nil ? (vaultRef.map { " {{vault:" + $0 + "}}" } ?? "") : ""
            let body: [String: Any] = [
                "sendId": id, "sentAt": Int64(Date().timeIntervalSince1970 * 1000),
                "fresh": false, "text": (words.isEmpty ? (document == nil ? "Listen to this voice note." : "Review the attached file.") : words) + suffix,
                "chat": "main", "attachments": attachments
            ]
            uncertainSend = true
            let result = try await client.call("chat.sendOnce", [body]) as? [String: Any]
            guard result?["accepted"] as? Bool == true else {
                uncertainSend = false
                throw WireError.rejected(result?["why"] as? String ?? "The node did not accept the message.")
            }
            uncertainSend = false
            retryID = nil
            if text == nil, words == draft.trimmingCharacters(in: .whitespacesAndNewlines) { draft = "" }
            if clip != nil { discardAudio() }
            if document != nil { file = nil }
            if text == nil { vaultRef = nil }
        } catch {
            self.error = uncertainSend
                ? "The node did not confirm delivery. Check the conversation. Retry keeps the same message ID."
                : error.localizedDescription
        }
    }

    func draftChanged() {
        if !busy { retryID = nil }
    }

    private func fixtureReply(_ row: ChatRow, key: String, value: String) {
        var meta = row.metadata
        meta[key] = value
        guard let data = try? JSONSerialization.data(withJSONObject: meta),
              let index = rows.firstIndex(where: { $0.id == row.id }) else { return }
        rows[index] = ChatRow(id: row.id, kind: row.kind, text: row.text, createdAt: row.createdAt,
                              meta: String(decoding: data, as: UTF8.self))
    }

    func decide(_ row: ChatRow, approve: Bool) async -> Bool {
        if fixture {
            fixtureReply(row, key: "decision", value: approve ? "approve" : "decline")
            return true
        }
        guard online, let client, !busy, row.isPendingApproval else { return false }
        busy = true
        error = nil
        defer { busy = false }
        do {
            _ = try await client.call("chat.decide", [row.id, approve ? "approve" : "decline"])
            return true
        } catch {
            self.error = error.localizedDescription
            return false
        }
    }

    func toggleRecording() async {
        if recording {
            recorder?.stop()
            recording = false
            recorder = nil
            try? AVAudioSession.sharedInstance().setActive(false)
            return
        }
        guard !busy, audio == nil else { return }
        busy = true
        defer { busy = false }
        guard await AVAudioApplication.requestRecordPermission() else {
            error = "Allow microphone access in Settings to record a voice note."
            return
        }
        library.stop()
        do {
            let url = try AudioLibrary.newClip()
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .default)
            try session.setActive(true)
            let recorder = try AVAudioRecorder(url: url, settings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 24_000, AVNumberOfChannelsKey: 1,
                AVEncoderBitRateKey: 48_000
            ])
            recorder.isMeteringEnabled = true
            guard recorder.record() else { throw WireError.rejected("The microphone could not start.") }
            self.recorder = recorder
            audio = url
            recording = true
        } catch {
            try? AVAudioSession.sharedInstance().setActive(false)
            self.error = error.localizedDescription
        }
    }

    func discardAudio() {
        library.stop()
        draftChanged()
        audio = nil
    }
}
