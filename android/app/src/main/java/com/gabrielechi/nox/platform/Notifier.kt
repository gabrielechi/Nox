package com.gabrielechi.nox.platform

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.gabrielechi.nox.MainActivity
import com.gabrielechi.nox.R
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.ChatMessage
import com.gabrielechi.nox.core.chat.ChatMessageKind
import com.gabrielechi.nox.core.i18n.Texts
import java.util.Locale

/**
 * Notifications of new messages: one per conversation, MessagingStyle, with the text only when the user allows the
 * preview (otherwise "Open NOX to read it"). The texts never leave the device: they are decrypted locally.
 */
class Notifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)
    private val recent = HashMap<String, ArrayDeque<NotificationCompat.MessagingStyle.Message>>()

    fun createChannels() {
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, Texts.t("AndroidNotificationChannelMessages"), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setShowBadge(true)
            },
        )
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, Texts.t("AndroidNotificationChannelService"), NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            },
        )
    }

    val canNotify: Boolean
        get() = manager.areNotificationsEnabled() &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun showMessages(conversation: String, displayName: String, messages: List<ChatMessage>, preview: Boolean) {
        if (!canNotify || messages.isEmpty()) return
        val key = conversation.lowercase(Locale.ROOT)
        val sender = Person.Builder().setName(displayName).setKey(key).build()
        val lines = synchronized(recent) {
            val queue = recent.getOrPut(key) { ArrayDeque() }
            for (message in messages) {
                val text = if (preview) previewOf(message) else Texts.t("ChatNotificationPrivate")
                queue.addLast(NotificationCompat.MessagingStyle.Message(text, message.shownAtUtc.toEpochMilli(), sender))
                while (queue.size > MAXIMUM_LINES) queue.removeFirst()
            }
            queue.toList()
        }
        val me = Person.Builder().setName(Texts.t("Me")).build()
        val style = NotificationCompat.MessagingStyle(me)
        if (preview) {
            lines.forEach(style::addMessage)
        } else {
            val count = lines.size
            style.addMessage(
                NotificationCompat.MessagingStyle.Message(
                    if (count == 1) Texts.t("ChatNotificationTitle", displayName) else Texts.t("ChatNotificationTitleMany", count, displayName),
                    System.currentTimeMillis(),
                    sender,
                ),
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ACCENT)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL_MESSAGES)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setColor(ACCENT)
                    .setContentTitle("NOX")
                    .setContentText(Texts.t("ChatNotificationPrivate"))
                    .build(),
            )
            .setContentIntent(openConversation(conversation))
            .setShortcutId(key)
            .build()
        try {
            manager.notify(idOf(key), notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the call.
        }
    }

    fun cancelConversation(conversation: String) {
        val key = conversation.lowercase(Locale.ROOT)
        synchronized(recent) { recent.remove(key) }
        manager.cancel(idOf(key))
    }

    fun cancelAll() {
        synchronized(recent) { recent.clear() }
        manager.cancelAll()
    }

    /** Notification of the foreground service that keeps the real-time connection open. */
    fun serviceNotification() = NotificationCompat.Builder(context, CHANNEL_SERVICE)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(ACCENT)
        .setContentTitle(Texts.t("AndroidBackgroundNotificationTitle"))
        .setContentText(Texts.t("AndroidBackgroundNotificationText"))
        .setOngoing(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setContentIntent(openConversation(null))
        .build()

    private fun previewOf(message: ChatMessage): String = when (message.kind) {
        ChatMessageKind.File -> ChatFormat.preview(message)
        else -> message.text.orEmpty()
    }

    private fun openConversation(conversation: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (conversation != null) putExtra(MainActivity.EXTRA_CONVERSATION, conversation)
        }
        return PendingIntent.getActivity(
            context,
            conversation?.lowercase(Locale.ROOT)?.hashCode() ?: 0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun idOf(key: String) = 1000 + (key.hashCode() and 0x3FFFFFFF)

    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_SERVICE = "background"
        const val SERVICE_NOTIFICATION_ID = 1
        private const val MAXIMUM_LINES = 6
        private const val ACCENT = 0xFF1FA46A.toInt()
    }
}
