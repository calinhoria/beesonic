package com.beesonic.tv.viz

/*
 * The liquid canvas preset: the cover as wet oil paint, and at each chorus put together again for a moment before it
 * melts. The shaders do the paint; this says when the chorus is, which the lyrics tell: it is what comes back.
 *
 * Values: song17  how far the cover is put together again, 0..1
 *         song18  1 when the song's lyrics show where its choruses are (else the preset goes by the music's rises)
 */

/** How long the cover takes to come together, stays, and melts again. */
private const val GATHER_S = 0.9f
private const val HOLD_S = 3.2f
private const val GONE_S = 5.2f

/** Choruses are at least this far apart. */
private const val APART_MS = 20_000L

/**
 * When the choruses begin: the first of each run of lines that the song sings more than once. A song with no run of two
 * such lines has its hook in a single line sung three times or more.
 */
fun chorusStarts(lines: List<Lyric>): List<Long> {
    val sung = lines.filter { it.text.isNotBlank() }
    val keys = sung.map { line -> words(line.text).joinToString(" ") { PaintBook.plain(it) } }
    val times = keys.groupingBy { it }.eachCount()
    // Runs of lines that come back, as first index and length.
    fun runs(often: Int): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        var i = 0
        while (i < keys.size) {
            if (times.getValue(keys[i]) < often) { i++; continue }
            var j = i
            while (j < keys.size && times.getValue(keys[j]) >= often) j++
            out += i to j - i
            i = j
        }
        return out
    }
    val found = runs(2).filter { (first, length) -> length >= 2 && keys.subList(first, first + length).toSet().size >= 2 }
        .ifEmpty { runs(3) }
    val starts = mutableListOf<Long>()
    for ((first, _) in found) {
        val at = sung[first].startMs
        if (starts.isEmpty() || at - starts.last() >= APART_MS) starts += at
    }
    return starts
}

/** The song's choruses, as the preset is told of them. */
class LiquidPlan(val choruses: List<Long>) {
    /** How far the cover is put together at [positionMs], 0..1. */
    fun reveal(positionMs: Long): Float {
        val start = choruses.lastOrNull { it <= positionMs } ?: return 0f
        val t = (positionMs - start) / 1000f
        fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        return if (t < HOLD_S) ease(t / GATHER_S) else 1f - ease((t - HOLD_S) / (GONE_S - HOLD_S))
    }

    fun vars(positionMs: Long, out: FloatArray) {
        out[16] = reveal(positionMs)
        out[17] = if (choruses.isEmpty()) 0f else 1f
    }
}

/** The longest phrase shown at once, in characters, and the longest a long line is taken to be sung. */
private const val PHRASE = 40
private const val SUNG_MS = 12_000L

/**
 * [lines] with the long ones (some songs' lyrics have a whole verse to a line) cut into phrases, after punctuation where
 * there is some, each given its share of the line's time by its length.
 */
fun phrases(lines: List<Lyric>): List<Lyric> = lines.flatMapIndexed { i, line ->
    if (line.text.length <= PHRASE) return@flatMapIndexed listOf(line)
    val parts = mutableListOf<String>()
    var part = ""
    for (word in words(line.text)) {
        if (part.isNotEmpty() && part.length + 1 + word.length > PHRASE) { parts += part; part = "" }
        part = if (part.isEmpty()) word else "$part $word"
        // A sentence or a clause ends here: so does the phrase, if there is enough of it.
        if (part.length >= PHRASE / 2 && word.last() in ".!?,;:") { parts += part; part = "" }
    }
    if (part.isNotEmpty()) parts += part
    val time = minOf(SUNG_MS, (lines.getOrNull(i + 1)?.startMs ?: (line.startMs + SUNG_MS)) - line.startMs).coerceAtLeast(0)
    val total = parts.sumOf { it.length }.coerceAtLeast(1)
    var before = 0
    parts.map { Lyric(line.startMs + time * before / total, it).also { _ -> before += it.length } }
}
