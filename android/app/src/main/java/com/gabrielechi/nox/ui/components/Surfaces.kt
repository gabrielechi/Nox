package com.gabrielechi.nox.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxPalette
import com.gabrielechi.nox.ui.theme.NoxTheme

/** A card of NOX: slightly translucent on the dark theme (the aurora shows through), thin border, large radius. */
@Composable
fun NoxCard(
    modifier: Modifier = Modifier,
    radius: Dp = 28.dp,
    padding: Dp = 22.dp,
    elevated: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = NoxTheme.colors
    val shape = RoundedCornerShape(radius)
    val fill = if (colors.isDark) colors.surface.copy(alpha = if (elevated) 0.94f else 0.82f) else colors.surface
    Column(
        modifier
            .clip(shape)
            .background(fill)
            .border(1.dp, Brush.verticalGradient(listOf(colors.outline.copy(alpha = 0.9f), colors.outlineVariant.copy(alpha = 0.4f))), shape)
            .padding(padding),
        content = content,
    )
}

enum class Tone { Info, Success, Warning, Danger }

fun NoxPalette.toneColor(tone: Tone): Color = when (tone) {
    Tone.Info -> secondary
    Tone.Success -> primary
    Tone.Warning -> tertiary
    Tone.Danger -> error
}

/** A banner in a conversation or a form: colored icon, text and up to two actions. */
@Composable
fun StatusBanner(
    text: String,
    tone: Tone,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    title: String? = null,
    actions: @Composable (Color) -> Unit = {},
) {
    val colors = NoxTheme.colors
    val accent = colors.toneColor(tone)
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.copy(alpha = if (colors.isDark) 0.11f else 0.12f))
            .border(1.dp, accent.copy(alpha = 0.28f), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .animateContentSize(NoxMotion.size),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            if (icon != null) {
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp)) }
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                if (title != null) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                    Spacer(Modifier.size(2.dp))
                }
                Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface.copy(alpha = 0.86f))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) { actions(accent) }
    }
}

/** A large icon in a glowing circle, a title and a text: empty lists and first steps. */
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
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(132.dp).background(
                    Brush.radialGradient(listOf(colors.primary.copy(alpha = 0.22f), Color.Transparent)),
                    CircleShape,
                ),
            )
            Box(
                Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(Brush.linearGradient(listOf(colors.surfaceContainerHigh, colors.surfaceContainer)))
                    .border(1.dp, colors.outline.copy(alpha = 0.7f), RoundedCornerShape(26.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(34.dp)) }
        }
        Spacer(Modifier.size(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = colors.onSurface, textAlign = TextAlign.Center)
        if (text != null) {
            Spacer(Modifier.size(8.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (action != null) {
            Spacer(Modifier.size(24.dp))
            action()
        }
    }
}

/** A small rounded label ("Verificato", "Identità cambiata"…). */
@Composable
fun Chip(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, color: Color = NoxTheme.colors.primary) {
    Row(
        modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
    }
}
