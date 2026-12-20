import Foundation

/// The human wording on the lock screen Live Activity: never a raw command or a tool step, only the helper's label and a
/// plain status (Ayanda, 20 Dec 2026: "Ran sleep 55; gh run view 50666..." is not for people).
public enum HelperLine {
    /// True when a line is machine output: a shell step, a path, a pipe, a flag or a tool call.
    public static func looksRaw(_ text: String) -> Bool {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.isEmpty { return false }
        let prefixes = ["Ran ", "Read ", "Wrote ", "Edited ", "Searched ", "Called ", "Ran: ", "$ ", "cd ", "sudo ", "git ", "gh ", "curl ", "python", "node ", "npm ", "sleep "]
        if prefixes.contains(where: { t.hasPrefix($0) }) { return true }
        let marks = ["/bin/", "&&", " | ", "; ", "--", "~/", "/home/", "/tmp/", "$(", "<<", "```"]
        return marks.contains { t.contains($0) }
    }

    /// "iOS: hide helper cards in chat", short enough for one line; never empty.
    public static func title(_ raw: String, fallback: String = "Helper") -> String {
        let t = trim(raw, 38)
        return t.isEmpty || looksRaw(t) ? fallback : t
    }

    /// Waiting, else the helper's own latest note when it is plain words, else "Working, 12 min".
    public static func line(latest: String, waiting: Bool, started: Date?, now: Date = Date()) -> String {
        if waiting { return "Waiting for you" }
        let note = latest.trimmingCharacters(in: .whitespacesAndNewlines)
        if !note.isEmpty, !looksRaw(note) { return trim(note, 52) }
        guard let started else { return "Working" }
        let minutes = Int(now.timeIntervalSince(started) / 60)
        return minutes < 1 ? "Working, just started" : "Working, \(minutes) min"
    }

    private static func trim(_ text: String, _ limit: Int) -> String {
        let one = text.split(whereSeparator: \.isNewline).first.map(String.init) ?? ""
        let t = one.trimmingCharacters(in: .whitespaces)
        return t.count <= limit ? t : String(t.prefix(limit - 1)).trimmingCharacters(in: .whitespaces) + "…"
    }
}
