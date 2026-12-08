package com.gabrielechi.nox.platform

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The account password saved on this device, as Windows Hello and the macOS Keychain do on the desktop: AES-GCM with a
 * key of the Android Keystore that works only right after a strong biometric authentication and is destroyed when a
 * new fingerprint or face is enrolled. The cipher is created here and unlocked by the BiometricPrompt.
 */
class SavedPasswords(context: Context) {
    private val preferences = context.getSharedPreferences("nox_saved_passwords", Context.MODE_PRIVATE)

    fun has(serverUrl: String, username: String): Boolean = preferences.contains(entry(serverUrl, username))

    /** A cipher to save a password; it must be unlocked with the biometric prompt before [save]. */
    fun encryptCipher(): Cipher = try {
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
    } catch (_: KeyPermanentlyInvalidatedException) {
        deleteKey()
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
    }

    /** A cipher to read the saved password, or null when the key was invalidated (the password is then forgotten). */
    fun decryptCipher(serverUrl: String, username: String): Cipher? {
        val stored = preferences.getString(entry(serverUrl, username), null) ?: return null
        val iv = Base64.decode(stored.substringBefore(':'), Base64.NO_WRAP)
        return try {
            Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        } catch (_: KeyPermanentlyInvalidatedException) {
            forgetAll()
            null
        }
    }

    fun save(serverUrl: String, username: String, password: String, unlocked: Cipher) {
        val ciphertext = unlocked.doFinal(password.toByteArray(Charsets.UTF_8))
        val value = Base64.encodeToString(unlocked.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        preferences.edit { putString(entry(serverUrl, username), value) }
    }

    fun read(serverUrl: String, username: String, unlocked: Cipher): String? {
        val stored = preferences.getString(entry(serverUrl, username), null) ?: return null
        val ciphertext = Base64.decode(stored.substringAfter(':'), Base64.NO_WRAP)
        return String(unlocked.doFinal(ciphertext), Charsets.UTF_8)
    }

    fun forget(serverUrl: String, username: String) = preferences.edit { remove(entry(serverUrl, username)) }

    private fun forgetAll() {
        preferences.edit { clear() }
        deleteKey()
    }

    private fun entry(serverUrl: String, username: String) =
        serverUrl.trim().trimEnd('/').lowercase(Locale.ROOT) + "|" + username.trim().lowercase(Locale.ROOT)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                } else {
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(-1)
                }
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    private fun deleteKey() {
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(ALIAS) }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "nox-saved-password"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
