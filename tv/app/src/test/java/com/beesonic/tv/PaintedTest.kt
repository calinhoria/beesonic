package com.beesonic.tv

import com.beesonic.tv.viz.Layout
import com.beesonic.tv.viz.Lyric
import com.beesonic.tv.viz.PaintBook
import com.beesonic.tv.viz.PaintPlan
import com.beesonic.tv.viz.SONG_VARS
import com.beesonic.tv.viz.paintTones
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintedTest {
    private val book = PaintBook.parse(File("src/main/assets/paint/icons.json").readText())

    private fun plan(vararg lines: Lyric, duration: Long = 60_000) = PaintPlan(book, 0.3f, lines.toList(), duration, "Castle", "Somebody")

    @Test
    fun everyPictureAndStrokeIsThere() {
        for (icon in book.icons) assertTrue(icon.name, File("src/main/assets/paint/${icon.name}.png").isFile)
        for (n in 0 until book.strokes) assertTrue(File("src/main/assets/paint/stroke$n.png").isFile)
        for (name in book.scenery) assertNotNull(name, book.icon(name))
        for (icon in book.icons) icon.behind?.let { assertNotNull(it, book.icon(it)) }
    }

    @Test
    fun wordsCallForPicturesInEnglishAndRomanian() {
        assertEquals("heartbreak", book.find("I broke my leg")?.name)
        assertEquals("heart", book.find("Inima, inima mea")?.name)
        assertEquals("house", book.find("Vreau ACASĂ!")?.name)
        assertEquals("waves", book.find("de la munte la mare".removePrefix("de la munte "))?.name)
        assertEquals("runner", book.find("Running from the law")?.name)
        assertNull(book.find("and the it of"))
    }

    @Test
    fun aCardForTheTitleEachLineAndTheQuietBetween() {
        val p = plan(Lyric(16_000, "Running to the sea"), Lyric(20_000, ""), Lyric(40_000, "15 years old"))
        val cards = p.cards
        assertEquals(Layout.TITLE, cards[0].layout)
        assertEquals(0L, cards[0].startMs)
        // Quiet before the first words, and after the blank line, gets pictures of its own.
        assertTrue(cards.any { it.startMs in 1 until 16_000 && it.text.isEmpty() })
        assertTrue(cards.any { it.startMs == 20_000L && it.text.isEmpty() })
        assertEquals("15", cards.first { it.startMs == 40_000L }.number)
        assertEquals(cards.map { it.startMs }.sorted(), cards.map { it.startMs })
        assertEquals(cards.indices.toList(), cards.map { it.index })
    }

    @Test
    fun theSameSongAndLineAreAlwaysPaintedTheSame() {
        val lines = arrayOf(Lyric(1_000, "over and over"), Lyric(5_000, "something else"), Lyric(9_000, "over and over"))
        val a = plan(*lines)
        assertEquals(a.cards.map { it.layout to it.seed }, plan(*lines).cards.map { it.layout to it.seed })
        assertEquals(a.cards.first { it.startMs == 1_000L }.seed, a.cards.first { it.startMs == 9_000L }.seed)
    }

    @Test
    fun aCardShowsOnlyWhenItsPicturesAreThere() {
        val p = plan(Lyric(1_000, "drive the road"), Lyric(5_000, "watch the sun"))
        val v = FloatArray(SONG_VARS)
        val at = p.cards.indexOfFirst { it.startMs == 5_000L }
        val slot = at % 2
        // Not yet: the card before stays, whole.
        val ring = intArrayOf(-1, -1, -1)
        ring[1 - slot] = at - 1
        p.vars(5_100, ring, v)
        assertEquals(slot.toFloat(), v[16])
        assertEquals(-1f, v[17])
        assertEquals(0f, v[18])
        assertTrue(v[26] > 0f)
        // There: it is wiped on.
        ring[slot] = at
        p.vars(5_225, ring, v)
        assertEquals(0.225f, v[17], 1e-4f)
        assertEquals(0.5f, v[18], 1e-4f)
        p.vars(6_000, ring, v)
        assertEquals(1f, v[18], 1e-4f)
    }

    @Test
    fun picturesMoveSmoothly() {
        val p = plan(Lyric(1_000, "drive the road"), Lyric(9_000, "run run run"), Lyric(17_000, "the city on the hill"))
        val v = FloatArray(SONG_VARS)
        val w = FloatArray(SONG_VARS)
        for (t in 1_000L until 24_000L step 33) {
            p.vars(t, null, v)
            p.vars(t + 33, null, w)
            // With no width there is no picture yet, wherever it says it is.
            if (v[16] != w[16] || v[21] == 0f || w[21] == 0f) continue
            assertEquals("x at $t", v[19], w[19], 0.02f)
            assertEquals("y at $t", v[20], w[20], 0.02f)
            assertTrue(v.all { it.isFinite() })
        }
    }

    @Test
    fun paintTakesTheCoversColourAndAGreyCoverIsBlue() {
        val red = paintTones(listOf(0xFF101010.toInt(), 0xFFC03028.toInt()))
        assertTrue((red[0] shr 16 and 0xff) > (red[0] and 0xff))
        val grey = paintTones(listOf(0xFF808080.toInt()))
        assertTrue((grey[0] and 0xff) > (grey[0] shr 16 and 0xff))
        assertTrue((grey[1] and 0xff) < (grey[0] and 0xff))
        val pair = paintTones(listOf(0xff808080.toInt(), 0xff2050cf.toInt(), 0xff20ca40.toInt()))
        assertTrue((pair[0] and 255) > (pair[0] shr 16 and 255))
        assertTrue((pair[1] shr 8 and 255) > (pair[1] and 255))
    }
}
