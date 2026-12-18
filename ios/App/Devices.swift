import SwiftUI
import AgentProtocol
import UserNotifications

/// A wake-up row for the Wake-ups screen (WakeCenter owns the rules and the alarms).
struct Wake: Identifiable {
    let id, title, action, severity: String
    let at: Date
    init(_ item: WakeItem) {
        id = item.id; title = WakeRules.shownTitle(item); action = item.whatToDo; severity = item.severity; at = item.ringAt
    }
}

struct NodeList: View {
    @ObservedObject var model: ChatModel
    let method: String
    @State private var names: [String] = []
    @State private var problem: String?
    @State private var loaded = false
    var body: some View {
        List {
            if let problem { Text(problem) }
            else if !loaded { ProgressView() }
            else if names.isEmpty { Text("No entries") }
            ForEach(names.indices, id: \.self) { i in Text(names[i]) }
        }.task {
            do {
                let value = try await model.request(method, [])
                let entries = value as? [[String: Any]] ?? (value as? [String: Any])?["devices"] as? [[String: Any]]
                guard let entries else { throw WireError.invalidResponse }
                names = entries.compactMap { $0["name"] as? String }
                loaded = true
            } catch { problem = error.localizedDescription }
        }
    }
}
