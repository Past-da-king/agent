import AgentProtocol
import UserNotifications

/// Swaps the generic "Hina / New message" for the real words. The node sealed them with the key this phone made
/// (AES-256-GCM, `enc` in the payload), so Apple never sees them. Any failure leaves the generic text in place.
final class NotificationService: UNNotificationServiceExtension {
    private var handler: ((UNNotificationContent) -> Void)?
    private var best: UNMutableNotificationContent?

    override func didReceive(_ request: UNNotificationRequest, withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void) {
        handler = contentHandler
        let content = (request.content.mutableCopy() as? UNMutableNotificationContent) ?? UNMutableNotificationContent()
        best = content
        if let enc = content.userInfo["enc"] as? String, let key = PushCrypto.loadKey(), let opened = PushCrypto.open(enc, key: key) {
            content.title = opened.title
            content.body = opened.body
            if let chat = content.userInfo["chat"] as? String, content.threadIdentifier.isEmpty == false {
                content.threadIdentifier = chat == "main" ? content.threadIdentifier : "agent.chat.\(chat)"
            }
        }
        contentHandler(content)
    }

    override func serviceExtensionTimeWillExpire() {
        if let handler, let best { handler(best) }
    }
}
