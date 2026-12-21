package com.gabrielechi.nox.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.CodeDigitStyle
import com.gabrielechi.nox.ui.theme.ControlShape
import com.gabrielechi.nox.ui.theme.FingerprintStyle
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme

/** From this width on, the 16 groups of a fingerprint stand in two rows of eight instead of four rows of four. */
private val WIDE_FINGERPRINT = 460.dp

/**
 * A fingerprint, its groups spread over the whole width in a monospaced font. With [masked] the last four characters
 * are hidden: the user types them as read by the other person, which proves the comparison really happened. [framed]
 * puts it on a raised plate, for where it does not already have a card to itself.
 */
@Composable
fun FingerprintBlock(fingerprint: String, modifier: Modifier = Modifier, masked: Boolean = false, framed: Boolean = true) {
    val colors = NoxTheme.colors
    val shown = if (masked) ChatFormat.maskFingerprint(fingerprint).first else fingerprint
    BoxWithConstraints(
        modifier.fillMaxWidth().then(
            if (framed) Modifier.clip(ControlShape).background(colors.surfaceContainerHigh).border(1.dp, colors.outlineVariant, ControlShape).padding(horizontal = 14.dp, vertical = 14.dp)
            else Modifier,
        ),
    ) {
        val columns = if (maxWidth >= WIDE_FINGERPRINT) 8 else 4
        val rows = remember(shown, columns) { shown.split(' ').filter { it.isNotEmpty() }.chunked(columns) }
        // Narrow, or with large text: the groups shrink instead of being cut.
        val size = with(LocalDensity.current) { minOf(18.sp.toPx(), maxWidth.toPx() / columns / 3.3f).toSp() }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in rows) {
                Row(Modifier.fillMaxWidth()) {
                    for (group in row) {
                        val hidden = group.any { it == '•' }
                        Text(
                            group,
                            style = FingerprintStyle.copy(fontSize = size),
                            color = if (hidden) colors.tertiary else colors.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/**
 * Four boxes for the last characters of the fingerprint. It shakes (with a haptic tick) when [error] becomes true and
 * turns green with a check when [success] does.
 */
@Composable
fun CodeInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    length: Int = 4,
    error: Boolean = false,
    success: Boolean = false,
    focusRequester: FocusRequester = remember { FocusRequester() },
    onDone: () -> Unit = {},
) {
    val colors = NoxTheme.colors
    val haptics = LocalHapticFeedback.current
    val shake = remember { Animatable(0f) }
    LaunchedEffect(error) {
        if (error) {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
            shake.animateTo(0f, keyframes {
                durationMillis = 420
                -18f at 60
                16f at 120
                -12f at 180
                9f at 240
                -5f at 300
                2f at 360
            })
        }
    }
    LaunchedEffect(success) { if (success) haptics.performHapticFeedback(HapticFeedbackType.Confirm) }

    BasicTextField(
        value = value,
        onValueChange = { typed ->
            val clean = typed.filter { it.isLetterOrDigit() }.take(length).uppercase()
            onValueChange(clean)
            if (clean.length == length) onDone()
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = modifier.focusRequester(focusRequester).graphicsLayer { translationX = shake.value * density },
        decorationBox = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(length) { index ->
                    val char = value.getOrNull(index)
                    val current = index == value.length && !success
                    val border by animateColorAsState(
                        when {
                            success -> colors.primary
                            error -> colors.error
                            current -> colors.primary.copy(alpha = 0.8f)
                            char != null -> colors.outline
                            else -> colors.outlineVariant
                        },
                        label = "code-border",
                    )
                    val width by animateDpAsState(if (current || success || error) 2.dp else 1.dp, label = "code-border-width")
                    val shape = ControlShape
                    Box(
                        Modifier
                            .size(width = 56.dp, height = 64.dp)
                            .clip(shape)
                            .background(if (success) colors.primaryContainer else colors.surfaceContainerHigh)
                            .border(width, border, shape),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedContent(
                            targetState = char,
                            transitionSpec = { (fadeIn(NoxMotion.enter(200)) + scaleIn(NoxMotion.bouncy(), initialScale = 0.6f)) togetherWith fadeOut(NoxMotion.exit(100)) },
                            label = "code-char",
                        ) { shown ->
                            Text(shown?.toString() ?: "", style = CodeDigitStyle, color = if (success) colors.primary else colors.onSurface)
                        }
                    }
                }
                AnimatedContent(targetState = success, label = "code-success") { ok ->
                    if (ok) {
                        Box(Modifier.size(36.dp).clip(CircleShape).background(colors.mint), contentAlignment = Alignment.Center) {
                            Icon(NoxIcons.Check, contentDescription = null, tint = colors.onMint, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        },
    )
}

/** Normalized comparison of the typed characters with the end of a fingerprint. */
fun fingerprintEndMatches(fingerprint: String, typed: String): Boolean =
    typed.length == 4 && ChatFormat.maskFingerprint(fingerprint).second.equals(typed, ignoreCase = true)

/** Typography for long fingerprints shown in full (settings). */
@Composable
fun fingerprintTextStyle() = FingerprintStyle.copy(color = NoxTheme.colors.onSurface)

