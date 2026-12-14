package com.beesonic.tv

import com.beesonic.tv.viz.engine.Camera
import com.beesonic.tv.viz.engine.ROUND_SECONDS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

class RoomPathTest {
    @Test
    fun theCameraStaysInTheRoomAndGoesRoundWithoutAJump() {
        val camera = Camera()
        camera.at(0f)
        val before = camera.eye.copyOf()
        val last = FloatArray(3)
        var time = 0f
        while (time < ROUND_SECONDS + 1) {
            camera.at(time)
            val (x, y, z) = camera.eye
            assertTrue("eye at $time", abs(x) < 2.5f && y > 0.2f && y < 2.7f && z > 0.5f && z < 5.9f)
            for (i in 0..2) assertTrue("jump at $time", abs(camera.eye[i] - before[i]) < 0.08f)
            camera.eye.copyInto(before)
            // It stays with the fireplace, the tree and the decorations: never turned to the back of the room.
            assertTrue("facing at $time", camera.look[2] < camera.eye[2] - 0.5f)
            // The view turns gently: no whip round between two places.
            val way = FloatArray(3) { camera.look[it] - camera.eye[it] }
            val length = sqrt(way.sumOf { (it * it).toDouble() }).toFloat()
            for (i in 0..2) way[i] /= length
            if (time > 0) assertTrue("turn at $time", (0..2).sumOf { (way[it] * last[it]).toDouble() } > cos(Math.toRadians(2.5)))
            way.copyInto(last)
            time += 1f / 30
        }
    }

    @Test
    fun itStartsWhereThePaintingWasPaintedFrom() {
        val camera = Camera()
        camera.at(0f)
        assertEquals(4f, camera.eye[2], 0.001f)
        // The point straight ahead on the far wall is in view, one behind the eye is not.
        assertTrue(camera.sees(floatArrayOf(-0.1f, 0.8f, 0f), floatArrayOf(0.1f, 0.9f, 0.1f), 0f))
        assertTrue(!camera.sees(floatArrayOf(-0.1f, 0.8f, 5f), floatArrayOf(0.1f, 0.9f, 5.5f), 0f))
    }
}
