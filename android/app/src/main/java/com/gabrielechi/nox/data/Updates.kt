package com.gabrielechi.nox.data

import com.gabrielechi.nox.core.update.AvailableUpdate
import com.gabrielechi.nox.core.update.UpdateCheck
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.Duration
import java.time.Instant

/**
 * A newer NOX to download, looked for when the app comes on screen, at most once an hour. As on the desktop it is
 * offered on the sign-in screen, before the saved password is unlocked, and stays available in the settings.
 */
class Updates(private val settings: SettingsStore, private val latest: suspend () -> AvailableUpdate?) {
    constructor(settings: SettingsStore, check: UpdateCheck?) : this(settings, { check?.latest() })

    private val state = MutableStateFlow(State())
    private var checkedAt: Instant? = null

    data class State(val available: AvailableUpdate? = null, private val postponed: Boolean = false) {
        /** The version to offer on the sign-in screen, unless the user put it off or does not want to hear of it. */
        fun toOffer(settings: AppSettings): AvailableUpdate? =
            available?.takeIf { !postponed && it.versionCode != settings.dismissedUpdate }
    }

    val values: StateFlow<State> = state.asStateFlow()

    suspend fun refresh(now: Instant = Instant.now()) {
        if (checkedAt?.let { Duration.between(it, now) < INTERVAL } == true) return
        val found = latest()
        checkedAt = now
        // Another version than the one put off is offered again.
        state.update { if (found == null || found == it.available) it else State(found) }
    }

    /** "Later": not again until NOX restarts, or never for this version. */
    fun postpone(forever: Boolean) {
        val version = state.value.available ?: return
        if (forever) settings.update { it.copy(dismissedUpdate = version.versionCode) }
        state.update { it.copy(postponed = true) }
    }

    private companion object {
        val INTERVAL: Duration = Duration.ofHours(1)
    }
}
