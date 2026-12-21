package com.gabrielechi.nox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.gabrielechi.nox.ui.theme.NoxTheme

/** A dialog of NOX: a retro card with icon and title, text and actions. */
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
    BasicAlertDialog(
        onDismissRequest = { if (dismissible) onDismiss() },
        modifier = modifier.padding(horizontal = 24.dp, vertical = 16.dp).widthIn(max = 460.dp),
        properties = DialogProperties(dismissOnBackPress = dismissible, dismissOnClickOutside = dismissible, usePlatformDefaultWidth = false),
    ) {
        NoxCard(Modifier.fillMaxWidth(), padding = 0.dp, steps = if (tone == Tone.Danger) colors.error else colors.mint) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                    }
                    Text(title, style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
                }
                if (text != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (body != null) {
                    Spacer(Modifier.height(16.dp))
                    body()
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
                dismiss?.invoke()
                confirm()
            }
        }
    }
}

/** A bottom sheet of NOX: square, with the ruler along its top edge. The content stays above the keyboard. */
@Composable
fun NoxSheet(
    onDismiss: () -> Unit,
    state: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = NoxTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = RectangleShape,
        containerColor = colors.surface,
        scrimColor = colors.scrim,
        dragHandle = {
            Box(
                Modifier.fillMaxWidth().height(26.dp).background(colors.surface).ruler(RulerEdge.Top),
                contentAlignment = Alignment.BottomCenter,
            ) { Box(Modifier.size(width = 36.dp, height = 3.dp).background(colors.outline)) }
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 20.dp)
                .padding(top = 14.dp, bottom = 20.dp),
            content = content,
        )
    }
}
