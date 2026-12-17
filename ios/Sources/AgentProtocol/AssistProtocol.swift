import Foundation

/// Outcome rendered in the iOS App Intents overlay drawer (`ShowsSnippetView`) and spoken via `ProvidesDialog`.
public struct AssistOutcome: Equatable, Sendable {
    public enum Status: String, Equatable, Sendable {
        case answered
        case working
        case offline
        case error

        public var label: String {
            switch self {
            case .answered: return "Answered"
            case .working: return "Working"
            case .offline: return "Offline"
            case .error: return "Could not reach"
            }
        }
    }

    public let agentName: String
    public let prompt: String
    public let reply: String
    public let spoken: String
    public let status: Status

    public init(agentName: String, prompt: String, reply: String, spoken: String, status: Status) {
        self.agentName = agentName
        self.prompt = prompt
        self.reply = reply
        self.spoken = spoken
        self.status = status
    }
}

/// Cleans Hina's chat replies for the compact iOS overlay snippet and spoken Siri/Shortcuts dialog.
public enum AssistReplyFormatter {
    public static func cleanText(_ raw: String) -> String {
        let blocks = MarkdownBlocks.parse(raw)
        var parts: [String] = []
        for block in blocks {
            switch block {
            case .heading(_, let heading):
                let clean = stripMarkdownFormatting(heading)
                if !clean.isEmpty { parts.append(clean) }
            case .paragraph(let body):
                let clean = stripMarkdownFormatting(body)
                if !clean.isEmpty { parts.append(clean) }
            case .codeBlock(let language, let code):
                if language.lowercased() == "openui-lang" { continue }
                let trimmed = code.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty { parts.append(trimmed) }
            case .bulletList(let items):
                let joined = items.map { stripMarkdownFormatting($0) }.filter { !$0.isEmpty }.joined(separator: "; ")
                if !joined.isEmpty { parts.append(joined) }
            case .numberedList(let items):
                let joined = items.map { stripMarkdownFormatting($0.text) }.filter { !$0.isEmpty }.joined(separator: "; ")
                if !joined.isEmpty { parts.append(joined) }
            case .quote(let body):
                let clean = stripMarkdownFormatting(body)
                if !clean.isEmpty { parts.append(clean) }
            case .table(let table):
                let header = table.headers.joined(separator: ", ")
                if !header.isEmpty { parts.append(header) }
            case .divider:
                continue
            }
        }
        return parts.joined(separator: "\n")
            .replacingOccurrences(of: #"\n{3,}"#, with: "\n\n", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func format(
        prompt: String,
        rawReply: String?,
        agentName: String,
        stillWorking: Bool = false
    ) -> AssistOutcome {
        let name = agentName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Hina" : agentName
        let cleanPrompt = prompt.trimmingCharacters(in: .whitespacesAndNewlines)

        if let rawReply {
            let cleaned = cleanText(rawReply)
            if !cleaned.isEmpty {
                let display = truncate(cleaned, limit: 520)
                let spoken = truncate(firstSentences(cleaned), limit: 240)
                return AssistOutcome(
                    agentName: name,
                    prompt: cleanPrompt,
                    reply: display,
                    spoken: spoken,
                    status: .answered
                )
            }
        }

        if stillWorking {
            let text = "\(name) is on it. Open Agent to follow the full reply."
            return AssistOutcome(
                agentName: name,
                prompt: cleanPrompt,
                reply: text,
                spoken: "I'm on it. I'll leave the full reply in chat.",
                status: .working
            )
        }

        let fallback = "Sent to \(name). Open Agent to see the reply."
        return AssistOutcome(
            agentName: name,
            prompt: cleanPrompt,
            reply: fallback,
            spoken: fallback,
            status: .working
        )
    }

    /// Picks the newest agent reply row created at or after `sentAtMs`.
    public static func newestReply(in rows: [ChatRow], after sentAtMs: Int64, ignoringIDs: Set<String> = []) -> ChatRow? {
        rows
            .filter { row in
                guard !ignoringIDs.contains(row.id) else { return false }
                guard row.belongsToMain else { return false }
                guard row.metadata["visibility"] as? String != "background" else { return false }
                guard row.createdAt >= sentAtMs - 1_000 else { return false }
                return ["agent", "voice_note", "approval", "question"].contains(row.kind)
            }
            .sorted { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
            .last
    }

    private static func stripMarkdownFormatting(_ text: String) -> String {
        var out = text
        // Remove headings prefixes (#, ##, ###)
        out = out.replacingOccurrences(of: #"(?m)^#{1,6}\s+"#, with: "", options: .regularExpression)
        // Turn markdown links [label](url) into label
        out = out.replacingOccurrences(of: #"\[([^\]]+)\]\([^\)]+\)"#, with: "$1", options: .regularExpression)
        // Strip inline formatting markers
        for token in ["**", "__", "`"] {
            out = out.replacingOccurrences(of: token, with: "")
        }
        return out.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func firstSentences(_ text: String) -> String {
        let oneLine = text.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return oneLine
    }

    private static func truncate(_ text: String, limit: Int) -> String {
        guard text.count > limit else { return text }
        let idx = text.index(text.startIndex, offsetBy: max(1, limit - 1))
        let slice = String(text[..<idx]).trimmingCharacters(in: .whitespacesAndNewlines)
        return slice + "…"
    }
}

/// Visual math for the compact 1:1 Hina Picture-in-Picture chip (mascot face only, no captions or text).
public struct LivePiPVisualMetrics: Equatable, Sendable {
    public let mascotScale: Double
    public let mascotAlpha: Double
    public let mouthOpen: Double
    public let ringScale: Double
    public let ringAlpha: Double
    public let outerRingAlpha: Double
    public let showMutedBadge: Bool
    public let showScreenDot: Bool

    public static func compute(
        phase: LiveCallPhase,
        muted: Bool,
        outputLevel: Double,
        time: Double,
        screenSharing: Bool,
        reduceMotion: Bool = false
    ) -> LivePiPVisualMetrics {
        let clampedLevel = max(0.0, min(1.0, outputLevel))
        let speaking = phase == .speaking && !muted
        let connecting = phase == .connecting || phase == .reconnecting
        let breath = reduceMotion ? 0.0 : (0.5 + 0.5 * sin(time * (connecting ? 2.1 : 2.6)))

        let scale: Double
        if reduceMotion {
            scale = 1.0
        } else if muted {
            scale = 0.96 + 0.01 * breath
        } else if speaking {
            scale = 1.01 + 0.02 * breath + 0.085 * clampedLevel
        } else if connecting {
            scale = 0.98 + 0.03 * breath
        } else {
            scale = 1.0 + 0.042 * breath
        }

        let mouth: Double
        if !speaking {
            mouth = 0.0
        } else if reduceMotion {
            mouth = 0.45
        } else {
            mouth = 0.12 + 0.88 * max(clampedLevel, 0.25 * (0.5 + 0.5 * sin(time * 13.0)))
        }

        let ringScale: Double
        let ringAlpha: Double
        let outerRingAlpha: Double
        if muted {
            ringScale = 1.0
            ringAlpha = 0.14
            outerRingAlpha = 0.0
        } else if speaking {
            ringScale = 1.03 + 0.11 * max(clampedLevel, 0.35 * breath)
            ringAlpha = 0.38 + 0.32 * clampedLevel
            outerRingAlpha = 0.16 + 0.18 * clampedLevel
        } else if connecting {
            ringScale = 1.0 + 0.07 * breath
            ringAlpha = 0.20 + 0.18 * breath
            outerRingAlpha = 0.08 * breath
        } else {
            // Listening: calm breathing aura
            ringScale = 1.0 + 0.06 * breath
            ringAlpha = 0.22 + 0.18 * breath
            outerRingAlpha = 0.10 + 0.08 * breath
        }

        return LivePiPVisualMetrics(
            mascotScale: scale,
            mascotAlpha: muted ? 0.52 : 1.0,
            mouthOpen: mouth,
            ringScale: ringScale,
            ringAlpha: ringAlpha,
            outerRingAlpha: outerRingAlpha,
            showMutedBadge: muted,
            showScreenDot: screenSharing
        )
    }
}

/// Structured steps displayed in the in-app Quick Launch Setup guide.
public struct QuickLaunchStep: Equatable, Identifiable, Sendable {
    public let id: String
    public let number: Int
    public let title: String
    public let detail: String

    public init(id: String, number: Int, title: String, detail: String) {
        self.id = id
        self.number = number
        self.title = title
        self.detail = detail
    }
}

public enum QuickLaunchCatalog {
    public static let backTapSteps: [QuickLaunchStep] = [
        QuickLaunchStep(id: "bt-1", number: 1, title: "Open iPhone Settings", detail: "Go to Accessibility → Touch → Back Tap."),
        QuickLaunchStep(id: "bt-2", number: 2, title: "Choose Double Tap", detail: "Pick Double Tap (or Triple Tap) for your fastest trigger."),
        QuickLaunchStep(id: "bt-3", number: 3, title: "Pick Ask Hina under Shortcuts", detail: "Opens Hina's overlay sheet over any app without leaving what you're doing. Choose Talk to Hina to jump straight into a live call.")
    ]

    public static let controlCenterSteps: [QuickLaunchStep] = [
        QuickLaunchStep(id: "cc-1", number: 1, title: "Swipe down from top-right", detail: "Open Control Center and tap + in the top-left corner."),
        QuickLaunchStep(id: "cc-2", number: 2, title: "Add a Control", detail: "Search Agent and add Talk to Hina or Ask Hina.")
    ]

    public static let lockScreenSteps: [QuickLaunchStep] = [
        QuickLaunchStep(id: "ls-1", number: 1, title: "Long-press your Lock Screen", detail: "Tap Customize → Lock Screen → tap the widget row below the clock."),
        QuickLaunchStep(id: "ls-2", number: 2, title: "Add Agent", detail: "Pick Ask Hina or Talk to Hina for one-tap access.")
    ]

    public static let iosHardwareLimitNote =
        "iPhone 15 has no Action button, and iOS reserves double-pressing the Side Button for Apple Pay and Wallet. Replacing Siri on the Side Button is restricted by Apple to Japan only."
}
