package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.NetworkException
import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.api.ApiException
import com.gabrielechi.nox.core.api.PendingChatMessageResponse
import com.gabrielechi.nox.core.api.PreKeyBundleResponse
import com.gabrielechi.nox.core.api.SendChatMessageRequest
import com.gabrielechi.nox.core.api.TransferDetailResponse
import com.gabrielechi.nox.core.api.TransferSummaryResponse
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.CryptoFailure
import com.gabrielechi.nox.core.crypto.FileKeys
import com.gabrielechi.nox.core.crypto.FileMetadata
import com.gabrielechi.nox.core.crypto.KemPreKeyKind
import com.gabrielechi.nox.core.crypto.MessagePadding
import com.gabrielechi.nox.core.crypto.Pqxdh
import com.gabrielechi.nox.core.crypto.PqxdhHeader
import com.gabrielechi.nox.core.crypto.RecipientKeys
import com.gabrielechi.nox.core.json.Base64Serializer
import com.gabrielechi.nox.core.json.EMPTY_GUID
import com.gabrielechi.nox.core.json.InstantSerializer
import com.gabrielechi.nox.core.json.UuidSerializer
import com.gabrielechi.nox.core.vault.IdentityKeys
import com.gabrielechi.nox.core.vault.PreKeyManager
import com.gabrielechi.nox.core.vault.PreKeySynchronizationException
import com.gabrielechi.nox.core.vault.TrustedContact
import com.gabrielechi.nox.core.vault.UserKeyPayload
import com.gabrielechi.nox.core.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** What happened in the chat, for notifications and banners (the screens also follow [ChatStore.revision]). */
sealed interface ChatEvent {
    /** New messages to show and notify, after a batch has been stored and confirmed. */
    class MessagesReceived(val messages: List<ChatMessage>) : ChatEvent

    /** The keys of a contact changed (its messages are held), or the user settled them: verified, accepted or removed. */
    class IdentityChanged(val username: String) : ChatEvent

    /** A message could not be sent; [error] tells why. */
    class DeliveryFailed(val message: ChatMessage, val error: Throwable) : ChatEvent

    /** A message whose header names a sender different from the one known by the server was discarded. */
    class MessageRejected(val username: String) : ChatEvent

    /** A photo or video downloaded by itself was changed on the way: it was discarded, and deleted from the server. */
    class TamperedMediaRefused(val message: ChatMessage) : ChatEvent
}

/** How the keys offered by the server for a new chat relate to the trusted contacts. */
enum class RecipientTrust {
    /** Never verified (or verified only with the fingerprint of NOX 4.x). */
    FirstUse,

    /** A trusted contact whose keys changed. */
    KeysChanged,

    /** Exactly the trusted keys. */
    Trusted,
}

/** Keys of a person to start a chat with, and the fingerprint V2 to compare (64 hexadecimal characters). */
class RecipientCheck(val bundle: PreKeyBundleResponse, val fingerprint: String, val trust: RecipientTrust) {
    val username: String get() = bundle.username
}

/** What "Verify" does in an open conversation. */
sealed interface Verification {
    /** The keys of a trusted contact changed: compare [fingerprint], then [ChatService.acceptPendingIdentity]. */
    class PendingIdentity(val fingerprint: String) : Verification

    /** Someone who wrote first: compare [fingerprint], then [ChatService.acceptUnverifiedIdentity]. */
    class FirstContact(val fingerprint: String) : Verification

    /** A trusted contact: compare [fingerprint] again, then [ChatService.markVerified]. */
    class TrustedContact(val fingerprint: String) : Verification

    /** No keys of NOX 5.0 to compare yet: the keys come from the server ([ChatService.checkRecipient]). */
    data object FromServer : Verification

    /** Oneself, or already verified. */
    data object None : Verification
}

/**
 * End-to-end encrypted 1-to-1 chat, compatible with NOX 5.x on Windows and macOS. Every message is a new PQXDH
 * agreement (no ratchet): the sender takes a fresh bundle with an ML-KEM prekey, seals the padded JSON body and
 * posts it to the server mailbox; the recipient downloads, verifies the sender identity, decrypts, stores the message
 * in the local archive, removes the used one-time prekeys from the vault, saves the vault once per batch and only
 * then confirms. Identities are X25519 + Ed25519 + ML-DSA-65 (fingerprint V2); messages of older versions become a
 * notice asking the sender to update.
 *
 * Every function is safe to call from any coroutine: the archive is thread-safe and the vault is changed only inside
 * [VaultSession.edit].
 */
class ChatService(
    private val api: ApiClient,
    private val vault: VaultSession,
    val store: ChatStore,
    /** Photos and videos received, kept by NOX on this device. */
    val media: ChatMediaStore,
    private val preKeys: PreKeyManager,
    storage: AttachmentStorage,
    private val thumbnails: ThumbnailMaker? = null,
    private val now: () -> Instant = Instant::now,
) {
    private val transfers = ChatTransfers(api, storage)
    private val receiveGate = Mutex()
    private val receiveAgain = AtomicBoolean()
    private val transferGate = Mutex()
    private val bundles = HashMap<String, Pair<PreKeyBundleResponse, Instant>>()
    private val progress = ConcurrentHashMap<UUID, TransferProgress>()
    private val pendingUploads = ConcurrentHashMap<UUID, List<OutgoingFile>>()
    private val downloadingFlow = MutableStateFlow<Set<UUID>>(emptySet())
    private val automaticGate = Mutex()
    private val automaticAgain = AtomicBoolean()
    private val automaticAttempts = ConcurrentHashMap<UUID, Int>()
    private val eventFlow = MutableSharedFlow<ChatEvent>(extraBufferCapacity = 64)

    val events: SharedFlow<ChatEvent> = eventFlow.asSharedFlow()

    val username: String get() = vault.session.username

    fun isSelf(name: String): Boolean = name.trim().equals(username, ignoreCase = true)

    /** Messages whose files are being downloaded now, also by NOX itself. */
    val downloading: StateFlow<Set<UUID>> = downloadingFlow.asStateFlow()

    /** Photos and videos of verified contacts are downloaded as they arrive ([downloadPendingMedia]). */
    @Volatile
    var autoDownloadMedia: Boolean = false

    /** Progress of the upload or download of the attachment of [localId], while it runs. */
    fun progress(localId: UUID): TransferProgress? = progress[localId]

    // ------------------------------------------------------------------ conversations

    /**
     * Checks that [name] can receive chat messages and returns its keys (identity and a claimed ML-KEM prekey). The
     * bundle is kept for the first message, so no key is wasted.
     */
    suspend fun checkRecipient(name: String): RecipientCheck {
        val bundle = TransferKeyExchange.bundle(api, name.trim())
        synchronized(bundles) { bundles[bundle.username.lowercase(Locale.ROOT)] = bundle to now() }
        val fingerprint = IdentityKeys.fingerprint(bundle.username, bundle.x25519IdentityPublicKey, bundle.ed25519IdentityPublicKey, bundle.mlDsaIdentityPublicKey!!)
        val trust = vault.edit { keys ->
            val contact = keys.findContact(bundle.username)
            when {
                contact?.mlDsaIdentityPublicKey == null -> RecipientTrust.FirstUse
                IdentityKeys.matches(contact, bundle.x25519IdentityPublicKey, bundle.ed25519IdentityPublicKey, bundle.mlDsaIdentityPublicKey) -> RecipientTrust.Trusted
                else -> RecipientTrust.KeysChanged
            }
        }
        return RecipientCheck(bundle, fingerprint, trust)
    }

    /**
     * Opens the chat with the person of [check]. For [RecipientTrust.FirstUse] and [RecipientTrust.KeysChanged] call it
     * only after the user compared the fingerprint: the keys become the trusted ones and the vault is saved.
     */
    suspend fun startChat(check: RecipientCheck): ChatConversation {
        val bundle = check.bundle
        var existed = false
        vault.edit { keys ->
            val contact = keys.findContact(bundle.username)
            existed = contact != null
            if (check.trust != RecipientTrust.Trusted) {
                val trusted = contact?.takeIf { it.mlDsaIdentityPublicKey != null } ?: TrustedContact(username = bundle.username).also {
                    contact?.let(keys.trustedContacts::remove)
                    keys.trustedContacts += it
                }
                trusted.x25519IdentityPublicKey = bundle.x25519IdentityPublicKey
                trusted.ed25519IdentityPublicKey = bundle.ed25519IdentityPublicKey
                trusted.mlDsaIdentityPublicKey = bundle.mlDsaIdentityPublicKey
                trusted.fingerprint = check.fingerprint
                trusted.trustedAtUtc = now()
                vault.save()
            }
        }
        val existing = store.find(bundle.username)
        val verified = check.trust != RecipientTrust.Trusted || (existed && existing == null) || existing?.verified == true
        val conversation = openConversation(bundle.username, verified)
        if (verified) markVerified(bundle.username)
        return store.find(conversation.username) ?: conversation
    }

    fun openConversation(name: String, verified: Boolean): ChatConversation =
        store.ensureConversation(name, verified || isSelf(name))

    fun markVerified(name: String) {
        val conversation = store.find(name) ?: return
        if (conversation.verified && conversation.unverifiedIdentity == null && !conversation.needsReverification) return
        store.updateConversation(name) { it.copy(verified = true, unverifiedIdentity = null, needsReverification = false) }
        eventFlow.tryEmit(ChatEvent.IdentityChanged(conversation.username))
    }

    fun markRead(name: String) {
        val last = store.messages(name).lastOrNull { it.isVisible } ?: return
        store.markRead(name, last.localId)
    }

    /** What the "Verify" action of the conversation with [name] has to show. */
    suspend fun verification(name: String): Verification {
        val conversation = store.find(name) ?: return Verification.None
        if (isSelf(conversation.username)) return Verification.None
        conversation.pendingIdentity?.let { return Verification.PendingIdentity(it.fingerprint) }
        val unverified = conversation.unverifiedIdentity
        if (unverified != null && !conversation.verified) return Verification.FirstContact(unverified.fingerprint)
        val contact = vault.edit { it.findContact(conversation.username) }
        if (contact?.mlDsaIdentityPublicKey == null || conversation.needsReverification) return Verification.FromServer
        return Verification.TrustedContact(IdentityKeys.fingerprint(contact))
    }

    // ------------------------------------------------------------------ sending

    /** [replyTo] is the message this one answers, of the same conversation. */
    suspend fun sendText(name: String, text: String, replyTo: UUID? = null): ChatMessage {
        if (text.isBlank()) throw NoxException("ChatMessageEmpty")
        if (text.length > MAXIMUM_TEXT_LENGTH) throw NoxException("ChatMessageTooLong", MAXIMUM_TEXT_LENGTH)
        val conversation = openConversation(name, verified = false)
        val message = ChatMessage(
            localId = UUID.randomUUID(),
            conversation = conversation.username,
            direction = ChatDirection.Outgoing,
            kind = ChatMessageKind.Text,
            text = text,
            sentAtUtc = now(),
            status = ChatMessageStatus.Sending,
            replyTo = quoteOf(conversation.username, replyTo),
        )
        store.addMessage(message)
        return deliver(message.localId)
    }

    /** Sends one or more files as one attachment (one transfer, one bubble). [replyTo] as in [sendText]. */
    suspend fun sendFiles(name: String, files: List<OutgoingFile>, replyTo: UUID? = null): ChatMessage {
        if (files.isEmpty()) throw NoxException("SelectAtLeastOneFile")
        val conversation = openConversation(name, verified = false)
        val first = files.first()
        val message = ChatMessage(
            localId = UUID.randomUUID(),
            conversation = conversation.username,
            direction = ChatDirection.Outgoing,
            kind = ChatMessageKind.File,
            attachment = ChatAttachment(
                fileName = safeFileName(first.name),
                size = files.sumOf { maxOf(0L, it.length) },
                fileCount = files.size,
                localPath = first.reference,
                // Photos and videos are shown by the viewer, one by one, where the user has them.
                media = if (ChatMedia.kindOf(first.name) == null) null
                else files.map { ChatMediaFile(safeFileName(it.name), maxOf(0L, it.length), localPath = it.reference) },
            ),
            sentAtUtc = now(),
            status = ChatMessageStatus.Sending,
            replyTo = quoteOf(conversation.username, replyTo),
        )
        pendingUploads[message.localId] = files
        progress[message.localId] = TransferProgress(transfers.totalUploadBytes(files))
        store.addMessage(message)

        // Preview of a photo or video, made on this device before the upload: the bubble shows it at once.
        val kind = ChatThumbnails.mediaKindOf(first.name)
        val maker = thumbnails
        if (kind != null && maker != null) {
            val jpeg = withTimeoutOrNull(THUMBNAIL_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { runCatching { maker.create(first, kind) }.getOrNull() }
            }
            if (ChatThumbnails.isValid(jpeg))
                store.updateMessage(message.localId) { it.copy(attachment = it.attachment?.copy(thumbnail = jpeg, mediaKind = kind)) }
        }
        return deliver(message.localId)
    }

    private fun quoteOf(conversation: String, localId: UUID?): ChatQuote? =
        localId?.let { findInConversation(conversation, it) }?.takeIf(ChatQuote::canQuote)?.let { ChatQuote.of(it, isSelf(conversation)) }

    /** The message quoted by a reply, when it is on this device and shown. */
    fun findQuoted(reply: ChatMessage): ChatMessage? = reply.replyTo?.let { findInConversation(reply.conversation, it.messageId) }

    /**
     * A quote only leads to the conversation it is in: an id that names a message of another one (nobody should know
     * it) finds nothing.
     */
    private fun findInConversation(name: String, localId: UUID): ChatMessage? = store.findMessage(localId)
        ?.takeIf { it.isVisible && it.kind != ChatMessageKind.Notice && it.conversation.equals(name, ignoreCase = true) }

    suspend fun retry(localId: UUID): ChatMessage? {
        val message = store.findMessage(localId) ?: return null
        if (message.direction != ChatDirection.Outgoing || message.status != ChatMessageStatus.Failed) return message
        store.updateMessage(localId) { it.copy(status = ChatMessageStatus.Sending, noticeKey = null, noticeArgument = null) }
        return deliver(localId)
    }

    /**
     * Messages left in "Sending" by a previous run (the app was closed during the send) become "Failed", so they
     * can be sent again. Files to upload are no longer known after a restart.
     */
    fun failInterruptedSends() {
        store.batch {
            for (summary in store.conversations()) for (message in store.messages(summary.conversation.username)) {
                if (message.direction == ChatDirection.Outgoing && message.status == ChatMessageStatus.Sending && !pendingUploads.containsKey(message.localId))
                    store.updateMessage(message.localId) { it.copy(status = ChatMessageStatus.Failed, noticeKey = "ChatSendFailed") }
            }
        }
    }

    private suspend fun deliver(localId: UUID): ChatMessage {
        var message = store.findMessage(localId) ?: throw NoxException("TheRequestedResourceWasNotFound")
        val conversation = message.conversation
        try {
            if (message.kind == ChatMessageKind.File && message.attachment?.transferId == EMPTY_GUID)
                message = uploadAttachment(message)

            val bundle = takeChatBundle(conversation)
            val body = serializeBody(bodyFor(message))
            val padded = MessagePadding.pad(body)
            val sealed = try {
                vault.edit { keys ->
                    withContext(Dispatchers.Default) {
                        Pqxdh.seal(TransferKeyExchange.senderIdentity(username, keys), TransferKeyExchange.toPqxdhBundle(bundle), padded)
                    }
                }
            } finally {
                Bytes.wipe(body, padded)
            }
            if (sealed.ciphertext.size > MAXIMUM_CIPHERTEXT_BYTES) throw NoxException("ChatMessageTooLarge")

            val response = api.sendChatMessage(SendChatMessageRequest(bundle.username, sealed.serializedHeader, sealed.ciphertext))
            pendingUploads.remove(localId)
            return store.updateMessage(localId) { it.copy(status = ChatMessageStatus.Sent, serverId = response.messageId) } ?: message
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val (key, argument) = failureNotice(e, conversation)
            val failed = store.updateMessage(localId) {
                it.copy(status = ChatMessageStatus.Failed, noticeKey = key, noticeArgument = argument)
            } ?: message
            eventFlow.tryEmit(ChatEvent.DeliveryFailed(failed, e))
            return failed
        } finally {
            progress.remove(localId)
        }
    }

    private suspend fun uploadAttachment(message: ChatMessage): ChatMessage {
        val files = pendingUploads[message.localId] ?: throw FileNotFoundException(message.attachment?.fileName)
        val counter = progress.getOrPut(message.localId) { TransferProgress(transfers.totalUploadBytes(files)) }

        // Attachments use the key agreement of the file transfers: PQXDH with hybrid signatures (header version 3).
        val bundle = TransferKeyExchange.bundle(api, message.conversation)
        ensureTrustedIdentity(message.conversation, bundle)
        val secret = vault.edit { keys -> withContext(Dispatchers.Default) { TransferKeyExchange.createSenderSecret(bundle, username, keys) } }
        val created = try {
            transfers.upload(bundle, secret, files, counter)
        } finally {
            Bytes.wipe(secret.rootKey)
        }
        return store.updateMessage(message.localId) {
            it.copy(attachment = it.attachment?.copy(transferId = created.transferId, expiresAtUtc = created.expiresAtUtc))
        } ?: message
    }

    private suspend fun takeChatBundle(name: String): PreKeyBundleResponse {
        val cached = synchronized(bundles) { bundles.remove(name.lowercase(Locale.ROOT)) }
        val bundle = cached?.takeIf { Duration.between(it.second, now()) < CACHED_BUNDLE_LIFETIME }?.first
            ?: TransferKeyExchange.bundle(api, name)
        ensureTrustedIdentity(name, bundle)
        return bundle
    }

    /**
     * Compares the keys from the server with the trusted contact (or with the own vault for oneself). A contact trusted
     * by NOX 4.x (no ML-DSA key) is not enough: its fingerprint V2 must be compared first.
     */
    private suspend fun ensureTrustedIdentity(conversation: String, bundle: PreKeyBundleResponse) {
        val x25519 = bundle.x25519IdentityPublicKey
        val ed25519 = bundle.ed25519IdentityPublicKey
        val mlDsa = bundle.mlDsaIdentityPublicKey
        if (isSelf(bundle.username)) {
            if (!vault.edit { isOwnIdentity(it, x25519, ed25519, mlDsa) }) throw NoxException("ThePublicKeysForYourAccountAlt")
            return
        }
        val contact = vault.edit { it.findContact(bundle.username) }
        if (contact?.mlDsaIdentityPublicKey == null) throw NoxException("CheckAndVerifyTheRecipientFirst")
        if (IdentityKeys.matches(contact, x25519, ed25519, mlDsa)) return

        val name = store.ensureConversation(conversation).username
        if (store.find(name)?.pendingIdentity?.sameKeys(x25519, ed25519, mlDsa!!) != true) {
            store.updateConversation(name) { it.copy(pendingIdentity = newIdentity(name, x25519, ed25519, mlDsa!!)) }
            eventFlow.tryEmit(ChatEvent.IdentityChanged(name))
        }
        throw ChatIdentityChangedException(name)
    }

    // ------------------------------------------------------------------ receiving

    /**
     * Downloads the pending messages and processes them in batches of 100: deduplicate by server id → verify the
     * sender identity → decrypt → write to the local archive; then remove the used one-time prekeys from the vault
     * and save it once; then confirm to the server (unreadable messages too, after recording them); then refill the
     * prekeys. Concurrent calls are merged into one run. Returns the number of new messages.
     */
    suspend fun receivePending(): Int {
        if (!receiveGate.tryLock()) {
            receiveAgain.set(true)
            return 0
        }
        var total = 0
        try {
            while (true) {
                receiveAgain.set(false)
                val pending = api.pendingMessages(PENDING_BATCH_SIZE)
                if (pending.isEmpty()) {
                    if (receiveAgain.get()) continue
                    break
                }
                val received = ArrayList<ChatMessage>()
                val identityChanges = LinkedHashSet<String>()
                vault.edit { keys ->
                    var changed = false
                    withContext(Dispatchers.Default) {
                        store.batch { for (item in pending) changed = process(item, keys, received, identityChanges) || changed }
                    }
                    if (changed) vault.save()
                }
                api.acknowledgeMessages(pending.map { it.messageId })

                total += received.size
                identityChanges.forEach { eventFlow.tryEmit(ChatEvent.IdentityChanged(it)) }
                announce(received)
                if (pending.size < PENDING_BATCH_SIZE && !receiveAgain.get()) break
            }
        } finally {
            receiveGate.unlock()
        }
        if (total > 0) refreshPreKeys()
        return total
    }

    /**
     * Files sent with "Send files" (NOX 3.x, or NOX 4.0 before the chat) become file messages of the conversation with
     * the sender: the transfer stays on the server until it is downloaded from the bubble, as the attachments. The
     * identity in the transfer header is checked like the one of a chat message. Returns the new messages.
     */
    suspend fun receiveTransfers(): Int {
        if (!transferGate.tryLock()) return 0
        try {
            val inbox = api.inbox().filter { !store.hasMessage(it.transferId) }
            val received = ArrayList<ChatMessage>()
            val identityChanges = LinkedHashSet<String>()
            for (transfer in inbox) {
                val detail = try {
                    api.transferDetail(transfer.transferId)
                } catch (e: ApiException) {
                    if (e.isNotFoundOrGone) continue
                    throw e
                }
                vault.edit { keys ->
                    withContext(Dispatchers.Default) { store.batch { processTransfer(transfer, detail, keys, received, identityChanges) } }
                }
            }
            identityChanges.forEach { eventFlow.tryEmit(ChatEvent.IdentityChanged(it)) }
            announce(received)
            return received.size
        } finally {
            transferGate.unlock()
        }
    }

    /** Tops up the prekeys on the server when they run low (also on the PreKeysLow signal). */
    suspend fun refreshPreKeys(): Boolean = try {
        vault.edit { keys ->
            if (preKeys.ensurePreKeys(api, keys)) {
                vault.save()
                true
            } else {
                false
            }
        }
    } catch (_: PreKeySynchronizationException) {
        // Handled at the next sign-in, where the identity can be restored with the user's confirmation.
        false
    }

    private fun announce(received: List<ChatMessage>) {
        val visible = received.filter { it.isVisible && it.kind != ChatMessageKind.Notice }
        if (visible.isNotEmpty()) eventFlow.tryEmit(ChatEvent.MessagesReceived(visible))
    }

    /** One pending message. Returns true when the vault changed (prekeys consumed). */
    private fun process(
        item: PendingChatMessageResponse,
        keys: UserKeyPayload,
        received: MutableList<ChatMessage>,
        identityChanges: MutableSet<String>,
    ): Boolean {
        val header = readHeader(item.header)

        // A repeat after a crash before the confirmation: only the keys are removed again.
        if (store.hasServerMessage(item.messageId)) return header != null && consumeOneTimeKeys(keys, header)

        val sender = item.senderUsername
        if (header == null) {
            addNotice(sender, item, "ChatMessageUnreadable", received)
            return false
        }

        // The server says who sent the message, but only the keys in the header count: a different name is an attack.
        if (!header.senderUsername.equals(sender, ignoreCase = true)) {
            store.markServerMessageSeen(item.messageId)
            eventFlow.tryEmit(ChatEvent.MessageRejected(sender))
            return false
        }

        // A message of NOX 4.x (header version 2): without hybrid signatures, the sender must update.
        val mlDsa = header.senderMlDsaIdentityPublicKey
        if (header.version != Pqxdh.ML_DSA_HEADER_VERSION || mlDsa == null) {
            addNotice(sender, item, "ChatSenderMustUpdateNox", received)
            return consumeOneTimeKeys(keys, header)
        }

        val x25519 = header.senderX25519IdentityPublicKey
        val ed25519 = header.senderEd25519IdentityPublicKey
        var blocked = false
        var conversation = store.find(sender)
        when (classifySender(keys, sender, x25519, ed25519, mlDsa)) {
            SenderTrust.ForgedSelf -> {
                store.markServerMessageSeen(item.messageId)
                eventFlow.tryEmit(ChatEvent.MessageRejected(sender))
                return false
            }
            SenderTrust.Unknown -> {
                // Someone not among the trusted contacts: the chat opens with the messages, but the person is not
                // trusted (nor added to the contacts) until the fingerprint is compared.
                conversation = noteUnverifiedIdentity(conversation ?: store.ensureConversation(sender, verified = false), x25519, ed25519, mlDsa)
            }
            SenderTrust.Changed -> blocked = true
            SenderTrust.Trusted -> if (conversation == null) conversation = store.ensureConversation(sender, verified = true)
            SenderTrust.Self -> Unit
        }
        val name = (conversation ?: store.ensureConversation(sender, verified = isSelf(sender))).username

        val recipient = recipientKeys(keys, header)
        if (recipient == null) {
            addNotice(name, item, "ChatMessageKeysChanged", received)
            return false
        }

        val body = try {
            val padded = Pqxdh.open(recipient, header, item.header, item.ciphertext)
            val json = MessagePadding.unpad(padded)
            Bytes.wipe(padded)
            try {
                BodyJson.decodeFromString(ChatBody.serializer(), json.decodeToString())
            } finally {
                Bytes.wipe(json)
            }
        } catch (e: Exception) {
            addNotice(name, item, "ChatMessageUnreadable", received)
            return consumeOneTimeKeys(keys, header)
        }

        val vaultChanged = consumeOneTimeKeys(keys, header)
        var message = toMessage(body, item, name, blocked)
        if (message == null) {
            addNotice(name, item, "ChatMessageUnreadable", received)
            return vaultChanged
        }
        if (store.hasMessage(message.localId)) {
            // Our own message to ourselves, or a copy already imported: nothing new to show.
            store.markServerMessageSeen(item.messageId)
            return vaultChanged
        }
        message = message.copy(replyTo = readQuote(body.reply, message))
        if (blocked) {
            setPendingIdentityQuiet(name, x25519, ed25519, mlDsa)
            identityChanges += name
        }
        store.addMessage(message)
        received += store.findMessage(message.localId) ?: message
        return vaultChanged
    }

    /** One transfer of the inbox as a file message. Nothing is consumed: the keys are removed after the download. */
    private fun processTransfer(
        transfer: TransferSummaryResponse,
        detail: TransferDetailResponse,
        keys: UserKeyPayload,
        received: MutableList<ChatMessage>,
        identityChanges: MutableSet<String>,
    ) {
        val sender = transfer.senderUsername
        val base = ChatMessage(
            localId = transfer.transferId,
            direction = ChatDirection.Incoming,
            kind = ChatMessageKind.File,
            sentAtUtc = transfer.createdAtUtc,
            receivedAtUtc = now(),
            status = ChatMessageStatus.Received,
        )
        val identity = TransferKeyExchange.readSender(detail.x3dhHeader)
        if (identity == null || !identity.username.equals(sender, ignoreCase = true)) {
            addTransferNotice(base, sender, "ChatMessageUnreadable", received)
            return
        }
        // "Send files" of NOX 3.x/4.x (header 1 or 2): without hybrid signatures, the sender must update.
        val mlDsa = identity.mlDsa
        if (identity.version != Pqxdh.ML_DSA_HEADER_VERSION || mlDsa == null) {
            addTransferNotice(base, sender, "ChatSenderMustUpdateNox", received)
            return
        }
        val trust = classifySender(keys, sender, identity.x25519, identity.ed25519, mlDsa)
        if (trust == SenderTrust.ForgedSelf) {
            addTransferNotice(base, sender, "ChatMessageUnreadable", received)
            return
        }
        val blocked = trust == SenderTrust.Changed
        var conversation = store.ensureConversation(sender, verified = isSelf(sender) || (trust != SenderTrust.Unknown && !blocked))
        if (trust == SenderTrust.Unknown) conversation = noteUnverifiedIdentity(conversation, identity.x25519, identity.ed25519, mlDsa)

        // Names and sizes are in the encrypted metadata of each file.
        val files = try {
            val secret = TransferKeyExchange.createRecipientSecret(detail.x3dhHeader, username, keys)
            try {
                detail.files.sortedBy { it.fileIndex }.map { file ->
                    val fileKeys = FileKeys.derive(secret.rootKey, secret.contextId, file.fileIndex)
                    try {
                        FileMetadata.unprotect(file.fileHeader, fileKeys.metadataKey)
                    } finally {
                        fileKeys.wipe()
                    }
                }
            } finally {
                Bytes.wipe(secret.rootKey)
            }
        } catch (e: Exception) {
            addTransferNotice(base, conversation.username, "ChatMessageKeysChanged", received)
            return
        }
        if (files.isEmpty()) return

        val message = base.copy(
            conversation = conversation.username,
            status = if (blocked) ChatMessageStatus.Blocked else ChatMessageStatus.Received,
            attachment = ChatAttachment(
                transferId = transfer.transferId,
                fileName = safeFileName(files[0].originalFileName),
                size = files.sumOf { maxOf(0L, it.plaintextLength) },
                fileCount = files.size,
                expiresAtUtc = transfer.expiresAtUtc,
            ),
        )
        if (blocked) {
            setPendingIdentityQuiet(conversation.username, identity.x25519, identity.ed25519, mlDsa)
            identityChanges += conversation.username
        }
        store.addMessage(message)
        received += store.findMessage(message.localId) ?: message
    }

    /** How the identity in a message or transfer header relates to the trusted keys. */
    private enum class SenderTrust {
        /** Own account with the own keys (a message to oneself or from another device). */
        Self,

        /** Own name with keys that are not the own ones: discarded. */
        ForgedSelf,

        /** Trusted contact with exactly these keys (fingerprint V2 compared). */
        Trusted,

        /** Not a trusted contact, or trusted only by NOX 4.x (no ML-DSA key): readable, to verify. */
        Unknown,

        /** Trusted contact with different keys: held until "Verify and accept". */
        Changed,
    }

    private fun classifySender(keys: UserKeyPayload, sender: String, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray): SenderTrust {
        if (isSelf(sender)) return if (isOwnIdentity(keys, x25519, ed25519, mlDsa)) SenderTrust.Self else SenderTrust.ForgedSelf
        val contact = keys.findContact(sender)
        if (contact?.mlDsaIdentityPublicKey == null) return SenderTrust.Unknown
        return if (IdentityKeys.matches(contact, x25519, ed25519, mlDsa)) SenderTrust.Trusted else SenderTrust.Changed
    }

    private fun isOwnIdentity(keys: UserKeyPayload, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray?): Boolean =
        x25519.contentEquals(keys.x25519IdentityPublicKey) && ed25519.contentEquals(keys.ed25519IdentityPublicKey) &&
            mlDsa != null && mlDsa.contentEquals(IdentityKeys.mlDsaPublicKey(keys))

    private fun readHeader(serialized: ByteArray): PqxdhHeader? = try {
        Pqxdh.parseHeader(serialized)
    } catch (_: IllegalArgumentException) {
        null
    }

    /** The private keys named by the header, or null when this vault no longer has them. */
    private fun recipientKeys(keys: UserKeyPayload, header: PqxdhHeader): RecipientKeys? {
        val signed = TransferKeyExchange.findSignedPreKey(keys, header.recipientSignedPreKeyId) ?: return null
        val oneTime = header.recipientOneTimePreKeyId?.let { id -> keys.oneTimePreKeys.firstOrNull { it.keyId == id } ?: return null }
        val kem = TransferKeyExchange.kemPreKey(keys, header.recipientKemPreKeyKind, header.recipientKemPreKeyId) ?: return null
        return TransferKeyExchange.recipientKeys(username, keys, signed, oneTime, kem, header.version)
    }

    /** Removes from the vault the one-time prekeys used by a message (the last-resort key stays). */
    private fun consumeOneTimeKeys(keys: UserKeyPayload, header: PqxdhHeader): Boolean {
        var changed = false
        header.recipientOneTimePreKeyId?.let { id ->
            keys.oneTimePreKeys.firstOrNull { it.keyId == id }?.let { key ->
                Bytes.wipe(key.privateKey)
                keys.oneTimePreKeys.remove(key)
                vault.markOneTimePreKeyConsumed(id)
                changed = true
            }
        }
        if (header.recipientKemPreKeyKind == KemPreKeyKind.OneTime) {
            keys.kemOneTimePreKeys.firstOrNull { it.keyId == header.recipientKemPreKeyId }?.let { key ->
                Bytes.wipe(key.privateKey)
                keys.kemOneTimePreKeys.remove(key)
                vault.markKemPreKeyConsumed(key.keyId)
                changed = true
            }
        }
        return changed
    }

    private fun addNotice(name: String, item: PendingChatMessageResponse, key: String, received: MutableList<ChatMessage>) {
        val conversation = store.ensureConversation(name, verified = isSelf(name))
        val notice = ChatMessage(
            localId = UUID.randomUUID(),
            serverId = item.messageId,
            conversation = conversation.username,
            direction = ChatDirection.Incoming,
            kind = ChatMessageKind.Notice,
            sentAtUtc = item.createdAtUtc,
            receivedAtUtc = now(),
            status = ChatMessageStatus.Received,
            noticeKey = key,
            noticeArgument = conversation.username,
        )
        store.addMessage(notice)
        received += store.findMessage(notice.localId) ?: notice
    }

    private fun addTransferNotice(message: ChatMessage, name: String, key: String, received: MutableList<ChatMessage>) {
        val conversation = store.ensureConversation(name, verified = isSelf(name))
        val notice = message.copy(
            conversation = conversation.username,
            kind = ChatMessageKind.Notice,
            noticeKey = key,
            noticeArgument = conversation.username,
        )
        store.addMessage(notice)
        received += store.findMessage(notice.localId) ?: notice
    }

    private fun toMessage(body: ChatBody, item: PendingChatMessageResponse, conversation: String, blocked: Boolean): ChatMessage? {
        if (body.v != 1 || body.id == EMPTY_GUID) return null
        val time = now()
        val sentAt = body.sentAtUtc?.takeIf { it > Instant.EPOCH && it <= time + MAXIMUM_CLOCK_SKEW } ?: item.createdAtUtc
        val message = ChatMessage(
            localId = body.id,
            serverId = item.messageId,
            conversation = conversation,
            direction = ChatDirection.Incoming,
            sentAtUtc = sentAt,
            receivedAtUtc = time,
            status = if (blocked) ChatMessageStatus.Blocked else ChatMessageStatus.Received,
        )
        return when {
            body.type == "text" && body.text != null && body.text.length in 1..MAXIMUM_TEXT_LENGTH ->
                message.copy(kind = ChatMessageKind.Text, text = body.text)
            body.type == "file" && body.transferId != null && body.transferId != EMPTY_GUID -> {
                val withPreview = (body.media == "image" || body.media == "video") && ChatThumbnails.isValid(body.thumb)
                message.copy(
                    kind = ChatMessageKind.File,
                    attachment = ChatAttachment(
                        transferId = body.transferId,
                        fileName = safeFileName(body.fileName ?: ""),
                        size = maxOf(0L, body.size ?: 0L),
                        fileCount = maxOf(1, body.fileCount ?: 1),
                        expiresAtUtc = sentAt + ATTACHMENT_LIFETIME,
                        thumbnail = if (withPreview) body.thumb else null,
                        mediaKind = if (withPreview) body.media else null,
                    ),
                )
            }
            else -> null
        }
    }

    /**
     * The quote of a received reply. When the original is on this device the extract is taken from it, not from what the
     * sender says it was. A quote that cannot be read (another version of NOX) is left out: the message stays.
     */
    private fun readQuote(json: JsonElement?, message: ChatMessage): ChatQuote? {
        val reply = try {
            BodyJson.decodeFromJsonElement(ReplyBody.serializer(), json as? JsonObject ?: return null)
        } catch (_: IllegalArgumentException) { // also SerializationException
            return null
        }
        if (reply.id == EMPTY_GUID || reply.id == message.localId) return null
        val self = isSelf(message.conversation)
        val original = findInConversation(message.conversation, reply.id)
        // "Mine" is said by the sender: for this device it is the other person.
        return if (original != null) ChatQuote.of(original, self)
        else ChatQuote.create(reply.id, self || !reply.mine, reply.kind, reply.text, reply.fileCount ?: 1)
    }

    // ------------------------------------------------------------------ identity

    private fun newIdentity(name: String, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray) =
        PendingIdentity(x25519, ed25519, mlDsa, IdentityKeys.fingerprint(name, x25519, ed25519, mlDsa))

    /** Keys of a sender who is not a trusted contact, kept in the conversation (latest ones win). */
    private fun noteUnverifiedIdentity(conversation: ChatConversation, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray): ChatConversation {
        if (!conversation.verified && conversation.unverifiedIdentity?.sameKeys(x25519, ed25519, mlDsa) == true) return conversation
        return store.updateConversation(conversation.username) {
            it.copy(verified = false, unverifiedIdentity = newIdentity(it.username, x25519, ed25519, mlDsa))
        } ?: conversation
    }

    private fun setPendingIdentityQuiet(name: String, x25519: ByteArray, ed25519: ByteArray, mlDsa: ByteArray) {
        store.updateConversation(name) {
            if (it.pendingIdentity?.sameKeys(x25519, ed25519, mlDsa) == true) it
            else it.copy(pendingIdentity = newIdentity(it.username, x25519, ed25519, mlDsa))
        }
    }

    /**
     * "Verify": the user compared the fingerprint of someone who wrote first. Only now the person becomes a trusted
     * contact and the conversation can be answered.
     */
    suspend fun acceptUnverifiedIdentity(name: String) {
        val conversation = store.find(name) ?: return
        val identity = conversation.unverifiedIdentity?.takeIf { it.mlDsaIdentityPublicKey != null } ?: return
        trust(conversation.username, identity)
        store.updateConversation(conversation.username) { it.copy(unverifiedIdentity = null, needsReverification = false, verified = true) }
        eventFlow.tryEmit(ChatEvent.IdentityChanged(conversation.username))
    }

    /**
     * "Verify and accept": the new keys become the trusted ones and the held messages are shown. Call it after the
     * user compared the fingerprint ([PendingIdentity.fingerprint]).
     */
    suspend fun acceptPendingIdentity(name: String) {
        val conversation = store.find(name) ?: return
        val pending = conversation.pendingIdentity?.takeIf { it.mlDsaIdentityPublicKey != null } ?: return
        trust(conversation.username, pending)
        store.batch {
            store.updateConversation(conversation.username) { it.copy(pendingIdentity = null, needsReverification = false, verified = true) }
            store.messages(conversation.username).filter { it.status == ChatMessageStatus.Blocked }.forEach { message ->
                store.updateMessage(message.localId) { it.copy(status = ChatMessageStatus.Received) }
            }
        }
        eventFlow.tryEmit(ChatEvent.IdentityChanged(conversation.username))
    }

    /** "Ignore": the held messages of the unknown identity are discarded; the trusted keys stay. */
    fun ignorePendingIdentity(name: String) {
        val conversation = store.find(name)?.takeIf { it.pendingIdentity != null } ?: return
        store.batch {
            store.updateConversation(conversation.username) { it.copy(pendingIdentity = null) }
            store.messages(conversation.username).filter { it.status == ChatMessageStatus.Blocked }.forEach { store.deleteMessage(it.localId) }
        }
    }

    private suspend fun trust(name: String, identity: PendingIdentity) {
        vault.edit { keys ->
            val contact = keys.findContact(name) ?: TrustedContact(username = name).also { keys.trustedContacts += it }
            contact.x25519IdentityPublicKey = identity.x25519IdentityPublicKey
            contact.ed25519IdentityPublicKey = identity.ed25519IdentityPublicKey
            contact.mlDsaIdentityPublicKey = identity.mlDsaIdentityPublicKey
            contact.fingerprint = identity.fingerprint
            contact.trustedAtUtc = now()
            vault.save()
        }
    }

    /** Removes a trusted contact: the conversation needs the fingerprint check again before replying. */
    suspend fun removeContact(name: String) {
        val removed = vault.edit { keys ->
            val contact = keys.findContact(name) ?: return@edit null
            keys.trustedContacts.remove(contact)
            vault.save()
            contact
        } ?: return
        if (isSelf(removed.username) || store.find(removed.username) == null) return
        store.updateConversation(removed.username) {
            val mlDsa = removed.mlDsaIdentityPublicKey
            if (mlDsa != null) it.copy(verified = false, unverifiedIdentity = newIdentity(removed.username, removed.x25519IdentityPublicKey, removed.ed25519IdentityPublicKey, mlDsa))
            else it.copy(verified = false, needsReverification = true)
        }
        eventFlow.tryEmit(ChatEvent.IdentityChanged(removed.username))
    }

    /** The trusted contacts, sorted by name. */
    suspend fun contacts(): List<TrustedContact> = vault.edit { keys -> keys.trustedContacts.sortedBy { it.username.lowercase(Locale.ROOT) } }

    /**
     * NOX 5.0: contacts trusted with the fingerprint of NOX 4.x (no ML-DSA key) leave the trusted contacts; their
     * conversations ask to compare the fingerprint V2 again, with a notice explaining why. And NOX 4.0/4.1 trusted
     * whoever wrote first automatically: those contacts go back to "to verify". Saves the vault when it changed.
     */
    suspend fun reviewContacts() {
        vault.edit { keys ->
            val changed = reviewContactsWithoutMlDsa(keys) or reviewAutomaticallyTrustedContacts(keys)
            if (changed) vault.save()
        }
    }

    private fun reviewContactsWithoutMlDsa(keys: UserKeyPayload): Boolean {
        val legacy = keys.trustedContacts.filter { it.mlDsaIdentityPublicKey == null && !isSelf(it.username) }
        if (legacy.isEmpty()) return false
        store.batch {
            for (contact in legacy) {
                keys.trustedContacts.remove(contact)
                val conversation = store.find(contact.username) ?: continue
                if (conversation.needsReverification) continue
                store.updateConversation(conversation.username) {
                    it.copy(verified = false, needsReverification = it.unverifiedIdentity == null && it.pendingIdentity == null)
                }
                store.addMessage(
                    ChatMessage(
                        localId = UUID.randomUUID(),
                        conversation = conversation.username,
                        direction = ChatDirection.Incoming,
                        kind = ChatMessageKind.Notice,
                        sentAtUtc = now(),
                        receivedAtUtc = now(),
                        status = ChatMessageStatus.Received,
                        noticeKey = "ChatReverifyPostQuantum",
                        noticeArgument = conversation.username,
                    ),
                )
            }
        }
        return true
    }

    private fun reviewAutomaticallyTrustedContacts(keys: UserKeyPayload): Boolean {
        var changed = false
        store.batch {
            for (summary in store.conversations()) {
                val conversation = summary.conversation
                if (conversation.verified || conversation.pendingIdentity != null || isSelf(conversation.username)) continue
                val contact = keys.findContact(conversation.username) ?: continue
                val firstArrival = store.messages(conversation.username)
                    .filter { it.direction == ChatDirection.Incoming }
                    .mapNotNull { it.receivedAtUtc }
                    .minOrNull()
                if (firstArrival != null && Duration.between(firstArrival, contact.trustedAtUtc).abs() < Duration.ofMinutes(2)) {
                    val mlDsa = contact.mlDsaIdentityPublicKey
                    store.updateConversation(conversation.username) {
                        if (mlDsa != null) it.copy(unverifiedIdentity = newIdentity(contact.username, contact.x25519IdentityPublicKey, contact.ed25519IdentityPublicKey, mlDsa))
                        else it.copy(needsReverification = true)
                    }
                    keys.trustedContacts.remove(contact)
                    changed = true
                } else {
                    store.updateConversation(conversation.username) { it.copy(verified = true) }
                }
            }
        }
        return changed
    }

    // ------------------------------------------------------------------ attachments

    /** Downloads, verifies and saves the files of an attachment; returns their references (paths or URIs). */
    suspend fun downloadAttachment(localId: UUID): List<String> = download(localId) { message, attachment, counter ->
        val saved = transfers.download(attachment.transferId, username, vault, counter)
        vault.save()
        store.updateMessage(message.localId) {
            it.copy(status = ChatMessageStatus.Downloaded, attachment = it.attachment?.copy(localPath = saved.firstOrNull()))
        }
        saved
    }

    /** Downloads a photo or video message into NOX's media folder, where the viewer finds it. */
    suspend fun downloadMedia(localId: UUID): Unit = download(localId) { message, attachment, counter ->
        var stored = false
        try {
            transfers.downloadMedia(attachment.transferId, username, vault, media, message.conversation, counter) { files ->
                // The keys of the files are only here: written before the server deletes its copy. Null when the
                // conversation was cleared during the download: nothing refers to these files.
                stored = store.updateMessage(message.localId) {
                    it.copy(status = ChatMessageStatus.Downloaded, attachment = it.attachment?.copy(media = files))
                } != null
                stored
            }
            vault.save()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Once stored the files are safe on this device. The server deletes its copy after 24 hours anyway, and the
            // vault is saved again with the next message.
            if (!stored) throw e
        }
    }

    private suspend fun <T> download(localId: UUID, block: suspend (ChatMessage, ChatAttachment, TransferProgress) -> T): T {
        val message = store.findMessage(localId) ?: throw NoxException("TheRequestedResourceWasNotFound")
        val attachment = message.attachment ?: throw NoxException("TheRequestedResourceWasNotFound")
        while (true) {
            val running = downloadingFlow.value
            if (localId in running) throw NoxException("MediaAlreadyDownloading")
            if (downloadingFlow.compareAndSet(running, running + localId)) break
        }
        try {
            val counter = TransferProgress(maxOf(1L, TransferProgress.ciphertextLength(attachment.size)))
            progress[localId] = counter
            return block(message, attachment, counter)
        } catch (e: ApiException) {
            if (!e.isNotFoundOrGone) throw e
            store.updateMessage(localId) { it.copy(status = ChatMessageStatus.Expired) }
            throw NoxException("ChatFileExpired", cause = e)
        } finally {
            progress.remove(localId)
            downloadingFlow.update { it - localId }
        }
    }

    /**
     * With [autoDownloadMedia], downloads one at a time the photos and videos of verified contacts still on the server:
     * those just arrived and those that came while NOX was closed. One that fails is tried again the next times, at most
     * three; then it waits for a tap.
     */
    suspend fun downloadPendingMedia() {
        automaticAgain.set(true)
        // The run in progress sees the request before it ends.
        while (automaticAgain.get() && automaticGate.tryLock()) {
            try {
                automaticAgain.set(false)
                val tried = HashSet<UUID>()
                while (autoDownloadMedia) {
                    val message = nextAutomaticDownload(tried) ?: break
                    tried += message.localId
                    automaticAttempts.merge(message.localId, 1, Int::plus)
                    try {
                        downloadMedia(message.localId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Offline, expired, disk full…: the message still offers "Download", which tells why.
                        if (e is NoxException && e.cause is CryptoFailure) {
                            automaticAttempts[message.localId] = AUTOMATIC_ATTEMPTS
                            eventFlow.tryEmit(ChatEvent.TamperedMediaRefused(message))
                        }
                    }
                }
            } finally {
                automaticGate.unlock()
            }
        }
    }

    private fun nextAutomaticDownload(tried: Set<UUID>): ChatMessage? {
        val time = now()
        val running = downloadingFlow.value
        return store.conversations().asSequence().map { it.conversation }
            .filter { isSelf(it.username) || (it.verified && it.pendingIdentity == null) }
            .flatMap { store.messages(it.username) }
            .filter { message ->
                message.direction == ChatDirection.Incoming && message.status == ChatMessageStatus.Received &&
                    ChatMedia.isMedia(message) && message.attachment!!.expiresAtUtc?.let { it < time } != true &&
                    message.localId !in tried && message.localId !in running &&
                    (automaticAttempts[message.localId] ?: 0) < AUTOMATIC_ATTEMPTS && media.hasRoomFor(message.attachment.size)
            }
            .minByOrNull { it.orderUtc }
    }

    /** Empties a conversation on this device, with the photos and videos NOX kept for it. */
    fun clearConversation(name: String) = forget(store.messages(name)) { store.clearConversation(name) }

    /** Removes a conversation from this device, with the photos and videos NOX kept for it. */
    fun deleteConversation(name: String) = forget(store.messages(name)) { store.deleteConversation(name) }

    /** Removes a message from this device, with its photos and videos kept by NOX. */
    fun deleteMessage(localId: UUID) = forget(listOfNotNull(store.findMessage(localId))) { store.deleteMessage(localId) }

    private fun forget(messages: List<ChatMessage>, remove: () -> Unit) {
        remove()
        media.delete(messages.flatMap { it.attachment?.media.orEmpty() })
    }

    /** Marks attachments past their 24 hours as expired ("File expired"). */
    fun expireOldAttachments() {
        val time = now()
        store.batch {
            for (summary in store.conversations()) for (message in store.messages(summary.conversation.username)) {
                val expires = message.attachment?.expiresAtUtc ?: continue
                if (message.kind == ChatMessageKind.File && message.direction == ChatDirection.Incoming &&
                    message.status == ChatMessageStatus.Received && expires < time
                ) store.updateMessage(message.localId) { it.copy(status = ChatMessageStatus.Expired) }
            }
        }
    }

    companion object {
        const val MAXIMUM_TEXT_LENGTH = 16000
        const val MAXIMUM_CIPHERTEXT_BYTES = 65536
        const val PENDING_BATCH_SIZE = 100
        private val CACHED_BUNDLE_LIFETIME: Duration = Duration.ofMinutes(10)
        private val ATTACHMENT_LIFETIME: Duration = Duration.ofHours(24)
        private val MAXIMUM_CLOCK_SKEW: Duration = Duration.ofMinutes(5)
        private const val THUMBNAIL_TIMEOUT_MS = 15_000L
        private const val AUTOMATIC_ATTEMPTS = 3

        /**
         * JSON of the body. kotlinx.serialization writes the text as UTF-8 and escapes only what JSON requires, so an
         * emoji stays 4 bytes and a text of 16,000 characters fits in 64 KB (as on the desktop clients).
         */
        internal fun serializeBody(body: ChatBody): ByteArray = BodyJson.encodeToString(ChatBody.serializer(), body).encodeToByteArray()

        internal fun parseBody(json: String): ChatBody = BodyJson.decodeFromString(ChatBody.serializer(), json)

        internal fun bodyFor(message: ChatMessage): ChatBody {
            val attachment = message.attachment
            val reply = message.replyTo?.let { quote ->
                BodyJson.encodeToJsonElement(
                    ReplyBody.serializer(),
                    ReplyBody(quote.messageId, quote.fromMe, quote.kind, quote.text, quote.fileCount.takeIf { it > 1 }),
                )
            }
            return if (message.kind == ChatMessageKind.File && attachment != null) {
                ChatBody(
                    type = "file", id = message.localId, sentAtUtc = message.sentAtUtc,
                    transferId = attachment.transferId, fileName = attachment.fileName, size = attachment.size,
                    fileCount = attachment.fileCount, thumb = attachment.thumbnail,
                    media = if (attachment.thumbnail == null) null else attachment.mediaKind,
                    reply = reply,
                )
            } else {
                ChatBody(type = "text", id = message.localId, sentAtUtc = message.sentAtUtc, text = message.text, reply = reply)
            }
        }

        /** The notice shown under a message that could not be sent. */
        internal fun failureNotice(error: Throwable, name: String): Pair<String, String?> = when {
            error is ChatUnavailableException && error.reason == ChatUnavailableReason.RecipientOutdated -> "RecipientMustUpdateNox" to name
            error is ChatUnavailableException -> "ServerDoesNotSupportChat" to null
            error is ChatIdentityChangedException -> "ChatIdentityChanged" to name
            error is ApiException && error.isServerWithoutChat -> "ServerDoesNotSupportChat" to null
            error is ApiException && error.statusCode == 409 && error.serverMessage.contains("mailbox is full", ignoreCase = true) ->
                "RecipientMailboxFull" to null
            error is ApiException && error.statusCode == 429 -> "TooManyRequestsTryAgainIn" to null
            error is ApiException && error.statusCode == 401 -> "YourSessionHasExpiredOrIs" to null
            error is NetworkException -> "CannotReachTheServerCheckYour" to null
            error is FileNotFoundException -> "ChatAttachmentNoLongerAvailable" to null
            error is IOException -> "CouldNotReadOrWriteThe" to null
            error is NoxException && error.key in SPECIFIC_FAILURES -> error.key to null
            else -> "ChatSendFailed" to null
        }

        private val SPECIFIC_FAILURES = setOf("ChatMessageTooLarge", "CheckAndVerifyTheRecipientFirst", "ThePublicKeysForYourAccountAlt")

        private val BodyJson = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
            coerceInputValues = true
        }
    }
}

private typealias BodyGuid = @Serializable(UuidSerializer::class) UUID
private typealias BodyTime = @Serializable(InstantSerializer::class) Instant
private typealias BodyBytes = @Serializable(Base64Serializer::class) ByteArray

/** Clear text of a chat message (before padding and encryption), as written by the desktop clients. */
@Serializable
internal class ChatBody(
    val v: Int = 1,
    val type: String = "text",
    val id: BodyGuid = EMPTY_GUID,
    val sentAtUtc: BodyTime? = null,
    val text: String? = null,
    val transferId: BodyGuid? = null,
    val fileName: String? = null,
    val size: Long? = null,
    val fileCount: Int? = null,
    /** JPEG preview (base64 in the JSON). */
    val thumb: BodyBytes? = null,
    val media: String? = null,
    /** The quoted message ([ReplyBody]), read apart: one that cannot be understood does not lose the message. */
    val reply: JsonElement? = null,
)

/** The message a reply quotes, as the sender sees it. */
@Serializable
internal class ReplyBody(
    val id: BodyGuid = EMPTY_GUID,
    /** Written by the sender of the reply. */
    val mine: Boolean = false,
    val kind: String? = null,
    val text: String? = null,
    val fileCount: Int? = null,
)
