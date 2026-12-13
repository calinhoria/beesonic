package com.beesonic.tv

import com.beesonic.tv.viz.Lyric
import com.beesonic.tv.viz.SONG_VARS
import com.beesonic.tv.viz.StoryBook
import com.beesonic.tv.viz.StoryPlan
import com.beesonic.tv.viz.enterMs
import com.beesonic.tv.viz.hsl
import com.beesonic.tv.viz.storyCamera
import com.beesonic.tv.viz.storyTones
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryTest {
    private val book = StoryBook.parse(File("src/main/assets/story/scenes.json").readText())
    /** Four minutes of a line every four seconds, from 0:12. */
    private val lines = (0 until 57).map { Lyric(12_000L + it * 4_000L, "line number $it") }

    @Test
    fun theBookHasItsScenesAndTheirArt() {
        assertTrue(book.scenes.size >= 6)
        assertTrue(book.scenes.any { it.start })
        for (scene in book.scenes) {
            assertTrue(scene.name, File("src/main/assets/${scene.file}").isFile)
            assertTrue(scene.name, scene.next.all { book.scene(it) >= 0 })
        }
        assertTrue(File("src/main/assets/${book.actorsFile}").isFile)
    }

    @Test
    fun aSongTakesTheSameJourneyEachTime() {
        val one = StoryPlan(book, 0.37f, lines, 240_000).segments.map { it.scene to it.startMs }
        val two = StoryPlan(book, 0.37f, lines, 240_000).segments.map { it.scene to it.startMs }
        assertEquals(one, two)
        val other = StoryPlan(book, 0.81f, lines, 240_000).segments.map { it.scene to it.startMs }
        assertTrue(one != other)
    }

    @Test
    fun theJourneyFollowsTheLinksAndChangesOnLines() {
        val plan = StoryPlan(book, 0.5f, lines, 240_000)
        val segments = plan.segments
        assertTrue(book.scenes[segments.first().scene].start)
        assertTrue(segments.size >= 5)
        val starts = lines.map { it.startMs }.toSet()
        segments.zipWithNext().forEach { (a, b) ->
            assertTrue("${book.scenes[b.scene].name} after ${book.scenes[a.scene].name}", book.scenes[b.scene].name in book.scenes[a.scene].next)
            assertTrue(b.startMs in starts)
            assertTrue(b.startMs - a.startMs >= StoryPlan.MIN_SCENE_MS)
            assertEquals(a.endMs, b.startMs)
        }
    }

    @Test
    fun withoutWordsScenesStillChange() {
        val segments = StoryPlan(book, 0.2f, emptyList(), 180_000).segments
        assertTrue(segments.size >= 8)
        assertTrue(segments.zipWithNext().all { (a, b) -> b.startMs - a.startMs in 15_000..26_000 })
    }

    @Test
    fun theNextSceneIsLoadedBeforeItIsNeeded() {
        val plan = StoryPlan(book, 0.5f, lines, 240_000)
        val second = plan.segments[1]
        // Well before the change, the other slot already holds the next scene.
        val before = plan.slots(second.startMs - 3_000)
        assertEquals(plan.segments[0].scene, before[0])
        assertEquals(second.scene, before[1])
        // While the second comes in, the first is kept.
        val during = plan.slots(second.startMs + enterMs(second.enter) / 2)
        assertEquals(plan.segments[0].scene, during[0])
        assertEquals(second.scene, during[1])
    }

    @Test
    fun valuesSayWhereTheJourneyIs() {
        val plan = StoryPlan(book, 0.5f, lines, 240_000)
        val second = plan.segments[1]
        val out = FloatArray(SONG_VARS)
        plan.vars(second.startMs + enterMs(second.enter) / 2, null, out)
        assertEquals(1f, out[16])
        assertEquals(second.enter.toFloat(), kotlin.math.floor(out[17]))
        assertEquals(0.5f, out[17] - second.enter, 0.02f)
        plan.vars(second.startMs + enterMs(second.enter) + 100, null, out)
        assertEquals(0f, out[17])
        // No line shows before its texture holds it.
        assertTrue((29..34).all { out[it] == 0f })
    }

    @Test
    fun linesWrittenDownStayAndTheCameraFollows() {
        // A song whose journey goes down through the clouds: find a scrolling segment with three lines or more.
        for (seed in 1..200) {
            val plan = StoryPlan(book, seed / 200f, lines, 240_000)
            val i = plan.segments.indices.firstOrNull { k ->
                val s = plan.segments[k]
                book.scenes[s.scene].move == "sink" && lines.count { it.startMs >= s.startMs && it.startMs < s.endMs } >= 3
            } ?: continue
            val s = plan.segments[i]
            val idx = lines.indices.filter { lines[it].startMs >= s.startMs && lines[it].startMs < s.endMs }
            val ring = IntArray(3) { -1 }
            idx.take(3).forEach { ring[plan.slotOf(it)] = it }
            val at = lines[idx[2]].startMs + 2_000
            val out = FloatArray(SONG_VARS)
            plan.vars(at, ring, out)
            fun y(index: Int) = out[29 + 2 * plan.slotOf(index)].let { it - 4096 * kotlin.math.floor(it / 4096) } / 400 - 2 - out[18]
            fun shows(index: Int) = out[30 + 2 * plan.slotOf(index)] > 0
            // All three show, each under the one before, the newest about two thirds down.
            assertTrue(idx.take(3).all(::shows))
            assertTrue(y(idx[0]) < y(idx[1]) && y(idx[1]) < y(idx[2]))
            assertEquals(0.62f, y(idx[2]), 0.05f)
            return
        }
        throw AssertionError("no song went down through a scene with three lines")
    }

    @Test
    fun theSongPositionGlidesOverSmallErrors() {
        val smooth = com.beesonic.tv.viz.SmoothPosition()
        assertEquals(10_000L, smooth.at(10_000, 0, true))
        // A reading 40 ms ahead moves it only a little; it keeps going with the clock.
        val next = smooth.at(10_073, 33, true)
        assertTrue(next in 10_033..10_040)
        // A seek is taken at once.
        assertEquals(60_000L, smooth.at(60_000, 66, true))
    }

    @Test
    fun theCameraMovesSmoothly() {
        for (move in listOf("drift", "push")) {
            var last = storyCamera(move, 0f, 0.3f)
            var t = 0f
            while (t < 60f) {
                t += 0.1f
                val now = storyCamera(move, t, 0.3f)
                for (k in 0..2) assertTrue("$move at $t", abs(now[k] - last[k]) < 0.01f)
                last = now
            }
        }
    }

    @Test
    fun tonesComeFromTheCover() {
        // A teal cover with a red in it: teal first, red second.
        val tones = storyTones(listOf(0xFF1F6F6F.toInt(), 0xFF2A7A70.toInt(), 0xFFB03030.toInt()))
        assertEquals(180f, hsl(tones[0])[0], 8f)
        assertTrue(hsl(tones[1])[0] < 15f || hsl(tones[1])[0] > 345f)
        // One colour only: the second is turned round the wheel.
        val one = storyTones(listOf(0xFF1F6F6F.toInt()))
        assertTrue(abs(hsl(one[1])[0] - hsl(one[0])[0]) > 90f)
    }
}
