package com.gabrielechi.nox.ui.auth

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.components.OWL_FACES
import com.gabrielechi.nox.ui.components.Owl
import com.gabrielechi.nox.ui.components.RulerEdge
import com.gabrielechi.nox.ui.components.ruler
import com.gabrielechi.nox.ui.theme.NoxTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The whole page while Argon2id opens the vault: the owl of the sign-in card moves to the middle and its faces go out
 * and light up again one after the other, over a ruler with a cursor that runs back and forth. No card and no box: on
 * a tablet the old one was as wide as the screen.
 */
@Composable
fun UnlockingPage(text: String, owlModifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "unlocking")
    val turn by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "turn")
    var ruler by remember { mutableFloatStateOf(0f) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Owl(156.dp, owlModifier, light = { face -> faceLight(turn, face) })
        Spacer(Modifier.height(30.dp))
        Box(
            Modifier.width(200.dp).height(10.dp).onSizeChanged { ruler = it.width.toFloat() }.ruler(
                RulerEdge.Bottom,
                cursor = {
                    val angle = turn * 2 * PI.toFloat()
                    // Longer where it runs, shorter where it turns back.
                    val length = ruler * (0.10f + 0.16f * kotlin.math.abs(sin(angle)))
                    val travel = (ruler - length) / 2f
                    ruler / 2f - cos(angle) * travel to length
                },
            ),
        )
        Spacer(Modifier.height(18.dp))
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = NoxTheme.colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Faces go out during the first half of a [turn] and light up again during the second, in order. */
internal fun faceLight(turn: Float, face: Int): Float {
    val spread = OWL_FACES + SOFT
    val front = (turn * 2f % 1f) * spread
    val passed = ((front - face) / SOFT).coerceIn(0f, 1f)
    val eased = passed * passed * (3f - 2f * passed)
    val lit = if (turn < 0.5f) 1f - eased else eased
    return DIMMED + (1f - DIMMED) * lit
}

/** How many faces the edge of the wave covers, and how lit a face that went out still is. */
private const val SOFT = 5f
private const val DIMMED = 0.12f
