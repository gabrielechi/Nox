import Foundation
import NoxCore

/// One row of the conversation, oldest first (the scroll view is anchored at the bottom).
enum ChatItem: Identifiable, Equatable {
    case day(label: String, date: Date)
    case unreadMarker(count: Int)
    case notice(id: UUID, text: String, time: String)
    case bubble(Bubble)

    struct Bubble: Equatable {
        var message: ChatMessage
        /// First of a group of consecutive messages of the same side.
        var first: Bool
        /// Last of the group: it gets the small corner and the extra space below.
        var last: Bool
        var time: String
        var outgoing: Bool { message.direction == .outgoing }
    }

    var id: String {
        switch self {
        case .day(_, let date): "day-\(date.timeIntervalSince1970)"
        case .unreadMarker: "unread"
        case .notice(let id, _, _): id.uuidString
        case .bubble(let bubble): bubble.message.localId.uuidString
        }
    }
}

/// What the banner above the messages says (and what "Verify" will do).
enum ConversationBanner: Equatable {
    case identityChanged, unverifiedSender, reverify, newContact
}

extension ChatConversation {
    func banner(isSelf: Bool) -> ConversationBanner? {
        if isSelf { return nil }
        if pendingIdentity != nil { return .identityChanged }
        if unverifiedIdentity != nil && !verified { return .unverifiedSender }
        if needsReverification && !verified { return .reverify }
        if !verified { return .newContact }
        return nil
    }
}

enum ChatItems {
    static let groupGap: TimeInterval = 4 * 60

    /// Day separators, the "new messages" marker before the first unread message and the grouping of consecutive
    /// bubbles, from the messages in archive order (oldest first).
    static func build(_ messages: [ChatMessage], firstUnread: UUID?, now: Date = Date(),
                      zone: TimeZone = .current) -> [ChatItem] {
        let visible = messages.filter(\.isVisible)
        var rows: [ChatItem] = []
        var lastDay: Date?
        let unreadCount = firstUnread.flatMap { id in visible.firstIndex { $0.localId == id } }.map { visible.count - $0 } ?? 0
        for (index, message) in visible.enumerated() {
            let day = ChatFormat.localDay(message.orderUtc, zone: zone)
            if day != lastDay {
                rows.append(.day(label: ChatFormat.day(message.orderUtc, now: now, zone: zone), date: day))
                lastDay = day
            }
            if message.localId == firstUnread { rows.append(.unreadMarker(count: unreadCount)) }
            if message.kind == .notice {
                rows.append(.notice(id: message.localId, text: ChatFormat.notice(message),
                                    time: ChatFormat.time(message.shownAtUtc, zone: zone)))
                continue
            }
            let previous = index > 0 ? visible[index - 1] : nil
            let next = index + 1 < visible.count ? visible[index + 1] : nil
            rows.append(.bubble(.init(
                message: message,
                first: !joined(previous, message, zone) || message.localId == firstUnread,
                last: !joined(message, next, zone) || next?.localId == firstUnread,
                time: ChatFormat.time(message.shownAtUtc, zone: zone))))
        }
        return rows
    }

    private static func joined(_ a: ChatMessage?, _ b: ChatMessage?, _ zone: TimeZone) -> Bool {
        guard let a, let b, a.kind != .notice, b.kind != .notice, a.direction == b.direction else { return false }
        guard ChatFormat.localDay(a.orderUtc, zone: zone) == ChatFormat.localDay(b.orderUtc, zone: zone) else { return false }
        return abs(a.orderUtc.timeIntervalSince(b.orderUtc)) <= groupGap
    }
}
