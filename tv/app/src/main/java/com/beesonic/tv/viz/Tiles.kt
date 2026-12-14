package com.beesonic.tv.viz

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * The tiled floor preset: a glazed floor of rectangles seen from above, with things lying on it. Each line of the song is
 * on a tile of its own, sized to it; the camera slides up, down, left or right from one to the next and zooms to fit it.
 *
 * The floor is laid out once for the song, in square cells, every tile a rectangle of whole cells. The shader gets the
 * part round the camera as two small pictures read by the cell (point sampled, repeated every TILE_MAP cells):
 *   tilemap    red, green, blue = the tile's colour; alpha = 16 x the sides of the cell that are its tile's edge
 *              (1 left, 2 right, 4 top, 8 bottom) + 8
 *   tileitems  what lies on the cell: red = 1 + picture + 16 x (size in cells - 2), 0 nothing;
 *              green, blue = 128 + cells from the thing's middle, across and down; alpha = its turn
 *   tileart    the things, TILE_ITEMS in a 4 x 4 sheet with alpha (tools/tiles_pack.py)
 *   tileline0..2  the words of a tile, the middle of the picture having the tile's shape (textBox)
 *
 * Values: song17, song18 the camera over the floor, in cells (mod TILE_MAP); song19 the cells across the screen;
 * song20..23, 24..27, 28..31 for each of tileline0..2: its tile's middle from the camera (across, down), its width
 * (0: none; below 0: dark letters) and height.
 */

const val TILE_MAP_NAME = "tilemap"
const val TILE_ITEMS_NAME = "tileitems"
const val TILE_ART = "tileart"
val TILE_LINES = listOf("tileline0", "tileline1", "tileline2")
const val TILE_MAP = 128
const val TILE_ART_SIZE = 1024

/** The size in cells of each thing on the sheet, in the sheet's order (rows of four). */
val TILE_ITEMS = intArrayOf(
    3, 6, 8, 2, // slippers, round rug, carpet, duck
    3, 3, 3, 4, // toy car, blocks, sunglasses, teddy bear
    3, 2, 3, 3, // beach ball, mug, headphones, sneakers
    3, 3, 4, 3, // book, record, cat, robot
)

/** A tile: its corner and size, in cells. */
class Tile(val x: Int, val y: Int, val w: Int, val h: Int) {
    val cx get() = x + w / 2f
    val cy get() = y + h / 2f
    fun touches(o: Tile, margin: Int) =
        x < o.x + o.w + margin && o.x < x + w + margin && y < o.y + o.h + margin && o.y < y + h + margin
}

/** One stop of the camera: its tile, the words on it (none in a break) and its colour. */
class TileStop(val startMs: Long, val text: String, val under: String, val tile: Tile, val colour: Int)

/** Something lying on the floor: its picture, its middle cell, its size in cells and turn (0..255). */
class TileThing(val picture: Int, val x: Int, val y: Int, val size: Int, val turn: Int) {
    /** How many cells from its middle it may cover, turned and with its shadow. */
    val reach get() = (size * 3 + 3) / 4
}

class Camera(val x: Float, val y: Float, val view: Float)

/** The floor's colours, from the cover's: muted, warm neutrals, the cover's hues and what goes opposite them. */
class TilePalette(val colours: IntArray, val weights: IntArray) {
    /** Those a tile with words may have: strong enough to stand out. */
    val feature = intArrayOf(MAIN, COMPLEMENT, CREAM, DEEP, SUN, INK, SECOND)

    companion object {
        const val CREAM = 0
        const val PALE = 1
        const val MIST = 2
        const val MAIN = 3
        const val SECOND = 4
        const val COMPLEMENT = 5
        const val SUN = 6
        const val DEEP = 7
        const val INK = 8

        fun from(cover: List<Int>, seed: Float): TilePalette {
            val tones = cover.map(::oklch).filter { it[1] > 0.04f && it[0] in 0.2f..0.93f }
            // A grey cover gets one of a few hues that are easy on the eye: terracotta, teal, blue, ochre.
            val main = tones.firstOrNull()?.get(2) ?: floatArrayOf(40f, 195f, 255f, 80f)[(seed * 4).toInt().coerceIn(0, 3)]
            val second = tones.firstOrNull { apart(it[2], main) > 40f }?.get(2) ?: (main + 40f)
            val colours = intArrayOf(
                srgb(0.93f, 0.020f, 85f),
                srgb(0.85f, 0.040f, main),
                srgb(0.81f, 0.035f, main + 180f),
                srgb(0.62f, 0.125f, main),
                srgb(0.72f, 0.105f, second),
                srgb(0.57f, 0.110f, main + 180f),
                srgb(0.83f, 0.125f, if (apart(main, 85f) < 40f) main + 150f else 85f),
                srgb(0.43f, 0.095f, main),
                srgb(0.27f, 0.030f, main),
            )
            return TilePalette(colours, intArrayOf(22, 15, 10, 13, 9, 9, 7, 9, 6))
        }

        private fun apart(a: Float, b: Float) = abs(((a - b) % 360f + 540f) % 360f - 180f)

        /** Lightness, chroma and hue (degrees) of [colour], as OKLab has them: even to the eye. */
        fun oklch(colour: Int): FloatArray {
            fun linear(v: Int) = (v / 255f).let { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).pow(2.4f) }
            val r = linear(colour shr 16 and 0xff)
            val g = linear(colour shr 8 and 0xff)
            val b = linear(colour and 0xff)
            val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
            val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
            val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
            val light = 0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s
            val a = 1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s
            val bb = 0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s
            val hue = (kotlin.math.atan2(bb, a) * 180 / PI.toFloat() + 360f) % 360f
            return floatArrayOf(light, kotlin.math.hypot(a, bb), hue)
        }

        /** That colour as the screen has it; one it cannot show loses chroma until it can. */
        fun srgb(light: Float, chroma: Float, hue: Float): Int {
            val h = hue * PI.toFloat() / 180
            var c = chroma
            while (true) {
                val a = c * cos(h)
                val b = c * sin(h)
                val l = (light + 0.3963377774f * a + 0.2158037573f * b).pow(3)
                val m = (light - 0.1055613458f * a - 0.0638541728f * b).pow(3)
                val s = (light - 0.0894841775f * a - 1.2914855480f * b).pow(3)
                val rgb = floatArrayOf(
                    4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s,
                    -1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s,
                    -0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s,
                )
                if (c < 0.005f || rgb.all { it in -0.002f..1.002f }) {
                    val v = rgb.map {
                        val x = it.coerceIn(0f, 1f)
                        ((if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1 / 2.4f) - 0.055f) * 255).roundToInt()
                    }
                    return (0xff shl 24) or (v[0] shl 16) or (v[1] shl 8) or v[2]
                }
                c *= 0.92f
            }
        }

        /** Whether letters on [colour] are dark, else cream. */
        fun darkLetters(colour: Int) = oklch(colour)[0] > 0.66f
    }
}

/** The rows a tile's words are set in, by how many letters they are. */
private fun rowsFor(letters: Int) = if (letters <= 13) 1 else if (letters <= 32) 2 else 3

/** A tile's size in cells for [letters] letters. */
fun tileSize(letters: Int): Pair<Int, Int> {
    val rows = rowsFor(letters)
    val across = (letters + rows - 1) / rows
    return (across * 0.55f + 3.5f).roundToInt().coerceIn(7, 14) to rows * 2 + 2
}

/** The box in the middle of a LYRIC_W x LYRIC_H picture that has a [w] x [h] tile's shape: width, height. */
fun textBox(w: Int, h: Int): Pair<Int, Int> {
    val shape = w.toFloat() / h
    return if (shape > LYRIC_W.toFloat() / LYRIC_H) LYRIC_W to (LYRIC_W / shape).roundToInt()
    else (LYRIC_H * shape).roundToInt() to LYRIC_H
}

/** The song as a floor to walk over. */
class TilePlan(
    val palette: TilePalette,
    seed: Float,
    lines: List<Lyric>,
    durationMs: Long,
    title: String,
    artist: String,
) {
    private val random = java.util.Random((seed * 1_000_000).toLong() + 7)
    val stops: List<TileStop> = walk(lines, durationMs, title, artist)

    private val left = stops.minOf { it.tile.x } - MARGIN
    private val top = stops.minOf { it.tile.y } - MARGIN
    private val width = stops.maxOf { it.tile.x + it.tile.w } + MARGIN - left
    private val height = stops.maxOf { it.tile.y + it.tile.h } + MARGIN - top

    /** Which tile each cell is, and each tile's colour. */
    private val cells = IntArray(width * height) { -1 }
    private val tints = ArrayList<Int>()
    val things: List<TileThing>
    private val thingAt = IntArray(width * height) { -1 }

    init {
        lay()
        things = scatter()
    }

    private fun walk(lines: List<Lyric>, durationMs: Long, title: String, artist: String): List<TileStop> {
        val end = if (durationMs > 0) durationMs else 240_000L
        val sung = lines.filter { it.text.isNotBlank() }
        // When each stop begins and its words: the title, the lines, and breaks long enough to move on in.
        val times = mutableListOf(Triple(0L, title, artist))
        var at = QUIET_MS
        val first = sung.firstOrNull()?.startMs ?: end
        while (at < first - MIN_QUIET_MS) { times += Triple(at, "", ""); at += QUIET_MS }
        for ((i, line) in sung.withIndex()) {
            times += Triple(maxOf(line.startMs, MOVE_MS), line.text.trim(), "")
            val next = sung.getOrNull(i + 1)?.startMs ?: end
            val blank = lines.firstOrNull { it.startMs > line.startMs && it.startMs < next && it.text.isBlank() }
            var quiet = blank?.startMs ?: (line.startMs + LINE_MS)
            while (quiet < next - MIN_QUIET_MS) { times += Triple(quiet, "", ""); quiet += QUIET_MS }
        }
        val out = ArrayList<TileStop>()
        var came = -1
        var colour = -1
        for ((start, text, under) in times) {
            val (w, h) = if (text.isEmpty()) 8 to 6 else tileSize(text.length + if (under.isEmpty()) 0 else 6)
            val choice = palette.feature.filter { it != colour }
            colour = choice[random.nextInt(choice.size)]
            val before = out.lastOrNull()?.tile
            if (before == null) {
                out += TileStop(start, text, under, Tile(0, 0, w, h), palette.colours[colour])
                continue
            }
            // One of the four ways, not back where it came from, to the first that is free.
            val ways = (0..3).filter { came < 0 || it != (came xor 1) }.shuffled(random)
            var gap = 1 + random.nextInt(3)
            var next: Tile? = null
            while (next == null) {
                for (way in ways) {
                    val t = beside(before, way, w, h, gap)
                    if (out.none { it.tile.touches(t, 1) }) { next = t; came = way; break }
                }
                gap += 4
            }
            out += TileStop(start, text, under, next, palette.colours[colour])
        }
        return out
    }

    /** A [w] x [h] tile [gap] cells from [t]: 0 to the right, 1 left, 2 below, 3 above. */
    private fun beside(t: Tile, way: Int, w: Int, h: Int, gap: Int): Tile {
        val x = (t.cx - w / 2f).roundToInt()
        val y = (t.cy - h / 2f).roundToInt()
        return when (way) {
            0 -> Tile(t.x + t.w + gap, y, w, h)
            1 -> Tile(t.x - gap - w, y, w, h)
            2 -> Tile(x, t.y + t.h + gap, w, h)
            else -> Tile(x, t.y - gap - h, w, h)
        }
    }

    private fun free(x: Int, y: Int) = x in 0 until width && y in 0 until height && cells[y * width + x] < 0

    private fun put(t: Tile, colour: Int) {
        val n = tints.size
        // Each tile a shade of its own, as fired tiles are.
        val shade = 0.965f + random.nextFloat() * 0.07f
        fun channel(at: Int) = ((colour shr at and 0xff) * shade).roundToInt().coerceAtMost(255)
        tints += (0xff shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        for (y in t.y - top until t.y - top + t.h) for (x in t.x - left until t.x - left + t.w) cells[y * width + x] = n
    }

    /** The stops' tiles first, then the room between them with others, no two of a colour side by side. */
    private fun lay() {
        val used = ArrayList<Int>()
        for (stop in stops) { put(stop.tile, stop.colour); used += palette.colours.indexOf(stop.colour) }
        val total = palette.weights.sum()
        for (y in 0 until height) for (x in 0 until width) {
            if (!free(x, y)) continue
            var w = 1
            val wantW = SPANS[random.nextInt(SPANS.size)]
            val wantH = SPANS[random.nextInt(SPANS.size)]
            while (w < wantW && free(x + w, y)) w++
            var h = 1
            while (h < wantH && (x until x + w).all { free(it, y + h) }) h++
            val near = HashSet<Int>()
            fun look(cx: Int, cy: Int) {
                if (cx in 0 until width && cy in 0 until height) cells[cy * width + cx].let { if (it >= 0) near += used[it] }
            }
            for (i in x until x + w) { look(i, y - 1); look(i, y + h) }
            for (j in y until y + h) { look(x - 1, j); look(x + w, j) }
            var colour = 0
            for (attempt in 0..8) {
                var pick = random.nextInt(total)
                colour = 0
                while (pick >= palette.weights[colour]) pick -= palette.weights[colour++]
                if (colour !in near) break
            }
            put(Tile(x + left, y + top, w, h), palette.colours[colour])
            used += colour
        }
    }

    /** Things all over the floor, none on a tile with words or on another. */
    private fun scatter(): List<TileThing> {
        val out = ArrayList<TileThing>()
        var bag = emptyList<Int>()
        var taken = 0
        for (gy in 0 until height step SPREAD) for (gx in 0 until width step SPREAD) {
            if (taken == bag.size) { bag = TILE_ITEMS.indices.shuffled(random); taken = 0 }
            val picture = bag[taken]
            val size = TILE_ITEMS[picture]
            val turn = random.nextInt(256)
            for (attempt in 0..3) {
                val thing = TileThing(picture, left + gx + random.nextInt(SPREAD), top + gy + random.nextInt(SPREAD), size, turn)
                val r = thing.reach
                val box = Tile(thing.x - r, thing.y - r, r * 2 + 1, r * 2 + 1)
                val inside = box.x >= left && box.y >= top && box.x + box.w <= left + width && box.y + box.h <= top + height
                if (!inside || stops.any { it.text.isNotEmpty() && it.tile.touches(box, 0) }) continue
                val at = (box.y - top until box.y - top + box.h).flatMap { y ->
                    (box.x - left until box.x - left + box.w).map { y * width + it }
                }
                if (at.any { thingAt[it] >= 0 }) continue
                at.forEach { thingAt[it] = out.size }
                out += thing
                taken++
                break
            }
        }
        return out
    }

    /** When the camera sets off for stop [k]. */
    private fun setOff(k: Int): Long {
        if (k <= 0) return 0
        val room = stops[k].startMs - stops[k - 1].startMs
        return stops[k].startMs - minOf(EARLY_MS, (room * 0.4f).toLong())
    }

    /** The stop the camera is on, or on its way to, at [positionMs]. */
    fun stopAt(positionMs: Long): Int {
        var low = 0
        var high = stops.size - 1
        var found = 0
        while (low <= high) {
            val mid = (low + high) / 2
            if (setOff(mid) <= positionMs) { found = mid; low = mid + 1 } else high = mid - 1
        }
        return found
    }

    /** Whether the camera has arrived at stop [k] by [positionMs]. */
    fun arrived(k: Int, positionMs: Long) = positionMs - setOff(k) >= MOVE_MS

    /** Where the camera stands at stop [k], creeping closer while it waits. */
    private fun resting(k: Int, positionMs: Long): Camera {
        val t = stops[k].tile
        val view = maxOf(t.w / 0.64f, t.h * 16f / 9f / 0.68f)
        val since = ((positionMs - stops[k].startMs) / 7000f).coerceIn(0f, 1f)
        return Camera(t.cx, t.cy, view * (1 - 0.06f * since))
    }

    fun camera(positionMs: Long): Camera {
        val k = stopAt(positionMs)
        val to = resting(k, positionMs)
        if (k == 0) return to
        val room = if (k + 1 < stops.size) setOff(k + 1) - setOff(k) else MOVE_MS
        val move = minOf(MOVE_MS, maxOf(room, 1L))
        val x = ((positionMs - setOff(k)).toFloat() / move).coerceIn(0f, 1f)
        if (x >= 1) return to
        val e = x * x * x * (x * (x * 6 - 15) + 10)
        val from = resting(k - 1, positionMs)
        // Out a little on the way, then in.
        val view = (from.view + (to.view - from.view) * e) * (1 + 0.14f * sin(PI.toFloat() * e))
        return Camera(from.x + (to.x - from.x) * e, from.y + (to.y - from.y) * e, view)
    }

    /** song17..song31 at [positionMs]; a tile's words show once [ring] says their picture is there. */
    fun vars(positionMs: Long, ring: IntArray?, out: FloatArray) {
        val camera = camera(positionMs)
        val on = stopAt(positionMs)
        out[16] = wrap(camera.x)
        out[17] = wrap(camera.y)
        out[18] = camera.view
        for (slot in TILE_LINES.indices) {
            val k = ring?.getOrNull(slot) ?: -1
            val at = 19 + slot * 4
            val stop = stops.getOrNull(k)?.takeIf { it.text.isNotEmpty() && abs(k - on) <= 1 }
            out[at] = if (stop == null) 0f else stop.tile.cx - camera.x
            out[at + 1] = if (stop == null) 0f else stop.tile.cy - camera.y
            out[at + 2] = if (stop == null) 0f else stop.tile.w * (if (TilePalette.darkLetters(stop.colour)) -1f else 1f)
            out[at + 3] = stop?.tile?.h?.toFloat() ?: 0f
        }
    }

    /** tilemap and tileitems for the floor round ([cx], [cy]): the same cell is the same pixel wherever the middle is. */
    fun maps(cx: Float, cy: Float): List<SongImage> {
        val floorPixels = ByteArray(TILE_MAP * TILE_MAP * 4)
        val thingPixels = ByteArray(TILE_MAP * TILE_MAP * 4)
        val x0 = floor(cx).toInt() - TILE_MAP / 2
        val y0 = floor(cy).toInt() - TILE_MAP / 2
        for (wy in y0 until y0 + TILE_MAP) for (wx in x0 until x0 + TILE_MAP) {
            val at = (Math.floorMod(wy, TILE_MAP) * TILE_MAP + Math.floorMod(wx, TILE_MAP)) * 4
            val x = wx - left
            val y = wy - top
            if (x !in 0 until width || y !in 0 until height) continue
            val i = y * width + x
            val n = cells[i]
            val colour = tints[n]
            var sides = 0
            if (x == 0 || cells[i - 1] != n) sides += 1
            if (x == width - 1 || cells[i + 1] != n) sides += 2
            if (y == 0 || cells[i - width] != n) sides += 4
            if (y == height - 1 || cells[i + width] != n) sides += 8
            floorPixels[at] = (colour shr 16).toByte()
            floorPixels[at + 1] = (colour shr 8).toByte()
            floorPixels[at + 2] = colour.toByte()
            floorPixels[at + 3] = (sides * 16 + 8).toByte()
            val t = thingAt[i]
            if (t >= 0) {
                val thing = things[t]
                thingPixels[at] = (1 + thing.picture + 16 * (thing.size - 2)).toByte()
                thingPixels[at + 1] = (128 + wx - thing.x).toByte()
                thingPixels[at + 2] = (128 + wy - thing.y).toByte()
                thingPixels[at + 3] = thing.turn.toByte()
            }
        }
        fun image(name: String, bytes: ByteArray) = SongImage(
            name, TILE_MAP, TILE_MAP,
            ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() },
        )
        return listOf(image(TILE_MAP_NAME, floorPixels), image(TILE_ITEMS_NAME, thingPixels))
    }

    companion object {
        /** From one stop to the next, and how long before its line the camera sets off. */
        const val MOVE_MS = 850L
        private const val EARLY_MS = 600L
        private const val LINE_MS = 6000L
        private const val QUIET_MS = 6000L
        private const val MIN_QUIET_MS = 3500L
        /** Floor beyond the outermost stops: more than the camera ever sees. */
        private const val MARGIN = 24
        /** One thing for about each square of this many cells. */
        private const val SPREAD = 7
        private val SPANS = intArrayOf(2, 3, 3, 4, 4, 5, 7)

        private fun wrap(v: Float) = v - floor(v / TILE_MAP) * TILE_MAP
    }
}

/** The sheet of things, as tools/tiles_pack.py made it; blank when there is none. */
fun tileArt(context: android.content.Context): SongImage = runCatching {
    val options = android.graphics.BitmapFactory.Options().apply { inPremultiplied = false; inScaled = false }
    val bitmap = context.assets.open("tiles/items.png").use { android.graphics.BitmapFactory.decodeStream(it, null, options)!! }
    val buffer = ByteBuffer.allocateDirect(bitmap.width * bitmap.height * 4).order(ByteOrder.nativeOrder())
    bitmap.copyPixelsToBuffer(buffer)
    buffer.rewind()
    SongImage(TILE_ART, bitmap.width, bitmap.height, buffer).also { bitmap.recycle() }
}.getOrElse { blankImage(TILE_ART, TILE_ART_SIZE, TILE_ART_SIZE) }

/** A stop's words, set in the box of its tile's shape in the middle of the picture: red letters, blue their shadow. */
fun tileImage(stop: TileStop, lettering: Lettering, name: String): SongImage {
    val out = Bitmap.createBitmap(LYRIC_W, LYRIC_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    val (w, h) = textBox(stop.tile.w, stop.tile.h)
    canvas.translate((LYRIC_W - w) / 2f, (LYRIC_H - h) / 2f)
    val all = lettering.capitals(stop.text)
    val under = lettering.capitals(stop.under)
    if (all.isNotEmpty()) {
        val share = if (under.isEmpty()) 0.82f else 0.56f
        val (rows, size) = layout(lettering, all, w * 0.84f, h * share, 3, 260f, 90f)
        canvas.save()
        if (under.isNotEmpty()) canvas.translate(0f, -h * 0.11f)
        drawRows(canvas, lettering, all, rows, size, w, h, order = false)
        canvas.restore()
    }
    if (under.isNotEmpty()) {
        val (rows, size) = layout(lettering, under, w * 0.7f, h * 0.18f, 1, 90f)
        canvas.translate(0f, h * 0.27f)
        drawRows(canvas, lettering, under, rows, size, w, h, order = false)
    }
    return SongImage(name, LYRIC_W, LYRIC_H, pixels(out), blank = all.isEmpty())
}
