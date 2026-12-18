import AgentProtocol
import SwiftUI

struct ProjectTile: View {
    let project: Fields
    var size: CGFloat = 40
    var body: some View {
        let badge = ProjectBadge(project)
        let accent = Accent.named(badge.color)
        ZStack {
            accent.color(false)
            if let encoded = badge.image.components(separatedBy: "base64,").last,
               !encoded.isEmpty, let data = Data(base64Encoded: encoded), let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFill()
            } else if let symbol = badge.symbol {
                Image(systemName: symbol).font(.system(size: size * 0.53, weight: .medium))
            } else if let character = badge.glyph.first, !character.isLetter && !character.isNumber && character != "-" {
                Text(String(character)).font(.system(size: size * 0.56))
            } else {
                Text(String((project["name"] as? String ?? "P").prefix(1)).uppercased()).font(.headline)
            }
        }.foregroundStyle(accent.color(false, 1)).frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: size * 0.28)).accessibilityHidden(true)
    }
}

/// Compact horizontal project bubbles sitting above the chat composer; tapping expands live helpers inline.
struct RunningTray: View {
    @ObservedObject var model: ChatModel
    @ObservedObject var data: WorkspaceData
    let palette: Palette
    @State private var expandedGroupID: String?
    @State private var stoppingID: String?

    private var groups: [HelperGroup] { model.activeHelperGroups }

    var body: some View {
        if !groups.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                if let activeID = expandedGroupID, let selected = groups.first(where: { $0.id == activeID }) {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text(selected.name)
                                .font(.subheadline.weight(.semibold))
                            Spacer()
                            Text("\(selected.running) running")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(palette.muted)
                            Button {
                                withAnimation(.snappy(duration: 0.2)) { expandedGroupID = nil }
                            } label: {
                                Image(systemName: "xmark.circle.fill")
                                    .foregroundStyle(palette.muted)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Collapse running helpers")
                        }
                        ScrollView {
                            VStack(alignment: .leading, spacing: 8) {
                                ForEach(selected.members.filter { $0.info.running || $0.info.waiting }) { member in
                                    let entry = Entry(raw: member.raw)
                                    HStack(alignment: .center, spacing: 10) {
                                        Circle()
                                            .fill(member.info.waiting ? palette.colorForReview : palette.accent)
                                            .frame(width: 7, height: 7)
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(entry.title).font(.footnote.weight(.semibold)).lineLimit(1)
                                            if !member.info.latest.isEmpty {
                                                Text(member.info.latest).font(.caption).foregroundStyle(palette.muted).lineLimit(1)
                                            }
                                        }
                                        Spacer(minLength: 6)
                                        if member.info.running {
                                            Button(role: .destructive) {
                                                stoppingID = member.id
                                                Task {
                                                    defer { stoppingID = nil }
                                                    do { try await data.stop(member.info, model) }
                                                    catch { model.error = error.localizedDescription }
                                                }
                                            } label: {
                                                Text("Stop").font(.caption.weight(.semibold))
                                            }
                                            .buttonStyle(.bordered)
                                            .controlSize(.mini)
                                            .disabled(!model.online || stoppingID != nil)
                                        }
                                    }
                                }
                            }
                        }
                        // An explicit height: a bare ScrollView has no ideal height and used to collapse into the composer.
                        .frame(height: min(132, CGFloat(max(1, selected.members.filter { $0.info.running || $0.info.waiting }.count)) * 46))
                    }
                    .padding(12)
                    .background(palette.surface, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(palette.line.opacity(0.45), lineWidth: 0.6))
                    .padding(.horizontal, 14)
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
                }

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(groups) { group in
                            let selected = expandedGroupID == group.id
                            Button {
                                withAnimation(.snappy(duration: 0.2)) {
                                    expandedGroupID = selected ? nil : group.id
                                }
                            } label: {
                                HStack(spacing: 7) {
                                    if group.owner.isEmpty {
                                        Mark(size: 22, busy: group.running > 0)
                                    } else {
                                        ProjectTile(project: group.owner, size: 22)
                                    }
                                    Text(group.name)
                                        .font(.caption.weight(.semibold))
                                        .lineLimit(1)
                                    Text("\(group.running)")
                                        .font(.caption2.bold().monospacedDigit())
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 2)
                                        .foregroundStyle(selected ? palette.accent : palette.onAccent)
                                        .background(selected ? palette.onAccent : palette.accent, in: Capsule())
                                    if group.waiting > 0 {
                                        Circle()
                                            .fill(palette.colorForReview)
                                            .frame(width: 7, height: 7)
                                    }
                                }
                                .padding(.leading, 6)
                                .padding(.trailing, 10)
                                .padding(.vertical, 6)
                                .foregroundStyle(selected ? palette.onAccent : palette.ink)
                                .background(selected ? palette.accent : palette.surface, in: Capsule())
                                .overlay(Capsule().strokeBorder(selected ? Color.clear : palette.line.opacity(0.55), lineWidth: 0.6))
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("running-bubble-" + group.id)
                            .accessibilityLabel("\(group.name), \(group.running) running")
                        }
                    }
                    .padding(.horizontal, 14)
                }
                .frame(height: 40)
            }
            .padding(.top, 6)
            .padding(.bottom, 8)
            .fixedSize(horizontal: false, vertical: true)
            .zIndex(0)
        }
    }
}

struct HelperSection: View {
    let group: HelperGroup
    @Binding var chat: Bool
    @EnvironmentObject private var model: ChatModel
    @EnvironmentObject private var data: WorkspaceData
    @State private var stopping: String?
    @AppStorage private var expanded: Bool

    init(group: HelperGroup, chat: Binding<Bool>, pin: String) {
        self.group = group
        _chat = chat
        _expanded = AppStorage(wrappedValue: ProcessInfo.processInfo.arguments.contains("--preview-helpers"), "helpers.open." + pin + "." + group.id)
    }

    var body: some View {
        Section {
            Button { expanded.toggle() } label: {
                HStack(spacing: 12) {
                    if group.owner.isEmpty { Mark(size: 40) }
                    else { ProjectTile(project: group.owner) }
                    VStack(alignment: .leading, spacing: 3) {
                        Text(group.name).font(.headline)
                        Text("\(group.running) running").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Image(systemName: expanded ? "chevron.up" : "chevron.down").font(.caption.bold()).foregroundStyle(.secondary)
                }.frame(minHeight: 48).contentShape(Rectangle())
            }.buttonStyle(.plain)
                .accessibilityLabel(group.name + ", " + String(group.running) + " running")
                .accessibilityValue(expanded ? "Expanded" : "Collapsed")
                .accessibilityIdentifier("helper-group-" + group.id)
            ForEach(group.members.filter { expanded || $0.info.waiting }) { member in
                helper(member).padding(.leading, member.child ? 18 : 0)
            }
        }
    }

    private func helper(_ member: HelperGroup.Member) -> some View {
        let entry = Entry(raw: member.raw)
        let info = member.info
        return VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                Text(entry.title).font(.headline)
                Spacer(minLength: 4)
                Text(info.status).font(.caption.bold()).foregroundStyle(info.running ? Color.accentColor : Color.secondary)
            }
            if !info.latest.isEmpty { Text(info.latest).font(.subheadline).foregroundStyle(.secondary).lineLimit(3) }
            HStack {
                NavigationLink { EntryDetail(area: .helpers, item: entry, chat: $chat) } label: {
                    Label("Open", systemImage: "arrow.up.right").frame(minHeight: 44)
                }.buttonStyle(.borderless)
                Spacer()
                if info.running {
                    Button(role: .destructive) {
                        stopping = member.id
                        Task {
                            defer { stopping = nil }
                            do { try await data.stop(info, model) }
                            catch { data.issue = error.localizedDescription }
                        }
                    } label: { Label("Stop", systemImage: "stop.circle").frame(minHeight: 44) }
                        .buttonStyle(.borderless).accessibilityIdentifier("stop-" + member.id).disabled(!model.online || stopping != nil)
                }
            }.font(.subheadline.weight(.semibold))
        }.padding(.vertical, 4)
    }
}
