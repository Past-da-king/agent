import AVFoundation
import AgentProtocol
import SwiftUI

struct CallCaption: Identifiable, Equatable {
    let id: UUID
    let who: String
    var text: String
    let at: Int64
}

/// Captures exact WebSocket close code and reason from URLSessionWebSocketTask.
private final class LiveSocketDelegate: NSObject, URLSessionWebSocketDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var _closeCode: Int = 0
    private var _closeReason: String = ""

    var closeInfo: (code: Int, reason: String) {
        lock.lock()
        defer { lock.unlock() }
        return (_closeCode, _closeReason)
    }

    func reset() {
        lock.lock()
        _closeCode = 0
        _closeReason = ""
        lock.unlock()
    }

    func urlSession(
        _ session: URLSession,
        webSocketTask: URLSessionWebSocketTask,
        didCloseWith closeCode: URLSessionWebSocketTask.CloseCode,
        reason: Data?
    ) {
        let text = reason.flatMap { String(data: $0, encoding: .utf8) } ?? ""
        lock.lock()
        _closeCode = closeCode.rawValue
        _closeReason = text
        lock.unlock()
    }
}

/// Thread-safe audio tap resampler that converts any iOS hardware input format
/// (48 kHz built-in/wired, 16 kHz or 8 kHz Bluetooth HFP, 1ch or multi-channel)
/// into 100 ms (3,200-byte) chunks of 16 kHz mono signed 16-bit little-endian PCM.
private final class LivePCMResampler: @unchecked Sendable {
    private let lock = NSLock()
    private let targetFloat = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(LiveCallWire.inputSampleRate), channels: 1, interleaved: false)!
    private var converter: AVAudioConverter?
    private var inputRate: Double = 0
    private var inputChannels: AVAudioChannelCount = 0
    private var inputCommonFormat: AVAudioCommonFormat = .otherFormat
    private var inputInterleaved: Bool = false
    private var pending = Data()

    func reset() {
        lock.lock()
        converter = nil
        inputRate = 0
        inputChannels = 0
        pending.removeAll(keepingCapacity: true)
        lock.unlock()
    }

    func process(_ buffer: AVAudioPCMBuffer) -> [Data] {
        guard buffer.frameLength > 0 else { return [] }
        lock.lock()
        defer { lock.unlock() }

        let fmt = buffer.format
        guard fmt.sampleRate > 0, fmt.channelCount > 0 else { return [] }

        // Fast path: already 16 kHz mono Int16.
        if abs(fmt.sampleRate - Double(LiveCallWire.inputSampleRate)) < 1,
           fmt.channelCount == 1,
           fmt.commonFormat == .pcmFormatInt16,
           let ch = buffer.int16ChannelData?[0] {
            pending.append(UnsafeBufferPointer(start: ch, count: Int(buffer.frameLength)))
            return drainChunksLocked()
        }

        // Fast path: already 16 kHz mono Float32.
        if abs(fmt.sampleRate - Double(LiveCallWire.inputSampleRate)) < 1,
           fmt.channelCount == 1,
           fmt.commonFormat == .pcmFormatFloat32,
           let ch = buffer.floatChannelData?[0] {
            appendQuantizedFloatLocked(ch, count: Int(buffer.frameLength))
            return drainChunksLocked()
        }

        // General path: resample any hardware/Bluetooth format to 16 kHz mono Float32, then quantize to Int16 LE.
        if converter == nil ||
            abs(inputRate - fmt.sampleRate) > 0.5 ||
            inputChannels != fmt.channelCount ||
            inputCommonFormat != fmt.commonFormat ||
            inputInterleaved != fmt.isInterleaved {
            converter = AVAudioConverter(from: fmt, to: targetFloat)
            converter?.primeMethod = .none
            inputRate = fmt.sampleRate
            inputChannels = fmt.channelCount
            inputCommonFormat = fmt.commonFormat
            inputInterleaved = fmt.isInterleaved
        }

        guard let conv = converter else { return [] }
        let ratio = Double(LiveCallWire.inputSampleRate) / fmt.sampleRate
        let expected = UInt32(ceil(Double(buffer.frameLength) * ratio)) + 64
        guard let outBuf = AVAudioPCMBuffer(pcmFormat: targetFloat, frameCapacity: max(256, expected)) else { return [] }

        var consumed = false
        var convError: NSError?
        _ = conv.convert(to: outBuf, error: &convError) { _, outStatus in
            if consumed {
                outStatus.pointee = .noDataNow
                return nil
            }
            consumed = true
            outStatus.pointee = .haveData
            return buffer
        }

        if convError != nil {
            // Reset converter on transient format/route error so the next buffer recovers cleanly.
            converter = nil
            return []
        }

        guard outBuf.frameLength > 0, let samples = outBuf.floatChannelData?[0] else { return [] }
        appendQuantizedFloatLocked(samples, count: Int(outBuf.frameLength))
        return drainChunksLocked()
    }

    private func appendQuantizedFloatLocked(_ samples: UnsafePointer<Float>, count: Int) {
        var ints = [Int16](repeating: 0, count: count)
        for i in 0..<count {
            let clamped = max(-1.0, min(1.0, samples[i]))
            ints[i] = Int16(clamped * 32767.0)
        }
        ints.withUnsafeBytes { raw in
            pending.append(contentsOf: raw)
        }
    }

    private func drainChunksLocked() -> [Data] {
        var chunks: [Data] = []
        let chunkSize = LiveCallWire.inputChunkBytes
        while pending.count >= chunkSize {
            chunks.append(Data(pending.prefix(chunkSize)))
            pending.removeFirst(chunkSize)
        }
        return chunks
    }
}

// Direct AVAudioSession + AVAudioEngine live voice call matching Android's LiveSession/CallController contract.
@MainActor
final class LiveCall: NSObject, ObservableObject {
    @Published var active = false { didSet { Self.running = active; syncLiveActivity() } }
    /// A call keeps the app running off screen, so its link may be made again there.
    private(set) static var running = false
    @Published var presented = false
    @Published var phase: LiveCallPhase = .idle { didSet { syncLiveActivity() } }
    @Published var muted = false { didSet { syncLiveActivity() } }
    @Published var speakerOn = true
    @Published var route: LiveAudioRoute = .speaker
    @Published var elapsed = 0
    @Published var outputLevel: Double = 0
    @Published var captions: [CallCaption] = []
    @Published var errorMessage: String?

    let pip = LivePiPController()

    var status: String {
        phase.statusText(agentName: model?.agentName ?? "Hina")
    }

    private var id = UUID()
    private var socket: URLSessionWebSocketTask?
    private var urlSession: URLSession?
    private var socketDelegate = LiveSocketDelegate()
    private var archive: CallArchive?
    private var engine = AVAudioEngine()
    private var speaker = AVAudioPlayerNode()
    private let resampler = LivePCMResampler()
    private var videoThrottle = ScreenShareThrottle(minInterval: 2.0)
    private var tapped = false
    private var audioStarted = false
    private var userForcedSpeaker: Bool?
    private var pendingPlaybackBuffers = 0
    private var modelGenerating = false
    private var startTime: Int64 = 0
    var startedAtMs: Int64 { startTime }
    private var startedDate = Date()

    override init() {
        super.init()
        pip.bind(
            stateProvider: { [weak self] in
                guard let self else {
                    return LivePiPController.ChipState(active: false, phase: .idle, muted: false, outputLevel: 0, screenSharing: false)
                }
                return LivePiPController.ChipState(
                    active: self.active,
                    phase: self.phase,
                    muted: self.muted,
                    outputLevel: self.outputLevel,
                    screenSharing: self.model?.screenShare.isSharing == true
                )
            },
            onRestoreUI: { [weak self] in
                guard let self, self.active else { return }
                self.presented = true
            }
        )
    }

    private func syncLiveActivity() {
        LiveCallActivityController.sync(
            active: active,
            agentName: model?.agentName ?? "Hina",
            status: status,
            muted: muted,
            speaking: phase == .speaking,
            started: startedDate
        )
    }
    private var clock: Task<Void, Never>?
    private var loopTask: Task<Void, Never>?
    private var senderTask: Task<Void, Never>?
    private var audioContinuation: AsyncStream<Data>.Continuation?
    private var observers: [NSObjectProtocol] = []
    private var resumeHandle: String?
    private var includeRealtimeConfig = true
    private var includeResumption = true
    private weak var model: ChatModel?
    private var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
    private var playerFormat: AVAudioFormat { AVAudioFormat(standardFormatWithSampleRate: Double(LiveCallWire.outputSampleRate), channels: 1)! }
    private var archiveInputFormat: AVAudioFormat { AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: Double(LiveCallWire.inputSampleRate), channels: 1, interleaved: false)! }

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
        userForcedSpeaker = nil
        route = .speaker
        speakerOn = true
        elapsed = 0
        outputLevel = 0
        captions = []
        errorMessage = nil
        phase = .connecting
        audioStarted = false
        pendingPlaybackBuffers = 0
        modelGenerating = false
        resumeHandle = nil
        includeRealtimeConfig = true
        includeResumption = true
        videoThrottle.reset()
        model.library.stop()
        id = UUID()
        let current = id
        startTime = now
        startedDate = Date()
        syncLiveActivity()
        pip.setCallActive(true)
        model.screenShare.onFrame = { [weak self] jpeg in
            guard let self, self.active, self.id == current else { return }
            let nowSec = CFAbsoluteTimeGetCurrent()
            guard self.videoThrottle.shouldAccept(at: nowSec) else { return }
            Task { [weak self] in
                try? await self?.send(LiveCallWire.videoFrame(jpeg: jpeg))
            }
        }

        #if DEBUG
        if model.fixture {
            let speakingPreview = ProcessInfo.processInfo.arguments.contains("--preview-call-speaking")
            phase = speakingPreview ? .speaking : .listening
            elapsed = 42
            captions = [
                CallCaption(id: UUID(), who: "agent", text: "Hi Ayanda, I'm here. What would you like me to handle?", at: now - 35_000),
                CallCaption(id: UUID(), who: "you", text: "Check the iPhone build status and summarise what's running.", at: now - 18_000),
                CallCaption(id: UUID(), who: "agent", text: "Two helpers are running on Studio launch. The GitHub login is {{vault:github-main}}.", at: now - 5_000)
            ]
            model.updateHelpers(["seq": 90, "cards": [
                ["id": "fa", "label": "Venue research", "state": "working", "startedAt": now - 30_000, "line": "Comparing venue availability", "steps": [["text": "Opened the venue list"], ["text": "Checked three calendars"]]],
                ["id": "fb", "label": "Studio planner", "state": "done", "startedAt": now - 40_000, "endedAt": now - 3_000, "result": "Schedule drafted for Friday"]
            ]])
            return
        }
        #endif

        do {
            guard await AVAudioApplication.requestRecordPermission() else {
                throw WireError.rejected("Allow microphone access in Settings to call.")
            }
            guard active, current == id else { return }

            try configureAudioSession()
            installAudioObservers(for: current)

            loopTask?.cancel()
            loopTask = Task { [weak self] in
                guard let self else { return }
                do {
                    try await self.runSessionLoop(current)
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
        if muted {
            // Match Android LiveSession.setMuted: tell Gemini the mic stream paused so VAD answers cleanly.
            Task { [weak self] in
                try? await self?.send(LiveCallWire.audioStreamEndFrame())
            }
        }
    }

    func toggleSpeaker() {
        #if DEBUG
        if model?.fixture == true {
            speakerOn.toggle()
            route = speakerOn ? .speaker : .earpiece
            return
        }
        #endif
        let session = AVAudioSession.sharedInstance()
        let currentKind = detectRoute(from: session).kind
        if currentKind == .speaker {
            userForcedSpeaker = false
        } else {
            userForcedSpeaker = true
        }
        applyOutputRoute(on: session)
    }

    private func configureAudioSession() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(
            .playAndRecord,
            mode: .voiceChat,
            options: [.allowBluetooth, .allowBluetoothA2DP, .defaultToSpeaker]
        )
        try? session.setPreferredSampleRate(Double(LiveCallWire.inputSampleRate))
        try? session.setPreferredIOBufferDuration(0.02)
        try session.setActive(true)
        applyOutputRoute(on: session)
    }

    private func detectRoute(from session: AVAudioSession) -> LiveAudioRoute {
        guard let output = session.currentRoute.outputs.first else { return .speaker }
        switch output.portType {
        case .bluetoothHFP, .bluetoothLE, .bluetoothA2DP:
            let name = output.portName.trimmingCharacters(in: .whitespacesAndNewlines)
            return LiveAudioRoute(kind: .bluetooth, name: name.isEmpty ? "Bluetooth" : name)
        case .headphones, .usbAudio, .lineOut:
            let name = output.portName.trimmingCharacters(in: .whitespacesAndNewlines)
            return LiveAudioRoute(kind: .wired, name: name.isEmpty ? "Earphones" : name)
        case .builtInSpeaker:
            return .speaker
        case .builtInReceiver:
            return .earpiece
        default:
            return .speaker
        }
    }

    private func applyOutputRoute(on session: AVAudioSession) {
        let detected = detectRoute(from: session)
        let forceSpeaker = LiveAudioRoute.shouldForceSpeaker(
            currentOutputKind: detected.kind,
            userForcedSpeaker: userForcedSpeaker
        )
        try? session.overrideOutputAudioPort(forceSpeaker ? .speaker : .none)
        let updated = detectRoute(from: session)
        route = updated
        speakerOn = updated.kind == .speaker
    }

    private func installAudioObservers(for current: UUID) {
        removeAudioObservers()
        let center = NotificationCenter.default

        observers.append(center.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            Task { @MainActor [weak self] in
                guard let self, self.active, self.id == current else { return }
                let reasonRaw = notification.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt ?? 0
                let reason = AVAudioSession.RouteChangeReason(rawValue: reasonRaw)
                if reason == .newDeviceAvailable {
                    // Plugging in earphones or connecting Bluetooth hands back control from forced speaker.
                    self.userForcedSpeaker = nil
                }
                let session = AVAudioSession.sharedInstance()
                self.applyOutputRoute(on: session)
                if self.audioStarted && !self.engine.isRunning {
                    try? self.restartAudioEngine(current)
                }
            }
        })

        observers.append(center.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            Task { @MainActor [weak self] in
                guard let self, self.active, self.id == current else { return }
                let typeRaw = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt ?? 0
                if AVAudioSession.InterruptionType(rawValue: typeRaw) == .ended {
                    try? self.configureAudioSession()
                    if self.audioStarted {
                        try? self.restartAudioEngine(current)
                    }
                }
            }
        })

        observers.append(center.addObserver(
            forName: .AVAudioEngineConfigurationChange,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.active, self.id == current, self.audioStarted else { return }
                // iOS stops AVAudioEngine automatically when Bluetooth HFP negotiates or route changes; rebuild cleanly.
                try? self.restartAudioEngine(current)
            }
        })
    }

    private func removeAudioObservers() {
        let center = NotificationCenter.default
        for token in observers { center.removeObserver(token) }
        observers.removeAll()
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
        phase = keepError ? .ended : .idle
        outputLevel = 0
        pip.setCallActive(false)
        model?.screenShare.onFrame = nil
        clock?.cancel()
        clock = nil
        loopTask?.cancel()
        loopTask = nil
        audioContinuation?.finish()
        audioContinuation = nil
        senderTask?.cancel()
        senderTask = nil
        removeAudioObservers()

        teardownAudioEngine()
        archive = nil
        audioStarted = false
        pendingPlaybackBuffers = 0
        modelGenerating = false

        socket?.cancel(with: .normalClosure, reason: nil)
        socket = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil

        let session = AVAudioSession.sharedInstance()
        try? session.overrideOutputAudioPort(.none)
        try? session.setActive(false, options: .notifyOthersOnDeactivation)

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

    private func runSessionLoop(_ current: UUID) async throws {
        var attempts = 0
        while active && current == id {
            attempts += 1
            do {
                let outcome = try await openOnce(current)
                guard active && current == id else { return }
                switch outcome {
                case .retrySetupFallback:
                    if attempts >= 3 {
                        throw WireError.rejected("Live model refused call setup after fallback.")
                    }
                    phase = .connecting
                    continue
                case .reconnect:
                    if attempts >= 4 {
                        throw WireError.rejected("Live call lost connection.")
                    }
                    phase = .reconnecting
                    try? await Task.sleep(for: .milliseconds(450))
                    continue
                case .closedCleanly:
                    finish()
                    return
                }
            } catch {
                throw error
            }
        }
    }

    private enum SessionOutcome {
        case retrySetupFallback
        case reconnect
        case closedCleanly
    }

    private func openOnce(_ current: UUID) async throws -> SessionOutcome {
        guard let model else { throw WireError.disconnected }
        guard let rawResponse = try await model.request("voice.liveToken", []) as? [String: Any] else {
            throw WireError.rejected("No response from node for voice.liveToken.")
        }
        guard active && current == id else { return .closedCleanly }
        let token = try LiveTokenResponse.parse(rawResponse)

        // voice.callTargets returns an array on the node (matching Android CallController.fetchTargets).
        let targets = (try? await model.request("voice.callTargets", [])) as? [[String: Any]]
        let settings = (try? await model.request("settings.get", [])) as? [String: Any]
        guard active && current == id else { return .closedCleanly }

        let userName = (settings?["userName"] as? String) ?? ""

        socket?.cancel(with: .normalClosure, reason: nil)
        urlSession?.invalidateAndCancel()
        socketDelegate.reset()

        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20
        let wsSession = URLSession(configuration: config, delegate: socketDelegate, delegateQueue: nil)
        urlSession = wsSession
        let ws = wsSession.webSocketTask(with: token.endpoint)
        ws.maximumMessageSize = 16 * 1024 * 1024
        socket = ws
        ws.resume()

        let setup = LiveCallWire.setupMessage(
            modelName: token.model,
            voice: token.voice,
            agentName: model.agentName,
            userName: userName,
            targets: targets,
            includeRealtimeConfig: includeRealtimeConfig,
            includeResumption: includeResumption,
            resumeHandle: resumeHandle
        )
        try await send(setup, on: ws)

        var setupCompleteOnSocket = false
        while socket === ws && active && current == id {
            let frame: URLSessionWebSocketTask.Message
            do {
                frame = try await ws.receive()
            } catch {
                guard socket === ws && active && current == id else { return .closedCleanly }
                let info = socketDelegate.closeInfo
                // Match Android LiveSession.kt: on 1007 before setupComplete, strip optional setup fields and retry.
                if info.code == 1007 && !setupCompleteOnSocket && (includeResumption || includeRealtimeConfig) {
                    if includeResumption {
                        includeResumption = false
                        resumeHandle = nil
                    } else {
                        includeRealtimeConfig = false
                    }
                    return .retrySetupFallback
                }
                if info.code == 1000 && setupCompleteOnSocket {
                    return .closedCleanly
                }
                if info.code != 0 {
                    throw WireError.rejected(LiveCallWire.describeClose(code: info.code, reason: info.reason))
                }
                throw error
            }

            guard socket === ws && active && current == id else { return .closedCleanly }
            let data: Data
            switch frame {
            case let .string(text): data = Data(text.utf8)
            case let .data(raw): data = raw
            @unknown default: continue
            }

            for event in LiveCallWire.parseServerFrame(data) {
                switch event {
                case .setupComplete:
                    setupCompleteOnSocket = true
                    try startAudioIfNeeded(current)
                    if pendingPlaybackBuffers == 0 {
                        phase = .listening
                    }
                case .sessionResumption(let handle):
                    resumeHandle = handle
                case .goAway:
                    if resumeHandle != nil {
                        return .reconnect
                    }
                case .toolCalls(let calls):
                    for call in calls {
                        guard let toolName = call["name"] as? String,
                              let ref = call["id"] as? String else { continue }
                        let args = call["args"] as? [String: Any] ?? [:]
                        let result = await runCallTool(name: toolName, args: args, sessionID: current.uuidString, model: model)
                        guard socket === ws && active && current == id else { return .closedCleanly }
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
                case .serverContent(let content):
                    render(content, current: current)
                }
            }
        }
        return .closedCleanly
    }

    private func runCallTool(name: String, args: [String: Any], sessionID: String, model: ChatModel) async -> [String: Any] {
        do {
            switch name {
            case "work_status":
                let value = try await model.request("voice.callTargets", [])
                if let list = value as? [[String: Any]] {
                    return ["ok": true, "targets": list, "summary": LiveCallWire.roster(from: list)]
                }
                return (value as? [String: Any]) ?? ["ok": true, "result": String(describing: value)]
            case "look_at_screen":
                if let fresh = model.screenShare.freshFrame() {
                    try? await send(LiveCallWire.videoFrame(jpeg: fresh.data))
                    return [
                        "ok": true,
                        "sharing": true,
                        "readOnly": true,
                        "ageSeconds": fresh.ageSeconds,
                        "note": "Latest shared iPhone screen frame sent in video stream. Describe what you see."
                    ]
                }
                return [
                    "ok": false,
                    "sharing": false,
                    "readOnly": true,
                    "note": "Screen sharing is off on this iPhone. Ask the user to tap Share screen."
                ]
            case "answer_question":
                let answer = (args["answer"] as? String) ?? ""
                let target = (args["target"] as? String) ?? "main"
                let req = LiveCallWire.handoffPayload(task: "Answer from voice call: \(answer)", target: target)
                let value = try await model.request("voice.callHandoff", [req])
                return (value as? [String: Any]) ?? ["ok": true]
            default:
                let taskText = (args["task"] as? String) ?? (args["message"] as? String) ?? ""
                let target = (args["target"] as? String) ?? "main"
                let newChat = (args["new_chat"] as? Bool) ?? false
                let req = LiveCallWire.handoffPayload(task: taskText, target: target, newChat: newChat)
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

    private func startAudioIfNeeded(_ current: UUID) throws {
        guard active, current == id else { return }
        if !audioStarted {
            archive = try? CallArchive(id: id, input: archiveInputFormat, playback: playerFormat)
            startOrderedSender(for: current)
            audioStarted = true
            startClock(for: current)
        }
        if !engine.isRunning {
            try restartAudioEngine(current)
        }
    }

    private func startOrderedSender(for current: UUID) {
        audioContinuation?.finish()
        senderTask?.cancel()
        let stream = AsyncStream<Data>(bufferingPolicy: .bufferingNewest(64)) { continuation in
            self.audioContinuation = continuation
        }
        senderTask = Task { [weak self] in
            for await pcm in stream {
                guard let self, self.active, self.id == current else { break }
                if self.muted { continue }
                do {
                    try await self.send(LiveCallWire.audioFrame(pcm: pcm))
                } catch {
                    // Socket errors are surfaced by the receive loop with full close codes.
                }
            }
        }
    }

    private func startClock(for current: UUID) {
        clock?.cancel()
        clock = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                guard let self, self.active, self.id == current else { return }
                self.elapsed += 1
            }
        }
    }

    private func teardownAudioEngine() {
        if tapped {
            engine.inputNode.removeTap(onBus: 0)
            tapped = false
        }
        speaker.stop()
        engine.stop()
        engine.reset()
        resampler.reset()
        engine = AVAudioEngine()
        speaker = AVAudioPlayerNode()
    }

    private func restartAudioEngine(_ current: UUID) throws {
        guard active, current == id else { return }
        teardownAudioEngine()

        let session = AVAudioSession.sharedInstance()
        try? session.setActive(true)
        applyOutputRoute(on: session)

        // Enable hardware echo cancellation (VP-IO) on built-in speaker/earpiece BEFORE connecting playback graph or tapping input.
        // Skip on external headsets where VP-IO can mute Bluetooth HFP.
        let input = engine.inputNode
        _ = engine.outputNode
        if !route.kind.isExternalHeadset {
            try? input.setVoiceProcessingEnabled(true)
        }
        engine.attach(speaker)
        engine.connect(speaker, to: engine.mainMixerNode, format: playerFormat)
        let resampler = self.resampler
        let continuation = self.audioContinuation
        let recording = self.archive
        let archiveFormat = self.archiveInputFormat

        // format: nil adapts automatically to built-in 48 kHz, wired earphones, and Bluetooth HFP 16/8 kHz.
        input.installTap(onBus: 0, bufferSize: 1600, format: nil) { buffer, _ in
            let chunks = resampler.process(buffer)
            for pcm in chunks {
                if let recording, let pcmBuf = Self.makeInt16Buffer(from: pcm, format: archiveFormat) {
                    recording.write(pcmBuf, microphone: true)
                }
                continuation?.yield(pcm)
            }
        }
        tapped = true

        engine.prepare()
        try engine.start()
        speaker.play()
        pendingPlaybackBuffers = 0
    }

    private nonisolated static func makeInt16Buffer(from pcm: Data, format: AVAudioFormat) -> AVAudioPCMBuffer? {
        let frames = UInt32(pcm.count / 2)
        guard frames > 0, let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames),
              let dst = buffer.int16ChannelData?[0] else { return nil }
        buffer.frameLength = frames
        pcm.withUnsafeBytes { raw in
            guard let src = raw.baseAddress else { return }
            memcpy(dst, src, Int(frames) * 2)
        }
        return buffer
    }

    private func render(_ content: LiveServerContent, current: UUID) {
        if content.interrupted {
            modelGenerating = false
            pendingPlaybackBuffers = 0
            if engine.isRunning {
                speaker.stop()
                speaker.reset()
                speaker.play()
            }
            phase = .listening
        }

        if let inputText = content.inputTranscript {
            appendCaption(who: "you", text: inputText)
        }
        if let outputText = content.outputTranscript {
            appendCaption(who: "agent", text: outputText)
        }

        if !content.audioChunks.isEmpty {
            modelGenerating = true
            phase = .speaking
            if !engine.isRunning {
                try? restartAudioEngine(current)
            }
            if engine.isRunning && !speaker.isPlaying {
                speaker.play()
            }
            for bytes in content.audioChunks {
                guard let buffer = AVAudioPCMBuffer(pcmFormat: playerFormat, frameCapacity: UInt32(bytes.count / 2)),
                      let dst = buffer.floatChannelData?[0] else { continue }
                buffer.frameLength = buffer.frameCapacity
                var sumSquares: Double = 0
                bytes.withUnsafeBytes { (src: UnsafeRawBufferPointer) in
                    for i in 0..<Int(buffer.frameLength) {
                        let sample = Float(src.loadUnaligned(fromByteOffset: 2 * i, as: Int16.self)) / 32768.0
                        dst[i] = sample
                        sumSquares += Double(sample * sample)
                    }
                }
                let rms = sqrt(sumSquares / Double(max(1, Int(buffer.frameLength))))
                outputLevel = min(1.0, max(outputLevel * 0.45, rms * 3.8))
                archive?.write(buffer, microphone: false)
                pendingPlaybackBuffers += 1
                speaker.scheduleBuffer(buffer, completionCallbackType: .dataPlayedBack) { [weak self] _ in
                    Task { @MainActor [weak self] in
                        guard let self, self.active, self.id == current else { return }
                        self.pendingPlaybackBuffers = max(0, self.pendingPlaybackBuffers - 1)
                        if self.pendingPlaybackBuffers == 0 && !self.modelGenerating {
                            self.outputLevel = 0
                            self.phase = .listening
                        }
                    }
                }
            }
        }

        if content.turnComplete || content.generationComplete {
            modelGenerating = false
            if pendingPlaybackBuffers == 0 && active && id == current {
                phase = .listening
            }
        }
    }

    private func appendCaption(who: String, text: String) {
        if let last = captions.last, last.who == who {
            captions[captions.count - 1].text += text
        } else {
            captions.append(CallCaption(id: UUID(), who: who, text: text, at: now))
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

    private var statusLine: String {
        let base = call.status
        if base.isEmpty { return "Ready to call" }
        if call.active && (call.phase == .listening || call.phase == .speaking) {
            return "\(base) · \(timerText)"
        }
        return base
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Spacer(minLength: 8)
                ZStack {
                    if call.active {
                        Circle().stroke(palette.accent.opacity(call.phase == .speaking ? 0.34 : 0.18), lineWidth: call.phase == .speaking ? 2.5 : 1.5)
                            .frame(width: 176, height: 176)
                        Circle().stroke(palette.accent.opacity(call.phase == .speaking ? 0.20 : 0.10), lineWidth: 1)
                            .frame(width: 220, height: 220)
                    }
                    Mark(size: 112, busy: call.active && (call.phase == .speaking || call.phase == .connecting))
                }
                VStack(spacing: 6) {
                    Text(model.agentName).font(.title.bold())
                    Text(statusLine)
                        .font(.subheadline.weight(.medium).monospacedDigit())
                        .foregroundStyle(call.active ? palette.accent : palette.muted)
                        .accessibilityIdentifier("call-status")
                    if call.active {
                        HStack(spacing: 10) {
                            Label(call.route.name, systemImage: call.route.kind.symbolName)
                                .font(.caption.weight(.medium))
                                .foregroundStyle(palette.muted)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(palette.surface, in: Capsule())

                            ShareScreenButton(screenShare: model.screenShare, palette: palette, compact: true)
                        }
                    }
                }

                if let error = call.errorMessage {
                    Text(error)
                        .font(.footnote)
                        .foregroundStyle(palette.danger)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 24)
                        .accessibilityIdentifier("call-error")
                }

                if call.active { CallAgentFeed(model: model, call: call, palette: palette) }

                ScrollViewReader { reader in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 10) {
                            ForEach(call.captions) { line in
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(line.who == "you" ? "You" : model.agentName)
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(palette.muted)
                                    CaptionText(text: line.text, palette: palette)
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
                            title: call.route.kind == .speaker ? "Speaker" : call.route.name,
                            icon: call.route.kind.symbolName,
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
                if call.active && (call.pip.isSupported || model.fixture) {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            call.pip.togglePiP()
                        } label: {
                            Label(call.pip.isActive ? "In PiP" : "Float", systemImage: call.pip.isActive ? "pip.exit" : "pip.enter")
                        }
                        .accessibilityIdentifier("call-float-pip")
                        .accessibilityLabel(call.pip.isActive ? "Stop floating chip" : "Float Hina chip")
                    }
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
                Text(title).font(.caption).foregroundStyle(palette.muted).lineLimit(1)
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

/// A caption line: Vault references become tappable chips, everything else is plain text.
struct CaptionText: View {
    let text: String
    let palette: Palette
    var body: some View {
        if VaultRef.contains(text) {
            VaultLine(text: text, palette: palette) { AttributedString($0) }
        } else {
            Text(text).font(.body).foregroundStyle(palette.ink)
        }
    }
}
