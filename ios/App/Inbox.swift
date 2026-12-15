import Foundation
import CryptoKit
import AgentProtocol

actor Inbox {
    static let shared = Inbox()
    static let directory = URL.documentsDirectory.appending(path: "Received", directoryHint: .isDirectory)
    static var files: [URL] {
        let fm = FileManager.default
        return ((try? fm.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? [])
            .flatMap { (try? fm.contentsOfDirectory(at: $0, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])) ?? [] }
    }
    private struct Transfer: Codable {
        let name, hash: String
        let size, total: Int
        var next = 0, bytes = 0
    }

    func receive(_ input: [String: Any]) throws -> [String: Any] {
        guard let id = input["transferId"] as? String, !id.isEmpty, id.count < 256,
              let index = input["index"] as? Int, index >= 0,
              let raw = input["dataBase64"] as? String, let data = Data(base64Encoded: raw),
              data.count <= 1048576 else { throw WireError.invalidResponse }
        let fm = FileManager.default
        let key = SHA256.hash(data: Data(id.utf8)).map { String(format: "%02x", $0) }.joined()
        let folder = Self.directory.appending(path: key, directoryHint: .isDirectory)
        let state = folder.appending(path: ".state")
        let part = folder.appending(path: ".partial")
        var transfer: Transfer
        if fm.fileExists(atPath: state.path) {
            transfer = try JSONDecoder().decode(Transfer.self, from: Data(contentsOf: state))
        } else {
            guard index == 0, let name = input["name"] as? String, !name.isEmpty, name.utf8.count <= 240,
                  !name.hasPrefix("."), !name.contains("/"), !name.contains("\\"), !name.contains("\0"),
                  let hash = input["sha256"] as? String, hash.count == 64, hash.allSatisfy({ $0.isHexDigit }),
                  let size = input["size"] as? Int, (0...1073741824).contains(size),
                  let total = input["total"] as? Int, (1...65536).contains(total) else { throw WireError.invalidResponse }
            transfer = Transfer(name: name, hash: hash.lowercased(), size: size, total: total)
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data().write(to: part)
            try JSONEncoder().encode(transfer).write(to: state, options: .atomic)
        }
        let output = folder.appendingPathComponent(transfer.name)
        if fm.fileExists(atPath: output.path) { return ["status": "received", "bytes": transfer.size, "path": output.path] }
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
                try fm.moveItem(at: part, to: output)
                return ["status": "received", "bytes": transfer.size, "path": output.path]
            }
            try JSONEncoder().encode(transfer).write(to: state, options: .atomic)
        }
        return ["status": "partial", "bytes": transfer.bytes, "nextIndex": transfer.next]
    }
}
