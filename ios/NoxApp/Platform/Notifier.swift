import Foundation
import NoxCore
import UserNotifications

/// Local notifications for new messages: one thread per conversation, the text only when the preview is on. The
/// server never sends pushes (no APNs): messages are fetched while the app runs or in a background refresh.
@MainActor
final class Notifier: NSObject, UNUserNotificationCenterDelegate {
    nonisolated static let conversationKey = "conversation"
    private let center = UNUserNotificationCenter.current()
    /// A tapped notification: the conversation to open.
    var onOpen: (@MainActor (String) -> Void)?

    override init() {
        super.init()
        center.delegate = self
    }

    func requestPermission() async -> Bool {
        (try? await center.requestAuthorization(options: [.alert, .sound, .badge])) ?? false
    }

    func isAllowed() async -> Bool {
        let settings = await center.notificationSettings()
        return settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
    }

    func show(conversation: String, title: String, messages: [ChatMessage], preview: Bool) {
        for message in messages.suffix(5) {
            let content = UNMutableNotificationContent()
            content.title = title
            content.body = preview ? ChatFormat.preview(message) : tr("IosNewMessage")
            content.sound = .default
            content.threadIdentifier = conversation.lowercased()
            content.userInfo = [Self.conversationKey: conversation]
            let request = UNNotificationRequest(identifier: message.localId.uuidString, content: content, trigger: nil)
            center.add(request)
        }
    }

    func cancel(conversation: String) {
        let key = conversation.lowercased()
        Task {
            let delivered = await center.deliveredNotifications()
            let ids = delivered.filter { $0.request.content.threadIdentifier == key }.map(\.request.identifier)
            center.removeDeliveredNotifications(withIdentifiers: ids)
        }
    }

    func cancelAll() {
        center.removeAllDeliveredNotifications()
        center.removeAllPendingNotificationRequests()
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification)
        async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        guard let name = response.notification.request.content.userInfo[Self.conversationKey] as? String else { return }
        await MainActor.run { onOpen?(name) }
    }
}
