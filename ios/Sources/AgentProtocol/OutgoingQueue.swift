import Foundation

/// Disk form of the send queue. Voice notes and attachments used to be skipped here, so a pending
/// message lived only in memory: a relaunch, a jetsam kill or a TestFlight update while the link
/// was flapping lost it for good. Attachment copies are kept by the app under
/// `<attachmentDirectory>/<message id>/<name>` before the message joins the queue.
public enum OutgoingQueue {
    public static func encode(_ items: [OutgoingMessage]) -> [[String: Any]] {
        items.compactMap { item in
            guard !item.confirmed else { return nil }
            var place: [String: Any] = item.chat == "main" ? [:] : ["chat": item.chat]
            if let source = item.copyOf { place["copyOf"] = source; place["project"] = item.copyProject }
            if let clip = item.voiceClipURL {
                let voice: [String: Any] = ["id": item.id, "text": item.text, "vault": "", "at": item.createdAt,
                                            "clip": clip.lastPathComponent, "take": item.voiceTakeID ?? "",
                                            "dur": item.voiceDurationSeconds ?? 0, "up": item.voiceUploaded]
                return voice.merging(place) { own, _ in own }
            }
            guard !item.text.isEmpty || !item.attachments.isEmpty else { return nil }
            var entry: [String: Any] = ["id": item.id, "text": item.text, "vault": item.vaultRef ?? "", "at": item.createdAt]
            if !item.attachments.isEmpty {
                entry["files"] = item.attachments.map { attachment -> [String: Any] in
                    var file: [String: Any] = ["name": attachment.name, "mime": attachment.mime, "size": attachment.size]
                    if let uploaded = attachment.uploadedDescriptor { file["up"] = storable(uploaded) }
                    return file
                }
            }
            return entry.merging(place) { own, _ in own }
        }
    }

    /// The settings store takes no JSON null: one inside a file's details would end the app as the queue is saved.
    private static func storable(_ value: [String: Any]) -> [String: Any] {
        value.compactMapValues { storable($0) }
    }

    private static func storable(_ value: Any) -> Any? {
        if value is NSNull { return nil }
        if let map = value as? [String: Any] { return map.compactMapValues { storable($0) } }
        if let list = value as? [Any] { return list.compactMap { storable($0) } }
        return value
    }

    /// Restored items come back as failed("Offline") so the reconnect path resends them (sendOnce and takeStart are idempotent).
    /// A voice item whose audio file is gone is dropped; so is an attachment that is not in the kept folder
    /// (its bubble could never send). Words he typed survive even when the picture is gone.
    public static func decode(_ saved: [[String: Any]], clipDirectory: URL,
                              attachmentDirectory: URL? = nil,
                              fileExists: (URL) -> Bool = { FileManager.default.fileExists(atPath: $0.path) }) -> [OutgoingMessage] {
        saved.compactMap { item in
            guard let id = item["id"] as? String, let text = item["text"] as? String else { return nil }
            let chat = (item["chat"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "main"
            let copyOf = item["copyOf"] as? String
            let project = item["project"] as? String ?? ""
            let at = (item["at"] as? NSNumber)?.int64Value ?? Int64(Date().timeIntervalSince1970 * 1000)
            if let name = item["clip"] as? String, !name.isEmpty, !name.contains("/") {
                let url = clipDirectory.appending(path: name)
                guard fileExists(url) else { return nil }
                let take = item["take"] as? String ?? ""
                return OutgoingMessage(id: id, chat: chat, text: text, voiceClipURL: url,
                                       voiceDurationSeconds: (item["dur"] as? NSNumber)?.doubleValue,
                                       voiceTakeID: take.isEmpty ? nil : take,
                                       voiceUploaded: item["up"] as? Bool ?? false,
                                       createdAt: at, state: .failed("Offline"), copyOf: copyOf, copyProject: project)
            }
            var attachments: [OutgoingAttachment] = []
            if let root = attachmentDirectory, let files = item["files"] as? [[String: Any]],
               id == (id as NSString).lastPathComponent, !id.isEmpty, id != ".", id != ".." {
                let folder = root.appending(path: id, directoryHint: .isDirectory)
                for file in files {
                    guard let name = file["name"] as? String, !name.isEmpty,
                          name == (name as NSString).lastPathComponent, name != ".", name != ".." else { continue }
                    let url = folder.appending(path: name)
                    // A file already on the computer needs no copy here: a message sent on may know it only by its path.
                    guard fileExists(url) || (copyOf != nil && file["up"] != nil) else { continue }
                    attachments.append(OutgoingAttachment(
                        localURL: url, name: name,
                        mime: file["mime"] as? String ?? "application/octet-stream",
                        size: (file["size"] as? NSNumber)?.intValue ?? 0,
                        uploadedDescriptor: file["up"] as? [String: Any]))
                }
            }
            guard !text.isEmpty || !attachments.isEmpty else { return nil }
            let vault = item["vault"] as? String ?? ""
            return OutgoingMessage(id: id, chat: chat, text: text, vaultRef: vault.isEmpty ? nil : vault,
                                   attachments: attachments, createdAt: at, state: .failed("Offline"), copyOf: copyOf, copyProject: project)
        }
    }
}
