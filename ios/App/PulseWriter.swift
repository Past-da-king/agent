import ActivityKit
import AgentProtocol
import Foundation
import UIKit
import WidgetKit

/// Writes the Hina Live snapshot for the widget, drives the helper Live Activity, and sends widget ticks to the node.
/// Fed by every helpers.cards update (push or fetch) and by Background App Refresh.
@MainActor
final class PulseWriter {
    static let shared = PulseWriter()
    private var tasks: [[String: Any]] = []
    private var tasksAt = Date.distantPast
    private var lastWritten: PulseSnapshot?
    private var fetching = false
    /// Open approval and question cards for him, read from the chat rows: the one source of "waiting for you".
    private var needs: Int?
    private var currentNeeds: Int { needs ?? PulseStore.read().needs ?? 0 }

    /// The chat rows changed: an approval or question was answered, expired or arrived.
    func rowsChanged(_ model: ChatModel) {
        guard !model.fixture else { return }
        HomeWriter.shared.rowsChanged(model.rows)
        let open = model.rows.filter { $0.isPendingApproval || $0.isPendingQuestion }.count
        guard open != needs else {
            HomeWriter.shared.publish(tasks: tasks, online: model.online, needCount: open)
            return
        }
        needs = open
        publish(cards: model.liveHelpers, projects: model.liveProjects, online: model.online)
    }

    /// Called once at launch: lets a widget Done button reach the node from the app's process.
    static func install() {
        PulseActions.complete = { id in await PulseWriter.shared.complete(id) }
    }

    func helpersChanged(_ model: ChatModel) {
        guard !model.fixture else { return }
        needs = model.rows.filter { $0.isPendingApproval || $0.isPendingQuestion }.count
        HomeWriter.shared.rowsChanged(model.rows)
        publish(cards: model.liveHelpers, projects: model.liveProjects, online: model.online)
        guard model.online else { return }
        Task { await self.sync(model) }
    }

    /// Foreground path: flush widget ticks, then refresh his tasks at most every five minutes.
    private func sync(_ model: ChatModel) async {
        guard !fetching else { return }
        fetching = true
        defer { fetching = false }
        await HomeWriter.shared.flushPending { method, args in (try? await model.request(method, args)) != nil }
        for id in PulseStore.pending {
            if (try? await model.request("data.upsert", ["task", ["id": id, "status": "done"]])) != nil {
                PulseStore.setPending(PulseStore.pending.filter { $0 != id })
            }
        }
        guard Date().timeIntervalSince(tasksAt) > 300 else { return }
        if let rows = try? await model.request("data.list", ["task"]) as? [[String: Any]] {
            tasks = rows
            tasksAt = Date()
            publish(cards: model.liveHelpers, projects: model.liveProjects, online: model.online)
        }
    }

    /// Background path: a short-lived node link from Background App Refresh.
    func refresh(with node: NodeClient) async {
        await HomeWriter.shared.flushPending { method, args in (try? await node.call(method, args, timeoutSeconds: 6)) != nil }
        for id in PulseStore.pending {
            if (try? await node.call("data.upsert", ["task", ["id": id, "status": "done"]], timeoutSeconds: 6)) != nil {
                PulseStore.setPending(PulseStore.pending.filter { $0 != id })
            }
        }
        let snap = try? await node.call("helpers.cards", [], timeoutSeconds: 6) as? [String: Any]
        if let rows = try? await node.call("data.list", ["task"], timeoutSeconds: 6) as? [[String: Any]] {
            tasks = rows
            tasksAt = Date()
        }
        let cards = snap?["cards"] as? [[String: Any]] ?? []
        publish(cards: cards, projects: lastProjects, online: snap != nil)
    }

    private var lastProjects: [[String: Any]] = []

    private func complete(_ id: String) async -> Bool {
        guard let node = await BackgroundRefresh.shared.openNode() else { return false }
        defer { node.close() }
        let ok = (try? await node.call("data.upsert", ["task", ["id": id, "status": "done"]], timeoutSeconds: 8)) != nil
        if ok {
            tasks = tasks.map { ($0["id"] as? String) == id ? $0.merging(["status": "done"]) { $1 } : $0 }
        }
        return ok
    }

    private func publish(cards: [[String: Any]], projects: [[String: Any]], online: Bool) {
        if !projects.isEmpty { lastProjects = projects }
        let openNeeds = currentNeeds
        let helpers: [PulseSnapshot.Helper] = HelperGroup.groups(cards, projects: projects.isEmpty ? lastProjects : projects)
            .flatMap(\.members)
            .filter { $0.info.running || $0.info.waiting }
            .map { member in
                let raw = member.raw
                let icon = member.info.owner["icon"] as? [String: Any]
                // This run's start: a helper's own start, a project chat's current burst of work (never the chat's birth).
                let started = member.info.since
                let title = ["label", "title", "brief", "id"].compactMap { raw[$0] as? String }.first { !$0.isEmpty } ?? "Helper"
                return PulseSnapshot.Helper(
                    id: member.id, title: HelperLine.title(title), line: HelperLine.line(latest: member.info.latest, waiting: member.info.waiting && openNeeds > 0, started: started),
                    project: member.info.owner["name"] as? String ?? "",
                    color: icon?["color"] as? String ?? member.info.owner["color"] as? String ?? "",
                    started: started, waiting: member.info.waiting && openNeeds > 0)
            }
            .sorted { a, b in a.waiting != b.waiting ? a.waiting : (a.started ?? .distantFuture) < (b.started ?? .distantFuture) }

        let done = Set(PulseStore.pending)
        let open = tasks.filter {
            ($0["status"] as? String ?? "todo") != "done" && ($0["owner"] as? String ?? "user") != "agent"
                && !done.contains($0["id"] as? String ?? "")
        }
        func due(_ row: [String: Any]) -> Date? {
            (row["dueAt"] as? NSNumber).map { Date(timeIntervalSince1970: $0.doubleValue / 1000) }
        }
        // Next move: the soonest due task, else the oldest open one.
        let next = open.min { (due($0) ?? .distantFuture, ($0["createdAt"] as? NSNumber)?.doubleValue ?? 0)
            < (due($1) ?? .distantFuture, ($1["createdAt"] as? NSNumber)?.doubleValue ?? 0) }

        HomeWriter.shared.publish(tasks: tasks, online: online, needCount: openNeeds)
        let previous = PulseStore.read()
        var snap = PulseSnapshot(
            updated: Date(), online: online,
            agentName: UserDefaults.standard.string(forKey: "assistantName") ?? "Hina",
            helpers: Array(helpers.prefix(8)),
            move: next.flatMap { row in
                guard let id = row["id"] as? String, let title = row["title"] as? String, !title.isEmpty else { return nil }
                return PulseSnapshot.Move(id: id, title: title, due: due(row))
            } ?? (tasks.isEmpty ? previous.move : nil),
            movesLeft: tasks.isEmpty ? previous.movesLeft : open.count,
            lastDone: previous.lastDone, doneAt: previous.doneAt, needs: openNeeds)
        // A helper that was running and is gone now has landed: Hina smiles for a while.
        let finished = previous.running.filter { old in !helpers.contains { $0.id == old.id } }
        if let landed = finished.first {
            snap.lastDone = landed.title
            snap.doneAt = Date()
        }
        var compare = snap; compare.updated = lastWritten?.updated ?? snap.updated
        guard compare != lastWritten else { return }
        lastWritten = snap
        PulseStore.write(snap)
        WidgetCenter.shared.reloadTimelines(ofKind: HinaLiveKind.kind)
        for kind in [SuiteKind.now, SuiteKind.agents] { WidgetCenter.shared.reloadTimelines(ofKind: kind) }
        updateActivity(snap)
    }

    /// Elastic (round 2): the island stretches with the lead job, splits a bud off when a second helper runs in
    /// parallel, squeezes amber when something needs him and flashes mint when the job lands. Only real state
    /// changes are pushed. The system owns every spring; nothing ticks.
    private func updateActivity(_ snap: PulseSnapshot) {
        #if !SIDELOAD
        let active = Activity<HelperRunActivity>.activities
        let leadActivity = active.first { $0.content.state.bud != true }
        let budActivity = active.first { $0.content.state.bud == true }
        let enabled = ActivityAuthorizationInfo().areActivitiesEnabled
            && (UserDefaults.standard.object(forKey: "helperLiveActivity") as? Bool ?? true)

        guard let lead = snap.longest ?? snap.waiting.first else {
            // Landed: keep the last activity a moment longer with a mint aura, then let the system fade it.
            if let done = snap.lastDone, let doneAt = snap.doneAt, Date().timeIntervalSince(doneAt) < 20 * 60, let current = leadActivity {
                let state = HelperRunActivity.ContentState(
                    title: done, line: "Landed", started: doneAt, running: 0, waiting: 0, color: "", mood: PulseSnapshot.Mood.happy.rawValue)
                let content = ActivityContent(state: state, staleDate: doneAt.addingTimeInterval(20 * 60))
                Task {
                    await current.update(content)
                    for extra in active where extra.id != current.id { await extra.end(nil, dismissalPolicy: .immediate) }
                }
            } else {
                Task { for item in active { await item.end(nil, dismissalPolicy: .after(Date().addingTimeInterval(60))) } }
            }
            return
        }
        // Never start an activity without something to say.
        guard !lead.title.isEmpty, !lead.line.isEmpty else { return }
        let mood = snap.mood()
        var state = HelperRunActivity.ContentState(
            title: lead.title, line: lead.line, started: lead.started ?? Date(),
            running: snap.running.count, waiting: snap.needs ?? 0, color: lead.color,
            mood: mood == .sleep ? nil : mood.rawValue)
        let other = snap.running.first { $0.id != lead.id }
        if let other {
            state.otherTitle = other.title
            state.otherLine = other.line
            state.otherStarted = other.started
        }
        // Reduce Motion: no split; the count stays in the pill (the expanded view still lists both).
        let bud = UIAccessibility.isReduceMotionEnabled ? nil : other
        let content = ActivityContent(state: state, staleDate: Date().addingTimeInterval(30 * 60))
        Task {
            if let current = leadActivity {
                await current.update(content)
            } else if enabled {
                _ = try? Activity.request(attributes: HelperRunActivity(), content: content, pushType: nil)
            }
            if let bud, !bud.title.isEmpty, !bud.line.isEmpty {
                let budState = HelperRunActivity.ContentState(
                    title: bud.title, line: bud.line, started: bud.started ?? Date(), running: 1, waiting: 0,
                    color: bud.color, mood: PulseSnapshot.Mood.busy.rawValue, bud: true)
                let budContent = ActivityContent(state: budState, staleDate: Date().addingTimeInterval(30 * 60))
                if let existing = budActivity {
                    await existing.update(budContent)
                } else if enabled {
                    _ = try? Activity.request(attributes: HelperRunActivity(), content: budContent, pushType: nil)
                }
            } else if let budActivity {
                await budActivity.end(nil, dismissalPolicy: .immediate)
            }
            for extra in active where extra.id != leadActivity?.id && extra.id != budActivity?.id {
                await extra.end(nil, dismissalPolicy: .immediate)
            }
        }
        #endif
    }
}
