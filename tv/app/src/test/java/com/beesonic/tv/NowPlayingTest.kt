package com.beesonic.tv

import com.beesonic.tv.viz.BANDS
import com.beesonic.tv.viz.NOW_FOLDER
import com.beesonic.tv.viz.NowSound
import com.beesonic.tv.viz.PresetPack
import com.beesonic.tv.viz.SOUND_FRAMES
import com.beesonic.tv.viz.SOUND_W
import com.beesonic.tv.viz.bandStart
import com.beesonic.tv.viz.clockText
import com.beesonic.tv.viz.scrollOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class NowPlayingTest {
    private fun tone(hz: Int, volume: Float = 0.5f) = FloatArray(SOUND_FRAMES * 2) { (volume * sin(2 * PI * hz * (it / 2) / 44100)).toFloat() }

    private fun NowSound.levels() = FloatArray(BANDS) { value(it, 0, 0) }

    @Test
    fun aToneRaisesItsBandMost() {
        val sound = NowSound()
        sound.update(tone(1000), SOUND_FRAMES, 44100, 1000)
        val levels = sound.levels()
        val loudest = levels.indices.maxBy { levels[it] }
        val bin = 1000 * SOUND_FRAMES / 44100
        assertTrue(bandStart(loudest, 44100) <= bin + 1 && bandStart(loudest + 1, 44100) >= bin - 1)
        assertTrue(levels[loudest] > 0.9f)
        assertEquals(0f, levels[BANDS - 1], 0.01f)
    }

    @Test
    fun levelsFallAndPeaksFallLater() {
        val sound = NowSound()
        sound.update(tone(1000), SOUND_FRAMES, 44100, 1000)
        val loudest = sound.levels().let { l -> l.indices.maxBy { l[it] } }
        sound.update(tone(1000), 0, 44100, 1100)
        assertTrue(sound.value(loudest, 0, 0) < 0.85f)
        assertTrue(sound.value(loudest, 0, 1) > 0.9f)
        for (t in 1..30) sound.update(tone(1000), 0, 44100, 1100 + t * 100L)
        assertEquals(0f, sound.value(loudest, 0, 0), 0.01f)
        assertEquals(0f, sound.value(loudest, 0, 1), 0.01f)
    }

    @Test
    fun theWaveIsSignedAboutTheMiddleAndSilenceIsFlat() {
        val sound = NowSound()
        sound.update(tone(440), SOUND_FRAMES, 44100, 1000)
        val wave = FloatArray(SOUND_W) { sound.value(it, 1, 0) - 0.5f }
        assertTrue(wave.max() > 0.4f && wave.min() < -0.4f)
        sound.update(tone(440), 0, 44100, 1033)
        for (x in 0 until SOUND_W) assertTrue(abs(sound.value(x, 1, 0) - 0.5f) < 0.01f)
    }

    @Test
    fun timesReadAsOnAPlayer() {
        assertEquals("1:42", clockText(102_000))
        assertEquals("0:00", clockText(-5))
        assertEquals("1:02:03", clockText(3_723_000))
    }

    @Test
    fun aLongRowStandsThenGoesRoundAndStandsAgain() {
        assertEquals(0f, scrollOffset(60_000, 0f), 0f)
        // A loop of 1200 texels takes 10 s after the 5 s pause.
        assertEquals(0f, scrollOffset(4_999, 1200f), 0f)
        assertEquals(120f, scrollOffset(6_000, 1200f), 0.5f)
        assertEquals(1199f, scrollOffset(14_995, 1200f), 1f)
        assertEquals(0f, scrollOffset(17_000, 1200f), 0f)
        assertEquals(120f, scrollOffset(21_000, 1200f), 0.5f)
    }

    @Test
    fun thePackHasItsPresets() {
        assertEquals(listOf(NOW_FOLDER), PresetPack.NOW.folders)
        assertTrue(PresetPack.NOW.usesSong)
        val files = File("src/main/assets/$NOW_FOLDER").list().orEmpty().sorted()
        assertEquals(listOf("Christmas Room 3D.scene", "Christmas Room.milk", "Cover Tunnel.milk", "Glass Bars.milk", "Moon Jellyfish.milk", "Neon Scope.milk", "Night Deck.milk", "Planted Aquascape.scene").map { "BeeSonic - $it" }, files)
    }
}
