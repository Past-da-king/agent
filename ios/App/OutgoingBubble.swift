import AgentProtocol
import SwiftUI

struct UploadProgressRing: View {
    let progress: Double
    let tint: Color
    var size: CGFloat = 28
    var lineWidth: CGFloat = 3

    private var clamped: Double { min(max(progress, 0.06), 1.0) }

    var body: some View {
        ZStack {
            Circle()
                .stroke(tint.opacity(0.25), lineWidth: lineWidth)
            Circle()
                .trim(from: 0, to: clamped)
                .stroke(tint, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .animation(.easeInOut(duration: 0.22), value: clamped)
        }
        .frame(width: size, height: size)
        .accessibilityLabel("Uploading \(Int(clamped * 100)) percent")
    }
}

struct OutgoingBubbleView: View {
    let item: OutgoingMessage
    let palette: Palette
    let onRetry: () -> Void
    let onDelete: () -> Void
    var model: ChatModel?
    var onSendTo: (SendSource) -> Void = { _ in }

    private var isFailed: Bool { item.state.isFailed }
    private var progress: Double { item.state.progress }

    var body: some View {
        VStack(alignment: .trailing, spacing: 6) {
            ForEach(item.attachments) { attachment in
                attachmentView(attachment)
            }

            if item.isVoiceNote {
                voiceBubble
            } else if !item.text.isEmpty || item.attachments.isEmpty {
                textBubble
            }

            if case .failed(let reason) = item.state, reason == "Offline" {
                HStack(spacing: 5) {
                    Image(systemName: "clock.arrow.circlepath")
                    Text("Waiting for connection. Sends on its own.")
                    Button("Send now", action: onRetry).fontWeight(.semibold)
                }
                .font(.caption).foregroundStyle(palette.muted).padding(.horizontal, 4).frame(minHeight: 28)
                .accessibilityIdentifier("queued-outgoing-\(item.id)")
            } else if case .failed(let reason) = item.state {
                Button(action: onRetry) {
                    HStack(spacing: 5) {
                        Image(systemName: "exclamationmark.circle.fill")
                        Text("Tap to retry")
                            .fontWeight(.semibold)
                        if !reason.isEmpty {
                            Text("· \(reason)")
                                .lineLimit(1)
                                .truncationMode(.tail)
                        }
                    }
                    .font(.caption)
                    .foregroundStyle(palette.danger)
                    .padding(.horizontal, 4)
                    .frame(minHeight: 28)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("retry-outgoing-\(item.id)")
                .accessibilityLabel("Tap to retry")
            }
            if let model, item.copyOf == nil {
                SendToFooter(model: model, source: SendSource(kind: .waiting(item), chat: item.chat), palette: palette, newest: false, choose: onSendTo)
            }
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
        .contentShape(Rectangle())
        .onTapGesture {
            if isFailed { onRetry() }
        }
        .contextMenu {
            if isFailed {
                Button("Retry send", systemImage: "arrow.clockwise", action: onRetry)
            }
            if !item.text.isEmpty {
                Button("Copy", systemImage: "doc.on.doc") { UIPasteboard.general.string = item.text }
            }
            if let model {
                SendToMenuItems(model: model, source: SendSource(kind: .waiting(item), chat: item.chat), choose: onSendTo)
            }
            Button("Remove", systemImage: "trash", role: .destructive, action: onDelete)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("outgoing-\(item.id)")
    }

    @ViewBuilder
    private func attachmentView(_ attachment: OutgoingAttachment) -> some View {
        if attachment.isImage, let thumb = AttachmentStore.thumbnail(attachment.localURL, maxPixel: 1024) {
            Image(uiImage: thumb)
                .resizable()
                .scaledToFit()
                .frame(maxWidth: 300, maxHeight: 340)
                .clipShape(RoundedRectangle(cornerRadius: 20))
                .overlay {
                    if !attachment.isUploaded || item.state.isSending || isFailed {
                        ZStack {
                            RoundedRectangle(cornerRadius: 20)
                                .fill(Color.black.opacity(isFailed ? 0.36 : 0.28))
                            if isFailed {
                                VStack(spacing: 6) {
                                    Image(systemName: "arrow.clockwise.circle.fill")
                                        .font(.title)
                                        .foregroundStyle(.white)
                                    Text("Tap to retry")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(.white)
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 10)
                                .background(.ultraThinMaterial, in: Capsule())
                            } else {
                                ZStack {
                                    Circle()
                                        .fill(Color.black.opacity(0.45))
                                        .frame(width: 48, height: 48)
                                    UploadProgressRing(progress: progress, tint: .white, size: 32, lineWidth: 3.5)
                                    Image(systemName: "arrow.up")
                                        .font(.caption.bold())
                                        .foregroundStyle(.white)
                                }
                            }
                        }
                    }
                }
                .accessibilityIdentifier("outgoing-attachment-\(attachment.name)")
        } else {
            HStack(spacing: 12) {
                Image(systemName: attachment.isImage ? "photo" : "doc.text.fill")
                    .font(.title2)
                    .foregroundStyle(palette.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text(attachment.name).font(.headline).lineLimit(2)
                    Text(ByteCountFormatter.string(fromByteCount: Int64(attachment.size), countStyle: .file))
                        .font(.caption)
                        .foregroundStyle(palette.muted)
                }
                if isFailed {
                    Image(systemName: "arrow.clockwise.circle.fill")
                        .font(.title3)
                        .foregroundStyle(palette.danger)
                } else {
                    UploadProgressRing(progress: progress, tint: palette.accent, size: 22, lineWidth: 2.5)
                }
            }
            .padding(14)
            .background(.quaternary, in: RoundedRectangle(cornerRadius: 18))
            .accessibilityIdentifier("outgoing-attachment-\(attachment.name)")
        }
    }

    private var voiceBubble: some View {
        let secs = max(1, Int((item.voiceDurationSeconds ?? 1).rounded()))
        let durationLabel = String(format: "%d:%02d", secs / 60, secs % 60)
        return HStack(spacing: 10) {
            ZStack {
                Circle()
                    .fill(palette.onAccent.opacity(0.16))
                    .frame(width: 40, height: 40)
                if isFailed {
                    Image(systemName: "arrow.clockwise")
                        .font(.subheadline.bold())
                } else {
                    UploadProgressRing(progress: progress, tint: palette.onAccent, size: 24, lineWidth: 2.5)
                }
            }
            HStack(spacing: 3) {
                ForEach(0..<18, id: \.self) { i in
                    let height = CGFloat(6 + ((i * 7 + 5) % 16))
                    RoundedRectangle(cornerRadius: 2)
                        .fill(palette.onAccent.opacity(0.6))
                        .frame(width: 3, height: height)
                }
            }
            .frame(height: 28)
            Text(durationLabel)
                .font(.footnote.weight(.medium).monospacedDigit())
        }
        .foregroundStyle(palette.onAccent)
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(palette.accent.opacity(isFailed ? 0.78 : 0.92), in: RoundedRectangle(cornerRadius: 23))
    }

    private var textBubble: some View {
        HStack(alignment: .bottom, spacing: 8) {
            Text(item.text.isEmpty ? "Sending…" : item.text)
                .textSelection(.enabled)
            if !isFailed {
                UploadProgressRing(progress: progress, tint: palette.onAccent, size: 14, lineWidth: 2)
                    .padding(.bottom, 2)
            }
        }
        .padding(.vertical, 11)
        .padding(.horizontal, 17)
        .foregroundStyle(palette.onAccent)
        .background(
            palette.accent.opacity(isFailed ? 0.78 : 0.92),
            in: UnevenRoundedRectangle(topLeadingRadius: 23, bottomLeadingRadius: 23, bottomTrailingRadius: 7, topTrailingRadius: 23)
        )
        .padding(.leading, 38)
    }
}
