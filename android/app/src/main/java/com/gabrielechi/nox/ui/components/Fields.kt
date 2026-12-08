package com.gabrielechi.nox.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/**
 * The text field of NOX: label above, a soft container whose border lights up in the accent color when focused (red
 * on error), an optional leading icon and, for passwords, the eye to show the text.
 */
@Composable
fun NoxTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    leadingIcon: ImageVector? = null,
    isPassword: Boolean = false,
    error: String? = null,
    supporting: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    focusRequester: FocusRequester? = null,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = NoxTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var revealed by remember { mutableStateOf(false) }
    val border by animateColorAsState(
        when {
            error != null -> colors.error
            focused -> colors.primary
            else -> colors.outline.copy(alpha = 0.7f)
        },
        label = "field-border",
    )
    val borderWidth by animateDpAsState(if (focused || error != null) 1.6.dp else 1.dp, label = "field-border-width")
    val container by animateColorAsState(
        if (focused) colors.surfaceContainerHigh else colors.surfaceContainer.copy(alpha = if (colors.isDark) 0.85f else 1f),
        label = "field-container",
    )
    val shape = RoundedCornerShape(18.dp)

    Column(modifier) {
        if (label != null) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = if (error != null) colors.error else if (focused) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(shape)
                .background(container)
                .border(borderWidth, border, shape)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Icon(leadingIcon, contentDescription = null, tint = if (focused) colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
            }
            Box(Modifier.weight(1f).padding(vertical = 16.dp)) {
                if (value.isEmpty() && placeholder != null) {
                    Text(placeholder, style = textStyle, color = colors.onSurfaceFaint, maxLines = 1)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    singleLine = singleLine,
                    textStyle = textStyle.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    interactionSource = interaction,
                    visualTransformation = if (isPassword && !revealed) PasswordVisualTransformation('•') else VisualTransformation.None,
                    keyboardOptions = if (isPassword) keyboardOptions.copy(keyboardType = KeyboardType.Password, autoCorrectEnabled = false) else keyboardOptions,
                    keyboardActions = keyboardActions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
                )
            }
            if (isPassword) {
                IconCircleButton(
                    icon = if (revealed) NoxIcons.EyeOff else NoxIcons.Eye,
                    contentDescription = tr("ShowPassword"),
                    onClick = { revealed = !revealed },
                    size = 40.dp,
                    iconSize = 20.dp,
                    tint = colors.onSurfaceVariant,
                )
            }
            trailing?.invoke()
        }
        AnimatedVisibility(
            visible = error != null || supporting != null,
            enter = fadeIn(NoxMotion.enter()) + expandVertically(NoxMotion.size),
            exit = fadeOut(NoxMotion.exit()) + shrinkVertically(NoxMotion.size),
        ) {
            Row(Modifier.padding(start = 6.dp, top = 8.dp, end = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (error != null) {
                    Icon(NoxIcons.Alert, contentDescription = null, tint = colors.error, modifier = Modifier.size(15.dp).padding(top = 1.dp))
                }
                Text(
                    error ?: supporting.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error != null) colors.error else colors.onSurfaceVariant,
                )
            }
        }
    }
}
