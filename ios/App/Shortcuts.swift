import ActivityKit
import AppIntents
import Foundation

struct AskHinaIntent: AppIntent {
    static var title: LocalizedStringResource = "Ask Hina"
    static var description = IntentDescription("Open Agent to message Hina.")
    static var openAppWhenRun = true
    @Parameter(title: "Message") var message: String?

    @MainActor func perform() async throws -> some IntentResult {
        let trimmed = (message ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty {
            UserDefaults.standard.set(trimmed, forKey: "shortcutDraft")
        }
        NotificationCenter.default.post(name: .init("composeIntent"), object: nil)
        return .result()
    }
}

struct TalkToHinaIntent: AppIntent {
    static var title: LocalizedStringResource = "Talk to Hina"
    static var description = IntentDescription("Start a live voice call with Hina.")
    static var openAppWhenRun = true

    @MainActor func perform() async throws -> some IntentResult {
        UserDefaults.standard.set(true, forKey: "shortcutStartCall")
        NotificationCenter.default.post(name: .init("startLiveCallIntent"), object: nil)
        return .result()
    }
}

struct AgentShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: TalkToHinaIntent(),
            phrases: [
                "Talk to Hina in \(.applicationName)",
                "Call Hina in \(.applicationName)",
                "Call \(.applicationName)"
            ],
            shortTitle: "Talk to Hina",
            systemImageName: "phone.fill"
        )
        AppShortcut(
            intent: AskHinaIntent(),
            phrases: [
                "Ask Hina in \(.applicationName)",
                "Ask \(.applicationName)",
                "Write to \(.applicationName)"
            ],
            shortTitle: "Ask Hina",
            systemImageName: "waveform"
        )
    }
}

@MainActor
enum WorkingActivity {
    static func update(_ thinking: Bool) async {
        #if !SIDELOAD
        let active = Activity<AgentActivity>.activities
        if !thinking {
            for item in active { await item.end(nil, dismissalPolicy: .immediate) }
        } else if active.isEmpty && ActivityAuthorizationInfo().areActivitiesEnabled {
            let state = AgentActivity.ContentState(started: Date())
            _ = try? Activity.request(
                attributes: AgentActivity(),
                content: ActivityContent(state: state, staleDate: Date().addingTimeInterval(900)),
                pushType: nil
            )
        }
        #endif
    }
}

@MainActor
enum LiveCallActivityController {
    static func sync(active: Bool, agentName: String, status: String, muted: Bool, speaking: Bool, started: Date) {
        #if !SIDELOAD
        Task {
            let existing = Activity<LiveCallActivity>.activities
            if !active {
                for item in existing {
                    await item.end(nil, dismissalPolicy: .immediate)
                }
                return
            }
            let state = LiveCallActivity.ContentState(
                started: started,
                status: status.isEmpty ? "Live" : status,
                muted: muted,
                speaking: speaking
            )
            let content = ActivityContent(state: state, staleDate: Date().addingTimeInterval(3600))
            if let current = existing.first {
                await current.update(content)
            } else if ActivityAuthorizationInfo().areActivitiesEnabled {
                _ = try? Activity.request(
                    attributes: LiveCallActivity(agentName: agentName),
                    content: content,
                    pushType: nil
                )
            }
        }
        #endif
    }
}
