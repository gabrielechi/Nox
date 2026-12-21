package com.gabrielechi.nox.ui.chats

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.chat.NewChatInput
import com.gabrielechi.nox.core.chat.RecipientCheck
import com.gabrielechi.nox.core.chat.RecipientTrust
import com.gabrielechi.nox.core.userFacingError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the "New chat" bar shows. */
@Immutable
data class NewChatUiState(
    val username: String = "",
    /** The keys of [username] are being asked to the server. */
    val busy: Boolean = false,
    val error: String? = null,
)

interface NewChatActions {
    fun usernameChanged(value: String)
    fun start()

    /** The conversation with one's own devices. */
    fun startWithSelf()
}

/**
 * The "New chat" bar, as on the desktop: a trusted contact opens at once ([onOpen]); for anyone else the keys go to
 * [onCheck], which compares the fingerprint in the conversation. Problems are shown under the bar, which keeps the text.
 */
@Stable
class NewChatModel(
    private val service: ChatService,
    private val scope: CoroutineScope,
    private val selfName: String,
    private val onOpen: (String) -> Unit,
    private val onCheck: (RecipientCheck) -> Unit,
) : NewChatActions {
    var state by mutableStateOf(NewChatUiState())
        private set

    private var job: Job? = null

    override fun usernameChanged(value: String) {
        if (!state.busy) state = NewChatUiState(NewChatInput.clean(value))
    }

    override fun start() {
        val name = state.username
        if (name.isEmpty() || state.busy) return
        if (service.isSelf(name)) return startWithSelf()
        state = state.copy(busy = true, error = null)
        job = scope.launch {
            try {
                val check = service.checkRecipient(name)
                if (check.trust == RecipientTrust.Trusted) {
                    val conversation = service.startChat(check).username
                    clear()
                    onOpen(conversation)
                } else {
                    clear()
                    onCheck(check)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state = state.copy(busy = false, error = userFacingError(e))
            }
        }
    }

    override fun startWithSelf() {
        if (state.busy) return
        val conversation = service.openConversation(selfName, verified = true).username
        clear()
        onOpen(conversation)
    }

    /** The bar closes, or the user went elsewhere: a check still on its way must not open a conversation later. */
    fun cancel() {
        job?.cancel()
        clear()
    }

    private fun clear() {
        state = NewChatUiState()
    }
}
