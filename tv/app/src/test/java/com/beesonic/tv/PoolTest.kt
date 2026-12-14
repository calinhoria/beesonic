package com.beesonic.tv

import com.beesonic.tv.viz.GARDEN_H
import com.beesonic.tv.viz.GARDEN_W
import com.beesonic.tv.viz.plants
import com.beesonic.tv.viz.longSideFor
import com.beesonic.tv.viz.renderSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolTest {
    @Test fun onlyThePoolIsDrawnSmaller() {
        assertEquals(768 to 432, renderSize(1920, 1080, longSideFor("BeeSonic - Water")))
        assertEquals(960 to 540, renderSize(1920, 1080, longSideFor("BeeSonic - Black Tiles")))
    }

    @Test fun theGardenStaysAtTheEdgesAndIsTheSongsOwn() {
        val garden = plants(0.3f)
        for (p in garden) assertTrue(p.x < GARDEN_W * 0.2f || p.x > GARDEN_W * 0.8f || p.y < GARDEN_H * 0.1f)
        assertTrue(garden.map { it.picture }.toSet().size == 16)
        assertEquals(garden.map { it.x }, plants(0.3f).map { it.x })
    }
}
