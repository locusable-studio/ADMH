import Foundation
import UserNotifications

enum Reminders {
    static func allowed() async -> Bool {
        let settings = await UNUserNotificationCenter.current().notificationSettings()
        return [.authorized,.provisional,.ephemeral].contains(settings.authorizationStatus)
    }

    static func authorize() async throws {
        let granted = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
        guard granted else { throw NSError(domain: "ADMH", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "请在系统设置中允许 ADMH 发送提醒。")]) }
    }

    static func reconcile(_ cards: [Recall]) async throws {
        let center = UNUserNotificationCenter.current()
        let prefix = "admh.todo."
        var wanted: [String: Recall] = [:]
        for card in cards where card.completed != true && card.archived != true && ["todo", "待办", "任务"].contains(card.category) {
            if let id = card.reminderID, card.reminderAt != nil { wanted[prefix + id.uuidString] = card }
        }
        let pending = await center.pendingNotificationRequests()
        let delivered = await center.deliveredNotifications()
        try Task.checkCancellation()
        center.removePendingNotificationRequests(withIdentifiers: pending.map(\.identifier).filter { $0.hasPrefix(prefix) && wanted[$0] == nil })
        center.removeDeliveredNotifications(withIdentifiers: delivered.map(\.request.identifier).filter { $0.hasPrefix(prefix) && wanted[$0] == nil })
        for (id, card) in wanted {
            guard let at = card.reminderAt, at > Date() else { continue }
            if pending.contains(where: { $0.identifier == id && $0.content.title == card.title && $0.content.body == card.detail && ($0.content.userInfo["at"] as? Double) == at.timeIntervalSince1970 }) { continue }
            let content = UNMutableNotificationContent()
            content.title = card.title
            content.body = card.detail
            content.sound = .default
            content.userInfo = ["at": at.timeIntervalSince1970]
            let components = Calendar.current.dateComponents([.calendar, .timeZone, .year, .month, .day, .hour, .minute, .second], from: at)
            try Task.checkCancellation()
            try await center.add(UNNotificationRequest(identifier: id, content: content, trigger: UNCalendarNotificationTrigger(dateMatching: components, repeats: false)))
        }
    }
}
