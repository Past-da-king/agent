import AgentProtocol
import SwiftUI

// "Give to a helper" on screen: the long-press item, the chip under his newest message, the list of his helper models,
// the line under a given message, and the helper's own message with his reply to it. The rules are AgentProtocol/Give.swift.

extension SendSource {
    /// The row of this message on the computer. It has that name from the moment he sends it.
    var row: String {
        switch kind {
        case .row(let row): return row.id
        case .waiting(let item): return Give.source(waiting: item.id)
        }
    }

    var mayGive: Bool {
        switch kind {
        case .row(let row): return SendToChat.payload(row) != nil
        case .waiting(let item): return item.copyOf == nil
        }
    }

    /// The same message, for the list of helper models instead of the list of chats.
    var toGive: SendSource { SendSource(kind: kind, chat: chat, giving: true) }

    /// His tap: straight to his default, else the list. A default that cannot run after all opens the list too.
    @MainActor func give(_ model: ChatModel, to picked: GiveModel?, choose: @escaping (SendSource) -> Void) {
        guard let picked else { choose(toGive); return }
        if UserDefaults.standard.object(forKey: "feedback") as? Bool ?? true { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
        Task { if await model.give(row, to: picked) == .choose { choose(toGive) } }
    }
}

/// What a long press or the chip opened: the helper models, or his chats.
struct SendSheet: View {
    let model: ChatModel
    let source: SendSource
    let palette: Palette
    let choose: (SendSource) -> Void

    var body: some View {
        if source.giving { GiveSheet(model: model, source: source, palette: palette, choose: choose) }
        else { SendToChatSheet(model: model, source: source, palette: palette) }
    }
}

/// The first of the two long-press items. With a default it goes straight away, and the list is the item under it.
struct GiveMenuItems: View {
    let model: ChatModel
    let source: SendSource
    let choose: (SendSource) -> Void

    var body: some View {
        if let choices = model.giveList, source.mayGive {
            let direct = Give.direct(choices)
            Button { source.give(model, to: direct, choose: choose) } label: {
                Label("Give to a helper", systemImage: "bolt")
                if let direct { Text(direct.title) }
            }
            if direct != nil {
                Button("Change model", systemImage: "chevron.up.chevron.down") { choose(source.toGive) }
            }
        }
    }
}

/// Under one of his messages: the helpers it went to, and on his newest one the chip.
struct GiveFooter: View {
    @ObservedObject var model: ChatModel
    let source: SendSource
    let palette: Palette
    let newest: Bool
    let choose: (SendSource) -> Void
    @State private var opened: OpenedHelper?

    var body: some View {
        let mine = model.givings.filter { !$0.isReply && $0.source == source.row }
        let others = model.givenElsewhere(source.row).filter { other in !mine.contains { $0.id == other.id } }
        let list = newest && mine.isEmpty && others.isEmpty && source.mayGive ? model.giveList : nil
        if !mine.isEmpty || !others.isEmpty || list != nil { VStack(alignment: .trailing, spacing: 2) {
            ForEach(others, id: \.id) { other in
                GiveLine(words: "Given to \(other.model)", symbol: "checkmark", failed: false, palette: palette) { opened = OpenedHelper(id: other.id) }
            }
            ForEach(mine) { line($0) }
            if let list { chip(Give.direct(list)) }
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
        .sheet(item: $opened) { GivenSheet(model: model, helper: $0.id, palette: palette) } }
    }

    private func chip(_ direct: GiveModel?) -> some View {
        HStack(spacing: 0) {
            Button { source.give(model, to: direct, choose: choose) } label: {
                Label("Give to a helper" + (direct.map { " · " + $0.title } ?? ""), systemImage: "bolt")
                    .font(.footnote.weight(.medium))
                    .lineLimit(2)
                    .foregroundStyle(palette.muted)
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .overlay(Capsule().strokeBorder(palette.line, lineWidth: 1))
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("give-chip")
            if direct != nil {
                Button { choose(source.toGive) } label: {
                    Image(systemName: "chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(palette.muted)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Choose another model for this message")
                .accessibilityIdentifier("give-change")
            }
        }
    }

    private func line(_ one: Giving) -> some View {
        let (words, symbol): (String, String) = {
            switch one.state {
            case .done: return ("Given to \(one.name)", "checkmark")
            case .failed: return ("Not given to \(one.name). \(one.why) Tap to try again.", "exclamationmark.circle")
            case .choose: return ("\(one.name) cannot run now. Tap to pick another.", "exclamationmark.circle")
            case .waiting: return (model.online ? "Giving it to \(one.name)" : "Waiting to give it to \(one.name)", "clock")
            }
        }()
        return GiveLine(words: words, symbol: symbol, failed: one.state == .failed || one.state == .choose, palette: palette) {
            switch one.state {
            case .done: opened = OpenedHelper(id: one.id)
            case .choose: choose(source.toGive)
            default: model.retryGive(one.id)
            }
        }
    }
}

struct OpenedHelper: Identifiable { let id: String }

private struct GiveLine: View {
    let words: String
    let symbol: String
    let failed: Bool
    let palette: Palette
    let tap: () -> Void

    var body: some View {
        Button(action: tap) {
            HStack(spacing: 5) {
                Image(systemName: symbol)
                Text(words).multilineTextAlignment(.trailing)
            }
            .font(.footnote)
            .foregroundStyle(failed ? palette.danger : palette.muted)
            .padding(.horizontal, 6)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("give-line")
    }
}

/// Every helper model in his settings, the last one he used first. One tap sends; the button at the end keeps one as his default.
struct GiveSheet: View {
    @ObservedObject var model: ChatModel
    let source: SendSource
    let palette: Palette
    let choose: (SendSource) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var order: [String] = []
    @State private var problem: String?

    /// The list keeps the order it opened with: a row must not move under his thumb.
    private var models: [GiveModel] {
        let all = model.giveList?.models ?? []
        let kept = order.compactMap { id in all.first { $0.id == id } }
        return kept + all.filter { !order.contains($0.id) }
    }
    private var note: String? {
        if let problem { return problem }
        if let lost = model.giveList?.lost, !lost.isEmpty { return "Your default, \(lost), cannot run now. Pick another." }
        return model.online ? nil : "You are offline. It goes out when you reconnect."
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Give to a helper")
                    .font(.title3.bold()).foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Text(source.preview)
                    .font(.subheadline).foregroundStyle(palette.muted).lineLimit(2)
                    .padding(.leading, 12)
                    .overlay(alignment: .leading) { Capsule().fill(palette.accent).frame(width: 3) }
                if let note {
                    Label(note, systemImage: problem != nil || model.online ? "exclamationmark.circle" : "clock")
                        .font(.footnote).foregroundStyle(palette.muted)
                }
                LazyVStack(spacing: 8) { ForEach(models) { row($0) } }
                Text("A default sends with one tap, on all your devices.")
                    .font(.footnote).foregroundStyle(palette.muted)
            }
            .padding(.horizontal, 20).padding(.top, 24).padding(.bottom, 12)
            .frame(maxWidth: 640, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(palette.surface)
        .task {
            order = (model.giveList?.models ?? []).map(\.id)
            await model.refreshGive(chat: source.chat)
        }
    }

    private func row(_ one: GiveModel) -> some View {
        let chosen = model.giveList?.standard?.id == one.id
        let line = one.ready ? one.under : one.why
        return HStack(spacing: 8) {
            Button {
                dismiss()
                source.give(model, to: one, choose: choose)
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(one.title).font(.body.weight(.medium)).foregroundStyle(palette.ink)
                    if !line.isEmpty { Text(line).font(.subheadline).foregroundStyle(palette.muted) }
                }
                .multilineTextAlignment(.leading)
                .opacity(one.ready ? 1 : 0.6)
                .frame(maxWidth: .infinity, minHeight: 60, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(!one.ready)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("give-" + one.title)
            // A project's own model runs his message, but the computer keeps only a general one as the default.
            if one.general || chosen {
                Button {
                    Task { problem = await model.setGiveDefault(chosen ? nil : one) }
                } label: {
                    HStack(spacing: 5) {
                        if chosen { Image(systemName: "checkmark") }
                        Text(chosen ? "Default" : "Set default")
                    }
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(palette.accent)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background(chosen ? palette.accentSurface : .clear, in: Capsule())
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(!model.online || (!one.ready && !chosen))
                .accessibilityLabel(chosen ? "\(one.name) is the default. Clear it" : "Make \(one.name) the default")
                .accessibilityIdentifier("default-" + one.title)
            }
        }
        .padding(.leading, 16).padding(.trailing, 8).padding(.vertical, 4)
        .background(palette.quiet, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
    }
}

/// The helper's own view: its job, its steps and what it came to.
struct GivenSheet: View {
    @ObservedObject var model: ChatModel
    @EnvironmentObject private var data: WorkspaceData
    let helper: String
    let palette: Palette
    @State private var card: Fields?
    @State private var gone = false

    var body: some View {
        Group {
            if let raw = model.liveHelpers.first(where: { $0["id"] as? String == helper }) ?? card {
                HelperDetailSheet(member: HelperGroup.Member(id: helper, raw: raw, info: HelperInfo(raw, projects: model.liveProjects)),
                                  data: data, model: model, palette: palette)
            } else if gone {
                Text("This helper cannot be read right now.").foregroundStyle(palette.muted).padding(24)
            } else {
                ProgressView()
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .task(id: model.threadRevision) {
            let read = await model.helperCard(helper)
            if let read { card = read }
            gone = read == nil && card == nil
        }
    }
}

/// A helper's message to him, in the chat he started it from, with a reply that goes back to that same helper.
struct HelperAnswerRow: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    let palette: Palette
    @State private var opened: OpenedHelper?
    @State private var replying = false
    @State private var reply = ""

    var body: some View {
        if let answer = Give.answer(row) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 10) {
                    Image(systemName: "bolt.fill").font(.subheadline)
                        .foregroundStyle(answer.state == "failed" ? palette.danger : palette.accent)
                        .frame(width: 28, height: 28)
                        .background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                    VStack(alignment: .leading, spacing: 1) {
                        Text(answer.name).font(.subheadline.weight(.semibold)).foregroundStyle(palette.ink).lineLimit(2)
                        Text([said(answer.state), answer.model].filter { !$0.isEmpty }.joined(separator: " · "))
                            .font(.caption).foregroundStyle(palette.muted)
                    }
                }
                .accessibilityElement(children: .combine)
                MessageContent(message: row.text, palette: palette) { text in reply = text; replying = true }
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) { buttons(answer) }
                    VStack(alignment: .leading, spacing: 8) { buttons(answer) }
                }
                if replying {
                    HStack(alignment: .bottom, spacing: 8) {
                        TextField("Reply to \(answer.name)", text: $reply, axis: .vertical).lineLimit(1...6).textFieldStyle(.roundedBorder)
                            .accessibilityIdentifier("helper-reply-box")
                        Button {
                            model.replyToHelper(answer.id, name: answer.name, text: reply)
                            reply = ""
                            replying = false
                        } label: { Image(systemName: "arrow.up.circle.fill").font(.title2).frame(width: 44, height: 44) }
                            .disabled(reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                            .accessibilityLabel("Send to \(answer.name)")
                            .accessibilityIdentifier("helper-reply-send")
                    }
                }
                ForEach(model.givings.filter { $0.isReply && $0.source == answer.id && $0.state != .done }) { one in
                    let start = String(one.text.prefix(80))
                    GiveLine(words: one.state == .waiting ? "Waiting to send: \(start)" : "Not sent: \(start). Tap to try again.",
                             symbol: one.state == .waiting ? "clock" : "exclamationmark.circle", failed: one.state != .waiting, palette: palette) { model.retryGive(one.id) }
                }
            }
            .padding(14).frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.quiet, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("helper-answer")
            .sheet(item: $opened) { GivenSheet(model: model, helper: $0.id, palette: palette) }
        }
    }

    @ViewBuilder private func buttons(_ answer: HelperAnswer) -> some View {
        Button { withAnimation(.snappy(duration: 0.2)) { replying.toggle() } } label: {
            Text("Reply").font(.subheadline.weight(.semibold)).padding(.horizontal, 16).frame(minHeight: 44)
                .background(palette.accentSurface, in: Capsule()).foregroundStyle(palette.accent)
        }
        .buttonStyle(.plain).accessibilityIdentifier("helper-reply")
        Button { opened = OpenedHelper(id: answer.id) } label: {
            Text("See its work").font(.subheadline.weight(.semibold)).padding(.horizontal, 16).frame(minHeight: 44)
                .overlay(Capsule().strokeBorder(palette.line, lineWidth: 1)).foregroundStyle(palette.ink)
        }
        .buttonStyle(.plain)
    }

    private func said(_ state: String) -> String {
        ["failed": "could not finish", "stopped": "was stopped", "working": "is still working"][state] ?? "answered"
    }
}

/// His own words to a helper: his bubble, with who they went to.
struct ToHelperRow: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    let palette: Palette
    @State private var opened: OpenedHelper?

    var body: some View {
        if let to = Give.reply(row) {
            VStack(alignment: .trailing, spacing: 0) {
                Text(row.text).textSelection(.enabled)
                    .padding(.vertical, 11).padding(.horizontal, 17)
                    .foregroundStyle(palette.onAccent)
                    .background(palette.accent, in: UnevenRoundedRectangle(topLeadingRadius: 23, bottomLeadingRadius: 23, bottomTrailingRadius: 7, topTrailingRadius: 23))
                    .padding(.leading, 38)
                GiveLine(words: "To \(to.name)", symbol: "bolt", failed: false, palette: palette) { opened = OpenedHelper(id: to.id) }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
            .sheet(item: $opened) { GivenSheet(model: model, helper: $0.id, palette: palette) }
        }
    }
}

/// Settings: the chip under his newest message, and the model a tap uses straight away (the same on all his devices).
struct GiveSettings: View {
    @ObservedObject var model: ChatModel
    let palette: Palette
    @AppStorage("sendChip") private var chip = true
    @State private var picking = false

    var body: some View {
        if let choices = model.giveList {
            Section {
                Toggle("Button under my last message", isOn: $chip)
                    .accessibilityIdentifier("settings-give-chip")
                Button { picking = true } label: {
                    HStack {
                        Text("Default model")
                        Spacer()
                        Text(choices.standard?.name ?? "Ask each time").foregroundStyle(.secondary).multilineTextAlignment(.trailing)
                        Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.tertiary)
                    }.frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("settings-give-default")
                .sheet(isPresented: $picking) { GiveDefaultSheet(model: model, palette: palette) }
            } header: {
                Text("Give to a helper")
            } footer: {
                Text(choices.lost.isEmpty ? "Nothing goes until you tap. The default is the same on all your devices."
                     : "Your default, \(choices.lost), cannot run now. Pick another.")
            }
            .task { await model.refreshGive(chat: "main") }
        }
    }
}

/// The default on its own: one of his helper models, or none.
private struct GiveDefaultSheet: View {
    @ObservedObject var model: ChatModel
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var problem: String?
    @State private var saving = false

    private var note: String? {
        if let problem { return problem }
        if !model.online { return "You are offline. Change it when your computer is back." }
        if let lost = model.giveList?.lost, !lost.isEmpty { return "Your default, \(lost), cannot run now. Pick another." }
        return nil
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Default model")
                    .font(.title3.bold()).foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Text("The same on all your devices.").font(.subheadline).foregroundStyle(palette.muted)
                if let note { Label(note, systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(palette.muted) }
                LazyVStack(spacing: 8) {
                    row(nil)
                    ForEach((model.giveList?.models ?? []).filter(\.general)) { row($0) }
                }
            }
            .padding(.horizontal, 20).padding(.top, 24).padding(.bottom, 12)
            .frame(maxWidth: 640, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(palette.surface)
    }

    private func row(_ one: GiveModel?) -> some View {
        let chosen = model.giveList?.standard?.id == one?.id
        let line = one.map { $0.ready ? $0.under : $0.why } ?? "A tap opens the list"
        let ready = one?.ready ?? true
        return Button {
            saving = true
            Task {
                problem = await model.setGiveDefault(one)
                saving = false
                if problem == nil { dismiss() }
            }
        } label: {
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(one?.title ?? "Ask each time").font(.body.weight(.medium)).foregroundStyle(palette.ink)
                    if !line.isEmpty { Text(line).font(.subheadline).foregroundStyle(palette.muted) }
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 8)
                if chosen { Image(systemName: "checkmark").font(.body.weight(.semibold)).foregroundStyle(palette.accent) }
            }
            .opacity(ready ? 1 : 0.6)
            .padding(.horizontal, 16).padding(.vertical, 4)
            .frame(maxWidth: .infinity, minHeight: 60, alignment: .leading)
            .background(chosen ? palette.accentSurface : palette.quiet, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!ready || saving || !model.online)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(chosen ? .isSelected : [])
        .accessibilityIdentifier("settle-" + (one?.title ?? "ask"))
    }
}
