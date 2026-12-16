import ActivityKit
import Foundation

struct AgentActivity: ActivityAttributes {
    struct ContentState: Codable, Hashable { var started: Date }
}

struct LiveCallActivity: ActivityAttributes {
    var agentName: String
    struct ContentState: Codable, Hashable {
        var started: Date
        var status: String
        var muted: Bool
        var speaking: Bool
    }
}

enum SharedInbox {
    static var directory: URL? {
        #if SIDELOAD
        return nil
        #else
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.past9.agent.ios")?
            .appending(path: "Shared", directoryHint: .isDirectory)
        #endif
    }
}
