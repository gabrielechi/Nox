package com.gabrielechi.nox.ui.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.core.chat.ChatFormat
import com.gabrielechi.nox.core.chat.ChatService
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.components.PrimaryButton
import com.gabrielechi.nox.ui.components.pressScale
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/** A file chosen to be sent, waiting in the composer. */
@Immutable
data class StagedFile(val key: String, val name: String, val size: Long)

/**
 * The composer: a floating rounded bar with the attach button, the text (up to six lines) and the send button, which
 * grows in with a spring as soon as there is something to send. Chosen files wait above it as chips.
 */
@Composable
fun Composer(
    text: String,
    onText: (String) -> Unit,
    staged: List<StagedFile>,
    onRemoveStaged: (StagedFile) -> Unit,
    onPickMedia: () -> Unit,
    onPickFiles: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = NoxTheme.colors
    val haptics = LocalHapticFeedback.current
    val canSend = text.isNotBlank() || staged.isNotEmpty()
    var menu by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
        AnimatedVisibility(staged.isNotEmpty(), enter = expandVertically(NoxMotion.size) + fadeIn(), exit = shrinkVertically(NoxMotion.size) + fadeOut()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp),
            ) {
                items(staged, key = { it.key }) { file -> StagedChip(file, { onRemoveStaged(file) }, Modifier.animateItem()) }
            }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(colors.surfaceContainerHigh.copy(alpha = if (colors.isDark) 0.96f else 1f))
                    .border(1.dp, colors.outline.copy(alpha = 0.55f), RoundedCornerShape(26.dp))
                    .padding(start = 4.dp, end = 14.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Box {
                    IconCircleButton(NoxIcons.Paperclip, tr("ChatAttach"), { menu = true }, size = 44.dp, tint = colors.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
                    DropdownMenu(
                        expanded = menu,
                        onDismissRequest = { menu = false },
                        shape = RoundedCornerShape(20.dp),
                        containerColor = colors.surfaceContainerHighest,
                    ) {
                        DropdownMenuItem(
                            text = { Text(tr("AndroidAttachPhoto"), style = MaterialTheme.typography.titleSmall) },
                            leadingIcon = { Icon(NoxIcons.Image, contentDescription = null, tint = colors.primary) },
                            onClick = { menu = false; onPickMedia() },
                        )
                        DropdownMenuItem(
                            text = { Text(tr("AndroidAttachFile"), style = MaterialTheme.typography.titleSmall) },
                            leadingIcon = { Icon(NoxIcons.File, contentDescription = null, tint = colors.secondary) },
                            onClick = { menu = false; onPickFiles() },
                        )
                    }
                }
                Box(Modifier.weight(1f).padding(vertical = 15.dp)) {
                    if (text.isEmpty()) {
                        Text(tr("ChatWriteMessage"), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceFaint, maxLines = 1)
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = onText,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        maxLines = 6,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().animateContentSize(NoxMotion.size),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            SendButton(canSend) {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                onSend()
            }
        }
        val remaining = ChatService.MAXIMUM_TEXT_LENGTH - text.length
        AnimatedVisibility(remaining < 500) {
            Text(
                tr("ChatCharacterCounter", text.length, ChatService.MAXIMUM_TEXT_LENGTH),
                style = MaterialTheme.typography.labelSmall,
                color = if (remaining < 0) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 18.dp, top = 6.dp),
            )
        }
    }
}

@Composable
private fun SendButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = NoxTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val scale by animateFloatAsState(if (enabled) 1f else 0.86f, NoxMotion.bouncy(), label = "send-scale")
    val rotation by animateFloatAsState(if (enabled) 0f else -35f, NoxMotion.bouncy(), label = "send-rotation")
    Box(
        Modifier
            .pressScale(interaction, 0.88f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .size(52.dp)
            .clip(CircleShape)
            .background(
                if (enabled) Brush.linearGradient(listOf(colors.outgoingStart, colors.outgoingEnd))
                else Brush.linearGradient(listOf(colors.surfaceContainerHigh, colors.surfaceContainerHigh)),
            )
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            NoxIcons.Send,
            contentDescription = tr("Send"),
            tint = if (enabled) colors.onOutgoing else colors.onSurfaceFaint,
            modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = rotation },
        )
    }
}

@Composable
private fun StagedChip(file: StagedFile, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    val colors = NoxTheme.colors
    Row(
        modifier
            .widthIn(max = 220.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerHigh)
            .border(1.dp, colors.outline.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(fileIcon(file.name), contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(file.name, style = MaterialTheme.typography.labelMedium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(ChatFormat.fileSize(file.size), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
        IconCircleButton(NoxIcons.Close, tr("Cancel"), onRemove, size = 32.dp, iconSize = 16.dp, tint = colors.onSurfaceVariant)
    }
}

/** In place of the composer while the fingerprint has to be compared. */
@Composable
fun VerifyToReply(text: String, actionLabel: String, onVerify: () -> Unit, modifier: Modifier = Modifier) {
    val colors = NoxTheme.colors
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(colors.surfaceContainerHigh)
            .border(1.dp, colors.tertiary.copy(alpha = 0.35f), RoundedCornerShape(26.dp))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(NoxIcons.ShieldAlert, contentDescription = null, tint = colors.tertiary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        }
        Spacer(Modifier.size(12.dp))
        PrimaryButton(actionLabel, onVerify, Modifier.fillMaxWidth(), icon = NoxIcons.Fingerprint, height = 48.dp)
    }
}

