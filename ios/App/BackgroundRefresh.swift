import AgentProtocol
import BackgroundTasks
import Foundation
import UserNotifications

/// Persisted cursor of seen/notified chat rows so Background App Refresh notifies only on genuinely new replies and approvals.
enum BackgroundCursor {
    private static let seenAtKey = "bg.lastSeenMessageAt"
    private static let notifiedKey = "bg.notifiedMessageIDs"
    private static let maxTrackedIDs = 200

    static var lastSeenAt: Int64 {
        get { Int64(UserDefaults.standard.double(forKey: seenAtKey)) }
        set {
            let current = lastSeenAt
            if newValue > current {
                UserDefaults.standard.set(Double(newValue), forKey: seenAtKey)
            }
        }
    }

    static var notifiedIDs: Set<String> {
        Set(UserDefaults.standard.stringArray(forKey: notifiedKey) ?? [])
    }

    static func markSeen(_ rows: [ChatRow]) {
        if let newest = rows.map(\.createdAt).max(), newest > 0 {
            lastSeenAt = newest
        }
        guard !rows.isEmpty else { return }
        var tracked = UserDefaults.standard.stringArray(forKey: notifiedKey) ?? []
        var existing = Set(tracked)
        for row in rows where !existing.contains(row.id) {
            tracked.append(row.id)
            existing.insert(row.id)
        }
        if tracked.count > maxTrackedIDs {
            tracked = Array(tracked.suffix(maxTrackedIDs))
        }
        UserDefaults.standard.set(tracked, forKey: notifiedKey)
    }

    static func markNotified(_ ids: [String]) {
        guard !ids.isEmpty else { return }
        var tracked = UserDefaults.standard.stringArray(forKey: notifiedKey) ?? []
        var existing = Set(tracked)
        for id in ids where !existing.contains(id) {
            tracked.append(id)
            existing.insert(id)
        }
        if tracked.count > maxTrackedIDs {
            tracked = Array(tracked.suffix(maxTrackedIDs))
        }
        UserDefaults.standard.set(tracked, forKey: notifiedKey)
    }
}

/// Manages iOS Background App Refresh (`BGAppRefreshTask`) to fetch new Hina replies and approval cards
/// and deliver local notifications even on free sideloaded builds.
@MainActor
final class BackgroundRefresh {
    static let taskIdentifier = "com.past9.agent.ios.refresh"
    static let shared = BackgroundRefresh()
    private var registered = false

    func register() {
        guard !registered else { return }
        registered = true
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.taskIdentifier, using: nil) { task in
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            Task { @MainActor in
                await BackgroundRefresh.shared.handle(refreshTask)
            }
        }
    }

    func scheduleNext() {
        #if targetEnvironment(simulator)
        return
        #else
        let request = BGAppRefreshTaskRequest(identifier: Self.taskIdentifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
        #endif
    }

    /// iOS gives a refresh about 30 seconds and then freezes the app. Everything is over, and closed, before that.
    private static let limit = 22.0
    private var work: Task<Bool, Never>?
    private var node: NodeClient?

    func handle(_ task: BGAppRefreshTask) async {
        scheduleNext()
        let work = Task { @MainActor () -> Bool in
            (try? await limited(Self.limit) { await self.fetchAndNotify() }) ?? false
        }
        self.work = work
        task.expirationHandler = {
            work.cancel()
            Task { @MainActor in self.dropNode("out of time") }
        }
        let ok = await work.value
        dropNode("out of time")
        if self.work == work { self.work = nil }
        task.setTaskCompleted(success: ok)
    }

    /// The app is on screen: a refresh still trying to connect must not stay beside the main link. One that is already
    /// talking finishes.
    func cancelUnfinished() {
        guard work != nil, node?.heardWithin(LinkAttempts.alive) != true else { return }
        work?.cancel()
        dropNode("the app was opened")
    }

    private func dropNode(_ why: String) {
        guard let node else { return }
        self.node = nil
        PhoneLog.link("refresh", node, "stopped, " + why)
        node.abort()
    }

    /// A short-lived link to the paired node (the answer-order winner), for work while the app is off screen:
    /// background refresh, and a wake-up answered from the alarm with the main link down. nil when not paired
    /// or unreachable. The caller closes it.
    func openNode() async -> NodeClient? {
        guard let saved = LinkStore.load(), !saved.isEmpty else { return nil }
        let ordered = PairedNode.sortedForAnswerOrder(saved)
        guard let primary = ordered.first else { return nil }

        let target: Link
        let urls = primary.orderedAddresses
        if urls.count > 1,
           case .reachable(let winner) = await NodeClient.probeReachable(urls, fingerprint: primary.fingerprint, timeout: 4) {
            target = Link(
                id: primary.id, address: winner, fingerprint: primary.fingerprint,
                pass: primary.pass, name: primary.name, deviceID: primary.deviceID,
                alternatives: urls.filter { $0 != winner },
                priority: primary.priority, pairedAt: primary.pairedAt
            )
        } else {
            target = primary
        }
        let node = NodeClient(link: target)
        do {
            try await node.connect(target)
            return node
        } catch {
            PhoneLog.link("off screen", node, "failed: " + error.localizedDescription)
            node.close()
            return nil
        }
    }

    /// Connects briefly to the paired node, pulls the newest chat snapshot, and posts local notifications
    /// for any new Hina replies or pending approval/question cards.
    func fetchAndNotify() async -> Bool {
        guard LinkStore.load()?.isEmpty == false else { return true }
        guard let node = await openNode() else { return false }
        guard !Task.isCancelled else { node.abort(); return false }
        self.node = node
        let ok = await fetch(from: node)
        if self.node === node {
            self.node = nil
            PhoneLog.link("refresh", node, "closed")
            await node.shut()
        }
        return ok
    }

    private func fetch(from node: NodeClient) async -> Bool {
        do {
            // Booked wake-ups made while the app was closed become real alarms now; answers given offline go out.
            await WakeCenter.shared.sync(with: node)
            await PulseWriter.shared.refresh(with: node)
            let page = try await node.call("data.list", ["chat_item", ["v": 2, "limit": 40]], timeoutSeconds: 8)
            guard let rawRows = page as? [[String: Any]] else { return false }
            let rows: [ChatRow] = rawRows.compactMap { obj in
                guard let data = try? JSONSerialization.data(withJSONObject: obj) else { return nil }
                return try? JSONDecoder().decode(ChatRow.self, from: data)
            }
            if BackgroundCursor.lastSeenAt == 0 {
                // First run: establish baseline without flooding old history.
                BackgroundCursor.markSeen(rows)
                return true
            }
            let agentName = UserDefaults.standard.string(forKey: "assistantName") ?? "Hina"
            let fresh = BackgroundDelta.extract(
                rows: rows,
                lastSeenAt: BackgroundCursor.lastSeenAt,
                notifiedIDs: BackgroundCursor.notifiedIDs,
                agentName: agentName
            )
            if !fresh.isEmpty {
                await postLocalNotifications(fresh)
                BackgroundCursor.markNotified(fresh.map(\.id))
            }
            if let newest = rows.map(\.createdAt).max() {
                BackgroundCursor.lastSeenAt = newest
            }
            return true
        } catch {
            return false
        }
    }

    private func postLocalNotifications(_ items: [BackgroundNotificationItem]) async {
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        guard settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional else { return }

        // Cap per-wake burst to at most 4 notifications so the Lock Screen stays clean.
        for item in items.suffix(4) {
            let content = UNMutableNotificationContent()
            content.title = item.title
            content.body = item.body
            content.sound = .default
            content.threadIdentifier = item.kind == "approval" ? "agent.approvals" : "agent.chat"
            content.userInfo = ["kind": item.kind, "rowId": item.id]
            if item.kind == "approval" {
                content.interruptionLevel = .timeSensitive
            }
            let request = UNNotificationRequest(
                identifier: "bg.\(item.kind).\(item.id)",
                content: content,
                trigger: nil
            )
            try? await center.add(request)
        }
    }
}
