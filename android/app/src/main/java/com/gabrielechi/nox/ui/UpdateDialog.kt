package com.gabrielechi.nox.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.BuildConfig
import com.gabrielechi.nox.core.update.AvailableUpdate
import com.gabrielechi.nox.ui.components.NoxDialog
import com.gabrielechi.nox.ui.components.TextAction
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxTheme

/** "New version available", on the sign-in screen: the APK is downloaded by the browser. */
@Composable
fun UpdateDialog(update: AvailableUpdate, onDownload: () -> Unit, onLater: (forever: Boolean) -> Unit) {
    val colors = NoxTheme.colors
    var forever by rememberSaveable(update.versionCode) { mutableStateOf(false) }
    NoxDialog(
        title = tr("UpdateAvailableTitle"),
        text = tr("UpdateAvailableMessage", update.versionName, BuildConfig.VERSION_NAME),
        icon = NoxIcons.Download,
        onDismiss = { onLater(forever) },
        confirm = { TextAction(tr("UpdateNow"), onDownload) },
        dismiss = { TextAction(tr("UpdateLater"), { onLater(forever) }, color = colors.onSurfaceVariant) },
        body = {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Checkbox) { forever = !forever },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = forever,
                    onCheckedChange = { forever = it },
                    colors = CheckboxDefaults.colors(checkedColor = colors.primary, checkmarkColor = colors.onPrimary, uncheckedColor = colors.outline),
                )
                Text(tr("UpdateDontShowAgain"), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        },
    )
}
