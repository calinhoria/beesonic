package com.beesonic.tv

import com.beesonic.tv.viz.engine.AQUARIUM_FISH
import com.beesonic.tv.viz.engine.Model
import com.beesonic.tv.viz.engine.Pose
import com.beesonic.tv.viz.engine.halfWidth
import com.beesonic.tv.viz.engine.pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EngineTest {
    @Test
    fun everyFishHasItsModelOneLongAndItsSkin() {
        for (name in AQUARIUM_FISH.map { it.model }) {
            val model = Model.read(File("src/main/assets/aqua/$name.bsm").readBytes())
            val vertices = model.vertices.asFloatBuffer()
            val x = FloatArray(model.vertexCount) { vertices.get(it * Model.STRIDE / 4) }
            assertEquals(name, 1f, x.max() - x.min(), 0.001f)
            val indices = model.indices.asShortBuffer()
            assertTrue(name, (0 until model.indexCount).all { (indices.get(it).toInt() and 0xFFFF) < model.vertexCount })
            assertTrue(name, File("src/main/assets/aqua/$name.jpg").isFile)
        }
    }

    @Test
    fun aBrokenModelIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { Model.read(ByteArray(40)) }
        val cut = File("src/main/assets/aqua/koi.bsm").readBytes().copyOf(1000)
        assertThrows(IllegalArgumentException::class.java) { Model.read(cut) }
    }

    @Test
    fun theFishKeepClearOfTheCoverAndTheWords() {
        val at = Pose()
        for (fish in AQUARIUM_FISH) {
            var t = 0f
            while (t < 900f) {
                pose(fish, t, at)
                val half = halfWidth(fish, at)
                // The cover and the words fill 0.72 to 1.23 across.
                assertTrue("${fish.model} at $t", at.x + half < 0.74f || at.x - half > 1.21f)
                t += 0.5f
            }
        }
    }
}
