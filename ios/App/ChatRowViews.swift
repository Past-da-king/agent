import AgentProtocol
import SwiftUI

/// The transparent activity log: what the agent did, folded to one line, tap for every step.
struct ActivityFold: View {
    let rows: [ChatRow]
    let palette: Palette
    @EnvironmentObject private var model: ChatModel
    private var open: Bool { rows.first.map { model.openActivityRows.contains($0.id) } ?? false }

    private func tool(_ row: ChatRow) -> String { row.metadata["tool"] as? String ?? "" }

    var body: some View {
        if let last = rows.last {
            VStack(alignment: .leading, spacing: 8) {
                Button {
                    withAnimation(.snappy(duration: 0.2)) {
                        guard let id = rows.first?.id else { return }
                        if open { model.openActivityRows.remove(id) } else { model.openActivityRows.insert(id) }
                    }
                } label: {
                    HStack(spacing: 10) {
                        Image(systemName: ChatExtras.stepSymbol(tool(last))).font(.system(size: 13, weight: .medium))
                            .frame(width: 28, height: 28)
                            .foregroundStyle(palette.accent)
                            .background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                        Text(ChatExtras.stepLabel(last.text)).font(.subheadline).foregroundStyle(palette.muted).lineLimit(open ? 3 : 1)
                        Spacer(minLength: 6)
                        if rows.count > 1 {
                            Text("\(rows.count) steps").font(.caption.weight(.semibold)).foregroundStyle(palette.accent)
                            Image(systemName: open ? "chevron.up" : "chevron.down").font(.caption2.bold()).foregroundStyle(palette.muted)
                        }
                    }
                    .frame(minHeight: 36).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("activity-fold")
                .accessibilityLabel(rows.count > 1 ? "\(rows.count) steps, \(ChatExtras.stepLabel(last.text))" : ChatExtras.stepLabel(last.text))
                .accessibilityHint(open ? "Hides the steps" : "Shows every step")
                if open {
                    VStack(alignment: .leading, spacing: 8) {
                        ForEach(rows) { step in
                            HStack(alignment: .firstTextBaseline, spacing: 8) {
                                Image(systemName: ChatExtras.stepSymbol(tool(step))).font(.caption2).foregroundStyle(palette.muted).frame(width: 14)
                                let by = step.metadata["by"] as? String ?? ""
                                Text((by.isEmpty || by == "main" ? "" : by + ": ") + step.text)
                                    .font(.footnote).foregroundStyle(palette.muted).lineLimit(4)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                    }
                    .padding(.leading, 38)
                    .transition(.opacity)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// A long answer kept out of the chat: what it is, the takeaway and one way in.
struct ReportCardView: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    let palette: Palette
    @State private var open = false

    private var title: String {
        let t = row.metadata["title"] as? String ?? ""
        return t.isEmpty ? "Report" : t
    }
    private var minutes: Int { ChatExtras.readMinutes(words: (row.metadata["words"] as? NSNumber)?.intValue ?? 0) }

    var body: some View {
        Button { open = true } label: {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 14) {
                    Image(systemName: "doc.text.fill").font(.title3).foregroundStyle(palette.accent)
                        .frame(width: 48, height: 48).background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    VStack(alignment: .leading, spacing: 2) {
                        Text("REPORT · \(minutes) MIN READ").font(.caption2.weight(.bold)).foregroundStyle(palette.accent)
                        Text(title).font(.headline).foregroundStyle(palette.ink).lineLimit(2).multilineTextAlignment(.leading)
                    }
                    Spacer(minLength: 0)
                }
                if !row.text.isEmpty {
                    Text(row.text).font(.subheadline).foregroundStyle(palette.muted).lineLimit(3).multilineTextAlignment(.leading)
                }
                HStack { Text("Read the report").font(.subheadline.weight(.semibold)); Spacer(); Image(systemName: "arrow.right") }
                    .padding(.horizontal, 16).frame(minHeight: 46)
                    .foregroundStyle(palette.onAccent).background(palette.accent, in: Capsule())
            }
            .padding(16)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).strokeBorder(palette.line.opacity(0.45), lineWidth: 0.6))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("report-card")
        .sheet(isPresented: $open) { ReportSheet(model: model, row: row, title: title, palette: palette) }
    }
}

struct ReportSheet: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    let title: String
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var text: String?
    @State private var failure: String?
    @State private var attempt = 0

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if let text {
                        MessageContent(message: text, palette: palette) { message in Task { await model.send(message) } }
                    } else if let failure {
                        Text(failure).foregroundStyle(palette.danger)
                        Button("Try again") { self.failure = nil; attempt += 1 }
                            .tint(palette.accent)
                    } else {
                        ProgressView().frame(maxWidth: .infinity).padding(.top, 40)
                    }
                }
                .padding(20).frame(maxWidth: 680, alignment: .leading).frame(maxWidth: .infinity)
            }
            .background(palette.canvas.ignoresSafeArea())
            .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
        .presentationDragIndicator(.visible)
        .task(id: attempt) {
            let metadata = row.metadata
            // Node reports travel with the row and remain readable offline.
            if let body = metadata["markdown"] as? String,
               !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                text = body
                return
            }
            guard let path = metadata["path"] as? String, !path.isEmpty else {
                failure = "This report has no readable content."
                return
            }
            do {
                let body = try await model.readText(path)
                try Task.checkCancellation()
                guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                    failure = "This report is empty."
                    return
                }
                text = body
            } catch {
                guard !Task.isCancelled else { return }
                failure = model.online ? "Couldn’t load the report file." : "Reconnect to load this report."
            }
        }
    }
}

/// A call held through the computer: one tidy line, tap for the words.
struct CallLogRowView: View {
    let row: ChatRow
    let agentName: String
    let palette: Palette
    @EnvironmentObject private var model: ChatModel
    private var open: Bool { model.openCallRows.contains(row.id) }

    private var lines: [(who: String, text: String)] {
        (row.metadata["lines"] as? [[String: Any]] ?? []).compactMap { (line: [String: Any]) -> (who: String, text: String)? in
            let text = (line["text"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return text.isEmpty ? nil : (who: line["who"] as? String ?? "", text: text)
        }
    }

    var body: some View {
        let lines = self.lines
        let duration = (row.metadata["durationMs"] as? NSNumber)?.doubleValue ?? 0
        let last = lines.last?.text ?? row.text.trimmingCharacters(in: .whitespacesAndNewlines)
        Button { if !lines.isEmpty { withAnimation(.snappy(duration: 0.2)) { if open { model.openCallRows.remove(row.id) } else { model.openCallRows.insert(row.id) } } } } label: {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 10) {
                    Image(systemName: "phone.fill").font(.system(size: 13))
                        .frame(width: 28, height: 28).foregroundStyle(palette.accent)
                        .background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                    VStack(alignment: .leading, spacing: 1) {
                        Text(ChatExtras.callTitle(durationMs: duration, lines: lines.count)).font(.subheadline.weight(.semibold)).foregroundStyle(palette.ink)
                        if !open && !last.isEmpty { Text(last).font(.caption).foregroundStyle(palette.muted).lineLimit(1) }
                    }
                    Spacer()
                    if !lines.isEmpty { Image(systemName: open ? "chevron.up" : "chevron.down").font(.caption2.bold()).foregroundStyle(palette.muted) }
                }
                if open {
                    ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                        let me = ["you", "in", "user"].contains(line.who)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(me ? "You" : agentName).font(.caption.weight(.semibold)).foregroundStyle(me ? palette.muted : palette.accent)
                            Text(line.text).font(.subheadline).foregroundStyle(palette.ink)
                        }
                    }
                }
            }
            .padding(.horizontal, 14).padding(.vertical, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.quiet, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("call-log-row")
    }
}

/// A system line: centred, small, red when it is an error.
struct NoticeLine: View {
    let row: ChatRow
    let palette: Palette
    var body: some View {
        let failed = row.metadata["error"] as? Bool == true
        HStack(spacing: 6) {
            if failed { Image(systemName: "exclamationmark.circle").font(.caption) }
            Text(row.text).font(.caption)
        }
        .foregroundStyle(failed ? palette.danger : palette.muted)
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 2)
    }
}
