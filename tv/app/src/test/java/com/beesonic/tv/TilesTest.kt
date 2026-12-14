package com.beesonic.tv

import com.beesonic.tv.viz.Lyric
import com.beesonic.tv.viz.TILE_ITEMS
import com.beesonic.tv.viz.TILE_MAP
import com.beesonic.tv.viz.TilePalette
import com.beesonic.tv.viz.TilePlan
import com.beesonic.tv.viz.textBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TilesTest {
    private val lines = List(60) { Lyric(8000L + it * 3500L, listOf("Hey", "Cine m-a pus să cred atunci", "Când tu nu mai credeai în nimic din toate astea")[it % 3]) }
    private fun plan(seed: Float = 0.42f) =
        TilePlan(TilePalette.from(listOf(0xff2a6fb0.toInt(), 0xffd8602c.toInt()), seed), seed, lines, 240_000, "Title", "Artist")

    @Test fun everyLineHasATileOfItsOwn() {
        val stops = plan().stops
        for (line in lines) assertTrue(stops.any { it.text == line.text && it.startMs == line.startMs })
        for ((i, a) in stops.withIndex()) for (b in stops.drop(i + 1)) assertTrue("$i", !a.tile.touches(b.tile, 0))
        for ((a, b) in stops.zipWithNext()) assertNotEquals(a.colour, b.colour)
    }

    @Test fun theCameraGoesOneOfFourWays() {
        for ((a, b) in plan().stops.zipWithNext()) {
            assertTrue(abs(a.tile.cx - b.tile.cx) <= 0.5f || abs(a.tile.cy - b.tile.cy) <= 0.5f)
        }
    }

    @Test fun theCameraMovesSmoothlyAndArrivesOnTime() {
        val plan = plan()
        var before = plan.camera(0)
        for (t in 16L..230_000L step 16) {
            val c = plan.camera(t)
            assertTrue("at $t", abs(c.x - before.x) < 1.2f && abs(c.y - before.y) < 1.2f && abs(c.view - before.view) < 1.5f)
            before = c
        }
        for ((k, stop) in plan.stops.withIndex()) if (k > 0) {
            val c = plan.camera(stop.startMs + 300)
            assertEquals(stop.tile.cx, c.x, 0.01f)
            assertEquals(stop.tile.cy, c.y, 0.01f)
        }
    }

    @Test fun thingsKeepClearOfTheWords() {
        val plan = plan()
        assertTrue(plan.things.size > 20)
        for (thing in plan.things) for (stop in plan.stops) if (stop.text.isNotEmpty()) {
            val t = stop.tile
            assertTrue(thing.x + thing.reach < t.x || thing.x - thing.reach >= t.x + t.w || thing.y + thing.reach < t.y || thing.y - thing.reach >= t.y + t.h)
        }
        assertTrue(plan.things.map { it.picture }.toSet().size == TILE_ITEMS.size)
    }

    @Test fun theFloorIsTheSameWhereverTheMapIsMadeFrom() {
        val plan = plan()
        val c = plan.stops[3].tile
        val (a, _) = plan.maps(c.cx, c.cy)
        val (b, _) = plan.maps(c.cx + 5, c.cy - 3)
        for (dy in -20..20) for (dx in -30..30) {
            val at = (Math.floorMod(c.y + dy, TILE_MAP) * TILE_MAP + Math.floorMod(c.x + dx, TILE_MAP)) * 4
            for (k in 0..3) assertEquals(a.pixels.get(at + k), b.pixels.get(at + k))
            assertTrue(a.pixels.get(at + 3).toInt() != 0)
        }
    }

    @Test fun wordsHaveTheShapeOfTheirTile() {
        assertEquals(1024 to 256, textBox(12, 3))
        assertEquals(768 to 384, textBox(8, 4))
    }
}
