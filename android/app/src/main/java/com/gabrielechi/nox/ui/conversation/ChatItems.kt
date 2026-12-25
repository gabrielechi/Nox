package com.gabrielechi.nox.ui.conversation

import androidx.compose.runtime.Immutable
import com.gabrielechi.nox.core.chat.ChatConversation
import com.gabrielechi.nox.core.chat.ChatDirection
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.ChatMessage
import com.gabrielechi.nox.core.chat.ChatMessageKind
import com.gabrielechi.nox.core.chat.ChatQuote
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** One row of the conversation, newest first (the list is drawn from the bottom). */
@Immutable
sealed interface ChatItem {
    val key: String

    data class Day(val label: String, val date: LocalDate) : ChatItem {
        override val key get() = "day-$date"
    }

    data class UnreadMarker(val count: Int) : ChatItem {
        override val key get() = "unread"
    }

    data class Notice(val id: UUID, val text: String, val time: String) : ChatItem {
        override val key get() = id.toString()
    }

    data class Bubble(
        val message: ChatMessage,
        /** First of a group of consecutive messages of the same side (drawn on top). */
        val first: Boolean,
        /** Last of the group: it gets the small corner and the extra space below. */
        val last: Boolean,
        val time: String,
        /** What the message answers: from the original when it is on this device, else as the reply tells it. */
        val quote: ChatQuote? = null,
        /** The original of [quote], when it is in this conversation. */
        val quoted: ChatMessage? = null,
    ) : ChatItem {
        override val key get() = message.localId.toString()
        val outgoing get() = message.direction == ChatDirection.Outgoing
    }
}

/** What the banner above the messages says (and what "Verify" will do). */
enum class ConversationBanner { IdentityChanged, UnverifiedSender, Reverify, NewContact }

fun ChatConversation.banner(isSelf: Boolean): ConversationBanner? = when {
    isSelf -> null
    pendingIdentity != null -> ConversationBanner.IdentityChanged
    unverifiedIdentity != null && !verified -> ConversationBanner.UnverifiedSender
    needsReverification && !verified -> ConversationBanner.Reverify
    !verified -> ConversationBanner.NewContact
    else -> null
}

object ChatItems {
    private val GROUP_GAP: Duration = Duration.ofMinutes(4)

    /**
     * Builds the rows from the messages in archive order (oldest first): day separators, the "new messages" marker
     * before the first unread one ([firstUnread]), the grouping of consecutive bubbles and the messages they quote
     * ([self]: conversation with oneself).
     */
    fun build(
        messages: List<ChatMessage>,
        firstUnread: UUID?,
        self: Boolean = false,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<ChatItem> {
        val visible = messages.filter { it.isVisible }
        val quotable = if (visible.none { it.replyTo != null }) emptyMap()
        else visible.filter { it.kind != ChatMessageKind.Notice }.associateBy { it.localId }
        val rows = ArrayList<ChatItem>(visible.size + 8)
        var lastDay: LocalDate? = null
        var unreadCount = 0
        if (firstUnread != null) {
            val index = visible.indexOfFirst { it.localId == firstUnread }
            if (index >= 0) unreadCount = visible.size - index
        }
        for ((index, message) in visible.withIndex()) {
            val day = ChatFormat.localDay(message.orderUtc, zone)
            if (day != lastDay) {
                rows += ChatItem.Day(ChatFormat.day(message.orderUtc, today, zone), day)
                lastDay = day
            }
            if (message.localId == firstUnread) rows += ChatItem.UnreadMarker(unreadCount)
            if (message.kind == ChatMessageKind.Notice) {
                rows += ChatItem.Notice(message.localId, ChatFormat.notice(message), ChatFormat.time(message.shownAtUtc, zone))
                continue
            }
            val previous = visible.getOrNull(index - 1)
            val next = visible.getOrNull(index + 1)
            val quoted = message.replyTo?.let { quotable[it.messageId] }
            rows += ChatItem.Bubble(
                message = message,
                first = !joined(previous, message, zone) || message.localId == firstUnread,
                last = !joined(message, next, zone) || next?.localId == firstUnread,
                time = ChatFormat.time(message.shownAtUtc, zone),
                quote = if (quoted != null) ChatQuote.of(quoted, self) else message.replyTo,
                quoted = quoted,
            )
        }
        return rows.asReversed().toList()
    }

    private fun joined(a: ChatMessage?, b: ChatMessage?, zone: ZoneId): Boolean {
        if (a == null || b == null) return false
        if (a.kind == ChatMessageKind.Notice || b.kind == ChatMessageKind.Notice) return false
        if (a.direction != b.direction) return false
        if (ChatFormat.localDay(a.orderUtc, zone) != ChatFormat.localDay(b.orderUtc, zone)) return false
        return Duration.between(a.orderUtc, b.orderUtc).abs() <= GROUP_GAP
    }
}
