import Foundation

public enum ConnectionStatus: String {
    case connecting = "Connecting", online = "Online", offline = "Offline"

    public func label(_ name: String) -> String { name + " · " + rawValue }

    /// A reply on the pinned RPC socket establishes liveness independently of optional feature calls.
    public mutating func receivedReply(current: Bool) { if current { self = .online } }
    public mutating func closed(current: Bool, tryingNext: Bool) {
        if current { self = tryingNext ? .connecting : .offline }
    }
}

public struct ChatAttachment: Identifiable {
    public let path: String
    public let name: String
    public let mime: String
    public let size: Int?
    public var id: String { path }
    public var image: Bool { mime.hasPrefix("image/") }
    public static let limit = 20

    public static func upload(name: String, mime: String, bytes: Data) throws -> [Any] {
        guard !bytes.isEmpty, bytes.count <= 20_000_000 else { throw WireError.rejected("Choose a nonempty file under 20 MB.") }
        return [name, mime, ["$b64": bytes.base64EncodedString()]]
    }
}

extension ChatRow {
    public var closed: Bool { (metadata["closedAt"] as? NSNumber)?.doubleValue ?? 0 > 0 }
    public var isPendingQuestion: Bool {
        kind == "question" && !closed && (metadata["answer"] as? String ?? "").isEmpty
    }
    public var attachments: [ChatAttachment] {
        let m = metadata
        var entries = m["attachments"] as? [[String:Any]] ?? []
        var images = m["images"] as? [String] ?? []
        if let one = m["image"] as? String { images.append(one) }
        entries += images.map { ["path": $0, "mime": "image/*"] }
        var seen = Set<String>()
        let voice = voiceSource
        let dictationID = ((m["dictation"] as? [String: Any])?["id"] as? String)?.lowercased() ?? ""
        let isVoiceNote = voice != nil || kind == "voice_note" || (m["voice"] as? [String: Any]) != nil || !dictationID.isEmpty
        let audioExtensions = [".wav", ".m4a", ".mp3", ".aac", ".ogg", ".opus", ".caf", ".webm"]
        return entries.compactMap { item in
            guard let path = item["path"] as? String, !path.isEmpty, seen.insert(path).inserted else { return nil }
            let name = (item["name"] as? String ?? path).replacingOccurrences(of: "\\", with: "/")
                .split(separator: "/").last.map(String.init) ?? "Attachment"
            if voice == .attachment(path) { return nil }
            let mime = (item["mime"] as? String ?? "application/octet-stream").lowercased()
            let lowerName = name.lowercased()
            let lowerPath = path.replacingOccurrences(of: "\\", with: "/").lowercased()
            if isVoiceNote {
                if mime.hasPrefix("audio/") || audioExtensions.contains(where: { lowerName.hasSuffix($0) || lowerPath.hasSuffix($0) }) {
                    return nil
                }
                if lowerPath.contains("/voice-notes/") || lowerPath.contains("/pending-takes/") {
                    return nil
                }
                if !dictationID.isEmpty && (lowerName.contains(dictationID) || lowerPath.contains(dictationID)) {
                    return nil
                }
            }
            if case .note(let file) = voice {
                let bare = file.hasPrefix("take-") ? String(file.dropFirst(5)) : file
                if lowerName == file.lowercased() || lowerName == bare.lowercased() || lowerPath.hasSuffix(file.lowercased()) || lowerPath.hasSuffix(bare.lowercased()) {
                    return nil
                }
            }
            return ChatAttachment(path:path, name:name, mime:item["mime"] as? String ?? "application/octet-stream", size:item["size"] as? Int)
        }
    }
}

public struct ProjectBadge {
    public let glyph, color, image: String
    public init(_ project: [String:Any]) {
        let icon = project["icon"] as? [String:Any] ?? [:]
        glyph = icon["glyph"] as? String ?? project["emoji"] as? String ?? project["icon"] as? String ?? ""
        color = icon["color"] as? String ?? project["color"] as? String ?? "iris"
        image = icon["image"] as? String ?? ""
    }
    public var symbol: String? {
        ["folder":"folder.fill","building":"building.2.fill","code":"chevron.left.forwardslash.chevron.right",
         "term":"terminal","globe":"globe","doc":"doc.text.fill","mail":"envelope.fill","cal":"calendar",
         "chat":"bubble.left.fill","tasks":"checkmark.circle.fill","heart":"heart.fill","bolt":"bolt.fill",
         "shield":"shield.fill","key":"key.fill","palette":"paintpalette.fill","monitor":"desktopcomputer",
         "phone":"iphone","person":"person.fill","server":"server.rack","shot":"camera.viewfinder"][glyph]
    }
}

public struct HelperInfo {
    public let owner: [String:Any]
    public let home, status, latest, group: String
    public let running, waiting: Bool
    /// A project chat that finished its turn and is waiting for a next message: not working, and not his move.
    public let idle: Bool
    /// When THIS run began: a helper's own start, or for a project chat the first line of its current burst of work
    /// (never when the chat was created).
    public let since: Date?
    public let stopMethod, stopID: String
    /// A project chat with no new line for this long is not working, whatever its stored state says.
    public static let quietAfter: TimeInterval = 180
    public init(_ raw: [String:Any], projects: [[String:Any]], now: Date = Date()) {
        func text(_ key: String) -> String { raw[key] as? String ?? "" }
        let chat = text("projectChat")
        home = [chat,text("parentChat"),text("chat")].first { !$0.isEmpty } ?? "main"
        let declared = raw["owner"] as? [String:Any] ?? [:]
        let ownerID = declared["id"] as? String ?? ""
        let thread = home
        let owned = declared["kind"] as? String == "project"
        let byName = declared["name"] as? String ?? ""
        var project = projects.first {
            owned && (ownerID.isEmpty ? $0["name"] as? String == byName : $0["id"] as? String == ownerID)
        } ?? projects.first {
            thread != "main" && ($0["chats"] as? [String] ?? []).contains(thread)
        } ?? [:]
        if owned {
            for (key,value) in declared where (value as? String) != "" && project[key] == nil { project[key] = value }
        }
        owner = project
        group = [project["id"] as? String, project["name"] as? String].compactMap { $0 }.first { !$0.isEmpty }
            ?? (home == "main" ? "main" : "other")
        // The node marks a project chat "waiting" when its agent had the last word: the chat is idle, not blocked on him.
        let isChat = text("kind") == "project-chat"
        let rawWaiting = raw["waiting"] as? Bool == true
        waiting = rawWaiting && !isChat
        let queued = raw["queued"] as? Bool == true
        let stall = (raw["stall"] as? [String:Any])?["label"] as? String
        let rawState = text("state").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let effectiveState = rawState.isEmpty ? "working" : rawState
        let ended = (raw["endedAt"] as? NSNumber)?.doubleValue ?? 0
        let stepTimes = (raw["steps"] as? [[String:Any]] ?? []).compactMap { ($0["at"] as? NSNumber)?.doubleValue }.filter { $0 > 0 }
        let activity = max((raw["activityAt"] as? NSNumber)?.doubleValue ?? 0, stepTimes.max() ?? 0)
        let quiet = isChat && activity > 0 && now.timeIntervalSince1970 * 1000 - activity > Self.quietAfter * 1000
        running = (effectiveState == "working" || effectiveState == "running" || queued) && !rawWaiting && ended <= 0 && !quiet
        idle = isChat && !running
        if waiting { status = "Waiting for you" }
        else if queued { status = "Queued" }
        else if running { status = stall ?? "Working" }
        else if isChat { status = (raw["done"] as? String ?? "").isEmpty && (raw["result"] as? String ?? "").isEmpty ? "Idle" : "Done" }
        else { status = stall ?? effectiveState.capitalized }
        if !isChat {
            since = (raw["startedAt"] as? NSNumber).map { Date(timeIntervalSince1970: $0.doubleValue / 1000) }
        } else {
            // Walk back through this chat's lines while they come within fifteen minutes of each other (a long build or
            // test run can sit quiet for ten): that burst is this run.
            var start = stepTimes.last
            for time in stepTimes.reversed().dropFirst() {
                guard let current = start, current - time < 900_000 else { break }
                start = time
            }
            since = (start ?? (activity > 0 ? activity : nil)).map { Date(timeIntervalSince1970: $0 / 1000) }
        }
        let step = (raw["steps"] as? [[String:Any]])?.last?["text"] as? String ?? ""
        let lines = running ? [text("line"),step,text("brief")] : [text("done"),step,text("result"),text("line")]
        latest = lines.first { !$0.isEmpty } ?? ""
        stopMethod = chat.isEmpty ? "helpers.stop" : "chat.stop"
        stopID = chat.isEmpty ? text("id") : chat
    }
}

public struct HelperGroup: Identifiable {
    public let id: String
    public let owner: [String:Any]
    public var name: String { owner["name"] as? String ?? (id == "main" ? "Main chat" : "Other chats") }
    public struct Member: Identifiable {
        public let id: String
        public let raw: [String:Any]
        public let info: HelperInfo
        public let child: Bool
        public init(id: String, raw: [String:Any], info: HelperInfo, child: Bool = false) {
            self.id = id; self.raw = raw; self.info = info; self.child = child
        }
    }
    public private(set) var members: [Member] = []
    public var running: Int { members.filter { $0.info.running }.count }
    public var waiting: Int { members.filter { $0.info.waiting }.count }

    public static func totalRunning(_ cards: [[String:Any]], projects: [[String:Any]]) -> Int {
        groups(cards, projects: projects).reduce(0) { $0 + $1.running }
    }

    public static func activeGroups(_ cards: [[String:Any]], projects: [[String:Any]]) -> [HelperGroup] {
        groups(cards, projects: projects).filter { $0.running > 0 || $0.waiting > 0 }
    }

    public static func groups(_ cards: [[String:Any]], projects: [[String:Any]]) -> [HelperGroup] {
        var groups: [HelperGroup] = []
        var parents: [String:Int] = [:]
        var last: Int?
        for card in cards {
            guard let id = card["id"] as? String, parents[id] == nil else { continue }
            let info = HelperInfo(card, projects: projects)
            let parent = card["parentHelper"] as? String ?? ""
            let inherited = parent.isEmpty ? (card["depth"] as? Int == 1 ? last : nil) : parents[parent]
            let index = inherited ?? groups.firstIndex { $0.id == info.group } ?? groups.count
            if index == groups.count { groups.append(HelperGroup(id: info.group, owner: info.owner)) }
            groups[index].members.append(Member(id:id, raw:card, info:info, child:inherited != nil))
            parents[id] = index
            last = index
        }
        return groups.filter { $0.id == "main" } + groups.filter { $0.id != "main" }
    }
}
