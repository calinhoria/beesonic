package com.beesonic.tv.viz

import android.content.Context
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.sin

/*
 * The painted preset: hand-painted paper in the cover's colour, black brush strokes with white capitals on them, and
 * pictures that go with the words (a heart, a house, a car on a road, a sun rising behind a city...). Each line of the
 * song is a "card": a layout, sometimes a picture that moves, painted on over the one before with a brush wipe. The cards
 * are drawn on the CPU (PaintedCards.kt) from the pictures in assets/paint (made by tools/paint_pack.py from tv/paint);
 * this director says which card is on, and where its picture is.
 *
 * Images (slot 0 and 1, by turns):
 *   paintcard0/1  what stays still: red = black paint, green = white paint, blue = when it is painted (0..1)
 *   paintline0/1  the line's letters, as songlyric (red, their order in green as a share of red)
 *   paintmove0/1  the picture that moves, 512x512: red = black paint, green = white paint
 *   paintpaper    the paper: red = its paint strokes, green = streaks for the ragged edge of the wipe
 *
 * Values: song4..song9 are the paint's colour and the black paint's (the accent and deep of other presets); and
 *   song17  the slot the card on now is in
 *   song18  how long it has been on, seconds; -1 while its images are not there yet
 *   song19  how far the wipe over the card before has come, 0..1
 *   song20..22  the picture that moves: centre x, y (of the screen) and width (of the screen's; 0 none)
 *   song23  its turn, radians        song24  1 when it goes behind the card
 *   song25..29  the same five for the card before
 */

val PAINT_CARDS = listOf("paintcard0", "paintcard1")
val PAINT_LINES = listOf("paintline0", "paintline1")
val PAINT_MOVERS = listOf("paintmove0", "paintmove1")
const val PAINT_PAPER = "paintpaper"
const val PAINT_W = 1024
const val PAINT_H = 576
const val MOVER_SIZE = 512

/** Where the ground of a ground card begins, of the screen's height: pictures stand on it. */
const val GROUND_Y = 0.66f

/** Where the road of a road card begins: the car goes along it. */
const val ROAD_Y = 0.6f

/** How long the wipe to a new card takes. */
const val WIPE_MS = 450L

/** After how long on a card the next one is drawn, into the slot the wipe has left. */
const val PREPARE_MS = 700L

/** How a card is laid out. */
enum class Layout {
    /** The song's title and artist, before the first words. */
    TITLE,
    /** Each row on its own brush stroke, the picture above. */
    BARS,
    /** A black hill along the bottom with the words in it, the picture standing on it. */
    GROUND,
    /** A painted block with the words in it. */
    BLOCK,
    /** The words inside the picture (a house, a suitcase, a heart). */
    INSIDE,
    /** A road across the screen with the words in it, the picture going along it. */
    ROAD,
    /** Rays turning from the side, the words large beside them. */
    BURST,
    /** A hillside, the words written down its slope. */
    SLOPE,
}

/** A picture as assets/paint/icons.json describes it, and the words that call for it (without accents; "*": any ending). */
class PaintIcon(
    val name: String,
    val motion: String,
    val layout: Layout,
    val words: List<String>,
    /** A picture behind this one, which rises from behind it (a sun behind a city). */
    val behind: String?,
    /** For [Layout.INSIDE]: where the words go, as left, top, width, height of the picture. */
    val inside: List<Float>,
    /** Which way the picture faces, and so goes when it moves across: 1 right, -1 left. */
    val faces: Int = 1,
)

/** Every picture there is, and which the song's words call for. */
class PaintBook(val icons: List<PaintIcon>, val strokes: Int, val scenery: List<String>) {
    fun icon(name: String) = icons.firstOrNull { it.name == name }

    /** The picture the first word that calls for one asks for. */
    fun find(line: String): PaintIcon? {
        for (word in words(line)) {
            val w = plain(word)
            if (w.isEmpty()) continue
            icons.firstOrNull { icon -> icon.words.any { if (it.endsWith("*")) w.startsWith(it.dropLast(1)) else w == it } }?.let { return it }
        }
        return null
    }

    companion object {
        /** [word] in small letters, without accents, commas or other marks. */
        fun plain(word: String): String =
            java.text.Normalizer.normalize(word.lowercase(), java.text.Normalizer.Form.NFD).filter { it.isLetterOrDigit() }

        fun parse(json: String): PaintBook {
            val o = JSONObject(json)
            fun strings(a: org.json.JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
            val icons = o.getJSONArray("icons").let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.map { i ->
                    PaintIcon(
                        i.getString("name"), i.optString("motion", "still"),
                        Layout.valueOf(i.optString("layout", "bars").uppercase()), strings(i.optJSONArray("words")),
                        i.optString("behind").ifEmpty { null },
                        i.optJSONArray("inside")?.let { r -> (0 until r.length()).map { r.getDouble(it).toFloat() } }.orEmpty(),
                        if (i.optString("faces") == "left") -1 else 1,
                    )
                }
            }
            return PaintBook(icons, o.getInt("strokes"), strings(o.optJSONArray("scenery")))
        }

        @Volatile private var loaded: PaintBook? = null

        /** assets/paint/icons.json, read once; null when there is none. */
        fun of(context: Context): PaintBook? = loaded ?: runCatching {
            parse(context.assets.open("paint/icons.json").use { String(it.readBytes()) })
        }.getOrNull()?.also { loaded = it }
    }
}

/** One picture of the video: a line of the song (or none, between lines) and how it is painted. */
class Card(
    val index: Int,
    val startMs: Long,
    val text: String,
    val layout: Layout,
    val icon: PaintIcon?,
    /** A number in the line, painted huge behind the words. */
    val number: String?,
    /** Picks the strokes and sides: the same line, the same card. */
    val seed: Int,
)

/** Where the moving picture is: centre and width, as shares of the screen (width 0: none), and its turn. */
class Mover(val x: Float, val y: Float, val width: Float, val angle: Float = 0f, val behind: Boolean = false) {
    companion object { val NONE = Mover(0f, 0f, 0f) }
}

/** The song as painted cards, one after another. */
class PaintPlan(
    val book: PaintBook,
    private val seed: Float,
    lines: List<Lyric>,
    private val durationMs: Long,
    val title: String,
    val artist: String,
) {
    val cards: List<Card> = plan(lines)

    /** The card on at [positionMs]. */
    fun cardAt(positionMs: Long): Int {
        var low = 0
        var high = cards.size - 1
        var found = 0
        while (low <= high) {
            val mid = (low + high) / 2
            if (cards[mid].startMs <= positionMs) { found = mid; low = mid + 1 } else high = mid - 1
        }
        return found
    }

    private fun hash(s: String): Int {
        var h = 0x811c9dc5.toInt() xor (seed * 65536).toInt()
        for (c in s) h = (h xor c.code) * 0x01000193
        return h and 0x7fffffff
    }

    private fun plan(lines: List<Lyric>): List<Card> {
        val end = if (durationMs > 0) durationMs else 240_000L
        // The starts of lines with words, and of stretches with none that are long enough for a picture of their own.
        val times = mutableListOf<Pair<Long, String>>()
        val sung = lines.filter { it.text.isNotBlank() }
        val first = sung.firstOrNull()?.startMs ?: end
        times += 0L to ""
        var t = QUIET_CARD_MS
        while (t < first - MIN_QUIET_MS) { times += t to ""; t += QUIET_CARD_MS }
        for ((i, line) in sung.withIndex()) {
            times += maxOf(line.startMs, 1L) to line.text.trim()
            val next = sung.getOrNull(i + 1)?.startMs ?: end
            // A blank line says the singing stops there; without one, a line lasts a while.
            val blank = lines.firstOrNull { it.startMs > line.startMs && it.startMs < next && it.text.isBlank() }
            var quiet = blank?.startMs ?: (line.startMs + LINE_MS)
            while (quiet < next - MIN_QUIET_MS) { times += quiet to ""; quiet += QUIET_CARD_MS }
        }
        var before: Layout? = null
        return times.mapIndexed { index, (start, text) ->
            val card = when {
                index == 0 -> Card(0, start, "", Layout.TITLE, null, null, hash(title + artist))
                text.isEmpty() -> quietCard(index, start)
                else -> lineCard(index, start, text, before)
            }
            before = card.layout
            card
        }
    }

    private fun quietCard(index: Int, start: Long): Card {
        val h = hash("quiet $index")
        val icon = book.scenery.getOrNull(h % book.scenery.size.coerceAtLeast(1))?.let(book::icon)
        return Card(index, start, "", icon?.layout?.takeIf { it != Layout.INSIDE } ?: Layout.GROUND, icon, null, h)
    }

    private fun lineCard(index: Int, start: Long, text: String, before: Layout?): Card {
        val h = hash(text.lowercase())
        val number = Regex("\\d{1,4}").find(text)?.value
        val icon = if (number == null) book.find(text) else null
        val count = words(text).size
        val layout = when {
            number != null -> Layout.BARS
            icon != null -> if (icon.layout == Layout.INSIDE && text.length > INSIDE_LETTERS) Layout.BARS else icon.layout
            else -> {
                // Without a picture: the plain layouts, never the one just shown.
                val plain = if (count <= 3) listOf(Layout.BARS, Layout.BURST, Layout.BLOCK)
                    else listOf(Layout.BARS, Layout.GROUND, Layout.BLOCK, Layout.SLOPE)
                val pick = h % plain.size
                if (plain[pick] == before) plain[(pick + 1) % plain.size] else plain[pick]
            }
        }
        return Card(index, start, text, layout, icon, number, h)
    }

    /** The picture that moves on [card], [t] seconds after it began, of a card that lasts [length] seconds. */
    fun mover(card: Card, t: Float, length: Float): Mover {
        val icon = card.icon
        // The picture grows in as the card is painted.
        val grow = ease(((t - 0.1f) / 0.4f).coerceIn(0f, 1f))
        val across = (t / maxOf(length, 4f)).coerceIn(0f, 1f)
        if (card.layout == Layout.BURST) return Mover(if (card.seed % 2 == 0) 0.02f else 0.98f, 0.5f, 0.95f * (0.4f + 0.6f * grow), t * 0.16f, behind = true)
        if (card.layout == Layout.TITLE || icon == null) return Mover.NONE
        val rise = ease((t / 3.5f).coerceIn(0f, 1f))
        // A picture with another behind it stays put; the other rises from behind it.
        if (icon.behind != null) return Mover(if (card.seed % 2 == 0) 0.28f else 0.72f, GROUND_Y - 0.06f - 0.2f * rise, 0.17f * grow, t * 0.05f, behind = true)
        val left = card.seed % 2 == 0
        return when (card.layout) {
            // The words are inside it: it is painted still.
            Layout.INSIDE -> Mover.NONE
            Layout.ROAD -> (if (icon.faces > 0) 0.14f + 0.72f * across else 0.86f - 0.72f * across).let { x ->
                Mover(x, ROAD_Y - 0.17f * 16f / 18f + 0.012f, 0.17f * grow)
            }
            Layout.SLOPE -> {
                val x = 0.14f + 0.72f * across
                Mover(x, slopeY(x, left) - 0.13f, 0.16f * grow, if (icon.motion == "run") 0f else t * 0.4f)
            }
            Layout.GROUND -> {
                val w = 0.2f
                val y = GROUND_Y - w * 16f / 18f + 0.02f
                when (icon.motion) {
                    "run", "drive" -> Mover(if (icon.faces > 0) 0.1f + 0.8f * across else 0.9f - 0.8f * across, y, w * grow)
                    "rise" -> Mover(if (left) 0.27f else 0.73f, y + 0.2f * (1 - rise), w * grow, behind = true)
                    "fly" -> Mover(0.12f + 0.76f * across, 0.27f + 0.02f * sin(t * 3f), 0.17f * grow)
                    else -> Mover(if (card.text.isEmpty()) 0.5f else if (left) 0.3f else 0.7f, y, w * grow)
                }
            }
            else -> when (icon.motion) {
                "pulse" -> Mover(0.5f, 0.3f, 0.22f * grow * (1 + 0.04f * sin(t * 2f * PI.toFloat() * 1.5f)))
                "spin" -> Mover(0.5f, 0.3f, 0.22f * grow, t * 0.3f)
                "fly" -> Mover(0.2f + 0.6f * across, 0.27f + 0.02f * sin(t * 3f), 0.2f * grow)
                "run", "drive" -> Mover(if (icon.faces > 0) 0.2f + 0.6f * across else 0.8f - 0.6f * across, 0.29f, 0.22f * grow)
                "rise" -> Mover(0.5f, 0.3f + 0.12f * (1 - rise), 0.22f * grow)
                else -> Mover(0.5f, 0.3f, 0.23f * grow)
            }
        }
    }

    private fun length(k: Int) = ((cards.getOrNull(k + 1)?.startMs ?: (cards[k].startMs + LINE_MS)) - cards[k].startMs) / 1000f

    /** song17..song29 at [positionMs]; a card shows only once [ring] says its images are there. */
    fun vars(positionMs: Long, ring: IntArray?, out: FloatArray) {
        val k = cardAt(positionMs)
        val slot = k % 2
        val t = (positionMs - cards[k].startMs) / 1000f
        val ready = ring == null || ring[slot] == k
        val beforeReady = k > 0 && (ring == null || ring[1 - slot] == k - 1)
        out[16] = slot.toFloat()
        out[17] = if (ready) t else -1f
        out[18] = if (!ready) 0f else if (k == 0) 1f else (t * 1000 / WIPE_MS).coerceIn(0f, 1f)
        fun put(at: Int, m: Mover) {
            out[at] = m.x; out[at + 1] = m.y; out[at + 2] = m.width; out[at + 3] = m.angle; out[at + 4] = if (m.behind) 1f else 0f
        }
        put(19, if (ready) mover(cards[k], t, length(k)) else Mover.NONE)
        // The card before stays as it was when the new one came.
        put(24, if (beforeReady) mover(cards[k - 1], (positionMs - cards[k - 1].startMs) / 1000f, length(k - 1)) else Mover.NONE)
    }

    companion object {
        /** How long a line is taken to be sung when nothing says. */
        private const val LINE_MS = 6000L
        private const val MIN_QUIET_MS = 3500L
        private const val QUIET_CARD_MS = 7000L
        /** Words inside a picture only when they are short. */
        private const val INSIDE_LETTERS = 28

        private fun ease(x: Float) = x * x * (3 - 2 * x)

        /** The hillside's height at [x] across the screen. */
        fun slopeY(x: Float, downRight: Boolean): Float = 0.44f + 0.3f * (if (downRight) x else 1 - x)
    }
}

/** Use unmodified swatches so that boosting saturation cannot turn grey into red. */
fun paintTones(colours: List<Int>): IntArray {
    val hues = colours.map(::hsl).filter { it[1] > 0.18f && it[2] in 0.1f..0.9f }
    val main = hues.firstOrNull() ?: return intArrayOf(0xff536474.toInt(), 0xff354353.toInt())
    val second = hues.firstOrNull { kotlin.math.abs(it[0] - main[0]) in 30f..330f }
    fun paint(tone: FloatArray, light: Float) =
        rgb(tone[0], tone[1].coerceIn(0.35f, 0.9f), if (tone[0] in 40f..180f) light * 0.8f else light)
    return intArrayOf(paint(main, 0.45f), paint(second ?: main, if (second == null) 0.28f else 0.43f))
}
