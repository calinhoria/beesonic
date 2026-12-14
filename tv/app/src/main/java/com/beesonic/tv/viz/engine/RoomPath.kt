package com.beesonic.tv.viz.engine

import kotlin.math.sqrt

// The Christmas room's camera (Room.kt), the same as the computer preview's (tools/room_preview.html).

/** Half the painting's width over its focal length (tools/room_pack.py). */
internal const val ROOM_TAN = 768f / 1278f
private const val NEAR = 0.08f
private const val FAR = 20f
/** The painting's horizon is below its middle: the lens is shifted down by this much. */
private const val SHIFT = 1f - 2f * 480f / 864f

/** A place on the camera's round: the [seconds] it takes to get there, where the eye is, what it looks at. */
private class Key(val seconds: Float, val eye: FloatArray, val look: FloatArray, val shift: Float)

private fun key(seconds: Float, ex: Float, ey: Float, ez: Float, lx: Float, ly: Float, lz: Float, shift: Float = 0f) =
    Key(seconds, floatArrayOf(ex, ey, ez), floatArrayOf(lx, ly, lz), shift)

/** It begins and ends where the painting was painted from, and stands there a while. */
private val ROUND = listOf(
    key(0f, 0f, 0.86f, 4.0f, 0f, 0.86f, 0f, SHIFT),
    key(6f, 0f, 0.86f, 4.0f, 0f, 0.86f, 0f, SHIFT),
    key(6f, 0f, 0.95f, 2.3f, 0f, 0.75f, 0f, SHIFT / 2),
    key(7f, -0.55f, 1.15f, 2.1f, -1.75f, 1f, 0.4f),
    key(7f, -0.5f, 1.75f, 2f, -1.3f, 1.6f, 0.4f),
    key(7f, -0.35f, 1.2f, 2.2f, -1.1f, 0.3f, 0.8f),
    key(7f, -0.1f, 1.55f, 1.9f, 0.05f, 1.35f, 0f),
    key(7f, 0.35f, 1.3f, 2.3f, 1.65f, 0.9f, 0.3f),
    key(7f, 0.6f, 1.3f, 2.5f, 1.1f, 0.6f, 0.8f),
    key(8f, 0f, 1.45f, 3.4f, 0f, 0.9f, 0f),
    key(8f, 0f, 0.86f, 4.0f, 0f, 0.86f, 0f, SHIFT),
)

/** Seconds once round. */
internal val ROUND_SECONDS = ROUND.sumOf { it.seconds.toDouble() }.toFloat()

/** Where the camera is at a moment, and the matrix that draws from there. */
internal class Camera {
    val eye = FloatArray(3)
    val look = FloatArray(3)
    var shift = SHIFT
        private set
    /** Column-major, as GL takes it. */
    val view = FloatArray(16)

    fun at(time: Float) {
        var t = ((time % ROUND_SECONDS) + ROUND_SECONDS) % ROUND_SECONDS
        var k = 1
        while (k < ROUND.lastIndex && t > ROUND[k].seconds) t -= ROUND[k++].seconds
        val u = t / ROUND[k].seconds
        val e = u * u * (3 - 2 * u) * 0.35f + u * 0.65f
        fun key(i: Int) = ROUND[i.coerceIn(0, ROUND.lastIndex)]
        val from = key(k - 1)
        val to = key(k)
        if (from.eye.contentEquals(to.eye)) {
            to.eye.copyInto(eye)
            to.look.copyInto(look)
            shift = to.shift
        } else {
            spline(key(k - 2).eye, from.eye, to.eye, key(k + 1).eye, e, eye)
            spline(key(k - 2).look, from.look, to.look, key(k + 1).look, e, look)
            shift = from.shift + (to.shift - from.shift) * e
        }
        matrix()
    }

    /** Catmull-Rom: through [b] and [c], as [a] and [d] lead into and out of them. */
    private fun spline(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray, t: Float, out: FloatArray) {
        val t2 = t * t
        val t3 = t2 * t
        for (i in 0..2) {
            val m1 = (c[i] - a[i]) / 2
            val m2 = (d[i] - b[i]) / 2
            out[i] = (2 * t3 - 3 * t2 + 1) * b[i] + (t3 - 2 * t2 + t) * m1 + (-2 * t3 + 3 * t2) * c[i] + (t3 - t2) * m2
        }
    }

    private fun matrix() {
        var fx = look[0] - eye[0]
        var fy = look[1] - eye[1]
        var fz = look[2] - eye[2]
        var l = sqrt(fx * fx + fy * fy + fz * fz)
        fx /= l; fy /= l; fz /= l
        var rx = -fz
        var rz = fx
        l = sqrt(rx * rx + rz * rz)
        rx /= l; rz /= l
        val ux = -rz * fy
        val uy = rz * fx - rx * fz
        val uz = rx * fy
        val sx = 1 / ROOM_TAN
        val sy = sx * 16 / 9
        val a = (FAR + NEAR) / (NEAR - FAR)
        val b = 2 * FAR * NEAR / (NEAR - FAR)
        // The eye's own axes, as rows: right, up, back.
        val rows = arrayOf(
            floatArrayOf(rx, 0f, rz, -(rx * eye[0] + rz * eye[2])),
            floatArrayOf(ux, uy, uz, -(ux * eye[0] + uy * eye[1] + uz * eye[2])),
            floatArrayOf(-fx, -fy, -fz, fx * eye[0] + fy * eye[1] + fz * eye[2]),
            floatArrayOf(0f, 0f, 0f, 1f),
        )
        for (j in 0..3) {
            view[j * 4] = sx * rows[0][j]
            view[j * 4 + 1] = sy * rows[1][j] - shift * rows[2][j]
            view[j * 4 + 2] = a * rows[2][j] + b * rows[3][j]
            view[j * 4 + 3] = -rows[2][j]
        }
    }

    private val corners = FloatArray(32)

    /** Whether any of a box can be seen: not if all its corners are beyond one side of the view. */
    fun sees(low: FloatArray, high: FloatArray, grow: Float): Boolean {
        for (c in 0 until 8) {
            val x = if (c and 1 != 0) high[0] + grow else low[0] - grow
            val y = if (c and 2 != 0) high[1] + grow else low[1] - grow
            val z = if (c and 4 != 0) high[2] + grow else low[2] - grow
            for (i in 0..3) corners[c * 4 + i] = view[i] * x + view[4 + i] * y + view[8 + i] * z + view[12 + i]
        }
        for (i in 0..1) {
            if ((0 until 8).all { corners[it * 4 + i] > corners[it * 4 + 3] }) return false
            if ((0 until 8).all { corners[it * 4 + i] < -corners[it * 4 + 3] }) return false
        }
        return !(0 until 8).all { corners[it * 4 + 3] < NEAR }
    }
}
