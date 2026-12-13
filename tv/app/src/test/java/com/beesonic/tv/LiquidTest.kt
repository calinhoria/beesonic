package com.beesonic.tv

import com.beesonic.tv.viz.LiquidPlan
import com.beesonic.tv.viz.Lyric
import com.beesonic.tv.viz.chorusStarts
import com.beesonic.tv.viz.phrases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidTest {
    private fun song(vararg lines: String) = lines.mapIndexed { i, text -> Lyric(i * 8_000L, text) }

    @Test
    fun theChorusIsTheRunOfLinesThatComesBack() {
        val lines = song("verse one", "more of it", "Take me home!", "to the river", "verse two", "and on", "take me home", "To the river", "the end")
        assertEquals(listOf(16_000L, 48_000L), chorusStarts(lines))
    }

    @Test
    fun aHookOfOneLineCountsWhenSungThreeTimes() {
        assertEquals(listOf(0L, 32_000L, 64_000L), chorusStarts(song("hey", "a", "b", "c", "hey", "d", "e", "f", "hey")))
        assertTrue(chorusStarts(song("a", "b", "c", "a")).isEmpty())
        assertTrue(chorusStarts(emptyList()).isEmpty())
    }

    @Test
    fun aVerseInOneLineIsShownAPhraseAtATime() {
        val verse = "Am zis ca noi doi, doua condimente. Sarea si piperul de pe sapte continente. Doua condimente, doua condimente."
        val parts = phrases(listOf(Lyric(10_000, verse), Lyric(20_000, "short one")))
        assertTrue(parts.size > 3)
        assertTrue(parts.all { it.text.length <= 40 })
        assertEquals(verse, parts.dropLast(1).joinToString(" ") { it.text })
        assertEquals(10_000L, parts.first().startMs)
        assertTrue(parts.zipWithNext().all { (a, b) -> a.startMs < b.startMs })
        assertEquals(Lyric(20_000, "short one"), parts.last())
    }

    @Test
    fun theCoverComesTogetherAndMeltsAgain() {
        val plan = LiquidPlan(listOf(10_000L))
        assertEquals(0f, plan.reveal(9_999), 1e-4f)
        assertEquals(0.5f, plan.reveal(10_450), 1e-4f)
        assertEquals(1f, plan.reveal(12_000), 1e-4f)
        assertEquals(0.5f, plan.reveal(14_200), 1e-4f)
        assertEquals(0f, plan.reveal(16_000), 1e-4f)
    }
}
