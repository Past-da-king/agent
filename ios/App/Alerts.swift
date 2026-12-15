import UIKit
import UserNotifications
import AgentProtocol

@MainActor
final class Alerts: NSObject, UIApplicationDelegate {
    static func enable() async throws {
        guard try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) else {
            throw WireError.rejected("Allow notifications in Settings to receive alerts.")
        }
        UIApplication.shared.registerForRemoteNotifications()
    }
    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
        UserDefaults.standard.set(token.map { String(format: "%02x", $0) }.joined(), forKey: "pushToken")
        NotificationCenter.default.post(name: .init("pushReady"), object: nil)
    }
    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        NotificationCenter.default.post(name: .init("pushError"), object: error.localizedDescription)
    }
}
