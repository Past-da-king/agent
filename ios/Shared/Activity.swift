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

struct LiveLocationActivity: ActivityAttributes {
    var reason: String
    struct ContentState: Codable, Hashable {
        var started: Date
        var ends: Date
        var speedKmh: Double?
        var accuracy: Double?
        var sent: Int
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
