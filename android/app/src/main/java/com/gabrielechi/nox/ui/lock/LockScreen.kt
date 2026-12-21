package com.gabrielechi.nox.ui.lock

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.components.GraphPaper
import com.gabrielechi.nox.ui.components.Owl
import com.gabrielechi.nox.ui.components.PrimaryButton
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/** Covers the app until the user authenticates (app lock); swallows every touch. */
@Composable
fun LockScreen(username: String, onUnlock: () -> Unit) {
    val colors = NoxTheme.colors
    GraphPaper(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Owl(132.dp)
            Spacer(Modifier.height(24.dp))
            Text(tr("AndroidLockedTitle"), style = MaterialTheme.typography.headlineMedium, color = colors.onSurface, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(tr("AndroidSignedInAs", username), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(28.dp))
            PrimaryButton(tr("AndroidUnlock"), onUnlock, Modifier.widthIn(max = 320.dp).fillMaxWidth(), icon = NoxIcons.Fingerprint)
        }
    }
}
