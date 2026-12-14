package com.beesonic.tv

import androidx.media3.common.C
import com.beesonic.tv.playback.AudioTap
import com.beesonic.tv.viz.PresetBag
import com.beesonic.tv.viz.VizConfig
import com.beesonic.tv.viz.VizQuality
import com.beesonic.tv.viz.renderSize
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualizerTest {
    private fun shorts(vararg v: Int): ByteBuffer =
        ByteBuffer.allocate(v.size * 2).order(ByteOrder.nativeOrder()).apply { v.forEach { putShort(it.toShort()) }; flip() }

    private fun floats(vararg v: Float): ByteBuffer =
        ByteBuffer.allocate(v.size * 4).order(ByteOrder.nativeOrder()).apply { v.forEach { putFloat(it) }; flip() }

    @Test
    fun stereoSixteenBit() {
        val tap = AudioTap()
        tap.flush(1000, 2, C.ENCODING_PCM_16BIT)
        val buffer = shorts(16384, -16384, 32767, 0)
        tap.handleBuffer(buffer)
        // The player's buffer is only read.
        assertEquals(0, buffer.position())
        val out = FloatArray(8)
        assertEquals(2, tap.latest(out, 4, 0))
        assertEquals(listOf(0.5f, -0.5f, 32767 / 32768f, 0f), out.take(4))
    }

    @Test
    fun monoFloatIsDuplicatedAndClamped() {
        val tap = AudioTap()
        tap.flush(1000, 1, C.ENCODING_PCM_FLOAT)
        tap.handleBuffer(floats(0.25f, 2f))
        val out = FloatArray(4)
        assertEquals(2, tap.latest(out, 2, 0))
        assertEquals(listOf(0.25f, 0.25f, 1f, 1f), out.toList())
    }

    @Test
    fun delayWrapAndSilence() {
        val tap = AudioTap()
        val out = FloatArray(8)
        assertEquals(0, tap.latest(out, 4, 0))
        tap.flush(1000, 1, C.ENCODING_PCM_16BIT)
        // More than the ring holds, so it wraps: frame i is i (mod 30000) / 32768.
        val n = AudioTap.CAPACITY + 10
        tap.handleBuffer(shorts(*IntArray(n) { it % 30000 }))
        // 3 ms back at 1 kHz: frames n-7 to n-4.
        assertEquals(4, tap.latest(out, 4, 3))
        assertEquals(((n - 4) % 30000) / 32768f, out[6])
        assertEquals(((n - 7) % 30000) / 32768f, out[0])
        // Nothing older than the ring, and nothing before the delay has passed.
        assertEquals(0, tap.latest(out, 4, n))
        tap.clear()
        assertEquals(0, tap.latest(out, 4, 0))
    }

    @Test
    fun presetsEachOnceBeforeAnyAgain() {
        val bag = PresetBag(10, Random(7))
        var last = -1
        repeat(5) {
            val round = List(10) { bag.next() }
            assertEquals((0 until 10).toSet(), round.toSet())
            assertTrue(round.first() != last)
            last = round.last()
        }
        val a = bag.next()
        val b = bag.next()
        assertEquals(a, bag.previous())
        assertEquals(b, bag.next())
    }

    @Test
    fun packs() {
        assertEquals(com.beesonic.tv.viz.PresetPack.FULL, com.beesonic.tv.viz.PresetPack.of("full"))
        assertEquals(com.beesonic.tv.viz.PresetPack.CLASSIC, com.beesonic.tv.viz.PresetPack.of(null))
        assertEquals(com.beesonic.tv.viz.PresetPack.CLASSIC, com.beesonic.tv.viz.PresetPack.of("other"))
    }

    @Test
    fun qualityScalesThePicture() {
        assertEquals(640 to 360, renderSize(1920, 1080, VizQuality.LOW.side(VizConfig.LONG_SIDE)))
        assertEquals(960 to 540, renderSize(1920, 1080, VizQuality.NORMAL.side(VizConfig.LONG_SIDE)))
        assertEquals(1920 to 1080, renderSize(1920, 1080, VizQuality.FULL.side(VizConfig.LONG_SIDE)))
        // Never more than the view.
        assertEquals(800 to 450, renderSize(800, 450, VizQuality.FULL.side(VizConfig.LONG_SIDE)))
        assertEquals(VizQuality.NORMAL, VizQuality.of("nonsense"))
    }

    @Test
    fun renderSizeKeepsTheShape() {
        assertEquals(960 to 540, renderSize(1920, 1080))
        assertEquals(800 to 600, renderSize(800, 600))
        assertEquals(960 to 720, renderSize(1280, 960))
        assertEquals(0 to 0, renderSize(0, 100))
    }
}

class QrTest {
    @Test
    fun settingsAddressFitsASmallCode() {
        val modules = com.beesonic.tv.ui.qrModules("http://192.168.1.128:8585")
        // Version 2 (25 modules) plus the border: big modules, easy to read from the sofa.
        assertTrue(modules.size <= 29)
        assertEquals(modules.size, modules[0].size)
        // The finder pattern's corner, inside the 2-module border.
        assertTrue(modules[2][2] && !modules[0][0])
    }
}
