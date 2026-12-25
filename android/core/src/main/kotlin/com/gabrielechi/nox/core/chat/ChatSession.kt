package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.api.ApiException
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.vault.PreKeyManager
import com.gabrielechi.nox.core.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/** What happened to the session itself (sign-in, server). */
sealed interface SessionEvent {
    /** The token was renewed silently: the screens keep working. */
    data object SignInRenewed : SessionEvent

    /** The token could not be renewed (password changed, account removed…): the sign-in screen is needed. */
    class SignInExpired(val error: Throwable) : SessionEvent

    /** The chat is not available on this server (older than NOX 5.0). */
    data object ServerWithoutChat : SessionEvent

    /** The server, earlier without chat, now has it (it was updated while NOX was open). */
    data object ServerChatAvailable : SessionEvent
}

/**
 * Everything the chat needs while the user is signed in: the local archive, the chat service, the real-time
 * connection, the fallback polling (every 30 s while the connection is down), the key check (every 30 minutes) and
 * the silent renewal of the sign-in token before it expires (or after a 401). Work runs in [scope], which outlives
 * the screens: a message being sent is not lost when the user leaves the conversation.
 */
class ChatSession private constructor(
    private val api: ApiClient,
    val vault: VaultSession,
    private val password: String,
    val service: ChatService,
) : AutoCloseable {
    private val closed = AtomicBoolean()
    private val renewing = AtomicBoolean()
    private val sessionEvents = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 16)
    private val chatAvailable = MutableStateFlow(true)
    private var renewJob: Job? = null

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })
    val realtime = RealtimeClient(api, scope)
    val store: ChatStore get() = service.store
    val events: SharedFlow<SessionEvent> = sessionEvents.asSharedFlow()
    val realtimeConnected: StateFlow<Boolean> get() = realtime.connected
    val serverSupportsChat: StateFlow<Boolean> = chatAvailable.asStateFlow()

    /** Runs [block] in the session (not tied to a screen); errors are left to [block]. */
    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    private fun begin() {
        service.failInterruptedSends()
        service.expireOldAttachments()

        scope.launch { withContext(Dispatchers.IO) { service.media.deleteLeftovers() } }
        scope.launch {
            realtime.signals.collect { signal ->
                when (signal) {
                    is RealtimeSignal.MessageReceived -> launch { receive() }
                    is RealtimeSignal.TransferReceived -> launch {
                        receiveTransfers()
                        downloadPendingMedia()
                    }
                    is RealtimeSignal.PreKeysLow -> launch { safely { service.refreshPreKeys() } }
                }
            }
        }
        // Someone just verified: their photos and videos were waiting.
        scope.launch { service.events.filterIsInstance<ChatEvent.IdentityChanged>().collect { downloadPendingMedia() } }
        scope.launch {
            realtime.connected.drop(1).collect { connected ->
                if (!connected) return@collect
                // The notifications exist only on a server with the chat: one updated while NOX was open gets the
                // chat keys now, without signing in again.
                if (!chatAvailable.value) {
                    chatAvailable.value = true
                    sessionEvents.tryEmit(SessionEvent.ServerChatAvailable)
                }
                catchUp()
            }
        }
        scope.launch {
            while (isActive) {
                delay(FALLBACK_POLLING_INTERVAL.toMillis())
                if (!realtime.connected.value) receive()
                else if (!chatAvailable.value) receiveTransfers()
                service.expireOldAttachments()
            }
        }
        scope.launch {
            while (isActive) {
                delay(KEY_CHECK_INTERVAL.toMillis())
                checkChatKeys()
            }
        }
        scheduleRenewal()
        realtime.start()
        scope.launch {
            // NOX 5.0 first: contacts of NOX 4.x (no ML-DSA key) are compared again with the fingerprint V2.
            safely { service.reviewContacts() }
            receive()
        }
    }

    /** Fetches pending messages and the files received with "Send files"; renews the sign-in once on 401. */
    suspend fun receive(): Int = (receiveTransfers() + receiveMessages()).also { downloadPendingMedia() }

    /**
     * Photos and videos of verified contacts not downloaded yet, when the setting is on. Not awaited by the receiving of
     * messages: a long video must not hold the texts that follow.
     */
    fun downloadPendingMedia() {
        scope.launch { safely { service.downloadPendingMedia() } }
    }

    /** The setting changed: what waits on the server is downloaded now. */
    fun setAutoDownloadMedia(enabled: Boolean) {
        service.autoDownloadMedia = enabled
        downloadPendingMedia()
    }

    /** Files of the inbox shown in the chat (also with a server without chat). */
    suspend fun receiveTransfers(): Int {
        if (closed.get()) return 0
        return try {
            service.receiveTransfers()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.isUnauthorized && renewSignIn()) runCatching { service.receiveTransfers() }.getOrDefault(0) else 0
        } catch (_: Exception) {
            0 // network errors: the next signal or the fallback polling tries again
        }
    }

    private suspend fun receiveMessages(): Int {
        if (closed.get() || !chatAvailable.value) return 0
        return try {
            service.receivePending()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            when {
                e.isUnauthorized -> if (renewSignIn()) runCatching { service.receivePending() }.getOrDefault(0) else 0
                e.isServerWithoutChat -> {
                    chatAvailable.value = false
                    sessionEvents.tryEmit(SessionEvent.ServerWithoutChat)
                    0
                }
                else -> 0
            }
        } catch (_: Exception) {
            0
        }
    }

    /** Signs in again with the credentials of this session and reconnects the notifications. */
    suspend fun renewSignIn(): Boolean {
        if (closed.get() || !renewing.compareAndSet(false, true)) return false
        try {
            val renewed = api.login(vault.session.serverUrl, vault.session.username, password)
            vault.session.jwt = renewed.jwt
            realtime.restart()
            scheduleRenewal()
            sessionEvents.tryEmit(SessionEvent.SignInRenewed)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.statusCode == 401 || e.statusCode == 403) {
                sessionEvents.tryEmit(SessionEvent.SignInExpired(e))
            } else {
                scheduleRenewal(RETRY_RENEWAL)
            }
            return false
        } catch (_: Exception) {
            // Offline or server unreachable: try again soon, the token may still be valid.
            scheduleRenewal(RETRY_RENEWAL)
            return false
        } finally {
            renewing.set(false)
        }
    }

    private fun scheduleRenewal(after: Duration? = null) {
        if (closed.get()) return
        val delay = after ?: run {
            val expiry = api.jwtExpiresAt ?: return
            val now = Instant.now()
            val lifetime = Duration.between(now, expiry)
            // Very short tokens (tests) are renewed at half of their life.
            val wait = if (lifetime < RENEW_BEFORE_EXPIRY.multipliedBy(2)) lifetime.dividedBy(2) else lifetime - RENEW_BEFORE_EXPIRY
            maxOf(wait, MINIMUM_RENEWAL_DELAY)
        }
        synchronized(this) {
            renewJob?.cancel()
            renewJob = scope.launch {
                delay(delay.toMillis())
                renewSignIn()
            }
        }
    }

    /** After a (re)connection: the prekeys first (so others can write right away), then what arrived meanwhile. */
    private suspend fun catchUp() {
        safely { service.refreshPreKeys() }
        receive()
    }

    /**
     * A server without chat is asked again (it may have been updated) and the prekeys are topped up, ML-KEM ones
     * included. Returns true when the chat is available.
     */
    suspend fun checkChatKeys(): Boolean {
        if (closed.get()) return false
        if (!chatAvailable.value) {
            try {
                api.pendingMessages(1)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
            chatAvailable.value = true
            sessionEvents.tryEmit(SessionEvent.ServerChatAvailable)
            catchUp()
            return true
        }
        safely { service.refreshPreKeys() }
        return true
    }

    private suspend fun safely(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        realtime.stop()
        scope.cancel()
        store.close()
    }

    companion object {
        val FALLBACK_POLLING_INTERVAL: Duration = Duration.ofSeconds(30)
        val KEY_CHECK_INTERVAL: Duration = Duration.ofMinutes(30)
        private val RENEW_BEFORE_EXPIRY: Duration = Duration.ofMinutes(5)
        private val MINIMUM_RENEWAL_DELAY: Duration = Duration.ofSeconds(20)
        private val RETRY_RENEWAL: Duration = Duration.ofMinutes(1)

        /** The archive of the signed-in account under [directory]. */
        fun archiveFile(directory: File, vault: VaultSession): File =
            ChatStore.defaultFile(directory, vault.session.serverUrl, vault.session.username)

        /**
         * Opens the archive of this account (creating it on first use) and starts the session. Its photos and videos are
         * kept under [mediaDirectory], and downloaded as they arrive with [autoDownloadMedia]. The store key is
         * derived from the Argon2id vault key kept by [vault]. Throws [ChatStoreKeyException] or
         * [ChatStoreFormatException] when the archive belongs to another account (see [ChatStore.setAside]).
         */
        fun start(
            api: ApiClient,
            vault: VaultSession,
            password: String,
            archiveDirectory: File,
            mediaDirectory: File,
            storage: AttachmentStorage,
            thumbnails: ThumbnailMaker? = null,
            autoDownloadMedia: Boolean = false,
            preKeys: PreKeyManager = PreKeyManager(),
        ): ChatSession {
            val payloadKey = vault.payloadKey
            val storeKey = ChatStore.deriveStoreKey(payloadKey)
            val folderKey = ChatMediaStore.deriveFolderKey(payloadKey)
            Bytes.wipe(payloadKey)
            val store = try {
                val file = archiveFile(archiveDirectory, vault)
                file.parentFile?.mkdirs()
                ChatStore.open(file, storeKey)
            } finally {
                Bytes.wipe(storeKey)
            }
            val media = ChatMediaStore(ChatMediaStore.defaultDirectory(mediaDirectory, vault.session.serverUrl, vault.session.username), folderKey, storage)
            Bytes.wipe(folderKey)
            val service = ChatService(api, vault, store, media, preKeys, storage, thumbnails)
            service.autoDownloadMedia = autoDownloadMedia
            return ChatSession(api, vault, password, service).also { it.begin() }
        }
    }
}
