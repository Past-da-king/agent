import AVFoundation
import AgentProtocol
import SwiftUI

struct CallCaption: Identifiable, Equatable {
    let id: UUID
    let who: String
    var text: String
    let at: Int64
}

// Direct AVAudioSession + AVAudioEngine live voice call (no CallKit dependency, reliable on sideloaded builds).
@MainActor
final class LiveCall: NSObject, ObservableObject {
    @Published var active = false
    @Published var presented = false
    @Published var status = ""
    @Published var muted = false
    @Published var speakerOn = true
    @Published var elapsed = 0
    @Published var captions: [CallCaption] = []
    @Published var errorMessage: String?

    private var id = UUID()
    private var socket: URLSessionWebSocketTask?
    private var urlSession: URLSession?
    private var archive: CallArchive?
    private var engine = AVAudioEngine()
    private var speaker = AVAudioPlayerNode()
    private var tapped = false
    private var startTime: Int64 = 0
    private var clock: Task<Void, Never>?
    private var loopTask: Task<Void, Never>?
    private weak var model: ChatModel?
    private var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
    private var playerFormat: AVAudioFormat { AVAudioFormat(standardFormatWithSampleRate: 24_000, channels: 1)! }

    func begin(_ model: ChatModel) async {
        if active {
            presented = true
            return
        }
        guard !model.recording else {
            model.error = "Finish or discard your voice note before starting a call."
            return
        }
        guard model.online || model.fixture else {
            model.error = "Connect to your server before starting a call."
            return
        }
        self.model = model
        active = true
        presented = true
        muted = false
        speakerOn = true
        elapsed = 0
        captions = []
        errorMessage = nil
        status = "Connecting…"
        model.library.stop()
        id = UUID()
        let current = id
        startTime = now

        #if DEBUG
        if model.fixture {
            status = "Live"
            elapsed = 42
            captions = [
                CallCaption(id: UUID(), who: "agent", text: "Hi Ayanda, I'm here. What would you like me to handle?", at: now - 35_000),
                CallCaption(id: UUID(), who: "you", text: "Check the iPhone build status and summarise what's running.", at: now - 18_000),
                CallCaption(id: UUID(), who: "agent", text: "Two helpers are running on Studio launch. I'll send a note as soon as they finish.", at: now - 5_000)
            ]
            return
        }
        #endif

        do {
            guard await AVAudioApplication.requestRecordPermission() else {
                throw WireError.rejected("Allow microphone access in Settings to call.")
            }
            guard active, current == id else { return }

            let audioSession = AVAudioSession.sharedInstance()
            try audioSession.setCategory(
                .playAndRecord,
                mode: .voiceChat,
                options: [.allowBluetooth, .allowBluetoothA2DP, .defaultToSpeaker]
            )
            try audioSession.setPreferredSampleRate(16_000)
            try audioSession.setActive(true)
            try? audioSession.overrideOutputAudioPort(.speaker)

            loopTask?.cancel()
            loopTask = Task { [weak self] in
                guard let self else { return }
                do {
                    try await self.open(current)
                } catch {
                    if !Task.isCancelled, self.active, self.id == current {
                        self.failure(error)
                    }
                }
            }
        } catch {
            failure(error)
        }
    }

    func end() async {
        presented = false
        guard active else { return }
        finish()
    }

    func toggleMute() {
        muted.toggle()
    }

    func toggleSpeaker() {
        speakerOn.toggle()
        #if DEBUG
        if model?.fixture == true { return }
        #endif
        let session = AVAudioSession.sharedInstance()
        try? session.overrideOutputAudioPort(speakerOn ? .speaker : .none)
    }

    private func failure(_ error: Error) {
        guard active else { return }
        let detail = (error as? WireError)?.localizedDescription ?? error.localizedDescription
        let clean = detail.trimmingCharacters(in: .whitespacesAndNewlines)
        let message = clean.isEmpty ? "The call ended unexpectedly." : clean
        errorMessage = message
        model?.error = message
        finish(keepError: true)
    }

    private func finish(keepError: Bool = false) {
        guard active else { return }
        active = false
        status = keepError ? "Call ended" : ""
        clock?.cancel()
        clock = nil
        loopTask?.cancel()
        loopTask = nil

        if tapped { engine.inputNode.removeTap(onBus: 0) }
        tapped = false
        engine.stop()
        speaker.stop()
        archive = nil
        engine = AVAudioEngine()
        speaker = AVAudioPlayerNode()

        socket?.cancel(with: .normalClosure, reason: nil)
        socket = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil

        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)

        let rawLines: [[String: Any]] = captions.map { ["who": $0.who, "text": $0.text, "at": $0.at] }
        let record: [String: Any] = [
            "session": id.uuidString,
            "source": "live",
            "startedAt": startTime,
            "durationMs": max(0, now - startTime),
            "lines": rawLines
        ]
        if !rawLines.isEmpty, let model, !model.fixture {
            Task {
                do { _ = try await model.request("voice.callSave", [record]) }
                catch { model.error = "Could not save the call transcript on the node." }
            }
        }
    }

    private func open(_ current: UUID) async throws {
        guard let model else { throw WireError.disconnected }
        guard let response = try await model.request("voice.liveToken", []) as? [String: Any] else {
            throw WireError.rejected("No response from node for voice.liveToken.")
        }
        guard active && current == id else { return }
        guard response["ok"] as? Bool == true,
              let base = response["url"] as? String,
              var url = URLComponents(string: base),
              url.scheme == "wss",
              url.host == "generativelanguage.googleapis.com",
              url.port == nil,
              url.user == nil,
              url.password == nil,
              url.path.hasSuffix("BidiGenerateContentConstrained"),
              let token = response["token"] as? String, !token.isEmpty,
              let name = response["model"] as? String,
              let voice = response["voice"] as? String
        else {
            throw WireError.rejected(response["error"] as? String ?? "The node could not mint a live call token.")
        }

        // Best-effort context so the live voice model knows user name and active projects/helpers.
        let targets = (try? await model.request("voice.callTargets", [])) as? [String: Any]
        let settings = (try? await model.request("settings.get", [])) as? [String: Any]
        guard active && current == id else { return }

        url.queryItems = [URLQueryItem(name: "access_token", value: token)]
        guard let endpoint = url.url else { throw WireError.invalidResponse }

        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20
        let wsSession = URLSession(configuration: config)
        urlSession = wsSession
        let ws = wsSession.webSocketTask(with: endpoint)
        ws.maximumMessageSize = 16 * 1024 * 1024
        socket = ws
        ws.resume()

        let setup = buildSetup(modelName: name, voice: voice, agentName: model.agentName, settings: settings, targets: targets)
        try await send(["setup": setup], on: ws)

        while socket === ws && active {
            let frame = try await ws.receive()
            guard socket === ws && active else { return }
            let data: Data
            switch frame {
            case let .string(text): data = Data(text.utf8)
            case let .data(raw): data = raw
            @unknown default: continue
            }
            guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { continue }
            if obj["setupComplete"] != nil {
                try startAudio(current)
            }
            if let content = obj["serverContent"] as? [String: Any] {
                render(content)
            }
            if let calls = (obj["toolCall"] as? [String: Any])?["functionCalls"] as? [[String: Any]] {
                for call in calls {
                    guard let toolName = call["name"] as? String,
                          let ref = call["id"] as? String else { continue }
                    let args = call["args"] as? [String: Any] ?? [:]
                    let result = await runCallTool(name: toolName, args: args, sessionID: current.uuidString, model: model)
                    guard socket === ws && active else { return }
                    try await send([
                        "toolResponse": [
                            "functionResponses": [[
                                "name": toolName,
                                "id": ref,
                                "response": result
                            ]]
                        ]
                    ], on: ws)
                }
            }
        }
    }

    private func buildSetup(modelName: String, voice: String, agentName: String, settings: [String: Any]?, targets: [String: Any]?) -> [String: Any] {
        let userName = (settings?["userName"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var promptParts: [String] = [
            "You are \(agentName), a voice assistant on a live phone call" + (userName.isEmpty ? "." : " with \(userName)."),
            "Be concise, natural, and conversational. Spoken replies should be short and easy to follow.",
            "When the user asks you to run a task, inspect something, or send work to the assistant, call start_work.",
            "When answering an open approval or question, call answer_question. To check running work, call work_status."
        ]
        if let projects = targets?["projects"] as? [[String: Any]], !projects.isEmpty {
            let names = projects.compactMap { $0["name"] as? String }.prefix(12).joined(separator: ", ")
            if !names.isEmpty { promptParts.append("Active projects: \(names).") }
        }
        if let running = targets?["running"] as? [[String: Any]], !running.isEmpty {
            let labels = running.compactMap { $0["label"] as? String }.prefix(8).joined(separator: ", ")
            if !labels.isEmpty { promptParts.append("Currently running helpers: \(labels).") }
        }

        let startWork: [String: Any] = [
            "name": "start_work",
            "description": "Pass a task or request to the user's Agent (main chat or a specific project).",
            "parameters": [
                "type": "OBJECT",
                "properties": [
                    "message": ["type": "STRING", "description": "Clear instruction for the Agent."],
                    "target": ["type": "STRING", "description": "Optional target chat or project name. Omit for main chat."]
                ],
                "required": ["message"]
            ]
        ]
        let answerQuestion: [String: Any] = [
            "name": "answer_question",
            "description": "Reply to a pending question or approval card.",
            "parameters": [
                "type": "OBJECT",
                "properties": [
                    "answer": ["type": "STRING", "description": "The user's spoken answer or decision."],
                    "target": ["type": "STRING", "description": "Optional target id or project name."]
                ],
                "required": ["answer"]
            ]
        ]
        let workStatus: [String: Any] = [
            "name": "work_status",
            "description": "Check running helpers, projects, and pending items on the node.",
            "parameters": ["type": "OBJECT", "properties": [String: Any]()]
        ]

        return [
            "model": modelName.hasPrefix("models/") ? modelName : "models/" + modelName,
            "systemInstruction": ["parts": [["text": promptParts.joined(separator: " ")]]],
            "generationConfig": [
                "responseModalities": ["AUDIO"],
                "speechConfig": [
                    "voiceConfig": [
                        "prebuiltVoiceConfig": ["voiceName": voice]
                    ]
                ]
            ],
            "inputAudioTranscription": [String: String](),
            "outputAudioTranscription": [String: String](),
            "tools": [["functionDeclarations": [startWork, answerQuestion, workStatus]]]
        ]
    }

    private func runCallTool(name: String, args: [String: Any], sessionID: String, model: ChatModel) async -> [String: Any] {
        do {
            switch name {
            case "work_status":
                let value = try await model.request("voice.callTargets", [])
                return (value as? [String: Any]) ?? ["ok": true, "result": String(describing: value)]
            case "answer_question":
                let answer = (args["answer"] as? String) ?? ""
                let target = (args["target"] as? String) ?? "main"
                let req: [String: Any] = [
                    "kind": "answer",
                    "target": target.isEmpty ? "main" : target,
                    "message": answer,
                    "origin": "live_voice",
                    "session": sessionID
                ]
                let value = try await model.request("voice.callHandoff", [req])
                return (value as? [String: Any]) ?? ["ok": true]
            default:
                let message = (args["message"] as? String) ?? ""
                let target = (args["target"] as? String) ?? "main"
                let req: [String: Any] = [
                    "kind": target == "main" || target.isEmpty ? "main" : "project",
                    "target": target.isEmpty ? "main" : target,
                    "message": message,
                    "origin": "live_voice",
                    "session": sessionID
                ]
                let value = try await model.request("voice.callHandoff", [req])
                return (value as? [String: Any]) ?? ["ok": true]
            }
        } catch {
            return ["ok": false, "error": error.localizedDescription]
        }
    }

    private func send(_ obj: [String: Any], on task: URLSessionWebSocketTask? = nil) async throws {
        guard let ws = task ?? socket else { throw WireError.disconnected }
        let bytes = try JSONSerialization.data(withJSONObject: obj)
        try await ws.send(.string(String(decoding: bytes, as: UTF8.self)))
    }

    private func startAudio(_ current: UUID) throws {
        guard active, current == id, !engine.isRunning else { return }
        if tapped {
            try engine.start()
            speaker.play()
            return
        }

        let input = engine.inputNode
        // Voice processing improves echo cancellation, but some Bluetooth routes reject it; fall back safely.
        do { try input.setVoiceProcessingEnabled(true) } catch { }

        let hwOut = input.outputFormat(forBus: 0)
        let source = (hwOut.sampleRate > 0 && hwOut.channelCount > 0) ? hwOut : input.inputFormat(forBus: 0)
        guard source.sampleRate > 0, source.channelCount > 0 else {
            throw WireError.rejected("Microphone audio format is unavailable on this route.")
        }
        guard let target = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16_000, channels: 1, interleaved: false),
              let convert = AVAudioConverter(from: source, to: target) else {
            throw WireError.rejected("Could not configure call audio converter.")
        }

        archive = try? CallArchive(id: id, input: target, playback: playerFormat)
        let recording = archive
        engine.attach(speaker)
        engine.connect(speaker, to: engine.mainMixerNode, format: playerFormat)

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
            recording?.write(output, microphone: true)
            let pcm = Data(bytes: samples, count: Int(output.frameLength) * 2)
            Task { @MainActor in
                guard let self, self.active, self.id == current, !self.muted else { return }
                do {
                    try await self.send([
                        "realtimeInput": [
                            "audio": [
                                "data": pcm.base64EncodedString(),
                                "mimeType": "audio/pcm;rate=16000"
                            ]
                        ]
                    ])
                } catch {
                    if self.active && self.id == current { self.failure(error) }
                }
            }
        }

        tapped = true
        engine.prepare()
        try engine.start()
        speaker.play()
        status = "Live"

        clock?.cancel()
        clock = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                guard let self, self.active, self.id == current else { return }
                self.elapsed += 1
            }
        }
    }

    private func render(_ content: [String: Any]) {
        if content["interrupted"] as? Bool == true, engine.isRunning {
            speaker.stop()
            speaker.play()
        }
        for (field, role) in [("inputTranscription", "you"), ("outputTranscription", "agent")] {
            if let text = (content[field] as? [String: Any])?["text"] as? String, !text.isEmpty {
                if let last = captions.last, last.who == role {
                    captions[captions.count - 1].text += text
                } else {
                    captions.append(CallCaption(id: UUID(), who: role, text: text, at: now))
                }
            }
        }
        guard engine.isRunning,
              let turn = content["modelTurn"] as? [String: Any],
              let parts = turn["parts"] as? [[String: Any]] else { return }
        for part in parts {
            guard let raw = (part["inlineData"] as? [String: Any])?["data"] as? String,
                  let bytes = Data(base64Encoded: raw), bytes.count >= 2,
                  let buffer = AVAudioPCMBuffer(pcmFormat: playerFormat, frameCapacity: UInt32(bytes.count / 2)),
                  let dst = buffer.floatChannelData?[0] else { continue }
            buffer.frameLength = buffer.frameCapacity
            bytes.withUnsafeBytes { (src: UnsafeRawBufferPointer) in
                for i in 0..<Int(buffer.frameLength) {
                    dst[i] = Float(src.loadUnaligned(fromByteOffset: 2 * i, as: Int16.self)) / 32768
                }
            }
            archive?.write(buffer, microphone: false)
            speaker.scheduleBuffer(buffer)
        }
    }
}

struct LiveCallSheet: View {
    @ObservedObject var call: LiveCall
    @ObservedObject var model: ChatModel
    let palette: Palette
    @Environment(\.dismiss) private var dismiss

    private var timerText: String {
        String(format: "%d:%02d", call.elapsed / 60, call.elapsed % 60)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Spacer(minLength: 8)
                ZStack {
                    if call.active {
                        Circle().stroke(palette.accent.opacity(0.18), lineWidth: 1.5).frame(width: 176, height: 176)
                        Circle().stroke(palette.accent.opacity(0.10), lineWidth: 1).frame(width: 220, height: 220)
                    }
                    Mark(size: 112, busy: call.active && !call.muted)
                }
                VStack(spacing: 6) {
                    Text(model.agentName).font(.title.bold())
                    Text(call.status.isEmpty ? "Ready to call" : (call.active && call.status == "Live" ? "Live · \(timerText)" : call.status))
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(call.active ? palette.accent : palette.muted)
                }

                if let error = call.errorMessage {
                    Text(error)
                        .font(.footnote)
                        .foregroundStyle(palette.danger)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 24)
                }

                ScrollViewReader { reader in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 10) {
                            ForEach(call.captions) { line in
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(line.who == "you" ? "You" : model.agentName)
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(palette.muted)
                                    Text(line.text)
                                        .font(.body)
                                        .foregroundStyle(palette.ink)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(12)
                                .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
                                .id(line.id)
                            }
                        }
                        .padding(.horizontal, 20)
                    }
                    .frame(maxHeight: 240)
                    .onChange(of: call.captions.last?.text) { _, _ in
                        if let last = call.captions.last { reader.scrollTo(last.id, anchor: .bottom) }
                    }
                }

                Spacer(minLength: 8)

                HStack(spacing: 28) {
                    if call.active {
                        callControl(
                            title: call.muted ? "Unmute" : "Mute",
                            icon: call.muted ? "mic.slash.fill" : "mic.fill",
                            active: call.muted
                        ) { call.toggleMute() }

                        Button {
                            Task {
                                await call.end()
                                dismiss()
                            }
                        } label: {
                            Image(systemName: "phone.down.fill")
                                .font(.title2)
                                .foregroundStyle(.white)
                                .frame(width: 72, height: 72)
                                .background(.red, in: Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("End call")

                        callControl(
                            title: "Speaker",
                            icon: call.speakerOn ? "speaker.wave.2.fill" : "speaker.fill",
                            active: call.speakerOn
                        ) { call.toggleSpeaker() }
                    } else {
                        Button {
                            Task { await call.begin(model) }
                        } label: {
                            Label("Start call", systemImage: "phone.fill")
                                .font(.headline)
                                .frame(maxWidth: 240, minHeight: 54)
                                .foregroundStyle(palette.onAccent)
                                .background(palette.accent, in: Capsule())
                        }
                        .buttonStyle(.plain)
                        .disabled(!model.online && !model.fixture)
                    }
                }
                .padding(.bottom, 24)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(palette.canvas.ignoresSafeArea())
            .navigationTitle("Live call")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button {
                        call.presented = false
                        dismiss()
                    } label: {
                        Label(call.active ? "Back" : "Close", systemImage: "chevron.backward")
                    }
                    .accessibilityLabel("Close call")
                }
            }
        }
    }

    private func callControl(title: String, icon: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.title3)
                    .frame(width: 58, height: 58)
                    .foregroundStyle(active ? palette.onAccent : palette.ink)
                    .background(active ? palette.accent : palette.surface, in: Circle())
                Text(title).font(.caption).foregroundStyle(palette.muted)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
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
            catch {
                Task { @MainActor in
                    NotificationCenter.default.post(name: .init("archiveError"), object: nil)
                }
            }
        }
    }
}
