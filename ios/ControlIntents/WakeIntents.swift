import AppIntents
import Foundation
#if canImport(AlarmKit)
import AlarmKit
#endif

/// Answers from the alarm UI (AlarmKit stop / secondary buttons, the alarm Live Activity) run in the app's process.
/// The app installs the handler at launch (WakeCenter); until then answers wait in a small queue it reads on start.
enum WakeHook {
    @MainActor static var handler: ((String, String) async -> Void)?
    static let queueKey = "wake.intentQueue"

    @MainActor static func perform(_ id: String, _ answer: String) async {
        guard !id.isEmpty else { return }
        if let handler {
            await handler(id, answer)
            return
        }
        var queue = UserDefaults.standard.stringArray(forKey: queueKey) ?? []
        queue.append(answer + "|" + id)
        UserDefaults.standard.set(Array(queue.suffix(40)), forKey: queueKey)
    }
}

/// I'm on it (the alarm's stop) and Snooze: answered without opening Agent.
struct WakeAnswerIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Answer a wake-up"
    static var isDiscoverable: Bool = false

    @Parameter(title: "Wake-up") var wakeID: String
    @Parameter(title: "Answer") var answer: String

    init() {}
    init(wakeID: String, answer: String) {
        self.wakeID = wakeID
        self.answer = answer
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        await WakeHook.perform(wakeID, answer)
        return .result()
    }
}

/// Open: answers it and opens what it points at (a meeting link), in Agent.
struct WakeOpenIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Open a wake-up"
    static var isDiscoverable: Bool = false
    static var openAppWhenRun: Bool = true

    @Parameter(title: "Wake-up") var wakeID: String

    init() {}
    init(wakeID: String) { self.wakeID = wakeID }

    @MainActor
    func perform() async throws -> some IntentResult {
        await WakeHook.perform(wakeID, "open")
        return .result()
    }
}

#if canImport(AlarmKit)
/// What the alarm's Live Activity shows next to the system alarm UI.
@available(iOS 26.0, *)
struct WakeAlarmMetadata: AlarmMetadata {
    var wakeID: String
    var severity: String
    var title: String
    var whatToDo: String
    var hasLink: Bool
}
#endif
