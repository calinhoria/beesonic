/*
 * The particles of js.nation (https://github.com/caseif/js.nation), ported to Kotlin with its constants.
 *
 * Copyright (C) 2017-2019 Max Roncace <mproncace@gmail.com>
 * Copyright (C) 2017-2019 Nathan Cook <nathan@incept.gg>
 *
 * js.nation is under the GNU Lesser General Public License, version 2.1; this port is used under section 3 of it, as
 * part of BeeSonic under the GPL version 3.
 */
package com.beesonic.tv.viz

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random

/** Where the specks come from, down the screen: the circle's middle. */
const val SPECKS_Y = 0.5f - 0.135f

/** Half the particles: the others are their mirror images, drawn by the graphics chip. */
const val SPECKS_COUNT = 1200
private const val CAMERA_Z = 200f
private const val BASE_SPEED = 0.15f
private const val TICK_MS = 1024f * 1000f / 44100f

/** The smallest and largest a speck is drawn, as a radius in screen heights: a dot too small would flicker. */
private const val MIN_RADIUS = 1.3f / 432
private const val MAX_RADIUS = 40f / 432

/** Particles flying from the circle toward the eye: call [update] once a frame. */
class Specks(private val random: Random = Random.Default) {
    private val x = FloatArray(SPECKS_COUNT)
    private val y = FloatArray(SPECKS_COUNT)
    private val z = FloatArray(SPECKS_COUNT)
    private val vx = FloatArray(SPECKS_COUNT)
    private val vy = FloatArray(SPECKS_COUNT)
    private val speed = FloatArray(SPECKS_COUNT)
    private val size = FloatArray(SPECKS_COUNT)
    private val alpha = FloatArray(SPECKS_COUNT)
    private val wideX = FloatArray(SPECKS_COUNT)
    private val wideY = FloatArray(SPECKS_COUNT)
    private val turnX = FloatArray(SPECKS_COUNT)
    private val turnY = FloatArray(SPECKS_COUNT)
    private val phaseX = FloatArray(SPECKS_COUNT)
    private val phaseY = FloatArray(SPECKS_COUNT)
    private val view = 2 * tan((PI / 8).toFloat())
    private var last = -1L

    /**
     * The specks on the screen as of the last [update], four floats each: across from the circle's middle (to the right;
     * the mirror image is as far to the left), down from the top, radius (all three in screen heights) and strength.
     */
    val points = FloatArray(SPECKS_COUNT * 4)

    /** How many of [points] are filled. */
    var shown = 0
        private set

    /** How far (in z) speck [i] has come. */
    fun depth(i: Int) = z[i]

    init {
        for (i in 0 until SPECKS_COUNT) {
            size[i] = between(8f, 13f)
            alpha[i] = random.nextFloat()
            spawn(i)
            // Scattered all along the way to begin with.
            val far = random.nextFloat() * CAMERA_Z
            x[i] = vx[i] * far
            y[i] = vy[i] * far
            z[i] = far
        }
    }

    private fun between(a: Float, b: Float) = a + (b - a) * random.nextFloat()

    private fun spawn(i: Int) {
        val r = between(10f, 120f)
        val theta = (PI * random.nextDouble() - PI / 2).toFloat()
        x[i] = 0f
        y[i] = 0f
        z[i] = 0f
        vx[i] = r * cos(theta) / CAMERA_Z
        vy[i] = r * sin(theta) / CAMERA_Z
        speed[i] = between(1.1f, 1.45f)
        wideX[i] = between(0.05f, 0.4f)
        wideY[i] = between(0.05f, 0.4f)
        turnX[i] = between(0.1f, 0.25f)
        turnY[i] = between(0.1f, 0.25f)
        phaseX[i] = 0f
        phaseY[i] = 0f
    }

    /** Moves the particles to [nowMs] at the size pulse [pulse] and fills [points]. */
    fun update(pulse: Float, nowMs: Long) {
        val ticks = if (last < 0) 1f else (nowMs - last).coerceIn(0L, 200L) / TICK_MS
        last = nowMs
        val wobble = 0.9f * pulse + 0.1f
        val spin = 0.375f * pulse + 0.025f
        var n = 0
        for (i in 0 until SPECKS_COUNT) {
            val v = (speed[i] * pulse).coerceAtLeast(BASE_SPEED)
            x[i] += (vx[i] * v + sin(2 * PI.toFloat() * phaseX[i]) * wideX[i] * wobble) * ticks
            y[i] += (vy[i] * v + sin(2 * PI.toFloat() * phaseY[i]) * wideY[i] * wobble) * ticks
            z[i] += v * ticks
            phaseX[i] = (phaseX[i] + turnX[i] * spin * ticks) % 1f
            phaseY[i] = (phaseY[i] + turnY[i] * spin * ticks) % 1f
            if (z[i] >= CAMERA_Z) spawn(i)

            // As a camera with a 45 degree view sees it; js.nation's y goes up.
            val away = CAMERA_Z - z[i]
            if (away < 1f) continue
            val cx = abs(x[i]) / (away * view)
            val cy = SPECKS_Y - y[i] / (away * view)
            val r = (100 * size[i] / away / 2 / 1080).coerceIn(MIN_RADIUS, MAX_RADIUS)
            // Off the screen (no wider than two of its heights), or too faint to see.
            if (cx - r >= 1f || cy + r <= 0f || cy - r >= 1f || alpha[i] < 0.02f) continue
            points[n * 4] = cx
            points[n * 4 + 1] = cy
            points[n * 4 + 2] = r
            points[n * 4 + 3] = alpha[i]
            n++
        }
        shown = n
    }
}
