import AgentProtocol
import AVKit
import QuickLook
import SwiftUI
import UniformTypeIdentifiers

struct MediaCard: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    var body: some View {
        InlineMedia(source: row.metadata["src"] as? String ?? "agent-media://f/" + (row.metadata["token"] as? String ?? ""),
                    caption: row.text, kind: row.metadata["kind"] as? String ?? "image")
            .environmentObject(model)
    }
}

struct InlineMedia: View {
    @EnvironmentObject private var model: ChatModel
    let source: String
    let caption: String
    let kind: String
    @State private var preview: URL?
    @State private var file: URL?
    @State private var player: AVPlayer?
    @State private var image: UIImage?
    @State private var progress: Double?
    @State private var failure: String?
    @State private var attempt = 0
    @State private var stopped = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let image {
                Button { preview = file } label: {
                    Image(uiImage: image).resizable().scaledToFit()
                        .frame(maxWidth: .infinity, maxHeight: 420)
                        .clipShape(RoundedRectangle(cornerRadius: 22))
                        .overlay(alignment: .bottomTrailing) {
                            Image(systemName: "arrow.up.left.and.arrow.down.right").padding(10)
                                .background(.regularMaterial, in: Circle()).padding(10)
                        }
                }.buttonStyle(.plain).accessibilityLabel("Enlarge image")
            } else if let player {
                VideoPlayer(player: player)
                    .frame(height: kind == "audio" ? 114 : 224)
                    .clipShape(RoundedRectangle(cornerRadius: 20))
                    .onDisappear { player.pause() }
                    .onReceive(player.publisher(for: \.status)) { status in
                        if status == .failed { failure = "This format cannot play on this iPhone." }
                    }
            } else if let progress {
                HStack {
                    ProgressView(value: progress)
                    Button("Cancel") { stopped = true }
                }.frame(minHeight: 52)
            } else {
                Button(failure == nil ? (kind == "image" ? "Load image" : "Load " + kind) : "Try again",
                       systemImage: kind == "audio" ? "waveform" : kind == "image" ? "photo" : "play.circle.fill") {
                    stopped = false
                    attempt += 1
                }.controlSize(.large).buttonStyle(.bordered).buttonBorderShape(.capsule)
            }
            if let failure { Text(failure).font(.footnote).foregroundStyle(.secondary) }
            HStack {
                if !caption.isEmpty { Text(caption).font(.subheadline).textSelection(.enabled) }
                Spacer()
                if let file { ShareLink(item: file).labelStyle(.iconOnly).frame(width: 44,height: 44) }
            }
        }
        .quickLookPreview($preview)
        .task(id: "\(source)-\(attempt)-\(model.online)-\(stopped)") {
            guard !stopped, file == nil, player == nil else { return }
            if let cached = model.shownMediaFiles.file(for: source) {
                if kind == "image", let bitmap = UIImage(contentsOfFile: cached.path) {
                    image = bitmap
                    file = cached
                    return
                } else if kind != "image" {
                    file = cached
                    player = AVPlayer(url: cached)
                    return
                }
            }
            if let url = URL(string: source), url.scheme == "https", url.host != nil, kind != "image" {
                player = AVPlayer(url: url)
                return
            }
            guard model.online else { failure = "Reconnect to load this file."; return }
            if kind == "image" || attempt > 0 { await load() }
        }
    }

    private func load() async {
        guard let address = URL(string: source), address.scheme == "agent-media", address.host == "f",
              address.path.range(of: "^/[0-9a-f]{32}$", options: .regularExpression) != nil else {
            failure = "This media link is invalid."
            return
        }
        let token = String(address.path.dropFirst())
        failure = nil
        progress = 0
        defer { progress = nil }
        var temporary: URL?
        do {
            var offset = 0
            var total = 0
            var handle: FileHandle?
            defer { try? handle?.close() }
            repeat {
                try Task.checkCancellation()
                let length = 1048576
                let ask: [String: Any] = ["chat": "main", "token": token, "offset": offset, "length": length]
                guard let answer = try await model.request("media.fetch", [ask]) as? [String: Any],
                      answer["chat"] as? String == "main", answer["token"] as? String == token,
                      answer["offset"] as? Int == offset, let size = answer["size"] as? Int,
                      size > 0, size <= 1073741824, total == 0 || total == size,
                      let blob = answer["bytes"] as? [String: String], let encoded = blob["$b64"],
                      let bytes = Data(base64Encoded: encoded), !bytes.isEmpty, bytes.count <= length,
                      offset + bytes.count <= size, bytes.count == (answer["length"] as? Int) else { throw WireError.invalidResponse }
                try Task.checkCancellation()
                if offset == 0 {
                    guard let mime = answer["mime"] as? String, let type = UTType(mimeType: mime),
                          type.conforms(to: kind == "image" ? .image : .audiovisualContent),
                          let ext = type.preferredFilenameExtension else { throw WireError.rejected("Unsupported media format.") }
                    let url = URL.cachesDirectory.appendingPathComponent(UUID().uuidString).appendingPathExtension(ext)
                    temporary = url
                    try Data().write(to: url, options: .completeFileProtection)
                    handle = try FileHandle(forWritingTo: url)
                    total = size
                }
                try handle?.write(contentsOf: bytes)
                offset += bytes.count
                progress = Double(offset) / Double(total)
            } while offset < total
            try handle?.close()
            handle = nil
            guard let url = temporary else { throw WireError.invalidResponse }
            if kind == "image" {
                guard let bitmap = UIImage(contentsOfFile: url.path) else { throw WireError.rejected("This image cannot be opened.") }
                image = bitmap
            } else {
                guard try await AVURLAsset(url: url).load(.isPlayable) else { throw WireError.rejected("This format cannot play on this iPhone.") }
                player = AVPlayer(url: url)
            }
            file = url
            model.shownMediaFiles.remember(url, for: source)
        } catch {
            if !Task.isCancelled {
                let reason = error.localizedDescription
                failure = reason.contains("not a file an agent has shown")
                    ? "This file is unavailable on " + (model.link?.displayName ?? "this node") + ". Tap the chat title to connect to the server that showed it."
                    : reason
            }
            if let temporary { try? FileManager.default.removeItem(at: temporary) }
        }
    }
}
