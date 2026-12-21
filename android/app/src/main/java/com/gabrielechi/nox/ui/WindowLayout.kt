package com.gabrielechi.nox.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/** How the signed-in app uses the window. It follows the window, not the device: also in split screen and on foldables. */
enum class WindowLayout {
    /** One page at a time, navigation at the bottom. */
    Phone,

    /** One page at a time, navigation on the left: small tablets held upright. */
    Rail,

    /** Navigation on the left, the list of chats and the open conversation side by side: tablets, phones held sideways. */
    TwoPanes,
}

@Composable
fun windowSize(): DpSize = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.let { DpSize(it.width.toDp(), it.height.toDp()) } }

@Composable
fun windowLayout(): WindowLayout {
    val width = windowSize().width
    return when {
        width >= 720.dp -> WindowLayout.TwoPanes
        width >= 600.dp -> WindowLayout.Rail
        else -> WindowLayout.Phone
    }
}
