import Foundation
import CryptoKit
import AgentProtocol

actor Inbox {
    static let shared = Inbox()
    static let directory = URL.documentsDirectory.appending(path: "Received", directoryHint: .isDirectory)
    static var files: [URL] {
        let fm = FileManager.default
        return ((try? fm.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.isDirectoryKey], options: [.skipsHiddenFiles])) ?? [])
            .flatMap { url -> [URL] in
                if url.hasDirectoryPath { return (try? fm.contentsOfDirectory(at: url, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])) ?? [] }
                return [url]
            }.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
    }
    private struct Transfer: Codable {
        let name, hash: String
        var savedName: String? = nil
        let size, total: Int
        var next = 0, bytes = 0
    }

    func receiveLegacy(_ input: [String: Any]) throws -> [String: Any] {
        guard let name = input["name"] as? String, Self.validName(name),
              let raw = input["data"] as? String, raw.utf8.count <= 22_369_624,
              let data = Data(base64Encoded: raw), data.count <= 16 * 1024 * 1024,
              (input["size"] == nil && !data.isEmpty) || input["size"] as? Int == data.count else {
            throw WireError.invalidResponse
        }
        let manager = FileManager.default
        try manager.createDirectory(at: Self.directory, withIntermediateDirectories: true)
        var output = Self.directory.appendingPathComponent(name)
        if manager.fileExists(atPath: output.path) {
            output = Self.directory.appendingPathComponent(String(UUID().uuidString.prefix(8)) + "-" + name)
        }
        try data.write(to: output, options: [.atomic, .completeFileProtection])
        let hash = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        return ["type": "file", "path": output.path, "size": data.count, "sha256": hash]
    }

    private static func validName(_ name: String) -> Bool {
        !name.isEmpty && name.utf8.count <= 240 && !name.hasPrefix(".")
            && !name.contains("/") && !name.contains("\\") && !name.contains("\0")
    }

    func receive(_ input: [String: Any]) throws -> [String: Any] {
        guard let id = input["transferId"] as? String, !id.isEmpty, id.count < 256,
              let index = input["index"] as? Int, index >= 0,
              let raw = input["dataBase64"] as? String, let data = Data(base64Encoded: raw),
              data.count <= 1048576 else { throw WireError.invalidResponse }
        let fm = FileManager.default
        let key = SHA256.hash(data: Data(id.utf8)).map { String(format: "%02x", $0) }.joined()
        let folder = URL.applicationSupportDirectory.appending(path: "Transfers/" + key, directoryHint: .isDirectory)
        let state = folder.appending(path: ".state")
        let part = folder.appending(path: ".partial")
        var transfer: Transfer
        if fm.fileExists(atPath: state.path) {
            transfer = try JSONDecoder().decode(Transfer.self, from: Data(contentsOf: state))
        } else {
            guard index == 0, let name = input["name"] as? String, Self.validName(name),
                  let hash = input["sha256"] as? String, hash.count == 64, hash.allSatisfy({ $0.isHexDigit }),
                  let size = input["size"] as? Int, (0...1073741824).contains(size),
                  let total = input["total"] as? Int, (1...65536).contains(total) else { throw WireError.invalidResponse }
            transfer = Transfer(name: name, hash: hash.lowercased(), size: size, total: total)
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data().write(to: part)
            try JSONEncoder().encode(transfer).write(to: state, options: .atomic)
        }
        if let saved = transfer.savedName {
            let output = Self.directory.appendingPathComponent(saved)
            guard fm.fileExists(atPath: output.path) else { throw WireError.rejected("The received file was moved.") }
            return ["status": "received", "bytes": transfer.size, "path": output.path, "sha256": transfer.hash]
        }
        if transfer.next == index {
            guard index < transfer.total, transfer.bytes + data.count <= transfer.size else { throw WireError.invalidResponse }
            let file = try FileHandle(forWritingTo: part)
            try file.truncate(atOffset: UInt64(transfer.bytes))
            try file.seekToEnd()
            try file.write(contentsOf: data)
            try file.close()
            transfer.next += 1
            transfer.bytes += data.count
            if transfer.next == transfer.total {
                let reader = try FileHandle(forReadingFrom: part)
                defer { try? reader.close() }
                var digest = SHA256()
                while let chunk = try reader.read(upToCount: 1048576), !chunk.isEmpty { digest.update(data: chunk) }
                guard transfer.bytes == transfer.size, digest.finalize().map({ String(format: "%02x", $0) }).joined() == transfer.hash else {
                    throw WireError.rejected("The received file did not match its checksum.")
                }
                try fm.createDirectory(at: Self.directory, withIntermediateDirectories: true)
                var output = Self.directory.appendingPathComponent(transfer.name)
                if fm.fileExists(atPath: output.path) {
                    let suffix = output.pathExtension
                    output = Self.directory.appendingPathComponent(String(key.prefix(10)) + "-" + transfer.name)
                    guard suffix == output.pathExtension else { throw WireError.invalidResponse }
                }
                try fm.moveItem(at: part, to: output)
                transfer.savedName = output.lastPathComponent
                try JSONEncoder().encode(transfer).write(to: state, options: .atomic)
                // "name" only on the chunk that finished the file, so a repeated last chunk never raises a second notice.
                return ["status": "received", "bytes": transfer.size, "path": output.path, "sha256": transfer.hash, "name": output.lastPathComponent]
            }
            try JSONEncoder().encode(transfer).write(to: state, options: .atomic)
        }
        return ["status": "partial", "bytes": transfer.bytes, "nextIndex": transfer.next]
    }
}
