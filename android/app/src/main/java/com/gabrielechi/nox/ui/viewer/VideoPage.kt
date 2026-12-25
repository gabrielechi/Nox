package com.gabrielechi.nox.ui.viewer

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.gabrielechi.nox.core.chat.ChatMediaItem
import com.gabrielechi.nox.core.chat.ChatMediaStore
import com.gabrielechi.nox.platform.VideoPlayback
import com.gabrielechi.nox.ui.components.IconCircleButton
import com.gabrielechi.nox.ui.icons.NoxIcons
import com.gabrielechi.nox.ui.theme.NoxTheme
import com.gabrielechi.nox.ui.tr
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * One video. The player exists only while the page is the current one; [start] plays it as soon as it is ready, as for
 * the video tapped in the conversation.
 */
@Composable
internal fun VideoPage(store: ChatMediaStore, item: ChatMediaItem, current: Boolean, start: Boolean, bars: Boolean, onBars: (Boolean) -> Unit) {
    val preview = rememberPreview(item)
    if (!current) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (preview != null) Image(preview, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
        return
    }
    val context = LocalContext.current
    val view = LocalView.current
    val playback = remember(item) { VideoPlayback(context.applicationContext) }
    DisposableEffect(playback) { onDispose { playback.release() } }
    LaunchedEffect(playback) { playback.open(store, item.file, start) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { playback.pause() }
    LaunchedEffect(playback.playing) {
        while (playback.playing) {
            playback.update()
            delay(200)
        }
    }
    DisposableEffect(playback.playing) {
        view.keepScreenOn = playback.playing
        onDispose { view.keepScreenOn = false }
    }
    // While it plays the bars go away by themselves, unless the user needs more time to reach them.
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(3_000, containsIcons = true, containsText = true, containsControls = true) ?: 3_000
    val currentBars by rememberUpdatedState(bars)
    val currentOnBars by rememberUpdatedState(onBars)
    var touched by remember { mutableStateOf(0) }
    LaunchedEffect(playback.playing, bars, touched) {
        if (playback.playing && bars && timeout < Long.MAX_VALUE) {
            delay(timeout)
            currentOnBars(false)
        }
    }

    // At the end, or paused by a call or by leaving the app, they come back.
    var played by remember { mutableStateOf(false) }
    LaunchedEffect(playback.playing) {
        if (!playback.playing && played) currentOnBars(true)
        played = playback.playing
    }

    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { currentOnBars(!currentBars) } }, contentAlignment = Alignment.Center) {
        when (playback.state) {
            VideoPlayback.State.Gone -> ViewerMessage(tr("ChatFileNoLongerOnDevice"), item)
            VideoPlayback.State.Failed -> ViewerMessage(tr("MediaCannotShow"), item)
            else -> {
                if (preview != null) Image(preview, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                if (playback.ratio > 0f) VideoSurface(playback, Modifier.aspectRatio(playback.ratio))
                if (playback.state == VideoPlayback.State.Opening) {
                    if (preview == null) OpeningMessage()
                } else {
                    AnimatedVisibility(bars || !playback.playing, enter = fadeIn(), exit = fadeOut()) {
                        PlayButton(playback.playing) {
                            playback.toggle()
                            touched++
                        }
                    }
                }
            }
        }
        if (playback.state == VideoPlayback.State.Ready) {
            AnimatedVisibility(bars, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
                VideoControls(playback) { touched++ }
            }
        }
    }
}

@Composable
private fun VideoSurface(playback: VideoPlayback, modifier: Modifier) = AndroidView(
    factory = { context ->
        TextureView(context).apply {
            isOpaque = false // the preview shows through until the first frame
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                private var surface: Surface? = null

                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    surface = Surface(texture).also(playback::show)
                }

                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    playback.show(null)
                    surface?.release()
                    return true
                }

                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
            }
        }
    },
    modifier = modifier,
)

@Composable
private fun PlayButton(playing: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (playing) NoxIcons.Pause else NoxIcons.Play,
            contentDescription = tr(if (playing) "MediaPause" else "MediaPlay"),
            tint = Color.White,
            modifier = Modifier.size(28.dp),
        )
    }
}

/** Position, length and sound, at the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VideoControls(playback: VideoPlayback, onTouched: () -> Unit) {
    // Under the finger the position is the one chosen; the video follows on release.
    var chosen by remember { mutableStateOf<Float?>(null) }
    val label = tr("MediaPosition")
    val position = chosen?.toInt() ?: playback.position
    val slider = remember(playback.duration) { SliderState(trackRange = 0f..maxOf(1f, playback.duration.toFloat())) }
    SideEffect { slider.value = position.toFloat() }
    Row(
        Modifier
            .fillMaxWidth()
            .background(ViewerColors.bars)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(videoTime(position), style = MaterialTheme.typography.labelMedium, color = ViewerColors.text)
        Slider(
            state = slider,
            onValueChange = {
                chosen = it
                onTouched()
            },
            onValueChangeFinished = {
                chosen?.let { playback.seek(it.toInt()) }
                chosen = null
            },
            thumb = { Box(Modifier.size(16.dp).clip(CircleShape).background(NoxTheme.colors.mint)) },
            track = {
                SliderDefaults.Track(
                    it,
                    Modifier.height(4.dp),
                    colors = SliderDefaults.colors(activeTrackColor = NoxTheme.colors.mint, inactiveTrackColor = ViewerColors.text.copy(alpha = 0.25f)),
                    drawStopIndicator = null,
                    thumbTrackGapSize = 0.dp,
                )
            },
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = label },
        )
        Text(videoTime(playback.duration), style = MaterialTheme.typography.labelMedium, color = ViewerColors.muted)
        IconCircleButton(
            if (playback.muted) NoxIcons.VolumeOff else NoxIcons.Volume,
            tr(if (playback.muted) "MediaUnmute" else "MediaMute"),
            {
                playback.mute(!playback.muted)
                onTouched()
            },
            tint = ViewerColors.text,
        )
    }
}

/** "0:07", "12:30", "1:02:03". */
internal fun videoTime(milliseconds: Int): String {
    val seconds = milliseconds / 1000
    val hours = seconds / 3600
    return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
