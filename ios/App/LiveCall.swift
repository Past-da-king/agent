import AVFoundation
import CallKit
import AgentProtocol
import SwiftUI

// The provider owns activation. Audio starts only after CallKit and the live service agree.
@MainActor
final class LiveCall: NSObject, ObservableObject, CXProviderDelegate {
    @Published var active = false
    @Published var status = ""
    private let provider: CXProvider
    private let controller = CXCallController()
    private var id = UUID()
    private var socket: URLSessionWebSocketTask?
    private var archive: CallArchive?
    private var engine = AVAudioEngine()
    private var speaker = AVAudioPlayerNode()
    private var activated = false, ready = false, tapped = false
    private var startTime: Int64 = 0
    private var lines = [[String: Any]]()
    private weak var model: ChatModel?
    private var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
    private var playerFormat: AVAudioFormat { AVAudioFormat(standardFormatWithSampleRate: 24000, channels: 1)! }

    override init() {
        let config = CXProviderConfiguration()
        config.supportedHandleTypes = [.generic]
        config.maximumCallGroups = 1
        config.maximumCallsPerCallGroup = 1
        config.includesCallsInRecents = false
        provider = CXProvider(configuration: config)
        super.init()
        provider.setDelegate(self, queue: .main)
    }

    func begin(_ model: ChatModel) async {
        guard !active, !model.recording, model.online else { return }
        active = true
        self.model = model
        status = "Connecting…"
        model.library.stop()
        id = UUID()
        let current = id
        startTime = now
        do {
            guard await AVAudioApplication.requestRecordPermission() else { throw WireError.rejected("Allow microphone access in Settings.") }
            guard active, current == id else { return }
            let start = CXStartCallAction(call: current, handle: CXHandle(type: .generic, value: model.agentName))
            try await controller.request(CXTransaction(action: start))
        } catch { failure(error) }
    }

    func end() async {
        guard active else { return }
        do { try await controller.request(CXTransaction(action: CXEndCallAction(call: id))) }
        catch { failure(error) }
    }

    nonisolated func providerDidReset(_ provider: CXProvider) {
        Task { @MainActor in self.finish() }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXStartCallAction) {
        Task { @MainActor in
            guard self.active, action.callUUID == self.id else { action.fail(); return }
            do {
                try AVAudioSession.sharedInstance().setCategory(.playAndRecord, mode: .voiceChat, options: [.allowBluetooth, .defaultToSpeaker])
                provider.reportOutgoingCall(with: self.id, startedConnectingAt: Date())
                action.fulfill()
                try await self.open(action.callUUID)
            } catch { if self.id == action.callUUID { self.failure(error) } }
        }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
        Task { @MainActor in
            guard action.callUUID == self.id else { action.fail(); return }
            self.finish()
            action.fulfill()
        }
    }

    nonisolated func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {
        Task { @MainActor in
            self.activated = true
            do { try self.startAudio() } catch { self.failure(error) }
        }
    }
    nonisolated func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {
        Task { @MainActor in self.activated = false; self.engine.pause() }
    }

    private func failure(_ error: Error) {
        guard active else { return }
        model?.error = (error as? WireError)?.localizedDescription ?? "The call ended. Check audio access and your connection."
        provider.reportCall(with: id, endedAt: Date(), reason: .failed)
        finish()
    }
    private func finish() {
        guard active else { return }
        active = false
        if tapped { engine.inputNode.removeTap(onBus: 0) }
        tapped = false
        engine.stop()
        archive = nil
        speaker.stop()
        engine = AVAudioEngine()
        speaker = AVAudioPlayerNode()
        activated = false
        ready = false
        socket?.cancel(with: .normalClosure, reason: nil)
        socket = nil
        let record: [String: Any] = ["session": id.uuidString, "source": "live", "startedAt": startTime,
                                     "durationMs": now - startTime, "lines": lines]
        if !lines.isEmpty, let model {
            Task {
                do { _ = try await model.request("voice.callSave", [record]) }
                catch { model.error = "Could not save the call transcript on the node." }
            }
        }
        lines = []
    }

    private func open(_ current: UUID) async throws {
        guard let model, let response = try await model.request("voice.liveToken", []) as? [String: Any] else { throw WireError.disconnected }
        guard active && current == id else { return }
        guard response["ok"] as? Bool == true,
              let base = response["url"] as? String, var url = URLComponents(string: base),
              url.scheme == "wss", url.host == "generativelanguage.googleapis.com", url.port == nil,
              url.user == nil, url.password == nil, url.path.hasSuffix("BidiGenerateContentConstrained"),
              let token = response["token"] as? String, !token.isEmpty,
              let name = response["model"] as? String, let voice = response["voice"] as? String
        else { throw WireError.rejected(response["error"] as? String ?? "The node cannot start this call.") }
        url.queryItems = [URLQueryItem(name: "access_token", value: token)]
        guard let endpoint = url.url else { throw WireError.invalidResponse }
        let ws = URLSession.shared.webSocketTask(with: endpoint)
        socket = ws
        ws.resume()
        let tool: [String: Any] = ["name": "delegate", "description": "Pass a task the user requests to their Agent.",
            "parameters": ["type": "OBJECT", "properties": ["message": ["type": "STRING"]], "required": ["message"]]]
        let setup: [String: Any] = ["model": name.hasPrefix("models/") ? name : "models/" + name,
            "generationConfig": ["responseModalities": ["AUDIO"], "speechConfig": ["voiceConfig": ["prebuiltVoiceConfig": ["voiceName": voice]]]],
            "inputAudioTranscription": [String: String](), "outputAudioTranscription": [String: String](),
            "tools": [["functionDeclarations": [tool]]]]
        try await send(["setup": setup])
        while socket === ws {
            let frame = try await ws.receive()
            guard socket === ws else { return }
            let data: Data
            switch frame {
            case let .string(text): data = Data(text.utf8)
            case let .data(raw): data = raw
            @unknown default: continue
            }
            guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { continue }
            if obj["setupComplete"] != nil {
                ready = true
                try startAudio()
            }
            if let content = obj["serverContent"] as? [String: Any] { render(content) }
            if let calls = (obj["toolCall"] as? [String: Any])?["functionCalls"] as? [[String: Any]] {
                for call in calls {
                    guard call["name"] as? String == "delegate", let ref = call["id"] as? String,
                          let message = (call["args"] as? [String: Any])?["message"] as? String else { continue }
                    let req = ["kind": "main", "target": "main", "message": message, "origin": "live_voice", "session": current.uuidString]
                    let result = try await model.request("voice.callHandoff", [req])
                    guard socket === ws else { return }
                    try await send(["toolResponse": ["functionResponses": [["name": "delegate", "id": ref, "response": result]]]])
                }
            }
        }
    }
    private func send(_ obj: [String: Any]) async throws {
        guard let socket else { throw WireError.disconnected }
        try await socket.send(.string(String(decoding: JSONSerialization.data(withJSONObject: obj), as: UTF8.self)))
    }

    private func startAudio() throws {
        guard active, ready, activated, !engine.isRunning else { return }
        if tapped { try engine.start(); speaker.play(); return }
        let input = engine.inputNode
        try input.setVoiceProcessingEnabled(true)
        let source = input.outputFormat(forBus: 0)
        guard let target = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16000, channels: 1, interleaved: false),
              let convert = AVAudioConverter(from: source, to: target) else { throw WireError.invalidResponse }
        let recording = try CallArchive(id: id, input: target, playback: playerFormat)
        archive = recording
        engine.attach(speaker)
        engine.connect(speaker, to: engine.mainMixerNode, format: playerFormat)
        let current = id
        input.installTap(onBus: 0, bufferSize: 2048, format: source) { [weak self] buffer, _ in
            guard let output = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: 8192) else { return }
            var consumed = false
            var error: NSError?
            _ = convert.convert(to: output, error: &error) { _, flag in
                if consumed { flag.pointee = .noDataNow; return nil }
                consumed = true
                flag.pointee = .haveData
                return buffer
            }
            guard error == nil, let samples = output.int16ChannelData?[0], output.frameLength > 0 else { return }
            recording.write(output, microphone: true)
            let pcm = Data(bytes: samples, count: Int(output.frameLength) * 2)
            Task { @MainActor in
                guard let self, self.active, self.id == current else { return }
                do { try await self.send(["realtimeInput": ["audio": ["data": pcm.base64EncodedString(), "mimeType": "audio/pcm;rate=16000"]]]) }
                catch { if self.id == current { self.failure(error) } }
            }
        }
        tapped = true
        try engine.start()
        speaker.play()
        provider.reportOutgoingCall(with: id, connectedAt: Date())
        status = "Live"
    }
    private func render(_ content: [String: Any]) {
        if content["interrupted"] as? Bool == true, engine.isRunning { speaker.stop(); speaker.play() }
        for (field, role) in [("inputTranscription", "you"), ("outputTranscription", "agent")] {
            if let text = (content[field] as? [String: Any])?["text"] as? String, !text.isEmpty {
                if let last = lines.last, last["who"] as? String == role {
                    lines[lines.count - 1]["text"] = (last["text"] as? String ?? "") + text
                } else { lines.append(["who": role, "text": text, "at": now]) }
            }
        }
        guard engine.isRunning, let turn = content["modelTurn"] as? [String: Any],
              let parts = turn["parts"] as? [[String: Any]] else { return }
        for part in parts {
            guard let raw = (part["inlineData"] as? [String: Any])?["data"] as? String,
                  let bytes = Data(base64Encoded: raw), bytes.count >= 2,
                  let buffer = AVAudioPCMBuffer(pcmFormat: playerFormat, frameCapacity: UInt32(bytes.count / 2)),
                  let dst = buffer.floatChannelData?[0] else { continue }
            buffer.frameLength = buffer.frameCapacity
            bytes.withUnsafeBytes { (src: UnsafeRawBufferPointer) in
                for i in 0..<Int(buffer.frameLength) { dst[i] = Float(src.loadUnaligned(fromByteOffset: 2 * i, as: Int16.self)) / 32768 }
            }
            archive?.write(buffer, microphone: false)
            speaker.scheduleBuffer(buffer)
        }
    }
}

// Separate local tracks survive network loss and can be exported independently.
private final class CallArchive: @unchecked Sendable {
    private let queue = DispatchQueue(label: "agent.call.archive")
    private let mic, output: AVAudioFile
    @MainActor init(id: UUID, input: AVAudioFormat, playback: AVAudioFormat) throws {
        let directory = AudioLibrary.directory
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        mic = try AVAudioFile(forWriting: directory.appending(path: "Mic-" + id.uuidString + ".caf"),
                              settings: input.settings, commonFormat: .pcmFormatInt16, interleaved: false)
        output = try AVAudioFile(forWriting: directory.appending(path: "Agent-" + id.uuidString + ".caf"),
                                 settings: playback.settings, commonFormat: .pcmFormatFloat32, interleaved: false)
    }
    func write(_ data: AVAudioPCMBuffer, microphone: Bool) {
        queue.async { [self] in
            do { try (microphone ? mic : output).write(from: data) }
            catch { Task { @MainActor in
                NotificationCenter.default.post(name: .init("archiveError"), object: nil)
            } }
        }
    }
}
