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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.CodeDigitStyle
import com.gabrielechi.nox.ui.theme.FingerprintStyle
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme

/**
 * A fingerprint in rows of four groups, in a monospaced font. With [masked] the last four characters are hidden: the
 * user types them as read by the other person, which proves the comparison really happened.
 */
@Composable
fun FingerprintBlock(fingerprint: String, modifier: Modifier = Modifier, masked: Boolean = false) {
    val colors = NoxTheme.colors
    val shown = if (masked) ChatFormat.maskFingerprint(fingerprint).first else fingerprint
    val rows = ChatFormat.fingerprintRows(shown)
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainer.copy(alpha = if (colors.isDark) 0.9f else 1f))
            .border(1.dp, colors.outline.copy(alpha = 0.6f), shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        rows.forEachIndexed { index, row ->
            Text(
                buildAnnotatedString {
                    val hidden = row.indexOf('•')
                    if (hidden < 0) {
                        append(row)
                    } else {
                        append(row.substring(0, hidden))
                        withStyle(SpanStyle(color = colors.tertiary)) { append(row.substring(hidden)) }
                    }
                },
                style = FingerprintStyle,
                color = if (index % 2 == 0) colors.onSurface else colors.onSurface.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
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
                            else -> colors.outline.copy(alpha = 0.6f)
                        },
                        label = "code-border",
                    )
                    val width by animateDpAsState(if (current || success || error) 2.dp else 1.dp, label = "code-border-width")
                    val shape = RoundedCornerShape(16.dp)
                    Box(
                        Modifier
                            .size(width = 56.dp, height = 64.dp)
                            .clip(shape)
                            .background(if (success) colors.primary.copy(alpha = 0.14f) else colors.surfaceContainerHigh.copy(alpha = 0.8f))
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
                        Box(Modifier.size(36.dp).clip(RoundedCornerShape(50)).background(colors.primary), contentAlignment = Alignment.Center) {
                            Icon(NoxIcons.Check, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(20.dp))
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

