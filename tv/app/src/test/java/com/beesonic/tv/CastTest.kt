package com.beesonic.tv

import com.beesonic.tv.cast.CastMessages
import com.beesonic.tv.cast.CastQueue
import org.junit.Assert.assertEquals
import org.junit.Test

class CastTest {
    @Test fun longListIsCutAroundTheSong() {
        val ids = (0 until 200).map { "v$it" }
        for (index in listOf(0, 3, 100, 199)) {
            val (window, at) = CastQueue.window(ids, index)
            assertEquals(CastQueue.MAX, window.size)
            assertEquals(ids[index], window[at])
        }
        assertEquals(listOf("a", "b") to 1, CastQueue.window(listOf("a", "b"), 1))
    }

    @Test fun theVideoIdWinsOverTheNumber() {
        val ids = listOf("a", "b", "c")
        assertEquals(2, CastQueue.indexOf(ids, 0, "c"))
        assertEquals(1, CastQueue.indexOf(ids, 1, null))
        assertEquals(-1, CastQueue.indexOf(ids, 0, "z"))
    }

    @Test fun readsTheServiceMessages() {
        val got = CastMessages.parseIncoming("[[3,[\"setVolume\",{\"volume\":\"40\"}]]\n,[4,[\"pause\"]]]")
        assertEquals(listOf("setVolume", "pause"), got.map { it.name })
        assertEquals("40", got[0].field("volume"))
    }
}
