package com.beesonic.tv

import androidx.media3.common.C
import com.beesonic.tv.playback.AudioTap
import com.beesonic.tv.viz.CYCLE_AUTO
import com.beesonic.tv.viz.CYCLE_OFF
import com.beesonic.tv.viz.Preset
import com.beesonic.tv.viz.PresetBag
import com.beesonic.tv.viz.PresetOrder
import com.beesonic.tv.viz.PresetPicker
import com.beesonic.tv.viz.Presets
import com.beesonic.tv.viz.VizQuality
import com.beesonic.tv.viz.frameGapNs
import com.beesonic.tv.viz.VizPlan
import com.beesonic.tv.viz.VizPack
import com.beesonic.tv.viz.renderSize
import com.beesonic.tv.viz.secondsFor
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
    }

    @Test
    fun picksByTheOrder() {
        val all = listOf("a", "b", "c", "d").map { Preset("file-$it", it) }
        val inOrder = PresetPicker(all, VizPlan(PresetOrder.SEQUENCE))
        assertEquals(listOf("a", "b", "c", "d", "a"), List(5) { inOrder.next()!!.name })
        assertEquals("d", inOrder.previous()!!.name)
        // One asked for by name: the list goes on from it.
        inOrder.jump(all[1])
        assertEquals("c", inOrder.next()!!.name)

        val random = PresetPicker(all, VizPlan(), Random(3))
        val first = random.next()
        val second = random.next()
        assertTrue(first != second)
        assertEquals(first, random.previous())
        assertEquals(null, random.kept)

        val starred = PresetPicker(all, VizPlan(PresetOrder.FAVORITES, favorites = setOf("b", "d", "gone")))
        assertEquals(setOf("b", "d"), List(6) { starred.next()!!.name }.toSet())
        // No favorites yet: any.
        assertEquals(4, PresetPicker(all, VizPlan(PresetOrder.FAVORITES)).let { p -> List(4) { p.next() } }.toSet().size)
        assertEquals("c", PresetPicker(all, VizPlan(PresetOrder.ONE, "c")).kept!!.name)
        assertEquals(null, PresetPicker(emptyList(), VizPlan()).next())
    }

    @Test
    fun picksFromThePack() {
        val themes = listOf("a", "b").map { Preset("file-$it", it) }
        val classic = listOf("m1", "m2").map { Preset(it, it, setOf(VizPack.CLASSIC, VizPack.FULL)) }
        val full = Preset("m3", "m3", setOf(VizPack.FULL))
        val all = themes + classic + full
        assertEquals("milkdrop/m1.milk", classic[0].asset)
        assertEquals("milkdrop-full/m3.milk", full.asset)
        assertEquals("belviz/file-a.belviz", themes[0].asset)
        assertEquals(setOf("a", "b"), PresetPicker(all, VizPlan()).let { p -> List(6) { p.next()!!.name } }.toSet())
        assertEquals(setOf("m1", "m2"), PresetPicker(all, VizPlan(pack = VizPack.CLASSIC)).let { p -> List(6) { p.next()!!.name } }.toSet())
        assertEquals(setOf("m1", "m2", "m3"), PresetPicker(all, VizPlan(pack = VizPack.FULL)).let { p -> List(3) { p.next()!!.name } }.toSet())
        // Starred ones count only inside the pack; one asked for by name comes from any pack of the same engine.
        val starred = PresetPicker(all, VizPlan(PresetOrder.FAVORITES, favorites = setOf("a", "m2"), pack = VizPack.CLASSIC))
        assertEquals(setOf("m2"), List(3) { starred.next()!!.name }.toSet())
        assertEquals("m3", PresetPicker(all, VizPlan(PresetOrder.ONE, "m3", pack = VizPack.CLASSIC)).kept!!.name)
        assertEquals(null, PresetPicker(all, VizPlan(PresetOrder.ONE, "a", pack = VizPack.CLASSIC)).kept)
        assertEquals(VizPack.THEMES, VizPack.of("milkdrop"))

        // Themes and scenes share an engine, so one can be asked for while the other pack plays.
        val scene = Preset("s", "Scene", setOf(VizPack.SCENES))
        assertEquals("scenes/s.belviz", scene.asset)
        assertEquals(setOf("Scene"), PresetPicker(all + scene, VizPlan(pack = VizPack.SCENES)).let { p -> List(3) { p.next()!!.name } }.toSet())
        assertEquals(scene, PresetPicker(all + scene, VizPlan(pack = VizPack.THEMES)).find("Scene"))
    }

    @Test
    fun orderAndCycleFromTheSettings() {
        assertEquals(PresetOrder.RANDOM, PresetOrder.of("pack"))
        // Kept by an older version, whose packs are gone.
        assertEquals(PresetOrder.RANDOM, PresetOrder.of("all"))
        assertEquals(listOf(45, 0, 0, 30), listOf(CYCLE_AUTO, CYCLE_OFF, 0, 30).map(::secondsFor))
    }

    @Test
    fun everyPresetOfTheAppHasItsOwnName() {
        val folder = java.io.File("src/main/assets/belviz")
        val names = folder.listFiles { f -> f.name.endsWith(".belviz") }!!.map { f -> f.bufferedReader().use(Presets::nameIn) }
        assertTrue(names.isNotEmpty() && null !in names)
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun qualityScalesThePicture() {
        assertEquals(640 to 360, renderSize(1920, 1080, VizQuality.LOW.longSide))
        assertEquals(960 to 540, renderSize(1920, 1080, VizQuality.NORMAL.longSide))
        assertEquals(1920 to 1080, renderSize(1920, 1080, VizQuality.FULL.longSide))
        // Never more than the view.
        assertEquals(800 to 450, renderSize(800, 450, VizQuality.FULL.longSide))
        assertEquals(VizQuality.NORMAL, VizQuality.of("nonsense"))
    }

    @Test
    fun theLimitKeepsWholeRefreshesOfTheScreen() {
        fun rate(hz: Float) = 1e9 / frameGapNs(true, hz)
        assertEquals(0L, frameGapNs(false, 60f))
        assertEquals(30.0, rate(60f), 0.01)
        assertEquals(29.97, rate(59.94f), 0.01)
        assertEquals(25.0, rate(50f), 0.01)
        assertEquals(30.0, rate(120f), 0.01)
        assertEquals(0L, frameGapNs(true, 24f))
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
