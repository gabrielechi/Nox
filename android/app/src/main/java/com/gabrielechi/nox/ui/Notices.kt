package com.gabrielechi.nox.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.dp
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Short messages at the bottom of the screen ("Copied", an error…), shown one at a time. */
@Stable
class Notices(private val scope: CoroutineScope) {
    val host = SnackbarHostState()

    fun show(text: String) {
        scope.launch {
            host.currentSnackbarData?.dismiss()
            host.showSnackbar(text, duration = SnackbarDuration.Short)
        }
    }
}

val LocalNotices = staticCompositionLocalOf<Notices> { error("Notices not provided") }

@Composable
fun NoticeHost(notices: Notices, modifier: Modifier = Modifier) {
    SnackbarHost(notices.host, modifier) { data -> NoticeBar(data) }
}

@Composable
private fun NoticeBar(data: SnackbarData) {
    val colors = NoxTheme.colors
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .shadow(16.dp, shape)
            .clip(shape)
            .background(colors.surfaceContainerHighest)
            .border(1.dp, colors.outline.copy(alpha = 0.6f), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(NoxIcons.Info, contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
    }
}
