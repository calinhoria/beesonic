/*
 * The spectrum ring, the size pulse and the shake of js.nation (https://github.com/caseif/js.nation), ported to Kotlin
 * with its constants.
 *
 * Copyright (C) 2017-2019 Max Roncace <mproncace@gmail.com>
 * Copyright (C) 2017-2019 Nathan Cook <nathan@incept.gg>
 *
 * js.nation is under the GNU Lesser General Public License, version 2.1; this port is used under section 3 of it, as
 * part of BeeSonic under the GPL version 3.
 */
package com.beesonic.tv.viz

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** The preset whose circle [Pulse] drives. */
const val SUNSET_PRESET = "BeeSonic - Bee Nation"

/** The picture of the rings: [RING_W] angles from the top to the bottom, two rows of four rings in RGBA. */
const val SPECTRUM = "songspectrum"
const val RING_W = 256
const val RING_H = 2

/** A ring's byte of 255 is this far past the disc, in screen heights. */
const val RING_REACH = 0.35f

/** How many values [Pulse] hands the preset: the size pulse, then the shake across and down, in screen heights. */
const val PULSE_VALUES = 3

/** The frames of sound [Pulse] reads at once: the analyser's FFT size. */
const val PULSE_FRAMES = 16384

/** The analyser keeps one frame in this many (they are averaged): the bins wanted are all below 130 Hz. */
private const val SKIP = 8
private const val SHORT = PULSE_FRAMES / SKIP

private const val START_BIN = 8
private const val KEEP_BINS = 40
private const val MIN_DB = -40f
private const val MAX_DB = -30f
private const val SMOOTHING = 0.1f

/** js.nation steps once for every 1024 frames of sound. */
private const val TICK_MS = 1024f * 1000f / 44100f

private const val HEIGHT_SCALE = 0.4f
private val EXPONENTS = floatArrayOf(1f, 1.12f, 1.14f, 1.30f, 1.33f, 1.36f, 1.50f, 1.52f)
private val MARGINS = intArrayOf(0, 2, 2, 3, 3, 3, 5, 5)
private val DELAYS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7)

private const val SHAKE_STEP = (PI / 3).toFloat()
private const val SHAKE_PIXELS = 8f
private const val SHAKE_WAVE = (PI / 8).toFloat()

/** The smoothing each ring gets: an average that weighs less the wider it is, so outer rings sit low until it is loud. */
fun smoothRing(points: FloatArray, margin: Int, out: FloatArray) {
    if (margin == 0) {
        points.copyInto(out)
        return
    }
    for (i in points.indices) {
        var sum = 0f
        var denom = 0
        for (j in 0..margin) {
            if (i - j < 0 || i + j > points.lastIndex) break
            sum += points[i - j] + points[i + j]
            denom += (margin - j + 1) * 2
        }
        out[i] = sum / denom
    }
}

/** One place on a ring's curve: a mix of the points [i]-1, [i] and [i]+1. */
class Curve(private val i: Int, private val before: Float, private val here: Float, private val after: Float) {
    fun of(r: FloatArray) = before * r[i - 1] + here * r[i] + after * r[i + 1]
}

/**
 * Where [t] points from the top falls on the curve js.nation draws through a ring of [n] points (one value a point, from
 * the top to the bottom): quadratic pieces through the midpoints.
 */
fun curve(n: Int, t: Float): Curve {
    val i = (t + 0.5f).toInt().coerceIn(1, n - 2)
    // The first piece starts at the top point, the last ends at the bottom one.
    val first = i == 1
    val last = i == n - 2
    val t0 = if (first) 0f else i - 0.5f
    val t2 = if (last) n - 1f else i + 0.5f
    val a = t0 - 2 * i + t2
    val b = 2 * (i - t0)
    val c = t0 - t
    val p = (if (kotlin.math.abs(a) < 1e-5f) -c / b else (-b + sqrt((b * b - 4 * a * c).coerceAtLeast(0f))) / (2 * a)).coerceIn(0f, 1f)
    // The piece's three weights, then its ends written out in the ring's own points.
    val w0 = (1 - p) * (1 - p)
    val w1 = 2 * p * (1 - p)
    val w2 = p * p
    val before = w0 * if (first) 1f else 0.5f
    val after = w2 * if (last) 1f else 0.5f
    return Curve(i, before, w1 + (if (first) 0f else w0 / 2) + (if (last) 0f else w2 / 2), after)
}

/** [curve] read on the ring [r]. */
fun ringAt(r: FloatArray, t: Float) = curve(r.size, t).of(r)

/** js.nation's circle, worked out from the sound: call [update] once a frame. */
class Pulse(private val random: Random = Random.Default) {
    private val window = FloatArray(SHORT) { (0.42 - 0.5 * cos(2 * PI * it / SHORT) + 0.08 * cos(4 * PI * it / SHORT)).toFloat() }
    private val mono = FloatArray(SHORT)
    private val smoothed = FloatArray(KEEP_BINS)
    private val bytes = FloatArray(KEEP_BINS)
    private var last = -1L

    // The spectra of the last moments, for the rings that run late.
    private val times = LongArray(32) { -1L }
    private val kept = Array(32) { FloatArray(KEEP_BINS) }
    private var at = 0

    private val ring = FloatArray(KEEP_BINS)
    // Each bin's Goertzel constants, and how each column of a ring is made from its points: neither ever changes.
    private val cosine = FloatArray(KEEP_BINS) { cos(2 * PI * (START_BIN + it) / SHORT).toFloat() }
    private val sine = FloatArray(KEEP_BINS) { sin(2 * PI * (START_BIN + it) / SHORT).toFloat() }
    private val columns = Array(RING_W) { curve(KEEP_BINS, it * (KEEP_BINS - 1f) / (RING_W - 1)) }

    /** The largest byte in [image]. */
    var tallest = 0
        private set
    private val heights = FloatArray(KEEP_BINS)
    private val pixels = ByteBuffer.allocateDirect(RING_W * RING_H * 4).order(ByteOrder.nativeOrder())

    /** The rings' picture, as of the last [update]. */
    val image = SongImage(SPECTRUM, RING_W, RING_H, pixels)

    private var owed = 0f
    private val waveFrame = FloatArray(2)
    private val waveSpeed = floatArrayOf(1f, 1f)
    private val waveSize = floatArrayOf(1f, 1f)
    private val waveSine = BooleanArray(2)

    /** Takes [count] stereo frames (LRLR) heard at [nowMs]: draws [image] and writes [PULSE_VALUES] values to [out] from [from]. */
    fun update(pcm: FloatArray, count: Int, nowMs: Long, out: FloatArray, from: Int = 0) {
        val frames = minOf(count, PULSE_FRAMES, pcm.size / 2)
        // The newest sound goes at the end of the window.
        val lead = PULSE_FRAMES - frames
        for (i in 0 until SHORT) {
            var sum = 0f
            val first = i * SKIP - lead
            for (f in maxOf(first, 0) until first + SKIP) sum += pcm[2 * f] + pcm[2 * f + 1]
            mono[i] = sum / (2 * SKIP) * window[i]
        }
        val dt = if (last < 0) TICK_MS else (nowMs - last).coerceIn(1L, 500L).toFloat()
        last = nowMs

        val keep = SMOOTHING.pow(dt / TICK_MS)
        for (k in 0 until KEEP_BINS) {
            smoothed[k] = keep * smoothed[k] + (1 - keep) * magnitude(k) / SHORT
            val db = 20 * log10(smoothed[k].coerceAtLeast(1e-9f))
            bytes[k] = (255 * (db - MIN_DB) / (MAX_DB - MIN_DB)).coerceIn(0f, 255f).toInt().toFloat()
        }

        at = (at + 1) % times.size
        times[at] = nowMs
        var total = 0f
        for (k in 0 until KEEP_BINS) {
            kept[at][k] = if (k == 0 || k == KEEP_BINS - 1) bytes[k] else (bytes[k - 1] + bytes[k] + bytes[k + 1]) / 3
            total += kept[at][k]
        }
        val x = total / KEEP_BINS / 256
        val pulse = (5 * (-x.pow(1.2f) + 1.2f * x)).coerceAtLeast(0f).pow(0.8f)

        draw(nowMs)
        owed = (owed + dt / TICK_MS).coerceAtMost(4f)
        var dx = 0f
        var dy = 0f
        while (owed >= 1f) {
            owed -= 1f
            dx = shake(0, pulse)
            dy = shake(1, pulse)
        }
        out[from] = pulse
        out[from + 1] = dx / 1080
        out[from + 2] = dy / 1080
    }

    private fun shake(axis: Int, pulse: Float): Float {
        waveFrame[axis] += SHAKE_STEP * pulse * waveSpeed[axis]
        // A wave going backwards ends too, or that axis keeps the same wave for good.
        if (abs(waveFrame[axis]) > SHAKE_WAVE) {
            waveFrame[axis] = 0f
            waveSize[axis] = 0.9f + 0.7f * random.nextFloat()
            waveSpeed[axis] = (0.9f + 0.7f * random.nextFloat()) * if (random.nextBoolean()) -1 else 1
            waveSine[axis] = random.nextBoolean()
        }
        val wave = if (waveSine[axis]) sin(waveFrame[axis]) else cos(waveFrame[axis])
        return wave * SHAKE_PIXELS * waveSize[axis] * pulse
    }

    private fun draw(nowMs: Long) {
        var most = 0
        for (s in 0 until 8) {
            smoothRing(before(nowMs - (DELAYS[s] * TICK_MS).toLong()), MARGINS[s], ring)
            for (k in 0 until KEEP_BINS) heights[k] = (ring[k] * HEIGHT_SCALE).pow(EXPONENTS[s]) / 1080
            for (u in 0 until RING_W) {
                val byte = (columns[u].of(heights) / RING_REACH * 255 + 0.5f).toInt().coerceIn(0, 255)
                if (byte > most) most = byte
                pixels.put(((s / 4) * RING_W + u) * 4 + s % 4, byte.toByte())
            }
        }
        tallest = most
    }

    /** The spectrum as it was at [ms]: the newest taken by then, else the oldest kept. */
    private fun before(ms: Long): FloatArray {
        var oldest = kept[at]
        for (back in times.indices) {
            val i = (at - back + times.size) % times.size
            if (times[i] < 0) break
            oldest = kept[i]
            // A few ms of slack: frames do not come on the dot.
            if (times[i] <= ms + 8) break
        }
        return oldest
    }

    /** The strength of kept bin [k] in the windowed sound: Goertzel. */
    private fun magnitude(k: Int): Float {
        val c = 2 * cosine[k]
        var one = 0f
        var two = 0f
        for (x in mono) {
            val now = x + c * one - two
            two = one
            one = now
        }
        val re = one - two * cosine[k]
        val im = two * sine[k]
        return sqrt(re * re + im * im)
    }
}
