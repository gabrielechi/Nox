package com.gabrielechi.nox.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest

/** Whether the on-screen keyboard takes part of the screen (a floating keyboard does not). */
@Composable
fun keyboardVisible(): Boolean {
    val density = LocalDensity.current
    val keyboard = WindowInsets.ime
    val navigation = WindowInsets.navigationBars
    val visible by remember(density) { derivedStateOf { keyboard.getBottom(density) > navigation.getBottom(density) } }
    return visible
}

/** The scroll of the form around a field, whose height changes while one step of the sign-in takes the place of another. */
val LocalFormScroll = staticCompositionLocalOf<ScrollState?> { null }

/**
 * Keeps the whole element above the keyboard while something inside it has the focus: put it on a group such as a
 * field and its button, inside a scrolling container with `imePadding()`. Compose alone keeps only the line being
 * typed in view, so the button and half of the field ended up under the keyboard. [margin] is left free around it.
 */
@Composable
fun Modifier.keepAboveKeyboard(margin: Dp = 16.dp): Modifier {
    val density = LocalDensity.current
    val keyboard = WindowInsets.ime
    val form = LocalFormScroll.current
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    if (focused) {
        LaunchedEffect(density, form) {
            // Every step of the keyboard's animation, and every change of the group (an error under the field) or of the
            // form (the next step, with the keyboard already open).
            snapshotFlow { Triple(keyboard.getBottom(density), form?.maxValue, size) }.collectLatest { (_, _, current) ->
                withFrameNanos { }
                val space = with(density) { margin.toPx() }
                requester.bringIntoView(Rect(0f, -space, current.width.toFloat(), current.height + space))
            }
        }
    }
    return this
        .bringIntoViewRequester(requester)
        .onFocusChanged { focused = it.hasFocus }
        .onSizeChanged { size = it }
}
