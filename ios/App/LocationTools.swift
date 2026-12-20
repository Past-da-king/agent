// Location for the iPhone, with the same tools and event contract as Android:
// phone_location (one fresh fix plus place), location_live_start / location_live_stop (a visible, time-limited
// stream pushed to the node as device.location_live), so location_live_read and nav_status work for this phone.
// CoreLocation with background updates: "Always" is asked once after the first yes; a running stream shows the
// blue location indicator and a Live Activity with Stop.
import ActivityKit
import AgentProtocol
import AppIntents
import CoreLocation
import SwiftUI
import UIKit
import UserNotifications

enum LocationToolError: LocalizedError {
    case off, asking, denied, background, timeout(Int), running, notRunning, disconnected, sharingOff
    var errorDescription: String? {
        switch self {
        case .off: "OFF: location is switched off on the iPhone (Settings, Privacy and Security, Location Services). Ask him to switch it on, or ask for the address."
        case .asking: "ASKING: the iPhone is asking him to allow location now. Call phone_location again in a minute, once he has answered."
        case .denied: "DENIED: location is not allowed for Agent on the iPhone. Ask him to open Settings, Agent, Location and pick While Using or Always."
        case .background: "BACKGROUND: Agent may use location only while it is open, and it is in the background now. Ask him to open the app (then call again), or to set Location to Always for Agent (Settings, Agent, Location)."
        case .timeout(let s): "TIMEOUT: no location fix within \(s) s and the phone knows no earlier position (indoors, or GPS still searching). Try again with a longer timeout, or ask for the address."
        case .running: "Live location is already running. Stop it before starting again."
        case .notRunning: "Live location is not running."
        case .disconnected: "The linked computer is disconnected."
        case .sharingOff: "Location sharing is switched off on this phone (Settings, Location in Agent). Ask him to switch it on."
        }
    }
}

@MainActor
final class PhoneLocationService: NSObject, ObservableObject, CLLocationManagerDelegate {
    static let shared = PhoneLocationService()
    static let shareKey = "share_location"
    private static let askedAlwaysKey = "location_always_asked"

    @Published private(set) var status: CLAuthorizationStatus
    @Published private(set) var live = false
    @Published private(set) var liveReason = ""
    @Published private(set) var endsAt: Date?
    @Published private(set) var sent = 0
    @Published private(set) var lastFix: CLLocation?

    /// Pushes one event to the node (ChatModel installs it on the connected node link).
    var sender: (([String: Any]) async throws -> Void)?

    private let manager = CLLocationManager()
    private var waiters: [UUID: CheckedContinuation<CLLocation?, Never>] = [:]
    private var authWaiters: [UUID: CheckedContinuation<Void, Never>] = [:]
    private var interval = 5
    private var lastEmit: Date?
    private var lastEmitLocation: CLLocation?
    private var lastFixDate = Date.distantPast
    private var pending: [[String: Any]] = []
    private var draining = false
    private var timer: Task<Void, Never>?
    private var started = Date()

    override init() {
        status = manager.authorizationStatus
        super.init()
        manager.delegate = self
    }

    var sharingOn: Bool {
        get { Look.store.object(forKey: Self.shareKey) as? Bool ?? true }
        set {
            Look.store.set(newValue, forKey: Self.shareKey)
            if !newValue { stopLive() }
            objectWillChange.send()
        }
    }

    var hasAlways: Bool { status == .authorizedAlways }
    var allowed: Bool { status == .authorizedAlways || status == .authorizedWhenInUse }
    private var appActive: Bool { UIApplication.shared.applicationState == .active }

    var statusLine: String {
        switch status {
        case .authorizedAlways: "Always allowed"
        case .authorizedWhenInUse: "While using the app"
        case .denied: "Not allowed"
        case .restricted: "Restricted"
        default: "Not asked yet"
        }
    }

    // MARK: Permission

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            self.status = manager.authorizationStatus
            let all = self.authWaiters
            self.authWaiters = [:]
            for (_, c) in all { c.resume() }
        }
    }

    private func waitForAnswer(seconds: Int) async {
        let id = UUID()
        await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
            authWaiters[id] = c
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: .seconds(seconds))
                self?.authWaiters.removeValue(forKey: id)?.resume()
            }
        }
    }

    /// While Using first, then Always once. Throws .asking when he has not answered yet, .denied when he said no.
    func ensureAuthorized() async throws {
        guard sharingOn else { throw LocationToolError.sharingOff }
        guard CLLocationManager.locationServicesEnabled() else { throw LocationToolError.off }
        if status == .notDetermined {
            manager.requestWhenInUseAuthorization()
            await waitForAnswer(seconds: 60)
            if status == .notDetermined { throw LocationToolError.asking }
        }
        if status == .denied || status == .restricted { throw LocationToolError.denied }
        // Once, right after the first yes (the app is open then): the same for when the app is closed.
        if status == .authorizedWhenInUse, appActive, !UserDefaults.standard.bool(forKey: Self.askedAlwaysKey) {
            UserDefaults.standard.set(true, forKey: Self.askedAlwaysKey)
            manager.requestAlwaysAuthorization()
            await waitForAnswer(seconds: 20)
        }
    }

    // MARK: One fix

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        Task { @MainActor in self.received(locations) }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        Task { @MainActor in
            if (error as? CLError)?.code == .locationUnknown { return }
            let all = self.waiters
            self.waiters = [:]
            for (_, c) in all { c.resume(returning: nil) }
        }
    }

    private func received(_ locations: [CLLocation]) {
        let good = locations.filter { $0.horizontalAccuracy >= 0 }
        guard let newest = good.max(by: { $0.timestamp < $1.timestamp }) else { return }
        lastFix = newest
        // The Walk home widget measures from here.
        HomeStore.recordFix(lat: newest.coordinate.latitude, lon: newest.coordinate.longitude)
        let all = waiters
        waiters = [:]
        for (_, c) in all { c.resume(returning: newest) }
        if live { stream(good) }
    }

    private func oneFix(timeout: Int) async -> CLLocation? {
        if live { // the stream already produces fresh fixes
            let before = lastFix?.timestamp ?? .distantPast
            for _ in 0..<(timeout * 2) {
                if let f = lastFix, f.timestamp > before { return f }
                try? await Task.sleep(for: .milliseconds(500))
            }
            return nil
        }
        let id = UUID()
        return await withCheckedContinuation { (c: CheckedContinuation<CLLocation?, Never>) in
            waiters[id] = c
            manager.desiredAccuracy = kCLLocationAccuracyBest
            manager.requestLocation()
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: .seconds(timeout))
                self?.waiters.removeValue(forKey: id)?.resume(returning: nil)
            }
        }
    }

    func phoneLocation(maxAge: Int, timeout: Int) async throws -> [String: Any] {
        try await ensureAuthorized()
        if !appActive && !hasAlways && !live { throw LocationToolError.background }
        var source = "last_known"
        var fix: CLLocation?
        if let known = manager.location ?? lastFix, known.horizontalAccuracy >= 0,
           maxAge > 0, Date().timeIntervalSince(known.timestamp) <= Double(maxAge) { fix = known }
        if fix == nil {
            fix = await oneFix(timeout: timeout)
            source = "fix"
        }
        if fix == nil {
            guard let stale = manager.location ?? lastFix else { throw LocationToolError.timeout(timeout) }
            fix = stale
            source = "last_known_stale"
        }
        let location = fix!
        let place = await Self.place(for: location)
        var out = LiveLocationRules.phoneLocationResult(
            lat: location.coordinate.latitude, lng: location.coordinate.longitude,
            accuracy: LiveLocationRules.accuracy(horizontal: location.horizontalAccuracy),
            speedKmh: LiveLocationRules.kmh(metersPerSecond: location.speed),
            bearing: LiveLocationRules.bearing(course: location.course),
            timestamp: location.timestamp, now: Date(), source: source,
            suburb: place?.subLocality, city: place?.locality ?? place?.subAdministrativeArea,
            province: place?.administrativeArea, country: place?.country, address: Self.address(place))
        if source == "last_known_stale" {
            out["note"] = "No new fix within \(timeout) s: this is the last known position, \(Int(Date().timeIntervalSince(location.timestamp) / 60)) min old."
        }
        return out
    }

    private static func place(for location: CLLocation) async -> CLPlacemark? {
        await withCheckedContinuation { (c: CheckedContinuation<CLPlacemark?, Never>) in
            var done = false
            let finish: (CLPlacemark?) -> Void = { value in
                DispatchQueue.main.async { if !done { done = true; c.resume(returning: value) } }
            }
            CLGeocoder().reverseGeocodeLocation(location) { marks, _ in finish(marks?.first) }
            DispatchQueue.main.asyncAfter(deadline: .now() + 8) { finish(nil) }
        }
    }

    private static func address(_ place: CLPlacemark?) -> String? {
        guard let place else { return nil }
        let parts = [[place.subThoroughfare, place.thoroughfare].compactMap { $0 }.joined(separator: " "),
                     place.subLocality, place.locality, place.administrativeArea, place.country]
            .compactMap { $0 }.filter { !$0.isEmpty }
        return parts.isEmpty ? nil : parts.joined(separator: ", ")
    }

    // MARK: Live stream

    func startLive(interval requested: Int, minutes requestedMinutes: Int, reason: String) async throws -> String {
        guard !live else { throw LocationToolError.running }
        guard sender != nil else { throw LocationToolError.disconnected }
        try await ensureAuthorized()
        if !appActive && !hasAlways { throw LocationToolError.background }
        let (seconds, minutes) = LiveLocationRules.bounds(interval: requested, minutes: requestedMinutes)
        interval = seconds
        liveReason = String(reason.trimmingCharacters(in: .whitespacesAndNewlines).prefix(100))
        pending = []
        lastEmit = nil
        lastEmitLocation = nil
        lastFixDate = .distantPast
        sent = 0
        started = Date()
        endsAt = started.addingTimeInterval(Double(minutes) * 60)
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = 5
        manager.activityType = .fitness
        manager.pausesLocationUpdatesAutomatically = false
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        live = true
        manager.startUpdatingLocation()
        timer?.cancel()
        timer = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(minutes * 60))
            if !Task.isCancelled { self?.stopLive() }
        }
        syncActivity(speed: nil, accuracy: nil)
        return "Live location started for \(minutes) minutes, every \(seconds) seconds or 10 metres. The phone shows the blue location indicator and a Stop action."
    }

    func stopLive() {
        guard live else { return }
        live = false
        timer?.cancel()
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
        manager.showsBackgroundLocationIndicator = false
        pending = []
        endsAt = nil
        endActivity()
    }

    private func stream(_ locations: [CLLocation]) {
        for location in locations.sorted(by: { $0.timestamp < $1.timestamp }) where location.timestamp > lastFixDate {
            lastFixDate = location.timestamp
            let moved = lastEmitLocation.map { location.distance(from: $0) } ?? 0
            guard LiveLocationRules.shouldEmit(lastEmit: lastEmit, now: location.timestamp, interval: interval, movedMeters: moved) else { continue }
            lastEmit = location.timestamp
            lastEmitLocation = location
            let payload = LiveLocationRules.eventPayload(
                eventID: UUID().uuidString, lat: location.coordinate.latitude, lng: location.coordinate.longitude,
                accuracy: LiveLocationRules.accuracy(horizontal: location.horizontalAccuracy),
                speedKmh: LiveLocationRules.kmh(metersPerSecond: location.speed),
                bearing: LiveLocationRules.bearing(course: location.course), timestamp: location.timestamp)
            LiveLocationRules.enqueue(&pending, payload)
            syncActivity(speed: LiveLocationRules.kmh(metersPerSecond: location.speed), accuracy: location.horizontalAccuracy)
        }
        drain()
    }

    private func drain() {
        guard !draining, let sender else { return }
        draining = true
        Task { @MainActor [weak self] in
            while let self, self.live || !self.pending.isEmpty, let first = self.pending.first {
                do { try await sender(first) } catch { break }
                if !self.pending.isEmpty { self.pending.removeFirst() }
                self.sent += 1
            }
            self?.draining = false
        }
    }

    // MARK: Live Activity

    private func syncActivity(speed: Double?, accuracy: Double?) {
        #if !SIDELOAD
        guard let ends = endsAt, ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        let state = LiveLocationActivity.ContentState(started: started, ends: ends, speedKmh: speed, accuracy: accuracy, sent: sent)
        let content = ActivityContent(state: state, staleDate: ends.addingTimeInterval(60))
        Task {
            if let current = Activity<LiveLocationActivity>.activities.first { await current.update(content) }
            else { _ = try? Activity.request(attributes: LiveLocationActivity(reason: liveReason), content: content, pushType: nil) }
        }
        #endif
    }

    private func endActivity() {
        #if !SIDELOAD
        Task { for item in Activity<LiveLocationActivity>.activities { await item.end(nil, dismissalPolicy: .immediate) } }
        #endif
    }
}

// MARK: Tools lent to the computer

enum LocationTools {
    static let toolNames: Set<String> = ["phone_location", "location_live_start", "location_live_stop", "notify_user"]

    static func handles(_ tool: String) -> Bool { toolNames.contains(tool) }

    static let toolManifest: [[String: Any]] = {
        func tool(_ name: String, _ group: String, _ text: String, readOnly: Bool, _ props: [String: Any] = [:]) -> [String: Any] {
            ["name": name, "group": group, "description": text, "readOnly": readOnly,
             "params": ["type": "object", "properties": props] as [String: Any]]
        }
        return [
            tool("phone_location", "location", "Where the person's phone is right now: lat, lng, accuracy in metres, speed_kmh, bearing, when, and the suburb and city (looked up on the phone). Uses a recent known position if it is no older than max_age seconds (default \(LiveLocationRules.defaultMaxAgeSeconds)), otherwise takes one fresh fix; never tracks. The first time, the phone asks the person to allow location once.", readOnly: true, [
                "max_age": ["type": "integer", "description": "Seconds: a known position this recent is good enough (default \(LiveLocationRules.defaultMaxAgeSeconds); 0 = always take a new fix)"],
                "timeout": ["type": "integer", "description": "Seconds to wait for a new fix (default \(LiveLocationRules.defaultTimeoutSeconds), 5 to 60)"],
                "reason": ["type": "string", "description": "Why you need it, shown to the person if the phone has to ask"]]),
            tool("location_live_start", "location", "Start a visible, time-limited live location stream to this linked computer.", readOnly: false, [
                "interval_s": ["type": "integer", "description": "Update interval in seconds, default 5 (1 to 60); also updates after 10 metres"],
                "minutes": ["type": "integer", "description": "Duration in minutes, default 15 (1 to 120)"],
                "reason": ["type": "string", "description": "Why live location is needed"]]),
            tool("location_live_stop", "location", "Stop the live location stream on this phone.", readOnly: false),
            tool("notify_user", "phone", "Show a notification on the phone.", readOnly: false, [
                "title": ["type": "string"], "body": ["type": "string"]])
        ]
    }()

    @MainActor
    static func execute(tool: String, args: [String: Any]) async throws -> Any {
        let service = PhoneLocationService.shared
        func int(_ key: String, _ fallback: Int) -> Int { (args[key] as? NSNumber)?.intValue ?? fallback }
        switch tool {
        case "phone_location":
            let maxAge = min(max(int("max_age", LiveLocationRules.defaultMaxAgeSeconds), 0), 7 * 24 * 3600)
            let timeout = min(max(int("timeout", LiveLocationRules.defaultTimeoutSeconds), 5), 60)
            return try await service.phoneLocation(maxAge: maxAge, timeout: timeout)
        case "location_live_start":
            return try await service.startLive(interval: int("interval_s", 5), minutes: int("minutes", 15),
                                               reason: args["reason"] as? String ?? "")
        case "location_live_stop":
            service.stopLive()
            return "Live location stopped."
        case "notify_user":
            let content = UNMutableNotificationContent()
            content.title = (args["title"] as? String) ?? "Agent"
            content.body = (args["body"] as? String) ?? ""
            content.sound = .default
            try await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
            return "Shown."
        default:
            throw LocationToolError.notRunning
        }
    }
}

// MARK: Shortcuts

struct StartLiveLocationIntent: AppIntent {
    static var title: LocalizedStringResource = "Share live location with Hina"
    static var description = IntentDescription("Start a visible live location stream so Hina can guide you on foot.")
    static var openAppWhenRun: Bool = true

    @Parameter(title: "Minutes", default: 15) var minutes: Int

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let text = try await PhoneLocationService.shared.startLive(interval: 5, minutes: minutes, reason: "Started from Shortcuts")
        return .result(dialog: IntentDialog(stringLiteral: text))
    }
}

struct StopLiveLocationIntent: AppIntent {
    static var title: LocalizedStringResource = "Stop sharing live location"
    static var description = IntentDescription("Stop the live location stream.")
    static var openAppWhenRun: Bool = false

    @MainActor
    func perform() async throws -> some IntentResult {
        PhoneLocationService.shared.stopLive()
        return .result()
    }
}

// MARK: Settings

struct LocationSection: View {
    @ObservedObject var service: PhoneLocationService
    let palette: Palette

    var body: some View {
        Section {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 10) {
                    Circle().fill(service.live ? Color.green : (service.allowed ? palette.accent : palette.muted)).frame(width: 9, height: 9)
                    Text(service.live ? "Sharing live location" : "Location: \(service.statusLine)")
                        .font(.subheadline.weight(.semibold)).foregroundStyle(palette.ink)
                    Spacer()
                    if service.live, let end = service.endsAt {
                        Text(end, style: .timer).font(.caption.monospacedDigit()).foregroundStyle(palette.muted)
                    }
                }
                Toggle("Let my computer ask where I am", isOn: Binding(get: { service.sharingOn }, set: { service.sharingOn = $0 }))
                    .font(.subheadline).tint(palette.accent)
                    .accessibilityIdentifier("location-share-toggle")
                Text("Hina can ask for one position, or start a short live stream for walking directions. iOS shows the blue location indicator while it runs, and you can stop it here, from Shortcuts, or by opening Agent from the Live Activity.")
                    .font(.footnote).foregroundStyle(palette.muted)
                HStack(spacing: 10) {
                    if service.live {
                        Button { service.stopLive() } label: {
                            Text("Stop sharing").font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 42)
                                .foregroundStyle(palette.onAccent).background(Color.red, in: Capsule())
                        }.buttonStyle(.plain).accessibilityIdentifier("location-stop")
                    } else if service.hasAlways == false {
                        Button {
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                        } label: {
                            Text(service.allowed ? "Set to Always" : "Open Settings").font(.subheadline.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 42)
                                .foregroundStyle(palette.onAccent).background(palette.accent, in: Capsule())
                        }.buttonStyle(.plain).accessibilityIdentifier("location-settings")
                    }
                }
            }
            .padding(.vertical, 4)
        } header: {
            Text("Location")
        } footer: {
            Text("Always lets Hina find you with Agent closed. While Using works while the app is open.")
        }
    }
}
