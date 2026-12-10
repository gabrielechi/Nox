package com.gabrielechi.nox

import android.content.Intent
import android.graphics.Color
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.gabrielechi.nox.ui.NoxApp
import com.gabrielechi.nox.ui.navigation.LaunchRequest
import com.gabrielechi.nox.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The only activity. It is a FragmentActivity for the biometric prompt; the whole interface is Compose. It also
 * receives the files shared from other apps ("Send with NOX") and the taps on message notifications.
 */
class MainActivity : FragmentActivity() {
    private val launchRequests = MutableStateFlow<LaunchRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) launchRequests.value = readRequest(intent)
        val graph = (application as NoxApplication).graph
        setContent {
            NoxApp(graph = graph, launchRequests = launchRequests)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            lifecycleScope.launch {
                graph.settings.values.map { it.theme }.distinctUntilChanged().collect(::keepSplashTheme)
            }
        }
    }

    /**
     * The splash screen is drawn by the system before NOX runs, from the theme in the manifest, which follows the
     * system. When the user picked Notte or Carta in NOX, Android 13+ keeps the matching splash theme for the next
     * launches, so a dark NOX does not open with a light splash (or the other way round).
     */
    private fun keepSplashTheme(mode: ThemeMode) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val theme = when (mode) {
            ThemeMode.Dark -> R.style.Theme_Nox_Starting_Night
            ThemeMode.Light -> R.style.Theme_Nox_Starting_Paper
            ThemeMode.System -> Resources.ID_NULL
        }
        runCatching { splashScreen.setSplashScreenTheme(theme) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readRequest(intent)?.let { launchRequests.value = it }
    }

    private fun readRequest(intent: Intent?): LaunchRequest? {
        intent ?: return null
        intent.getStringExtra(EXTRA_CONVERSATION)?.let { return LaunchRequest.OpenConversation(it) }
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                when {
                    stream != null -> LaunchRequest.Share(listOf(stream), null)
                    !text.isNullOrBlank() -> LaunchRequest.Share(emptyList(), text)
                    else -> null
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val streams = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                if (streams.isEmpty()) null else LaunchRequest.Share(streams, null)
            }
            else -> null
        }
    }

    companion object {
        const val EXTRA_CONVERSATION = "com.gabrielechi.nox.CONVERSATION"
    }
}
