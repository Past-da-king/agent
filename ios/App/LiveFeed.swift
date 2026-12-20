import AgentProtocol
import SwiftUI

/// What the agents are doing while a call runs: the main agent's new steps and every helper working for this call,
/// as a quiet feed under the status line. Tap an agent chip or a helper line for its live sheet.
struct CallAgentFeed: View {
    @ObservedObject var model: ChatModel
    @ObservedObject var call: LiveCall
    let palette: Palette
    @StateObject private var data = WorkspaceData()
    @State private var detail: HelperGroup.Member?

    struct Line: Identifiable {
        enum State { case running, done, failed, needsYou }
        let id: String
        let text: String
        let state: State
        let who: String
        let helper: String
    }

    private func first(_ text: String) -> String {
        String(text.split(separator: "\n").first { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.map(String.init)?
            .replacingOccurrences(of: "[*#`_]", with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces).prefix(160) ?? "")
    }

    private var members: [HelperGroup.Member] {
        let since = Double(call.startedAtMs)
        return HelperGroup.groups(model.liveHelpers, projects: model.liveProjects).flatMap(\.members).filter {
            $0.info.running || $0.info.waiting || ((($0.raw["startedAt"] as? NSNumber)?.doubleValue ?? 0) >= since && since > 0)
        }
    }

    private var lines: [Line] {
        var out: [Line] = []
        for row in model.rows where row.createdAt > call.startedAtMs && call.startedAtMs > 0 {
            let m = row.metadata
            if m["call"] as? Bool == true || m["live"] as? Bool == true { continue }
            switch row.kind {
            case "activity" where m["helper"] == nil: out.append(Line(id: "r" + row.id, text: ChatExtras.stepLabel(row.text), state: .done, who: "", helper: ""))
            case "question", "approval": if row.isPendingApproval || row.isPendingQuestion { out.append(Line(id: "r" + row.id, text: "Needs you: " + first(row.text), state: .needsYou, who: "", helper: "")) }
            case "notice" where m["error"] as? Bool == true: out.append(Line(id: "r" + row.id, text: first(row.text), state: .failed, who: "", helper: ""))
            default: break
            }
        }
        for member in members {
            let title = Entry(raw: member.raw).title
            if member.info.waiting { out.append(Line(id: "w" + member.id, text: "Needs you", state: .needsYou, who: title, helper: member.id)); continue }
            if member.info.running {
                for (i, step) in ((member.raw["steps"] as? [[String: Any]] ?? []).suffix(3)).enumerated() {
                    if let t = step["text"] as? String, !t.isEmpty { out.append(Line(id: "s\(member.id)-\(i)", text: first(t), state: .done, who: title, helper: member.id)) }
                }
                out.append(Line(id: "h" + member.id, text: first(member.info.latest.isEmpty ? "Working" : member.info.latest), state: .running, who: title, helper: member.id))
            } else {
                let failed = ["failed", "error"].contains((member.raw["state"] as? String ?? "").lowercased())
                out.append(Line(id: "h" + member.id, text: first(member.info.latest.isEmpty ? "Finished" : member.info.latest), state: failed ? .failed : .done, who: title, helper: member.id))
            }
        }
        return Array(out.suffix(30))
    }

    var body: some View {
        let lines = self.lines
        let members = self.members
        if !lines.isEmpty || !members.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                if !members.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(members) { member in
                                Button { detail = member } label: {
                                    HStack(spacing: 7) {
                                        if member.info.owner.isEmpty { Mark(size: 22, busy: member.info.running) } else { ProjectTile(project: member.info.owner, size: 22) }
                                        Text(Entry(raw: member.raw).title).font(.caption.weight(.semibold)).lineLimit(1).frame(maxWidth: 140, alignment: .leading)
                                        Circle().fill(member.info.waiting ? palette.colorForReview : (member.info.running ? palette.accent : palette.muted)).frame(width: 7, height: 7)
                                    }
                                    .padding(.leading, 6).padding(.trailing, 10).padding(.vertical, 6)
                                    .foregroundStyle(palette.ink).background(palette.surface, in: Capsule())
                                    .overlay(Capsule().strokeBorder(palette.line.opacity(0.55), lineWidth: 0.6))
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("call-agent-" + member.id)
                            }
                        }.padding(.horizontal, 20)
                    }
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 8) {
                        ForEach(lines) { line in
                            Button {
                                if let member = members.first(where: { $0.id == line.helper }) { detail = member }
                            } label: {
                                HStack(alignment: .firstTextBaseline, spacing: 8) {
                                    Group {
                                        switch line.state {
                                        case .running: ProgressView().controlSize(.mini)
                                        case .done: Image(systemName: "checkmark.circle.fill").foregroundStyle(palette.accent)
                                        case .failed: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(palette.danger)
                                        case .needsYou: Image(systemName: "hand.raised.fill").foregroundStyle(palette.colorForReview)
                                        }
                                    }.font(.caption).frame(width: 16)
                                    (Text(line.who.isEmpty ? "" : line.who + "  ").font(.caption.weight(.semibold)).foregroundColor(palette.accent)
                                        + Text(line.text).font(.footnote).foregroundColor(palette.muted))
                                        .lineLimit(2).multilineTextAlignment(.leading)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                }.contentShape(Rectangle())
                            }.buttonStyle(.plain).disabled(line.helper.isEmpty)
                        }
                    }.padding(.horizontal, 20)
                }
                .frame(maxHeight: 118)
            }
            .accessibilityIdentifier("call-agent-feed")
            .onReceive(model.$helperSnapshot) { data.receiveHelpers($0) }
            .sheet(item: $detail) { member in
                HelperDetailSheet(member: member, data: data, model: model, palette: palette)
                    .presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
            }
        }
    }
}
