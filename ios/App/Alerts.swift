import UIKit
import UserNotifications
import AgentProtocol

@MainActor
final class Alerts: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    /// True only on non-sideload builds whose Info.plist enables APNs (`AgentAPNsEnabled = true`).
    static var apnsEnabled: Bool {
        #if SIDELOAD
        let isSideload = true
        #else
        let isSideload = false
        #endif
        let flag = Bundle.main.object(forInfoDictionaryKey: "AgentAPNsEnabled") as? Bool ?? false
        return PushCapabilityGate.isEnabled(isSideloadBuild: isSideload, infoPlistAPNsEnabled: flag)
    }

    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.setNotificationCategories(Self.wakeCategories)
        // Answers from the alarm (AlarmKit intents) land in WakeCenter, which must exist from launch.
        _ = WakeCenter.shared
        BackgroundRefresh.shared.register()
        StayConnected.shared.resumeIfEnabled()
        PulseWriter.install()
        HomeWriter.install()
        if Self.apnsEnabled {
            Task {
                let status = await center.notificationSettings().authorizationStatus
                if status == .authorized || status == .provisional {
                    application.registerForRemoteNotifications()
                }
            }
        }
        return true
    }

    func applicationDidEnterBackground(_ application: UIApplication) {
        BackgroundRefresh.shared.scheduleNext()
    }

    /// The fallback wake-up notification's buttons (no AlarmKit): I'm on it, Snooze, and Open when it has a link.
    static var wakeCategories: Set<UNNotificationCategory> {
        let ack = UNNotificationAction(identifier: "wake.ack", title: "I'm on it", options: [], icon: UNNotificationActionIcon(systemImageName: "checkmark"))
        let snooze = UNNotificationAction(identifier: "wake.snooze", title: "Snooze", options: [], icon: UNNotificationActionIcon(systemImageName: "zzz"))
        let open = UNNotificationAction(identifier: "wake.open", title: "Open", options: [.foreground], icon: UNNotificationActionIcon(systemImageName: "arrow.up.forward.app"))
        return [
            UNNotificationCategory(identifier: "wake", actions: [ack, snooze], intentIdentifiers: [], options: []),
            UNNotificationCategory(identifier: "wake.link", actions: [ack, snooze, open], intentIdentifiers: [], options: []),
        ]
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        let info = response.notification.request.content.userInfo
        if info["kind"] as? String == "wake", let id = info["wakeID"] as? String {
            let action = response.actionIdentifier
            let answer = action == "wake.ack" ? "ack" : action == "wake.snooze" ? "snooze" : action == "wake.open" ? "open" : ""
            // A plain tap opens Agent on the ringing screen; the buttons answer straight away.
            if !answer.isEmpty { await WakeCenter.shared.answer(id, answer) }
            return
        }
        let kind = response.notification.request.content.userInfo["kind"] as? String
        await MainActor.run {
            NotificationCenter.default.post(name: .init("openUpdate"), object: kind)
        }
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        let id = notification.request.identifier
        if id.hasPrefix("wake.") {
            // The ringing screen is already up in the app; the sound keeps it audible every 30 s.
            return notification.request.content.sound == nil ? [.list] : [.sound, .list]
        }
        if id.hasPrefix("bg.approval.") {
            return [.sound, .banner]
        }
        return []
    }

    static func enable() async throws {
        guard try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) else {
            throw WireError.rejected("Allow notifications in Settings to receive alerts.")
        }
        BackgroundRefresh.shared.scheduleNext()
        if apnsEnabled {
            UIApplication.shared.registerForRemoteNotifications()
        }
    }

    /// Politely requests local notification permission once after pairing (never during UI fixtures).
    static func requestIfUndetermined() async {
        if LinkProof.on { return }
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        guard settings.authorizationStatus == .notDetermined else {
            if settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional {
                BackgroundRefresh.shared.scheduleNext()
                if apnsEnabled { UIApplication.shared.registerForRemoteNotifications() }
            }
            return
        }
        if (try? await center.requestAuthorization(options: [.alert, .sound, .badge])) == true {
            BackgroundRefresh.shared.scheduleNext()
            if apnsEnabled { UIApplication.shared.registerForRemoteNotifications() }
        }
    }

    /// 'sandbox' for a development-signed build (it has an embedded profile saying so), else 'production'
    /// (TestFlight and App Store builds carry no development profile).
    static var apnsEnvironment: String {
        #if DEBUG
        return "sandbox"
        #else
        if let url = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision"),
           let data = try? Data(contentsOf: url),
           let text = String(data: data, encoding: .isoLatin1),
           text.contains("<key>aps-environment</key>"), text.contains("<string>development</string>") {
            return "sandbox"
        }
        return "production"
        #endif
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
        UserDefaults.standard.set(token.map { String(format: "%02x", $0) }.joined(), forKey: "pushToken")
        UserDefaults.standard.set(Self.apnsEnvironment, forKey: "pushEnv")
        NotificationCenter.default.post(name: .init("pushReady"), object: nil)
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        guard Self.apnsEnabled else { return }
        NotificationCenter.default.post(name: .init("pushError"), object: error.localizedDescription)
    }

    /// Handles silent or alert APNs push wakeups when paid Apple Developer APNs is active.
    func application(
        _ application: UIApplication,
        didReceiveRemoteNotification userInfo: [AnyHashable: Any],
        fetchCompletionHandler completionHandler: @escaping (UIBackgroundFetchResult) -> Void
    ) {
        Task { @MainActor in
            let ok = await BackgroundRefresh.shared.fetchAndNotify()
            completionHandler(ok ? .newData : .failed)
        }
    }
}
