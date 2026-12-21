package com.gabrielechi.nox.flows

import android.app.Application
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.gabrielechi.nox.AppGraph
import com.gabrielechi.nox.core.fake.FakeNoxServer
import com.gabrielechi.nox.ui.auth.AuthModel
import com.gabrielechi.nox.ui.auth.AuthStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The "Use the public server" switch, with an in-memory server in its place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PublicServerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var server: FakeNoxServer

    @Before
    fun setUp() {
        server = FakeNoxServer()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    private fun model(publicServer: String) = AuthModel(
        AppGraph(ApplicationProvider.getApplicationContext()),
        Robolectric.buildActivity(FragmentActivity::class.java).setup().get(),
        scope,
        publicServer,
    )

    private fun AuthModel.waitUntilIdle() {
        val end = System.nanoTime() + 30_000_000_000
        do {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        } while (state.busy != null && System.nanoTime() < end)
        assertNull("still busy", state.busy)
    }

    @Test
    fun turningItOnConnectsAtOnce() {
        val model = model(server.url)
        model.usePublicServerChanged(true)
        assertTrue(model.state.usePublicServer)
        assertEquals(server.url, model.state.server)
        model.waitUntilIdle()
        assertEquals(AuthStep.Username, model.state.step)
        assertNull(model.state.error)

        // Going back to choose another server starts from the switch off.
        model.back()
        assertEquals(AuthStep.Server, model.state.step)
        assertFalse(model.state.usePublicServer)
    }

    @Test
    fun itGoesOffWhenTheServerDoesNotAnswer() {
        val address = server.url
        server.close()
        val model = model(address)
        model.usePublicServerChanged(true)
        model.waitUntilIdle()
        assertEquals(AuthStep.Server, model.state.step)
        assertFalse(model.state.usePublicServer)
        assertNotNull(model.state.error)
    }

    @Test
    fun typingAnAddressTurnsItOff() {
        val model = model(server.url)
        model.usePublicServerChanged(true)
        model.waitUntilIdle()
        model.changeServer()
        model.serverChanged("nox.example.org")
        assertFalse(model.state.usePublicServer)
        assertEquals("nox.example.org", model.state.server)
    }
}
