import AgentProtocol
import AVFoundation
import SwiftUI
import UniformTypeIdentifiers
import LocalAuthentication

@MainActor
final class AudioLibrary: NSObject, ObservableObject, AVAudioPlayerDelegate {
    @Published var playing: URL?
    @Published var clips: [URL] = []
    private var player: AVAudioPlayer?
    static var directory: URL { URL.applicationSupportDirectory.appending(path: "Recordings", directoryHint: .isDirectory) }
    static func newClip() throws -> URL {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        return directory.appending(path: UUID().uuidString + ".m4a")
    }
    func reload() {
        let urls = (try? FileManager.default.contentsOfDirectory(at: Self.directory, includingPropertiesForKeys: [.creationDateKey])) ?? []
        clips = urls.filter { ["m4a", "caf"].contains($0.pathExtension) }.sorted { date($0) > date($1) }
    }
    func date(_ url: URL) -> Date {
        (try? url.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? .distantPast
    }
    func stop() {
        guard player != nil else { return }
        player?.stop()
        player = nil
        playing = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
    func play(_ url: URL, bytes: Data? = nil) throws {
        if playing == url { stop(); return }
        stop()
        let next: AVAudioPlayer
        if let bytes { next = try AVAudioPlayer(data: bytes) } else { next = try AVAudioPlayer(contentsOf: url) }
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playback, mode: .spokenAudio)
        try session.setActive(true)
        next.delegate = self
        player = next
        guard next.play() else { stop(); throw WireError.invalidResponse }
        playing = url
    }
    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        Task { @MainActor in if self.player === player { self.stop() } }
    }
}

struct Question: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(row.text).font(.headline)
            if let answer = row.metadata["answer"] as? String, !answer.isEmpty {
                Label(answer, systemImage: "checkmark.circle")
            } else {
                ForEach(row.metadata["options"] as? [String] ?? [], id: \.self) { option in
                    Button(option) { Task { await model.answer(row, option) } }
                        .buttonStyle(.bordered).controlSize(.large).disabled(!model.online || model.busy)
                }
            }
        }
    }
}

struct PlayClip: View {
    @ObservedObject var audio: AudioLibrary
    let url: URL
    let failure: (String) -> Void
    var body: some View {
        Button(audio.playing == url ? "Stop" : "Play", systemImage: audio.playing == url ? "stop.fill" : "play.fill") {
            do { try audio.play(url) } catch { failure(error.localizedDescription) }
        }.frame(minHeight: 44)
    }
}

struct LibraryView: View {
    @ObservedObject var model: ChatModel
    @ObservedObject var audio: AudioLibrary
    @Environment(\.dismiss) var dismiss
    @State private var shared: [URL] = []
    @State private var problem: String?
    var body: some View {
        NavigationStack {
            List {
                if let problem { Text(problem).foregroundStyle(.red) }
                if !shared.isEmpty {
                    Section("Shared with Agent") {
                        ForEach(shared, id: \.self) { url in
                            Button(url.lastPathComponent, systemImage: "paperclip") { model.file = url; dismiss() }
                        }
                    }
                }
                Section("On this iPhone") {
                    if audio.clips.isEmpty { Text("Voice notes you record will appear here.").foregroundStyle(.secondary) }
                    ForEach(audio.clips, id: \.self) { clip in
                        VStack(alignment: .leading) {
                            Text(audio.date(clip).formatted()).font(.headline)
                            if clip.pathExtension == "caf" {
                                Text(clip.lastPathComponent.hasPrefix("Mic-") ? "Call · Microphone" : "Call · Agent").font(.caption)
                            }
                            HStack {
                                PlayClip(audio: audio, url: clip) { problem = $0 }
                                Spacer()
                                ShareLink(item: clip)
                            }.buttonStyle(.borderless)
                        }
                    }
                }
                if !model.received.isEmpty {
                    Section("Received files") {
                        ForEach(model.received, id: \.self) { url in ShareLink(item: url) { Label(url.lastPathComponent, systemImage: "doc") } }
                    }
                }
                Section("Connection") {
                    NavigationLink("Linked devices") { NodeList(model: model, method: "devices.list").navigationTitle("Devices") }
                    NavigationLink("Profiles") { NodeList(model: model, method: "profiles.list").navigationTitle("Profiles") }
                    NavigationLink("Insert a Vault reference") { VaultPicker(model: model) }
                    Text(model.link?.name ?? "Offline")
                    Button("Enable notifications", systemImage: "bell") {
                        Task { do { try await Alerts.enable() } catch { problem = error.localizedDescription } }
                    }
                }
            }
            .navigationTitle("Library")
            .toolbar { Button("Done") { dismiss() } }
            .onAppear {
                audio.reload()
                let fm = FileManager.default
                if let root = SharedInbox.directory {
                    shared = ((try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? [])
                        .flatMap { (try? fm.contentsOfDirectory(at: $0, includingPropertiesForKeys: nil)) ?? [] }
                }
            }
        }
    }
}
