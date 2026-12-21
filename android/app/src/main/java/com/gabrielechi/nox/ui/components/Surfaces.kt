package com.gabrielechi.nox.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.theme.ControlShape
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxPalette
import com.gabrielechi.nox.ui.theme.NoxTheme
import kotlin.math.roundToInt

/** Measures of the retro cards, the same as on the desktop: three mint steps of 3, outlined in ink. */
private object Retro {
    val Step = 3.dp
    const val STEPS = 3
    val Outline = 2.dp

    /** Room that the steps take above and to the right of the card. */
    val Reach = 11.dp
}

/**
 * A card of NOX in the style of noxft.it: square, framed in ink, on three mint steps towards the top right. The steps
 * come out one after the other when the card appears. With [onClick] the card is pushed back onto its steps while
 * pressed. The steps take 11 dp above and to the right, inside the size of the card.
 */
@Composable
fun NoxCard(
    modifier: Modifier = Modifier,
    padding: Dp = 20.dp,
    onClick: (() -> Unit)? = null,
    fill: Color = NoxTheme.colors.surface,
    frame: Color = NoxTheme.colors.ink,
    steps: Color = NoxTheme.colors.mint,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = NoxTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val push by animateFloatAsState(if (pressed) 1f else 0f, NoxMotion.press(), label = "card-push")
    val still = LocalInspectionMode.current
    val rise = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(Unit) { rise.animateTo(1f, tween(NoxMotion.MEDIUM, delayMillis = 90, easing = NoxMotion.EmphasizedDecelerate)) }
    Box(
        modifier
            .padding(top = Retro.Reach, end = Retro.Reach)
            .drawBehind {
                val step = Retro.Step.toPx().roundToInt().toFloat()
                val outline = Retro.Outline.toPx().roundToInt().toFloat()
                // Whole steps, as in a pixel drawing: they appear one at a time.
                val shown = (rise.value * Retro.STEPS).roundToInt()
                for (index in shown downTo 1) {
                    val offset = step * index
                    drawRect(colors.inkStep, Offset(offset - outline, -offset - outline), Size(size.width + outline * 2, size.height + outline * 2))
                }
                for (index in shown downTo 1) drawRect(steps, Offset(step * index, -step * index), size)
            }
            .graphicsLayer {
                val travel = Retro.Step.toPx() * (Retro.STEPS - 1) * push
                translationX = travel
                translationY = -travel
            }
            .background(fill)
            .border(Retro.Outline, frame)
            .then(
                if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = ripple(color = colors.primary), role = Role.Button, onClick = onClick)
                else Modifier,
            ),
    ) {
        Column(Modifier.fillMaxWidth().padding(padding), content = content)
    }
}

enum class Tone { Info, Success, Warning, Danger }

fun NoxPalette.toneColor(tone: Tone): Color = when (tone) {
    Tone.Info -> secondary
    Tone.Success -> primary
    Tone.Warning -> tertiary
    Tone.Danger -> error
}

private fun NoxPalette.toneContainer(tone: Tone): Color = when (tone) {
    Tone.Info -> secondaryContainer
    Tone.Success -> primaryContainer
    Tone.Warning -> tertiaryContainer
    Tone.Danger -> errorContainer
}

/** A banner in a conversation or a form: icon, text and up to two actions. */
@Composable
fun StatusBanner(
    text: String,
    tone: Tone,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    title: String? = null,
    actions: (@Composable (Color) -> Unit)? = null,
) {
    val colors = NoxTheme.colors
    val accent = colors.toneColor(tone)
    Column(
        modifier
            .fillMaxWidth()
            .clip(ControlShape)
            .background(colors.toneContainer(tone))
            .border(1.dp, accent.copy(alpha = 0.45f), ControlShape)
            .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = if (actions == null) 12.dp else 4.dp)
            .animateContentSize(NoxMotion.size),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.padding(top = 1.dp).size(18.dp))
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                if (title != null) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                    Spacer(Modifier.size(2.dp))
                }
                Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
            }
        }
        if (actions != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions(accent) }
    }
}

/** An empty page: icon, title, a line of text and what to do. Drawn straight on the paper, with no box around it. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    text: String?,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val colors = NoxTheme.colors
    Column(modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(40.dp))
        Spacer(Modifier.size(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = colors.onSurface, textAlign = TextAlign.Center)
        if (text != null) {
            Spacer(Modifier.size(6.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (action != null) {
            Spacer(Modifier.size(24.dp))
            action()
        }
    }
}

/** A small label ("Verificato", "Identità cambiata"…). */
@Composable
fun Chip(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, color: Color = NoxTheme.colors.primary) {
    Row(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
    }
}
