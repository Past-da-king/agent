import ActivityKit
import AgentProtocol
import AppIntents
import SwiftUI
import UIKit
import UserNotifications
#if canImport(AlarmKit)
import AlarmKit
#endif

/// Wake-ups on the iPhone (Build 15). The node sends the live wakes (`wakeups.changed`, `wakeups.list`); this
/// decides for itself, with the same rules as Android and the desktop, when this phone rings, and books every ring
/// ahead as a real AlarmKit alarm (iOS 26) so it fires through Silent and Focus with the app closed or the link
/// down. Without AlarmKit it books time-sensitive notifications with sound, repeated every 30 s until answered.
/// Answers (I'm on it, Snooze, Open) go back through `wakeups.ack` / `wakeups.snooze`, so one answer stops every
/// device; answers given offline wait in a queue and go out on the next link.
@MainActor
final class WakeCenter: ObservableObject {
    static let shared = WakeCenter()

    enum AlarmAccess: String { case allowed, denied, notAsked, unavailable }

    private struct Booking: Codable, Equatable {
        var at: Double
        var mode: String // alarm, notify, quiet
        var link: Bool
    }

    private struct PendingAnswer: Codable, Equatable {
        var id: String
        var kind: String // ack, snooze
        var minutes: Int
    }

    @Published private(set) var snapshot: WakeSnapshotData
    /// Ringing on this phone right now, loudest first.
    @Published private(set) var ringing: [WakeItem] = []
    @Published private(set) var access: AlarmAccess = .unavailable
    @Published var explainer = false

    weak var model: ChatModel?
    private var answered: Set<String>
    private var pending: [PendingAnswer]
    private var booked: [String: Booking]
    private var seenSent = Set<String>()
    private var ticker: Task<Void, Never>?
    private var reconciling: Task<Void, Never>?
    private let store = UserDefaults.standard
    private let fixture = ProcessInfo.processInfo.arguments.contains("--ui-fixture")

    private init() {
        snapshot = Self.read(WakeSnapshotData.self, "wake.snapshot") ?? .empty
        answered = Set(Self.read([String].self, "wake.answered") ?? [])
        pending = Self.read([PendingAnswer].self, "wake.pending") ?? []
        booked = Self.read([String: Booking].self, "wake.booked") ?? [:]
        if fixture {
            snapshot = .empty; answered = []; pending = []; booked = [:]
        }
        WakeHook.handler = { id, answer in await WakeCenter.shared.answer(id, answer) }
        let queued = store.stringArray(forKey: WakeHook.queueKey) ?? []
        store.removeObject(forKey: WakeHook.queueKey)
        refreshAccess()
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                self?.tick()
                try? await Task.sleep(for: .seconds(1))
            }
        }
        for item in queued {
            let parts = item.split(separator: "|", maxSplits: 1).map(String.init)
            if parts.count == 2 { Task { await self.answer(parts[1], parts[0]) } }
        }
        #if DEBUG
        if fixture { loadFixture() }
        #endif
    }

    var selfID: String {
        if let id = model?.link?.deviceID, !id.isEmpty {
            if store.string(forKey: "wake.selfID") != id { store.set(id, forKey: "wake.selfID") }
            return id
        }
        return store.string(forKey: "wake.selfID") ?? ""
    }

    var snoozeMinutes: Int { snapshot.snoozeMinutes }

    /// Upcoming and ringing wakes not answered here, for the Wake-ups screen.
    var live: [WakeItem] { snapshot.wakes.filter { !answered.contains($0.id) }.sorted { $0.ringAt < $1.ringAt } }

    // MARK: - From the node

    func apply(wire: [String: Any]) {
        guard !fixture else { return }
        snapshot = WakeSnapshotData.fromWire(wire)
        let ids = Set(snapshot.wakes.map(\.id))
        answered = answered.filter { ids.contains($0) }
        save()
        tick()
        scheduleReconcile()
        if access == .notAsked && !store.bool(forKey: "wake.explained") { explainer = true }
    }

    /// The main link is up: send queued answers, report what this phone can do, read the wakes again.
    func linked() async {
        guard let model, model.online, !fixture else { return }
        await flush { try await model.request($0, $1) }
        _ = try? await model.request("wakeups.status", [statusReport()])
    }

    /// A short background link (refresh, an answer from the alarm with the app closed).
    func sync(with node: NodeClient) async {
        guard !fixture else { return }
        await flush { try await node.call($0, $1, timeoutSeconds: 8) }
        if let wire = try? await node.call("wakeups.list", [], timeoutSeconds: 8) as? [String: Any] { apply(wire: wire) }
        await reconcileNow()
    }

    // MARK: - His answers

    /// I'm on it ("ack"), Snooze ("snooze") or Open ("open": answers it and opens its link).
    func answer(_ id: String, _ kind: String) async {
        guard let wake = snapshot.wakes.first(where: { $0.id == id }) else {
            // Not in the snapshot (it changed meanwhile): still tell the node, it ignores what is over.
            enqueue(PendingAnswer(id: id, kind: kind == "snooze" ? "snooze" : "ack", minutes: snoozeMinutes))
            await deliver()
            return
        }
        await cancelBooking(id)
        if kind == "snooze" {
            // Ring again here at the end of the snooze, even if the node cannot be reached meanwhile.
            if let index = snapshot.wakes.firstIndex(where: { $0.id == id }) {
                snapshot.wakes[index].ringAt = Date().addingTimeInterval(TimeInterval(snoozeMinutes * 60))
                snapshot.wakes[index].state = "snoozed"
                snapshot.wakes[index].seen = []
            }
            enqueue(PendingAnswer(id: id, kind: "snooze", minutes: snoozeMinutes))
        } else {
            answered.insert(id)
            enqueue(PendingAnswer(id: id, kind: "ack", minutes: 0))
            if kind == "open", let url = URL(string: wake.link), !wake.link.isEmpty {
                _ = await UIApplication.shared.open(url)
            }
        }
        save()
        tick()
        scheduleReconcile()
        await deliver()
    }

    private func enqueue(_ item: PendingAnswer) {
        pending.removeAll { $0.id == item.id }
        pending.append(item)
        save()
    }

    /// Over the main link when it is up, else a short link of its own (the alarm was answered with the app closed).
    private func deliver() async {
        guard !pending.isEmpty, !fixture else { return }
        if let model, model.online {
            await flush { try await model.request($0, $1) }
            if let wire = try? await model.request("wakeups.list", []) as? [String: Any] { apply(wire: wire) }
            return
        }
        guard let node = await BackgroundRefresh.shared.openNode() else { return }
        defer { node.close() }
        await sync(with: node)
    }

    private func flush(_ call: (String, [Any]) async throws -> Any) async {
        for item in pending {
            do {
                if item.kind == "snooze" {
                    _ = try await call("wakeups.snooze", [item.id, item.minutes])
                } else {
                    _ = try await call("wakeups.ack", [item.id])
                }
                // false means it was already answered or is over: either way it is done here.
                pending.removeAll { $0 == item }
            } catch {
                break
            }
        }
        save()
    }

    // MARK: - Ringing now (the full-screen ring)

    private func tick() {
        let now = Date()
        let list = WakeRules.ringing(snapshot, selfID: selfID, now: now, answered: answered, minuteOfDay: Self.minute)
            .map(\.wake)
        if list != ringing { ringing = list }
        guard let model, model.online, !fixture else { return }
        for wake in list where !wake.seen.contains(selfID) {
            let key = wake.id + "@" + String(Int(wake.ringAt.timeIntervalSince1970))
            guard !seenSent.contains(key) else { continue }
            seenSent.insert(key)
            Task { _ = try? await model.request("wakeups.seen", [wake.id]) }
        }
    }

    // MARK: - Booking real alarms

    private func scheduleReconcile() {
        let previous = reconciling
        reconciling = Task { [weak self] in
            await previous?.value
            await self?.reconcileNow()
        }
    }

    func reconcileNow() async {
        guard !fixture else { return }
        refreshAccess()
        let now = Date()
        let me = selfID
        var want: [String: (wake: WakeItem, booking: Booking)] = [:]
        for wake in snapshot.wakes where !answered.contains(wake.id) {
            guard let time = WakeRules.ringTime(wake, selfID: me) else { continue }
            let at = max(time, now)
            let quiet = wake.severity == "heads_up" && WakeRules.inQuiet(snapshot.quietHours, minute: Self.minute(at))
            let mode = quiet ? "quiet" : (access == .allowed ? "alarm" : "notify")
            want[wake.id] = (wake, Booking(at: time.timeIntervalSince1970.rounded(), mode: mode, link: !wake.link.isEmpty))
        }
        for (id, booking) in booked where want[id]?.booking != booking {
            await cancelBooking(id)
        }
        let budget = max(3, min(WakeRules.repeatCount, 60 / max(1, want.count)))
        for (id, item) in want.sorted(by: { $0.value.booking.at < $1.value.booking.at }) where booked[id] == nil {
            var booking = item.booking
            let at = max(Date(timeIntervalSince1970: booking.at), Date().addingTimeInterval(1))
            if booking.mode == "alarm" {
                if await bookAlarm(item.wake, at: at) == false {
                    booking.mode = "notify"
                    await bookNotifications(item.wake, at: at, loud: true, count: budget)
                }
            } else {
                await bookNotifications(item.wake, at: at, loud: booking.mode == "notify", count: booking.mode == "quiet" ? 1 : budget)
            }
            booked[id] = booking
        }
        save()
    }

    private func cancelBooking(_ id: String) async {
        let booking = booked.removeValue(forKey: id)
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *), booking == nil || booking?.mode == "alarm" {
            let alarm = WakeRules.alarmID(id)
            try? AlarmManager.shared.stop(id: alarm)
            try? AlarmManager.shared.cancel(id: alarm)
        }
        #endif
        let center = UNUserNotificationCenter.current()
        let prefix = "wake.\(id)."
        let waiting = await center.pendingNotificationRequests().map(\.identifier).filter { $0.hasPrefix(prefix) }
        center.removePendingNotificationRequests(withIdentifiers: waiting)
        let shown = await center.deliveredNotifications().map(\.request.identifier).filter { $0.hasPrefix(prefix) }
        center.removeDeliveredNotifications(withIdentifiers: shown)
        save()
    }

    private func alertTitle(_ wake: WakeItem) -> String {
        let title = WakeRules.shownTitle(wake)
        let what = wake.whatToDo.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !what.isEmpty, what != title else { return title }
        return title + "\n" + (what.count > 140 ? String(what.prefix(139)) + "…" : what)
    }

    private func bookAlarm(_ wake: WakeItem, at: Date) async -> Bool {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            let hasLink = !wake.link.isEmpty
            let title = alertTitle(wake)
            let second = AlarmButton(text: hasLink ? LocalizedStringResource("Open") : LocalizedStringResource("Snooze"), textColor: .white,
                                     systemImageName: hasLink ? "arrow.up.forward.app" : "zzz")
            let alert: AlarmPresentation.Alert
            if #available(iOS 26.1, *) {
                // 26.1 draws its own stop control (slide to stop): stopping is I'm on it.
                alert = AlarmPresentation.Alert(title: LocalizedStringResource("\(title)"), secondaryButton: second,
                                                secondaryButtonBehavior: .custom)
            } else {
                alert = AlarmPresentation.Alert(title: LocalizedStringResource("\(title)"),
                                                stopButton: AlarmButton(text: "I'm on it", textColor: .white, systemImageName: "checkmark"),
                                                secondaryButton: second, secondaryButtonBehavior: .custom)
            }
            let attributes = AlarmAttributes<WakeAlarmMetadata>(
                presentation: AlarmPresentation(alert: alert),
                metadata: WakeAlarmMetadata(wakeID: wake.id, severity: wake.severity, title: WakeRules.shownTitle(wake),
                                            whatToDo: wake.whatToDo, hasLink: hasLink),
                tintColor: WakeLook.colour(wake.severity)
            )
            let secondary: any LiveActivityIntent = hasLink
                ? WakeOpenIntent(wakeID: wake.id)
                : WakeAnswerIntent(wakeID: wake.id, answer: "snooze")
            let configuration = AlarmManager.AlarmConfiguration<WakeAlarmMetadata>.alarm(
                schedule: .fixed(at),
                attributes: attributes,
                stopIntent: WakeAnswerIntent(wakeID: wake.id, answer: "ack"),
                secondaryIntent: secondary,
                sound: .default
            )
            let id = WakeRules.alarmID(wake.id)
            try? AlarmManager.shared.cancel(id: id)
            do {
                _ = try await AlarmManager.shared.schedule(id: id, configuration: configuration)
                return true
            } catch {
                return false
            }
        }
        #endif
        return false
    }

    private func bookNotifications(_ wake: WakeItem, at: Date, loud: Bool, count: Int) async {
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        guard settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
                || settings.authorizationStatus == .ephemeral else { return }
        for k in 0..<max(1, count) {
            let content = UNMutableNotificationContent()
            content.title = (k == 0 ? "" : "Still ringing · ") + WakeRules.shownTitle(wake)
            content.subtitle = WakeRules.label(wake.severity)
            content.body = wake.whatToDo
            content.categoryIdentifier = wake.link.isEmpty ? "wake" : "wake.link"
            content.threadIdentifier = "wake.\(wake.id)"
            content.userInfo = ["kind": "wake", "wakeID": wake.id]
            if loud {
                content.sound = .default
                #if !SIDELOAD
                content.interruptionLevel = .timeSensitive
                #endif
            } else {
                content.interruptionLevel = .passive
            }
            let delay = max(1, at.timeIntervalSinceNow + Double(k) * WakeRules.repeatEvery)
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: delay, repeats: false)
            try? await center.add(UNNotificationRequest(identifier: "wake.\(wake.id).\(k)", content: content, trigger: trigger))
        }
    }

    // MARK: - Permission

    func refreshAccess() {
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            let state: AlarmAccess
            switch AlarmManager.shared.authorizationState {
            case .authorized: state = .allowed
            case .denied: state = .denied
            default: state = .notAsked
            }
            if fixture && access != .unavailable { return }
            if state != access { access = state }
            return
        }
        #endif
        access = .unavailable
    }

    /// From the explainer's Allow button.
    func requestAlarms() async {
        store.set(true, forKey: "wake.explained")
        #if canImport(AlarmKit)
        if #available(iOS 26.0, *) {
            _ = try? await AlarmManager.shared.requestAuthorization()
        }
        #endif
        if access != .allowed { await Alerts.requestIfUndetermined() }
        refreshAccess()
        // Everything booked as notifications moves to real alarms now.
        for id in booked.keys { await cancelBooking(id) }
        await reconcileNow()
        if let model { _ = try? await model.request("wakeups.status", [statusReport()]) }
    }

    func dismissExplainer() {
        store.set(true, forKey: "wake.explained")
        explainer = false
        Task { await Alerts.requestIfUndetermined(); await reconcileNow() }
    }

    private func statusReport() -> [String: Any] {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        let alarms: [String: Any] = [
            "key": "alarms", "label": "Alarms ring through Silent and Focus",
            "ok": access == .allowed,
            "help": access == .unavailable ? "Needs iOS 26. Wake-ups ring as repeating notifications instead."
                : access == .denied ? "On the iPhone: Settings > Apps > Agent > Alarms." : access == .allowed ? "" : "Open Agent and tap Allow alarms.",
        ]
        return ["appVersion": "\(version) (\(build))", "platform": "ios", "checks": [alarms]]
    }

    // MARK: - Storage

    private func save() {
        guard !fixture else { return }
        Self.write(snapshot, "wake.snapshot")
        Self.write(Array(answered), "wake.answered")
        Self.write(pending, "wake.pending")
        Self.write(booked, "wake.booked")
    }

    private static func read<T: Decodable>(_ type: T.Type, _ key: String) -> T? {
        guard let data = UserDefaults.standard.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(type, from: data)
    }

    private static func write<T: Encodable>(_ value: T, _ key: String) {
        if let data = try? JSONEncoder().encode(value) { UserDefaults.standard.set(data, forKey: key) }
    }

    nonisolated static func minute(_ date: Date) -> Int {
        let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
        return (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
    }

    #if DEBUG
    private func loadFixture() {
        let args = ProcessInfo.processInfo.arguments
        if args.contains("--preview-wake-explainer") {
            access = .notAsked
            explainer = true
        }
        guard args.contains("--preview-wake-ring") else { return }
        let severity = args.contains("--wake-critical") ? "critical" : args.contains("--wake-heads-up") ? "heads_up" : "urgent"
        snapshot = WakeSnapshotData(wakes: [
            WakeItem(id: "8732d2c2-a9b8-47fa-85db-57122a6533c1", severity: severity, title: "Call Vuyisani now",
                     whatToDo: "Call Vuyisani for the GrowOS setup, as agreed for 14:00. His number is in the chat.",
                     link: "https://teams.microsoft.com/l/meetup-join/fixture", sourceKind: "agent", state: "ringing",
                     ringAt: Date().addingTimeInterval(-95), firedBy: "Hina"),
            WakeItem(id: "a503b7bc-1330-4acc-8e24-f4b97c52ed84", severity: "heads_up", title: "Wins of the Week",
                     whatToDo: "Join the call with Ben.", state: "ringing", ringAt: Date().addingTimeInterval(-30), firedBy: "Hina"),
        ], snoozeMinutes: 5)
        ringing = snapshot.wakes
    }
    #endif
}

enum WakeLook {
    static func colour(_ severity: String) -> Color {
        let v = WakeRules.colour(severity)
        return Color(red: Double((v >> 16) & 255) / 255, green: Double((v >> 8) & 255) / 255, blue: Double(v & 255) / 255)
    }

    static func symbol(_ severity: String) -> String {
        switch severity { case "critical": "exclamationmark.triangle.fill"; case "heads_up": "bell.fill"; default: "alarm.fill" }
    }
}

// MARK: - The ringing screen

/// Edge to edge in the severity colour with white type, like Android's WakeUpActivity: what it is, exactly what to
/// do, who fired it and since when, then I'm on it / Snooze / Open. Only an answer closes it.
struct WakeRingScreen: View {
    @ObservedObject var center: WakeCenter
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = false
    @State private var working = false

    var body: some View {
        if let wake = center.ringing.first {
            let colour = WakeLook.colour(wake.severity)
            ZStack {
                colour.ignoresSafeArea()
                LinearGradient(colors: [.white.opacity(0.10), .clear, .black.opacity(0.18)], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea()
                VStack(alignment: .leading, spacing: 0) {
                    HStack(spacing: 8) {
                        Image(systemName: WakeLook.symbol(wake.severity))
                        Text(WakeRules.label(wake.severity).uppercased()).tracking(0.8)
                        Spacer()
                        if center.ringing.count > 1 {
                            Text("+\(center.ringing.count - 1) more")
                                .padding(.horizontal, 10).padding(.vertical, 4)
                                .background(.white.opacity(0.18), in: Capsule())
                        }
                    }
                    .font(.footnote.weight(.bold))
                    .foregroundStyle(.white.opacity(0.9))
                    .padding(.top, 12)

                    Spacer(minLength: 24)

                    ZStack {
                        Circle().stroke(.white.opacity(0.22), lineWidth: 2)
                            .frame(width: 112, height: 112)
                            .scaleEffect(pulse ? 1.18 : 0.92)
                            .opacity(pulse ? 0 : 1)
                        Circle().fill(.white.opacity(0.16)).frame(width: 88, height: 88)
                        Image(systemName: WakeLook.symbol(wake.severity))
                            .font(.system(size: 38, weight: .semibold))
                            .foregroundStyle(.white)
                            .symbolEffect(.pulse, options: .repeating, isActive: !reduceMotion)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityHidden(true)
                    .padding(.bottom, 28)

                    Text(WakeRules.shownTitle(wake))
                        .font(.largeTitle.weight(.bold))
                        .foregroundStyle(.white)
                        .fixedSize(horizontal: false, vertical: true)
                    if !wake.whatToDo.isEmpty {
                        Text(wake.whatToDo)
                            .font(.title3)
                            .foregroundStyle(.white.opacity(0.92))
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.top, 12)
                    }
                    TimelineView(.periodic(from: .now, by: 30)) { context in
                        Text(meta(wake, now: context.date))
                            .font(.subheadline)
                            .foregroundStyle(.white.opacity(0.78))
                    }
                    .padding(.top, 16)

                    Spacer(minLength: 32)

                    VStack(spacing: 12) {
                        Button { act(wake.id, "ack") } label: {
                            Label("I'm on it", systemImage: "checkmark")
                                .font(.headline)
                                .frame(maxWidth: .infinity, minHeight: 56)
                                .foregroundStyle(colour)
                                .background(.white, in: Capsule())
                        }
                        HStack(spacing: 12) {
                            Button { act(wake.id, "snooze") } label: {
                                outline("Snooze \(center.snoozeMinutes) min", "zzz")
                            }
                            if !wake.link.isEmpty {
                                Button { act(wake.id, "open") } label: { outline("Open", "arrow.up.forward.app") }
                            }
                        }
                    }
                    .buttonStyle(.plain)
                    .disabled(working)
                    .padding(.bottom, 8)
                }
                .padding(.horizontal, 24)
            }
            .preferredColorScheme(.dark)
            .interactiveDismissDisabled()
            .sensoryFeedback(.warning, trigger: wake.id)
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.easeOut(duration: 1.6).repeatForever(autoreverses: false)) { pulse = true }
            }
        } else {
            Color.clear
        }
    }

    private func outline(_ text: String, _ symbol: String) -> some View {
        Label(text, systemImage: symbol)
            .font(.headline)
            .frame(maxWidth: .infinity, minHeight: 52)
            .foregroundStyle(.white)
            .overlay(Capsule().stroke(.white.opacity(0.85), lineWidth: 2))
            .contentShape(Capsule())
    }

    private func meta(_ wake: WakeItem, now: Date) -> String {
        let minutes = max(0, Int(now.timeIntervalSince(wake.ringAt) / 60))
        let since = minutes < 1 ? "Ringing now" : "Ringing for \(minutes) min"
        let from = wake.firedBy.isEmpty ? "" : " · from \(wake.firedBy)"
        return since + from
    }

    private func act(_ id: String, _ kind: String) {
        working = true
        Task {
            await center.answer(id, kind)
            working = false
        }
    }
}

// MARK: - The first-use explainer

/// Slides up the first time a wake-up reaches this iPhone (or from Wake-ups), before iOS asks for Alarms.
struct WakeExplainerSheet: View {
    @ObservedObject var center: WakeCenter
    let palette: Palette
    @State private var asking = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                HStack(spacing: -10) {
                    ForEach(["critical", "urgent", "heads_up"], id: \.self) { severity in
                        Image(systemName: WakeLook.symbol(severity))
                            .font(.title3.weight(.semibold))
                            .foregroundStyle(.white)
                            .frame(width: 56, height: 56)
                            .background(WakeLook.colour(severity), in: Circle())
                            .overlay(Circle().stroke(palette.surface, lineWidth: 3))
                    }
                }
                .accessibilityHidden(true)
                .padding(.top, 8)

                VStack(alignment: .leading, spacing: 8) {
                    Text("Let wake-ups ring like alarms")
                        .font(.title.weight(.bold))
                        .foregroundStyle(palette.ink)
                    Text("When something needs you now, \(center.model?.agentName ?? "your agent") can ring this iPhone until you answer.")
                        .font(.body)
                        .foregroundStyle(palette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }

                VStack(alignment: .leading, spacing: 18) {
                    row("speaker.wave.3.fill", "Rings through Silent and Focus", "A real alarm, not a banner you might miss.")
                    row("lock.iphone", "Works with Agent closed", "Booked wake-ups are set on the iPhone the moment they arrive.")
                    row("checkmark.circle.fill", "Answer once, every device stops", "I'm on it, Snooze or Open reaches your computer and phones.")
                    row("moon.fill", "Heads-ups stay quiet at night", "They stay silent in your quiet hours, as on Android.")
                }

                VStack(spacing: 12) {
                    Button {
                        asking = true
                        Task {
                            await center.requestAlarms()
                            asking = false
                            center.explainer = false
                        }
                    } label: {
                        HStack(spacing: 8) {
                            if asking { ProgressView().tint(palette.onAccent) }
                            Text(center.access == .unavailable ? "Allow notifications" : "Allow alarms")
                        }
                    }
                    .buttonStyle(FilledButton(palette: palette))
                    .disabled(asking)
                    Button("Not now") { center.dismissExplainer() }
                        .font(.body.weight(.medium))
                        .foregroundStyle(palette.muted)
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .padding(.top, 4)
            }
            .padding(24)
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(palette.surface.ignoresSafeArea())
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(28)
    }

    private func row(_ symbol: String, _ title: String, _ detail: String) -> some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: symbol)
                .font(.body.weight(.semibold))
                .foregroundStyle(palette.accent)
                .frame(width: 36, height: 36)
                .background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline).foregroundStyle(palette.ink)
                Text(detail).font(.subheadline).foregroundStyle(palette.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Settings > Wake-ups

struct WakeSettingsSection: View {
    @ObservedObject var center: WakeCenter
    @ObservedObject var model: ChatModel
    @State private var testing = false

    var body: some View {
        Section {
            HStack {
                Label("Alarms", systemImage: "alarm")
                Spacer()
                Text(state).foregroundStyle(.secondary)
            }
            switch center.access {
            case .notAsked:
                Button("Allow alarms", systemImage: "checkmark.shield") { center.explainer = true }
            case .denied:
                SwiftUI.Link(destination: URL(string: UIApplication.openSettingsURLString)!) {
                    Label("Turn on Alarms in Settings", systemImage: "gear")
                }
            default:
                EmptyView()
            }
            Menu {
                Button("Critical") { test("critical") }
                Button("Urgent") { test("urgent") }
                Button("Heads-up") { test("heads_up") }
            } label: {
                Label(testLabel, systemImage: "bell.badge")
            }
            .disabled(!model.online || testing)
        } footer: {
            Text(footer)
        }
    }

    private var testLabel: String { testing ? "Ringing a test…" : "Test a wake-up" }

    private var state: String {
        switch center.access {
        case .allowed: "On"
        case .denied: "Off"
        case .notAsked: "Not set up"
        case .unavailable: "Notifications"
        }
    }

    private var footer: String {
        center.access == .unavailable
            ? "This iPhone rings wake-ups as time-sensitive notifications, repeated every 30 seconds until you answer. iOS 26 rings them as alarms."
            : "Wake-ups ring as alarms through Silent and Focus, even with Agent closed. Answer on any device to stop them everywhere."
    }

    private func test(_ severity: String) {
        testing = true
        Task {
            _ = try? await model.request("wakeups.test", [severity])
            if let wire = try? await model.request("wakeups.list", []) as? [String: Any] { center.apply(wire: wire) }
            testing = false
        }
    }
}
