package com.beesonic.tv

import com.beesonic.tv.playback.VolumeSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumeSyncTest {
    @Test
    fun followsBothSides() {
        val sync = VolumeSync(65)
        // Starting to play keeps the TV's level instead of jumping to the server's default.
        assertEquals(75, sync.begin(80, 49))
        assertNull(sync.remote(80))
        assertNull(sync.remote(75))
        // The phone's slider moves the TV.
        assertEquals(33, sync.remote(50))
        assertNull(sync.local(33))
        assertEquals(0, sync.remote(0))
    }

    @Test
    fun lateEchoDoesNotUndoTheRemote() {
        val sync = VolumeSync(65)
        sync.begin(75, 49)
        val first = sync.local(50)!!
        val second = sync.local(51)!!
        assertNull(sync.remote(75))
        assertNull(sync.remote(first))
        assertNull(sync.remote(second))
        assertNull(sync.local(51))
    }
}
