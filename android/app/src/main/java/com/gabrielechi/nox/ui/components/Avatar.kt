package com.gabrielechi.nox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.Manrope
import com.gabrielechi.nox.ui.theme.NoxTheme

/** Color of a person, the same on every NOX client (derived from username and fingerprint). */
fun avatarColor(username: String, fingerprint: String? = null): Color = Color(ChatFormat.avatarColor(username, fingerprint).toInt())

/**
 * Initials on a gradient of the person's color, with the green badge when the fingerprint was verified. [self] shows
 * the "notes to self" style.
 */
@Composable
fun Avatar(
    username: String,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    fingerprint: String? = null,
    verified: Boolean = false,
    warning: Boolean = false,
) {
    val colors = NoxTheme.colors
    val base = remember(username, fingerprint) { avatarColor(username, fingerprint) }
    val brush = remember(base, colors.isDark) {
        Brush.linearGradient(listOf(lerp(base, Color.White, 0.22f), base, lerp(base, Color.Black, 0.18f)))
    }
    Box(modifier.size(size)) {
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(brush),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                ChatFormat.initials(username),
                color = Color.White,
                fontFamily = Manrope,
                fontWeight = FontWeight.ExtraBold,
                fontSize = (size.value * 0.36f).sp,
                maxLines = 1,
            )
        }
        val badge = size * 0.34f
        if (verified || warning) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 2.dp, y = 2.dp)
                    .size(badge + 4.dp)
                    .clip(CircleShape)
                    .background(colors.background)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(if (warning) colors.tertiary else colors.primary)
                    .border(0.dp, Color.Transparent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (warning) NoxIcons.Alert else NoxIcons.Check,
                    contentDescription = null,
                    tint = if (warning) colors.onTertiary else colors.onPrimary,
                    modifier = Modifier.size(badge * 0.62f),
                )
            }
        }
    }
}
