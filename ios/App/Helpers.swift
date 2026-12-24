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

struct StopTarget: Identifiable {
    let id: String
    let title: String
    let info: HelperInfo
}

/// Slide-up confirmation shown before a running helper is stopped.
struct StopHelperSheet: View {
    let title: String
    let palette: Palette
    let busy: Bool
    let onKeep: () -> Void
    let onStop: () -> Void

    var body: some View {
        VStack(spacing: 14) {
            ZStack {
                Circle().fill(palette.danger.opacity(0.14))
                Image(systemName: "stop.fill").font(.title3).foregroundStyle(palette.danger)
            }
            .frame(width: 54, height: 54)
            .accessibilityHidden(true)
            Text("Stop \(title)?")
                .font(.title3.bold())
                .foregroundStyle(palette.ink)
                .multilineTextAlignment(.center)
                .lineLimit(3)
                .accessibilityIdentifier("stop-confirm-title")
            Text("It stops after the step it is on now. Everything it already did stays in the chat.")
                .font(.subheadline)
                .foregroundStyle(palette.muted)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 8)
            Button(role: .destructive, action: onStop) {
                HStack(spacing: 8) {
                    if busy { ProgressView().controlSize(.small).tint(palette.canvas) }
                    Text(busy ? "Stopping…" : "Stop helper").font(.body.weight(.semibold))
                }
                .frame(maxWidth: .infinity, minHeight: 50)
                .foregroundStyle(palette.canvas)
                .background(palette.danger.opacity(busy ? 0.6 : 1), in: Capsule())
                .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .disabled(busy)
            .accessibilityIdentifier("stop-confirm-yes")
            Button(action: onKeep) {
                Text("Keep running")
                    .font(.body.weight(.semibold))
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .foregroundStyle(palette.ink)
                    .background(palette.surface, in: Capsule())
                    .overlay(Capsule().stroke(palette.line.opacity(0.6), lineWidth: 0.8))
                    .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("stop-confirm-no")
        }
        .padding(22)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("stop-confirm-sheet")
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(palette.surface)
    }
}

/// Compact horizontal project bubbles sitting above the chat composer; tapping expands live helpers inline.
struct RunningTray: View {
    @ObservedObject var model: ChatModel
    @ObservedObject var data: WorkspaceData
    let palette: Palette
    @State private var expandedGroupID: String?
    @State private var stoppingID: String?
    @State private var detail: HelperGroup.Member?
    @State private var stopTarget: StopTarget?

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
                                            }
                                            .contentShape(Rectangle())
                                            .onTapGesture { detail = member }
                                            .accessibilityIdentifier("helper-row-" + member.id)
                                        if member.info.running {
                                            Button(role: .destructive) {
                                                stopTarget = StopTarget(id: member.id, title: entry.title, info: member.info)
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
                .sheet(item: $stopTarget) { target in
                    StopHelperSheet(title: target.title, palette: palette, busy: stoppingID != nil,
                                    onKeep: { stopTarget = nil }, onStop: { stop(target) })
                }
            }
            .padding(.top, 6)
            .padding(.bottom, 8)
            .fixedSize(horizontal: false, vertical: true)
            .zIndex(0)
            .sheet(item: $detail) { member in
                HelperDetailSheet(member: member, data: data, model: model, palette: palette)
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
            }
        }
    }

    private func stop(_ target: StopTarget) {
        stoppingID = target.id
        Task {
            defer { stoppingID = nil; stopTarget = nil }
            do { try await data.stop(target.info, model) }
            catch { model.error = error.localizedDescription }
        }
    }
}

struct HelperSection: View {
    let group: HelperGroup
    @Binding var chat: Bool
    @EnvironmentObject private var model: ChatModel
    @EnvironmentObject private var data: WorkspaceData
    @State private var stopping: String?
    @State private var stopTarget: StopTarget?
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }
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
                .sheet(item: $stopTarget) { target in
                    StopHelperSheet(title: target.title, palette: palette, busy: stopping != nil,
                                    onKeep: { stopTarget = nil }, onStop: { stop(target) })
                }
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
                        stopTarget = StopTarget(id: member.id, title: entry.title, info: info)
                    } label: { Label("Stop", systemImage: "stop.circle").frame(minHeight: 44) }
                        .buttonStyle(.borderless).accessibilityIdentifier("stop-" + member.id).disabled(!model.online || stopping != nil)
                }
            }.font(.subheadline.weight(.semibold))
        }.padding(.vertical, 4)
    }

    private func stop(_ target: StopTarget) {
        stopping = target.id
        Task {
            defer { stopping = nil; stopTarget = nil }
            do { try await data.stop(target.info, model) }
            catch { data.issue = error.localizedDescription }
        }
    }
}

/// One helper, live: what it is doing now, every step it took, its result, and a Stop button. Reads the newest card
/// each time the node pushes, so the steps grow while the sheet is open.
struct HelperDetailSheet: View {
    let member: HelperGroup.Member
    @ObservedObject var data: WorkspaceData
    @ObservedObject var model: ChatModel
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var stopping = false
    @State private var confirmStop = false

    private var raw: [String: Any] {
        model.liveHelpers.first { $0["id"] as? String == member.id } ?? member.raw
    }
    private var info: HelperInfo { HelperInfo(raw, projects: model.liveProjects) }
    private var steps: [String] {
        (raw["steps"] as? [[String: Any]] ?? []).compactMap { $0["text"] as? String }.filter { !$0.isEmpty }.map(HelperLine.plain)
    }

    var body: some View {
        let entry = Entry(raw: raw)
        let info = self.info
        ScrollViewReader { reader in
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack(spacing: 12) {
                        if info.owner.isEmpty { Mark(size: 40, busy: info.running) } else { ProjectTile(project: info.owner) }
                        VStack(alignment: .leading, spacing: 2) {
                            Text(entry.title).font(.title3.bold()).lineLimit(2)
                            HStack(spacing: 6) {
                                Circle().fill(info.waiting ? palette.colorForReview : (info.running ? palette.accent : palette.muted)).frame(width: 8, height: 8)
                                Text(info.status).font(.subheadline.weight(.semibold)).foregroundStyle(palette.muted)
                            }
                        }
                        Spacer()
                    }
                    let brief = entry["brief"]
                    if !brief.isEmpty {
                        Text(brief).font(.subheadline).foregroundStyle(palette.muted).lineLimit(6)
                    }
                    Text("STEPS").font(.caption2.weight(.bold)).foregroundStyle(palette.accent)
                    if steps.isEmpty {
                        Text(info.running ? "Starting. Steps appear here as they happen." : "No steps were logged.").font(.subheadline).foregroundStyle(palette.muted)
                    }
                    ForEach(Array(steps.enumerated()), id: \.offset) { index, text in
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            Group {
                                if index == steps.count - 1 && info.running { ProgressView().controlSize(.mini) }
                                else { Image(systemName: "checkmark.circle.fill").foregroundStyle(palette.accent).font(.caption) }
                            }.frame(width: 16)
                            Text(text).font(.footnote).foregroundStyle(palette.ink).frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .id(index)
                    }
                    let result = [entry["result"], entry["done"]].first { !$0.isEmpty } ?? ""
                    if !result.isEmpty {
                        Text("RESULT").font(.caption2.weight(.bold)).foregroundStyle(palette.accent).padding(.top, 4)
                        MessageContent(message: result, palette: palette) { text in Task { await model.send(text) } }
                            .padding(14).background(palette.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    }
                    HStack(spacing: 12) {
                        Button("Close") { dismiss() }.buttonStyle(.bordered).controlSize(.large)
                        if info.running {
                            Button(role: .destructive) {
                                confirmStop = true
                            } label: { Label("Stop", systemImage: "stop.circle") }
                                .buttonStyle(.borderedProminent).controlSize(.large)
                                .disabled(!model.online || stopping)
                                .accessibilityIdentifier("detail-stop")
                        }
                    }.padding(.top, 8)
                }
                .padding(22).frame(maxWidth: .infinity, alignment: .leading)
            }
            .onChange(of: steps.count) { _, count in if count > 0 { withAnimation { reader.scrollTo(count - 1, anchor: .bottom) } } }
        }
        .background(palette.canvas.ignoresSafeArea())
        .accessibilityIdentifier("helper-detail")
        .sheet(isPresented: $confirmStop) {
            StopHelperSheet(title: entry.title, palette: palette, busy: stopping, onKeep: { confirmStop = false }, onStop: {
                stopping = true
                Task {
                    defer { stopping = false }
                    do { try await data.stop(info, model); confirmStop = false; dismiss() }
                    catch { model.error = error.localizedDescription }
                }
            })
        }
    }
}
