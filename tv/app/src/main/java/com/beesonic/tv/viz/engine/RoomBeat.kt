package com.beesonic.tv.viz.engine

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The room's lights following the music as its MilkDrop preset has them do ("BeeSonic - Christmas Room.milk", the
 * per_frame lines): a step on each beat of the bass, or after 1.1 s without one; another pattern every 16 steps; a flash
 * that dies after a beat; and a sweep that runs faster the louder it is.
 */
internal class RoomBeat {
    private var last = -1f
    private var lastStep = 0f
    private var onBeat = false
    private var low = 0f
    /** The bass and the whole sound: as they are lately, and as they usually are. */
    private var lately = 0f
    private var usual = 0f
    private var usualAll = 0f

    var steps = 0
        private set
    var sweep = 0f
        private set
    /** 1 at a beat, gone a third of a second later. */
    var flash = 0f
        private set
    /** Which of the six blink patterns. */
    val pattern get() = steps / 16 % 6

    /** Takes the [frames] stereo frames (LRLR) heard at [time] seconds, at [rate] a second; none when nothing plays. */
    fun update(pcm: FloatArray, frames: Int, rate: Int, time: Float) {
        if (last < 0 || time < last) {
            last = time
            lastStep = time
        }
        val dt = min(time - last, 0.5f)
        last = time
        // The bass: what is left under about 200 Hz.
        val keep = exp(-2 * PI.toFloat() * 200 / max(rate, 8000))
        var bass = 0f
        var all = 0f
        for (i in 0 until frames) {
            val s = (pcm[2 * i] + pcm[2 * i + 1]) / 2
            low = keep * low + (1 - keep) * s
            bass += low * low
            all += s * s
        }
        bass = if (frames > 0) sqrt(bass / frames) else 0f
        all = if (frames > 0) sqrt(all / frames) else 0f
        // Both against what is usual for this song, as MilkDrop gives them: 1 is an ordinary moment.
        usual += (bass - usual) * (1 - exp(-dt / 4f))
        usualAll += (all - usualAll) * (1 - exp(-dt / 4f))
        lately += (bass - lately) * (1 - exp(-dt / 0.2f))
        val now = if (usual > 0.001f) bass / usual else 0f
        val smoothed = if (usual > 0.001f) lately / usual else 0f
        val volume = if (usualAll > 0.001f) all / usualAll else 0f

        val since = time - lastStep
        val beat = now > max(1.08f, smoothed * 1.12f) && since > 0.28f
        if (beat || since > 1.1f) {
            onBeat = beat
            lastStep = time
            steps++
        }
        flash = if (onBeat) max(0f, 1 - (time - lastStep) * 2.8f) else 0f
        sweep += (0.20f + 0.45f * min(volume, 1.8f)) * dt
    }
}
