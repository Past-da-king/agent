import AgentProtocol
import AVFoundation
import SwiftUI

private struct Waveform {
    let duration: Double
    let peaks: [CGFloat]

    init(duration: Double) {
        self.duration = duration
        peaks = (0..<48).map { CGFloat(0.35 + 0.3 * abs(sin(Double($0) * 0.7))) }
    }

    init(_ url: URL) throws {
        let file = try AVAudioFile(forReading: url)
        let length = Int(file.length)
        guard length > 0, let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 8192) else {
            throw WireError.invalidResponse
        }
        duration = Double(length) / file.processingFormat.sampleRate
        var bins = Array(repeating: Float.zero, count: 48)
        var at = 0
        while at < length {
            try Task.checkCancellation()
            try file.read(into: buffer)
            guard let samples = buffer.floatChannelData, buffer.frameLength > 0 else { break }
            for i in 0..<Int(buffer.frameLength) {
                let bin = min(47, (at + i) * 48 / length)
                bins[bin] = max(bins[bin], abs(samples[0][i]))
            }
            at += Int(buffer.frameLength)
        }
        let maxPeak = max(0.001, bins.max() ?? 0)
        peaks = bins.map { CGFloat($0 / maxPeak).squareRoot() }
    }
}

struct VoiceBubble: View {
    @ObservedObject var model: ChatModel
    @ObservedObject var audio: AudioLibrary
    let row: ChatRow
    let palette: Palette
    @EnvironmentObject private var call: LiveCall
    @State private var url: URL?
    @State private var wave: Waveform?
    @State private var position = 0.0
    @State private var failure: String?
    @State private var attempt = 0
    private var expanded: Bool { model.openTranscriptRows.contains(row.id) }
    @State private var demonstration = false

    /// Only the person's own notes sit on the right; Hina's voice_note rows are always incoming.
    private var sent: Bool {
        if row.kind == "user" { return true }
        let who = (row.metadata["role"] as? String ?? row.metadata["from"] as? String ?? row.metadata["sender"] as? String ?? "").lowercased()
        return row.kind == "voice_note" && ["user", "me", "self"].contains(who)
    }
    private var ink: Color { sent ? palette.onAccent : palette.accent }
    private var current: Bool { url != nil && audio.playing == url }
    private var playing: Bool { demonstration || (current && !audio.paused) }
    private var isLiveStreaming: Bool { row.metadata["streaming"] as? Bool == true }
    private var dictationState: [String: Any]? { row.metadata["dictation"] as? [String: Any] }
    private var isTranscribing: Bool { dictationState?["pending"] as? Bool == true }
    private var errorText: Bool { ChatExtras.isTranscriptionError(row.text) }
    private var local: String { model.localTranscripts[row.id] ?? "" }
    private var transcriptFailed: Bool { (dictationState?["failed"] as? Bool == true || errorText) && local.isEmpty }
    private var shownText: String { errorText ? local : row.text }
    private var hasTranscript: Bool {
        !isTranscribing && !shownText.isEmpty && shownText != "Listen to this voice note." && shownText != "…"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let wave, let url {
                HStack(spacing: 8) {
                    Button {
                        demonstration = false
                        do { try audio.toggle(url, from: position) }
                        catch { model.error = error.localizedDescription }
                    } label: {
                        Image(systemName: playing ? "pause.fill" : "play.fill")
                            .frame(width: 40, height: 40)
                            .background(ink.opacity(0.14), in: Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(playing ? "Pause voice note" : "Play voice note")
                    .disabled(model.recording || call.active)

                    waveform(wave)
                        .disabled(model.recording || call.active)

                    Text(timeLabel(for: wave))
                        .monospacedDigit()
                        .font(.footnote.weight(.medium))
                        .lineLimit(1)
                        .fixedSize()

                    if hasTranscript {
                        Button {
                            withAnimation(.snappy(duration: 0.2)) { if expanded { model.openTranscriptRows.remove(row.id) } else { model.openTranscriptRows.insert(row.id) } }
                        } label: {
                            Image(systemName: expanded ? "text.bubble.fill" : "text.bubble")
                                .font(.subheadline.weight(.medium))
                                .frame(width: 32, height: 32)
                                .background(expanded ? ink.opacity(0.18) : Color.clear, in: Circle())
                                .contentShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(expanded ? "Hide transcript" : "Transcript")
                    }
                }
                .task(id: playing) {
                    while playing && !Task.isCancelled && !demonstration {
                        position = audio.position
                        try? await Task.sleep(for: .milliseconds(90))
                    }
                }
                .onChange(of: audio.playing) { old, next in
                    if old == url && next != url { position = 0 }
                }
            } else if let failure {
                HStack(spacing: 8) {
                    Button { attempt += 1 } label: { Label(failure + " Retry", systemImage: "arrow.clockwise") }
                        .buttonStyle(.plain).frame(minHeight: 40)
                    Spacer(minLength: 4)
                    if hasTranscript {
                        Button {
                            withAnimation(.snappy(duration: 0.2)) {
                                if expanded { model.openTranscriptRows.remove(row.id) } else { model.openTranscriptRows.insert(row.id) }
                            }
                        } label: {
                            Image(systemName: expanded ? "text.bubble.fill" : "text.bubble")
                                .font(.subheadline.weight(.medium))
                                .frame(width: 32, height: 32)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(expanded ? "Hide transcript" : "Transcript")
                    }
                }
            } else {
                HStack(spacing: 8) {
                    ProgressView().tint(ink)
                    Text(isLiveStreaming ? "Preparing voice note…" : "Loading voice note…").font(.footnote)
                }.frame(minHeight: 40)
            }

            if isTranscribing {
                Text("Transcribing…").font(.caption).opacity(0.85)
            } else {
                if transcriptFailed {
                    Button { Task { await model.retryTranscription(row) } } label: {
                        Label(model.retryingTranscripts.contains(row.id) ? "Transcribing…" : "Couldn't transcribe, tap to retry", systemImage: "arrow.clockwise")
                            .font(.caption.weight(.semibold)).frame(minHeight: 32)
                    }
                    .buttonStyle(.plain).disabled(model.retryingTranscripts.contains(row.id))
                    .accessibilityIdentifier("retry-transcription")
                }
                if (expanded || !local.isEmpty) && hasTranscript {
                    Text(shownText)
                        .font(.subheadline)
                        .textSelection(.enabled)
                        .foregroundStyle(sent ? palette.onAccent : palette.ink)
                        .padding(.top, 2)
                }
            }
        }
        .foregroundStyle(ink)
        .padding(.horizontal, 12).padding(.vertical, 9)
        .background(sent ? palette.accent : palette.surface,
                    in: UnevenRoundedRectangle(topLeadingRadius: 23, bottomLeadingRadius: sent ? 23 : 7,
                                               bottomTrailingRadius: sent ? 7 : 23, topTrailingRadius: 23))
        .frame(maxWidth: 350)
        .frame(maxWidth: .infinity, alignment: sent ? .trailing : .leading)
        .environment(\.layoutDirection, .leftToRight)
        .task(id: LoadKey(source: row.voiceSource, meta: row.meta, online: model.online, attempt: attempt)) {
            failure = nil
            guard let source = row.voiceSource else {
                if !isLiveStreaming { failure = "Audio unavailable." }
                return
            }
            if isLiveStreaming { return }
            do {
                var file = try await model.noteURL(source)
                let shape: Waveform
                do { shape = try await Task.detached { [file] in try Waveform(file) }.value }
                catch {
                    // A truncated or oddly headed file: drop the cache once, refetch, and fall back to a plain bar.
                    try? FileManager.default.removeItem(at: file)
                    file = try await model.noteURL(source)
                    let length = (try? AVAudioPlayer(contentsOf: file).duration) ?? 0
                    guard length > 0 else { throw WireError.invalidResponse }
                    shape = Waveform(duration: length)
                }
                try Task.checkCancellation()
                url = file
                wave = shape
                #if DEBUG
                if model.fixture && row.id == "voice-playing" {
                    position = 7
                    demonstration = true
                }
                #endif
            } catch {
                if !Task.isCancelled { failure = "Cannot load audio." }
            }
        }
    }

    private struct LoadKey: Equatable {
        let source: VoiceSource?
        let meta: String?
        let online: Bool
        let attempt: Int
    }

    private func time(_ seconds: Double) -> String {
        let total = max(0, Int(seconds))
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    private func timeLabel(for wave: Waveform) -> String {
        let totalSeconds = wave.duration > 0 ? max(1, Int(wave.duration.rounded())) : 0
        let totalText = String(format: "%d:%02d", totalSeconds / 60, totalSeconds % 60)
        if playing || position > 0 {
            let elapsed = min(totalSeconds, max(0, Int(position.rounded(.down))))
            let elapsedText = String(format: "%d:%02d", elapsed / 60, elapsed % 60)
            return "\(elapsedText) / \(totalText)"
        }
        return totalText
    }

    private func seek(_ seconds: Double, in wave: Waveform) {
        position = min(max(0, seconds), max(0, wave.duration - 0.01))
        if current { audio.seek(position) }
    }

    private func waveform(_ wave: Waveform) -> some View {
        GeometryReader { proxy in
            Canvas { context, size in
                let pitch = size.width / CGFloat(wave.peaks.count)
                for (i, peak) in wave.peaks.enumerated() {
                    let height = max(3, peak * 33)
                    let rect = CGRect(x: pitch * CGFloat(i), y: (size.height - height) / 2, width: max(1, pitch * 0.62), height: height)
                    let elapsed = Double(i) / Double(wave.peaks.count) < position / wave.duration
                    context.fill(Path(roundedRect: rect, cornerRadius: 2), with: .color(ink.opacity(elapsed ? 1 : 0.42)))
                }
            }.contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0).onChanged {
                    seek(Double($0.location.x / max(1, proxy.size.width)) * wave.duration, in: wave)
                })
        }.frame(height: 40)
            .accessibilityElement().accessibilityLabel("Playback position")
            .accessibilityValue(time(position) + " of " + time(wave.duration))
            .accessibilityAdjustableAction { direction in seek(position + (direction == .increment ? 5 : -5), in: wave) }
    }
}

#if DEBUG
// Local synthetic PCM for Simulator snapshots. Freeze playback at seven seconds for reproducible progress.
enum VoicePreview {
    static func audio(_ source: VoiceSource) throws -> URL {
        let duration = source == .note("reply.wav") ? 12 : 19
        let url = FileManager.default.temporaryDirectory.appending(path: "fixture-\(duration).wav")
        if FileManager.default.fileExists(atPath: url.path) { return url }
        let format = AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1)!
        let file = try AVAudioFile(forWriting: url, settings: format.settings)
        let frames = AVAudioFrameCount(duration * 16_000)
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames)!
        buffer.frameLength = frames
        let samples = buffer.floatChannelData![0]
        for i in 0..<Int(frames) {
            let t = Double(i) / 16000
            let envelope = abs(sin(t * 1.7) * cos(t * 0.78))
            samples[i] = Float(0.12 * envelope * sin(t * 1382))
        }
        try file.write(from: buffer)
        return url
    }
}
#endif
