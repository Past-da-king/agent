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
        BackgroundRefresh.shared.register()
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

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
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
        if id.hasPrefix("wake.") || id.hasPrefix("bg.approval.") {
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

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
        UserDefaults.standard.set(token.map { String(format: "%02x", $0) }.joined(), forKey: "pushToken")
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
