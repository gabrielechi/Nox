package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.json.Base64Serializer
import com.gabrielechi.nox.core.json.EMPTY_GUID
import com.gabrielechi.nox.core.json.InstantSerializer
import com.gabrielechi.nox.core.json.UuidSerializer
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

// The chat history as stored in the local archive. Names and JSON shape are those of the desktop clients, so an
// archive exported on Windows or macOS opens here and the other way round.

private typealias Guid = @Serializable(UuidSerializer::class) UUID
private typealias Time = @Serializable(InstantSerializer::class) Instant
private typealias B64 = @Serializable(Base64Serializer::class) ByteArray

@Serializable
enum class ChatDirection { Incoming, Outgoing }

@Serializable
enum class ChatMessageKind {
    Text,
    File,

    /** Message of NOX itself in the conversation ("a message could not be decrypted"…). */
    Notice,
}

@Serializable
enum class ChatMessageStatus {
    /** Outgoing, not yet accepted by the server. */
    Sending,

    /** Outgoing, stored by the server for the recipient. */
    Sent,

    /** Outgoing, not sent ("Retry"). */
    Failed,
    Received,

    /** Incoming from an identity that differs from the trusted one: hidden until accepted. */
    Blocked,

    /** Attachment saved on this device. */
    Downloaded,

    /** Attachment no longer on the server (24 h). */
    Expired,
}

@Serializable
data class ChatAttachment(
    val transferId: Guid = EMPTY_GUID,
    val fileName: String = "",
    val size: Long = 0,
    val fileCount: Int = 1,
    /** Downloaded (incoming) or original (outgoing) file on this device: a path or a content URI. */
    val localPath: String? = null,
    val expiresAtUtc: Time? = null,
    /** Small JPEG preview of a photo or video, made by the sender and sent inside the encrypted message. */
    val thumbnail: B64? = null,
    /** "image" or "video" when [thumbnail] is set. */
    val mediaKind: String? = null,
    /**
     * The single files of a photo or video message (see [ChatMedia]), once they are on this device: kept encrypted by
     * NOX (received) or where the user has them (sent). Null for the other files and for those saved by the versions
     * without the viewer, which have only [localPath].
     */
    val media: List<ChatMediaFile>? = null,
) {
    /** The files are on this device, in NOX's media folder or at [localPath]. */
    val isOnDevice: Boolean get() = localPath != null || !media.isNullOrEmpty()
}

/** One file of a photo or video message on this device. */
@Serializable
data class ChatMediaFile(
    val fileName: String = "",
    val size: Long = 0,
    /** Where the user has the file (sent from this device), a path or a content URI; null when NOX keeps it. */
    val localPath: String? = null,
    /** Name inside the media folder of the account, "conversation folder/file" (see [ChatMediaStore]). */
    val storedName: String? = null,
    /** Key of the encrypted copy. It is only here, inside the encrypted archive of the chat. */
    val key: B64? = null,
)

@Serializable
data class ChatMessage(
    /** Chosen by the sender's client: the same on both sides (deduplication, import). */
    val localId: Guid,
    /** Id of the server mailbox (incoming messages, outgoing ones once sent). */
    val serverId: Guid? = null,
    val conversation: String = "",
    val direction: ChatDirection = ChatDirection.Incoming,
    val kind: ChatMessageKind = ChatMessageKind.Text,
    val text: String? = null,
    val attachment: ChatAttachment? = null,
    /** Time of sending, by the sender's clock: shown, never used for ordering. */
    val sentAtUtc: Time = Instant.EPOCH,
    /** When this device received the message (incoming only), by this device's clock. */
    val receivedAtUtc: Time? = null,
    val status: ChatMessageStatus = ChatMessageStatus.Received,
    /** Key of a localized text explaining a failure or a notice. */
    val noticeKey: String? = null,
    val noticeArgument: String? = null,
    /** The message this one answers. */
    val replyTo: ChatQuote? = null,
) {
    /** Position in the conversation, always by this device's clock (creation or arrival). */
    val orderUtc: Instant
        get() = if (direction == ChatDirection.Incoming && receivedAtUtc != null) receivedAtUtc else sentAtUtc

    /** Time shown in the bubble: the sending time, never later than the arrival on this device. */
    val shownAtUtc: Instant
        get() = if (direction == ChatDirection.Incoming && receivedAtUtc != null && sentAtUtc > receivedAtUtc) receivedAtUtc else sentAtUtc

    val isVisible: Boolean get() = status != ChatMessageStatus.Blocked
}

/** Identity keys seen in a message, waiting for the fingerprint check. */
@Serializable
class PendingIdentity(
    val x25519IdentityPublicKey: B64 = ByteArray(0),
    val ed25519IdentityPublicKey: B64 = ByteArray(0),
    /** ML-DSA-65 identity key (NOX 5.0); null only in archives written by NOX 4.x. */
    val mlDsaIdentityPublicKey: B64? = null,
    val fingerprint: String = "",
) {
    fun sameKeys(x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray): Boolean =
        x25519IdentityPublicKey.contentEquals(x25519) && ed25519IdentityPublicKey.contentEquals(ed25519) &&
            mlDsaIdentityPublicKey?.contentEquals(mlDsa) == true
}

@Serializable
data class ChatConversation(
    /** Username of the other person, as the server spells it. Lookups ignore case. */
    val username: String,
    val displayName: String = username,
    val createdAtUtc: Time = Instant.EPOCH,
    val archived: Boolean = false,
    /** True once the fingerprint was compared. */
    val verified: Boolean = false,
    /** Keys of a trusted contact that changed: its messages are held until "Verify and accept". */
    val pendingIdentity: PendingIdentity? = null,
    /** Keys of someone who wrote first and is not trusted yet: readable, replying needs the fingerprint check. */
    val unverifiedIdentity: PendingIdentity? = null,
    val lastReadMessageId: Guid? = null,
    /** Trusted with the fingerprint of NOX 4.x (no ML-DSA key): the new fingerprint must be compared. */
    val needsReverification: Boolean = false,
) {
    /** The composer is off until the fingerprint is compared. */
    val awaitsVerification: Boolean get() = (unverifiedIdentity != null || needsReverification) && !verified
}

/** A conversation with what the list of chats shows about it. */
data class ConversationSummary(
    val conversation: ChatConversation,
    val lastMessage: ChatMessage?,
    val unreadCount: Int,
    val lastActivityUtc: Instant,
)
