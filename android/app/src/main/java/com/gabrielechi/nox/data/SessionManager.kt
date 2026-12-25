package com.gabrielechi.nox.data

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.gabrielechi.nox.core.account.AccountService
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.account.IdentityMismatch
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.chat.AttachmentStorage
import com.gabrielechi.nox.core.chat.ChatDirection
import com.gabrielechi.nox.core.chat.ChatEvent
import com.gabrielechi.nox.core.chat.ChatMessageKind
import com.gabrielechi.nox.core.chat.ChatSession
import com.gabrielechi.nox.core.chat.ChatStore
import com.gabrielechi.nox.core.chat.ChatStoreFormatException
import com.gabrielechi.nox.core.chat.ChatStoreKeyException
import com.gabrielechi.nox.core.chat.SessionEvent
import com.gabrielechi.nox.core.chat.ThumbnailMaker
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.userFacingError
import com.gabrielechi.nox.core.vault.IdentityKeys
import com.gabrielechi.nox.core.vault.VaultSession
import com.gabrielechi.nox.platform.BackgroundWork
import com.gabrielechi.nox.platform.Notifier
import com.gabrielechi.nox.core.NoxException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The signed-in account: chat session, identity and what the settings screen shows about it. */
class ActiveSession(
    val chat: ChatSession,
    val serverUrl: String,
    val username: String,
    /** Own fingerprint V2 (post-quantum), formatted in groups. */
    val fingerprint: String,
    /** Set when this sign-in restored or replaced the identity published on the server. */
    val recovery: IdentityChoice?,
) {
    val service get() = chat.service
    val store get() = chat.store
}

sealed interface SessionState {
    data object SignedOut : SessionState
    class Active(val session: ActiveSession) : SessionState
}

/**
 * Owns the session for the whole process: screens come and go, the session (and a message being sent) stays. Sign-in
 * opens the vault and the chat archive; sign-out closes both and stops what runs in the background.
 */
class SessionManager(
    private val context: Context,
    private val api: ApiClient,
    private val accounts: AccountService,
    private val settings: SettingsStore,
    private val storage: AttachmentStorage,
    private val thumbnails: ThumbnailMaker?,
    private val notifier: Notifier,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow<SessionState>(SessionState.SignedOut)
    private val noticeFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private var watchers: Job? = null

    val state: StateFlow<SessionState> = mutableState.asStateFlow()

    /** Short messages for a snackbar (session expired, message rejected…), already localized. */
    val notices: SharedFlow<String> = noticeFlow.asSharedFlow()

    val active: ActiveSession? get() = (state.value as? SessionState.Active)?.session

    /** Conversation on screen: its messages do not raise a notification. */
    @Volatile var visibleConversation: String? = null
        set(value) {
            field = value
            if (value != null) notifier.cancelConversation(value)
        }

    val archiveDirectory: File get() = File(context.filesDir, "chats")

    /** Photos and videos received, encrypted: private to the app, out of the gallery and of the backups. */
    val mediaDirectory: File get() = File(context.filesDir, "media")

    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // Back on screen: fetch what arrived while Android kept the app asleep.
                active?.chat?.let { chat -> chat.launch { runCatching { chat.receive() } } }
            }
        })
    }

    val isInForeground: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /**
     * Signs in and opens the chat archive. [resolveMismatch] decides about an identity on the server that is not the
     * vault's; [confirmNewArchive] is asked when the local archive does not open with this account's keys.
     */
    suspend fun signIn(
        serverUrl: String,
        username: String,
        password: String,
        resolveMismatch: suspend (IdentityMismatch) -> IdentityChoice,
        confirmNewArchive: suspend () -> Boolean,
    ): ActiveSession {
        signOut()
        val signed = accounts.signIn(serverUrl, username, password, resolveMismatch)
        val vault = signed.vault
        try {
            val chat = withContext(Dispatchers.IO) {
                try {
                    openChat(vault, password)
                } catch (e: Exception) {
                    if (e !is ChatStoreKeyException && e !is ChatStoreFormatException) throw e
                    null
                }
            } ?: run {
                if (!confirmNewArchive()) throw NoxException("ChatArchiveUnavailable", Texts.t("ChatArchiveBlockedTitle"))
                withContext(Dispatchers.IO) {
                    ChatStore.setAside(ChatSession.archiveFile(archiveDirectory, vault))
                    openChat(vault, password)
                }
            }
            val name = vault.session.username
            val fingerprint = vault.edit { keys -> withContext(Dispatchers.Default) { IdentityKeys.fingerprint(name, keys) } }
            val session = ActiveSession(chat, vault.session.serverUrl, name, fingerprint, signed.recovery)
            settings.update { it.copy(serverUrl = session.serverUrl, username = name) }
            mutableState.value = SessionState.Active(session)
            watch(session)
            BackgroundWork.sessionStarted(context, settings.current.backgroundConnection)
            return session
        } catch (e: Throwable) {
            vault.close()
            api.clearAuthentication()
            throw e
        }
    }

    private fun openChat(vault: VaultSession, password: String): ChatSession = ChatSession.start(
        api, vault, password, archiveDirectory, mediaDirectory, storage, thumbnails, settings.current.autoDownloadMedia,
    )

    /** Ends the session: the archive is closed, notifications removed, background work stopped. */
    fun signOut() {
        val session = active ?: return
        watchers?.cancel()
        watchers = null
        mutableState.value = SessionState.SignedOut
        visibleConversation = null
        runCatching { session.chat.close() }
        session.chat.vault.close()
        api.clearAuthentication()
        notifier.cancelAll()
        BackgroundWork.sessionEnded(context)
    }

    /** The "background connection" setting changed. */
    fun backgroundConnectionChanged(enabled: Boolean) {
        if (active != null) BackgroundWork.sessionStarted(context, enabled)
    }

    /** The "automatic download" setting changed: what waits on the server is downloaded now. */
    fun autoDownloadMediaChanged(enabled: Boolean) {
        active?.chat?.setAutoDownloadMedia(enabled)
    }

    private fun watch(session: ActiveSession) {
        watchers?.cancel()
        watchers = scope.launch {
            launch {
                session.chat.events.collect { event ->
                    when (event) {
                        is SessionEvent.SignInExpired -> {
                            signOut()
                            noticeFlow.tryEmit(Texts.t("ChatSessionExpiredSignInAgain"))
                        }
                        SessionEvent.ServerWithoutChat -> noticeFlow.tryEmit(Texts.t("ServerDoesNotSupportChat"))
                        else -> Unit
                    }
                }
            }
            launch {
                session.service.events.collect { event ->
                    when (event) {
                        is ChatEvent.MessagesReceived -> notify(session, event)
                        is ChatEvent.TamperedMediaRefused -> noticeFlow.tryEmit(Texts.t("TamperedFileDiscardedLocallyAndDeleted"))
                        is ChatEvent.MessageRejected -> noticeFlow.tryEmit(Texts.t("ChatMessageRejected", event.username))
                        // Shown in the conversation: a failed bubble with "Retry", a banner for a changed identity.
                        is ChatEvent.DeliveryFailed, is ChatEvent.IdentityChanged -> Unit
                    }
                }
            }
        }
    }

    private fun notify(session: ActiveSession, event: ChatEvent.MessagesReceived) {
        val current = settings.current
        if (!current.notifications) return
        val incoming = event.messages.filter {
            it.direction == ChatDirection.Incoming && it.isVisible && it.kind != ChatMessageKind.Notice
        }
        for ((conversation, messages) in incoming.groupBy { it.conversation }) {
            val onScreen = isInForeground && visibleConversation.equals(conversation, ignoreCase = true)
            if (onScreen || session.service.isSelf(conversation)) continue
            val name = session.store.find(conversation)?.displayName ?: conversation
            notifier.showMessages(conversation, name, messages, current.notificationPreview)
        }
    }

    /** Text of an error for the user, in the current language. */
    fun describe(error: Throwable): String = userFacingError(error)
}
