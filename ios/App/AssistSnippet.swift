import AgentProtocol
import AppIntents
import Foundation
import SwiftUI

/// Executes a one-shot `Ask Hina` turn directly against the paired node from an App Intent
/// without launching or foregrounding the Agent app.
@MainActor
enum AssistRunner {
    static func ask(_ prompt: String, waitSeconds: Double = 18.0) async -> AssistOutcome {
        let agentName = UserDefaults.standard.string(forKey: "assistantName") ?? "Hina"
        let cleanPrompt = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanPrompt.isEmpty else {
            return AssistOutcome(
                agentName: agentName,
                prompt: "",
                reply: "Ask \(agentName) anything by voice or text.",
                spoken: "What would you like to ask \(agentName)?",
                status: .error
            )
        }

        guard let saved = LinkStore.load(), !saved.isEmpty else {
            return AssistOutcome(
                agentName: agentName,
                prompt: cleanPrompt,
                reply: "Open Agent and link your server first.",
                spoken: "Open Agent and pair your server first.",
                status: .offline
            )
        }

        let ordered = PairedNode.sortedForAnswerOrder(saved)
        guard let primary = ordered.first else {
            return AssistOutcome(
                agentName: agentName,
                prompt: cleanPrompt,
                reply: "No paired server found.",
                spoken: "No paired server is configured.",
                status: .offline
            )
        }

        let target: Link
        let urls = primary.orderedAddresses
        if urls.count > 1,
           case .reachable(let winner) = await NodeClient.probeReachable(urls, fingerprint: primary.fingerprint, timeout: 4) {
            target = Link(
                id: primary.id, address: winner, fingerprint: primary.fingerprint,
                pass: primary.pass, name: primary.name, deviceID: primary.deviceID,
                alternatives: urls.filter { $0 != winner },
                priority: primary.priority, pairedAt: primary.pairedAt
            )
        } else {
            target = primary
        }

        let node = NodeClient(link: target)
        defer { node.close() }

        let sendID = UUID().uuidString.lowercased()
        let sentAt = Int64(Date().timeIntervalSince1970 * 1000)

        @MainActor final class TurnCollector {
            var latestReplyText: String?
            var runFinished = false
            var ignoringIDs: Set<String> = []
        }
        let collector = TurnCollector()

        node.onEvent = { name, payload in
            if name == "agent:evt:data.changed",
               payload["entity"] as? String == "chat_item",
               payload["deleted"] as? Bool != true,
               let rawRow = payload["row"] as? [String: Any],
               let data = try? JSONSerialization.data(withJSONObject: rawRow),
               let row = try? JSONDecoder().decode(ChatRow.self, from: data) {
                if !collector.ignoringIDs.contains(row.id),
                   row.belongsToMain,
                   row.metadata["visibility"] as? String != "background",
                   ["agent", "voice_note", "approval", "question"].contains(row.kind),
                   row.createdAt >= sentAt - 1_000 {
                    let text = row.text.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !text.isEmpty {
                        collector.latestReplyText = text
                    }
                }
            } else if name == "agent:evt:chat.event",
                      ["", "main"].contains(payload["chat"] as? String ?? ""),
                      payload["type"] as? String == "run_finished" {
                collector.runFinished = true
            }
        }

        do {
            try await node.connect(target)

            if let existing = try? await node.call("data.list", ["chat_item", ["v": 2, "limit": 20]], timeoutSeconds: 4) as? [[String: Any]] {
                for obj in existing {
                    if let id = obj["id"] as? String { collector.ignoringIDs.insert(id) }
                }
            }

            let body: [String: Any] = [
                "sendId": sendID,
                "sentAt": sentAt,
                "fresh": false,
                "text": cleanPrompt,
                "chat": "main",
                "attachments": [Any]()
            ]
            guard let accepted = try await node.call("chat.sendOnce", [body], timeoutSeconds: 8) as? [String: Any],
                  accepted["accepted"] as? Bool == true else {
                return AssistOutcome(
                    agentName: agentName,
                    prompt: cleanPrompt,
                    reply: "Could not deliver your request to the node.",
                    spoken: "I couldn't reach your server just now.",
                    status: .error
                )
            }

            let deadline = Date().addingTimeInterval(waitSeconds)
            while Date() < deadline && !collector.runFinished {
                try? await Task.sleep(for: .milliseconds(250))
            }

            // One quick snapshot check if no live event captured the final text.
            if collector.latestReplyText == nil,
               let page = try? await node.call("data.list", ["chat_item", ["v": 2, "limit": 20]], timeoutSeconds: 4) as? [[String: Any]] {
                let decoded: [ChatRow] = page.compactMap { obj in
                    guard let data = try? JSONSerialization.data(withJSONObject: obj) else { return nil }
                    return try? JSONDecoder().decode(ChatRow.self, from: data)
                }
                if let row = AssistReplyFormatter.newestReply(in: decoded, after: sentAt, ignoringIDs: collector.ignoringIDs) {
                    collector.latestReplyText = row.text
                }
            }

            return AssistReplyFormatter.format(
                prompt: cleanPrompt,
                rawReply: collector.latestReplyText,
                agentName: agentName,
                stillWorking: !collector.runFinished && collector.latestReplyText == nil
            )
        } catch {
            return AssistOutcome(
                agentName: agentName,
                prompt: cleanPrompt,
                reply: "Offline: \(error.localizedDescription)",
                spoken: "I'm offline right now. Open Agent to reconnect.",
                status: .offline
            )
        }
    }
}

/// System overlay drawer card (`ShowsSnippetView`) styled like Ayanda's Android Assist Sheet:
/// Hina mascot, his chosen accent colour, rounded card, reply text, and interactive intent buttons.
struct AssistSnippetView: View {
    let outcome: AssistOutcome
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"

    private var palette: Palette {
        Palette(dark: scheme == .dark, colors: Accent.named(accent))
    }

    private var statusColor: Color {
        switch outcome.status {
        case .answered: return palette.accent
        case .working: return palette.colorForReview
        case .offline, .error: return palette.danger
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                Mark(size: 34, busy: outcome.status == .working)
                VStack(alignment: .leading, spacing: 2) {
                    Text(outcome.agentName)
                        .font(.headline)
                        .foregroundStyle(palette.ink)
                    HStack(spacing: 5) {
                        Circle()
                            .fill(statusColor)
                            .frame(width: 7, height: 7)
                        Text(outcome.status.label)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(palette.muted)
                    }
                }
                Spacer(minLength: 0)
            }

            if !outcome.prompt.isEmpty {
                Text(outcome.prompt)
                    .font(.caption.weight(.medium))
                    .foregroundStyle(palette.muted)
                    .lineLimit(2)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(palette.quiet, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            }

            Text(outcome.reply)
                .font(.body)
                .foregroundStyle(palette.ink)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("assist-snippet-reply")

            HStack(spacing: 10) {
                Button(intent: AskHinaIntent()) {
                    Label("Reply", systemImage: "mic.fill")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .foregroundStyle(palette.onAccent)
                        .background(palette.accent, in: Capsule())
                }
                .buttonStyle(.plain)

                Button(intent: OpenHinaChatIntent()) {
                    Label("Open in app", systemImage: "arrow.up.right.square")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .foregroundStyle(palette.ink)
                        .background(palette.quiet, in: Capsule())
                }
                .buttonStyle(.plain)
            }
        }
        .padding(16)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 22, style: .continuous)
                .strokeBorder(palette.line.opacity(0.45), lineWidth: 0.7)
        )
    }
}
