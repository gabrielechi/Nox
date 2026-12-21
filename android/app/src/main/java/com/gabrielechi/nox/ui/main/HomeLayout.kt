package com.gabrielechi.nox.ui.main

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.WindowLayout
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.NavItem
import com.gabrielechi.nox.ui.components.Owl
import com.gabrielechi.nox.ui.components.RulerNavigationBar
import com.gabrielechi.nox.ui.components.RulerNavigationRail
import com.gabrielechi.nox.ui.components.keyboardVisible
import com.gabrielechi.nox.ui.navigation.Destination
import com.gabrielechi.nox.ui.navigation.HomeTab
import com.gabrielechi.nox.ui.navigation.Navigator
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.windowSize
import kotlin.coroutines.cancellation.CancellationException

/** The pages of the home with their navigation: below on a phone, on the left where the window is wider. */
@Composable
fun HomeFrame(
    layout: WindowLayout,
    items: List<NavItem>,
    tab: HomeTab,
    username: String,
    onTab: (HomeTab) -> Unit,
    page: @Composable (HomeTab) -> Unit,
) {
    val saved = rememberSaveableStateHolder()
    val pages: @Composable (Modifier) -> Unit = { modifier ->
        AnimatedContent(
            targetState = tab,
            modifier = modifier,
            transitionSpec = {
                val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                if (layout == WindowLayout.Phone) {
                    (fadeIn(NoxMotion.enter(260)) + slideInHorizontally(NoxMotion.offset) { it / 10 * direction }) togetherWith
                        (fadeOut(NoxMotion.exit(120)) + slideOutHorizontally(NoxMotion.offset) { -it / 10 * direction })
                } else {
                    (fadeIn(NoxMotion.enter(260)) + slideInVertically(NoxMotion.offset) { it / 16 * direction }) togetherWith
                        (fadeOut(NoxMotion.exit(120)) + slideOutVertically(NoxMotion.offset) { -it / 16 * direction })
                }
            },
            label = "home-tab",
        ) { current -> saved.SaveableStateProvider(current.name) { page(current) } }
    }
    if (layout == WindowLayout.Phone) {
        Column(Modifier.fillMaxSize()) {
            pages(Modifier.weight(1f).fillMaxWidth())
            // While typing the keyboard takes the place of the navigation.
            AnimatedVisibility(
                !keyboardVisible(),
                enter = expandVertically(NoxMotion.size) + fadeIn(),
                exit = shrinkVertically(NoxMotion.size) + fadeOut(),
            ) {
                RulerNavigationBar(items, tab.name, { onTab(HomeTab.valueOf(it)) })
            }
        }
    } else {
        Row(Modifier.fillMaxSize()) {
            val short = windowSize().height < 480.dp
            RulerNavigationRail(
                items, tab.name, { onTab(HomeTab.valueOf(it)) },
                header = { if (!short) Owl(46.dp, Modifier.padding(top = 6.dp)) },
                footer = {
                    if (!short) {
                        Avatar(username, Modifier.clip(CircleShape).clickable(role = Role.Button) { onTab(HomeTab.Settings) }, size = 40.dp)
                    }
                },
            )
            pages(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/**
 * One page at a time, the conversation over the home. The back gesture drags the page under the finger: letting go
 * finishes it, moving back cancels it.
 */
@Composable
fun StackedPages(
    navigator: Navigator,
    content: @Composable SharedTransitionScope.(Destination, AnimatedContentScope) -> Unit,
) {
    val seekable = remember(navigator) { SeekableTransitionState(navigator.current) }
    val transition = rememberTransition(seekable, label = "navigation")
    val current = navigator.current
    LaunchedEffect(current, seekable) {
        if (seekable.targetState != current || seekable.currentState != current) seekable.animateTo(current)
    }
    PredictiveBackHandler(enabled = navigator.canGoBack) { events ->
        val previous = navigator.previous ?: return@PredictiveBackHandler
        try {
            events.collect { event -> seekable.seekTo(event.progress * GESTURE_SHARE, previous) }
            navigator.back()
        } catch (cancelled: CancellationException) {
            navigator.cancelBack()
            throw cancelled
        }
    }
    // A cancelled gesture leaves the transition halfway: it runs back to the page that is still open.
    LaunchedEffect(navigator.cancelledBacks) {
        if (navigator.cancelledBacks > 0 && seekable.targetState != navigator.current) seekable.animateTo(navigator.current)
    }
    SharedTransitionLayout(Modifier.fillMaxSize()) {
        transition.AnimatedContent(
            transitionSpec = {
                if (targetState is Destination.Conversation && initialState is Destination.Home) {
                    (slideInHorizontally(NoxMotion.offset) { it / 3 } + fadeIn(NoxMotion.enter(260))) togetherWith
                        (slideOutHorizontally(NoxMotion.offset) { -it / 8 } + fadeOut(NoxMotion.exit(220)))
                } else {
                    (slideInHorizontally(NoxMotion.offset) { -it / 8 } + fadeIn(NoxMotion.enter(260))) togetherWith
                        (slideOutHorizontally(NoxMotion.offset) { it / 3 } + fadeOut(NoxMotion.exit(220)))
                }
            },
        ) { destination -> content(this@SharedTransitionLayout, destination, this) }
    }
}

/** How much of the transition the back gesture can show before the finger lets go. */
private const val GESTURE_SHARE = 0.55f

/** The list of chats beside the open conversation (or [content] for [Destination.Home]: how to start one). */
@Composable
fun ChatPanes(
    current: Destination,
    list: @Composable () -> Unit,
    content: @Composable (Destination) -> Unit,
) {
    val width = windowSize().width
    val listWidth = when {
        width >= 1200.dp -> 380.dp
        width >= 900.dp -> 330.dp
        else -> 286.dp
    }
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.width(listWidth).fillMaxHeight()) { list() }
        VerticalDivider(color = NoxTheme.colors.outlineVariant)
        AnimatedContent(
            targetState = current,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            transitionSpec = {
                val leaving: ExitTransition = fadeOut(NoxMotion.exit(110))
                val entering: EnterTransition = fadeIn(NoxMotion.enterAfter(110, 240)) + slideInHorizontally(NoxMotion.offset) { it / 24 }
                entering togetherWith leaving
            },
            label = "open-chat",
        ) { destination -> content(destination) }
    }
}
