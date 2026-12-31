import Foundation

/// One of his messages sent on to another chat: what the quiet "Sent to RANDOM" line under the original reads from.
/// Kept on this phone only, so nothing about it ever reaches the chat it was sent from or that chat's agent.
public struct SentCopy: Codable, Equatable, Identifiable, Sendable {
    public enum State: String, Codable, Sendable { case waiting, sent, failed }
    /// The send id of the copy: the same id the node keeps the message under, so it can only ever land once.
    public let id: String
    /// The original message (`SendToChat.key`).
    public let source: String
    public let chat, project, name: String
    public let at: Int64
    public var state: State
    public var why: String

    public init(id: String, source: String, chat: String, project: String, name: String, at: Int64, state: State, why: String = "") {
        self.id = id; self.source = source; self.chat = chat; self.project = project
        self.name = name; self.at = at; self.state = state; self.why = why
    }
}

/// A chat he can send to. `project` is empty for the main chat.
public struct SendTarget: Equatable, Identifiable, Sendable {
    public let project, chat, name: String
    /// The project's other chats, newest first.
    public let others: [String]
    /// The project has no chat yet: this one is made when the message goes out.
    public let isNew: Bool
    public var id: String { chat }

    public init(project: String, chat: String, name: String, others: [String] = [], isNew: Bool = false) {
        self.project = project; self.chat = chat; self.name = name; self.others = others; self.isNew = isNew
    }
}

/// "Send to another chat": his own message, word for word and with its files, sent by his tap to a chat he picks.
/// Pure rules only. The send itself is the ordinary one (`chat.sendOnce`), so nothing here is a new road to an agent.
public enum SendToChat {
    public static let kept = 300
    /// The archive of old chats is not somewhere to start work.
    private static let archive = "earlier-chats"
    /// A second tap this soon after a send is a double tap, not a second wish.
    private static let doubleTap: Int64 = 5_000

    /// The same message is `<id>` while it waits on the phone and `send-<id>` once the node has it.
    public static func key(_ rowID: String) -> String { rowID.hasPrefix("send-") ? String(rowID.dropFirst(5)) : rowID }

    /// His own words: never a row another agent, a call or the app wrote.
    public static func isOwn(_ row: ChatRow) -> Bool {
        guard row.kind == "user", !row.isBackground else { return false }
        let m = row.metadata
        let from = (m["via"] as? [String: Any])?["from"] as? String ?? m["from"] as? String ?? ""
        return from.isEmpty && m["live"] == nil && m["call"] as? Bool != true
    }

    public static func isWritingDown(_ row: ChatRow) -> Bool {
        (row.metadata["dictation"] as? [String: Any])?["pending"] as? Bool == true
    }

    /// His exact words and every file of the message, or nil when there is nothing to send yet.
    public static func payload(_ row: ChatRow) -> (text: String, files: [[String: Any]])? {
        guard isOwn(row), !isWritingDown(row) else { return nil }
        let files = (row.metadata["attachments"] as? [[String: Any]] ?? []).filter { !(($0["path"] as? String) ?? "").isEmpty }
        // Only a voice message can hold a failed transcript; typed words are his whatever they say.
        let spoken = row.metadata["dictation"] != nil || row.voiceSource != nil
        let unheard = spoken && (ChatExtras.isTranscriptionError(row.text) || row.text.hasPrefix("[voice note, not transcribed]"))
        let words = !row.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !unheard
        guard words || !files.isEmpty else { return nil }
        return (row.text, files)
    }

    /// A last-used entry is the project id, or `project:chat` when he picked one chat of several. The main chat is "".
    private static func entry(_ recent: String) -> (project: String, chat: String) {
        guard let cut = recent.lastIndex(of: ":") else { return (recent, "") }
        return (String(recent[..<cut]), String(recent[recent.index(after: cut)...]))
    }

    public static func recentKey(_ target: SendTarget) -> String {
        target.project.isEmpty ? "" : target.project + ":" + target.chat
    }

    public static func remember(_ target: SendTarget, in recent: [String]) -> [String] {
        Array(([recentKey(target)] + recent.filter { entry($0).project != target.project }).prefix(12))
    }

    private static func target(_ project: [String: Any], source: String, preferred: String) -> SendTarget? {
        guard let id = project["id"] as? String, !id.isEmpty, id != archive, project["hidden"] as? Bool != true,
              let name = (project["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        let all = project["chats"] as? [String] ?? []
        if all.isEmpty { return SendTarget(project: id, chat: newChatID(), name: name, isNew: true) }
        let open = Array(all.filter { $0 != source }.reversed())
        guard let chat = open.first(where: { $0 == preferred }) ?? open.first else { return nil }
        return SendTarget(project: id, chat: chat, name: name, others: open.filter { $0 != chat })
    }

    /// The id a copy goes out under. The start says he sent this message on himself: the computer then keeps the answer
    /// in the chat it went to instead of also telling the main chat. A computer that does not know it sees an ordinary id.
    public static func newCopyID() -> String { "copy-" + UUID().uuidString.lowercased() }

    public static func newChatID() -> String {
        "pc" + UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased().prefix(16)
    }

    /// Every chat he can send to: the ones he used last first, then the main chat, then his projects in their own order.
    public static func targets(_ projects: [[String: Any]], main: String, source: String, recent: [String]) -> [SendTarget] {
        let used = recent.map(entry)
        let rail: ([String: Any]) -> Double = { ($0["railAt"] as? NSNumber)?.doubleValue ?? 0 }
        let ordered = projects.sorted { a, b in
            let (x, y) = (rail(a), rail(b))
            if (x > 0) != (y > 0) { return x > 0 }
            if x != y { return x < y }
            return (a["name"] as? String ?? "").localizedCaseInsensitiveCompare(b["name"] as? String ?? "") == .orderedAscending
        }
        var list = ordered.compactMap { project in
            target(project, source: source, preferred: used.first { $0.project == project["id"] as? String }?.chat ?? "")
        }
        if source != "main" { list.insert(SendTarget(project: "", chat: "main", name: main), at: 0) }
        let first = used.compactMap { entry in list.first { $0.project == entry.project } }
        return first + list.filter { item in !first.contains { $0.project == item.project } }
    }

    /// The one-tap choice: the chat he picked in Settings, else the one he used last. Never one he can no longer see.
    public static func direct(_ projects: [[String: Any]], main: String, source: String, recent: [String], pick: String) -> SendTarget? {
        let wanted = (pick.isEmpty ? [] : [pick == "main" ? "" : pick]) + recent
        let list = targets(projects, main: main, source: source, recent: recent)
        for each in wanted.map(entry) {
            if let hit = list.first(where: { $0.project == each.project }) { return hit }
        }
        return nil
    }

    /// The message the one-tap chip sits under: his newest one, once an answer is under it and the turn has ended.
    /// What the answer says plays no part.
    public static func chipRow(_ rows: [ChatRow], working: Bool) -> String? {
        guard !working, let newest = rows.lastIndex(where: isOwn) else { return nil }
        let answered = rows[(newest + 1)...].contains { ["agent", "voice_note", "report"].contains($0.kind) && !$0.isBackground }
        return answered ? rows[newest].id : nil
    }

    /// The chat to send to as he picks it. A project without chats gets its first one from the first message sent there:
    /// a second message sent before the list shows it (offline, or at once) goes to that same chat, not to another new one.
    public static func settled(_ target: SendTarget, copies: [SentCopy], now: Int64) -> SendTarget {
        guard target.isNew, let first = copies.last(where: {
            $0.project == target.project && ($0.state == .waiting || ($0.state == .sent && now - $0.at < 60_000))
        }) else { return target }
        return SendTarget(project: target.project, chat: first.chat, name: target.name, others: target.others, isNew: true)
    }

    public static func maySend(_ copies: [SentCopy], source: String, chat: String, now: Int64) -> Bool {
        !copies.contains {
            $0.source == source && $0.chat == chat && ($0.state == .waiting || ($0.state == .sent && now - $0.at < doubleTap))
        }
    }

    /// Copies whose message is in the chat, whether or not the computer's answer to the send got back here.
    public static func landed(_ copies: [SentCopy], ids: Set<String>) -> [SentCopy] {
        copies.map { copy in
            guard ids.contains(copy.id), copy.state != .sent else { return copy }
            var copy = copy
            copy.state = .sent
            copy.why = ""
            return copy
        }
    }

    /// An agent's phone control may not press or type inside this app: only his own tap sends a message on or answers a card.
    public static func agentMayTouch(_ tool: String, hinaInFront: Bool) -> Bool {
        !(hinaInFront && ["phone_tap", "phone_type"].contains(tool))
    }

    public enum Place: Equatable, Sendable { case ready, create, gone }

    /// Looked up again when the message goes out: a chat can be deleted while the phone was offline.
    /// A hidden project still has its chats, and he chose this one while he could see it, so it is still sent.
    public static func place(_ chat: String, project: String, in projects: [[String: Any]]) -> Place {
        if chat == "main" { return .ready }
        guard let row = projects.first(where: { $0["id"] as? String == project }) else { return .gone }
        let chats = row["chats"] as? [String] ?? []
        if chats.contains(chat) { return .ready }
        return chats.isEmpty ? .create : .gone
    }

    public static func save(_ copies: [SentCopy]) -> Data? { try? JSONEncoder().encode(Array(copies.suffix(kept))) }
    public static func load(_ data: Data?) -> [SentCopy] {
        data.flatMap { try? JSONDecoder().decode([SentCopy].self, from: $0) } ?? []
    }

    /// A model id as a person reads it: "deepseek-v4.1-flash" is "DeepSeek V4.1 Flash".
    public static func modelName(_ id: String) -> String {
        let bare = (id.split(separator: "/").last ?? "").split(separator: ":").first.map(String.init) ?? ""
        var words: [String] = []
        for part in bare.split(whereSeparator: { "-_ ".contains($0) }).map(String.init) {
            if let last = words.last, part.count <= 2, part.allSatisfy(\.isNumber), last.count <= 2, last.allSatisfy(\.isNumber) {
                words[words.count - 1] = last + "." + part
                continue
            }
            switch part.lowercased() {
            case "gpt": words.append("GPT")
            case "deepseek": words.append("DeepSeek")
            default: words.append(part.prefix(1).uppercased() + part.dropFirst())
            }
        }
        return words.joined(separator: " ")
    }
}
