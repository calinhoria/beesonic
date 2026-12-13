package com.beesonic.tv.playback

import android.content.Context
import android.util.Log
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.beesonic.tv.youtube.Youtube
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The picture of the song that plays: a player of its own, for the video-only stream, that follows the audio. The audio
 * player never knows about it, so turning the video on or off does not touch the sound, and a library MP3 keeps playing
 * from the server while its picture comes from YouTube. It only exists while it is on. Taken from tv-dlna.
 */
class Video(context: Context, private val heard: () -> ExoPlayer) {
    /** The player the sound comes from; a crossfade changes which one it is. */
    private val sound get() = heard()

    /** The video has buffered, so its surface can be there. */
    var ready by mutableStateOf(false)
        private set
    /** The picture is moving: from here on the cover can make way for it. Not for a still frame before that. */
    var moving by mutableStateOf(false)
        private set
    private var firstFrame = false
    /** The song has no video to show: only a still cover, or none could be read. */
    var unavailable by mutableStateOf(false)
        private set
    var ratio by mutableFloatStateOf(16f / 9f)
        private set

    private var dropped = 0
    @Volatile private var aligning = false
    private var generation = 0

    private val player = ExoPlayer.Builder(context)
        .setLoadControl(
            DefaultLoadControl.Builder().setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, DefaultLoadControl.DEFAULT_MAX_BUFFER_MS, START_BUFFER_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            ).build()
        )
        .build()
        .apply {
            addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                    // Android's own software decoders are named OMX.google or c2.android.
                    Log.i(TAG, "video: decoder $decoderName, hardware=${!decoderName.startsWith("OMX.google") && !decoderName.startsWith("c2.android")}")
                }
                override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                    Log.i(TAG, "video: format ${format.sampleMimeType} ${format.width}x${format.height} ${format.frameRate} fps ${format.bitrate / 1000} kbps")
                }
                override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                    dropped += droppedFrames
                }
            })
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    firstFrame = true
                    if (isPlaying) moving = true
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying && firstFrame) moving = true
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) ready = true
                }
                override fun onVideoSizeChanged(size: VideoSize) {
                    if (size.width > 0 && size.height > 0) ratio = size.width * size.pixelWidthHeightRatio / size.height
                }
                override fun onPlayerError(error: PlaybackException) {
                    Log.w(TAG, "video: ${error.errorCodeName}")
                    moving = false
                    ready = false
                    unavailable = true
                }
            })
        }

    /** Shows the video of a song. The sound comes first: this waits until it is playing. */
    suspend fun load(id: String?) {
        val asked = System.currentTimeMillis()
        generation++
        // The new song's cover fades in over the old picture, which goes on until it is covered.
        aligning = true
        val hadPicture = moving
        moving = false
        unavailable = false
        if (hadPicture) delay(COVER_FADE_MS.toLong())
        ready = false
        firstFrame = false
        player.stop()
        player.clearMediaItems()
        aligning = false
        if (id == null) {
            unavailable = true
            return
        }
        withTimeoutOrNull(SOUND_FIRST_MS) { while (sound.playbackState != Player.STATE_READY) delay(100) }
        val track = withContext(Dispatchers.IO) { runCatching { Youtube.resolve(id) }.getOrNull() }
        val url = track?.takeUnless { it.staticVideo }?.videoUrl
        if (url == null) {
            Log.i(TAG, "video: none for $id")
            unavailable = true
            return
        }
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        align()
        Log.i(TAG, "video: $id playing ${System.currentTimeMillis() - asked} ms after the song changed")
    }

    /**
     * Starts the picture with the sound. Starting where the sound is now would always be late: by the time the video
     * has buffered, the sound has moved on, and catching up means jumping. So it seeks ahead of the sound, buffers there
     * while paused, and starts when the sound gets there. A start that comes a little late goes ahead anyway, as
     * [follow] closes a small difference without it showing; only a big one is sought again, further ahead. The
     * surface comes just before the start, under the cover, which only goes when the picture moves.
     */
    private suspend fun align() {
        val mine = ++generation
        // Null while the sound is between songs.
        fun soundAt() = sound.currentPosition.takeIf { sound.playbackState == Player.STATE_READY || sound.playbackState == Player.STATE_BUFFERING }
        aligning = true
        // Paused until it is in step: the cover comes back over the still picture.
        moving = false
        try {
            player.playWhenReady = false
            player.setPlaybackSpeed(1f)
            var lead = START_LEAD_MS
            while (true) {
                val target = (soundAt() ?: return) + lead
                val began = System.currentTimeMillis()
                player.seekTo(target)
                val settled = withTimeoutOrNull(BUFFER_TIMEOUT_MS) {
                    while (generation == mine && player.playbackState == Player.STATE_BUFFERING) delay(50)
                }
                if (generation != mine || settled == null || player.playbackState != Player.STATE_READY) return
                val late = (soundAt() ?: return) - target
                if (late > ACCEPT_LATE_MS && lead < MAX_LEAD_MS) {
                    val took = System.currentTimeMillis() - began
                    Log.d(TAG, "video: buffering took $took ms, $late ms past the start, trying again")
                    lead = took + took / 2
                    continue
                }
                while (generation == mine && target - (soundAt() ?: return) > SURFACE_BEFORE_MS) delay(20)
                if (generation != mine) return
                ready = true
                while (generation == mine && target - (soundAt() ?: return) > 0) delay(5)
                if (generation != mine) return
                player.playWhenReady = sound.isPlaying
                return
            }
        } finally {
            if (generation == mine) aligning = false
        }
    }

    /**
     * Keeps the picture with the sound: it pauses and plays with it, a small difference is closed by running a little
     * faster or slower, which cannot be seen, and a big one (a seek, a stall) by starting it again in step.
     */
    suspend fun follow() {
        var lastSeek = 0L
        var lastLog = 0L
        while (true) {
            delay(250)
            if (aligning) continue
            if (unavailable) continue
            val playing = sound.isPlaying
            if (player.playWhenReady != playing) player.playWhenReady = playing
            if (player.playbackState != Player.STATE_READY) continue
            val now = System.currentTimeMillis()
            val drift = player.currentPosition - sound.currentPosition
            if (abs(drift) > JUMP_MS) {
                // The sound has just gone back to the start of a song: most likely the next one, which load() is about
                // to show. If it is the same song, this comes round again in a moment.
                if (drift > 0 && sound.currentPosition < NEW_SONG_MS) continue
                if (now - lastSeek > JUMP_EVERY_MS) {
                    lastSeek = now
                    Log.d(TAG, "video: jump, ${drift} ms from the sound, dropped $dropped")
                    if (playing) align() else player.seekTo(sound.currentPosition)
                }
                continue
            }
            val speed = if (playing && abs(drift) > CLOSE_MS) 1f - (drift / 2000f).coerceIn(-0.05f, 0.05f) else 1f
            if (player.playbackParameters.speed != speed) player.setPlaybackSpeed(speed)
            if (now - lastLog > 8000) {
                lastLog = now
                Log.d(TAG, "video: ${drift} ms from the sound, speed $speed, ${player.videoFormat?.height}p, dropped $dropped")
            }
        }
    }

    fun attach(view: SurfaceView) = player.setVideoSurfaceView(view)
    fun detach(view: SurfaceView) = player.clearVideoSurfaceView(view)
    fun release() = player.release()

    companion object {
        /** How long the cover takes to fade in or out over the picture. */
        const val COVER_FADE_MS = 600
        private const val TAG = "BeeSonicTV"
        private const val SOUND_FIRST_MS = 8000L
        /** More than the audio's 0.5 s: the picture has no hurry, as the cover shows until it is there. */
        private const val START_BUFFER_MS = 2000
        private const val START_LEAD_MS = 4000L
        private const val MAX_LEAD_MS = 15000L
        private const val ACCEPT_LATE_MS = 500L
        private const val NEW_SONG_MS = 3000L
        private const val SURFACE_BEFORE_MS = 300L
        private const val BUFFER_TIMEOUT_MS = 10000L
        private const val JUMP_MS = 600L
        private const val JUMP_EVERY_MS = 3000L
        private const val CLOSE_MS = 60L
    }
}

/**
 * Where the picture shows. A surface of its own, which the display puts together with the window: the frames do not go
 * through the app's drawing, so a busy screen does not make the video choppy. It lies behind the window in a hole, and
 * nothing in the window can draw over that hole, so it only exists once the video has buffered: until then what is
 * under it (the cover) shows. It is made at its full size, as the hardware video layer of this box stays at the size
 * it first had. It keeps its shape: it fills the room when the shapes are close, as on the cover, and otherwise fits
 * inside it, so that a vertical video is not cut.
 */
@Composable
fun VideoSurface(video: Video, modifier: Modifier = Modifier) {
    if (!video.ready) return
    // Black bars where the picture's shape leaves room, not the cover behind it.
    BoxWithConstraints(modifier = modifier.clipToBounds().background(Color.Black), contentAlignment = Alignment.Center) {
        val room = maxWidth / maxHeight
        val ratio = video.ratio
        val fill = abs(ratio - room) / room < 0.15f
        val (w, h) = if ((ratio > room) == fill) (maxHeight * ratio) to maxHeight else maxWidth to (maxWidth / ratio)
        key(video) {
            val view = remember { arrayOfNulls<SurfaceView>(1) }
            AndroidView(
                factory = { context -> SurfaceView(context).also { view[0] = it; video.attach(it) } },
                modifier = Modifier.requiredSize(w, h)
            )
            DisposableEffect(Unit) { onDispose { view[0]?.let(video::detach) } }
        }
    }
}
