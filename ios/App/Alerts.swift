import UIKit
import UserNotifications
import AgentProtocol

@MainActor
final class Alerts: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        #if !SIDELOAD
        Task {
            let status = await center.notificationSettings().authorizationStatus
            if status == .authorized || status == .provisional { application.registerForRemoteNotifications() }
        }
        #endif
        return true
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        await MainActor.run {
            NotificationCenter.default.post(name: .init("openUpdate"), object: nil)
        }
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
        willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        if notification.request.identifier.hasPrefix("wake.") { return [.sound, .banner] }
        return []
    }

    static func enable() async throws {
        guard try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) else {
            throw WireError.rejected("Allow notifications in Settings to receive alerts.")
        }
        #if !SIDELOAD
        UIApplication.shared.registerForRemoteNotifications()
        #endif
    }
    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
        UserDefaults.standard.set(token.map { String(format: "%02x", $0) }.joined(), forKey: "pushToken")
        NotificationCenter.default.post(name: .init("pushReady"), object: nil)
    }
    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        NotificationCenter.default.post(name: .init("pushError"), object: error.localizedDescription)
    }
}
