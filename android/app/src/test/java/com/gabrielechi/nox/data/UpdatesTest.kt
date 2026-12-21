package com.gabrielechi.nox.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.gabrielechi.nox.core.update.AvailableUpdate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UpdatesTest {
    private val settings = SettingsStore(ApplicationProvider.getApplicationContext())
    private val start: Instant = Instant.parse("2026-12-21T10:00:00Z")
    private var published: AvailableUpdate? = version(1)
    private var requests = 0
    private val updates = restarted()

    private fun version(code: Int) = AvailableUpdate(code, "5.6.$code", "https://example.org/NOX-$code.apk")
    private fun restarted() = Updates(settings) { requests++; published }
    private fun Updates.offered() = values.value.toOffer(settings.current)?.versionCode
    private fun Updates.refreshAfter(minutes: Long) = runBlocking { refresh(start.plusSeconds(minutes * 60)) }

    @Test
    fun askedAtMostOnceAnHour() {
        updates.refreshAfter(0)
        updates.refreshAfter(59)
        assertEquals(1, requests)
        updates.refreshAfter(60)
        assertEquals(2, requests)
    }

    @Test
    fun laterLastsUntilNoxRestarts() {
        updates.refreshAfter(0)
        assertEquals(1, updates.offered())
        updates.postpone(forever = false)
        assertNull(updates.offered())
        updates.refreshAfter(60)
        assertNull("the same version is not offered again", updates.offered())
        assertEquals("still in the settings", 1, updates.values.value.available?.versionCode)

        assertEquals(1, restarted().also { it.refreshAfter(0) }.offered())
    }

    @Test
    fun neverAgainConcernsOnlyThatVersion() {
        updates.refreshAfter(0)
        updates.postpone(forever = true)
        val restarted = restarted()
        restarted.refreshAfter(0)
        assertNull(restarted.offered())

        published = version(2)
        restarted.refreshAfter(60)
        assertEquals(2, restarted.offered())
    }

    @Test
    fun aFailedCheckKeepsTheVersionAlreadyFound() {
        updates.refreshAfter(0)
        published = null
        updates.refreshAfter(60)
        assertEquals(1, updates.offered())
    }
}
