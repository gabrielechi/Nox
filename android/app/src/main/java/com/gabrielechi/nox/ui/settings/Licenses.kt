package com.gabrielechi.nox.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.components.Chevron
import com.gabrielechi.nox.ui.components.NoxSheet
import com.gabrielechi.nox.ui.theme.JetBrainsMono
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr

private class Component(val name: String, val license: String, val asset: String? = null)

private val components = listOf(
    Component("Manrope", "SIL Open Font License 1.1", "licenses/manrope.txt"),
    Component("JetBrains Mono", "SIL Open Font License 1.1", "licenses/jetbrains_mono.txt"),
    Component("Lucide icons", "ISC License", "licenses/lucide.txt"),
    Component("Bouncy Castle", "MIT License"),
    Component("OkHttp", "Apache License 2.0"),
    Component("Kotlin, kotlinx.coroutines, kotlinx.serialization", "Apache License 2.0"),
    Component("AndroidX, Jetpack Compose, Material 3", "Apache License 2.0"),
    Component("zxcvbn4j", "MIT License"),
)

@Composable
fun LicensesSheet(onDismiss: () -> Unit) {
    val colors = NoxTheme.colors
    val context = LocalContext.current
    var open by remember { mutableStateOf<String?>(null) }
    NoxSheet(onDismiss) {
        Text(tr("AndroidLicenses"), style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
        Spacer(Modifier.padding(6.dp))
        LazyColumn(Modifier.heightIn(max = 560.dp)) {
            items(components, key = { it.name }) { component ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(enabled = component.asset != null) { open = if (open == component.asset) null else component.asset }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(component.name, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                            Text(component.license, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        if (component.asset != null) {
                            Spacer(Modifier.width(8.dp))
                            Chevron()
                        }
                    }
                    AnimatedVisibility(open != null && open == component.asset) {
                        val text = remember(component.asset) {
                            runCatching { context.assets.open(component.asset!!).bufferedReader().readText() }.getOrDefault("")
                        }
                        Text(
                            text,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono),
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).background(colors.surfaceContainerHigh).padding(12.dp),
                        )
                    }
                }
            }
        }
    }
}
