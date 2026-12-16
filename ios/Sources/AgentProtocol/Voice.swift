import Foundation

/// Android VoiceMessage.dictation and TakesApp.upload. Offsets count raw PCM bytes, never WAV headers.
public struct VoiceTake {
    public let id: String
    public let caption: String
    public let pcm: Data

    public init(id: String, caption: String, pcm: Data) throws {
        guard id.range(of: "^[A-Za-z0-9_-]{1,64}$", options: .regularExpression) != nil,
              pcm.count.isMultiple(of: 2), pcm.count >= 16_000 else {
            throw WireError.rejected("Record at least half a second of audio.")
        }
        guard pcm.count <= 32_000 * 60 * 30 else { throw WireError.rejected("Voice notes can be up to 30 minutes.") }
        self.id = id
        self.caption = caption
        self.pcm = pcm
    }

    public var dictation: [String: Any] {
        ["id": id, "pending": true, "caption": caption, "voice": true]
    }

    public var start: [String: Any] {
        ["id": id, "bytes": pcm.count, "chat": "main", "caption": caption,
         "names": [String](), "languages": Array(Locale.preferredLanguages.prefix(6))]
    }

    public func chunk(at offset: Int) throws -> [String: Any] {
        guard (0..<pcm.count).contains(offset) else { throw WireError.invalidResponse }
        let end = min(offset + 256 * 1024, pcm.count)
        var body: [String: Any] = ["id": id, "offset": offset, "audio": ["$b64": pcm[offset..<end].base64EncodedString()]]
        if end == pcm.count { body["last"] = true }
        return body
    }

    public var finish: [String: Any] { ["id": id, "bytes": pcm.count] }
}

public enum VoiceSource: Hashable {
    case note(String)
    case attachment(String)
}

extension ChatRow {
    public var voiceSource: VoiceSource? {
        let meta = metadata
        let sent = meta["voice"] as? [String: Any]
        let file = kind == "voice_note" ? meta["file"] as? String : sent?["file"] as? String
        if let file, file.range(of: "^[a-zA-Z0-9_-]{1,100}\\.wav$", options: .regularExpression) != nil {
            return .note(file)
        }
        guard kind == "user", let files = meta["attachments"] as? [[String: Any]] else { return nil }
        for item in files {
            guard let path = item["path"] as? String, !path.isEmpty else { continue }
            let name = (item["name"] as? String ?? path).lowercased()
            if name.hasSuffix("voice note.m4a") || (text == "Listen to this voice note." && path.lowercased().hasSuffix(".m4a")) {
                return .attachment(path)
            }
        }
        return nil
    }
}
