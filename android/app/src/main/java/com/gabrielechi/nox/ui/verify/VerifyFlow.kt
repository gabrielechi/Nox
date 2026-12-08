package com.gabrielechi.nox.ui.verify

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.core.chat.RecipientCheck
import com.gabrielechi.nox.core.chat.RecipientTrust
import com.gabrielechi.nox.core.chat.Verification
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.userFacingError
import com.gabrielechi.nox.ui.components.fingerprintEndMatches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Why the fingerprint is being compared: it decides the texts and what "Verify" does. */
enum class VerifyKind {
    /** A new contact (the keys come from the server). */
    FirstUse,

    /** A trusted contact whose keys on the server changed. */
    KeysChanged,

    /** A trusted contact wrote with other keys: messages held. */
    PendingIdentity,

    /** Someone not trusted wrote first. */
    FirstContact,

    /** Already trusted: comparing again. */
    Trusted,
}

@Immutable
data class VerifyTarget(val username: String, val fingerprint: String, val kind: VerifyKind, val check: RecipientCheck? = null)

/**
 * The fingerprint check of NOX: the fingerprint is shown with its last 4 characters hidden, the user types them as read
 * by the other person, and only a match trusts the keys. Used by "New chat" and by "Verify" in a conversation.
 */
@Stable
class VerifyFlow(private val service: ChatService, private val scope: CoroutineScope) {
    var username by mutableStateOf("")
    var target by mutableStateOf<VerifyTarget?>(null)
        private set
    var code by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var codeError by mutableStateOf(false)
        private set
    var success by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set

    /** "New chat": checks the keys of [username]; a trusted contact opens at once through [onOpen]. */
    fun check(onOpen: (String) -> Unit) {
        val name = username.trim()
        if (name.isEmpty() || busy) return
        if (service.isSelf(name)) {
            onOpen(service.openConversation(name, verified = true).username)
            return
        }
        run {
            val check = service.checkRecipient(name)
            if (check.trust == RecipientTrust.Trusted) {
                onOpen(service.startChat(check).username)
            } else {
                showCheck(check)
            }
        }
    }

    /** "Verify" in the conversation with [name]. */
    fun load(name: String) = run {
        when (val verification = service.verification(name)) {
            is Verification.PendingIdentity -> show(VerifyTarget(name, verification.fingerprint, VerifyKind.PendingIdentity))
            is Verification.FirstContact -> show(VerifyTarget(name, verification.fingerprint, VerifyKind.FirstContact))
            is Verification.TrustedContact -> show(VerifyTarget(name, verification.fingerprint, VerifyKind.Trusted))
            Verification.FromServer -> showCheck(service.checkRecipient(name))
            Verification.None -> Unit
        }
    }

    fun codeChanged(value: String, onDone: (String) -> Unit) {
        if (success) return
        code = value
        codeError = false
        if (value.length < 4) {
            error = null
            return
        }
        val current = target ?: return
        if (!fingerprintEndMatches(current.fingerprint, value)) {
            codeError = true
            error = Texts.t("TheCharactersDoNotMatchCheck")
            return
        }
        success = true
        run {
            delay(650)
            when {
                current.check != null -> service.startChat(current.check)
                current.kind == VerifyKind.PendingIdentity -> service.acceptPendingIdentity(current.username)
                current.kind == VerifyKind.FirstContact -> service.acceptUnverifiedIdentity(current.username)
                else -> service.markVerified(current.username)
            }
            onDone(current.username)
        }
    }

    /** "Ignore" of a changed identity: the held messages are discarded. */
    fun ignore(onDone: () -> Unit) {
        val current = target ?: return
        service.ignorePendingIdentity(current.username)
        onDone()
    }

    fun reset() {
        target = null
        code = ""
        error = null
        codeError = false
        success = false
    }

    private fun showCheck(check: RecipientCheck) = show(
        VerifyTarget(
            check.username,
            check.fingerprint,
            when (check.trust) {
                RecipientTrust.FirstUse -> VerifyKind.FirstUse
                RecipientTrust.KeysChanged -> VerifyKind.KeysChanged
                RecipientTrust.Trusted -> VerifyKind.Trusted
            },
            check,
        ),
    )

    private fun show(value: VerifyTarget) {
        code = ""
        codeError = false
        success = false
        error = null
        target = value
    }

    private fun run(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = userFacingError(e)
                success = false
            } finally {
                busy = false
            }
        }
    }
}
