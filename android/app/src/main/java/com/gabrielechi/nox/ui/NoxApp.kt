package com.gabrielechi.nox.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.lifecycleScope
import com.gabrielechi.nox.AppGraph
import com.gabrielechi.nox.core.i18n.Texts
import com.gabrielechi.nox.data.SessionState
import com.gabrielechi.nox.platform.Biometrics
import com.gabrielechi.nox.platform.FileActions
import com.gabrielechi.nox.platform.findActivity
import com.gabrielechi.nox.ui.auth.AuthModel
import com.gabrielechi.nox.ui.auth.AuthScreen
import com.gabrielechi.nox.ui.lock.LockScreen
import com.gabrielechi.nox.ui.main.SignedInApp
import com.gabrielechi.nox.ui.navigation.LaunchRequest
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** The root of the interface: theme and language, sign-in or the signed-in app, the app lock on top. */
@Composable
fun NoxApp(graph: AppGraph, launchRequests: MutableStateFlow<LaunchRequest?>) {
    val settings by graph.settings.values.collectAsState()
    val language by Texts.language.collectAsState()
    val state by graph.sessions.state.collectAsState()
    val locked by graph.lock.locked.collectAsState()
    val scope = rememberCoroutineScope()
    val notices = remember { Notices(scope) }
    val activity = LocalContext.current.findActivity() ?: return

    LaunchedEffect(Unit) { graph.sessions.notices.collect { notices.show(it) } }

    val updates by graph.updates.values.collectAsState()
    LifecycleStartEffect(Unit) {
        val check = scope.launch { graph.updates.refresh() }
        onStopOrDispose { check.cancel() }
    }

    NoxTheme(mode = settings.theme) {
        CompositionLocalProvider(LocalLanguage provides language, LocalNotices provides notices) {
            Box(Modifier.fillMaxSize()) {
                AnimatedContent(
                    targetState = state,
                    contentKey = { (it as? SessionState.Active)?.session ?: "signed-out" },
                    transitionSpec = {
                        // Both sides are drawn on the same paper: only what stands on it changes.
                        fadeIn(tween(320, delayMillis = 80, easing = NoxMotion.EmphasizedDecelerate)) togetherWith fadeOut(NoxMotion.exit(220))
                    },
                    label = "session",
                ) { current ->
                    when (current) {
                        is SessionState.Active -> SignedInApp(graph, current.session, launchRequests)
                        SessionState.SignedOut -> {
                            val model = remember { AuthModel(graph, activity, activity.lifecycleScope) }
                            AuthScreen(
                                state = model.state,
                                actions = model,
                                language = settings.language,
                                onLanguage = {
                                    graph.settings.update { it.copy(language = if (it.language == Texts.ITALIAN) Texts.ENGLISH else Texts.ITALIAN) }
                                },
                            )
                            // Only here, never over a session, and before the saved password is unlocked.
                            updates.toOffer(settings)?.takeIf { model.state.busy == null }?.let { update ->
                                UpdateDialog(
                                    update,
                                    onDownload = {
                                        graph.updates.postpone(forever = false)
                                        FileActions.browse(activity, update.url)?.let(notices::show)
                                    },
                                    onLater = graph.updates::postpone,
                                )
                            }
                        }
                    }
                }

                val session = (state as? SessionState.Active)?.session
                AnimatedVisibility(locked && session != null && settings.appLock, enter = fadeIn(), exit = fadeOut(NoxMotion.exit(260))) {
                    val unlock: () -> Unit = {
                        scope.launch {
                            val ok = !Biometrics.canLock(activity) ||
                                Biometrics.confirm(activity, Texts.t("AndroidBiometricPromptTitle"), Texts.t("AndroidBiometricPromptSubtitle", session?.username.orEmpty()))
                            if (ok) graph.lock.unlock()
                        }
                    }
                    LaunchedEffect(Unit) { unlock() }
                    LockScreen(session?.username.orEmpty(), unlock)
                }

                NoticeHost(notices, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(bottom = 72.dp))
            }
        }
    }
}
