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
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why the fingerprint is being compared: it decides the texts and what a match does. */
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
data class VerifyTarget(val username: String, val fingerprint: String, val kind: VerifyKind, val check: RecipientCheck? = null) {
    val keysChanged: Boolean get() = kind == VerifyKind.KeysChanged || kind == VerifyKind.PendingIdentity
}

/** What the card of the check shows. */
@Immutable
data class FingerprintCheckState(
    /** Null while the keys are on their way from the server (or did not arrive: see [error]). */
    val target: VerifyTarget? = null,
    val code: String = "",
    val error: String? = null,
    val codeError: Boolean = false,
    val success: Boolean = false,
)

/**
 * The fingerprint check inside a conversation, as on the desktop: a card takes the place of the composer, with the
 * fingerprint (its last 4 characters hidden) and four boxes for the characters read out by the other person. Only a
 * match trusts the keys; closing the card or leaving the conversation trusts nothing.
 */
@Stable
class FingerprintCheck(private val service: ChatService, private val scope: CoroutineScope) {
    /** Null while no check is open. */
    var state by mutableStateOf<FingerprintCheckState?>(null)
        private set

    private var job: Job? = null

    val isOpen: Boolean get() = state != null

    /** "New chat" with someone whose keys, just received, are not trusted yet. */
    fun open(check: RecipientCheck) {
        job?.cancel()
        state = FingerprintCheckState(target(check))
    }

    /** "Verify" in the conversation with [username]. */
    fun open(username: String) {
        state = FingerprintCheckState()
        run {
            val target = load(username)
            state = target?.let { FingerprintCheckState(it) }
        }
    }

    fun close() {
        job?.cancel()
        state = null
    }

    fun codeChanged(value: String, onTrusted: () -> Unit) {
        val current = state ?: return
        val target = current.target ?: return
        if (current.success) return
        if (value.length < 4) {
            state = current.copy(code = value, codeError = false, error = null)
            return
        }
        if (!fingerprintEndMatches(target.fingerprint, value)) {
            state = current.copy(code = value, codeError = true, error = Texts.t("TheCharactersDoNotMatchCheck"))
            return
        }
        state = current.copy(code = value, codeError = false, error = null, success = true)
        run {
            // The match stays on screen for a moment.
            delay(650)
            // Other keys can arrive while the card is open: only the ones that were compared become trusted.
            if (target.check == null) {
                val latest = load(target.username)
                if (latest != null && latest.fingerprint != target.fingerprint) {
                    state = FingerprintCheckState(latest, error = Texts.t("RecipientKeysChanged", target.username))
                    return@run
                }
            }
            withContext(NonCancellable) { trust(target) }
            state = null
            onTrusted()
        }
    }

    private suspend fun trust(target: VerifyTarget) {
        when {
            target.check != null -> service.startChat(target.check)
            target.kind == VerifyKind.PendingIdentity -> service.acceptPendingIdentity(target.username)
            target.kind == VerifyKind.FirstContact -> service.acceptUnverifiedIdentity(target.username)
            else -> service.markVerified(target.username)
        }
    }

    private suspend fun load(username: String): VerifyTarget? = when (val verification = service.verification(username)) {
        is Verification.PendingIdentity -> VerifyTarget(username, verification.fingerprint, VerifyKind.PendingIdentity)
        is Verification.FirstContact -> VerifyTarget(username, verification.fingerprint, VerifyKind.FirstContact)
        is Verification.TrustedContact -> VerifyTarget(username, verification.fingerprint, VerifyKind.Trusted)
        Verification.FromServer -> target(service.checkRecipient(username))
        Verification.None -> null
    }

    private fun target(check: RecipientCheck) = VerifyTarget(
        check.username,
        check.fingerprint,
        when (check.trust) {
            RecipientTrust.FirstUse -> VerifyKind.FirstUse
            RecipientTrust.KeysChanged -> VerifyKind.KeysChanged
            RecipientTrust.Trusted -> VerifyKind.Trusted
        },
        check,
    )

    private fun run(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state = state?.copy(error = userFacingError(e), success = false)
            }
        }
    }
}
