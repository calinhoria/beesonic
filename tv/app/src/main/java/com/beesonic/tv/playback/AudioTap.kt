package com.beesonic.tv.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The sound one player makes, for the visualizer: the last second of it as stereo floats. ExoPlayer hands each buffer
 * over on its audio thread, which must never wait or make garbage here, so the ring is allocated once and one lock is
 * taken per buffer.
 *
 * Buffers come here when they are written to the audio output, a little before they are heard; [latest] reads [delayMs]
 * back from the newest frame, so the picture moves with the sound.
 */
class AudioTap : TeeAudioProcessor.AudioBufferSink {
    private val ring = FloatArray(CAPACITY * 2)
    /** Frames written since the start; the ring holds the last [CAPACITY] of them. */
    private var written = 0L
    private var rate = 44100
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private val lock = Any()

    /** Frames a second of the stream playing. */
    val sampleRate: Int get() = synchronized(lock) { rate }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        synchronized(lock) {
            rate = sampleRateHz.coerceAtLeast(1)
            channels = channelCount.coerceAtLeast(1)
            this.encoding = encoding
            // A new stream: what is in the ring is from the old one.
            written = 0
        }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val data = buffer.duplicate().order(ByteOrder.nativeOrder())
        synchronized(lock) {
            val bytes = when (encoding) {
                C.ENCODING_PCM_16BIT -> 2
                C.ENCODING_PCM_FLOAT -> 4
                else -> return // 24/32-bit and the rest are not used for music here
            }
            val frames = data.remaining() / (bytes * channels)
            for (f in 0 until frames) {
                val at = ((written % CAPACITY) * 2).toInt()
                val start = data.position()
                val left = sample(data, start, bytes)
                val right = if (channels > 1) sample(data, start + bytes, bytes) else left
                ring[at] = left
                ring[at + 1] = right
                data.position(start + bytes * channels)
                written++
            }
        }
    }

    private fun sample(data: ByteBuffer, at: Int, bytes: Int): Float =
        if (bytes == 2) data.getShort(at) / 32768f else data.getFloat(at).coerceIn(-1f, 1f)

    /**
     * Copies into [out] (LRLR) up to [frames] frames that end [delayMs] before the newest one, and returns how many it
     * copied: 0 when there is nothing yet.
     */
    fun latest(out: FloatArray, frames: Int, delayMs: Int): Int = synchronized(lock) {
        val end = written - delayMs.toLong() * rate / 1000
        val count = minOf(frames.toLong(), end, CAPACITY.toLong() - (written - end), (out.size / 2).toLong()).toInt()
        if (count <= 0) return 0
        // In one piece, or two where it wraps round the ring: the audio thread waits on this lock.
        val from = ((end - count) % CAPACITY).toInt()
        val first = minOf(count, CAPACITY - from)
        ring.copyInto(out, 0, from * 2, (from + first) * 2)
        ring.copyInto(out, first * 2, 0, (count - first) * 2)
        count
    }

    /** Forgets the sound, as when the player stops. */
    fun clear() = synchronized(lock) { written = 0 }

    companion object {
        /** About a second at 48 kHz. */
        const val CAPACITY = 48_000
    }
}
