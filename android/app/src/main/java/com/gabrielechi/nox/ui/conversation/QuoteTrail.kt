package com.gabrielechi.nox.ui.conversation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.theme.NoxMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * From a quote to the message it quotes, and back. The original is brought in view and lit up for a moment; the reply
 * left behind is remembered ([canGoBack]) until it is in view again, or the user goes to the end of the conversation.
 * Quotes of quotes are followed back one step at a time.
 */
@Stable
class QuoteTrail(private val list: LazyListState, private val scope: CoroutineScope, private val density: Density) {
    private val replies = mutableStateListOf<String>()
    private val light = Animatable(0f)
    private var lit by mutableStateOf<String?>(null)
    private var moving by mutableStateOf(false)
    private var jump: Job? = null
    private var glow: Job? = null

    val canGoBack: Boolean get() = replies.isNotEmpty()

    /** How much the message with this [key] is lit up now, from 0 to 1. Read while drawing. */
    fun light(key: String): Float = if (key == lit) light.value else 0f

    /** From [reply] to the message it quotes, both keys of [items]. */
    fun open(items: List<ChatItem>, reply: String, original: String) {
        if (!goTo(items, original)) return
        replies.remove(reply)
        replies += reply
    }

    /** Back to the last reply left. */
    fun back(items: List<ChatItem>) {
        // One deleted meanwhile is skipped.
        while (replies.isNotEmpty()) if (goTo(items, replies.removeAt(replies.lastIndex))) return
    }

    private fun goTo(items: List<ChatItem>, key: String): Boolean {
        val index = items.indexOfFirst { it.key == key }
        if (index < 0) return false
        jump?.cancel()
        moving = true
        jump = scope.launch {
            try {
                bringInView(index, key)
            } finally {
                // Not when another jump took its place.
                if (jump == coroutineContext[Job]) moving = false
            }
        }
        // On its own: a finger on the list stops the movement, not the light.
        glow?.cancel()
        glow = scope.launch {
            lit = key
            light.snapTo(1f)
            light.animateTo(0f, tween(LIGHT_MILLIS, LIGHT_HOLD_MILLIS, LinearEasing))
            lit = null
        }
        return true
    }

    /** A message wholly in view stays where it is; otherwise it stops in the middle, a tall one at its beginning. */
    private suspend fun bringInView(index: Int, key: String) {
        val shown = item(key)
        if (shown != null && shown.offset >= 0 && shown.offset + shown.size <= space) return
        val older = index > list.firstVisibleItemIndex
        // Its height is known only once laid out: a first jump measures it, before the next frame.
        list.scrollToItem(index)
        val size = item(key)?.size ?: return
        val above = maxOf(with(density) { 12.dp.roundToPx() }, (space - size) / 2)
        val glide = with(density) { GLIDE.roundToPx() } * if (older) 1 else -1
        // The list grows upwards: offsets are counted from the bottom. The last stretch is seen, to tell where it went.
        list.scrollToItem(index, size - space + above - glide)
        list.animateScrollBy(glide.toFloat(), NoxMotion.enter(NoxMotion.MEDIUM))
    }

    /** Forgets the replies back in view, all of them at the end of the conversation. */
    internal suspend fun follow() = snapshotFlow { Triple(moving, replies.size, list.layoutInfo) }.collect { (moving, _, _) ->
        if (moving || replies.isEmpty()) return@collect
        if (!list.canScrollBackward) replies.clear()
        while (replies.isNotEmpty() && isInView(replies.last())) replies.removeAt(replies.lastIndex)
    }

    private fun isInView(key: String): Boolean {
        val item = item(key) ?: return false
        val visible = minOf(item.offset + item.size, space) - maxOf(item.offset, 0)
        return visible >= minOf(item.size, with(density) { 24.dp.roundToPx() })
    }

    private fun item(key: String): LazyListItemInfo? = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    /** Height left to the messages between the header and the composer. */
    private val space: Int get() = with(list.layoutInfo) { viewportSize.height - beforeContentPadding - afterContentPadding }

    private companion object {
        const val LIGHT_MILLIS = 1300
        const val LIGHT_HOLD_MILLIS = 400
        val GLIDE = 72.dp
    }
}

@Composable
fun rememberQuoteTrail(list: LazyListState): QuoteTrail {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val trail = remember(list, density) { QuoteTrail(list, scope, density) }
    LaunchedEffect(trail) { trail.follow() }
    return trail
}
