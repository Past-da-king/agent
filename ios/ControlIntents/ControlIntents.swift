import AppIntents
import Foundation

/// Control Center intents compiled into both `Agent` and `AgentWidget`.
/// `isDiscoverable = false` keeps Shortcuts / Siri / Back Tap cleanly focused on the main app's
/// `AskHinaIntent` (which runs as a system overlay drawer without opening Agent) and `TalkToHinaIntent`.
@available(iOS 18.0, *)
struct ControlTalkToHinaIntent: AppIntent {
    static var title: LocalizedStringResource = "Talk to Hina"
    static var description = IntentDescription("Start a live voice call with Hina from Control Center.")
    static var openAppWhenRun: Bool = true
    static var isDiscoverable: Bool = false

    @MainActor
    func perform() async throws -> some IntentResult {
        UserDefaults.standard.set(true, forKey: "shortcutStartCall")
        NotificationCenter.default.post(name: .init("startLiveCallIntent"), object: nil)
        return .result()
    }
}

@available(iOS 18.0, *)
struct ControlAskHinaIntent: AppIntent {
    static var title: LocalizedStringResource = "Ask Hina"
    static var description = IntentDescription("Open Agent to message Hina from Control Center.")
    static var openAppWhenRun: Bool = true
    static var isDiscoverable: Bool = false

    @MainActor
    func perform() async throws -> some IntentResult {
        UserDefaults.standard.set(true, forKey: "shortcutOpenCompose")
        NotificationCenter.default.post(name: .init("composeIntent"), object: nil)
        return .result()
    }
}
