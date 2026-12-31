import AgentProtocol
import SwiftUI

/// What he is sending on: a message in the chat, or one still waiting on this phone.
struct SendSource: Identifiable {
    enum Kind { case row(ChatRow), waiting(OutgoingMessage) }
    let kind: Kind
    let chat: String

    var id: String {
        switch kind {
        case .row(let row): return row.id
        case .waiting(let item): return item.id
        }
    }
    var preview: String {
        let (text, names): (String, [String]) = {
            switch kind {
            case .row(let row): return (row.text, row.attachments.map(\.name))
            case .waiting(let item): return (item.text, item.attachments.map(\.name) + (item.isVoiceNote ? ["Voice message"] : []))
            }
        }()
        let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return ([words] + names).filter { !$0.isEmpty }.joined(separator: " · ")
    }

    @MainActor func send(_ model: ChatModel, to target: SendTarget) {
        switch kind {
        case .row(let row): model.sendCopy(of: row, to: target)
        case .waiting(let item): model.sendCopy(of: item, to: target)
        }
        if UserDefaults.standard.object(forKey: "feedback") as? Bool ?? true {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
        }
    }
}

/// The two long-press items: the last chat he used, then the whole list.
struct SendToMenuItems: View {
    let model: ChatModel
    let source: SendSource
    let choose: (SendSource) -> Void

    private var writingDown: Bool {
        if case .row(let row) = source.kind { return SendToChat.isWritingDown(row) }
        return false
    }
    private var allowed: Bool {
        switch source.kind {
        case .row(let row): return SendToChat.payload(row) != nil
        case .waiting(let item): return item.copyOf == nil
        }
    }

    var body: some View {
        if writingDown {
            Button("Send to another chat", systemImage: "arrow.turn.up.right") {}.disabled(true)
        } else if allowed {
            if let target = model.directTarget(from: source.chat) {
                Button("Send to \(target.name)", systemImage: "arrow.turn.up.right") { source.send(model, to: target) }
            }
            Button("Send to another chat", systemImage: "text.bubble") { choose(source) }
        }
    }
}

/// Under one of his messages: where it was sent, and on his newest one the one-tap chip.
struct SendToFooter: View {
    @ObservedObject var model: ChatModel
    let source: SendSource
    let palette: Palette
    let newest: Bool
    let choose: (SendSource) -> Void
    @AppStorage("sendChip") private var chip = true
    @AppStorage("sendChipPick") private var pick = ""
    @State private var opened: SentCopy?

    var body: some View {
        let copies = model.sentCopies(of: source.id)
        let target = newest && chip ? model.directTarget(from: source.chat) : nil
        let showChip = newest && chip && allowed && !copies.contains { $0.chat == target?.chat }
        if !copies.isEmpty || showChip {
            VStack(alignment: .trailing, spacing: 2) {
                ForEach(copies) { line($0) }
                if showChip {
                    Button {
                        if let target { source.send(model, to: target) } else { choose(source) }
                    } label: {
                        Label("Send to \(target?.name ?? "another chat")", systemImage: "arrow.turn.up.right")
                            .font(.footnote.weight(.medium))
                            .lineLimit(1)
                            .foregroundStyle(palette.muted)
                            .padding(.horizontal, 12).padding(.vertical, 6)
                            .overlay(Capsule().strokeBorder(palette.line, lineWidth: 1))
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("send-to-chip")
                }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
            .sheet(item: $opened) { copy in
                ProjectChatSheet(model: model, chat: copy.chat, name: copy.name, project: project(copy.project), palette: palette)
            }
        }
    }

    private var allowed: Bool {
        if case .row(let row) = source.kind { return SendToChat.payload(row) != nil }
        return false
    }

    private func project(_ id: String) -> Fields? { model.sendProjects.first { $0["id"] as? String == id } }

    @ViewBuilder private func line(_ copy: SentCopy) -> some View {
        let problem: String? = {
            if copy.state == .failed { return copy.why }
            if copy.state == .waiting, case .failed(let why)? = model.outgoing(copy.id)?.state, why != "Offline" { return why }
            return nil
        }()
        Button {
            if copy.state == .sent { opened = copy }
            else if copy.state == .failed { choose(source) }
            else if model.outgoing(copy.id)?.state.isFailed == true { model.retryOutgoing(copy.id) }
        } label: {
            HStack(spacing: 5) {
                Image(systemName: problem != nil ? "exclamationmark.circle" : copy.state == .sent ? "arrow.turn.up.right" : "clock")
                Text(words(copy, problem)).multilineTextAlignment(.trailing)
            }
            .font(.footnote)
            .foregroundStyle(problem == nil ? palette.muted : palette.danger)
            .padding(.horizontal, 6)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("sent-to-line")
        .accessibilityHint(copy.state == .sent ? "Opens the chat" : problem == nil ? "" : "Tries again")
    }

    private func words(_ copy: SentCopy, _ problem: String?) -> String {
        if copy.state == .sent { return "Sent to \(copy.name)" }
        if copy.state == .failed { return "Not sent to \(copy.name). \(copy.why) Tap to choose a chat." }
        if let problem { return "Not sent to \(copy.name). \(problem) Tap to try again." }
        return model.outgoing(copy.id)?.state.isFailed == true ? "Waiting to send to \(copy.name)" : "Sending to \(copy.name)"
    }
}

/// His chats and projects, the last one he used first, each with what it runs on. One tap sends.
struct SendToChatSheet: View {
    @ObservedObject var model: ChatModel
    let source: SendSource
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var open: String?
    @State private var titles: [String: String] = [:]
    @State private var targets: [SendTarget] = []

    private var shown: [SendTarget] {
        let words = query.trimmingCharacters(in: .whitespaces)
        return words.isEmpty ? targets : targets.filter { $0.name.localizedCaseInsensitiveContains(words) }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Send to another chat")
                    .font(.title3.bold()).foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Text(source.preview)
                    .font(.subheadline).foregroundStyle(palette.muted).lineLimit(2)
                    .padding(.leading, 12)
                    .overlay(alignment: .leading) { Capsule().fill(palette.accent).frame(width: 3) }
                if !model.online {
                    Label("You are offline. It goes out when you reconnect.", systemImage: "clock")
                        .font(.footnote).foregroundStyle(palette.muted)
                }
                if targets.count > 8 {
                    HStack(spacing: 8) {
                        Image(systemName: "magnifyingglass").foregroundStyle(palette.muted)
                        TextField("Search chats", text: $query).autocorrectionDisabled().submitLabel(.done)
                    }
                    .padding(.horizontal, 14).frame(minHeight: 44)
                    .background(palette.quiet, in: Capsule())
                }
                if shown.isEmpty {
                    Text(targets.isEmpty ? "No other chats yet. Make a project first." : "No chat with that name.")
                        .font(.subheadline).foregroundStyle(palette.muted).padding(.vertical, 20)
                }
                LazyVStack(spacing: 0) {
                    ForEach(shown) { target in
                        row(target)
                        if open == target.id { ForEach(target.others.prefix(12), id: \.self) { other(target, $0) } }
                    }
                }
            }
            .padding(.horizontal, 20).padding(.top, 24).padding(.bottom, 12)
            .frame(maxWidth: 640, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(palette.surface)
        .task {
            targets = model.sendTargets(from: source.chat)
            await model.refreshSendProjects()
            targets = model.sendTargets(from: source.chat)
        }
    }

    private func pick(_ target: SendTarget) {
        source.send(model, to: target)
        dismiss()
    }

    private func modelLine(_ chat: String) -> String {
        SendToChat.modelName(model.chatModels[chat] ?? "")
    }

    private func row(_ target: SendTarget) -> some View {
        HStack(spacing: 0) {
            Button { pick(target) } label: {
                HStack(spacing: 14) {
                    if target.project.isEmpty { Mark(size: 40) }
                    else { ProjectTile(project: model.sendProjects.first { $0["id"] as? String == target.project } ?? ["name": target.name]) }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(target.name).font(.body.weight(.medium)).foregroundStyle(palette.ink)
                        let line = target.isNew ? "New chat" : modelLine(target.chat)
                        if !line.isEmpty { Text(line).font(.subheadline).foregroundStyle(palette.muted) }
                    }
                    Spacer(minLength: 0)
                }
                .frame(minHeight: 60)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("send-to-" + target.name)
            if !target.others.isEmpty {
                Button {
                    withAnimation(.snappy(duration: 0.2)) { open = open == target.id ? nil : target.id }
                } label: {
                    Image(systemName: open == target.id ? "chevron.up" : "chevron.down")
                        .font(.footnote.weight(.semibold)).foregroundStyle(palette.muted)
                        .frame(width: 44, height: 60).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Other chats in \(target.name)")
            }
        }
        .task { if !target.isNew { await model.loadModel(of: target.chat) } }
    }

    private func other(_ target: SendTarget, _ chat: String) -> some View {
        Button { pick(SendTarget(project: target.project, chat: chat, name: target.name)) } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(titles[chat] ?? "Earlier chat").font(.subheadline).foregroundStyle(palette.ink).lineLimit(1)
                let line = modelLine(chat)
                if !line.isEmpty { Text(line).font(.footnote).foregroundStyle(palette.muted) }
            }
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .padding(.leading, 54)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .task {
            await model.loadModel(of: chat)
            guard titles[chat] == nil, let title = await model.chatTitle(chat) else { return }
            titles[chat] = title
        }
    }
}

/// Settings: the chip under his newest message, and which chat it goes to.
struct SendChipSettings: View {
    @ObservedObject var model: ChatModel
    @AppStorage("sendChip") private var chip = true
    @AppStorage("sendChipPick") private var pick = ""

    private var choices: [(id: String, name: String)] {
        var list: [(id: String, name: String)] = [(id: "", name: "The last one I used"), (id: "main", name: model.agentName)]
        for row in model.sendProjects {
            guard let id = row["id"] as? String, id != "earlier-chats", let name = row["name"] as? String else { continue }
            list.append((id: id, name: name))
        }
        return list
    }

    var body: some View {
        Section {
            Toggle("Send button under my last message", isOn: $chip)
                .accessibilityIdentifier("settings-send-chip")
            if chip {
                Picker("Sends to", selection: $pick) {
                    ForEach(choices, id: \.id) { Text($0.name).tag($0.id) }
                    if !choices.contains(where: { $0.id == pick }) { Text("The last one I used").tag(pick) }
                }
                .pickerStyle(.navigationLink)
            }
        } header: {
            Text("Send to another chat")
        } footer: {
            Text("Nothing is sent until you tap.")
        }
        .task { await model.refreshSendProjects() }
    }
}
