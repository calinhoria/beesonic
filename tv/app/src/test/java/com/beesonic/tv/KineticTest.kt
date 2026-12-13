package com.beesonic.tv

import com.beesonic.tv.viz.Composition
import com.beesonic.tv.viz.KINETIC_CHUNKS
import com.beesonic.tv.viz.KineticPlan
import com.beesonic.tv.viz.Lyric
import com.beesonic.tv.viz.SONG_VARS
import com.beesonic.tv.viz.chunks
import com.beesonic.tv.viz.compose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KineticTest {
    private val halves = listOf(120f, 260f, 90f, 200f, 150f, 180f)

    @Test
    fun wordsBecomeAFewPiecesWithoutLosingAny() {
        val words = "I WAS RUNNING FROM MY BROTHER AND ALL OF HIS OLD FRIENDS".split(" ")
        val pieces = chunks(words)
        assertTrue(pieces.size <= KINETIC_CHUNKS)
        assertEquals(words.joinToString(" "), pieces.joinToString(" "))
        assertTrue(pieces.toString(), pieces.none { it.length <= 2 })
        assertEquals(listOf("BE", "SO"), chunks(listOf("BE", "SO")))
    }

    @Test
    fun everyCompositionStaysOnTheScreen() {
        for (composition in Composition.entries) for (n in 3..6) for (seed in 0..3) {
            for (spot in compose(composition, halves.take(n), seed)) {
                assertTrue("$composition $n: ${spot.x} ${spot.y}", spot.x in 0.02f..0.98f && spot.y in 0.04f..0.96f)
                assertTrue("$composition $n", spot.size > 0f)
            }
        }
    }

    @Test
    fun neighbouringLinesAreComposedDifferently() {
        val plan = KineticPlan(List(8) { Lyric(1_000L + it * 3_000, "line number $it here") }, 0.4f)
        val compositions = (0 until 8).map { plan.line(it, halves.take(4)).composition }
        compositions.zipWithNext { a, b -> assertNotEquals(a, b) }
    }

    @Test
    fun piecesComeOneAfterAnotherAndBurstOut() {
        val plan = KineticPlan(listOf(Lyric(1_000, "one two three four"), Lyric(5_000, "next")), 0.4f)
        val line = plan.line(0, halves.take(4))
        assertNotNull(line.piece(0, 1_050))
        assertNull(line.piece(3, 1_050))
        assertNotNull(line.piece(3, 3_000))
        val rest = line.piece(3, 4_000)!!
        val going = line.piece(3, 4_990)!!
        assertTrue(going.size > rest.size * 1.3f)
        assertNull(line.piece(3, 5_000))
    }

    @Test
    fun breaksComeBetweenLinesThatAreFarApart() {
        val plan = KineticPlan(listOf(Lyric(10_000, "one"), Lyric(13_000, "two"), Lyric(40_000, "three")), 0.4f)
        assertEquals(1f, plan.rest(5_000), 1e-4f)
        assertEquals(0f, plan.rest(10_500), 1e-4f)
        assertEquals(1, plan.lineAt(19_000))
        assertEquals(-1, plan.lineAt(21_000))
        assertEquals(1f, plan.rest(30_000), 1e-4f)
        assertEquals(0.5f, plan.rest(39_400), 1e-4f)
    }

    @Test
    fun aLineShowsOnlyWhenItsImageIsThere() {
        val plan = KineticPlan(listOf(Lyric(1_000, "one two three four")), 0.4f)
        val line = plan.line(0, halves.take(4))
        val v = FloatArray(SONG_VARS)
        plan.vars(3_000, line, intArrayOf(-1, -1, -1), v)
        assertEquals(0f, v[34])
        plan.vars(3_000, line, intArrayOf(0, -1, -1), v)
        assertEquals(134f + 1024 * 274f, v[34])
        assertTrue(v.all { it.isFinite() })
    }
}
