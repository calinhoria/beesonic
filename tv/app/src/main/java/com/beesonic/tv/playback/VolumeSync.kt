package com.beesonic.tv.playback

import kotlin.math.roundToInt

/**
 * Keeps the shared volume (0..100) and the TV's own volume (0..max steps) the same while the TV is playing: the slider on
 * another device moves the TV's volume, and the TV remote moves the slider.
 */
class VolumeSync(private val max: Int) {
    /** The shared volume in the last state from the server. */
    private var seen = 0
    /** The TV's step as last read or set. */
    private var step = 0
    /** Sent and not yet echoed back: an echo that arrives late must not undo a newer press on the remote. */
    private val sent = ArrayDeque<Int>()

    /** This TV starts playing: its level becomes the shared one, so nothing jumps. Returns what to send. */
    fun begin(shared: Int, current: Int): Int? {
        sent.clear()
        seen = shared
        step = current
        return percent(current).takeIf { it != shared }?.also { sent.add(it) }
    }

    /** The shared volume in a server state. Returns the step to set on the TV when another device changed it. */
    fun remote(shared: Int): Int? {
        if (shared == seen) return null
        seen = shared
        val echo = sent.indexOf(shared)
        if (echo >= 0) {
            repeat(echo + 1) { sent.removeFirst() }
            return null
        }
        sent.clear()
        step = (shared * max / 100f).roundToInt()
        return step
    }

    /** The TV's step now. Returns what to send when it was changed here. */
    fun local(current: Int): Int? {
        if (current == step) return null
        step = current
        return percent(current).also { sent.add(it) }
    }

    private fun percent(step: Int) = (step * 100f / max).roundToInt()
}
