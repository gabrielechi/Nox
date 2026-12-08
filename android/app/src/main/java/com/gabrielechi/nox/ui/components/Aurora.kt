package com.gabrielechi.nox.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.gabrielechi.nox.ui.theme.NoxTheme
import kotlin.math.cos
import kotlin.math.sin

/**
 * The background of NOX: the night color with three soft glows (mint, indigo, teal) that drift very slowly. [strength]
 * scales them (1 on the sign-in screen, lower behind lists).
 */
@Composable
fun AuroraBackground(
    modifier: Modifier = Modifier,
    strength: Float = 1f,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = NoxTheme.colors
    val transition = rememberInfiniteTransition(label = "aurora")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(28_000, easing = LinearEasing), RepeatMode.Restart),
        label = "aurora-phase",
    )
    Box(
        modifier = modifier.drawBehind {
            drawRect(colors.background)
            glow(colors.auroraPrimary, strength, Offset(0.15f + 0.06f * cos(phase), 0.08f + 0.04f * sin(phase)), 0.85f)
            glow(colors.auroraSecondary, strength, Offset(0.95f + 0.05f * sin(phase), 0.32f + 0.05f * cos(phase)), 0.75f)
            glow(colors.auroraTertiary, strength, Offset(0.3f + 0.08f * sin(phase + 1f), 1.02f + 0.03f * cos(phase)), 0.9f)
        },
        content = content,
    )
}

private fun DrawScope.glow(color: Color, strength: Float, center: Offset, radius: Float) {
    val c = Offset(size.width * center.x, size.height * center.y)
    val r = maxOf(size.width, size.height) * radius * 0.6f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.copy(alpha = color.alpha * strength), color.copy(alpha = color.alpha * strength * 0.35f), Color.Transparent),
            center = c,
            radius = r,
        ),
        radius = r,
        center = c,
    )
}
