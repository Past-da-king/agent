import ActivityKit
import Foundation

struct AgentActivity: ActivityAttributes {
    struct ContentState: Codable, Hashable { var started: Date }
}

enum SharedInbox {
    static var directory: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.past9.agent.ios")?
            .appending(path: "Shared", directoryHint: .isDirectory)
    }
}
