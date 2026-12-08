package com.gabrielechi.nox.data

import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Lock the app with biometrics": after NOX stayed in the background for [LOCK_AFTER_MS], coming back shows the lock
 * screen until the user authenticates. The session keeps running behind it (messages still arrive).
 */
class AppLock(private val settings: SettingsStore, private val sessions: SessionManager) {
    private val state = MutableStateFlow(false)
    private var leftAt: Long? = null

    val locked: StateFlow<Boolean> = state.asStateFlow()

    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                leftAt = SystemClock.elapsedRealtime()
            }

            override fun onStart(owner: LifecycleOwner) {
                val left = leftAt ?: return
                leftAt = null
                if (settings.current.appLock && sessions.active != null && SystemClock.elapsedRealtime() - left >= LOCK_AFTER_MS) {
                    state.value = true
                }
            }
        })
    }

    fun unlock() {
        state.value = false
    }

    companion object {
        const val LOCK_AFTER_MS = 2 * 60 * 1000L
    }
}
