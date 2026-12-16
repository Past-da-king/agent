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
                Image(systemName: symbol).font(.system(size:size * 0.53, weight:.medium))
            } else if let character = badge.glyph.first, !character.isLetter && !character.isNumber && character != "-" {
                Text(String(character)).font(.system(size: size * 0.56))
            } else {
                Text(String((project["name"] as? String ?? "P").prefix(1)).uppercased()).font(.headline)
            }
        }.foregroundStyle(accent.color(false,1)).frame(width:size,height:size)
            .clipShape(RoundedRectangle(cornerRadius:size * 0.28)).accessibilityHidden(true)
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
                    else { ProjectTile(project:group.owner) }
                    VStack(alignment:.leading, spacing:3) {
                        Text(group.name).font(.headline)
                        Text("\(group.running) running").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Image(systemName:expanded ? "chevron.up" : "chevron.down").font(.caption.bold()).foregroundStyle(.secondary)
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
                NavigationLink { EntryDetail(area:.helpers, item:entry, chat:$chat) } label: {
                    Label("Open", systemImage:"arrow.up.right").frame(minHeight:44)
                }.buttonStyle(.borderless)
                Spacer()
                if info.running {
                    Button(role:.destructive) {
                        stopping = member.id
                        Task {
                            defer { stopping = nil }
                            do { try await data.stop(info, model) }
                            catch { data.issue = error.localizedDescription }
                        }
                    } label: { Label("Stop",systemImage:"stop.circle").frame(minHeight:44) }
                        .buttonStyle(.borderless).accessibilityIdentifier("stop-" + member.id).disabled(!model.online || stopping != nil)
                }
            }.font(.subheadline.weight(.semibold))
        }.padding(.vertical,4)
    }
}
