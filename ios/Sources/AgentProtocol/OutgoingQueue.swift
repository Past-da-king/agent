import Foundation

/// Disk form of the send queue. Voice notes used to be skipped here, so a recorded take lived only in
/// memory: a relaunch, a jetsam kill or a TestFlight update while the link was flapping lost it for good.
public enum OutgoingQueue {
    public static func encode(_ items: [OutgoingMessage]) -> [[String: Any]] {
        items.compactMap { item in
            guard !item.confirmed, item.attachments.isEmpty else { return nil }
            if let clip = item.voiceClipURL {
                return ["id": item.id, "text": item.text, "vault": "", "at": item.createdAt,
                        "clip": clip.lastPathComponent, "take": item.voiceTakeID ?? "",
                        "dur": item.voiceDurationSeconds ?? 0, "up": item.voiceUploaded]
            }
            guard !item.text.isEmpty else { return nil }
            return ["id": item.id, "text": item.text, "vault": item.vaultRef ?? "", "at": item.createdAt]
        }
    }

    /// Restored items come back as failed("Offline") so the reconnect path resends them (sendOnce and takeStart are idempotent).
    /// A voice item whose audio file is gone is dropped; a bubble that can never send would only mislead.
    public static func decode(_ saved: [[String: Any]], clipDirectory: URL,
                              fileExists: (URL) -> Bool = { FileManager.default.fileExists(atPath: $0.path) }) -> [OutgoingMessage] {
        saved.compactMap { item in
            guard let id = item["id"] as? String, let text = item["text"] as? String else { return nil }
            let at = (item["at"] as? NSNumber)?.int64Value ?? Int64(Date().timeIntervalSince1970 * 1000)
            if let name = item["clip"] as? String, !name.isEmpty, !name.contains("/") {
                let url = clipDirectory.appending(path: name)
                guard fileExists(url) else { return nil }
                let take = item["take"] as? String ?? ""
                return OutgoingMessage(id: id, chat: "main", text: text, voiceClipURL: url,
                                       voiceDurationSeconds: (item["dur"] as? NSNumber)?.doubleValue,
                                       voiceTakeID: take.isEmpty ? nil : take,
                                       voiceUploaded: item["up"] as? Bool ?? false,
                                       createdAt: at, state: .failed("Offline"))
            }
            let vault = item["vault"] as? String ?? ""
            return OutgoingMessage(id: id, chat: "main", text: text, vaultRef: vault.isEmpty ? nil : vault,
                                   createdAt: at, state: .failed("Offline"))
        }
    }
}
