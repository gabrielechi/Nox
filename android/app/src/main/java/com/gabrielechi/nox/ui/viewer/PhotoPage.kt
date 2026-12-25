package com.gabrielechi.nox.ui.viewer

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import com.gabrielechi.nox.core.chat.ChatMedia
import com.gabrielechi.nox.core.chat.ChatMediaItem
import com.gabrielechi.nox.core.chat.ChatMediaStore
import com.gabrielechi.nox.core.chat.ViewerZoom
import com.gabrielechi.nox.platform.AndroidThumbnails
import com.gabrielechi.nox.platform.PhotoDecoder
import com.gabrielechi.nox.ui.theme.NoxMotion
import com.gabrielechi.nox.ui.tr
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface Photo {
    data object Opening : Photo
    class Shown(val image: ImageBitmap) : Photo
    data object Gone : Photo
    data object Unreadable : Photo
}

private suspend fun openPhoto(store: ChatMediaStore, item: ChatMediaItem): Photo = withContext(Dispatchers.IO) {
    try {
        if (item.file.size > PhotoDecoder.MAXIMUM_BYTES) return@withContext Photo.Unreadable
        val bytes = store.read(item.file)
        try {
            Photo.Shown(PhotoDecoder.decode(bytes).asImageBitmap())
        } finally {
            bytes.fill(0)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: FileNotFoundException) {
        Photo.Gone
    } catch (_: Exception) {
        Photo.Unreadable
    } catch (_: OutOfMemoryError) {
        Photo.Unreadable
    }
}

/** One photo: decrypted and decoded in memory, its small preview meanwhile. */
@Composable
internal fun PhotoPage(store: ChatMediaStore, item: ChatMediaItem, current: Boolean, onTap: () -> Unit, onZoomed: (Boolean) -> Unit) {
    val photo by produceState<Photo>(Photo.Opening, item) { value = openPhoto(store, item) }
    val preview = rememberPreview(item)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val zoom = remember { PhotoZoom() }
    val tap by rememberUpdatedState(onTap)
    val zoomed by rememberUpdatedState(onZoomed)
    var view by remember { mutableStateOf(IntSize.Zero) }

    // The next photo starts whole, and so does this one when it comes back.
    LaunchedEffect(current) { if (!current) zoom.change { zoomTo(1f) } }
    LaunchedEffect(current, zoom.isZoomed) { if (current) zoomed(zoom.isZoomed) }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { view = it }
            .pointerInput(Unit) { zoomAndMove(zoom) }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { point ->
                        val from = fromCentre(point)
                        val wanted = if (zoom.isZoomed) 1f else ViewerZoom.DOUBLE_TAP
                        scope.launch { animate(zoom.zoom, wanted, animationSpec = NoxMotion.smooth()) { value, _ -> zoom.change { zoomTo(value, from.x, from.y) } } }
                    },
                    onTap = { tap() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val shown = (photo as? Photo.Shown)?.image
        val image = shown ?: preview.takeIf { photo == Photo.Opening }
        if (image != null && view != IntSize.Zero) {
            // The preview takes the place of a photo that has more pixels than the screen, as nearly all do.
            val size = if (shown != null) fitted(shown, view, density) else fitted(image, view, null)
            LaunchedEffect(size, view) { zoom.change { setSizes(view.width.toFloat(), view.height.toFloat(), size.width.toFloat(), size.height.toFloat()) } }
            Image(
                image,
                contentDescription = item.file.fileName,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .requiredSize(with(density) { size.toSize().toDpSize() })
                    .graphicsLayer {
                        scaleX = zoom.zoom
                        scaleY = zoom.zoom
                        translationX = zoom.x
                        translationY = zoom.y
                    },
            )
        }
        when (photo) {
            Photo.Opening -> if (preview == null) OpeningMessage()
            Photo.Gone -> ViewerMessage(tr("ChatFileNoLongerOnDevice"), item)
            Photo.Unreadable -> ViewerMessage(tr("MediaCannotShow"), item)
            is Photo.Shown -> Unit
        }
    }
}

/** The small preview that came with the message; it is of its first file. */
@Composable
internal fun rememberPreview(item: ChatMediaItem): ImageBitmap? = remember(item) {
    item.message.attachment?.thumbnail?.takeIf { ChatMedia.filesOf(item.message).firstOrNull() == item.file }
        ?.let(AndroidThumbnails::decode)?.asImageBitmap()
}

/** The whole photo in [view]; a small one is not enlarged past one pixel for each dp (without [density] it is). */
internal fun fitted(image: ImageBitmap, view: IntSize, density: Density?): IntSize {
    val fit = minOf(view.width.toFloat() / image.width, view.height.toFloat() / image.height, density?.density ?: Float.MAX_VALUE)
    return IntSize(maxOf(1, (image.width * fit).toInt()), maxOf(1, (image.height * fit).toInt()))
}

/** [ViewerZoom], drawn again at every change. */
@Stable
private class PhotoZoom {
    private val place = ViewerZoom()
    var zoom by mutableStateOf(1f)
        private set
    var x by mutableStateOf(0f)
        private set
    var y by mutableStateOf(0f)
        private set
    val isZoomed: Boolean get() = zoom > 1.001f

    fun change(action: ViewerZoom.() -> Unit) {
        place.action()
        zoom = place.zoom
        x = place.x
        y = place.y
    }
}

private fun PointerInputScope.fromCentre(point: Offset) = Offset(point.x - size.width / 2f, point.y - size.height / 2f)

/**
 * Two fingers zoom and move, one moves a photo already zoomed; everything else is left to the pages (swipe to the next)
 * and to the taps.
 */
private suspend fun PointerInputScope.zoomAndMove(zoom: PhotoZoom) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false)
    var moved = Offset.Zero
    var taken = false
    do {
        val event = awaitPointerEvent()
        val fingers = event.changes.count { it.pressed }
        if (fingers > 1 || zoom.isZoomed) {
            val pan = event.calculatePan()
            moved += pan
            if (fingers > 1 || moved.getDistance() > viewConfiguration.touchSlop) taken = true
            if (taken) {
                val by = event.calculateZoom()
                val centroid = event.calculateCentroid(useCurrent = true)
                zoom.change {
                    moveBy(pan.x, pan.y)
                    if (by != 1f && centroid != Offset.Unspecified) fromCentre(centroid).let { zoomTo(this.zoom * by, it.x, it.y) }
                }
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        }
    } while (event.changes.any { it.pressed })
}
