package com.gabrielechi.nox.platform

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.gabrielechi.nox.core.i18n.Texts
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.crypto.Cipher
import kotlin.coroutines.resume

/** The system biometric prompt as suspend functions. */
object Biometrics {
    /** True when a strong biometric (needed to unlock a Keystore key) is enrolled. */
    fun canUseStrong(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** True when the app lock can work (biometric or the screen lock). */
    fun canLock(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS

    /** Unlocks [cipher] with a strong biometric; returns it ready to use, or null if the user gave up. */
    suspend fun unlock(activity: FragmentActivity, cipher: Cipher, title: String, subtitle: String?): Cipher? {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .apply { if (subtitle != null) setSubtitle(subtitle) }
            .setNegativeButtonText(Texts.t("Cancel"))
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .build()
        return prompt(activity, info, BiometricPrompt.CryptoObject(cipher))?.cryptoObject?.cipher
    }

    /** Asks for a biometric or the screen lock (app lock). */
    suspend fun confirm(activity: FragmentActivity, title: String, subtitle: String?): Boolean {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .apply { if (subtitle != null) setSubtitle(subtitle) }
            .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
            .build()
        return prompt(activity, info, null) != null
    }

    private suspend fun prompt(
        activity: FragmentActivity,
        info: BiometricPrompt.PromptInfo,
        crypto: BiometricPrompt.CryptoObject?,
    ): BiometricPrompt.AuthenticationResult? = suspendCancellableCoroutine { continuation ->
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (continuation.isActive) continuation.resume(result)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (continuation.isActive) continuation.resume(null)
                }
            },
        )
        if (crypto != null) prompt.authenticate(info, crypto) else prompt.authenticate(info)
        continuation.invokeOnCancellation { prompt.cancelAuthentication() }
    }
}

/** The activity behind a Compose context (needed by the biometric prompt). */
fun Context.findActivity(): FragmentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is FragmentActivity) return current
        current = current.baseContext
    }
    return null
}
