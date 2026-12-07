package com.beesonic.tv

import com.beesonic.tv.ui.nextUpIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextUpTest {
    @Test
    fun withoutCrossfadeTheLastFiveSeconds() {
        assertNull(nextUpIn(194_000, 200_000, 0))
        assertEquals(5_000L, nextUpIn(195_000, 200_000, 0))
        assertEquals(500L, nextUpIn(199_500, 200_000, 0))
    }

    @Test
    fun withCrossfadeItCountsDownToTheStartOfTheFade() {
        assertNull(nextUpIn(183_000, 200_000, 8))
        assertEquals(8_000L, nextUpIn(184_000, 200_000, 8))
        assertEquals(1_000L, nextUpIn(191_000, 200_000, 8))
        assertEquals(0L, nextUpIn(195_000, 200_000, 8))
    }

    @Test
    fun aShortSongIsNotFaded() {
        assertNull(nextUpIn(1_000, 15_000, 8))
        assertEquals(8_000L, nextUpIn(7_000, 15_000, 8))
    }

    @Test
    fun nothingForRadioOrAtTheStart() {
        assertNull(nextUpIn(10_000, 0, 8))
        assertNull(nextUpIn(0, 4_000, 0))
    }
}
