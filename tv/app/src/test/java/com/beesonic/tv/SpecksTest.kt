package com.beesonic.tv

import com.beesonic.tv.viz.SPECKS_COUNT
import com.beesonic.tv.viz.Specks
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpecksTest {
    /** How far the particles move, at the middle of them all, in one tick at [pulse]. */
    private fun step(pulse: Float): Float {
        val specks = Specks(Random(1))
        specks.update(pulse, 0)
        val before = FloatArray(SPECKS_COUNT) { specks.depth(it) }
        specks.update(pulse, 23)
        return (0 until SPECKS_COUNT).map { specks.depth(it) - before[it] }.sorted()[SPECKS_COUNT / 2]
    }

    @Test
    fun theyCrawlWhenQuietAndShootOnTheHits() {
        assertEquals(0.15f, step(0f), 0.01f)
        assertTrue(step(1f) in 1.1f..1.45f)
    }

    @Test
    fun onlyThoseOnTheScreenAreDrawn() {
        val specks = Specks(Random(1))
        specks.update(0.3f, 0)
        assertTrue("shown ${specks.shown}", specks.shown in 200..SPECKS_COUNT)
        for (n in 0 until specks.shown) {
            val (x, y, r) = listOf(specks.points[n * 4], specks.points[n * 4 + 1], specks.points[n * 4 + 2])
            assertTrue("$x $y $r", x >= 0f && x - r < 1f && y + r > 0f && y - r < 1f && r > 0f)
        }
    }
}
