import ActivityKit
import AgentProtocol
import AppIntents
import Foundation
import SwiftUI

/// System overlay assist drawer (`openAppWhenRun = false`): triggered from Back Tap, Siri, or Shortcuts,
/// prompts for voice or text input over whatever app is open, sends it to the node, speaks the answer,
/// and shows Hina's styled SnippetView with 'Reply' and 'Open in app' buttons without leaving the current app.
struct AskHinaIntent: AppIntent {
    static var title: LocalizedStringResource = "Ask Hina"
    static var description = IntentDescription("Ask Hina from an overlay over any app without opening Agent.")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "Message", requestValueDialog: IntentDialog("Ask Hina"))
    var message: String?

    init() {}

    init(message: String?) {
        self.message = message
    }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog & ShowsSnippetView {
        let query = (message ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else {
            throw $message.needsValueError(IntentDialog("What would you like to ask Hina?"))
        }

        let outcome = await AssistRunner.ask(query)
        return .result(
            dialog: IntentDialog(stringLiteral: outcome.spoken),
            view: AssistSnippetView(outcome: outcome)
        )
    }
}

/// Opens the Agent app directly into main chat (used by the 'Open in app' button inside the overlay snippet).
struct OpenHinaChatIntent: AppIntent {
    static var title: LocalizedStringResource = "Open Hina Chat"
    static var description = IntentDescription("Open your Hina conversation in Agent.")
    static var openAppWhenRun: Bool = true
    static var isDiscoverable: Bool = false

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        UserDefaults.standard.set(true, forKey: "shortcutOpenCompose")
        NotificationCenter.default.post(name: .init("composeIntent"), object: nil)
        return .result()
    }
}

struct TalkToHinaIntent: AppIntent {
    static var title: LocalizedStringResource = "Talk to Hina"
    static var description = IntentDescription("Start a live voice call with Hina.")
    static var openAppWhenRun: Bool = true

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        UserDefaults.standard.set(true, forKey: "shortcutStartCall")
        NotificationCenter.default.post(name: .init("startLiveCallIntent"), object: nil)
        return .result()
    }
}

struct ShowCodesIntent: AppIntent {
    static var title: LocalizedStringResource = "Show codes"
    static var description = IntentDescription("Open Authenticator in Agent.")
    static var openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        UserDefaults.standard.set(true, forKey: "shortcutShowAuthenticator")
        NotificationCenter.default.post(name: .init("showAuthenticatorIntent"), object: nil)
        return .result()
    }
}

struct AgentShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: ShowCodesIntent(),
            phrases: ["Show codes in \(.applicationName)"],
            shortTitle: "Show codes",
            systemImageName: "lock.shield"
        )
        AppShortcut(
            intent: StartLiveLocationIntent(),
            phrases: ["Share live location in \(.applicationName)"],
            shortTitle: "Share live location",
            systemImageName: "location.fill"
        )
        AppShortcut(
            intent: StopLiveLocationIntent(),
            phrases: ["Stop sharing location in \(.applicationName)"],
            shortTitle: "Stop sharing location",
            systemImageName: "location.slash"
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
    }
}

@MainActor
enum WorkingActivity {
    /// The generic "Agent is working" pill is retired: the helper activity says what is happening, and a second pill
    /// under it rendered empty. This only ends any left over from older builds.
    static func update(_ thinking: Bool) async {
        #if !SIDELOAD
        for item in Activity<AgentActivity>.activities { await item.end(nil, dismissalPolicy: .immediate) }
        #endif
    }

    /// On launch: end every activity nothing is driving any more (stale or ended state, duplicates).
    static func endStale() async {
        #if !SIDELOAD
        for item in Activity<AgentActivity>.activities { await item.end(nil, dismissalPolicy: .immediate) }
        for item in Activity<HelperRunActivity>.activities.dropFirst() { await item.end(nil, dismissalPolicy: .immediate) }
        for item in Activity<LiveCallActivity>.activities { await item.end(nil, dismissalPolicy: .immediate) }
        for item in Activity<LiveLocationActivity>.activities where item.activityState != .active || item.content.staleDate.map({ $0 < Date() }) == true {
            await item.end(nil, dismissalPolicy: .immediate)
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
