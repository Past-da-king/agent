import AppIntents
import Foundation
import WidgetKit

/// "Done" on the Hina Live widget. LiveActivityIntent makes the system run it in the app's own process
/// (launched in the background if needed), so the tick goes to the node without opening the app.
struct CompleteMoveIntent: AppIntent, LiveActivityIntent {
    static var title: LocalizedStringResource = "Mark task done"
    static var description = IntentDescription("Tick off the next thing on your list from the Hina widget.")
    static var isDiscoverable: Bool = false

    @Parameter(title: "Task") var taskID: String

    init() {}
    init(taskID: String) { self.taskID = taskID }

    @MainActor
    func perform() async throws -> some IntentResult {
        PulseStore.markDone(taskID)
        WidgetCenter.shared.reloadTimelines(ofKind: HinaLiveKind.kind)
        if let complete = PulseActions.complete, await complete(taskID) {
            PulseStore.setPending(PulseStore.pending.filter { $0 != taskID })
        }
        return .result()
    }
}

enum HinaLiveKind { static let kind = "HinaLive" }
