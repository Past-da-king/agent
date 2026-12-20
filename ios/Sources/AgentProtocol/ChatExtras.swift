import Foundation

/// Small pure helpers for chat rows Android draws and iOS used to drop (activity steps, reports, call logs).
public enum ChatExtras {
    /// A step's line as the folded row says it: a whole shell command is a wall, so long ones collapse to a few words.
    public static func stepLabel(_ text: String, max: Int = 44) -> String {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.count <= max { return t }
        if t.hasPrefix("Ran ") {
            if t.contains("bash") || t.contains("powershell") || t.contains("cmd") { return "Ran a command" }
            let verb = t.split(separator: " ").first.map(String.init) ?? "Ran"
            return verb + " a command"
        }
        if t.hasPrefix("Read ") { return "Read a file" }
        if t.hasPrefix("Searched ") { return "Searched" }
        return String(t.prefix(max - 1)).trimmingCharacters(in: .whitespaces) + "\u{2026}"
    }

    /// SF Symbol for the tool that produced a step.
    public static func stepSymbol(_ tool: String) -> String {
        switch tool {
        case "browser": return "globe"
        case "memory": return "brain"
        case "tasks": return "checkmark.circle"
        case "apps": return "square.grid.2x2"
        case "routines": return "clock"
        case "web": return "network"
        case "machine": return "terminal"
        case "files": return "doc.text"
        case "agent": return "arrow.triangle.2.circlepath"
        case "cards": return "rectangle.stack"
        default: return "bolt.fill"
        }
    }

    /// A transcription service's error text that landed where the words should be ("⚠ Individual quota reached...").
    /// It is never the person's message: the recording stays, with a retry.
    public static func isTranscriptionError(_ text: String) -> Bool {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !t.isEmpty else { return false }
        if t.hasPrefix("\u{26A0}") || t.hasPrefix("error:") || t.hasPrefix("transcription failed") || t.hasPrefix("could not transcribe") { return true }
        return ["quota reached", "quota exceeded", "rate limit", "resource_exhausted", "resets in "].contains { t.contains($0) } && t.count < 400
    }

    /// Whether an `activity` row is a plain step line (not a helper's own step, an old branch row, a picture or a file).
    public static func isPlainStep(_ meta: [String: Any]) -> Bool {
        if meta["helper"] != nil || meta["branch"] != nil { return false }
        if let image = meta["image"] as? String, !image.isEmpty { return false }
        if let file = meta["file"] as? String, !file.isEmpty { return false }
        if meta["by"] as? String == "routine" { return false }
        return true
    }

    /// The one step line to show while the main agent's turn runs: its newest plain step after his last message or its
    /// last reply. Nil when the turn is over, so no step line ever stays in the chat.
    public static func liveStep(_ rows: [ChatRow], working: Bool) -> ChatRow? {
        guard working else { return nil }
        for row in rows.reversed() {
            if row.isLiveStepCandidate { return row }
            if row.kind == "user" || row.kind == "agent" { return nil }
        }
        return nil
    }

    /// "Voice call · 3 min" from the call row's meta.
    public static func callTitle(durationMs: Double, lines: Int) -> String {
        let minutes = Int((durationMs / 60_000).rounded())
        var parts = ["Voice call"]
        if durationMs > 0 { parts.append(minutes < 1 ? "under a minute" : "\(minutes) min") }
        if lines > 0 { parts.append("\(lines) message" + (lines == 1 ? "" : "s")) }
        return parts.joined(separator: " · ")
    }

    public static func readMinutes(words: Int) -> Int { max(1, words / 220) }
}
