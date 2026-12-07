package com.beesonic.tv.playback

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How loud the old and the new song are at [progress] 0..1 of a fade. The curves of tv-dlna. */
fun fadeVolumes(curve: String, progress: Float): Pair<Float, Float> {
    val p = progress.coerceIn(0f, 1f)
    val (out, into) = when (curve) {
        "linear" -> (1f - p) to p
        "logarithmic" -> log10(1f + 9f * (1f - p)) to log10(1f + 9f * p)
        "exponential" -> (10f.pow(1f - p) - 1f) / 9f to (10f.pow(p) - 1f) / 9f
        "s_curve" -> (0.5f * (1f - cos(PI * p).toFloat())).let { (1f - it) to it }
        else -> sin(PI / 2 * (1f - p)).toFloat() to sin(PI / 2 * p).toFloat()
    }
    return out.coerceIn(0f, 1f) to into.coerceIn(0f, 1f)
}

/**
 * Two players, so that one song can fade into the next: [current] is the one being heard, the other loads the next song.
 * They swap at each fade. Only [current] holds the audio focus, or the second player would pause the first.
 */
class Crossfade(
    private val scope: CoroutineScope,
    first: ExoPlayer,
    second: ExoPlayer,
    private val gain: () -> Float,
    private val faded: () -> Unit,
) {
    private val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    var current = first
        private set
    private var spare = second
    /** The song loaded ahead, 0 when none. */
    var spareId = 0L
        private set
    private var job: Job? = null
    val fading get() = job != null
    /** When the fade going on will be done, 0 when there is none. */
    var endsAt = 0L
        private set

    init {
        first.setAudioAttributes(attributes, true)
        second.setAudioAttributes(attributes, false)
    }

    fun prepare(id: Long, item: MediaItem) {
        if (fading) return
        spareId = id
        spare.playWhenReady = false
        spare.setMediaItem(item)
        spare.prepare()
    }

    fun readyFor(id: Long) = id != 0L && spareId == id && !fading && spare.playbackState == Player.STATE_READY

    fun dropSpare() {
        if (fading || spareId == 0L) return
        spareId = 0
        spare.stop()
        spare.clearMediaItems()
    }

    /** Swaps the players and fades from the old song into the one loaded ahead. */
    fun start(seconds: Int, curve: String) {
        val old = current
        val new = spare
        current = new
        spare = old
        spareId = 0
        old.setAudioAttributes(attributes, false)
        new.setAudioAttributes(attributes, true)
        new.volume = 0f
        new.play()
        android.util.Log.i("BeeSonicTV", "crossfade: $seconds s, $curve")
        endsAt = System.currentTimeMillis() + seconds * 1000L
        job = scope.launch {
            val began = System.currentTimeMillis()
            while (true) {
                val p = (System.currentTimeMillis() - began) / (seconds * 1000f)
                val (out, into) = fadeVolumes(curve, p)
                old.volume = gain() * out
                new.volume = gain() * into
                if (p >= 1f) break
                delay(30)
            }
            end()
            faded()
        }
    }

    /** Stops a fade where it is: the old song goes, the new one is at full volume. */
    fun cancel() {
        job?.cancel() ?: return
        end()
    }

    private fun end() {
        job = null
        endsAt = 0
        spare.stop()
        spare.clearMediaItems()
        current.volume = gain()
    }

    fun release() {
        job?.cancel()
        current.release()
        spare.release()
    }
}
