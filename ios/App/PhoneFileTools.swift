import AgentProtocol
import Photos
import SwiftUI
import UniformTypeIdentifiers

/// A short, private log of what the node asked this phone to do, for phone_logs. Kept in memory, newest last.
@MainActor
enum PhoneLog {
    private static var log = RepeatingLog()
    static var lines: [(at: Date, text: String)] { log.lines }
    static func add(_ text: String) { log.add(text) }

    /// How one connection went: which link, the address, how far it got, how it ended and how long it took. Never the
    /// pass or the certificate. The same ending over and over is one line with a count.
    static func link(_ which: String, _ node: NodeClient, _ how: String) {
        let place = (node.address.host ?? "?") + ":" + String(node.address.port ?? 443)
        let seconds = String(format: "%.1f", Date().timeIntervalSince(node.startedAt))
        let line = "link \(which) \(place): \(node.stage.rawValue), \(how)"
        log.add(line + ", \(seconds) s", key: node.stage == .signedIn ? nil : line)
    }
}

/// What iOS lets an agent reach on the phone: the app's own Files (Received, recordings, attachments), the most
/// recent photos (after the person allows it once) and a short log. Nothing else on the phone is readable.
@MainActor
enum PhoneFileTools {
    static let names: Set<String> = ["phone_files", "phone_file_get", "transfer_serve", "photos_recent", "phone_logs"]
    static func handles(_ tool: String) -> Bool { names.contains(tool) }

    static let toolManifest: [[String: Any]] = {
        func tool(_ name: String, _ text: String, readOnly: Bool = true, _ props: [String: Any] = [:]) -> [String: Any] {
            ["name": name, "group": name.hasPrefix("photos") ? "photos" : (name == "phone_logs" ? "phone" : "files"), "description": text, "readOnly": readOnly,
             "params": ["type": "object", "properties": props] as [String: Any]]
        }
        let path: [String: Any] = ["type": "string", "description": "A path from phone_files"]
        return [
            tool("phone_files", "List the files Agent holds on this iPhone (received files, recordings, attachments). iOS does not let an app read other apps' files. Optional dir narrows it: received, recordings or attachments.", ["dir": ["type": "string"]]),
            tool("phone_file_get", "Read one file from phone_files, up to 8 MB, as base64 with its name, size and type.", ["path": path]),
            tool("transfer_serve", "Read a file from phone_files in chunks: pass offset and length (up to 1 MB); the reply says the total size and whether it is the last chunk.", ["path": path, "offset": ["type": "integer"], "length": ["type": "integer"]]),
            tool("photos_recent", "The most recent photos and screenshots on the phone (id, date, size). The first time the phone asks the person to allow it. thumbnails true adds small JPEGs of up to 6.", ["limit": ["type": "integer", "description": "How many, default 10, at most 50"], "thumbnails": ["type": "boolean"]]),
            tool("phone_logs", "The last lines of what this phone was asked to do and what went wrong, newest last.", ["lines": ["type": "integer", "description": "How many lines, default 60"]])
        ]
    }()

    private static var roots: [(name: String, url: URL)] {
        [("received", Inbox.directory),
         ("recordings", AudioLibrary.directory),
         ("attachments", URL.cachesDirectory.appending(path: "attachments", directoryHint: .isDirectory))]
    }

    /// Only files inside the app's own folders may be named.
    private static func resolve(_ path: String) throws -> URL {
        let url = URL(fileURLWithPath: path).standardizedFileURL.resolvingSymlinksInPath()
        for root in roots where url.path.hasPrefix(root.url.standardizedFileURL.resolvingSymlinksInPath().path + "/") {
            return url
        }
        throw WireError.rejected("That path is not one of Agent's folders on this phone.")
    }

    static func execute(tool: String, args: [String: Any]) async throws -> Any {
        PhoneLog.add("tool " + tool)
        func int(_ key: String, _ fallback: Int) -> Int { (args[key] as? NSNumber)?.intValue ?? fallback }
        switch tool {
        case "phone_files":
            let dir = (args["dir"] as? String ?? "").lowercased()
            var out: [[String: Any]] = []
            for root in roots where dir.isEmpty || dir == root.name {
                let walker = FileManager.default.enumerator(at: root.url, includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey, .isDirectoryKey], options: [.skipsHiddenFiles])
                while let url = walker?.nextObject() as? URL {
                    let v = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey, .isDirectoryKey])
                    if v?.isDirectory == true { continue }
                    out.append(["name": url.lastPathComponent, "path": url.path, "size": v?.fileSize ?? 0, "folder": root.name,
                                "modified": Int((v?.contentModificationDate ?? .distantPast).timeIntervalSince1970 * 1000)])
                    if out.count >= 300 { break }
                }
            }
            return ["files": out.sorted { ($0["modified"] as? Int ?? 0) > ($1["modified"] as? Int ?? 0) }]
        case "phone_file_get":
            let url = try resolve(args["path"] as? String ?? "")
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            guard size <= 8 * 1024 * 1024 else { throw WireError.rejected("Over 8 MB: read it in chunks with transfer_serve.") }
            let data = try Data(contentsOf: url)
            return ["name": url.lastPathComponent, "size": data.count, "mime": mime(url), "base64": data.base64EncodedString()]
        case "transfer_serve":
            let url = try resolve(args["path"] as? String ?? "")
            let total = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            let offset = max(0, int("offset", 0)), length = min(1_048_576, max(1, int("length", 262_144)))
            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }
            try handle.seek(toOffset: UInt64(offset))
            let chunk = try handle.read(upToCount: length) ?? Data()
            return ["name": url.lastPathComponent, "mime": mime(url), "total": total, "offset": offset, "length": chunk.count,
                    "done": offset + chunk.count >= total, "base64": chunk.base64EncodedString()]
        case "photos_recent":
            var status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
            if status == .notDetermined { status = await PHPhotoLibrary.requestAuthorization(for: .readWrite) }
            guard status == .authorized || status == .limited else { throw WireError.rejected("The person has not allowed photo access for Agent. Ask them to allow it in Settings > Agent > Photos.") }
            let limit = min(50, max(1, int("limit", 10)))
            let options = PHFetchOptions()
            options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
            options.fetchLimit = limit
            let assets = PHAsset.fetchAssets(with: options)
            var out: [[String: Any]] = []
            let wantThumbs = args["thumbnails"] as? Bool == true
            var index = 0
            assets.enumerateObjects { asset, _, _ in
                var row: [String: Any] = ["id": asset.localIdentifier, "type": asset.mediaType == .video ? "video" : "image",
                                          "width": asset.pixelWidth, "height": asset.pixelHeight,
                                          "created": Int((asset.creationDate ?? .distantPast).timeIntervalSince1970 * 1000),
                                          "screenshot": asset.mediaSubtypes.contains(.photoScreenshot)]
                if wantThumbs && index < 6 {
                    let request = PHImageRequestOptions()
                    request.isSynchronous = true; request.deliveryMode = .fastFormat; request.isNetworkAccessAllowed = false
                    PHImageManager.default().requestImage(for: asset, targetSize: CGSize(width: 320, height: 320), contentMode: .aspectFit, options: request) { image, _ in
                        if let data = image?.jpegData(compressionQuality: 0.6) { row["thumbnail_base64"] = data.base64EncodedString() }
                    }
                }
                index += 1
                out.append(row)
            }
            return ["access": status == .limited ? "limited" : "full", "photos": out]
        case "phone_logs":
            let count = min(400, max(1, int("lines", 60)))
            let stamp = ISO8601DateFormatter()
            return ["lines": PhoneLog.lines.suffix(count).map { stamp.string(from: $0.at) + " " + $0.text }]
        default:
            throw WireError.rejected("Unknown tool")
        }
    }

    private static func mime(_ url: URL) -> String {
        UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
    }
}
