package com.gabrielechi.nox.ui.lock

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.R
import com.gabrielechi.nox.ui.components.AuroraBackground
import com.gabrielechi.nox.ui.components.Avatar
import com.gabrielechi.nox.ui.components.PrimaryButton
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

/** Covers the app until the user authenticates (app lock); swallows every touch. */
@Composable
fun LockScreen(username: String, onUnlock: () -> Unit) {
    val colors = NoxTheme.colors
    AuroraBackground(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        strength = 1.2f,
    ) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.size(200.dp).background(Brush.radialGradient(listOf(colors.primary.copy(alpha = 0.22f), Color.Transparent)), CircleShape))
                Image(painterResource(R.drawable.nox_owl), contentDescription = null, modifier = Modifier.size(112.dp))
            }
            Spacer(Modifier.height(20.dp))
            Text(tr("AndroidLockedTitle"), style = MaterialTheme.typography.headlineMedium, color = colors.onSurface, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Avatar(username, size = 36.dp)
            Spacer(Modifier.height(6.dp))
            Text(tr("AndroidSignedInAs", username), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            PrimaryButton(tr("AndroidUnlock"), onUnlock, Modifier.fillMaxWidth(), icon = NoxIcons.Fingerprint)
        }
    }
}
