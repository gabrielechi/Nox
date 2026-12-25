package com.gabrielechi.nox.platform

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gabrielechi.nox.core.chat.ChatMediaFile
import com.gabrielechi.nox.core.chat.ChatMediaStore
import com.gabrielechi.nox.core.crypto.CryptoFailure
import com.gabrielechi.nox.core.crypto.ZktfReader
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One video of the viewer in the player of Android. A video kept by NOX is decrypted in memory while it plays, piece by
 * piece ([EncryptedSource]); one of the user is read where it is. Used from the main thread.
 */
@Stable
class VideoPlayback(private val context: Context) {
    enum class State { Opening, Ready, Failed, Gone }

    var state by mutableStateOf(State.Opening)
        private set
    var playing by mutableStateOf(false)
        private set
    var muted by mutableStateOf(false)
        private set

    /** Milliseconds; the position is the one of the last [update]. */
    var position by mutableIntStateOf(0)
        private set
    var duration by mutableIntStateOf(0)
        private set

    /** Width over height, 0 until known. */
    var ratio by mutableFloatStateOf(0f)
        private set

    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change -> if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }
        .build()
    private var player: MediaPlayer? = null
    private var source: EncryptedSource? = null
    private var surface: Surface? = null
    private var ended = false

    /** Opens the video, and starts it when [start]. */
    suspend fun open(store: ChatMediaStore, file: ChatMediaFile, start: Boolean) {
        val player = MediaPlayer()
        this.player = player
        player.setAudioAttributes(attributes)
        player.setOnVideoSizeChangedListener { _, width, height -> if (width > 0 && height > 0) ratio = width.toFloat() / height }
        player.setOnErrorListener { _, _, _ ->
            fail(State.Failed)
            true
        }
        player.setOnCompletionListener {
            ended = true
            position = duration
            stopped()
        }
        player.setOnPreparedListener {
            duration = maxOf(0, player.duration)
            state = State.Ready
            surface?.let(player::setSurface)
            // Without playing, the first frame is drawn only by a seek.
            if (start) play() else player.seekTo(0L, MediaPlayer.SEEK_CLOSEST_SYNC)
        }
        try {
            withContext(Dispatchers.IO) {
                if (!store.exists(file)) throw FileNotFoundException(file.fileName)
                val reader = store.reader(file)
                if (reader != null) player.setDataSource(EncryptedSource(reader).also { source = it })
                else player.setDataSource(context, Uri.parse(file.localPath))
            }
            if (this.player === player) player.prepareAsync()
        } catch (e: CancellationException) {
            throw e
        } catch (_: FileNotFoundException) {
            fail(State.Gone)
        } catch (_: Exception) {
            fail(State.Failed)
        }
    }

    fun show(on: Surface?) {
        surface = on
        player?.setSurface(on)
    }

    fun play() {
        val player = player?.takeIf { state == State.Ready } ?: return
        if (!muted) audio.requestAudioFocus(focus)
        if (ended) player.seekTo(0)
        ended = false
        player.start()
        playing = true
    }

    fun pause() {
        if (!playing) return
        player?.pause()
        update()
        stopped()
    }

    fun toggle() = if (playing) pause() else play()

    fun mute(value: Boolean) {
        muted = value
        val volume = if (value) 0f else 1f
        player?.setVolume(volume, volume)
        // Without sound the music of another app can go on.
        if (value) audio.abandonAudioFocusRequest(focus) else if (playing) audio.requestAudioFocus(focus)
    }

    fun seek(to: Int) {
        val player = player?.takeIf { state == State.Ready } ?: return
        position = to.coerceIn(0, duration)
        ended = false
        player.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
    }

    /** Reads the position of the player. */
    fun update() {
        if (state == State.Ready && !ended) position = (player?.currentPosition ?: 0).coerceIn(0, duration)
    }

    fun release() {
        val released = player ?: return
        player = null
        released.release()
        source?.close()
        source = null
        stopped()
    }

    private fun stopped() {
        playing = false
        audio.abandonAudioFocusRequest(focus)
    }

    private fun fail(reason: State) {
        release()
        state = reason
    }

    /** A file of NOX's media folder as the player reads it: any part, decrypted on request. */
    private class EncryptedSource(private val reader: ZktfReader) : MediaDataSource() {
        override fun getSize(): Long = reader.length

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = try {
            if (size == 0) 0 else reader.read(position, buffer, offset, size)
        } catch (e: CryptoFailure) {
            throw IOException(e)
        }

        override fun close() = reader.close()
    }
}
