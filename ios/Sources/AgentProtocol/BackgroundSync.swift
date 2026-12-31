import Foundation

/// A local notification candidate discovered during Background App Refresh or foreground catch-up.
public struct BackgroundNotificationItem: Equatable, Sendable {
    public let id: String
    public let kind: String
    public let title: String
    public let body: String
    public let createdAt: Int64

    public init(id: String, kind: String, title: String, body: String, createdAt: Int64) {
        self.id = id
        self.kind = kind
        self.title = title
        self.body = body
        self.createdAt = createdAt
    }
}

/// Pure delta extractor for Background App Refresh local notifications (Hina replies & pending approvals/questions).
public enum BackgroundDelta {
    public static func extract(
        rows: [ChatRow],
        lastSeenAt: Int64,
        notifiedIDs: Set<String>,
        agentName: String
    ) -> [BackgroundNotificationItem] {
        let sender = agentName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Hina" : agentName
        var items: [BackgroundNotificationItem] = []

        let sorted = rows.sorted { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
        for row in sorted {
            guard !notifiedIDs.contains(row.id) else { continue }
            guard row.createdAt > lastSeenAt else { continue }
            if row.metadata["visibility"] as? String == "background" && !row.isPendingApproval && !row.isPendingQuestion {
                continue
            }

            if row.isPendingApproval {
                let preview = cleanPreview(row.text, fallback: "Tap to review an approval request.")
                items.append(BackgroundNotificationItem(
                    id: row.id,
                    kind: "approval",
                    title: "Approval needed",
                    body: preview,
                    createdAt: row.createdAt
                ))
            } else if row.isPendingQuestion {
                let preview = cleanPreview(row.text, fallback: "Tap to answer.")
                items.append(BackgroundNotificationItem(
                    id: row.id,
                    kind: "question",
                    title: "\(sender) has a question",
                    body: preview,
                    createdAt: row.createdAt
                ))
            } else if let answer = Give.answer(row), row.belongsToMain {
                items.append(BackgroundNotificationItem(
                    id: row.id,
                    kind: "reply",
                    title: answer.name,
                    body: cleanPreview(row.text, fallback: "Sent a new message."),
                    createdAt: row.createdAt
                ))
            } else if (row.kind == "agent" || row.kind == "voice_note") && row.belongsToMain {
                let fallback = row.kind == "voice_note" ? "Sent a voice note." : "Sent a new message."
                let preview = cleanPreview(row.text, fallback: fallback)
                items.append(BackgroundNotificationItem(
                    id: row.id,
                    kind: "reply",
                    title: sender,
                    body: preview,
                    createdAt: row.createdAt
                ))
            }
        }
        return items
    }

    public static func cleanPreview(_ text: String, fallback: String) -> String {
        // Strip openui-lang blocks so notifications read as clean human prose.
        let proseParts = OpenUI.sections(text).compactMap { section -> String? in
            if case .text(let value) = section { return value }
            return nil
        }
        let joined = proseParts.joined(separator: " ")
            .replacingOccurrences(of: "```[\\s\\S]*?```", with: " [code] ", options: .regularExpression)
            .replacingOccurrences(of: "[*_`#>]+", with: "", options: .regularExpression)
            .replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !joined.isEmpty else { return fallback }
        if joined.count <= 160 { return joined }
        return String(joined.prefix(157)) + "..."
    }
}

/// Capability gate for APNs remote push registration.
/// Disabled on free sideload builds; switches on automatically when signed with paid Apple Developer APNs capability.
public enum PushCapabilityGate {
    public static func isEnabled(isSideloadBuild: Bool, infoPlistAPNsEnabled: Bool) -> Bool {
        !isSideloadBuild && infoPlistAPNsEnabled
    }
}
