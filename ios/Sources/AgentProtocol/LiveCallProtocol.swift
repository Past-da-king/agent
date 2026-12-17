import Foundation

/// Phase of a live voice call shown on screen ("Connecting", "Listening", "Hina speaking", etc.).
public enum LiveCallPhase: Equatable, Sendable {
    case idle
    case connecting
    case listening
    case speaking
    case reconnecting
    case ended

    public func statusText(agentName: String) -> String {
        switch self {
        case .idle: return ""
        case .connecting: return "Connecting"
        case .listening: return "Listening"
        case .speaking: return "\(agentName) speaking"
        case .reconnecting: return "Reconnecting"
        case .ended: return "Call ended"
        }
    }
}

/// Active audio output route for a live call, mirroring Android's AudioRoute.
public enum LiveAudioRouteKind: String, Equatable, Sendable {
    case bluetooth
    case wired
    case speaker
    case earpiece

    public var isExternalHeadset: Bool {
        self == .bluetooth || self == .wired
    }

    public var symbolName: String {
        switch self {
        case .bluetooth: return "airpodspro"
        case .wired: return "headphones"
        case .speaker: return "speaker.wave.2.fill"
        case .earpiece: return "iphone.gen3"
        }
    }
}

public struct LiveAudioRoute: Equatable, Sendable {
    public let kind: LiveAudioRouteKind
    public let name: String

    public init(kind: LiveAudioRouteKind, name: String) {
        self.kind = kind
        self.name = name
    }

    public static let speaker = LiveAudioRoute(kind: .speaker, name: "Speaker")
    public static let earpiece = LiveAudioRoute(kind: .earpiece, name: "Earpiece")

    /// Decides whether AVAudioSession should override output to built-in speaker.
    /// Never overrides when Bluetooth or wired earphones are connected unless the user explicitly forced speaker.
    public static func shouldForceSpeaker(currentOutputKind: LiveAudioRouteKind, userForcedSpeaker: Bool?) -> Bool {
        if let userForcedSpeaker { return userForcedSpeaker }
        return !currentOutputKind.isExternalHeadset
    }
}

/// Parsed response from `voice.liveToken` on the node.
public struct LiveTokenResponse: Equatable, Sendable {
    public let endpoint: URL
    public let model: String
    public let voice: String

    public init(endpoint: URL, model: String, voice: String) {
        self.endpoint = endpoint
        self.model = model
        self.voice = voice
    }

    public static func parse(_ response: [String: Any]) throws -> LiveTokenResponse {
        guard response["ok"] as? Bool == true else {
            let reason = (response["error"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            throw WireError.rejected((reason?.isEmpty == false ? reason! : nil) ?? "The node could not mint a live call token.")
        }
        guard let base = response["url"] as? String,
              var components = URLComponents(string: base),
              components.scheme == "wss",
              components.host == "generativelanguage.googleapis.com",
              components.port == nil,
              components.user == nil,
              components.password == nil,
              components.path.hasSuffix("BidiGenerateContentConstrained"),
              let token = response["token"] as? String, !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let model = response["model"] as? String, !model.isEmpty
        else {
            throw WireError.rejected("The node returned an invalid live call token.")
        }
        let voice = (response["voice"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedVoice = (voice?.isEmpty == false ? voice! : "Kore")
        components.queryItems = [URLQueryItem(name: "access_token", value: token)]
        guard let endpoint = components.url else { throw WireError.invalidResponse }
        return LiveTokenResponse(endpoint: endpoint, model: model, voice: resolvedVoice)
    }
}

/// Events parsed from a Gemini Live BidiGenerateContent server WebSocket frame.
public enum LiveServerEvent {
    case setupComplete
    case sessionResumption(String)
    case goAway(String)
    case toolCalls([[String: Any]])
    case serverContent(LiveServerContent)
}

public struct LiveServerContent {
    public let interrupted: Bool
    public let turnComplete: Bool
    public let generationComplete: Bool
    public let inputTranscript: String?
    public let outputTranscript: String?
    public let audioChunks: [Data]

    public init(
        interrupted: Bool = false,
        turnComplete: Bool = false,
        generationComplete: Bool = false,
        inputTranscript: String? = nil,
        outputTranscript: String? = nil,
        audioChunks: [Data] = []
    ) {
        self.interrupted = interrupted
        self.turnComplete = turnComplete
        self.generationComplete = generationComplete
        self.inputTranscript = inputTranscript
        self.outputTranscript = outputTranscript
        self.audioChunks = audioChunks
    }
}

/// Pure wire contract helpers mirroring Android `LiveSession.kt` and `CallController.kt`.
public enum LiveCallWire {
    public static let inputSampleRate: Int = 16_000
    public static let outputSampleRate: Int = 24_000
    /// 100 ms of 16 kHz mono Int16 PCM (matches Android LiveSession.CHUNK_BYTES).
    public static let inputChunkBytes: Int = 3_200

    /// Formats the `voice.callTargets` array returned by the node into the prompt roster (matches Android CallController.roster).
    public static func roster(from targets: [[String: Any]]?) -> String {
        guard let targets, !targets.isEmpty else { return "" }
        let lines: [String] = targets.compactMap { entry in
            let kind = entry["kind"] as? String ?? ""
            let name = entry["name"] as? String ?? ""
            let running = entry["running"] as? Bool == true
            let doingRaw = (entry["doing"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let doing = doingRaw.isEmpty ? "" : ": \(doingRaw)"
            let state = running ? "working\(doing)" : (kind == "helper" ? "finished\(doing)" : "idle")
            switch kind {
            case "main":
                return "- Your main chat (target main), \(state)"
            case "project":
                let chats = (entry["chats"] as? [[String: Any]]) ?? []
                let chatText: String
                if chats.isEmpty {
                    chatText = "no chats yet"
                } else {
                    chatText = chats.suffix(4).map { chat in
                        let title = String((chat["title"] as? String ?? "New chat").prefix(60))
                        let busy = chat["running"] as? Bool == true ? " (working)" : ""
                        return "\"\(title)\"\(busy)"
                    }.joined(separator: "; ")
                }
                return "- Your project \(name), \(state). Chats: \(chatText)"
            case "helper":
                return "- Your helper \"\(name)\", \(state)"
            default:
                return nil
            }
        }
        guard !lines.isEmpty else { return "" }
        return "Where your work can go on their computer right now (targets for start_work):\n" + lines.joined(separator: "\n")
    }

    public static func systemPrompt(agentName: String, userName: String, targets: [[String: Any]]?) -> String {
        let who = userName.trimmingCharacters(in: .whitespacesAndNewlines)
        let person = who.isEmpty ? "the user" : who
        var lines: [String] = [
            "You are \(agentName), \(person)'s personal agent, now speaking with them on a voice call: the same one they type to on their server with everything you have there. Be warm, quick and natural; short sentences; this is speech.",
            "Speak in the first person about everything you do: \"I'll do that\", \"I'm on it\", \"I'll check\". Never say you can't do something or tell the user to do it themselves. For anything that needs doing, finding, checking, sending or remembering, call start_work with the full request and say a quick \"I'm on it\".",
            "Wait until they have clearly finished before you answer. Never invent results; if you don't know yet, check work_status.",
            "When answering an open question or approval card, call answer_question with their answer. Only approve after they clearly say yes out loud.",
            "If they mention what is on their screen or ask you to look at something they are viewing, call look_at_screen first (or read the video frames arriving if screen sharing is active). iPhone screen sharing is read-only."
        ]
        let rosterText = roster(from: targets)
        if !rosterText.isEmpty {
            lines.append(rosterText)
        }
        return lines.joined(separator: "\n\n")
    }

    /// Builds the exact Gemini Live `setup` envelope matching Android `LiveSession.setupMessage()`.
    public static func setupMessage(
        modelName: String,
        voice: String,
        agentName: String,
        userName: String,
        targets: [[String: Any]]?,
        includeRealtimeConfig: Bool = true,
        includeResumption: Bool = true,
        resumeHandle: String? = nil
    ) -> [String: Any] {
        let startWork: [String: Any] = [
            "name": "start_work",
            "description": "Start ANY request yourself on their server where you have everything. Say a short \"I'm on it\" and keep chatting.",
            "parameters": [
                "type": "OBJECT",
                "properties": [
                    "task": ["type": "STRING", "description": "The request, clearly, with every detail the user gave."],
                    "target": ["type": "STRING", "description": "Where it goes: \"main\" (default), or a project, project chat, or helper by name."],
                    "new_chat": ["type": "BOOLEAN", "description": "For a project: start a new chat there."]
                ],
                "required": ["task"]
            ]
        ]
        let answerQuestion: [String: Any] = [
            "name": "answer_question",
            "description": "Reply to a pending question or approval card.",
            "parameters": [
                "type": "OBJECT",
                "properties": [
                    "answer": ["type": "STRING", "description": "The user's spoken answer or decision (Approve or Decline for an approval)."],
                    "user_said": ["type": "STRING", "description": "For an approval: the user's own words agreeing."],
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
        let lookAtScreen: [String: Any] = [
            "name": "look_at_screen",
            "description": "Inspect the latest frame from the user's shared iPhone screen (read-only). Call this when they ask about what is on their screen.",
            "parameters": ["type": "OBJECT", "properties": [String: Any]()]
        ]

        let resolvedModel = modelName.hasPrefix("models/") ? modelName : "models/\(modelName)"
        let prompt = systemPrompt(agentName: agentName, userName: userName, targets: targets)
        var setup: [String: Any] = [
            "model": resolvedModel,
            "generationConfig": [
                "responseModalities": ["AUDIO"],
                "speechConfig": [
                    "voiceConfig": [
                        "prebuiltVoiceConfig": ["voiceName": voice.isEmpty ? "Kore" : voice]
                    ]
                ]
            ],
            "systemInstruction": ["parts": [["text": prompt]]],
            "inputAudioTranscription": [String: Any](),
            "outputAudioTranscription": [String: Any](),
            "tools": [["functionDeclarations": [startWork, answerQuestion, workStatus, lookAtScreen]]]
        ]
        if includeRealtimeConfig {
            setup["realtimeInputConfig"] = ["automaticActivityDetection": [String: Any]()]
        }
        if includeResumption {
            var resumption: [String: Any] = [:]
            if let resumeHandle, !resumeHandle.isEmpty {
                resumption["handle"] = resumeHandle
            }
            setup["sessionResumption"] = resumption
            setup["contextWindowCompression"] = ["slidingWindow": [String: Any]()]
        }
        return ["setup": setup]
    }

    /// Encodes 16 kHz mono Int16 PCM as a Gemini Live `realtimeInput.audio` frame.
    public static func audioFrame(pcm: Data, sampleRate: Int = inputSampleRate) -> [String: Any] {
        [
            "realtimeInput": [
                "audio": [
                    "data": pcm.base64EncodedString(),
                    "mimeType": "audio/pcm;rate=\(sampleRate)"
                ]
            ]
        ]
    }

    /// Signals end of microphone speech stream (sent on mute so Gemini VAD responds cleanly).
    public static func audioStreamEndFrame() -> [String: Any] {
        ["realtimeInput": ["audioStreamEnd": true]]
    }

    /// Encodes one shared-screen JPEG frame as a Gemini Live `realtimeInput.video` frame (matches Android `LiveSession.sendVideo`).
    public static func videoFrame(jpeg: Data, mimeType: String = "image/jpeg") -> [String: Any] {
        [
            "realtimeInput": [
                "video": [
                    "data": jpeg.base64EncodedString(),
                    "mimeType": mimeType
                ]
            ]
        ]
    }

    /// Builds the `voice.callHandoff` payload matching `agent-node.mjs` `callHandoff`.
    public static func handoffPayload(task: String, target: String, newChat: Bool = false) -> [String: Any] {
        let trimmedTarget = target.trimmingCharacters(in: .whitespacesAndNewlines)
        return [
            "target": trimmedTarget.isEmpty ? "main" : trimmedTarget,
            "message": task,
            "newChat": newChat
        ]
    }

    /// Parses one JSON frame received from Gemini Live.
    public static func parseServerFrame(_ data: Data) -> [LiveServerEvent] {
        guard let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return [] }
        var events: [LiveServerEvent] = []
        if obj["setupComplete"] != nil {
            events.append(.setupComplete)
        }
        if let update = obj["sessionResumptionUpdate"] as? [String: Any],
           update["resumable"] as? Bool == true,
           let handle = update["newHandle"] as? String, !handle.isEmpty {
            events.append(.sessionResumption(handle))
        }
        if let goAway = obj["goAway"] as? [String: Any] {
            events.append(.goAway(goAway["timeLeft"] as? String ?? ""))
        }
        if let calls = (obj["toolCall"] as? [String: Any])?["functionCalls"] as? [[String: Any]], !calls.isEmpty {
            events.append(.toolCalls(calls))
        }
        if let sc = obj["serverContent"] as? [String: Any] {
            let interrupted = sc["interrupted"] as? Bool == true
            let turnComplete = sc["turnComplete"] as? Bool == true
            let generationComplete = sc["generationComplete"] as? Bool == true
            let inputText = (sc["inputTranscription"] as? [String: Any])?["text"] as? String
            let outputText = (sc["outputTranscription"] as? [String: Any])?["text"] as? String
            var chunks: [Data] = []
            if let parts = (sc["modelTurn"] as? [String: Any])?["parts"] as? [[String: Any]] {
                for part in parts {
                    if let raw = (part["inlineData"] as? [String: Any])?["data"] as? String,
                       let decoded = Data(base64Encoded: raw), decoded.count >= 2 {
                        chunks.append(decoded)
                    }
                }
            }
            if interrupted || turnComplete || generationComplete ||
                !(inputText ?? "").isEmpty || !(outputText ?? "").isEmpty || !chunks.isEmpty {
                events.append(.serverContent(LiveServerContent(
                    interrupted: interrupted,
                    turnComplete: turnComplete,
                    generationComplete: generationComplete,
                    inputTranscript: (inputText?.isEmpty == false) ? inputText : nil,
                    outputTranscript: (outputText?.isEmpty == false) ? outputText : nil,
                    audioChunks: chunks
                )))
            }
        }
        return events
    }

    /// Formats a WebSocket close code and reason into a clear user-facing error message.
    public static func describeClose(code: Int, reason: String?) -> String {
        let clean = (reason ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !clean.isEmpty {
            return "Live connection closed (\(code)): \(clean)"
        }
        switch code {
        case 1007: return "Live model rejected the call setup (1007)."
        case 1008: return "Live call policy or token rejected (1008)."
        case 1011: return "Gemini Live server error (1011). Try calling again."
        default: return code > 0 ? "Live connection closed (\(code))." : "The live call connection closed."
        }
    }
}
