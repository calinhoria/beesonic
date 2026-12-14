package com.beesonic.tv.viz

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/*
 * What a lyric-video preset knows of the song playing.
 *
 * Images, sampled as sampler_fc_<name> (clamped) or sampler_fw_<name> (repeated):
 *   songcover  1024x1024   the cover; a gradient in the cover's colours when there is none
 *   songblur   128x128   the cover, heavily blurred (the GPU smooths it further when it is drawn larger)
 *   songsoft   256x256   the cover, blurred a little
 *   songpalette 8x1      the cover's main colours, most used first, repeated to fill: read it with
 *                        sampler_fw_songpalette along x for a gradient through them; alpha = how light the cover is
 *   songtitle  1024x256  title (large) and artist in capitals: red = the letters, blue = their shadow
 *   songlyric  1024x384  the line being sung, in capitals, in up to five rows: red = the letters,
 *                        green / red = the word's number / 32 (so a shader can show the words sung so far:
 *                        number <= song14), blue = the letters' soft shadow. Story lettering encodes letter progress
 *                        instead of word numbers.
 *   songlyricold         the line before, as songlyric, while it fades out (song16)
 *
 * Values, read in per-frame code:
 *   song1  song progress, 0..1            song9   deep colour, blue
 *   song2  line progress, 0..1            song10  the song's own number, 0..1 (same song, same look)
 *   song3  seconds since the line began   song11  the current line's image: its opacity, 0..1 (fades in)
 *   song4  accent colour, red             song12  seconds into the song
 *   song5  accent colour, green           song13  words in the line
 *   song6  accent colour, blue            song14  words sung so far (line progress x words)
 *   song7  deep colour, red               song15  1 while playing, else 0
 *   song8  deep colour, green             song16  the previous line's image (songlyricold): its opacity (fades out)
 *   song17..song48: the story preset's journey and camera (Story.kt), the painted preset's cards (Painted.kt)
 *                  or the tiled floor's camera and words (Tiles.kt)
 */

/** song1..song16 here, song17..song48 the story preset's (Story.kt). */
const val SONG_VARS = 48
const val COVER = "songcover"
const val TITLE = "songtitle"
const val LYRIC = "songlyric"
const val LYRIC_OLD = "songlyricold"
const val COVER_SIZE = 1024
const val TITLE_W = 1024
const val TITLE_H = 256
const val LYRIC_W = 1024
const val LYRIC_H = 384
const val BLUR = "songblur"
const val BLUR_SIZE = 128
const val SOFT = "songsoft"
const val SOFT_SIZE = 256
const val PALETTE = "songpalette"
const val PALETTE_W = 8
/** Word numbers go up to this; later words share the last one. */
const val MAX_WORDS = 31

/** A song image for presets: RGBA rows from the top, in a direct buffer. */
class SongImage(
    val name: String, val width: Int, val height: Int, val pixels: ByteBuffer, val blank: Boolean = false,
    /** For songinfo: the loops of its rows that scroll (NowCard.kt). */
    val periods: FloatArray? = null,
)

/**
 * The lyric line's crossfade, kept by the view: when the line's image last changed (elapsedRealtime), and whether the
 * new and the old image have words on them.
 */
class LyricFade(val atMs: Long, val now: Boolean, val before: Boolean) {
    companion object { val NONE = LyricFade(0, false, false) }
}

/** How long a change of line takes: the old line fades out in the first half, then the new one fades in. */
const val FADE_MS = 500L

private fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/** A timed lyric line. */
data class Lyric(val startMs: Long, val text: String)

/**
 * The song as presets see it, made on the main thread whenever something changes, and read every frame on the GL
 * thread, which moves the position on by itself between two of them.
 */
class SongClock(
    val positionMs: Long,
    /** SystemClock.elapsedRealtime() when [positionMs] was read. */
    val atMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    /** The line being sung: when it began and when the next one begins; -1 when none is. */
    val lineStartMs: Long = -1,
    val lineEndMs: Long = -1,
    val words: Int = 0,
    val accent: Int = Color.WHITE,
    val deep: Int = Color.BLACK,
    val seed: Float = 0f,
    /** The line each of the story's line textures holds, by its index in the song's lines (-1 none). */
    val ring: IntArray? = null,
    /** The story preset's journey through the song, when it is the one showing. */
    val story: StoryPlan? = null,
    /** The painted preset's cards, when it is the one showing; [ring] then says which card each slot holds. */
    val painted: PaintPlan? = null,
    /** The kinetic preset's song and the line its image holds, when it is the one showing. */
    val kinetic: KineticPlan? = null,
    val kineticLine: KineticLine? = null,
    /** The liquid preset's choruses, when it is the one showing. */
    val liquid: LiquidPlan? = null,
    /** The tiled floor's walk, when it is the one showing; [ring] then says which stop each of its pictures holds. */
    val tiles: TilePlan? = null,
)

/**
 * The song's position as moving pictures want it: going on smoothly with the clock, eased toward each new reading of the
 * player rather than jumping to it (each reading is a few tens of milliseconds off, and a line moving across the screen
 * would jump by pixels). A seek, a pause or a reading far off is taken at once.
 */
class SmoothPosition {
    private var position = Double.NaN
    private var at = 0L

    fun at(target: Long, nowMs: Long, playing: Boolean): Long {
        val guess = position + if (playing) (nowMs - at).toDouble() else 0.0
        position = if (position.isNaN() || !playing || kotlin.math.abs(target - guess) > 400) target.toDouble()
            else guess + (target - guess) * 0.08
        at = nowMs
        return position.toLong()
    }
}

/** The values presets read as song1 to song16, at [nowMs] (elapsedRealtime); the story's after them, at [smooth]'s pace. */
fun songVars(c: SongClock, nowMs: Long, out: FloatArray, fade: LyricFade = LyricFade.NONE, smooth: SmoothPosition? = null) {
    val position = c.positionMs + if (c.playing) (nowMs - c.atMs).coerceAtLeast(0) else 0
    val sung = c.lineStartMs >= 0 && position >= c.lineStartMs
    val lineLength = (c.lineEndMs - c.lineStartMs).coerceAtLeast(1)
    val lineProgress = if (sung) ((position - c.lineStartMs).toFloat() / lineLength).coerceIn(0f, 1f) else 0f
    out[0] = if (c.durationMs > 0) (position.toFloat() / c.durationMs).coerceIn(0f, 1f) else 0f
    out[1] = lineProgress
    out[2] = if (sung) (position - c.lineStartMs) / 1000f else 0f
    // By hand, not with Color.red(): these run in plain JVM tests too.
    out[3] = (c.accent shr 16 and 0xff) / 255f
    out[4] = (c.accent shr 8 and 0xff) / 255f
    out[5] = (c.accent and 0xff) / 255f
    out[6] = (c.deep shr 16 and 0xff) / 255f
    out[7] = (c.deep shr 8 and 0xff) / 255f
    out[8] = (c.deep and 0xff) / 255f
    out[9] = c.seed
    // One after the other, never both half there; with nothing to fade out, the new line comes at once.
    val k = (nowMs - fade.atMs).toFloat() / FADE_MS
    out[10] = if (!fade.now) 0f else if (fade.before) ease((k - 0.5f) * 2) else ease(k)
    out[11] = position / 1000f
    out[12] = c.words.toFloat()
    out[13] = if (sung) lineProgress * c.words else 0f
    out[14] = if (c.playing) 1f else 0f
    out[15] = if (fade.before) 1f - ease(k * 2) else 0f
    if (c.story == null && c.painted == null && c.kinetic == null && c.liquid == null && c.tiles == null) return
    val smoothed = smooth?.at(position, nowMs, c.playing) ?: position
    c.story?.vars(smoothed, c.ring, out)
    c.painted?.vars(smoothed, c.ring, out)
    c.kinetic?.vars(smoothed, c.kineticLine, c.ring, out)
    c.liquid?.vars(smoothed, out)
    c.tiles?.vars(smoothed, c.ring, out)
}

/** The line being sung at [positionMs]: its index, or -1 before the first. */
fun lyricIndex(lines: List<Lyric>, positionMs: Long): Int {
    var low = 0
    var high = lines.size - 1
    var found = -1
    while (low <= high) {
        val mid = (low + high) / 2
        if (lines[mid].startMs <= positionMs) { found = mid; low = mid + 1 } else high = mid - 1
    }
    return found
}

/** A number of the song's own, 0..1, the same each time it plays: presets choose their look from it. */
fun songSeed(title: String, artist: String): Float {
    var hash = 0x811c9dc5.toInt()
    for (c in "${artist.trim().lowercase()}\u0000${title.trim().lowercase()}") {
        hash = (hash xor c.code) * 0x01000193
    }
    return (hash.toLong() and 0xffffffffL) / 4294967296f
}

/** The words of a lyric line, as presets count them. */
fun words(line: String): List<String> = line.split(' ', '\t').filter { it.isNotBlank() }

internal fun pixels(bitmap: Bitmap): ByteBuffer {
    val buffer = ByteBuffer.allocateDirect(bitmap.width * bitmap.height * 4).order(ByteOrder.nativeOrder())
    bitmap.copyPixelsToBuffer(buffer)
    buffer.rewind()
    bitmap.recycle()
    return buffer
}

/**
 * Where the picture is in [argb] once black bars are left out: left, top, right, bottom (exclusive). A bar is a run of
 * rows or columns along an edge that are nearly all black; at most a quarter of each side goes.
 */
fun pictureBounds(width: Int, height: Int, argb: IntArray): List<Int> {
    fun dark(p: Int) = maxOf(p shr 16 and 0xff, p shr 8 and 0xff, p and 0xff) < 28
    fun row(y: Int) = (0 until width).count { dark(argb[y * width + it]) } >= width * 0.97
    fun column(x: Int) = (0 until height).count { dark(argb[it * width + x]) } >= height * 0.97
    var top = 0
    while (top < height / 4 && row(top)) top++
    var bottom = height
    while (bottom > height - height / 4 && row(bottom - 1)) bottom--
    var left = 0
    while (left < width / 4 && column(left)) left++
    var right = width
    while (right > width - width / 4 && column(right - 1)) right--
    // All dark: a black cover, not bars.
    return if (top >= height / 4 && bottom <= height - height / 4) listOf(0, 0, width, height) else listOf(left, top, right, bottom)
}

/** The cover, cut square from the middle without black bars, [size] across; without one, a gradient in the cover's colours. */
private fun coverBitmap(cover: Bitmap?, accent: Int, deep: Int, size: Int): Bitmap {
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    if (cover != null) {
        // Video thumbnails come with black bars: the picture is what is inside them.
        val argb = IntArray(cover.width * cover.height).also { cover.getPixels(it, 0, cover.width, 0, 0, cover.width, cover.height) }
        val (x0, y0, x1, y1) = pictureBounds(cover.width, cover.height, argb)
        val side = minOf(x1 - x0, y1 - y0)
        val left = x0 + (x1 - x0 - side) / 2
        val top = y0 + (y1 - y0 - side) / 2
        canvas.drawBitmap(cover, Rect(left, top, left + side, top + side), Rect(0, 0, size, size), Paint(Paint.FILTER_BITMAP_FLAG))
    } else {
        val paint = Paint().apply { shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), accent, deep, Shader.TileMode.CLAMP) }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
    }
    return out
}

fun coverImage(cover: Bitmap?, accent: Int, deep: Int): SongImage =
    SongImage(COVER, COVER_SIZE, COVER_SIZE, pixels(coverBitmap(cover, accent, deep, COVER_SIZE)))

/**
 * The lettering of a lyric-video preset: its font, read from the app's assets once, and the characters past ASCII it
 * has (read from the font file; both have all of printable ASCII). Until it is loaded, the system's bold sans serif.
 */
enum class Lettering(
    private val file: String, private val chars: String,
    /** From row to row, in text sizes. */
    val row: Float,
    /** Words in capitals; else as the lyrics have them. */
    private val upper: Boolean = true,
    /** The weight of a font that has them all in one file. */
    private val weight: Int = 0,
    /** Its other axes, as font variation settings. */
    private val axes: String = "",
) {
    /** Edo SZ, a brush face, white with a soft shadow. */
    BRUSH("fonts/Edo-SZ.ttf", BRUSH_CHARS, 1.02f),
    /** Londrina Solid, a condensed display face, for the story preset: letters come in one by one. */
    STORY("fonts/LondrinaSolid-Regular.ttf", STORY_CHARS, 0.98f),
    /** Patrick Hand SC, hand-printed capitals, for the painted preset. */
    PAINT("fonts/PatrickHandSC-Regular.ttf", PAINT_CHARS, 0.98f),
    /** Anton, heavy tall capitals, each word drawn by itself for the kinetic preset to move. */
    KINETIC("fonts/Anton-Regular.ttf", ANTON_CHARS, 1.34f),
    /** Yanone Kaffeesatz, a narrow sans in bold, for the liquid preset: sentence case, from the left. */
    LIQUID("fonts/YanoneKaffeesatz.ttf", YANONE_CHARS, 1.12f, upper = false, weight = 700),
    /** Jost, a geometric sans in extra bold, for the tiled floor. */
    TILE("fonts/Jost.ttf", JOST_CHARS, 1.08f, weight = 800),
    /** Oswald, a tall narrow sans, for the black tiles. */
    BLACK("fonts/Oswald.ttf", OSWALD_CHARS, 1.22f, weight = 600),
    /** Baloo 2, round and cheerful, for the pool. */
    POOL("fonts/Baloo2.ttf", BALOO_CHARS, 1.14f, weight = 800),
    /** Montserrat, a wide geometric sans in extra bold, for Bee Nation. */
    SUNSET("fonts/Montserrat.ttf", MONTSERRAT_CHARS, 1.14f, weight = 800),
    /** Barlow Condensed, a tall narrow sans, for the neon scope. */
    SCOPE("fonts/BarlowCondensed-SemiBold.ttf", BARLOW_CHARS, 1.1f, upper = false),
    /** Quicksand, a round friendly sans, for the glass bars. */
    GLASS("fonts/Quicksand.ttf", QUICKSAND_CHARS, 1.14f, upper = false, weight = 700),
    /** Raleway, a light wide sans, for the cover tunnel. */
    TUNNEL("fonts/Raleway.ttf", RALEWAY_CHARS, 1.14f, upper = false, weight = 500),
    /** Doto, letters of round dots, for the night deck's display. */
    DECK("fonts/Doto.ttf", DOTO_CHARS, 1.14f, upper = false, weight = 800, axes = ", 'ROND' 100"),
    /** Dancing Script, a festive handwriting, engraved on the Christmas room's plaque. */
    XMAS("fonts/DancingScript.ttf", DANCING_CHARS, 1.14f, upper = false, weight = 700),
    /** Figtree, a friendly geometric sans, under the cover in the planted tank. */
    PLANTED("fonts/Figtree.ttf", FIGTREE_CHARS, 1.14f, upper = false, weight = 600),
    /** Comfortaa, a round geometric sans, for the words of light among the jellyfish. */
    JELLY("fonts/Comfortaa.ttf", COMFORTAA_CHARS, 1.14f, upper = false, weight = 600);

    @Volatile var typeface: Typeface? = null
        private set

    /** A "Now playing" preset's. */
    val nowPlaying: Boolean get() = timed || this == XMAS || this == PLANTED || this == JELLY

    /** One with a progress bar and the times at its ends. */
    val timed: Boolean get() = this == SCOPE || this == GLASS || this == TUNNEL || this == DECK

    /** A "Now playing" preset that reads songsound (viz/NowSound.kt). */
    val readsSound: Boolean get() = timed

    fun load(context: Context): Typeface =
        typeface ?: runCatching {
            if (weight == 0) Typeface.createFromAsset(context.assets, file)
            else Typeface.Builder(context.assets, file).setFontVariationSettings("'wght' $weight$axes").build()
        }
            .getOrDefault(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)).also { typeface = it }

    /**
     * Whether the font draws [s] itself. Paint.hasGlyph cannot tell: it counts the system's fallback fonts too, which
     * would draw Ă or ♪ in another face.
     */
    fun has(s: String): Boolean = s.all { it in ' '..'~' || it in chars }

    /** [line] in words, in capitals unless this lettering keeps the case, as the font can write it. */
    fun capitals(line: String): List<String> = words(withoutMissing(if (upper) line.uppercase() else line, ::has))

    internal fun paint(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        typeface = this@Lettering.typeface ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
}

/** The lettering a preset draws its words in, by the preset's name. */
fun letteringFor(preset: String): Lettering = preset.lowercase().let {
    when {
        "story" in it -> Lettering.STORY
        "painted" in it -> Lettering.PAINT
        "kinetic typography" in it -> Lettering.KINETIC
        "liquid" in it -> Lettering.LIQUID
        "tiled floor" in it -> Lettering.TILE
        "black tiles" in it -> Lettering.BLACK
        "water" in it -> Lettering.POOL
        "bee nation" in it -> Lettering.SUNSET
        "neon scope" in it -> Lettering.SCOPE
        "glass bars" in it -> Lettering.GLASS
        "cover tunnel" in it -> Lettering.TUNNEL
        "night deck" in it -> Lettering.DECK
        "christmas room" in it -> Lettering.XMAS
        "planted aquascape" in it -> Lettering.PLANTED
        "moon jellyfish" in it -> Lettering.JELLY
        else -> Lettering.BRUSH
    }
}

/** Loads the letterings; the brush is what presets get until they say otherwise. */
fun loadLettering(context: Context) = Lettering.entries.forEach { it.load(context) }

/**
 * [text] with only what the font can draw ([has]): a letter it lacks as its plain letter (the brush has no Ă, Ș or Ț),
 * anything else it lacks left out, since a character from another font would stand out.
 */
fun withoutMissing(text: String, has: (String) -> Boolean): String = buildString {
    for (c in text) {
        val s = c.toString()
        if (c.isWhitespace() || has(s)) { append(c); continue }
        val plain = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).firstOrNull()
        if (plain != null && plain != c && has(plain.toString())) append(plain)
    }
}

/** Every character past ASCII that Edo SZ has. */
private const val BRUSH_CHARS = "¡¢£¥¦§¨©ª«¬®°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿ" +
    "ıŁłŒœŠšŸŽžƒˆˇˉ˘˙˚˛˜˝;–—‘’‚“”„†‡•…‰‹›⁄€™Ω∂∆∏∑−∕∙√∞∫≈≠≤≥◊ﬁﬂ"

/** Every character past ASCII that Londrina Solid has. */
private const val STORY_CHARS = "¡¢£¤¥¦§¨©ª«¬®°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿ" +
    "ĳŒœŠšŸŽžƒˆ˜–—‘’‚“”„†‡•…‰‹›€™⅛⅜⅝⅞●ﬀﬁﬂﬃﬄ"

/** Every character past ASCII that Patrick Hand SC has. */
private const val PAINT_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİĲĳĴĵĶķĹĺĻļĽľĿŀŁłŃńŅņŇňŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžƒƠơƯưǍǎǏǐǑǒǓǔǺǻǼǾǿȘșȚțʼˆˇ˘˙˚˛˜˝˳̛̣̥̦̀́̃̉̏ΩλμπḀḁḾḿẀẁẂẃẄẅẠạẢảẤấẦầẨẩẪẫẬậẮắẰằẲẳẴẵẶặẸẹẺẻẼẽẾếỀềỂểỄễỆệỈỉỊịỌọỎỏỐốỒồỔổỖỗỘộỚớỜờỞởỠỡỢợỤụỦủỨứỪừỬửỮữỰựỲỳỴỵỶỷỸỹ–—‘’‚“”„†‡•…‰‹›⁄⁰⁴⁵⁶⁷⁸⁹ⁿ₣₤₧₫€™∑−√∞∫≈≠≤≥◊♥❛❜❝❞❦❧"

/** Every character past ASCII that Anton has. */
private const val ANTON_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŉŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžſƀƁƆƇƈƉƊƎƏƐƑƒƓƔƖƗƘƙƚƛƜƝƞƟƠơƤƥƩƬƭƮƯưƱƲƳƴƵƶƷƸƹǀǁǂǃǄǅǆǇǈǉǊǋǌǍǎǏǐǑǒǓǔǕǖǗǘǙǚǛǜǝǞǟǠǡǢǣǤǥǦǧǨǩǪǫǬǭǮǯǰǱǲǳǴǵǸǹǺǻǼǽǾǿȀȁȂȃȄȅȆȇȈȉȊȋȌȍȎȏȐȑȒȓȔȕȖȗȘșȚțȞȟȠȢȣȦȧȨȩȪȫȬȭȮȯȰȱȲȳȷȺȻȼȽȾɁɂɃɄɅɆɇɈɉɊɋɌɍɎɏɑɓɔɖɗəɛɠɣɥɦɨɩɪɫɬɯɲɵɽɾʃʈʉʊʋʌʒʔʕʘʝʰʷʹʺʻʼʾʿˀˆˇˈˉˊˋˌ˗˘˙˚˛˜˝ˮ̴̵̧̨̛̣̤̥̦̩̭̮̯̰̱̲̀́̂̃̄̆̇̈̉̊̋̌̍̏̐̑̒̓͘ΔΣΩπᵽᶻ᷊᷄᷅᷆᷇ḀḁḂḃḄḅḆḇḈḉḊḋḌḍḎḏḐḑḒḓḔḕḖḗḘḙḚḛḜḝḞḟḠḡḢḣḤḥḦḧḨḩḪḫḬḭḮḯḰḱḲḳḴḵḶḷḸḹḺḻḼḽḾḿṀṁṂṃṄṅṆṇṈṉṊṋṌṍṎṏṐṑṒṓṔṕṖṗṘṙṚṛṜṝṞṟṠṡṢṣṤṥṦṧṨṩṪṫṬṭṮṯṰṱṲṳṴṵṶṷṸṹṺṻṼṽṾṿẀẁẂẃẄẅẆẇẈẉẊẋẌẍẎẏẐẑẒẓẔẕẗẞẠạẢảẤấẦầẨẩẪẫẬậẮắẰằẲẳẴẵẶặẸẹẺẻẼẽẾếỀềỂểỄễỆệỈỉỊịỌọỎỏỐốỒồỔổỖỗỘộỚớỜờỞởỠỡỢợỤụỦủỨứỪừỬửỮữỰựỲỳỴỵỶỷỸỹ‐‒–—―‘’‚“”„†‡•…‰′″‹›⁄⁒⁰⁴⁵⁶⁷⁸⁹₀₁₂₃₄₅₆₇₈₉₡₣₤₦₧₩₫€₭₱₲₵₹₺₼₽ℓ№™Ω℮⅓⅔⅛⅜⅝⅞←↑→↓∂∅∆∏∑−∕∙√∞∫≈≠≤≥■□▲△▶▷▼▽◀◁◆◇◊⟨⟩ⱠⱡⱢⱣⱤⱥⱦⱭⱲⱳꜦꜧꝀꝁ꞉꞊ꞋꞌꞍꞨꞩꞪꞭꞮꞲꞳꞴꞵꞶꞷꞸꞹꭓﬁﬂ"

/** Every character past ASCII that Yanone Kaffeesatz has. */
private const val YANONE_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĊċČčĎďĐđĒēĖėĘęĚěĞğĠġĢģĦħĨĩĪīĮįİıĲĳĶķĹĺĻļĽľĿŀŁłŃńŅņŇňŉŌōŐőŒœŔŕŖŗŘřŚśŞşŠšŢţŤťŨũŪūŮůŰűŲųŴŵŶŷŸŹźŻżŽžſƒƠơƯưȘșȚțȷˆˇˉ˘˙˚˛˜˝̵̧̨̛̣̦̀́̂̃̄̆̇̈̉̊̋̌ΓΔΠΩμπЀЁЂЃЄЅІЇЈЉЊЋЌЍЎЏАБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯабвгдежзийклмнопрстуфхцчшщъыьэюяѐёђѓєѕіїјљњћќѝўџѢѣѪѫѴѵҐґҚқҜҝҢңҰұҸҹӘәẀẁẂẃẄẅẞẠạẢảẤấẦầẨẩẪẫẬậẮắẰằẲẳẴẵẶặẸẹẺẻẼẽẾếỀềỂểỄễỆệỈỉỊịỌọỎỏỐốỒồỔổỖỗỘộỚớỜờỞởỠỡỢợỤụỦủỨứỪừỬửỮữỰựỲỳỴỵỶỷỸỹ–—‘’‚“”„†‡•…‰‹›⁄⁴€₮₴₸ℓ№™Ω℮∂∆∏∑−∕∙√∞∫≈≠≤≥◊ﬁﬂ"

/** Every character past ASCII that Jost has. */
private const val JOST_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŉŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžƒȒȓȘșȚțȷˆˇ˘˙˚˛˜˝̧̨̦̀́̂̃̄̆̇̈̊̋̌̒ΔΩμπЀЁЃЌЍЎАБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯабвгдежзийклмнопрстуфхцчшщъыьэюяѐёѓќѝўẀẁẂẃẄẅẆẇẈẉẞỲỳ‐‒–—‘’‚“”„†‡•…‰‱‹›‽⁄⁰⁴⁵⁶⁷⁸⁹₀₁₂₃₄₅₆₇₈₉€₽™⅐⅑⅒⅓⅔⅕⅖⅗⅘⅙⅚⅛⅜⅝⅞∂∅∏∑−∕∙√∞∫≈≠≤≥◊０１２３４５６７８９"

/** Every character past ASCII that Oswald has. */
private const val OSWALD_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŉŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžſƏƒƠơƯưƷǄǅǆǇǈǉǊǋǌǍǎǓǔǤǥǦǧǨǩǪǫǮǯǱǲǳǴǵǺǻǼǽǾǿȀȁȂȃȄȅȆȇȈȉȊȋȌȍȎȏȐȑȒȓȔȕȖȗȘșȚțȞȟȪȫȬȭȰȱȲȳȷəʒʻʼˆˇˉ˘˙˚˛˜˝̵̧̨̛̣̤̦̮̱̀́̂̃̄̆̇̈̉̊̋̌̏̑̒ΠπЀЁЂЃЄЅІЇЈЉЊЋЌЍЎЏАБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯабвгдежзийклмнопрстуфхцчшщъыьэюяѐёђѓєѕіїјљњћќѝўџѢѣѪѫѲѳѴѵҊҋҌҍҎҏҐґҒғҔҕҖҗҘҙҚқҜҝҞҟҠҡҢңҤҥҦҧҨҩҪҫҬҭҮүҰұҲҳҴҵҶҷҸҹҺһҼҽҾҿӀӁӂӃӄӅӆӇӈӉӊӋӌӍӎӏӐӑӒӓӔӕӖӗӘәӚӛӜӝӞӟӠӡӢӣӤӥӦӧӨөӪӫӬӭӮӯӰӱӲӳӴӵӶӷӸӹӺӻӼӽӾӿԐԑԒԓԜԝԤԥԦԧԨԩԮԯḂḃḊḋḞḟṀṁṖṗṠṡṪṫẀẁẂẃẄẅẞẠạẢảẤấẦầẨẩẪẫẬậẮắẰằẲẳẴẵẶặẸẹẺẻẼẽẾếỀềỂểỄễỆệỈỉỊịỌọỎỏỐốỒồỔổỖỗỘộỚớỜờỞởỠỡỢợỤụỦủỨứỪừỬửỮữỰựỲỳỴỵỶỷỸỹ‐–—‘’‚“”„†‡•…‰′″‹›⁄⁒⁴₡₣₤₦₧₩₫€₭₮₱₲₴₵₸₹₺₼₽ℓ№™KÅ℮∂∅∏∑−∕∙√∞∫≈≠≤≥◊⟨⟩ﬁﬂ"

/** The characters past ASCII that Baloo 2 has, Indian scripts aside. */
private const val BALOO_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŉŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžƏƒƠơƯưǄǅǆǇǈǉǊǋǌǍǎǏǐǑǒǓǔǕǖǗǘǙǚǛǜǦǧǪǫǺǻǼǽǾǿȀȁȂȃȄȅȆȇȈȉȊȋȌȍȎȏȐȑȒȓȔȕȖȗȘșȚțȪȫȬȭȰȱȲȳȷɑəɡʻʼʾʿˆˇˈˉˊˋˌ˘˙˚˛˜˝̧̨̛̣̤̦̮̱̀́̂̃̄̆̇̈̉̊̋̌̏̑̒πḈḉḌḍḎḏḔḕḖḗḜḝḠḡḤḥḪḫḮḯḶḷḸḹḺḻṂṃṄṅṆṇṈṉṌṍṎṏṐṑṒṓṚṛṜṝṞṟṠṡṢṣṤṥṦṧṨṩṬṭṮṯṸṹṺṻẀẁẂẃẄẅẎẏẒẓẗẞẠạẢảẤấẦầẨẩẪẫẬậẮắẰằẲẳẴẵẶặẸẹẺẻẼẽẾếỀềỂểỄễỆệỈỉỊịỌọỎỏỐốỒồỔổỖỗỘộỚớỜờỞởỠỡỢợỤụỦủỨứỪừỬửỮữỰựỲỳỴỵỶỷỸỹ‐‒–—―‘’‚“”„†‡•…‰′″‹›⁄⁰⁴⁵⁶⁷⁸⁹⁽⁾ⁿ₀₁₂₃₄₅₆₇₈₉₍₎₡₣₤₦₧₩₪₫€₭₮₱₲₵₹₺₼₽ℓ№℗℠™Ω℮⅓⅔⅛⅜⅝⅞←↑→↓∂∅∆∏∑−∕∙√∞∫≈≠≤≥"

/** Every character past ASCII that Montserrat has. */
private const val MONTSERRAT_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŉŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžſƀƁƂƃƆƇƈƉƊƋƌƎƏƐƑƒƓƔƖƗƘƙƚƛƜƝƞƟƠơƤƥƦƩƬƭƮƯưƱƲƳƴƵƶƷƸƹǀǁǂǃǄǅǆǇǈǉǊǋǌǍǎǏǐǑǒǓǔǕǖǗǘǙǚǛǜǝǞǟǠǡǢǣǤǥǦǧǨǩǪǫǬǭǮǯǰǱǲǳǴǵǸǹǺǻǼǽǾǿȀȁȂȃȄȅȆȇȈȉȊȋȌȍȎȏȐȑȒȓȔȕȖȗȘșȚțȜȝȞȟȠȢȣȦȧȨȩȪȫȬȭȮȯȰȱȲȳȷȺȻȼȽȾɁɂɃɄɅɆɇɈɉɊɋɌɍɎɏɐɑɓɔɖɗɘəɛɜɟɠɣɤɥɦɨɩɪɫɬɯɱɲɴɵɽɾʀʃʇʈʉʊʋʌʎʒʔʕʘʝʰʷʸʹʺʻʼʽʾʿˀˁˆˇˈˉˊˋˌ˗˘˙˚˛˜˝ˬˮ˻˼̴̵̶̷̸̧̨̛̠̣̤̥̦̩̭̮̯̰̱̲̀́̂̃̄̆̇̈̉̊̋̌̍̏̐̑̒̓̕͏͘͜͟͢͝͡ΔΛΧΩλμπχЀЁЂЃЄЅІЇЈЉЊЋЌЍЎЏАБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯабвгдежзийклмнопрстуфхцчшщъыьэюяѐёђѓєѕіїјљњћќѝўџѢѣѪѫѲѳѴѵҊҋҌҍҎҏҐґҒғҔҕҖҗҘҙҚқҜҝҞҟҠҡҢңҤҥҦҧҨҩҪҫҬҭҮүҰұҲҳҴҵҶҷҸҹҺһҼҽҾҿӀӁӂӃӄӅӆӇӈӉӊӋӌӍӎӏӐӑӒӓӔӕӖӗӘәӚӛӜӝӞӟӠӡӢӣӤӥӦӧӨөӪӫӬӭӮӯӰӱӲӳӴӵӶӷӸӹӺӻӼӽӾӿԐԑԒԓԚԛԜԝԤԥԦԧԨԩԮԯᴺᵃᵉᵋᵒᵓᵘᵛᵻᵽᵾᶑᶤᶶᶻᶿ᷊᷄᷅᷆᷇᷈᷉ḀḁḂḃḄḅḆḇḈḉḊḋḌḍḎḏḐḑḒḓḔḕḖḗḘḙḚḛḜḝḞḟḠḡḢḣḤḥḦḧḨḩḪḫḬḭḮḯḰḱḲḳḴḵḶḷḸḹḺḻḼḽḾḿṀṁṂṃṄṅṆṇṈṉṊṋṌṍṎṏṐṑṒṓṔṕṖṗṘṙṚṛṜṝṞṟṠṡṢṣṤṥṦṧṨṩṪṫṬṭṮṯṰṱṲṳṴṵṶṷṸṹṺṻṼṽṾṿẀẁẂẃẄẅẆẇẈẉẊẋẌẍẎẏẐẑẒẓẔẕẖẗẘẙẚẛẞẠạẢảẤấẦầẨẩẪẫẬậẮắẰằẲẳẴẵẶặẸẹẺẻẼẽẾếỀềỂểỄễỆệỈỉỊịỌọỎỏỐốỒồỔổỖỗỘộỚớỜờỞởỠỡỢợỤụỦủỨứỪừỬửỮữỰựỲỳỴỵỶỷỸỹ‐‒–—―‘’‚“”„†‡•…‰′″‹›⁄⁒⁰ⁱ⁴⁵⁶⁷⁸⁹ⁿ₀₁₂₃₄₅₆₇₈₉₡₣₤₦₧₩₫€₭₮₱₲₴₵₸₹₺₼₽₿ℓ№™ΩKÅ℮⅄⅓⅔⅛⅜⅝⅞Ↄↄ←↑→↓↔↕↖↗↘↙∂∅∆∏∑−∕∙√∞∫≈≠≤≥Ⓐⓐ■□▲△▶▷▼▽◀◁◆◇◊◌⟨⟩ⱠⱡⱢⱣⱤⱥⱦⱭⱮⱯⱲⱳꜗꜘꜙꜚꜦꜧꝀꝁ꞉꞊ꞋꞌꞍꞒꞓꞨꞩꞪꞫꞭꞮꞱꞲꞳꞴꞵꞶꞷꞸꞹꟇꟈꟋꟌꟍꟚꟛꟜꭓ"

/** The characters past ASCII that BarlowCondensed has, of those lyrics in European languages use. */
private const val BARLOW_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĭĮįİıĳĴĵĶķĹĺĻļĽľŀŁłŃńŅņŇňŊŋŌōŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžȘșȚț–—‘’‚“”„•…€"

/** The characters past ASCII that Quicksand has, of those lyrics in European languages use. */
private const val QUICKSAND_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŉŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžȘșȚț–—‘’‚“”„•…€"

/** The characters past ASCII that Raleway has, of those lyrics in European languages use. */
private const val RALEWAY_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŉŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžȘșȚț–—‘’‚“”„•…€"

/** The characters past ASCII that Doto has, of those lyrics in European languages use. */
private const val DOTO_CHARS = "¡¢£¥§¨©ª«®¯°´¶·¸º»¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĊċČčĎďĐđĒēĖėĘęĚěĞğĠġĢģĦħĪīĮįİıĶķĹĺĻļĽľŁłŃńŅņŇňŐőŒœŔŕŘřŚśŞşŠšŤťŪūŮůŰűŲųŴŵŶŷŸŹźŻżŽžȘșȚț–—‘’‚“”„•…€"

/** The characters past ASCII that Dancing Script has, of those lyrics in European languages use. */
private const val DANCING_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŉŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžȘșȚț–—‘’‚“”„•…€"

/** The characters past ASCII that Figtree has, of those lyrics in European languages use. */
private const val FIGTREE_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĪīĮįİıĲĳĴĵĶķĹĺĻļĽľŁłŃńŅņŇňŊŋŌōŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŤťŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžȘșȚț–—‘’‚“”„•…€"

/** The characters past ASCII that Comfortaa has, of those lyrics in European languages use. */
private const val COMFORTAA_CHARS = "¡¢£¤¥¦§¨©ª«¬®¯°±²³´µ¶·¸¹º»¼½¾¿ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖ×ØÙÚÛÜÝÞßàáâãäåæçèéêëìíîïðñòóôõö÷øùúûüýþÿĀāĂăĄąĆćĈĉĊċČčĎďĐđĒēĔĕĖėĘęĚěĜĝĞğĠġĢģĤĥĦħĨĩĪīĬĭĮįİıĲĳĴĵĶķĸĹĺĻļĽľĿŀŁłŃńŅņŇňŊŋŌōŎŏŐőŒœŔŕŖŗŘřŚśŜŝŞşŠšŢţŤťŦŧŨũŪūŬŭŮůŰűŲųŴŵŶŷŸŹźŻżŽžȘșȚț–—‘’‚“”„•…€"

/** Whether the brush font draws [s] itself. */
fun brushHas(s: String): Boolean = Lettering.BRUSH.has(s)

/**
 * [all] in up to [maxRows] rows, the widest as narrow as can be: the rows' word ranges, and the text size that lets them
 * fill [width] by [height] (rows a little closer than the size), at most [maxSize]. Rows are added only while the size
 * would be under [minSize], so lines keep about the same size from song to song.
 */
internal fun layout(
    lettering: Lettering, all: List<String>, width: Float, height: Float, maxRows: Int, maxSize: Float, minSize: Float = 0f,
): Pair<List<IntRange>, Float> {
    val probe = lettering.paint(100f)
    val space = probe.measureText(" ")
    val w = all.map { probe.measureText(it) }
    fun rowWidth(r: IntRange) = r.sumOf { w[it].toDouble() }.toFloat() + space * (r.last - r.first)
    var best: Pair<List<IntRange>, Float> = listOf(all.indices) to 1f
    for (rows in 1..minOf(maxRows, all.size)) {
        // The split into [rows] rows whose widest row is narrowest: few words, so every split is tried.
        var bestSplit: List<IntRange>? = null
        var bestWidth = Float.MAX_VALUE
        fun split(start: Int, left: Int, acc: List<IntRange>) {
            if (left == 1) {
                val all2 = acc + listOf(start until all.size)
                val widest = all2.maxOf { rowWidth(it) }
                if (widest < bestWidth) { bestWidth = widest; bestSplit = all2 }
                return
            }
            for (end in start + 1..all.size - left + 1) split(end, left - 1, acc + listOf(start until end))
        }
        // More rows only for a line that would otherwise be small.
        if (rows > 2 && best.second >= minSize) break
        if (all.size <= 30 || rows <= 2) split(0, rows, emptyList())
        val chosen = bestSplit ?: continue
        val size = minOf(maxSize, 100f * width / bestWidth, height / (rows * maxOf(1.02f, lettering.row)))
        if (size > best.second + 0.5f) best = chosen to size
    }
    return best
}

/** Where rows go across their picture. */
enum class Align { LEFT, CENTRE, RIGHT }

/**
 * Draws [rows] of [all] in a [w] x [h] picture, centred down it and across it as [align] says: the shadow in blue first,
 * then the letters in red. Green, when [order]: each word's number (8 x (n + 1)), or for the story and painted fonts each letter's
 * place in the line, as a share of red (so it survives the letters' soft edges: green / red = place, 0..1).
 */
internal fun drawRows(
    canvas: Canvas, lettering: Lettering, all: List<String>, rows: List<IntRange>, size: Float, w: Int, h: Int,
    order: Boolean, align: Align = Align.CENTRE, spacing: Float = 0f,
    /** Where these letters' places begin and how many the whole line has, when it is drawn in more than one go. */
    first: Int = 0, total: Int = 0,
) {
    val paint = lettering.paint(size)
    val handDrawn = lettering == Lettering.STORY || lettering == Lettering.PAINT
    val shadow = lettering.paint(size).apply {
        color = Color.rgb(0, 0, 255)
        maskFilter = BlurMaskFilter(size * if (handDrawn) 0.05f else 0.07f, BlurMaskFilter.Blur.NORMAL)
    }
    val space = paint.measureText(" ")
    val rowHeight = if (spacing > 0f) spacing else size * lettering.row
    val top = (h - rowHeight * rows.size) / 2
    val margin = w * 0.03f
    val letters = (if (total > 0) total else all.sumOf { it.length }).coerceAtLeast(1)
    // The same line, the same letters first: a jitter from the letter's place, not a random one.
    fun jitter(n: Int) = ((n * 2654435761L) ushr 7 and 0xff) / 255f
    for (pass in 0..1) {
        var placed = first
        rows.forEachIndexed { r, row ->
            val rowWidth = row.sumOf { paint.measureText(all[it]).toDouble() }.toFloat() + space * (row.last - row.first)
            var x = when (align) {
                Align.LEFT -> margin
                Align.CENTRE -> (w - rowWidth) / 2
                Align.RIGHT -> w - margin - rowWidth
            }
            // Capitals only: the line sits on the middle of its row.
            val baseline = top + rowHeight * r + rowHeight * 0.5f + size * 0.36f
            for (i in row) {
                val word = all[i]
                when {
                    pass == 0 -> canvas.drawText(word, x, baseline + size * 0.035f, shadow)
                    handDrawn && order -> word.forEachIndexed { k, c ->
                        val place = ((placed + k + 0.6f * jitter(placed + k)) / (letters + 0.6f)).coerceIn(0f, 1f)
                        paint.color = Color.rgb(255, (place * 255).toInt(), 0)
                        canvas.drawText(c.toString(), x + paint.measureText(word, 0, k), baseline, paint)
                    }
                    else -> {
                        paint.color = Color.rgb(255, if (order) 8 * (minOf(i, MAX_WORDS - 1) + 1) else 0, 0)
                        canvas.drawText(word, x, baseline, paint)
                    }
                }
                if (pass == 1) placed += word.length
                x += paint.measureText(word) + space
            }
        }
    }
}

/** Title and artist in capitals: the title large, the artist under it, smaller. */
fun titleImage(title: String, artist: String, lettering: Lettering = Lettering.BRUSH): SongImage {
    val out = Bitmap.createBitmap(TITLE_W, TITLE_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    val big = lettering.capitals(title)
    val small = lettering.capitals(artist)
    if (big.isNotEmpty()) {
        val (rows, size) = layout(lettering, big, TITLE_W - 80f, TITLE_H * 0.62f, 2, 110f)
        val c = Canvas(out).apply { translate(0f, -TITLE_H * 0.12f) }
        drawRows(c, lettering, big, rows, size, TITLE_W, TITLE_H, order = false)
    }
    if (small.isNotEmpty()) {
        val (rows, size) = layout(lettering, small, TITLE_W - 160f, TITLE_H * 0.22f, 1, 56f)
        val c = Canvas(out).apply { translate(0f, TITLE_H * 0.36f) }
        drawRows(c, lettering, small, rows, size, TITLE_W, TITLE_H, order = false)
    }
    return SongImage(TITLE, TITLE_W, TITLE_H, pixels(out))
}

/**
 * The line being sung, in capitals. The brush: in up to five rows, at about the same size whatever its length. The story:
 * a short line of one or two words as one huge row, a longer one in up to three rows, placed across as [align] says.
 */
fun lyricImage(line: String, lettering: Lettering = Lettering.BRUSH, align: Align = Align.CENTRE, name: String = LYRIC): SongImage {
    val out = Bitmap.createBitmap(LYRIC_W, LYRIC_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    val all = lettering.capitals(line)
    if (all.isNotEmpty()) {
        val (rows, size) = when {
            lettering == Lettering.BRUSH -> layout(lettering, all, LYRIC_W - 56f, LYRIC_H - 24f, 5, LYRIC_MAX_SIZE, LYRIC_MIN_SIZE)
            lettering == Lettering.LIQUID -> layout(lettering, all, LYRIC_W - 72f, LYRIC_H - 30f, 2, 132f, 100f)
            lettering == Lettering.BLACK -> layout(lettering, all, LYRIC_W - 80f, LYRIC_H - 40f, 3, 150f, 96f)
            lettering == Lettering.POOL -> layout(lettering, all, LYRIC_W - 90f, LYRIC_H - 40f, 3, 150f, 96f)
            lettering == Lettering.SUNSET -> layout(lettering, all, LYRIC_W - 80f, LYRIC_H - 36f, 3, 132f, 84f)
            storyHuge(all) -> layout(lettering, all, LYRIC_W - 40f, LYRIC_H - 16f, 1, STORY_HUGE_SIZE)
            else -> layout(lettering, all, LYRIC_W - 64f, LYRIC_H - 24f, 3, STORY_MAX_SIZE, STORY_MIN_SIZE)
        }
        val across = when {
            lettering == Lettering.LIQUID -> Align.LEFT
            storyHuge(all) -> Align.CENTRE
            else -> align
        }
        drawRows(canvas, lettering, all, rows, size, LYRIC_W, LYRIC_H, order = true, align = across)
    }
    return SongImage(name, LYRIC_W, LYRIC_H, pixels(out), blank = all.isEmpty())
}

/** A story line short enough to fill the screen: one or two words, a dozen letters at most. */
fun storyHuge(words: List<String>): Boolean = words.size in 1..2 && words.sumOf { it.length } <= 12

/** The story's text sizes in the 1024-wide picture. */
const val STORY_HUGE_SIZE = 330f
const val STORY_MAX_SIZE = 110f
const val STORY_MIN_SIZE = 84f

/** The lyric's text size in the 1024-wide picture: lines are kept between these. */
const val LYRIC_MAX_SIZE = 100f
const val LYRIC_MIN_SIZE = 88f

/** The cover, small and blurred hard: a soft wash of its colours. Without a cover, the gradient [coverImage] makes. */
fun blurImage(cover: Bitmap?, accent: Int, deep: Int): SongImage = blurred(cover, accent, deep, BLUR, BLUR_SIZE, BLUR_SIZE / 14)

/** The cover blurred a little: shapes still show. */
fun softImage(cover: Bitmap?, accent: Int, deep: Int): SongImage = blurred(cover, accent, deep, SOFT, SOFT_SIZE, 3)

private fun blurred(cover: Bitmap?, accent: Int, deep: Int, name: String, size: Int, radius: Int): SongImage {
    val square = coverBitmap(cover, accent, deep, size)
    val argb = IntArray(size * size)
    square.getPixels(argb, 0, size, 0, 0, size, size)
    // Three box blurs are close to a gaussian.
    repeat(3) { boxBlur(argb, size, size, radius) }
    square.setPixels(argb, 0, size, 0, 0, size, size)
    return SongImage(name, size, size, pixels(square))
}

/** How light the cover is on the whole, 0..1: presets lift a dark cover and calm a light one. */
fun coverLight(cover: Bitmap?): Float {
    cover ?: return 0.35f
    val small = Bitmap.createScaledBitmap(cover, 24, 24, true)
    val argb = IntArray(24 * 24).also { small.getPixels(it, 0, 24, 0, 0, 24, 24) }
    if (small !== cover) small.recycle()
    return lightOf(argb)
}

/** The mean lightness of [argb], 0..1. */
fun lightOf(argb: IntArray): Float =
    if (argb.isEmpty()) 0f
    else argb.sumOf { p -> (0.3 * (p shr 16 and 0xff) + 0.59 * (p shr 8 and 0xff) + 0.11 * (p and 0xff)) / 255 }.toFloat() / argb.size

/** Blurs [argb] in place, rows then columns, each pixel the mean of those within [radius] (edges repeat). */
fun boxBlur(argb: IntArray, width: Int, height: Int, radius: Int) {
    if (radius < 1) return
    val line = IntArray(maxOf(width, height))
    fun pass(count: Int, length: Int, at: (Int, Int) -> Int) {
        for (n in 0 until count) {
            for (i in 0 until length) line[i] = argb[at(n, i)]
            var r = 0; var g = 0; var b = 0
            for (k in -radius..radius) { val p = line[k.coerceIn(0, length - 1)]; r += p shr 16 and 0xff; g += p shr 8 and 0xff; b += p and 0xff }
            val span = 2 * radius + 1
            for (i in 0 until length) {
                argb[at(n, i)] = (0xff shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                val out = line[(i - radius).coerceIn(0, length - 1)]
                val come = line[(i + radius + 1).coerceIn(0, length - 1)]
                r += (come shr 16 and 0xff) - (out shr 16 and 0xff)
                g += (come shr 8 and 0xff) - (out shr 8 and 0xff)
                b += (come and 0xff) - (out and 0xff)
            }
        }
    }
    pass(height, width) { y, x -> y * width + x }
    pass(width, height) { x, y -> y * width + x }
}

/** The cover's main [colours] in a row of [PALETTE_W], repeated to fill it (grey when there are none); alpha is how light the cover is. */
fun paletteImage(colours: List<Int>, light: Float = 0.35f): SongImage {
    val row = paletteRow(colours)
    val alpha = (light.coerceIn(0f, 1f) * 255).toInt().toByte()
    val buffer = ByteBuffer.allocateDirect(PALETTE_W * 4).order(ByteOrder.nativeOrder())
    for (c in row) buffer.put((c shr 16 and 0xff).toByte()).put((c shr 8 and 0xff).toByte()).put((c and 0xff).toByte()).put(alpha)
    buffer.rewind()
    return SongImage(PALETTE, PALETTE_W, 1, buffer)
}

fun paletteRow(colours: List<Int>): IntArray {
    val use = colours.ifEmpty { listOf(0xFF9A9A9A.toInt()) }
    return IntArray(PALETTE_W) { use[it % use.size] }
}
