package com.gabrielechi.nox.ui.auth

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import com.gabrielechi.nox.AppGraph
import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.account.IdentityChoice
import com.gabrielechi.nox.core.account.IdentityMismatch
import com.gabrielechi.nox.core.account.PasswordRules
import com.gabrielechi.nox.core.account.PasswordStrength
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.api.ApiException
import com.gabrielechi.nox.core.api.PublicServer
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.core.userFacingError
import com.gabrielechi.nox.platform.Biometrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class AuthStep { Server, Username, SignIn, Register }

enum class AuthBusy { Connecting, Checking, SigningIn, Registering }

/** Everything the sign-in screen shows: a plain value, so the screen can be drawn in a test. */
data class AuthUiState(
    val step: AuthStep = AuthStep.Server,
    val server: String = "",
    /** "Use the public server": fills in its address and connects. */
    val usePublicServer: Boolean = false,
    val serverUrl: String? = null,
    val username: String = "",
    val password: String = "",
    val confirm: String = "",
    val remember: Boolean = false,
    val canRemember: Boolean = false,
    val hasSavedPassword: Boolean = false,
    val busy: AuthBusy? = null,
    val error: String? = null,
    val strength: Int = 0,
    val mismatch: IdentityMismatch? = null,
    val confirmReplace: Boolean = false,
    val archiveBlocked: Boolean = false,
) {
    val serverHost: String? get() = serverUrl?.substringAfter("://")
    val insecure: Boolean get() = serverUrl?.startsWith("http://", ignoreCase = true) == true
    val passwordValid: Boolean get() = PasswordRules.isValid(password)
    val confirmMismatch: Boolean get() = confirm.isNotEmpty() && confirm != password
}

/** The actions of the sign-in screen. */
interface AuthActions {
    fun serverChanged(value: String)
    fun usePublicServerChanged(value: Boolean)
    fun usernameChanged(value: String)
    fun passwordChanged(value: String)
    fun confirmChanged(value: String)
    fun rememberChanged(value: Boolean)
    fun connect()
    fun submitUsername()
    fun signIn()
    fun unlockWithBiometrics()
    fun register()
    fun back()
    fun changeServer()
    fun otherAccount()
    fun resolveMismatch(choice: IdentityChoice)
    fun confirmReplacement(confirmed: Boolean)
    fun resolveArchive(startOver: Boolean)
}

/**
 * Sign-in and registration, as on the desktop: server → username → password (or a new account). The work runs in the
 * activity's scope, so the biometric prompt that saves the password after signing in survives the screen change.
 */
@Stable
class AuthModel(
    private val graph: AppGraph,
    private val activity: FragmentActivity,
    private val scope: CoroutineScope,
    private val publicServer: String = PublicServer.HOST,
) : AuthActions {
    var state by mutableStateOf(initialState())
        private set

    private var job: Job? = null
    private var mismatchAnswer: CompletableDeferred<IdentityChoice>? = null
    private var archiveAnswer: CompletableDeferred<Boolean>? = null

    /** Signed in: the screen keeps showing the unlocking page while it leaves, instead of the form for an instant. */
    private var signedIn = false

    private fun initialState(): AuthUiState {
        val settings = graph.settings.current
        val server = settings.serverUrl
        val username = settings.username
        val canRemember = Biometrics.canUseStrong(activity)
        return if (server != null && username != null) {
            AuthUiState(
                step = AuthStep.SignIn,
                server = server.removePrefix("https://"),
                serverUrl = server,
                username = username,
                canRemember = canRemember,
                hasSavedPassword = graph.savedPasswords.has(server, username),
            )
        } else {
            AuthUiState(server = server?.removePrefix("https://").orEmpty(), canRemember = canRemember)
        }
    }

    private fun update(change: (AuthUiState) -> AuthUiState) {
        state = change(state)
    }

    override fun serverChanged(value: String) = update { it.copy(server = value.trim(), usePublicServer = false, error = null) }
    override fun usernameChanged(value: String) = update { it.copy(username = value.trim(), error = null) }
    override fun confirmChanged(value: String) = update { it.copy(confirm = value, error = null) }
    override fun rememberChanged(value: Boolean) = update { it.copy(remember = value) }

    override fun passwordChanged(value: String) {
        update { it.copy(password = value, error = null) }
        if (state.step == AuthStep.Register) {
            val username = state.username
            scope.launch {
                val level = withContext(Dispatchers.Default) { PasswordStrength.level(value, username) }
                if (state.password == value) update { it.copy(strength = level) }
            }
        }
    }

    /** As if the user had typed the public server and pressed Connect; off again when it does not answer. */
    override fun usePublicServerChanged(value: Boolean) {
        if (state.busy != null || state.step != AuthStep.Server) return
        update { it.copy(usePublicServer = value, server = if (value) publicServer else it.server, error = null) }
        if (value) connect()
    }

    override fun connect() = work(AuthBusy.Connecting) {
        val typed = state.server.trim()
        if (typed.isEmpty()) throw NoxException("ServerAddressIsRequired")
        val url = if (typed.contains("://")) typed else "https://$typed"
        val normalized = graph.accounts.connect(ApiClient.normalizeServerUrl(url))
        update { it.copy(serverUrl = normalized, step = AuthStep.Username) }
    }

    override fun submitUsername() = work(AuthBusy.Checking) {
        val username = state.username.trim()
        if (username.isEmpty()) throw NoxException("UsernameIsRequired")
        val exists = graph.accounts.usernameExists(username)
        val server = state.serverUrl!!
        update {
            it.copy(
                step = if (exists) AuthStep.SignIn else AuthStep.Register,
                password = "",
                confirm = "",
                strength = 0,
                hasSavedPassword = exists && graph.savedPasswords.has(server, username),
            )
        }
    }

    override fun signIn() {
        val password = state.password
        if (password.isEmpty()) {
            // The saved password is asked for by signing in without typing one, as with Windows Hello and the Keychain.
            if (state.hasSavedPassword) unlockWithBiometrics() else update { it.copy(error = Texts.t("PasswordIsRequired")) }
            return
        }
        work(AuthBusy.SigningIn) { signInWith(password, saved = false) }
    }

    override fun unlockWithBiometrics() {
        val server = state.serverUrl ?: return
        val username = state.username
        job?.cancel()
        job = scope.launch {
            val cipher = runCatching { graph.savedPasswords.decryptCipher(server, username) }.getOrNull()
            if (cipher == null) {
                update { it.copy(hasSavedPassword = false, error = Texts.t("AndroidBiometricChanged")) }
                return@launch
            }
            val unlocked = Biometrics.unlock(activity, cipher, Texts.t("AndroidBiometricPromptTitle"), Texts.t("AndroidBiometricPromptSubtitle", username))
                ?: return@launch
            val password = runCatching { graph.savedPasswords.read(server, username, unlocked) }.getOrNull()
            if (password == null) {
                graph.savedPasswords.forget(server, username)
                update { it.copy(hasSavedPassword = false, error = Texts.t("AndroidBiometricChanged")) }
                return@launch
            }
            update { it.copy(busy = AuthBusy.SigningIn, error = null) }
            try {
                signInWith(password, saved = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A password changed on another device no longer opens the vault: forget it here.
                if ((e as? ApiException)?.isUnauthorized == true) {
                    graph.savedPasswords.forget(server, username)
                    update { it.copy(hasSavedPassword = false) }
                }
                update { it.copy(error = userFacingError(e)) }
            } finally {
                if (!signedIn) update { it.copy(busy = null) }
            }
        }
    }

    override fun register() {
        val current = state
        when {
            !current.passwordValid -> update { it.copy(error = Texts.t("StillNeeded", PasswordRules.missing(current.password).joinToString(", "))) }
            current.confirm != current.password -> update { it.copy(error = Texts.t("PasswordsDoNotMatch")) }
            else -> work(AuthBusy.Registering) {
                graph.accounts.register(current.serverUrl!!, current.username, current.password)
                update { it.copy(busy = AuthBusy.SigningIn) }
                signInWith(current.password, saved = false)
            }
        }
    }

    private suspend fun signInWith(password: String, saved: Boolean) {
        val server = state.serverUrl!!
        val username = state.username
        val remember = state.remember && !saved
        graph.sessions.signIn(
            serverUrl = server,
            username = username,
            password = password,
            resolveMismatch = { mismatch ->
                val answer = CompletableDeferred<IdentityChoice>()
                mismatchAnswer = answer
                update { it.copy(mismatch = mismatch) }
                try {
                    answer.await()
                } finally {
                    update { it.copy(mismatch = null, confirmReplace = false) }
                }
            },
            confirmNewArchive = {
                val answer = CompletableDeferred<Boolean>()
                archiveAnswer = answer
                update { it.copy(archiveBlocked = true) }
                try {
                    answer.await()
                } finally {
                    update { it.copy(archiveBlocked = false) }
                }
            },
        )
        signedIn = true
        update { it.copy(password = "", confirm = "") }
        if (remember) savePassword(server, username, password)
    }

    private suspend fun savePassword(server: String, username: String, password: String) {
        val cipher = runCatching { graph.savedPasswords.encryptCipher() }.getOrNull() ?: return
        val unlocked = Biometrics.unlock(activity, cipher, Texts.t("AndroidBiometricPromptTitle"), Texts.t("AndroidRememberPasswordBiometric")) ?: return
        runCatching { graph.savedPasswords.save(server, username, password, unlocked) }
    }

    override fun back() = update {
        job?.cancel()
        when (it.step) {
            AuthStep.Server -> it.copy(usePublicServer = false)
            AuthStep.Username -> it.copy(step = AuthStep.Server, error = null, usePublicServer = false)
            AuthStep.SignIn, AuthStep.Register -> it.copy(step = AuthStep.Username, password = "", confirm = "", error = null, busy = null)
        }
    }

    override fun changeServer() = update {
        job?.cancel()
        it.copy(step = AuthStep.Server, password = "", confirm = "", error = null, busy = null, usePublicServer = false)
    }

    override fun otherAccount() = update {
        job?.cancel()
        it.copy(step = AuthStep.Username, username = "", password = "", error = null, busy = null, hasSavedPassword = false)
    }

    override fun resolveMismatch(choice: IdentityChoice) {
        if (choice == IdentityChoice.CreateNewIdentity) {
            update { it.copy(confirmReplace = true) }
        } else {
            mismatchAnswer?.complete(choice)
        }
    }

    override fun confirmReplacement(confirmed: Boolean) {
        if (confirmed) mismatchAnswer?.complete(IdentityChoice.CreateNewIdentity) else update { it.copy(confirmReplace = false) }
    }

    override fun resolveArchive(startOver: Boolean) {
        archiveAnswer?.complete(startOver)
    }

    private fun work(busy: AuthBusy, block: suspend () -> Unit) {
        if (state.busy != null) return
        job?.cancel()
        update { it.copy(busy = busy, error = null) }
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                update { it.copy(error = userFacingError(e), usePublicServer = it.usePublicServer && it.step != AuthStep.Server) }
            } finally {
                if (!signedIn) update { it.copy(busy = null) }
            }
        }
    }

    companion object {
        /** The server address as the user typed it, without "https://". */
        fun displayServer(url: String): String = url.removePrefix("https://").lowercase(Locale.ROOT)
    }
}
