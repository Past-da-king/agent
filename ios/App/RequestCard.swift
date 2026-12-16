import AgentProtocol
import SwiftUI

struct RequestCard: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @State private var review = false
    @State private var reply = ""
    @State private var submitted = false
    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }
    private var approval: Bool { row.kind == "approval" }
    private var prompt: String { row.metadata["summary"] as? String ?? row.text }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label(approval ? "Approval" : "Question", systemImage: approval ? "checkmark.shield.fill" : "questionmark.bubble.fill")
                .font(.subheadline.bold()).foregroundStyle(approval ? palette.colorForReview : palette.accent)
            if let by = row.metadata["by"] as? String, !by.isEmpty { Text(by).font(.caption.bold()) }
            if let why = row.metadata["why"] as? String, !why.isEmpty { Text(why).foregroundStyle(.secondary) }
            Text(prompt).font(.headline).textSelection(.enabled)
            if row.closed {
                Text(row.metadata["closedWhy"] as? String ?? "Request closed").foregroundStyle(.secondary)
            } else if row.isPendingApproval {
                Button("Review request") { model.error = nil; review = true }.buttonStyle(FilledButton(palette: palette))
            } else if row.isPendingQuestion {
                answers
            } else {
                let decision = row.metadata["decision"] as? String
                let result = approval ? (decision == "approve" ? "Approved" : "Declined") : (row.metadata["answer"] as? String ?? "")
                Text(result).font(.subheadline.bold()).foregroundStyle(.secondary)
            }
        }
        .padding(18).frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 24))
        .sheet(isPresented: $review) {
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        Label("Review approval", systemImage: "checkmark.shield").font(.title2.bold())
                        Text(prompt).font(.headline)
                        if let details = row.metadata["details"] as? String { Text(details).textSelection(.enabled) }
                        if let error = model.error { Text(error).foregroundStyle(palette.danger) }
                        if row.isPendingApproval {
                            Button("Approve") { decide(true) }.buttonStyle(FilledButton(palette: palette))
                            Button("Decline", role: .destructive) { decide(false) }.frame(maxWidth: .infinity, minHeight: 44)
                        } else { Text("This request is closed.") }
                    }.disabled(!model.online || model.busy).padding(24)
                }.toolbar { Button("Cancel") { review = false } }
            }.presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
        }
    }

    private var answers: some View {
        VStack(spacing: 8) {
            ForEach(row.metadata["options"] as? [String] ?? [], id: \.self) { option in
                Button { answer(option) } label: {
                    Text(option).font(.body.weight(.medium)).frame(maxWidth: .infinity, minHeight: 44)
                        .background(palette.accentSurface, in: Capsule())
                }.buttonStyle(.plain).foregroundStyle(palette.colors.color(palette.dark, 3))
            }
            HStack {
                TextField("Your answer", text: $reply, axis: .vertical).lineLimit(1...4).textFieldStyle(.roundedBorder)
                Button("Answer", systemImage: "arrow.up.circle.fill") { answer(reply) }
                    .labelStyle(.iconOnly).font(.title2).frame(width: 44, height: 44).buttonStyle(.borderless)
                    .disabled(reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || reply.utf16.count > 4000)
            }
            if submitted, let error = model.error { Text(error).font(.footnote).foregroundStyle(palette.danger) }
        }.disabled(model.busy || !model.online)
    }

    private func answer(_ text: String) {
        submitted = true
        Task { await model.answer(row, text) }
    }
    private func decide(_ approve: Bool) {
        Task { if await model.decide(row, approve: approve) { review = false } }
    }
}
