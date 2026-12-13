package com.beesonic.tv.viz

import android.content.Context
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/*
 * The story preset: a journey through illustrated scenes (forest, city, clouds, kaleidoscope...), one after another as
 * the song goes, each a few lyric lines long. The scenes are art in assets/story (made by tools/story_pack.py from
 * tv/story): four silhouette layers in one picture, far / mid / near / front in R / G / B / A. The preset lays them over
 * each other at their depths, in tones of the cover's colours, and moves between them; this director tells it where it is.
 *
 * Images:
 *   storya, storyb  the scenes, by turns: the one on now in one, the next (or, while it comes in, the one before) in the other
 *   storyline0..2   the lines on the screen, as songlyric (letters red, their order in green as a share of red)
 *   storyactors     actors that cross a scene (a wolf, birds...): 1024x1024, four 512x512 cells in each channel
 *
 * Values: song4..song9 (the accent and deep colour for other presets) are the cover's main and second colour, from
 * [storyTones]; and after song1..song16 (see Song.kt):
 *   song17  the slot the scene on now is in: 0 storya, 1 storyb
 *   song18  how it comes in: 0 it is in, 1 dolly, 2 pan down, 3 pan up, 4 pan right, 5 kaleidoscope, 6 cut; plus how far
 *           it has come, as a share under one
 *   song19  how far the camera has scrolled, in screens: down (or up) in a scene that repeats up and down, else right
 *   song20  its look: sky (0 none, 1 dusk, 2 night) + 4 moon + 8 rain + 16 second tone + 32 lit windows + 64 kaleidoscope
 *           + 128 x fog (0..3)
 *   song21  the look of the scene before (while the new one comes in)
 *   song22..24  the camera on the scene: zoom, pan x, pan y
 *   song25..27  the camera on the scene before
 *   song28  the actor crossing: its cell (0..15) + 16 x path (0 run, 1 fly) + 32 x size (twentieths of the screen's height)
 *           + 640 when it has two frames (the next cell is the second), shown by turns
 *   song29  how far it has crossed, 0..1; -1 when none is
 *   song30..35  the lines in storyline0..2, two values each: [packPlace] (where it was written: the screen place less the
 *               scroll) and [packSize] (its width and how long it has been there); 0 when it does not show
 *   song20 also has + 512 when the scene repeats up and down (a scene the camera goes down or up through)
 */

const val STORY_A = "storya"
const val STORY_B = "storyb"
const val STORY_ACTORS = "storyactors"
/** The lines on the screen: up to three at once, each line in the one its place among the song's lines gives. */
val STORY_LINES = listOf("storyline0", "storyline1", "storyline2")

/**
 * A line's centre in one value: x and y each in 400ths, from -2 to about 8. It is where the line was written on the
 * world, which does not move; the camera's scroll (song19) is sent apart, exact, so lines glide rather than step.
 */
fun packPlace(x: Float, y: Float): Float =
    (Math.round((x + 2f).coerceIn(0f, 10f) * 400).coerceAtMost(4095) * 4096 + Math.round((y + 2f).coerceIn(0f, 10f) * 400).coerceAtMost(4095)).toFloat()

/**
 * A line's width (thousandths of the screen's) and how long it has been there (hundredths of a second, from -1); or,
 * for a line going out ([out] under 1), how much of it is left: 4001 and up, in 94ths gone.
 */
fun packSize(width: Float, seconds: Float, out: Float = 1f): Float {
    val time = if (out < 1f) 4001 + Math.round((1f - out.coerceIn(0f, 1f)) * 94) else Math.round((seconds.coerceIn(-1f, 39f) + 1f) * 100)
    return (Math.round(width.coerceIn(0f, 1f) * 1000) * 4096 + time).toFloat()
}

/** A scene as tools/story_pack.py describes it in assets/story/scenes.json. */
class StoryScene(
    val name: String,
    val file: String,
    val start: Boolean,
    val tone: Int,
    val sky: Int,
    val moon: Boolean,
    val rain: Boolean,
    val fog: Float,
    val glow: Boolean,
    val kaleido: Boolean,
    val move: String,
    val text: List<String>,
    val actors: List<String>,
    val enter: List<String>,
    val next: List<String>,
) {
    /** song20 / song21. */
    val look: Int get() = sky + (if (moon) 4 else 0) + (if (rain) 8 else 0) + tone * 16 + (if (glow) 32 else 0) +
        (if (kaleido) 64 else 0) + 128 * (fog * 3).toInt().coerceIn(0, 3) + (if (move == "sink" || move == "rise") 512 else 0)
}

/** An actor: its first cell in the atlas, and how many frames it has there (two: it flaps as it goes). */
class StoryActor(val name: String, val index: Int, val path: String, val speed: Float, val size: Float, val frames: Int = 1)

/** Every scene and actor there is. */
class StoryBook(val sceneWidth: Int, val sceneHeight: Int, val atlas: Int, val actorsFile: String, val scenes: List<StoryScene>, val actors: List<StoryActor>) {
    fun scene(name: String) = scenes.indexOfFirst { it.name == name }

    companion object {
        fun parse(json: String): StoryBook {
            val o = JSONObject(json)
            fun list(a: org.json.JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
            val scenes = o.getJSONArray("scenes").let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.map { s ->
                    StoryScene(
                        s.getString("name"), s.getString("file"), s.optBoolean("start"),
                        if (s.optString("tone") == "second") 1 else 0,
                        when (s.optString("sky", "dusk")) { "none" -> 0; "night" -> 2; else -> 1 },
                        s.optBoolean("moon"), s.optBoolean("rain"), s.optDouble("fog", 0.0).toFloat(), s.optBoolean("glow"),
                        s.optBoolean("kaleido"), s.optString("move", "drift"), list(s.optJSONArray("text")).ifEmpty { listOf("centre") },
                        list(s.optJSONArray("actors")), list(s.optJSONArray("enter")).ifEmpty { listOf("cut") }, list(s.optJSONArray("next")),
                    )
                }
            }
            val actors = o.optJSONArray("actors").let { a ->
                (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map {
                    StoryActor(it.getString("name"), it.getInt("index"), it.optString("path", "fly"), it.optDouble("speed", 0.08).toFloat(), it.optDouble("size", 0.4).toFloat(), it.optInt("frames", 1))
                }
            }
            return StoryBook(o.getInt("sceneWidth"), o.getInt("sceneHeight"), o.getInt("atlas"), o.getString("actorsFile"), scenes, actors)
        }

        @Volatile private var loaded: StoryBook? = null

        /** assets/story/scenes.json, read once; null when there is none. */
        fun of(context: Context): StoryBook? = loaded ?: runCatching {
            parse(context.assets.open("story/scenes.json").use { String(it.readBytes()) })
        }.getOrNull()?.also { loaded = it }
    }
}

/** How a scene comes in, as song18 says it. */
fun enterKind(name: String) = when (name) {
    "dolly" -> 1; "pan-down" -> 2; "pan-up" -> 3; "pan-right" -> 4; "kaleido" -> 5; else -> 6
}

/** How long each way of coming in takes. */
fun enterMs(kind: Int): Long = when (kind) { 1 -> 2600; 2, 3, 4 -> 3200; 5 -> 2400; 6 -> 600; else -> 0 }

/** A scene's time in the song: from [startMs] (when it starts coming in) to [endMs]. */
class Segment(val scene: Int, val startMs: Long, val endMs: Long, val enter: Int, val actor: Int, val actorAtMs: Long)

/** Where a lyric line goes: its centre and width on the screen, and how its rows line up. */
class Placement(val x: Float, val y: Float, val width: Float, val align: Align, val huge: Boolean)

private val PLACES = mapOf(
    "centre" to Placement(0.5f, 0.46f, 0.62f, Align.CENTRE, false),
    "upper-left" to Placement(0.34f, 0.27f, 0.58f, Align.LEFT, false),
    "lower" to Placement(0.5f, 0.72f, 0.62f, Align.CENTRE, false),
    "right" to Placement(0.64f, 0.5f, 0.58f, Align.RIGHT, false),
    "huge" to Placement(0.5f, 0.5f, 0.96f, Align.CENTRE, true),
)

/** The three places across a line written down the screen goes, by turns: left, middle, right. */
private val DOWN = listOf(
    Placement(0.36f, 0f, 0.58f, Align.LEFT, false),
    Placement(0.5f, 0f, 0.62f, Align.CENTRE, false),
    Placement(0.62f, 0f, 0.58f, Align.RIGHT, false),
)

/** Whether a scene's lines are written on along the camera (down, up or to the right), staying where they were put. */
fun scrolls(move: String) = move == "sink" || move == "rise" || move == "right"

/** A still scene's camera at [seconds] into it: zoom, pan x, pan y (texture widths and heights, at the near layer's depth). */
fun storyCamera(move: String, seconds: Float, seed: Float): FloatArray {
    val t = seconds.coerceAtLeast(0f)
    val wobble = 0.012f * sin(t * 0.11f + seed * 6.28f)
    return when (move) {
        "push" -> floatArrayOf(min(0.2f, t * 0.007f), wobble, 0f)
        else -> floatArrayOf(0.03f + 0.015f * sin(t * 0.07f), 0.03f * sin(t * 0.05f + seed * 6f), 0.02f * sin(t * 0.07f + seed * 3f))
    }
}

private fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/**
 * A line written on the world of a scrolling scene: where it is in that world (screen widths and heights from where the
 * scene began; the camera's scroll takes it to the screen), and the scroll the camera starts from and goes to when it
 * comes.
 */
class Written(val index: Int, val startMs: Long, val x: Float, val y: Float, val place: Placement, val from: Float, val to: Float)

/**
 * The song's journey: which scene is on when, how each comes in, who crosses it, and where its lines go. Made once a
 * song, from its seed and its lines; the same song takes the same journey each time.
 *
 * In a still scene each line shows alone, in one of the places the scene allows. In a scrolling one each line is
 * written below (above, to the right of) the one before and stays there; the camera moves on to it as it is sung, so the
 * lines before go up (down, left) and out of the picture.
 */
class StoryPlan(val book: StoryBook, val seed: Float, private val lines: List<Lyric>, durationMs: Long) {
    private val random = java.util.Random((seed * 1e9).toLong())
    val segments: List<Segment> = plan(lines, if (durationMs > 0) durationMs else 600_000L)
    /** Each line with words, by its index: its place among them (so three in a row never share a texture). */
    private val order = HashMap<Int, Int>().also { m -> var n = 0; lines.forEachIndexed { i, l -> if (l.text.isNotBlank()) m[i] = n++ } }
    /** The lines written on each scrolling segment, in order. */
    private val written: List<List<Written>> = segments.map(::write)
    private val places = HashMap<Int, Placement>()

    private fun plan(lines: List<Lyric>, durationMs: Long): List<Segment> {
        if (book.scenes.isEmpty()) return emptyList()
        // Scenes change on a line, every three to five lines, at least seven seconds apart; and every eighteen seconds where
        // nobody sings for long.
        val bounds = mutableListOf(0L)
        var count = 0
        var every = 3 + random.nextInt(3)
        for (line in lines) {
            if (line.text.isBlank()) continue
            count++
            if (count > every && line.startMs - bounds.last() >= MIN_SCENE_MS) {
                bounds.add(line.startMs); count = 1; every = 3 + random.nextInt(3)
            }
        }
        val filled = mutableListOf<Long>()
        (bounds + durationMs).zipWithNext().forEach { (a, b) ->
            filled.add(a)
            if (b - a > LONG_GAP_MS) {
                val parts = ((b - a) / QUIET_SCENE_MS).toInt().coerceAtLeast(2)
                for (k in 1 until parts) filled.add(a + (b - a) * k / parts)
            }
        }
        val starts = book.scenes.indices.filter { book.scenes[it].start }.ifEmpty { listOf(0) }
        var scene = starts[random.nextInt(starts.size)]
        var before = -1
        return filled.mapIndexed { i, at ->
            val enter: Int
            if (i == 0) enter = 0 else {
                val choices = book.scenes[scene].next.map(book::scene).filter { it >= 0 }
                val fresh = choices.filter { it != before }.ifEmpty { choices }.ifEmpty { book.scenes.indices.filter { it != scene } }.ifEmpty { listOf(scene) }
                before = scene
                scene = fresh[random.nextInt(fresh.size)]
                val ways = book.scenes[scene].enter
                enter = enterKind(ways[random.nextInt(ways.size)])
            }
            val end = filled.getOrElse(i + 1) { durationMs }
            val names = book.scenes[scene].actors
            val actor = if (names.isNotEmpty() && random.nextFloat() < 0.75f) book.actors.indexOfFirst { it.name == names[random.nextInt(names.size)] } else -1
            val actorAt = at + enterMs(enter) + (random.nextFloat() * 0.4f * (end - at)).toLong()
            Segment(scene, at, end, enter, actor, actorAt)
        }
    }

    /** Lays the lines of a scrolling segment on its world, and the camera's way along them. */
    private fun write(segment: Segment): List<Written> {
        val move = book.scenes[segment.scene].move
        if (!scrolls(move)) return emptyList()
        val out = ArrayList<Written>()
        val pick = java.util.Random((seed * 1e9).toLong() * 7 + segment.startMs)
        lines.forEachIndexed { index, line ->
            if (line.text.isBlank() || line.startMs < segment.startMs || line.startMs >= segment.endMs) return@forEachIndexed
            val last = out.lastOrNull()
            val from = if (last == null) DRIFT * (line.startMs - segment.startMs) / 1000f else scrollAt(last, line.startMs)
            when (move) {
                "right" -> {
                    // Each line to the right of the one before, up or down by turns; the camera brings it to the middle.
                    val x = maxOf((last?.x ?: -1f) + 0.64f, from + 0.5f)
                    val y = if (pick.nextBoolean()) 0.36f else 0.62f
                    out.add(Written(index, line.startMs, x, y, Placement(0f, 0f, 0.56f, Align.CENTRE, false), from, x - 0.5f))
                }
                else -> {
                    // Each line under (over) the one before, left, middle or right; the camera brings it to two thirds down.
                    val down = move == "sink"
                    val y = if (down) maxOf((last?.y ?: -1f) + ROW, from + 0.62f) else minOf((last?.y ?: 2f) - ROW, from + 0.38f)
                    val place = DOWN[pick.nextInt(DOWN.size)]
                    out.add(Written(index, line.startMs, place.x, y, place, from, if (down) y - 0.62f else y - 0.38f))
                }
            }
        }
        return out
    }

    /** The camera's scroll at [ms], after line [w] came: on to it in a second and a half, then drifting on slowly. */
    private fun scrollAt(w: Written, ms: Long): Float {
        val t = (ms - w.startMs) / 1000f
        val sign = if (w.to >= w.from) 1f else -1f
        return w.from + (w.to - w.from) * ease(t / SCROLL_S) + sign * DRIFT * (t - SCROLL_S).coerceAtLeast(0f)
    }

    /** The scroll of segment [i] at [ms]. */
    private fun scroll(i: Int, ms: Long): Float {
        val list = written[i]
        val last = list.lastOrNull { it.startMs <= ms } ?: return DRIFT * (ms - segments[i].startMs).coerceAtLeast(0) / 1000f *
            (if (book.scenes[segments[i].scene].move == "rise") -1f else 1f)
        return scrollAt(last, ms)
    }

    /** Segment [i]'s camera at [ms]: zoom, pan x, pan y. */
    private fun camera(i: Int, ms: Long): FloatArray {
        val s = segments[i]
        val move = book.scenes[s.scene].move
        val t = (ms - s.startMs) / 1000f
        if (!scrolls(move)) return storyCamera(move, t, seed)
        val sc = scroll(i, ms)
        val wobble = 0.01f * sin(t * 0.13f + seed * 6.28f)
        // The pan is in the scene picture's widths and heights; the picture is as wide as the screen and a little taller.
        return if (move == "right") floatArrayOf(0.03f, sc, wobble) else floatArrayOf(0.03f, wobble, sc * SCREEN_TO_SCENE)
    }

    /** The segment on at [positionMs]. */
    fun segmentAt(positionMs: Long): Int {
        var found = 0
        for (i in segments.indices) if (segments[i].startMs <= positionMs) found = i
        return found
    }

    /**
     * The scenes storya and storyb should hold at [positionMs] (indices in the book, -1 for none): the scene on now in its
     * slot (segments take the slots by turns); in the other, the scene before while it is still going out, else the next.
     */
    fun slots(positionMs: Long): IntArray {
        val out = intArrayOf(-1, -1)
        if (segments.isEmpty()) return out
        val i = segmentAt(positionMs)
        val s = segments[i]
        out[i % 2] = s.scene
        val other = if (i > 0 && positionMs - s.startMs < enterMs(s.enter)) i - 1 else i + 1
        segments.getOrNull(other)?.let { out[other % 2] = it.scene }
        return out
    }

    /** The line texture (storyline0..2) line [index] is drawn in; -1 for a line without words. */
    fun slotOf(index: Int): Int = order[index]?.rem(STORY_LINES.size) ?: -1

    /** How line [index] lines up its rows. */
    fun align(index: Int): Align {
        val i = lines.getOrNull(index)?.let { segmentAt(it.startMs) } ?: return Align.CENTRE
        return written.getOrNull(i)?.firstOrNull { it.index == index }?.place?.align ?: placement(index).align
    }

    /** Where line [index] goes in a still scene, chosen once from what its scene allows. */
    fun placement(index: Int): Placement = synchronized(places) {
        places.getOrPut(index) {
            val line = lines.getOrNull(index) ?: return@getOrPut PLACES.getValue("centre")
            val segment = segments.getOrNull(segmentAt(line.startMs)) ?: return@getOrPut PLACES.getValue("centre")
            val allowed = book.scenes[segment.scene].text
            val pick = java.util.Random((seed * 1e9).toLong() * 31 + index)
            val huge = storyHuge(Lettering.STORY.capitals(line.text))
            val name = if (huge && "huge" in allowed && pick.nextFloat() < 0.7f) "huge"
                else allowed.filter { it != "huge" }.ifEmpty { listOf("centre") }.let { it[pick.nextInt(it.size)] }
            PLACES.getValue(name)
        }
    }

    /**
     * song17..song35 at [positionMs]. [ring] says which line each of storyline0..2 holds now (by index; -1 none): a line
     * shows only once its texture holds it.
     */
    fun vars(positionMs: Long, ring: IntArray?, out: FloatArray) {
        if (segments.isEmpty() || out.size < SONG_VARS) return
        val i = segmentAt(positionMs)
        val s = segments[i]
        val scene = book.scenes[s.scene]
        val into = positionMs - s.startMs
        val coming = i > 0 && into < enterMs(s.enter)
        out[16] = (i % 2).toFloat()
        // How it comes in and how far, in one value: the way, plus the share done (under one).
        out[17] = if (coming) s.enter + (into.toFloat() / enterMs(s.enter)).coerceIn(0f, 1f) * 0.999f else 0f
        out[18] = if (scrolls(scene.move)) scroll(i, positionMs) else 0f
        out[19] = scene.look.toFloat()
        out[20] = (if (coming) book.scenes[segments[i - 1].scene] else scene).look.toFloat()
        val camera = camera(i, positionMs)
        camera.copyInto(out, 21)
        (if (coming) camera(i - 1, positionMs) else camera).copyInto(out, 24)
        val actor = book.actors.getOrNull(s.actor)
        val crossMs = if (actor != null) (1.4f / actor.speed.coerceAtLeast(0.01f) * 1000).toLong() else 1
        val crossed = (positionMs - s.actorAtMs).toFloat() / crossMs
        if (actor != null && crossed in 0f..1f && positionMs < s.endMs) {
            out[27] = (actor.index + 16 * (if (actor.path == "run") 0 else 1) + 32 * (actor.size * 20).toInt().coerceIn(1, 19) +
                (if (actor.frames > 1) 640 else 0)).toFloat()
            out[28] = crossed
        } else {
            out[27] = 0f
            out[28] = -1f
        }
        for (k in 0 until STORY_LINES.size) { out[29 + 2 * k] = 0f; out[30 + 2 * k] = 0f }
        fun show(index: Int, x: Float, y: Float, width: Float, startMs: Long, left: Float = 1f) {
            val slot = slotOf(index)
            if (slot < 0 || ring?.getOrNull(slot) != index) return
            out[29 + 2 * slot] = packPlace(x, y)
            out[30 + 2 * slot] = packSize(width, (positionMs - startMs) / 1000f, left)
        }
        if (scrolls(scene.move)) {
            // The last three lines written here, where they were written; the preset takes the scroll off.
            written[i].filter { it.startMs <= positionMs }.takeLast(STORY_LINES.size).forEach { w ->
                if (scene.move == "right") show(w.index, w.x, w.y, w.place.width, w.startMs)
                else show(w.index, w.place.x, w.y, w.place.width, w.startMs)
            }
        } else {
            // The line being sung (or the last, a little after it), alone, standing still.
            val index = lines.indices.lastOrNull { lines[it].startMs <= positionMs && lines[it].text.isNotBlank() } ?: return
            val line = lines[index]
            if (line.startMs < s.startMs) return
            // The line before goes out as this one comes in, rather than leaving the screen empty for a moment.
            val gone = positionMs - line.startMs
            val before = (index - 1 downTo 0).firstOrNull { lines[it].text.isNotBlank() }
            if (before != null && gone < OUT_MS && lines[before].startMs >= s.startMs && line.startMs - lines[before].startMs < LAST_MS + 2_000) {
                val place = placement(before)
                show(before, place.x, place.y, place.width, lines[before].startMs, 1f - gone.toFloat() / OUT_MS)
            }
            val next = lines.getOrNull(index + 1)
            val until = when {
                next == null -> line.startMs + LAST_MS
                next.text.isBlank() -> minOf(next.startMs + 1_500, line.startMs + LAST_MS.coerceAtLeast(next.startMs - line.startMs))
                else -> next.startMs
            }
            if (positionMs >= until) return
            val place = placement(index)
            show(index, place.x, place.y, place.width, line.startMs)
        }
    }

    companion object {
        /** How far apart lines written down the screen are, in screen heights. */
        const val ROW = 0.27f
        /** How long the camera takes to come to a new line, and how fast it drifts on after (screens a second). */
        const val SCROLL_S = 1.5f
        const val DRIFT = 0.006f
        /** How long a line takes to go out as the next comes in, in a still scene. */
        const val OUT_MS = 350L
        /** How long the last line stays. */
        const val LAST_MS = 6_000L
        /** Screen heights in scene-picture heights: the picture is as wide as the screen, so 1.5/1.777 as tall. */
        const val SCREEN_TO_SCENE = 0.844f
        const val MIN_SCENE_MS = 7_000L
        const val LONG_GAP_MS = 26_000L
        const val QUIET_SCENE_MS = 18_000L
    }
}

/** A scene from the app's assets as the image [slot] (storya or storyb). */
fun sceneImage(context: Context, book: StoryBook, scene: Int, slot: String): SongImage =
    rawImage(context, book.scenes[scene].file, slot, book.sceneWidth, book.sceneHeight)

fun actorsImage(context: Context, book: StoryBook): SongImage = rawImage(context, book.actorsFile, STORY_ACTORS, book.atlas, book.atlas)

private fun rawImage(context: Context, file: String, name: String, width: Int, height: Int): SongImage {
    val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
    runCatching {
        InflaterInputStream(context.assets.open(file)).use { input ->
            val chunk = ByteArray(64 * 1024)
            while (buffer.hasRemaining()) {
                val n = input.read(chunk, 0, min(chunk.size, buffer.remaining()))
                if (n < 0) break
                buffer.put(chunk, 0, n)
            }
        }
    }
    buffer.rewind()
    return SongImage(name, width, height, buffer)
}

/** An empty image of the size the real one will have: a preset finds its images when it loads, and keeps them. */
fun blankImage(name: String, width: Int, height: Int): SongImage =
    SongImage(name, width, height, ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder()), blank = true)

/**
 * The story's colours from the cover's main [colours] (most used first): the main one and the one most unlike it in hue
 * (or the main one turned half way round the wheel when the cover has only one), both brought to the middle lightness and
 * a calm saturation, as flat illustrations are painted; then the letters' cream and the windows' light.
 */
fun storyTones(colours: List<Int>): IntArray {
    val main = colours.firstOrNull() ?: 0xFF2E6B6B.toInt()
    val (h, s, _) = hsl(main)
    val second = colours.drop(1).maxByOrNull { hueGap(hsl(it)[0], h) }?.takeIf { hueGap(hsl(it)[0], h) > 50f }
        ?.let { hsl(it) } ?: floatArrayOf((h + 165f) % 360f, s, 0.4f)
    fun calm(c: FloatArray) = rgb(c[0], c[1].coerceIn(0.32f, 0.6f), 0.4f)
    return intArrayOf(calm(floatArrayOf(h, s, 0.4f)), calm(second), 0xFFF0E8D2.toInt(), 0xFFF6EFD8.toInt())
}

private fun hueGap(a: Float, b: Float) = abs(a - b).let { min(it, 360f - it) }

/** Hue (degrees), saturation and lightness, 0..1; by hand, so plain JVM tests can run it. */
fun hsl(c: Int): FloatArray {
    val r = (c shr 16 and 0xff) / 255f
    val g = (c shr 8 and 0xff) / 255f
    val b = (c and 0xff) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2
    if (max == min) return floatArrayOf(0f, 0f, l)
    val d = max - min
    val s = if (l > 0.5f) d / (2 - max - min) else d / (max + min)
    val h = when (max) {
        r -> (g - b) / d + (if (g < b) 6 else 0)
        g -> (b - r) / d + 2
        else -> (r - g) / d + 4
    } * 60f
    return floatArrayOf(h, s, l)
}

fun rgb(h: Float, s: Float, l: Float): Int {
    fun f(n: Int): Int {
        val k = (n + h / 30f) % 12f
        val a = s * min(l, 1 - l)
        val v = l - a * maxOf(-1f, minOf(k - 3, 9 - k, 1f))
        return (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
    }
    return (0xff shl 24) or (f(0) shl 16) or (f(8) shl 8) or f(4)
}

