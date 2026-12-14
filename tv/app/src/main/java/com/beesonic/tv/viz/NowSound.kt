package com.beesonic.tv.viz

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The sound as the "Now playing" presets draw it, as a small picture their shaders read (sampler_fc_songsound),
 * [SOUND_W] texels across and [SOUND_H] rows of RGBA:
 *   row 0   columns 0 until [BANDS]: red = the band's level, green = its peak cap
 *   row 1   red = the wave, 128 is silence
 *   row 2   column 0: red = left needle, green = right needle, blue = the bass
 */
const val SOUND = "songsound"
const val SOUND_W = 256
const val SOUND_H = 4
const val BANDS = 48
/** The stretch of sound one picture is made from: enough to tell the low bands apart. */
const val SOUND_FRAMES = 2048

private const val LOW_HZ = 50.0
private const val HIGH_HZ = 14000.0

/** The first FFT bin of band [i] of [BANDS], spaced evenly by octave at [rate]. */
fun bandStart(i: Int, rate: Int): Int =
    (LOW_HZ * (HIGH_HZ / LOW_HZ).pow(i.toDouble() / BANDS) * SOUND_FRAMES / rate).roundToInt().coerceIn(1, SOUND_FRAMES / 2 - 1)

/** Levels, peaks, wave and needles, eased from one frame to the next. Not thread safe: the GL thread's. */
class NowSound {
    val bytes = ByteArray(SOUND_W * SOUND_H * 4)
    private val re = FloatArray(SOUND_FRAMES)
    private val im = FloatArray(SOUND_FRAMES)
    private val hann = FloatArray(SOUND_FRAMES) { (0.5 - 0.5 * cos(2 * PI * it / (SOUND_FRAMES - 1))).toFloat() }
    private val twiddleRe = FloatArray(SOUND_FRAMES / 2) { cos(2 * PI * it / SOUND_FRAMES).toFloat() }
    private val twiddleIm = FloatArray(SOUND_FRAMES / 2) { -sin(2 * PI * it / SOUND_FRAMES).toFloat() }
    private val level = FloatArray(BANDS)
    private val peak = FloatArray(BANDS)
    private val held = FloatArray(BANDS)
    private val raw = FloatArray(BANDS)
    private var left = 0f
    private var right = 0f
    /** The loudest of late, in dB: levels are read against it, so quiet and loud songs both move. */
    private var reference = FLOOR
    private var waveTop = 0.1f
    private var at = 0L

    /** Takes [frames] stereo frames of [window] (LRLR, the newest last) at [rate]; fewer than a window is silence. */
    fun update(window: FloatArray, frames: Int, rate: Int, nowMs: Long) {
        val seconds = if (at == 0L) 0.033f else ((nowMs - at) / 1000f).coerceIn(0f, 0.25f)
        at = nowMs
        val heard = frames >= SOUND_FRAMES
        var sumLeft = 0f
        var sumRight = 0f
        for (i in 0 until SOUND_FRAMES) {
            val l = if (heard) window[2 * i] else 0f
            val r = if (heard) window[2 * i + 1] else 0f
            sumLeft += l * l
            sumRight += r * r
            re[i] = (l + r) * 0.5f * hann[i]
            im[i] = 0f
        }
        fft()
        var loudest = FLOOR
        for (b in 0 until BANDS) {
            val from = bandStart(b, rate)
            val until = max(from + 1, bandStart(b + 1, rate))
            var top = 0f
            val centre = (LOW_HZ * (HIGH_HZ / LOW_HZ).pow((b + 0.5) / BANDS) * SOUND_FRAMES / rate).toFloat()
            val width = centre * ((HIGH_HZ / LOW_HZ).pow(1.0 / BANDS).toFloat() - 1)
            if (width < 1.5f) {
                val k = centre.toInt().coerceIn(1, SOUND_FRAMES / 2 - 2)
                val t = centre - k
                top = power(k) * (1 - t) + power(k + 1) * t
            } else for (k in from until until) top = max(top, power(k))
            // A full-scale tone reads 0 dB; the highs, which carry less, are lifted 3 dB an octave.
            val octaves = max(0.0, kotlin.math.ln(from * rate / SOUND_FRAMES / 200.0) / kotlin.math.ln(2.0))
            raw[b] = (10 * log10(top / (SOUND_FRAMES / 4f).pow(2) + 1e-12f) + 3 * octaves).toFloat()
            loudest = max(loudest, raw[b])
        }
        reference = max(loudest, reference - seconds * 3).coerceAtLeast(FLOOR)
        var bass = 0f
        for (b in 0 until BANDS) {
            val now = if (heard) ((raw[b] - reference + RANGE) / RANGE).coerceIn(0f, 1f) else 0f
            level[b] = max(now, level[b] - seconds * 2.2f)
            if (level[b] >= peak[b]) {
                peak[b] = level[b]
                held[b] = 0.5f
            } else {
                held[b] -= seconds
                if (held[b] <= 0f) peak[b] = max(level[b], peak[b] - seconds * 0.8f)
            }
            put(b, 0, 0, level[b])
            put(b, 0, 1, peak[b])
            if (b < BASS_BANDS) bass += level[b] / BASS_BANDS
        }
        val ease = 1 - exp(-seconds / 0.12f)
        left += (needle(sumLeft) - left) * ease
        right += (needle(sumRight) - right) * ease
        put(0, 2, 0, left)
        put(0, 2, 1, right)
        put(0, 2, 2, bass)
        wave(window, heard, seconds)
        for (i in 3 until bytes.size step 4) bytes[i] = -1
    }

    private fun power(k: Int) = re[k] * re[k] + im[k] * im[k]

    private fun needle(sum: Float): Float {
        val db = 10 * log10(sum / SOUND_FRAMES + 1e-12f)
        return ((db + 36) / 36).coerceIn(0f, 1f)
    }

    /** The wave from a rising crossing of zero, so that a steady tone stands still. */
    private fun wave(window: FloatArray, heard: Boolean, seconds: Float) {
        fun mono(i: Int) = if (heard) (window[2 * i] + window[2 * i + 1]) * 0.5f else 0f
        val span = SOUND_W * WAVE_STEP
        val last = SOUND_FRAMES - span - SMOOTH
        var start = last
        for (i in last downTo last - 512) if (mono(i - 1) <= 0f && mono(i) > 0f) { start = i; break }
        var top = 0f
        for (x in 0 until SOUND_W) top = max(top, abs(mono(start + x * WAVE_STEP)))
        waveTop = max(top, waveTop - seconds * 0.4f).coerceAtLeast(0.1f)
        for (x in 0 until SOUND_W) {
            var s = 0f
            for (k in -SMOOTH until SMOOTH) s += mono((start + x * WAVE_STEP + k).coerceAtLeast(0))
            put(x, 1, 0, 0.5f + 0.5f * (s / (2 * SMOOTH) / waveTop).coerceIn(-1f, 1f))
        }
    }

    private fun put(x: Int, y: Int, channel: Int, value: Float) {
        bytes[(y * SOUND_W + x) * 4 + channel] = (value.coerceIn(0f, 1f) * 255 + 0.5f).toInt().toByte()
    }

    /** What the picture holds, as 0..1. */
    fun value(x: Int, y: Int, channel: Int): Float = (bytes[(y * SOUND_W + x) * 4 + channel].toInt() and 0xff) / 255f

    /** In place, radix 2. */
    private fun fft() {
        val n = SOUND_FRAMES
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            for (from in 0 until n step size) for (k in 0 until half) {
                val wr = twiddleRe[k * step]
                val wi = twiddleIm[k * step]
                val a = from + k
                val b = a + half
                val xr = re[b] * wr - im[b] * wi
                val xi = re[b] * wi + im[b] * wr
                re[b] = re[a] - xr
                im[b] = im[a] - xi
                re[a] += xr
                im[a] += xi
            }
            size *= 2
        }
    }

    private companion object {
        const val FLOOR = -30f
        /** From the loudest of late down to nothing, in dB. */
        const val RANGE = 42f
        /** The bands under about 150 Hz. */
        const val BASS_BANDS = 11
        const val WAVE_STEP = 4
        /** Samples either side of a wave point that go into it. */
        const val SMOOTH = 8
    }
}
