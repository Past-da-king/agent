import AppIntents
import Foundation
import WidgetKit
#if canImport(UIKit)
import UIKit
#endif
#if canImport(UniformTypeIdentifiers)
import UniformTypeIdentifiers
#endif

// Buttons on the Hina widget suite. Each is a LiveActivityIntent, so the system runs it in the Agent app's own process
// (started in the background when it is closed) and the answer reaches the node at once. When it cannot, it waits in
// HomeStore.pending and the next sync sends it. Compiled into both Agent and AgentWidget.

enum SuiteReload {
    static func all() {
        WidgetCenter.shared.reloadAllTimelines()
    }
}

/// Approve or Decline a SAFE approval from the widget. A sends-as-you, money or delete approval is never answered here:
/// the widget shows "Review in Agent" for those, and this intent refuses them again in case the snapshot changed.
struct DecideIntent: AppIntent, LiveActivityIntent {
    static var title: LocalizedStringResource = "Answer an approval"
    static var description = IntentDescription("Approve or decline a safe request from the Hina widget.")
    static var isDiscoverable: Bool = false

    @Parameter(title: "Request") var rowID: String
    @Parameter(title: "Approve") var approve: Bool

    init() {}
    init(rowID: String, approve: Bool) {
        self.rowID = rowID
        self.approve = approve
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        guard let need = HomeStore.read().needs.first(where: { $0.id == rowID }), need.kind == "approval", need.safe else {
            return .result()
        }
        let item = HomeStore.Pending(kind: "decide", id: rowID, value: approve ? "approve" : "decline")
        HomeStore.queue(item)
        HomeStore.update { $0.needs.removeAll { $0.id == rowID } }
        SuiteReload.all()
        if let decide = SuiteActions.decide, await decide(rowID, approve) {
            HomeStore.settle(item)
        }
        return .result()
    }
}

/// One of a question's short answers, from the widget.
struct AnswerIntent: AppIntent, LiveActivityIntent {
    static var title: LocalizedStringResource = "Answer a question"
    static var description = IntentDescription("Pick an answer to Hina's question from the widget.")
    static var isDiscoverable: Bool = false

    @Parameter(title: "Question") var rowID: String
    @Parameter(title: "Answer") var option: String

    init() {}
    init(rowID: String, option: String) {
        self.rowID = rowID
        self.option = option
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        guard let need = HomeStore.read().needs.first(where: { $0.id == rowID }), need.kind == "question",
              need.options.contains(option) else { return .result() }
        let item = HomeStore.Pending(kind: "answer", id: rowID, value: option)
        HomeStore.queue(item)
        HomeStore.update { $0.needs.removeAll { $0.id == rowID } }
        SuiteReload.all()
        if let answer = SuiteActions.answer, await answer(rowID, option) {
            HomeStore.settle(item)
        }
        return .result()
    }
}

/// Tick a task off from the Today widget (the same path as Done on Hina Live).
struct ToggleTodoIntent: AppIntent, LiveActivityIntent {
    static var title: LocalizedStringResource = "Tick off a task"
    static var description = IntentDescription("Mark one of today's tasks done from the widget.")
    static var isDiscoverable: Bool = false

    @Parameter(title: "Task") var taskID: String

    init() {}
    init(taskID: String) { self.taskID = taskID }

    @MainActor
    func perform() async throws -> some IntentResult {
        PulseStore.markDone(taskID)
        HomeStore.update { snap in
            guard let index = snap.todos.firstIndex(where: { $0.id == taskID }), !snap.todos[index].done else { return }
            snap.todos[index].done = true
            snap.todosOpen = max(0, snap.todosOpen - 1)
            snap.doneToday += 1
        }
        SuiteReload.all()
        if let complete = PulseActions.complete, await complete(taskID) {
            PulseStore.setPending(PulseStore.pending.filter { $0 != taskID })
        }
        return .result()
    }
}

/// Copy a code from the Codes widget. Runs in the app (the phone is unlocked: a Home Screen tap needs that); the copy
/// stays on this iPhone and expires after a minute.
struct CopyCodeIntent: AppIntent, LiveActivityIntent {
    static var title: LocalizedStringResource = "Copy a code"
    static var description = IntentDescription("Copy an Authenticator code from the widget.")
    static var isDiscoverable: Bool = false

    @Parameter(title: "Account") var codeID: String

    init() {}
    init(codeID: String) { self.codeID = codeID }

    @MainActor
    func perform() async throws -> some IntentResult {
        guard let item = CodesStore.read()?.first(where: { $0.id == codeID }), let live = item.live(at: Date()) else {
            return .result()
        }
        #if canImport(UIKit) && canImport(UniformTypeIdentifiers)
        UIPasteboard.general.setItems([[UTType.plainText.identifier: live.code]],
                                      options: [.localOnly: true, .expirationDate: Date().addingTimeInterval(60)])
        #endif
        HomeStore.update { $0.copied = codeID; $0.copiedAt = Date() }
        WidgetCenter.shared.reloadTimelines(ofKind: SuiteKind.codes)
        return .result()
    }
}

/// Stay connected on or off from the Quick actions widget.
struct StayConnectedIntent: AppIntent, LiveActivityIntent {
    static var title: LocalizedStringResource = "Stay connected"
    static var description = IntentDescription("Keep Agent connected in the background, or stop.")
    static var isDiscoverable: Bool = false

    @Parameter(title: "On") var on: Bool

    init() {}
    init(on: Bool) { self.on = on }

    @MainActor
    func perform() async throws -> some IntentResult {
        SuiteStay.set(on)
        return .result()
    }
}

@MainActor
enum SuiteStay {
    static func set(_ on: Bool) {
        HomeStore.update { $0.stayConnected = on }
        if let setStay = SuiteActions.setStay {
            setStay(on)
        } else {
            HomeStore.queue(.init(kind: "stay", id: "stay", value: on ? "on" : "off"))
        }
        WidgetCenter.shared.reloadTimelines(ofKind: SuiteKind.quick)
        if #available(iOS 18.0, *) { ControlCenter.shared.reloadControls(ofKind: SuiteControlKind.stay) }
    }
}

enum SuiteControlKind {
    static let stay = "com.past9.agent.ios.control.stay"
    static let photo = "com.past9.agent.ios.control.photo"
    static let walk = "com.past9.agent.ios.control.walk"
}

/// The Control Center toggle's intent.
@available(iOS 18.0, *)
struct StayConnectedToggleIntent: SetValueIntent, LiveActivityIntent {
    static var title: LocalizedStringResource = "Stay connected"
    static var isDiscoverable: Bool = false

    @Parameter(title: "On") var value: Bool

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        SuiteStay.set(value)
        return .result()
    }
}

/// Opens Agent with his newest photo attached and the composer open.
@available(iOS 18.0, *)
struct ControlLastPhotoIntent: AppIntent {
    static var title: LocalizedStringResource = "Send last photo to Hina"
    static var description = IntentDescription("Open Agent with your newest photo attached.")
    static var openAppWhenRun: Bool = true
    static var isDiscoverable: Bool = false

    @MainActor
    func perform() async throws -> some IntentResult {
        UserDefaults.standard.set("agent://photo", forKey: "shortcutOpenURL")
        NotificationCenter.default.post(name: .init("openAgentURL"), object: "agent://photo")
        return .result()
    }
}

/// Opens Agent and asks Hina to walk him to his first saved place.
@available(iOS 18.0, *)
struct ControlWalkHomeIntent: AppIntent {
    static var title: LocalizedStringResource = "Walk home with Hina"
    static var description = IntentDescription("Start walking directions to your saved place.")
    static var openAppWhenRun: Bool = true
    static var isDiscoverable: Bool = false

    @MainActor
    func perform() async throws -> some IntentResult {
        let id = HomeStore.read().places.first?.id ?? ""
        let url = "agent://walk?id=\(id)"
        UserDefaults.standard.set(url, forKey: "shortcutOpenURL")
        NotificationCenter.default.post(name: .init("openAgentURL"), object: url)
        return .result()
    }
}
