import Foundation

public enum OutgoingState: Equatable, Sendable {
    case sending(progress: Double)
    case failed(String)

    public var isSending: Bool {
        if case .sending = self { return true }
        return false
    }

    public var isFailed: Bool {
        if case .failed = self { return true }
        return false
    }

    public var progress: Double {
        if case .sending(let p) = self { return min(max(p, 0), 1) }
        return 0
    }

    public var errorText: String? {
        if case .failed(let message) = self { return message }
        return nil
    }
}

public struct OutgoingAttachment: Identifiable {
    public let id: UUID
    public let localURL: URL
    public let name: String
    public let mime: String
    public let size: Int
    public var uploadedDescriptor: [String: Any]?

    public var isImage: Bool { mime.hasPrefix("image/") }
    public var isUploaded: Bool { uploadedDescriptor != nil }

    public init(
        id: UUID = UUID(),
        localURL: URL,
        name: String,
        mime: String,
        size: Int,
        uploadedDescriptor: [String: Any]? = nil
    ) {
        self.id = id
        self.localURL = localURL
        self.name = name
        self.mime = mime
        self.size = size
        self.uploadedDescriptor = uploadedDescriptor
    }
}

public struct OutgoingMessage: Identifiable {
    public let id: String
    public let chat: String
    public let text: String
    public let vaultRef: String?
    public var attachments: [OutgoingAttachment]
    public let voiceClipURL: URL?
    public let voiceDurationSeconds: Double?
    public var voiceTakeID: String?
    public var voiceUploaded: Bool
    public let createdAt: Int64
    public var state: OutgoingState
    public var confirmed: Bool
    /// Set when he sent one of his messages on to another chat: the original, and the project of the chat it goes to.
    public let copyOf: String?
    public let copyProject: String

    public init(
        id: String = UUID().uuidString.lowercased(),
        chat: String = "main",
        text: String,
        vaultRef: String? = nil,
        attachments: [OutgoingAttachment] = [],
        voiceClipURL: URL? = nil,
        voiceDurationSeconds: Double? = nil,
        voiceTakeID: String? = nil,
        voiceUploaded: Bool = false,
        createdAt: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        state: OutgoingState = .sending(progress: 0.08),
        confirmed: Bool = false,
        copyOf: String? = nil,
        copyProject: String = ""
    ) {
        self.id = id
        self.chat = chat
        self.text = text
        self.vaultRef = vaultRef
        self.attachments = attachments
        self.voiceClipURL = voiceClipURL
        self.voiceDurationSeconds = voiceDurationSeconds
        self.voiceTakeID = voiceTakeID
        self.voiceUploaded = voiceUploaded
        self.createdAt = createdAt
        self.state = state
        self.confirmed = confirmed
        self.copyOf = copyOf
        self.copyProject = copyProject
    }

    public var isVoiceNote: Bool { voiceClipURL != nil }

    /// The words that go with a recording the computer already has: a copy keeps its own, a new voice note has none yet.
    public var voiceRetryText: String { copyOf == nil ? "" : text }

    /// What stays queued when he moves to another of his computers: the messages he sent to a chat of his. That computer
    /// may not have the recording, so it goes up again (each file is checked there as it goes).
    public static func movedToAnotherComputer(_ items: [OutgoingMessage]) -> [OutgoingMessage] {
        items.filter { $0.copyOf != nil }.map { item in
            var item = item
            item.voiceUploaded = false
            return item
        }
    }

    public var wireText: String {
        guard let vaultRef, !vaultRef.isEmpty else { return text }
        return text + " {{vault:\(vaultRef)}}"
    }

    /// True when a persisted server row corresponds to this optimistic outgoing bubble,
    /// allowing seamless handoff without duplicate bubbles.
    public func matchesServerRow(_ row: ChatRow) -> Bool {
        guard row.kind == "user" else { return false }
        let meta = row.metadata
        let rowChat = (meta["chat"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "main"
        guard rowChat == chat else { return false }

        // The node keeps a message under `send-<id>`; older rows carry the id in their details.
        let rowID = row.id.lowercased()
        let sentID = (meta["sendId"] as? String ?? "").lowercased()
        if rowID == "send-" + id.lowercased() || sentID == id.lowercased() { return true }
        if let takeID = voiceTakeID, !takeID.isEmpty {
            let rowDictID = (meta["dictation"] as? [String: Any])?["id"] as? String
            if rowDictID == takeID { return true }
            if case .note(let file) = row.voiceSource, file.contains(takeID) { return true }
        }
        // A row of another send is never this one, whatever it says: he may say the same words twice, or in two chats.
        if rowID.hasPrefix("send-") || !sentID.isEmpty { return false }
        // The echo can land before the send call returns, so an in-flight bubble matches too (never two bubbles).
        guard confirmed || state.isSending else { return false }
        guard row.createdAt >= createdAt - 15_000 else { return false }

        if isVoiceNote {
            return row.voiceSource != nil
        }
        if !attachments.isEmpty {
            let serverNames = Set(row.attachments.map(\.name))
            let localNames = Set(attachments.map(\.name))
            if !localNames.isEmpty && localNames.isSubset(of: serverNames) {
                return true
            }
        }
        let expected = wireText.trimmingCharacters(in: .whitespacesAndNewlines)
        let incoming = row.text.trimmingCharacters(in: .whitespacesAndNewlines)
        if !expected.isEmpty && incoming == expected {
            return true
        }
        return false
    }
}

extension OutgoingMessage {
    /// The bubbles still to draw: each server row claims at most one bubble, so a sent message is drawn once, as the
    /// optimistic bubble until its echo is in the thread and as the real row from that moment, never as both.
    public static func stillShown(_ items: [OutgoingMessage], rows: [ChatRow]) -> [OutgoingMessage] {
        var claimed: Set<String> = []
        return items.filter { item in
            if let row = rows.first(where: { !claimed.contains($0.id) && item.matchesServerRow($0) }) {
                claimed.insert(row.id)
                return false
            }
            return true
        }
    }
}
