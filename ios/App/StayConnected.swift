import CoreLocation
import Foundation
import SwiftUI

/// Opt-in "Stay connected" (20 Dec 2026). iOS suspends a closed app and drops its socket to the node. While this is
/// on, the location background mode keeps the app running with the cheapest settings (low accuracy, a wide distance
/// filter, significant-change wake-ups), and every update nudges the app to bring the link back at once if it fell.
/// Push still covers the app being killed or the phone restarting. Default off.
@MainActor
final class StayConnected: NSObject, ObservableObject, CLLocationManagerDelegate {
    static let shared = StayConnected()
    static let key = "stayConnected"

    private let manager = CLLocationManager()
    private var lastNudge = Date.distantPast
    @Published private(set) var on = UserDefaults.standard.bool(forKey: StayConnected.key)
    @Published private(set) var needsAlways = false

    override init() {
        super.init()
        manager.delegate = self
    }

    /// Called at launch: a switch left on starts again, including after iOS woke the app for a significant change.
    func resumeIfEnabled() {
        guard UserDefaults.standard.bool(forKey: Self.key) else { return }
        on = true
        run()
    }

    func set(_ value: Bool) {
        UserDefaults.standard.set(value, forKey: Self.key)
        on = value
        if value { run() } else { stop() }
    }

    private func run() {
        switch manager.authorizationStatus {
        case .notDetermined:
            manager.requestWhenInUseAuthorization()
            return
        case .authorizedWhenInUse:
            needsAlways = true
            manager.requestAlwaysAuthorization()
        case .authorizedAlways:
            needsAlways = false
        default:
            needsAlways = true
            return
        }
        manager.desiredAccuracy = kCLLocationAccuracyThreeKilometers
        manager.distanceFilter = 500
        manager.activityType = .other
        manager.pausesLocationUpdatesAutomatically = false
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.startUpdatingLocation()
        manager.startMonitoringSignificantLocationChanges()
    }

    private func stop() {
        manager.stopUpdatingLocation()
        manager.stopMonitoringSignificantLocationChanges()
        manager.allowsBackgroundLocationUpdates = false
        manager.showsBackgroundLocationIndicator = false
        needsAlways = false
    }

    private func nudge() {
        guard on, Date().timeIntervalSince(lastNudge) > 45 else { return }
        lastNudge = Date()
        // The same path as opening a notification: reconnect if the link fell, then fetch what was missed.
        NotificationCenter.default.post(name: .init("openUpdate"), object: "stay")
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        Task { @MainActor in self.nudge() }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in if self.on { self.run() } }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}
}

struct StayConnectedSection: View {
    @ObservedObject private var stay = StayConnected.shared

    var body: some View {
        Section {
            Toggle("Stay connected", isOn: Binding(get: { stay.on }, set: { stay.set($0) }))
            if stay.on && stay.needsAlways {
                Text("Choose Always for location in iPhone settings so it keeps running when Agent is closed.").font(.footnote)
            }
        } footer: {
            Text("Keeps Agent running in the background with low-power location, so replies arrive without opening the app. Uses some extra battery and shows the blue location indicator. Notifications still reach you when it is off.")
        }
    }
}
