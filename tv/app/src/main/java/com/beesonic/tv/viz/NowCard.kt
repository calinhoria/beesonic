package com.beesonic.tv.viz

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/*
 * The words of a "Now playing" preset: red = the letters, blue = their shadow.
 *   songinfo   4096x384  title (large) and artist, in rows that stay where they are from song to song. The preset shows
 *                        the left [INFO_VIEW] texels of it; a row too long for that scrolls (see [scrollOffset]).
 *   songtimes  512x64    the time played, ending at the middle, and the song's length, starting there
 *
 * Values, read in per-frame code: song17, song18 how far the title and the artist have scrolled, song19, song20 the
 * length of their loops, all in texels; a loop of 0 is a row that stands still.
 */
const val INFO = "songinfo"
const val INFO_W = 4096
/** How much of the strip is on the screen. */
const val INFO_VIEW = 1024
/** Where the rows start, when they are not centred. */
private const val SCROLL_FROM = 12f
/** Between the end of a scrolling row and its start coming round again. */
private const val SCROLL_GAP = 160f
const val SCROLL_PAUSE_MS = 5000L
/** Titles of this many words, or fewer, never need to scroll. */
private const val SHORT_TITLE = 3
/** Texels a second. */
private const val SCROLL_SPEED = 120f
const val INFO_H = 384
const val TIMES = "songtimes"
const val TIMES_W = 512
const val TIMES_H = 64

/** The Christmas room, painted: its preset draws the lights, the fire, the snow, the cover and the words over it. */
const val ROOM = "songroom"
/** Which light bulb of the room's tree and garland is where, and where the window shows the night (tools/xmas_bulbs.py). */
const val BULBS = "songbulbs"
/** The charcoal heap in the room's fireplace, cut out. */
const val COALS = "songcoals"
/** The brass plaque on the room's mantel, the song engraved on it. */
const val PLAQUE = "songplaque"
const val PLAQUE_W = 1024
const val PLAQUE_H = 213
/** Between the holly leaves at the plaque's ends. */
private const val PLAQUE_ROOM = 700f

/** One of the planted tank's little school (viz/engine/Aquarium.kt); the tank itself is all models. */
const val TETRA = "songtetra"
/** The title and artist under the tank's cover. */
const val SIGN = "songsign"
const val SIGN_W = 1024
const val SIGN_H = 320
/** The jellyfish's tank and one jellyfish, on black. */
const val DEEP = "songdeep"
const val JELLYFISH = "songjelly"

/** The painting a preset's scene is on; null for one that has none. */
fun backdropOf(lettering: Lettering): String? = when (lettering) {
    Lettering.XMAS -> ROOM
    Lettering.PLANTED -> TETRA
    Lettering.JELLY -> DEEP
    else -> null
}

/** What a painted preset needs before it loads; the painting itself last, as the sign that the rest is there. */
fun sceneImages(context: android.content.Context, lettering: Lettering): List<SongImage> {
    fun art(name: String, path: String): SongImage {
        val bitmap = asset(context, path)
        val (w, h) = bitmap.width to bitmap.height
        return SongImage(name, w, h, pixels(bitmap))
    }
    return when (lettering) {
        Lettering.XMAS -> listOf(art(COALS, "xmas/coals.png"), art(BULBS, "xmas/bulbs.png"),
            blankImage(PLAQUE, PLAQUE_W, PLAQUE_H), art(ROOM, "xmas/room.jpg"))
        Lettering.PLANTED -> listOf(blankImage(SIGN, SIGN_W, SIGN_H), art(TETRA, "aqua/tetra.png"))
        Lettering.JELLY -> listOf(art(JELLYFISH, "aqua/jelly.jpg"), art(DEEP, "aqua/deep.jpg"))
        else -> emptyList()
    }
}

private fun asset(context: android.content.Context, path: String): Bitmap {
    val options = android.graphics.BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inMutable = true }
    return context.assets.open(path).use { android.graphics.BitmapFactory.decodeStream(it, null, options) }!!
}

/** [text] in up to [most] rows that are [room] wide at [paint]'s size; what is still left over is cut. */
private fun rows(text: String, paint: Paint, room: Float, most: Int): List<String> {
    val out = mutableListOf<String>()
    var row = ""
    for (word in words(text)) {
        val longer = if (row.isEmpty()) word else "$row $word"
        if (paint.measureText(longer) <= room || row.isEmpty()) row = longer else { out += row; row = word }
    }
    if (row.isNotEmpty()) out += row
    val kept = out.take(most).toMutableList()
    for (i in kept.indices) {
        var line = kept[i]
        val cut = i == kept.lastIndex && out.size > most
        if (!cut && paint.measureText(line) <= room) continue
        while (line.length > 1 && paint.measureText("$line…") > room) line = line.dropLast(1)
        kept[i] = line.trimEnd() + "…"
    }
    return kept
}

fun signImage(title: String, artist: String): SongImage {
    val out = Bitmap.createBitmap(SIGN_W, SIGN_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val room = SIGN_W - 40f
    fun write(text: String, baseline: Float, paint: Paint, ink: Int) {
        paint.color = ink
        paint.setShadowLayer(paint.textSize * 0.14f, 0f, paint.textSize * 0.05f, Color.argb(230, 0, 20, 14))
        canvas.drawText(text, (SIGN_W - paint.measureText(text)) / 2, baseline, paint)
    }
    // One row as large as it goes; a longer title is made smaller, then set in two.
    val big = paintFor(Lettering.PLANTED, title, 98f, 0f)
    val wide = big.measureText(title.trim())
    if (wide > room) big.textSize = maxOf(76f, 98f * room / wide)
    val top = if (title.isBlank()) emptyList() else rows(title.trim(), big, room, 2)
    val small = paintFor(Lettering.PLANTED, artist, 56f, 0f)
    var y = 95f
    for (row in top) { write(row, y, big, Color.rgb(246, 232, 190)); y += big.textSize * 1.04f }
    if (artist.isNotBlank()) write(rows(artist.trim(), small, room, 1).first(), y - big.textSize * 1.04f + 88f, small, Color.rgb(236, 226, 196))
    return SongImage(SIGN, SIGN_W, SIGN_H, pixels(out))
}

/** One engraved line, centred: the light edge of the cut below, then its dark inside. Smaller, then cut short, to fit. */
private fun engrave(canvas: Canvas, text: String, baseline: Float, size: Float, smallest: Float) {
    if (text.isBlank()) return
    var words = text.trim()
    val paint = paintFor(Lettering.XMAS, words, size, 0f)
    val wide = paint.measureText(words)
    if (wide > PLAQUE_ROOM) paint.textSize = maxOf(smallest, size * PLAQUE_ROOM / wide)
    if (paint.measureText(words) > PLAQUE_ROOM) {
        while (words.length > 1 && paint.measureText("$words…") > PLAQUE_ROOM) words = words.dropLast(1)
        words = words.trimEnd() + "…"
    }
    val x = (PLAQUE_W - paint.measureText(words)) / 2
    paint.color = Color.argb(190, 255, 226, 150)
    canvas.drawText(words, x, baseline + 2.5f, paint)
    paint.color = Color.rgb(52, 26, 6)
    canvas.drawText(words, x, baseline, paint)
}

fun plaqueImage(context: android.content.Context, title: String, artist: String): SongImage {
    val art = asset(context, "xmas/plaque.png")
    val out = if (art.width == PLAQUE_W && art.height == PLAQUE_H) art
    else Bitmap.createScaledBitmap(art, PLAQUE_W, PLAQUE_H, true).also { art.recycle() }
    val canvas = Canvas(out)
    engrave(canvas, title, 108f, 92f, 56f)
    engrave(canvas, artist, 168f, 54f, 40f)
    return SongImage(PLAQUE, PLAQUE_W, PLAQUE_H, pixels(out))
}

/** "3:58"; an hour and over as "1:02:03". */
fun clockText(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60)
    else "%d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
}

/** The [Lettering] itself where it can write all of [text]; else the system's sans serif, which can write more. */
private fun paintFor(lettering: Lettering, text: String, size: Float, spacing: Float): Paint = lettering.paint(size).apply {
    if (!lettering.has(text)) typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    letterSpacing = spacing
    color = Color.rgb(255, 0, 0)
}

private fun shadowOf(paint: Paint) = Paint(paint).apply {
    color = Color.rgb(0, 0, 255)
    maskFilter = BlurMaskFilter(textSize * 0.08f, BlurMaskFilter.Blur.NORMAL)
    // Added to the letters, not over them.
    xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
}

/**
 * How far a row with a loop of [period] texels has scrolled, [elapsedMs] after it came up: it stands for
 * [SCROLL_PAUSE_MS], goes left once round, and stands again.
 */
fun scrollOffset(elapsedMs: Long, period: Float): Float {
    if (period <= 0f) return 0f
    val round = (period / SCROLL_SPEED * 1000).toLong()
    val into = elapsedMs.coerceAtLeast(0) % (SCROLL_PAUSE_MS + round)
    return if (into < SCROLL_PAUSE_MS) 0f else ((into - SCROLL_PAUSE_MS) * SCROLL_SPEED / 1000).coerceAtMost(period)
}

/**
 * [text] on one line at [baseline], made smaller, down to [smallest], if that makes it fit the view. The length of its
 * loop when it would still not, and so scrolls at [size]; else 0.
 */
private fun line(canvas: Canvas, lettering: Lettering, text: String, baseline: Float, size: Float, smallest: Float, centred: Boolean, spacing: Float): Float {
    if (text.isBlank()) return 0f
    var words = text.trim()
    val paint = paintFor(lettering, words, size, spacing)
    val room = INFO_VIEW - 24f
    val wide = paint.measureText(words)
    // One that will scroll whatever its size keeps the full one: shrinking it would gain nothing.
    val fitted = if (wide > room) size * room / wide else size
    if (fitted >= smallest) paint.textSize = fitted
    val scrolls = fitted < smallest
    // Only something absurdly long is cut: the strip has an end.
    val most = INFO_W - SCROLL_FROM - SCROLL_GAP
    if (paint.measureText(words) > most) {
        while (words.length > 1 && paint.measureText("$words…") > most) words = words.dropLast(1)
        words = words.trimEnd() + "…"
    }
    val x = when {
        scrolls -> SCROLL_FROM
        centred -> (INFO_VIEW - paint.measureText(words)) / 2
        else -> SCROLL_FROM
    }
    canvas.drawText(words, x, baseline, shadowOf(paint))
    paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    canvas.drawText(words, x, baseline, paint)
    return if (scrolls) SCROLL_FROM + paint.measureText(words) + SCROLL_GAP else 0f
}

fun infoImage(title: String, artist: String, lettering: Lettering): SongImage {
    val out = Bitmap.createBitmap(INFO_W, INFO_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    val centred = lettering == Lettering.TUNNEL
    val spacing = if (centred) 0.06f else 0f
    // The wider the letters, the smaller they are set.
    val size = when (lettering) {
        Lettering.DECK -> 112f
        Lettering.SCOPE -> 150f
        // Small among the jellyfish: the words are part of the water, not a headline.
        Lettering.JELLY -> 74f
        else -> 124f
    }
    val jelly = lettering == Lettering.JELLY
    // A title of a few words is made as small as it takes; only a long one scrolls.
    val smallest = if (words(title).size <= SHORT_TITLE) 44f else if (jelly) 54f else 76f
    val periods = floatArrayOf(
        line(canvas, lettering, title, 185f, size, smallest, centred, spacing),
        line(canvas, lettering, artist, if (jelly) 262f else 297f, if (jelly) 46f else 84f, if (jelly) 40f else 64f, centred, spacing),
    )
    return SongImage(INFO, INFO_W, INFO_H, pixels(out), periods = periods)
}

/** [live]: a station, which has no length. */
fun timesImage(positionMs: Long, durationMs: Long, live: Boolean, lettering: Lettering): SongImage {
    val out = Bitmap.createBitmap(TIMES_W, TIMES_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    val length = when {
        live -> "LIVE"
        durationMs > 0 -> clockText(durationMs)
        else -> ""
    }
    val paint = paintFor(lettering, "0123456789:LIVE", 50f, 0f)
    // Both against the middle: the preset puts each half's inner edge by its end of the bar, whatever the digits.
    val played = clockText(positionMs)
    canvas.drawText(played, TIMES_W / 2 - 2f - paint.measureText(played), 50f, paint)
    canvas.drawText(length, TIMES_W / 2 + 2f, 50f, paint)
    return SongImage(TIMES, TIMES_W, TIMES_H, pixels(out))
}
