package com.beesonic.tv

import com.beesonic.tv.viz.PULSE_FRAMES
import com.beesonic.tv.viz.PULSE_VALUES
import com.beesonic.tv.viz.Pulse
import com.beesonic.tv.viz.RING_W
import com.beesonic.tv.viz.ringAt
import com.beesonic.tv.viz.smoothRing
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseTest {
    private fun tone(hz: Double, loud: Float = 0.9f) = FloatArray(PULSE_FRAMES * 2) { (loud * sin(2 * PI * hz * (it / 2) / 44100)).toFloat() }
    private val out = FloatArray(PULSE_VALUES)

    private fun Pulse.hear(pcm: FloatArray, ms: Long) = update(pcm, PULSE_FRAMES, ms, out)

    /** Ring [s] (0 the white) at column [u]: 0..255. */
    private fun Pulse.ring(s: Int, u: Int) = image.pixels.get(((s / 4) * RING_W + u) * 4 + s % 4).toInt() and 0xff
    private fun Pulse.tallest(s: Int) = (0 until RING_W).maxOf { ring(s, it) }

    @Test
    fun aLowNoteGrowsTheCircleAndItsRingsOneAfterAnother() {
        val pulse = Pulse(Random(1))
        pulse.hear(FloatArray(PULSE_FRAMES * 2), 0)
        assertTrue(out.all { it == 0f })
        assertEquals(0, pulse.tallest(0))
        // 65 Hz is bin 24, the 17th of the 40 kept: about two fifths of the way from the top to the bottom.
        pulse.hear(tone(65.0), 100)
        assertTrue("pulse ${out[0]}", out[0] > 0.1f)
        assertTrue(pulse.tallest(0) > 40)
        // The green ring runs seven ticks late: nothing yet.
        assertEquals(0, pulse.tallest(7))
        val peak = (0 until RING_W).maxBy { pulse.ring(0, it) }
        assertTrue("peak at $peak", peak in 90..125)
        pulse.hear(tone(65.0), 300)
        pulse.hear(tone(65.0), 500)
        assertTrue(pulse.tallest(7) > 0)
    }

    @Test
    fun highNotesAndAHumMoveNothing() {
        val pulse = Pulse(Random(1))
        pulse.hear(tone(1_000.0), 0)
        assertEquals(0f, out[0], 0.01f)
        pulse.hear(tone(65.0, loud = 0.004f), 100)
        assertEquals(0f, out[0], 0f)
    }

    @Test
    fun wideSmoothingLowersARing() {
        val flat = FloatArray(20) { 100f }
        val got = FloatArray(20)
        smoothRing(flat, 0, got)
        assertEquals(100f, got[10], 0f)
        // Six values over (5+1)(5+2) = 42: two sevenths.
        smoothRing(flat, 5, got)
        assertEquals(100f * 2 / 7, got[10], 0.01f)
    }

    @Test
    fun theCurveRunsFromTheTopPointToTheBottomOne() {
        val r = FloatArray(40) { it.toFloat() }
        assertEquals(0f, ringAt(r, 0f), 1e-3f)
        assertEquals(20f, ringAt(r, 20f), 1e-3f)
        assertEquals(39f, ringAt(r, 39f), 1e-3f)
    }
}
