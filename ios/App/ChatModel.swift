import AgentProtocol
import AVFoundation
import Foundation

@MainActor
final class ChatModel: ObservableObject {
    @Published private(set) var link: Link?
    @Published private(set) var rows: [ChatRow] = []
    @Published private(set) var online = false
    @Published private(set) var thinking = false
    @Published private(set) var busy = false
    @Published var error: String?
    @Published var draft = ""
    @Published private(set) var recording = false
    @Published private(set) var audio: URL?
    private var recorder: AVAudioRecorder?
    private var client: NodeClient?
    private var changedIDs: Set<String> = []
    private var snapshotInProgress = false
    private var retryID: String?
    private var uncertainSend = false
    private let fixture = ProcessInfo.processInfo.arguments.contains("--ui-fixture")

    func start() async {
        guard !fixture, link == nil, let saved = LinkStore.load() else { return }
        link = saved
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
                return
            }
            let paired = try await NodeClient.pair(offer, checkedFingerprint: checkedFingerprint)
            try LinkStore.save(paired)
            link = paired
            await connect()
        } catch { self.error = error.localizedDescription }
    }

    func connect() async {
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
        let query: [String: Any] = ["chat": "main", "kinds": ["user", "agent", "notice", "approval", "voice_note"],
                                    "limit": 100, "newestFirst": true]
        guard let snapshot = try await node.call("data.where", ["chat_item", query]) as? [[String: Any]],
              client === node else { throw WireError.invalidResponse }
        let merged = snapshot.compactMap(decode).filter { !changedIDs.contains($0.id) && visible($0) }
        rows = (merged + rows.filter { changedIDs.contains($0.id) }).sorted(by: chronological)
    }

    private func visible(_ row: ChatRow) -> Bool {
        guard ["user", "agent", "notice", "approval", "voice_note"].contains(row.kind) else { return false }
        if row.isPendingApproval { return true }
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
        if name == "agent:evt:data.changed" {
            if payload["reset"] as? Bool == true, let node = client {
                Task { try? await refresh(node) }
                return
            }
            guard payload["entity"] as? String == "chat_item" else { return }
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

    func send(_ text: String? = nil) async {
        let words = (text ?? draft).trimmingCharacters(in: .whitespacesAndNewlines)
        let clip = text == nil ? audio : nil
        guard online, !busy, !recording, !words.isEmpty || clip != nil else { return }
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
            if let clip {
                let bytes = try Data(contentsOf: clip)
                let saved = try await client.call("files.savePasted", [
                    "Voice note.m4a", "audio/mp4", ["$b64": bytes.base64EncodedString()]
                ])
                guard let attachment = saved as? [String: Any], attachment["path"] is String else { throw WireError.invalidResponse }
                attachments.append(attachment)
            }
            let id = retryID ?? UUID().uuidString.lowercased()
            retryID = id
            let body: [String: Any] = [
                "sendId": id, "sentAt": Int64(Date().timeIntervalSince1970 * 1000),
                "fresh": false, "text": words.isEmpty ? "Listen to this voice note." : words,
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
        } catch {
            self.error = uncertainSend
                ? "The node did not confirm delivery. Check the conversation. Retry keeps the same message ID."
                : error.localizedDescription
        }
    }

    func draftChanged() {
        if !busy { retryID = nil }
    }

    func decide(_ row: ChatRow, approve: Bool) async -> Bool {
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
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".m4a")
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .default)
            try session.setActive(true)
            let recorder = try AVAudioRecorder(url: url, settings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 24_000, AVNumberOfChannelsKey: 1,
                AVEncoderBitRateKey: 48_000
            ])
            guard recorder.record(forDuration: 120) else { throw WireError.rejected("The microphone could not start.") }
            self.recorder = recorder
            audio = url
            recording = true
            Task { [weak self, weak recorder] in
                try? await Task.sleep(for: .seconds(120))
                guard let self, self.recording, self.recorder === recorder else { return }
                await self.toggleRecording()
            }
        } catch {
            try? FileManager.default.removeItem(at: url)
            try? AVAudioSession.sharedInstance().setActive(false)
            self.error = error.localizedDescription
        }
    }

    func discardAudio() {
        if let audio { try? FileManager.default.removeItem(at: audio) }
        audio = nil
    }
}
