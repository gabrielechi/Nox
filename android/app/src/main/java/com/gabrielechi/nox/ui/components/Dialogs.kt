package com.gabrielechi.nox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.gabrielechi.nox.ui.theme.NoxTheme

/** A dialog of NOX: colored icon on top, title, text and actions. */
@Composable
fun NoxDialog(
    title: String,
    text: String?,
    onDismiss: () -> Unit,
    confirm: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: Tone = Tone.Info,
    dismiss: (@Composable () -> Unit)? = null,
    dismissible: Boolean = true,
    body: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = NoxTheme.colors
    val accent = colors.toneColor(tone)
    AlertDialog(
        onDismissRequest = { if (dismissible) onDismiss() },
        modifier = modifier,
        properties = DialogProperties(dismissOnBackPress = dismissible, dismissOnClickOutside = dismissible, usePlatformDefaultWidth = true),
        shape = RoundedCornerShape(32.dp),
        containerColor = colors.surfaceContainer,
        tonalElevation = 0.dp,
        icon = icon?.let {
            {
                Box(Modifier.size(56.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    Icon(it, contentDescription = null, tint = accent, modifier = Modifier.size(28.dp))
                }
            }
        },
        title = { Text(title, style = MaterialTheme.typography.headlineSmall, color = colors.onSurface) },
        text = if (text == null && body == null) null else {
            {
                Column {
                    if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    if (body != null) {
                        if (text != null) Spacer(Modifier.height(16.dp))
                        body()
                    }
                }
            }
        },
        confirmButton = confirm,
        dismissButton = dismiss,
    )
}

/** A bottom sheet of NOX: large radius, a handle and the content padded above the navigation bar. */
@Composable
fun NoxSheet(
    onDismiss: () -> Unit,
    state: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = NoxTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        containerColor = colors.surfaceContainer,
        scrimColor = colors.scrim,
        dragHandle = {
            Box(Modifier.padding(top = 12.dp, bottom = 8.dp).size(width = 40.dp, height = 4.dp).clip(CircleShape).background(colors.outline))
        },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp), content = content)
    }
}
