package com.beesonic.tv

import com.beesonic.tv.viz.engine.RoomBeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class RoomBeatTest {
    private val rate = 44100
    private val pcm = FloatArray(1024 * 2)

    /** Sixty frames a second of a bass thump every half second, or of nothing. */
    private fun play(beat: RoomBeat, seconds: Float, thumps: Boolean): Int {
        val before = beat.steps
        for (frame in 0 until (seconds * 60).toInt()) {
            val time = frame / 60f
            val loud = if (time % 0.5f < 0.08f) 0.8f else 0.05f
            for (i in 0 until 1024) {
                val s = loud * sin(2 * PI * 60 * i / rate).toFloat()
                pcm[2 * i] = s
                pcm[2 * i + 1] = s
            }
            beat.update(pcm, if (thumps) 1024 else 0, rate, time)
        }
        return beat.steps - before
    }

    @Test
    fun theLightsStepOnEachThumpOfTheBass() {
        // 20 s at two thumps a second.
        assertTrue(play(RoomBeat(), 20f, thumps = true) in 36..42)
    }

    @Test
    fun inSilenceTheyStepSlowlyAndDoNotFlash() {
        val beat = RoomBeat()
        assertTrue(play(beat, 11f, thumps = false) in 9..10)
        assertEquals(0f, beat.flash, 0f)
    }
}
