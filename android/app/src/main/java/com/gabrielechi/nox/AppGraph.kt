package com.gabrielechi.nox

import android.content.Context
import com.gabrielechi.nox.core.account.AccountService
import com.gabrielechi.nox.core.api.ApiClient
import com.gabrielechi.nox.core.update.UpdateCheck
import com.gabrielechi.nox.data.AppLock
import com.gabrielechi.nox.data.SessionManager
import com.gabrielechi.nox.data.SettingsStore
import com.gabrielechi.nox.data.Updates
import com.gabrielechi.nox.platform.AndroidThumbnails
import com.gabrielechi.nox.platform.MediaStoreAttachments
import com.gabrielechi.nox.platform.Notifier
import com.gabrielechi.nox.platform.SavedPasswords

/** The objects that live as long as the process (one server connection, one session). */
class AppGraph(context: Context) {
    val settings = SettingsStore(context)
    val api = ApiClient()
    val accounts = AccountService(api)
    val notifier = Notifier(context)
    val attachments = MediaStoreAttachments(context)
    val savedPasswords = SavedPasswords(context)
    val sessions = SessionManager(context, api, accounts, settings, attachments, AndroidThumbnails(context), notifier)
    val lock = AppLock(settings, sessions)

    /** Debug builds have their own application id: the published APK would not update them. */
    val updates = Updates(settings, if (BuildConfig.DEBUG) null else UpdateCheck(BuildConfig.VERSION_CODE))
}
