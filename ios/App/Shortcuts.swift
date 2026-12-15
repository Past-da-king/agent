import ActivityKit
import AppIntents
import Foundation

struct AskAgentIntent: AppIntent {
    static var title: LocalizedStringResource = "Ask Agent"
    static var description = IntentDescription("Prepare a message in Agent for review.")
    static var openAppWhenRun = true
    @Parameter(title: "Message") var message: String
    @MainActor func perform() async throws -> some IntentResult {
        UserDefaults.standard.set(message, forKey: "shortcutDraft")
        NotificationCenter.default.post(name: .init("composeIntent"), object: nil)
        return .result()
    }
}
struct AgentShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: AskAgentIntent(), phrases: ["Ask \(.applicationName)", "Write to \(.applicationName)"],
                    shortTitle: "Ask Agent", systemImageName: "waveform")
    }
}

@MainActor
enum WorkingActivity {
    static func update(_ thinking: Bool) async {
        let active = Activity<AgentActivity>.activities
        if !thinking {
            for item in active { await item.end(nil, dismissalPolicy: .immediate) }
        } else if active.isEmpty && ActivityAuthorizationInfo().areActivitiesEnabled {
            let state = AgentActivity.ContentState(started: Date())
            _ = try? Activity.request(attributes: AgentActivity(), content: ActivityContent(state: state, staleDate: Date().addingTimeInterval(900)), pushType: nil)
        }
    }
}
