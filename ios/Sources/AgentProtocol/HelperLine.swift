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
        return now.timeIntervalSince(started) < 60 ? "Working, just started" : "Working, " + elapsed(since: started, now: now)
    }

    /// A step for people: plain words stay, machine output becomes what it did ("Ran a command", "Read a file").
    public static func plain(_ step: String) -> String {
        let t = step.trimmingCharacters(in: .whitespacesAndNewlines)
        guard looksRaw(t) else { return trim(t, 120) }
        let kinds: [(String, String)] = [("Read ", "Read a file"), ("Wrote ", "Wrote a file"), ("Edited ", "Edited a file"),
                                         ("Searched ", "Searched"), ("Called ", "Used a tool"), ("git ", "Worked with git"),
                                         ("gh ", "Checked GitHub"), ("curl ", "Fetched a page"), ("npm ", "Ran the build tools"),
                                         ("node ", "Ran a script"), ("python", "Ran a script"), ("sleep ", "Waited")]
        if let label = kinds.first(where: { t.hasPrefix($0.0) || t.hasPrefix("Ran " + $0.0) })?.1 { return label }
        return "Ran a command"
    }

    /// "12 min" under an hour, "1 h 12 min" above it: a stopwatch reads like a fault on the lock screen.
    public static func elapsed(since start: Date, now: Date = Date()) -> String {
        let minutes = max(0, Int(now.timeIntervalSince(start) / 60))
        if minutes < 1 { return "just now" }
        if minutes < 60 { return "\(minutes) min" }
        let rest = minutes % 60
        return rest == 0 ? "\(minutes / 60) h" : "\(minutes / 60) h \(rest) min"
    }

    private static func trim(_ text: String, _ limit: Int) -> String {
        let one = text.split(whereSeparator: \.isNewline).first.map(String.init) ?? ""
        let t = one.trimmingCharacters(in: .whitespaces)
        return t.count <= limit ? t : String(t.prefix(limit - 1)).trimmingCharacters(in: .whitespaces) + "…"
    }
}
