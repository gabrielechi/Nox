package com.gabrielechi.nox.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Preferences of this device (never synchronized: the vault on the server holds only keys and contacts). */
data class AppSettings(
    val serverUrl: String? = null,
    val username: String? = null,
    val theme: ThemeMode = ThemeMode.Dark,
    val language: String = Texts.ITALIAN,
    val notifications: Boolean = true,
    val notificationPreview: Boolean = true,
    val backgroundConnection: Boolean = false,
    val appLock: Boolean = false,
    /** Photos and videos of verified contacts are downloaded as they arrive. */
    val autoDownloadMedia: Boolean = true,
    /** Asked once after the first sign-in (Android 13+). */
    val notificationPermissionAsked: Boolean = false,
    /** versionCode of the update the user does not want to be offered again (0: none). */
    val dismissedUpdate: Int = 0,
)

class SettingsStore(context: Context) {
    private val preferences: SharedPreferences = context.getSharedPreferences("nox_settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())

    val values: StateFlow<AppSettings> = state.asStateFlow()
    val current: AppSettings get() = state.value

    fun update(change: (AppSettings) -> AppSettings) {
        synchronized(this) {
            val updated = change(state.value)
            if (updated == state.value) return
            write(updated)
            state.value = updated
        }
        Texts.apply(state.value.language)
    }

    private fun read(): AppSettings = with(preferences) {
        AppSettings(
            serverUrl = getString(SERVER, null),
            username = getString(USERNAME, null),
            // "System" (NOX 5.2.0 and earlier) is no longer a choice: it reads as the default, Notte.
            theme = runCatching { ThemeMode.valueOf(getString(THEME, null) ?: "") }.getOrDefault(ThemeMode.Dark),
            language = getString(LANGUAGE, null) ?: Texts.systemDefault(),
            notifications = getBoolean(NOTIFICATIONS, true),
            notificationPreview = getBoolean(PREVIEW, true),
            backgroundConnection = getBoolean(BACKGROUND, false),
            appLock = getBoolean(APP_LOCK, false),
            autoDownloadMedia = getBoolean(AUTO_DOWNLOAD_MEDIA, true),
            notificationPermissionAsked = getBoolean(PERMISSION_ASKED, false),
            dismissedUpdate = getInt(DISMISSED_UPDATE, 0),
        )
    }

    private fun write(values: AppSettings) = preferences.edit {
        putString(SERVER, values.serverUrl)
        putString(USERNAME, values.username)
        putString(THEME, values.theme.name)
        remove(OLD_DYNAMIC_COLOR)
        putString(LANGUAGE, values.language)
        putBoolean(NOTIFICATIONS, values.notifications)
        putBoolean(PREVIEW, values.notificationPreview)
        putBoolean(BACKGROUND, values.backgroundConnection)
        putBoolean(APP_LOCK, values.appLock)
        putBoolean(AUTO_DOWNLOAD_MEDIA, values.autoDownloadMedia)
        putBoolean(PERMISSION_ASKED, values.notificationPermissionAsked)
        putInt(DISMISSED_UPDATE, values.dismissedUpdate)
    }

    private companion object {
        const val SERVER = "server_url"
        const val USERNAME = "username"
        const val THEME = "theme"
        /** Material You colors, removed in NOX 5.2.1. */
        const val OLD_DYNAMIC_COLOR = "dynamic_color"
        const val LANGUAGE = "language"
        const val NOTIFICATIONS = "notifications"
        const val PREVIEW = "notification_preview"
        const val BACKGROUND = "background_connection"
        const val APP_LOCK = "app_lock"
        const val AUTO_DOWNLOAD_MEDIA = "auto_download_media"
        const val PERMISSION_ASKED = "notification_permission_asked"
        const val DISMISSED_UPDATE = "dismissed_update"
    }
}
