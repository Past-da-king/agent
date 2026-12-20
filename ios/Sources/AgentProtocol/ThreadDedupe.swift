import Foundation

/// One message must never draw twice. The node can send the same row more than once (a live push and the history
/// page after a reconnect, a retried send that was stored again, a streamed reply and its final copy), so every
/// list of rows goes through here on insert, on snapshot and on reconnect.
public enum ThreadDedupe {
    /// Window inside which two identical agent rows with no user row between them are one reply delivered twice.
    public static let replyWindowMs: Int64 = 6_000

    public static func collapse(_ rows: [ChatRow]) -> [ChatRow] {
        // 1. Same id: the newest copy wins, in the position of the first.
        var byID: [String: Int] = [:]
        var out: [ChatRow] = []
        out.reserveCapacity(rows.count)
        for row in rows {
            if let at = byID[row.id] { out[at] = row } else { byID[row.id] = out.count; out.append(row) }
        }
        // 2. Same send id: a retried send stored twice is one message.
        var sends: Set<String> = []
        out = out.filter { row in
            guard row.kind == "user", let sendID = row.metadata["sendId"] as? String, !sendID.isEmpty else { return true }
            return sends.insert(sendID.lowercased() + "|" + chat(of: row)).inserted
        }
        // 3. The same agent reply twice in a row with different ids.
        let ordered = out.sorted { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
        var drop: Set<String> = []
        var lastAgent: ChatRow?
        for row in ordered {
            if row.kind == "user" { lastAgent = nil; continue }
            guard row.kind == "agent" else { continue }
            let text = row.text.trimmingCharacters(in: .whitespacesAndNewlines)
            if let previous = lastAgent, !text.isEmpty,
               previous.text.trimmingCharacters(in: .whitespacesAndNewlines) == text,
               chat(of: previous) == chat(of: row), row.createdAt - previous.createdAt <= replyWindowMs {
                drop.insert(row.id)
            } else { lastAgent = row }
        }
        return drop.isEmpty ? out : out.filter { !drop.contains($0.id) }
    }

    private static func chat(of row: ChatRow) -> String {
        (row.metadata["chat"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "main"
    }
}
