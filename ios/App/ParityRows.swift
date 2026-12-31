import AgentProtocol
import SwiftUI

// Chat rows the Android app draws and the iPhone lacked: helper rows, card rows, mention cards, the
// connect-an-app card, and swipe-to-reply. Same tokens and shapes as the other chat rows.

private func accentFor(_ name: String, _ palette: Palette) -> Color { Accent.named(name.isEmpty ? "iris" : name).color(palette.dark) }

/// A helper agent as one calm row in the chat: tile, its brief, its live step or result. Tap for the live sheet.
struct HelperChatRow: View {
    @ObservedObject var model: ChatModel
    @EnvironmentObject private var data: WorkspaceData
    let row: ChatRow
    let palette: Palette
    @State private var detail: HelperGroup.Member?

    private var meta: [String: Any] { row.metadata }
    private var helperID: String {
        if let s = meta["id"] as? String { return s }
        if let n = meta["id"] as? NSNumber { return n.stringValue }
        return row.id
    }
    private var raw: [String: Any] {
        if let live = model.liveHelpers.first(where: { $0["id"] as? String == helperID }) { return live }
        var made: [String: Any] = ["id": helperID, "label": row.text, "brief": row.text]
        for key in ["state", "projectChat", "result", "endedAt", "startedAt"] { if let v = meta[key] { made[key] = v } }
        if let now = meta["now"] as? String, !now.isEmpty { made["line"] = now }
        let steps = model.rows.filter { $0.kind == "activity" && "\($0.metadata["helper"] ?? "")" == helperID }
        made["steps"] = steps.map { ["text": $0.text] }
        var owner: [String: Any] = [:]
        if let name = meta["projectName"] as? String, !name.isEmpty {
            owner = ["kind": "project", "name": name, "color": meta["projectColor"] as? String ?? "iris",
                     "icon": ["glyph": meta["projectGlyph"] as? String ?? "", "color": meta["projectColor"] as? String ?? "iris", "image": meta["projectImage"] as? String ?? ""]]
        }
        if !owner.isEmpty { made["owner"] = owner }
        return made
    }

    var body: some View {
        let raw = self.raw
        let info = HelperInfo(raw, projects: model.liveProjects)
        let title = Entry(raw: raw).title
        let line = info.latest.isEmpty ? (meta["now"] as? String ?? "") : info.latest
        Button { detail = HelperGroup.Member(id: helperID, raw: raw, info: info, child: false) } label: {
            HStack(spacing: 12) {
                if info.owner.isEmpty { Mark(size: 36, busy: info.running) } else { ProjectTile(project: info.owner, size: 36) }
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Circle().fill(info.waiting ? palette.colorForReview : (info.running ? palette.accent : palette.muted)).frame(width: 7, height: 7)
                        Text(info.status.uppercased()).font(.caption2.weight(.bold)).foregroundStyle(info.running ? palette.accent : palette.muted)
                    }
                    Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(palette.ink).lineLimit(2).multilineTextAlignment(.leading)
                    if !line.isEmpty && line != title {
                        Text(line).font(.caption).foregroundStyle(palette.muted).lineLimit(2).multilineTextAlignment(.leading)
                    }
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(palette.muted)
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).strokeBorder(palette.line.opacity(0.45), lineWidth: 0.6))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("helper-chat-row")
        .accessibilityLabel("Helper, \(info.status), \(title)")
        .sheet(item: $detail) { member in
            HelperDetailSheet(member: member, data: data, model: model, palette: palette)
                .presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
        }
    }
}

/// A card the agent made: a calm row with its title and headline; tap for the full text in a slide-up sheet.
struct CardChatRowView: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    let palette: Palette
    @State private var open = false

    private var title: String { (row.metadata["title"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? row.text }
    private var headline: String { row.metadata["headline"] as? String ?? "" }
    private var body_: String { row.metadata["body"] as? String ?? row.metadata["text"] as? String ?? headline }

    var body: some View {
        Button { open = true } label: {
            HStack(spacing: 14) {
                Image(systemName: "rectangle.stack.fill").font(.title3).foregroundStyle(palette.accent)
                    .frame(width: 44, height: 44).background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 13, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text("CARD").font(.caption2.weight(.bold)).foregroundStyle(palette.accent)
                    Text(title).font(.headline).foregroundStyle(palette.ink).lineLimit(1)
                    Text(headline.isEmpty ? "Tap to open" : headline).font(.subheadline).foregroundStyle(palette.muted).lineLimit(2).multilineTextAlignment(.leading)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(palette.muted)
            }
            .padding(14).frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.quiet, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("card-chat-row")
        .sheet(isPresented: $open) {
            NavigationStack {
                ScrollView {
                    MessageContent(message: body_.isEmpty ? title : body_, palette: palette) { text in Task { await model.send(text) } }
                        .padding(20).frame(maxWidth: 680, alignment: .leading).frame(maxWidth: .infinity)
                }
                .background(palette.canvas.ignoresSafeArea())
                .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { open = false } } }
            }.presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
        }
    }
}

/// "Sent to <project>" pill under a message he sent with an at-mention. Tap to open that project's chat in a sheet.
struct MentionSentRow: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    let palette: Palette
    @State private var open = false

    static func notice(_ row: ChatRow) -> [String: Any]? {
        guard let m = row.metadata["mention"] as? [String: Any], (m["chat"] as? String ?? "").isEmpty == false, m["name"] != nil else { return nil }
        return m
    }

    var body: some View {
        let m = Self.notice(row) ?? [:]
        let name = m["name"] as? String ?? "project"
        let said = m["said"] as? String ?? ""
        let fresh = m["fresh"] as? Bool == true
        let project = model.liveProjects.first { $0["id"] as? String == m["project"] as? String }
        HStack {
            Button { open = true } label: {
                HStack(spacing: 8) {
                    if let project { ProjectTile(project: project, size: 24) }
                    else { Image(systemName: "bubble.left.fill").font(.caption).foregroundStyle(palette.accent).frame(width: 24, height: 24) }
                    Text((fresh ? "Sent to new " : "Sent to ") + name + (said.isEmpty ? "" : ": " + said))
                        .font(.subheadline).foregroundStyle(palette.ink).lineLimit(1).frame(maxWidth: 240, alignment: .leading)
                    Text("Open chat").font(.subheadline.weight(.semibold)).foregroundStyle(palette.accent)
                }
                .padding(.leading, 8).padding(.trailing, 14).frame(minHeight: 40)
                .background(palette.quiet, in: Capsule())
            }.buttonStyle(.plain).accessibilityIdentifier("mention-sent")
        }
        .frame(maxWidth: .infinity)
        .sheet(isPresented: $open) {
            ProjectChatSheet(model: model, chat: m["chat"] as? String ?? "", name: name, project: project, palette: palette)
        }
    }
}

/// A project's answer to an at-mention, copied into the main chat: its tile and name, the answer, Open chat, Reply.
struct MentionReplyRow: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    let palette: Palette
    @State private var open = false
    @State private var replying = false
    @State private var reply = ""
    @State private var problem = ""

    static func answer(_ row: ChatRow) -> [String: Any]? {
        guard let m = row.metadata["mentionReply"] as? [String: Any], (m["chat"] as? String ?? "").isEmpty == false, m["name"] != nil else { return nil }
        return m
    }

    var body: some View {
        let m = Self.answer(row) ?? [:]
        let name = m["name"] as? String ?? "Project"
        let color = m["color"] as? String ?? "iris"
        let chat = m["chat"] as? String ?? ""
        let project = model.liveProjects.first { $0["id"] as? String == m["project"] as? String }
            ?? ["name": name, "icon": ["glyph": m["glyph"] as? String ?? "", "color": color]]
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                ProjectTile(project: project, size: 28)
                Text(name).font(.subheadline.weight(.semibold)).foregroundStyle(accentFor(color, palette)).lineLimit(1)
                    .padding(.horizontal, 10).padding(.vertical, 4).background(accentFor(color, palette).opacity(0.14), in: Capsule())
                Text("replied").font(.caption).foregroundStyle(palette.muted)
            }
            MessageContent(message: row.text.count > 600 ? String(row.text.prefix(600)) + "…" : row.text, palette: palette) { text in Task { await model.send(text) } }
            HStack(spacing: 8) {
                Button { open = true } label: {
                    Text("Open \(name)").font(.subheadline.weight(.semibold)).lineLimit(1).padding(.horizontal, 16).frame(minHeight: 44)
                        .background(palette.accentSurface, in: Capsule()).foregroundStyle(palette.accent)
                }.buttonStyle(.plain)
                Button { withAnimation(.snappy(duration: 0.2)) { replying.toggle() } } label: {
                    Text("Reply").font(.subheadline.weight(.semibold)).padding(.horizontal, 16).frame(minHeight: 44)
                        .overlay(Capsule().strokeBorder(palette.line, lineWidth: 1)).foregroundStyle(palette.ink)
                }.buttonStyle(.plain)
            }
            if replying {
                HStack(alignment: .bottom, spacing: 8) {
                    TextField("Reply to \(name)", text: $reply, axis: .vertical).lineLimit(1...4).textFieldStyle(.roundedBorder)
                    Button {
                        let text = reply.trimmingCharacters(in: .whitespacesAndNewlines)
                        Task {
                            do { try await ProjectChat.send(model, chat: chat, text: text); reply = ""; replying = false; problem = "" }
                            catch { problem = error.localizedDescription }
                        }
                    } label: { Image(systemName: "arrow.up.circle.fill").font(.title2).frame(width: 44, height: 44) }
                        .disabled(reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !model.online)
                }
            }
            if !problem.isEmpty { Text(problem).font(.caption).foregroundStyle(palette.danger) }
        }
        .padding(14).frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.quiet, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .sheet(isPresented: $open) { ProjectChatSheet(model: model, chat: chat, name: name, project: project, palette: palette) }
    }
}

enum ProjectChat {
    /// A page of a project chat, oldest first.
    static func load(_ model: ChatModel, chat: String) async throws -> [ChatRow] {
        let where_: [String: Any] = ["chat": chat, "kinds": ["user", "agent", "notice"], "limit": 60, "newestFirst": true]
        let raw = try await model.request("data.where", ["chat_item", where_])
        let list = raw as? [[String: Any]] ?? []
        let rows: [ChatRow] = list.compactMap {
            guard let data = try? JSONSerialization.data(withJSONObject: $0) else { return nil }
            return try? JSONDecoder().decode(ChatRow.self, from: data)
        }
        return rows.filter { chat != "main" || !$0.isBackground }.sorted { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
    }

    /// A reply that goes to that project chat; its answer comes back to the main chat as another card.
    static func send(_ model: ChatModel, chat: String, text: String) async throws {
        guard !text.isEmpty else { return }
        let body: [String: Any] = ["sendId": UUID().uuidString, "sentAt": Int64(Date().timeIntervalSince1970 * 1000),
                                   "fresh": false, "text": text, "chat": chat, "attachments": [Any](), "replyIn": "main"]
        let result = try await model.request("chat.sendOnce", [body]) as? [String: Any]
        guard result?["accepted"] as? Bool == true else { throw WireError.rejected(result?["why"] as? String ?? "The project did not accept the message.") }
    }
}

/// A project's own chat, read and answered from a slide-up sheet.
struct ProjectChatSheet: View {
    @ObservedObject var model: ChatModel
    let chat: String
    let name: String
    let project: [String: Any]?
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var rows: [ChatRow] = []
    @State private var loading = true
    @State private var failure: String?
    @State private var draft = ""

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 12) {
                        if loading { ProgressView().frame(maxWidth: .infinity).padding(.top, 40) }
                        if let failure { Text(failure).font(.footnote).foregroundStyle(palette.danger) }
                        if !loading && rows.isEmpty && failure == nil { Text("Nothing in this chat yet.").foregroundStyle(palette.muted).frame(maxWidth: .infinity).padding(.top, 40) }
                        ForEach(rows) { row in
                            if row.kind == "user" {
                                Text(row.text).padding(.vertical, 10).padding(.horizontal, 15).foregroundStyle(palette.onAccent)
                                    .background(palette.accent, in: UnevenRoundedRectangle(topLeadingRadius: 20, bottomLeadingRadius: 20, bottomTrailingRadius: 6, topTrailingRadius: 20))
                                    .padding(.leading, 40).frame(maxWidth: .infinity, alignment: .trailing)
                            } else if Give.answer(row) != nil {
                                HelperAnswerRow(model: model, row: row, palette: palette)
                            } else if Give.reply(row) != nil {
                                ToHelperRow(model: model, row: row, palette: palette)
                            } else if row.kind == "notice" {
                                Text(row.text).font(.caption).foregroundStyle(palette.muted).frame(maxWidth: .infinity)
                            } else {
                                MessageContent(message: row.text, palette: palette) { _ in }
                            }
                        }
                    }.padding(18)
                }
                HStack(alignment: .bottom, spacing: 8) {
                    TextField("Message \(name)", text: $draft, axis: .vertical).lineLimit(1...4).textFieldStyle(.roundedBorder)
                    Button {
                        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                        Task {
                            do { try await ProjectChat.send(model, chat: chat, text: text); draft = ""; failure = nil; await load() }
                            catch { failure = error.localizedDescription }
                        }
                    } label: { Image(systemName: "arrow.up.circle.fill").font(.title).frame(width: 44, height: 44) }
                        .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !model.online)
                }.padding(.horizontal, 14).padding(.vertical, 8).background(palette.surface)
            }
            .background(palette.canvas.ignoresSafeArea())
            .navigationTitle(name).navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
        .presentationDetents([.large]).presentationDragIndicator(.visible)
        .task { await load() }
    }

    private func load() async {
        defer { loading = false }
        do { rows = try await ProjectChat.load(model, chat: chat) }
        catch { failure = model.fixture ? nil : error.localizedDescription }
    }
}

/// The agent asks to connect an app: logo, name, why, Connect and Decline. Wire text: CONNECT|slug|App name|reason.
struct ConnectAppCard: View {
    @ObservedObject var model: ChatModel
    let row: ChatRow
    let palette: Palette

    static func parse(_ text: String) -> (slug: String, name: String, reason: String)? {
        guard text.hasPrefix("CONNECT|") else { return nil }
        let p = text.split(separator: "|", maxSplits: 3, omittingEmptySubsequences: false).map(String.init)
        let slug = p.count > 1 ? p[1] : ""
        let name = p.count > 2 && !p[2].isEmpty ? p[2] : slug.capitalized
        return (slug, name, p.count > 3 ? p[3] : "")
    }

    var body: some View {
        let req = Self.parse(row.text) ?? ("", "an app", "")
        let answer = row.metadata["answer"] as? String ?? ""
        let why = req.reason.replacingOccurrences(of: "so I can ", with: "").replacingOccurrences(of: "So I can ", with: "").trimmingCharacters(in: CharacterSet(charactersIn: ".? "))
        if !answer.isEmpty || row.closed {
            HStack(spacing: 12) {
                BrandIcon(appName: req.name, slug: req.slug, logoURL: nil, size: 32)
                Text(req.name).font(.subheadline.weight(.semibold)).foregroundStyle(palette.ink)
                Spacer()
                Text(answer == "Connect" ? "Opened sign-in" : answer == "Decline" ? "Declined" : "Answered").font(.caption.weight(.semibold))
                    .padding(.horizontal, 10).padding(.vertical, 5)
                    .background(answer == "Connect" ? palette.accentSurface : palette.quiet, in: Capsule()).foregroundStyle(answer == "Connect" ? palette.accent : palette.muted)
            }.padding(.vertical, 2)
        } else {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 14) {
                    BrandIcon(appName: req.name, slug: req.slug, logoURL: nil, size: 52)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("CONNECT AN APP").font(.caption2.weight(.bold)).foregroundStyle(palette.accent)
                        Text(req.name).font(.title3.bold()).foregroundStyle(palette.ink).lineLimit(1)
                    }
                }
                if let w = row.metadata["why"] as? String, !w.isEmpty { Text(w).font(.subheadline).foregroundStyle(palette.muted) }
                Text(why.isEmpty ? "Your agent needs \(req.name) connected to carry on." : "Connect \(req.name) so I can \(why).").font(.body).foregroundStyle(palette.ink)
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "lock.fill").font(.caption).padding(.top, 2)
                    Text("You sign in on \(req.name)'s own page. Your password is never shared with the agent.").font(.footnote)
                }.foregroundStyle(palette.muted)
                HStack(spacing: 10) {
                    Button { Task { await model.answer(row, "Decline") } } label: {
                        Text("Decline").font(.body.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 50)
                            .overlay(Capsule().strokeBorder(palette.line, lineWidth: 1)).foregroundStyle(palette.ink)
                    }.buttonStyle(.plain)
                    Button { Task { await model.answer(row, "Connect") } } label: {
                        Label("Connect", systemImage: "link").font(.body.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 50)
                            .background(palette.accent, in: Capsule()).foregroundStyle(palette.onAccent)
                    }.buttonStyle(.plain)
                }.disabled(model.busy || !model.online)
            }
            .padding(18).frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(palette.line.opacity(0.45), lineWidth: 0.6))
            .accessibilityIdentifier("connect-app-card")
        }
    }
}

/// Swipe a message to the right to reply to it. The row follows the finger a little and a reply arrow appears.
struct SwipeToReply: ViewModifier {
    let enabled: Bool
    let palette: Palette
    let action: () -> Void
    @State private var pull: CGFloat = 0
    @State private var fired = false

    func body(content: Content) -> some View {
        if !enabled { content } else {
            content
                .offset(x: pull)
                .background(alignment: .leading) {
                    Image(systemName: "arrowshape.turn.up.left.fill").font(.callout)
                        .foregroundStyle(palette.accent)
                        .frame(width: 34, height: 34).background(palette.accentSurface, in: Circle())
                        .scaleEffect(0.6 + 0.4 * min(1, pull / 56)).opacity(min(1, Double(pull) / 40))
                        .offset(x: max(0, pull - 44))
                        .accessibilityHidden(true)
                }
                .simultaneousGesture(
                    DragGesture(minimumDistance: 18, coordinateSpace: .local)
                        .onChanged { drag in
                            guard drag.translation.width > 0, abs(drag.translation.width) > abs(drag.translation.height) * 1.6 else { return }
                            pull = min(72, drag.translation.width * 0.6)
                            if pull >= 44 && !fired { fired = true; UIImpactFeedbackGenerator(style: .light).impactOccurred() }
                        }
                        .onEnded { _ in
                            if pull >= 44 { action() }
                            fired = false
                            withAnimation(.snappy(duration: 0.22)) { pull = 0 }
                        }
                )
                .accessibilityAction(named: "Reply") { action() }
        }
    }
}
