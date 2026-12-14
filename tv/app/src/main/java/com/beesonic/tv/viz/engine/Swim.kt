package com.beesonic.tv.viz.engine

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** How far the eye is from the screen's plane, in screen heights: the same as in fish.vert. */
const val EYE = 3f
/** The design's middle across: screens are laid out 1.7778 wide and 1 high, y from the top. */
const val MIDDLE = 0.8889f

/**
 * A fish's round: about ([x], [y]) on the screen, [reach] to each side and [deep] towards and away from us, [length]
 * long, going round [pace] radians a second. [beat] is how fast its tail goes, [sway] how far.
 */
class Swimmer(
    val model: String, val x: Float, val y: Float, val reach: Float, val deep: Float, val length: Float,
    val pace: Float, val phase: Float, val beat: Float, val sway: Float,
)

/** Where a fish is: on the screen ([x], [y]), [z] behind it, and how it is turned. */
class Pose {
    var x = 0f
    var y = 0f
    var z = 0f
    var yaw = 0f
    var pitch = 0f
}

fun pose(s: Swimmer, time: Float, into: Pose): Pose {
    // Not a steady circle: it lingers and hurries.
    val a = time * s.pace + s.phase + 0.35f * sin(time * s.pace * 1.7f + s.phase * 2)
    into.x = s.x + s.reach * sin(a)
    into.y = s.y + 0.030f * sin(a * 2 + s.phase) + 0.008f * sin(time * 1.3f + s.phase)
    into.z = s.deep * cos(a)
    // It heads where it goes. Depth is eased: a fish seen side on shows more than one swimming straight at us.
    val across = s.reach * cos(a)
    val away = -s.deep * sin(a) * 0.45f
    into.yaw = atan2(away, across)
    val rising = -0.060f * cos(a * 2 + s.phase)
    into.pitch = atan2(rising, hypot(across, away) + 0.05f) * 0.45f
    return into
}

/** How wide the fish is drawn at most, in design units, where it is now. */
fun halfWidth(s: Swimmer, pose: Pose): Float = s.length / 2 * (abs(cos(pose.yaw)) + 0.3f) * EYE / (EYE + pose.z)

/**
 * The planted tank's five, round the cover and the words (which fill 0.72 to 1.23 across): three to the left of them,
 * two to the right.
 */
val AQUARIUM_FISH = listOf(
    Swimmer("angelfish", 0.37f, 0.25f, 0.16f, 0.40f, 0.21f, 0.17f, 0.4f, 4.0f, 0.10f),
    Swimmer("goldfish", 0.39f, 0.53f, 0.14f, 0.35f, 0.21f, 0.12f, 2.6f, 5.0f, 0.14f),
    Swimmer("koi", 0.38f, 0.78f, 0.15f, 0.30f, 0.28f, 0.14f, 4.4f, 5.0f, 0.16f),
    Swimmer("betta", 1.50f, 0.22f, 0.12f, 0.35f, 0.23f, 0.11f, 1.5f, 3.2f, 0.18f),
    Swimmer("arowana", 1.53f, 0.61f, 0.08f, 0.40f, 0.34f, 0.13f, 5.3f, 4.2f, 0.12f),
)
