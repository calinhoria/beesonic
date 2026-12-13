package com.beesonic.tv.viz

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/*
 * The kinetic typography preset: the words are the picture, with the cover moving inside them. Each word (short ones kept
 * together, at most [KINETIC_CHUNKS] pieces) is drawn into its own strip of one image; this director lays each line out
 * in a composition of its own and moves every piece: in one after another, out in a burst.
 *
 * Image: songwords, [KINETIC_CHUNKS] strips of 1024 x [STRIP_H], the piece centred in its strip: red = the letters,
 * green = the letters with their outline, blue = their shadow.
 *
 * Values: song4..song9 are the cover's main and second colour; and
 *   song17..22  each piece's centre: x and y in thousandths of the screen from -1.5, packed as x * 4096 + y
 *   song23..28  cos(turn) / size     song29..34  sin(turn) / size     (size: screen heights to a texel of its strip)
 *   song35..37  the pieces' half widths in texels, two to a value: first + 1024 * second; 0 hides a piece
 *   song38  the line's own number, 0..1     song39  how far into an instrumental break, 0..1
 *   song40  seconds since the line began    song41  1 when the colours change places
 */

const val KINETIC_WORDS = "songwords"
const val KINETIC_CHUNKS = 6
const val STRIP_W = 1024
const val STRIP_H = 200

/** The text size in a strip, and how tall its capitals are. */
private const val TEXT_SIZE = 128f
private const val CAP_H = 110f
private const val SCREEN_ASPECT = 16f / 9f

/** How long a line stays when nothing says otherwise, and how long its words take to go. */
private const val LINE_HOLD_MS = 7000L
private const val BURST_MS = 320L
private const val ENTER_S = 0.34f

/** The ways a line is composed. */
enum class Composition { STACK, HERO, STAIRS, TILT, SIDE, SCATTER }

/** [words] in at most [KINETIC_CHUNKS] pieces, none of one or two letters when it can join a neighbour. */
fun chunks(words: List<String>): List<String> {
    val out = words.toMutableList()
    while (out.size > 1) {
        val short = out.indices.firstOrNull { out[it].count(Char::isLetterOrDigit) <= 2 }
        if (out.size <= KINETIC_CHUNKS && (short == null || out.size <= 2)) break
        // Join the shortest piece that must go with whichever of its neighbours is shorter.
        val at = short ?: out.indices.minByOrNull { out[it].length }!!
        val left = out.getOrNull(at - 1)?.length ?: Int.MAX_VALUE
        val right = out.getOrNull(at + 1)?.length ?: Int.MAX_VALUE
        val first = if (left <= right) at - 1 else at
        out[first] = out[first] + " " + out.removeAt(first + 1)
    }
    return out
}

/** Where a piece is at rest: centre (shares of the screen), size (screen heights a texel) and turn (radians). */
class Spot(val x: Float, val y: Float, val size: Float, val turn: Float = 0f)

/** Where each piece of half width [halves] (texels) rests in [composition]; [seed] picks its sides. */
fun compose(composition: Composition, halves: List<Float>, seed: Int): List<Spot> {
    val n = halves.size
    if (n == 0) return emptyList()
    val side = if (seed % 2 == 0) 1 else -1
    /** The size at which piece [i] is [width] of the screen across, its capitals no taller than [height] of it. */
    fun size(i: Int, width: Float, height: Float) = min(width * SCREEN_ASPECT / (2 * halves[i]), height / CAP_H)

    /** Rows one under another, each filling [width], all within [height], centred on ([cx], 0.5). */
    fun stack(which: List<Int>, width: Float, height: Float, cx: Float): List<Spot> {
        val sizes = which.map { size(it, width, height * 0.55f) }
        val rows = sizes.map { it * CAP_H * 1.34f }
        val k = min(1f, height / rows.sum())
        var y = 0.5f - rows.sum() * k / 2
        return which.indices.map { r ->
            val spot = Spot(cx, y + rows[r] * k / 2, sizes[r] * k)
            y += rows[r] * k
            spot
        }
    }

    /** Pieces side by side on one row, together no wider than [width]. */
    fun row(which: List<Int>, y: Float, width: Float, height: Float): Map<Int, Spot> {
        if (which.isEmpty()) return emptyMap()
        val gap = 0.025f
        var s = height / CAP_H
        val total = which.sumOf { (2 * halves[it] * s / SCREEN_ASPECT).toDouble() }.toFloat() + gap * (which.size - 1)
        if (total > width) s *= (width - gap * (which.size - 1)) / (total - gap * (which.size - 1))
        var x = 0.5f - which.sumOf { (2 * halves[it] * s / SCREEN_ASPECT).toDouble() }.toFloat() / 2 - gap * (which.size - 1) / 2
        return which.associateWith { i ->
            val w = 2 * halves[i] * s / SCREEN_ASPECT
            Spot(x + w / 2, y, s).also { x += w + gap }
        }
    }

    val all = (0 until n).toList()
    return when (composition) {
        Composition.STACK -> stack(all, 0.82f, 0.82f, 0.5f)
        Composition.HERO -> {
            val hero = all.maxByOrNull { halves[it] }!!
            val spots = row(all.filter { it < hero }, 0.17f, 0.86f, 0.13f) + row(all.filter { it > hero }, 0.83f, 0.86f, 0.13f)
            all.map { spots[it] ?: Spot(0.5f, 0.5f, size(hero, 0.9f, 0.42f)) }
        }
        Composition.STAIRS -> all.map { i ->
            val k = if (n == 1) 0.5f else i / (n - 1f)
            val x = 0.5f + side * 0.2f * (2 * k - 1)
            Spot(x, 0.17f + 0.66f * k, size(i, 0.5f, min(0.24f, 0.62f / n)), side * 0.07f)
        }
        Composition.TILT -> {
            val turn = side * 0.14f
            stack(all, 0.66f, 0.64f, 0.5f).map {
                val dy = it.y - 0.5f
                Spot(0.5f - sin(turn) * dy / SCREEN_ASPECT, 0.5f + cos(turn) * dy, it.size, turn)
            }
        }
        Composition.SIDE -> {
            // The first piece up one edge, the rest stacked beside it.
            // Short of the screen's height: the clock is in the top corner.
            val edge = 0.5f - side * 0.37f
            val first = Spot(edge, 0.54f, min(0.7f / (2 * halves[0]), 0.26f / CAP_H), -side * (PI / 2).toFloat())
            listOf(first) + stack(all.drop(1), 0.6f, 0.76f, 0.5f + side * 0.08f)
        }
        Composition.SCATTER -> {
            val rows = (n + 1) / 2
            all.map { i ->
                val row = i / 2
                val alone = row == rows - 1 && n % 2 == 1
                val x = if (alone) 0.5f else if (i % 2 == 0) 0.29f else 0.71f
                val y = 0.5f + (row - (rows - 1) / 2f) * min(0.29f, 0.8f / rows)
                val turn = ((seed ushr (i * 3) and 7) - 3.5f) * 0.045f
                Spot(x, y, size(i, if (alone) 0.6f else 0.36f, min(0.22f, 0.62f / rows)), turn)
            }
        }
    }
}

/** A lyric line as the preset shows it: its pieces' half widths in texels, and when it begins and goes. */
class KineticLine(
    /** Its place among the song's lines, which its image is known by. */
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val halves: List<Float>,
    val composition: Composition,
    val seed: Int,
) {
    private val spots = compose(composition, halves, seed)

    /** A piece at [positionMs]: its spot as it moves, or null before it comes and after it is gone. */
    fun piece(i: Int, positionMs: Long): Spot? {
        val n = halves.size
        val length = (endMs - startMs) / 1000f
        val t = (positionMs - startMs) / 1000f
        // One after another through the first part of the line.
        val from = i * min(0.42f, 0.5f * length / n)
        if (t < from || positionMs >= endMs) return null
        val rest = spots[i]
        val k = ((t - from) / ENTER_S).coerceIn(0f, 1f)
        // Past the mark and back.
        val e = 1 + 2.7f * (k - 1) * (k - 1) * (k - 1) + 1.7f * (k - 1) * (k - 1)
        val left = 1 - e
        val way = if ((seed + i) % 2 == 0) 1f else -1f
        var x = rest.x
        var y = rest.y
        var size = rest.size
        var turn = rest.turn
        when (composition) {
            Composition.STACK -> x += way * 1.1f * left
            Composition.HERO -> size *= 1 + 2.2f * left
            Composition.STAIRS -> y += 0.8f * left
            Composition.TILT -> { turn += way * 1.3f * left; size *= 1 - 0.6f * left }
            Composition.SIDE -> if (i == 0) y += way * 1.2f * left else x += (if (seed % 2 == 0) 1f else -1f) * 0.9f * left
            // Out from where it lands: from further in, the pieces would cross each other.
            Composition.SCATTER -> { x += (0.5f - x) * 0.25f * left; y += (0.5f - y) * 0.25f * left; size *= 0.1f + 0.9f * e; turn += way * 0.8f * left }
        }
        // At rest it breathes: a slow drift toward the viewer.
        size *= 1 + 0.035f * ((t - from) / max(length, 1f)).coerceIn(0f, 1f)
        // The burst as the line goes.
        val out = ((positionMs - (endMs - min(BURST_MS, (endMs - startMs) / 5))).toFloat() / min(BURST_MS, (endMs - startMs) / 5).coerceAtLeast(1)).coerceIn(0f, 1f)
        if (out > 0f) {
            val fly = out * out
            x += (x - 0.5f + way * 0.06f) * 2.2f * fly
            y += (y - 0.5f - way * 0.04f) * 2.2f * fly
            turn += way * 0.9f * fly
            size *= 1 + 0.9f * fly
        }
        return Spot(x, y, size.coerceAtLeast(rest.size * 0.05f), turn)
    }
}

/** The song as the preset shows it: which line is on, and how far into a break between lines. */
class KineticPlan(private val lines: List<Lyric>, private val seed: Float) {
    /** The lines with words, by their index among all. */
    private val sung = lines.indices.filter { lines[it].text.isNotBlank() }

    /** When line [index] goes: at the next line, or after a while when that is long in coming. */
    fun endOf(index: Int): Long {
        val next = lines.getOrNull(index + 1)?.startMs ?: Long.MAX_VALUE
        return min(next, lines[index].startMs + LINE_HOLD_MS)
    }

    /** The line with words on at [positionMs], by its index among all; -1 in a break. */
    fun lineAt(positionMs: Long): Int {
        val i = lyricIndex(lines, positionMs)
        return if (i >= 0 && lines[i].text.isNotBlank() && positionMs < endOf(i)) i else -1
    }

    /** How far into a break [positionMs] is, 0..1: it comes on over a second, and goes before the next words. */
    fun rest(positionMs: Long): Float {
        if (lineAt(positionMs) >= 0) return 0f
        val before = sung.lastOrNull { lines[it].startMs <= positionMs }
        val since = positionMs - (before?.let(::endOf) ?: 0L)
        val next = sung.firstOrNull { lines[it].startMs > positionMs }?.let { lines[it].startMs } ?: Long.MAX_VALUE
        return (min(since, next - positionMs) / 1200f).coerceIn(0f, 1f)
    }

    /** Line [index] with its pieces [halves] wide: no composition twice in a row, the same line the same one. */
    fun line(index: Int, halves: List<Float>): KineticLine {
        var hash = 0x811c9dc5.toInt() xor (seed * 65536).toInt()
        for (c in lines[index].text.lowercase()) hash = (hash xor c.code) * 0x01000193
        hash = hash and 0x7fffffff
        val fits = Composition.entries.filter {
            when (it) {
                Composition.HERO, Composition.SIDE -> halves.size >= 2
                Composition.STAIRS, Composition.SCATTER -> halves.size >= 3
                else -> true
            }
        }
        // Walking through them by the line's place keeps neighbours apart.
        val ordinal = sung.indexOf(index).coerceAtLeast(0)
        val composition = fits[(ordinal + (seed * 97).toInt()) % fits.size]
        return KineticLine(index, lines[index].startMs, endOf(index), halves, composition, hash)
    }

    /** song17..song41 at [positionMs], with [line]'s pieces when its image is there ([ring] holds its index). */
    fun vars(positionMs: Long, line: KineticLine?, ring: IntArray?, out: FloatArray) {
        for (i in 16..40) out[i] = 0f
        val on = lineAt(positionMs)
        out[38] = rest(positionMs)
        // Lines change the colours' places by turns, and stay so through the break after them.
        val last = sung.indexOfLast { lines[it].startMs <= positionMs }
        out[40] = (last and 1).toFloat()
        if (line == null || line.index != on || ring != null && ring[0] != on) return
        out[37] = (line.seed % 1000) / 1000f
        out[39] = (positionMs - line.startMs) / 1000f
        for (i in line.halves.indices) {
            val spot = line.piece(i, positionMs) ?: continue
            val x = Math.round((spot.x.coerceIn(-1.5f, 2.5f) + 1.5f) * 1000).coerceIn(0, 4000)
            val y = Math.round((spot.y.coerceIn(-1.5f, 2.5f) + 1.5f) * 1000).coerceIn(0, 4000)
            out[16 + i] = (x * 4096 + y).toFloat()
            out[22 + i] = cos(spot.turn) / spot.size
            out[28 + i] = sin(spot.turn) / spot.size
            out[34 + i / 2] += (min(511f, line.halves[i] + 14f)).toInt() * (if (i % 2 == 0) 1f else 1024f)
        }
    }
}

/** The pieces drawn into their strips, and each one's half width in texels. Call it off the main thread. */
fun kineticImage(text: String): Pair<SongImage, List<Float>> {
    val out = Bitmap.createBitmap(STRIP_W, STRIP_H * KINETIC_CHUNKS, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    val halves = chunks(Lettering.KINETIC.capitals(text)).mapIndexed { i, piece ->
        val paint = Lettering.KINETIC.paint(TEXT_SIZE).apply { textAlign = Paint.Align.CENTER; xfermode = add }
        val wide = paint.measureText(piece)
        if (wide > STRIP_W - 60f) paint.textSize = TEXT_SIZE * (STRIP_W - 60f) / wide
        // Capitals on the strip's middle, a little high: room for accents above and commas below.
        val y = STRIP_H * i + STRIP_H / 2f + paint.textSize * 0.38f
        // Each channel added by itself: shadow, outline, letters.
        paint.color = Color.rgb(0, 0, 255)
        canvas.drawText(piece, STRIP_W / 2f + 9f, y + 9f, paint)
        paint.color = Color.rgb(0, 255, 0)
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeWidth = 7f
        canvas.drawText(piece, STRIP_W / 2f, y, paint)
        paint.color = Color.rgb(255, 0, 0)
        paint.style = Paint.Style.FILL
        canvas.drawText(piece, STRIP_W / 2f, y, paint)
        paint.measureText(piece) / 2
    }
    return SongImage(KINETIC_WORDS, STRIP_W, STRIP_H * KINETIC_CHUNKS, pixels(out), blank = halves.isEmpty()) to halves
}

/** The cover's main and second colour as poster inks: strong, the second a little darker. */
fun kineticTones(colours: List<Int>): IntArray {
    val (main, second) = storyTones(colours).let { it[0] to it[1] }
    fun ink(c: Int, light: Float) = hsl(c).let { rgb(it[0], it[1].coerceAtLeast(0.62f), light) }
    return intArrayOf(ink(main, 0.4f), ink(second, 0.27f))
}
