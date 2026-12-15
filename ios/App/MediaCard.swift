import AgentProtocol
import QuickLook
import SwiftUI
import UniformTypeIdentifiers

struct MediaCard: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    @State private var preview: URL?
    @State private var progress: Double?
    @State private var failure: String?
    @State private var job: Task<Void, Never>?

    var body: some View {
        VStack(alignment: .leading) {
            if let progress {
                ProgressView(value: progress)
                Button("Cancel") { job?.cancel() }
            } else {
                Button(row.text, systemImage: "play.rectangle") { job = Task { await load() } }
                    .frame(minHeight: 44).disabled(!model.online)
            }
            if let failure { Text(failure).font(.footnote).foregroundStyle(.secondary) }
        }.quickLookPreview($preview)
    }

    private func load() async {
        let meta = row.metadata
        guard let token = meta["token"] as? String, let size = meta["size"] as? Int,
              size > 0, let mime = meta["mime"] as? String,
              let type = UTType(mimeType: mime), type.conforms(to: .audiovisualContent) || type.conforms(to: .image),
              let ext = type.preferredFilenameExtension else { failure = "This media format is unavailable."; return }
        let url = URL.cachesDirectory.appendingPathComponent(UUID().uuidString).appendingPathExtension(ext)
        failure = nil
        progress = 0
        defer { progress = nil }
        do {
            try Data().write(to: url)
            let file = try FileHandle(forWritingTo: url)
            defer { try? file.close() }
            var offset = 0
            while offset < size {
                try Task.checkCancellation()
                let length = min(size - offset, 1048576)
                let ask: [String: Any] = ["chat": "main", "token": token, "offset": offset, "length": length]
                guard let answer = try await model.request("media.fetch", [ask]) as? [String: Any],
                      let blob = answer["bytes"] as? [String: String], let encoded = blob["$b64"],
                      let bytes = Data(base64Encoded: encoded), !bytes.isEmpty, bytes.count <= length else {
                    throw WireError.invalidResponse
                }
                try file.write(contentsOf: bytes)
                offset += bytes.count
                progress = Double(offset) / Double(size)
            }
            try Task.checkCancellation()
            preview = url
        } catch {
            if !Task.isCancelled { failure = error.localizedDescription }
            try? FileManager.default.removeItem(at: url)
        }
    }
}
