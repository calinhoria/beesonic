package com.beesonic.tv

import com.beesonic.tv.viz.Lyric
import com.beesonic.tv.viz.LyricFade
import com.beesonic.tv.viz.Lettering
import com.beesonic.tv.viz.letteringFor
import com.beesonic.tv.viz.storyHuge
import com.beesonic.tv.viz.NOW_FOLDER
import com.beesonic.tv.viz.PresetPack
import com.beesonic.tv.viz.PresetRotation
import com.beesonic.tv.viz.PresetOrder
import com.beesonic.tv.viz.VizPlan
import com.beesonic.tv.viz.SONG_FOLDER
import com.beesonic.tv.viz.SONG_VARS
import com.beesonic.tv.viz.SongClock
import com.beesonic.tv.viz.lyricIndex
import com.beesonic.tv.viz.boxBlur
import com.beesonic.tv.viz.brushHas
import com.beesonic.tv.viz.paletteRow
import com.beesonic.tv.viz.pictureBounds
import com.beesonic.tv.viz.secondsFor
import com.beesonic.tv.viz.CYCLE_AUTO
import com.beesonic.tv.viz.CYCLE_OFF
import com.beesonic.tv.viz.CYCLE_SONG
import com.beesonic.tv.viz.withoutMissing
import com.beesonic.tv.viz.songSeed
import com.beesonic.tv.viz.songVars
import com.beesonic.tv.viz.words
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongPresetsTest {
    @Test
    fun songValuesMoveOnWhilePlaying() {
        val clock = SongClock(
            positionMs = 10_000, atMs = 1_000, durationMs = 100_000, playing = true,
            lineStartMs = 9_000, lineEndMs = 13_000, words = 4, accent = 0xFFFF8000.toInt(), deep = 0xFF000040.toInt(), seed = 0.25f,
        )
        val v = FloatArray(SONG_VARS)
        // One second after the position was read: 11 s into the song, half-way through the line; the line's image
        // came 125 ms ago, after one with words: the old one is half gone, the new one not there yet.
        songVars(clock, 2_000, v, LyricFade(1_875, now = true, before = true))
        assertEquals(0.11f, v[0], 1e-4f)
        assertEquals(0.5f, v[1], 1e-4f)
        assertEquals(2f, v[2], 1e-4f)
        assertEquals(1f, v[3], 1e-4f)
        assertEquals(128 / 255f, v[4], 1e-4f)
        assertEquals(0f, v[5], 1e-4f)
        assertEquals(64 / 255f, v[8], 1e-4f)
        assertEquals(0.25f, v[9], 1e-4f)
        assertEquals(0f, v[10], 1e-4f)
        assertEquals(11f, v[11], 1e-4f)
        assertEquals(4f, v[12], 1e-4f)
        assertEquals(2f, v[13], 1e-4f)
        assertEquals(1f, v[14], 1e-4f)
        assertEquals(0.5f, v[15], 1e-4f)
        // Later the new one is half there and the old one gone.
        songVars(clock, 2_000, v, LyricFade(1_625, now = true, before = true))
        assertEquals(0.5f, v[10], 1e-4f)
        assertEquals(0f, v[15], 1e-4f)
        // With nothing before it, the new line starts at once.
        songVars(clock, 2_000, v, LyricFade(1_750, now = true, before = false))
        assertEquals(0.5f, v[10], 1e-4f)
        // Faded: the new line whole, the old one gone; a blank image shows nothing.
        songVars(clock, 5_000, v, LyricFade(1_800, now = true, before = true))
        assertEquals(1f, v[10], 1e-4f)
        assertEquals(0f, v[15], 1e-4f)
        songVars(clock, 1_900, v, LyricFade(1_800, now = false, before = false))
        assertEquals(0f, v[10], 1e-4f)
        assertEquals(0f, v[15], 1e-4f)
    }

    @Test
    fun pausedSongStandsStill() {
        val clock = SongClock(positionMs = 10_000, atMs = 1_000, durationMs = 100_000, playing = false)
        val v = FloatArray(SONG_VARS)
        songVars(clock, 60_000, v)
        assertEquals(10f, v[11], 1e-4f)
        assertEquals(0f, v[10], 1e-4f)
        assertEquals(0f, v[14], 1e-4f)
        assertEquals(0f, v[15], 1e-4f)
    }

    @Test
    fun lineAtPosition() {
        val lines = listOf(Lyric(1_000, "a"), Lyric(5_000, "b"), Lyric(9_000, "c"))
        assertEquals(-1, lyricIndex(lines, 500))
        assertEquals(0, lyricIndex(lines, 1_000))
        assertEquals(1, lyricIndex(lines, 8_999))
        assertEquals(2, lyricIndex(lines, 60_000))
        assertEquals(-1, lyricIndex(emptyList(), 1_000))
    }

    @Test
    fun seedIsTheSongsOwn() {
        val seed = songSeed("Plec Pe Marte", "Smiley")
        assertEquals(seed, songSeed(" plec pe marte ", "SMILEY"))
        assertNotEquals(seed, songSeed("Plec Pe Marte", "Cheloo"))
        assertTrue(seed in 0f..1f)
    }

    @Test
    fun wordsOfALine() {
        assertEquals(listOf("Plec", "pe", "Marte"), words("  Plec pe\tMarte "))
        assertTrue(words("   ").isEmpty())
    }

    @Test
    fun blackBarsAreLeftOut() {
        val w = 16
        val h = 12
        // A 16x12 thumbnail with two black rows above and below the picture.
        val argb = IntArray(w * h) { if (it / w < 2 || it / w >= 10) 0xFF000000.toInt() else 0xFF80C040.toInt() }
        assertEquals(listOf(0, 2, 16, 10), pictureBounds(w, h, argb))
        // A dark cover is a dark cover.
        assertEquals(listOf(0, 0, 16, 12), pictureBounds(w, h, IntArray(w * h) { 0xFF000000.toInt() }))
        assertEquals(listOf(0, 0, 16, 12), pictureBounds(w, h, IntArray(w * h) { 0xFF102030.toInt() or 0x00F0F0F0 }))
    }

    @Test
    fun lyricVideosChangeOnlyWithTheSong() {
        assertEquals(0, secondsFor("lyrics", CYCLE_AUTO, setOf("lyrics")))
        assertEquals(45, secondsFor("classic", CYCLE_AUTO, setOf("lyrics")))
        assertEquals(30, secondsFor("lyrics", 30, setOf("lyrics")))
        assertEquals(0, secondsFor("classic", CYCLE_SONG, setOf("lyrics")))
        assertEquals(0, secondsFor("classic", CYCLE_OFF, setOf("lyrics")))

        val folders = mapOf("milkdrop" to listOf("a", "b"), "milkdrop-full" to listOf("b", "c"), SONG_FOLDER to listOf("lyrics"), NOW_FOLDER to listOf("now"))
        fun groups(plan: VizPlan) = plan.groups({ folders.getValue(it) }, { it })
        assertEquals(listOf(listOf("a", "b")), groups(VizPlan()))
        assertEquals(4, groups(VizPlan(order = PresetOrder.ALL)).size)
        assertEquals(listOf(listOf("b", "lyrics")), groups(VizPlan(order = PresetOrder.FAVORITES, favorites = setOf("b", "lyrics"))))
        // With nothing starred, the pack's.
        assertEquals(listOf(listOf("a", "b")), groups(VizPlan(order = PresetOrder.FAVORITES)))
        assertTrue(VizPlan(order = PresetOrder.FAVORITES, favorites = setOf("lyrics")).usesSong(listOf("lyrics")))
        assertFalse(VizPlan().usesSong(listOf("lyrics")))

        val inOrder = PresetRotation(listOf(3), Random(1), inOrder = true)
        assertEquals(listOf(0, 1, 2, 0), List(4) { inOrder.next()!!.second })
        assertEquals(2, inOrder.previous()!!.second)
        inOrder.jump(0 to 1)
        assertEquals(2, inOrder.next()!!.second)
    }

    @Test
    fun lettersTheBrushLacksLoseTheirMarks() {
        val brush = setOf('A', 'S', 'T', 'Â', 'Î', 'R', 'E', 'O', 'P', 'Ț').map { it.toString() }.toSet()
        assertEquals("ȘTAR ÎS", withoutMissing("ȘTAR ÎS") { true })
        assertEquals("STAR ÎS PE", withoutMissing("ȘTAR ÎS PE") { it in brush || it == " " })
        assertEquals("ȚARA", withoutMissing("ȚARĂ".dropLast(1) + "A") { it in brush })
        assertEquals("A", withoutMissing("Ă") { it in brush })
        // The brush font itself: Romanian loses its breves and commas, Latin-1 and Š keep theirs.
        assertEquals("MULTI CRED CA POT GÂNDI ÎN ȘOAPTĂ".let { withoutMissing(it, ::brushHas) }, "MULTI CRED CA POT GÂNDI ÎN SOAPTA")
        assertEquals("ÉTÉ ÜBER ŠÍLENÝ", withoutMissing("ÉTÉ ÜBER ŠÍLENÝ", ::brushHas))
        // What the font has stays; what it lacks and has no plain letter for is left out.
        assertEquals("„LA LA”… ", withoutMissing("„LA LA”… ♪", ::brushHas))
        assertEquals("ROCK — ROLL", withoutMissing("ROCK — ROLL", ::brushHas))
    }

    @Test
    fun eachPresetWritesInItsOwnLettering() {
        assertEquals(Lettering.STORY, letteringFor("BeeSonic - Parallax Story Lyrics"))
        assertEquals(Lettering.PAINT, letteringFor("BeeSonic - Painted Lyrics"))
        assertEquals(Lettering.KINETIC, letteringFor("BeeSonic - Kinetic Typography"))
        assertEquals(Lettering.LIQUID, letteringFor("BeeSonic - Liquid Canvas"))
        assertEquals(Lettering.TILE, letteringFor("BeeSonic - Tiled Floor"))
        assertEquals(Lettering.BLACK, letteringFor("BeeSonic - Black Tiles"))
        assertEquals(Lettering.POOL, letteringFor("BeeSonic - Water"))
        assertEquals(Lettering.SUNSET, letteringFor("BeeSonic - Bee Nation"))
        // Every preset writes in a face of its own.
        val names = File("src/main/assets/$SONG_FOLDER").list().orEmpty().map { it.removeSuffix(".milk") }
        assertEquals(names.size, names.map(::letteringFor).toSet().size)
        assertEquals(Lettering.BRUSH, letteringFor("BeeSonic - Lyric video"))
        assertEquals(Lettering.BRUSH, letteringFor(""))
        // Londrina Solid has no Ș or Ț either, but has its own quotes and the ellipsis.
        assertEquals("CA SOAPTA „DA”…", withoutMissing("CA ȘOAPTĂ „DA”…", Lettering.STORY::has))
        assertTrue(storyHuge(listOf("NATURAL")))
        assertTrue(storyHuge(listOf("BE", "SO")))
        assertFalse(storyHuge(listOf("WILL", "YOU", "HOLD")))
        assertFalse(storyHuge(listOf("CONSEQUENCES", "NOW")))
    }

    @Test
    fun blurAveragesAndKeepsFlatColour() {
        val flat = IntArray(64) { 0xFF336699.toInt() }
        boxBlur(flat, 8, 8, 2)
        assertTrue(flat.all { it == 0xFF336699.toInt() })
        // A white dot spreads out and dims.
        val dot = IntArray(81) { 0xFF000000.toInt() }.also { it[40] = 0xFFFFFFFF.toInt() }
        boxBlur(dot, 9, 9, 1)
        assertEquals(255 / 9, dot[40] and 0xff)
        assertEquals(255 / 9, dot[30] and 0xff)
        assertEquals(0, dot[0] and 0xff)
    }

    @Test
    fun paletteRepeatsToFill() {
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 1, 2), paletteRow(listOf(1, 2, 3)).toList())
        assertTrue(paletteRow(emptyList()).all { it == 0xFF9A9A9A.toInt() })
    }

    @Test
    fun rotationGoesBackThroughWhatWasShown() {
        val rotation = PresetRotation(listOf(3), Random(1))
        val first = rotation.next()!!
        rotation.next()
        // Back from the second is the first, and there it stays.
        assertEquals(first, rotation.previous())
        assertEquals(first, rotation.previous())
        assertEquals(null, PresetRotation(listOf(0)).next())
    }

    @Test
    fun lyricVideosAreAPackOfTheirOwn() {
        assertTrue(PresetPack.SONG.usesSong)
        assertFalse(PresetPack.CLASSIC.usesSong)
        assertFalse(PresetPack.FULL.usesSong)
        assertEquals(listOf(SONG_FOLDER), PresetPack.SONG.folders)
        assertEquals(PresetPack.CLASSIC, PresetPack.of("mixed"))
    }

    @Test
    fun templatesUseOnlySongImagesAndValues() {
        val files = File("src/main/assets/$SONG_FOLDER").listFiles { f -> f.name.endsWith(".milk") }.orEmpty()
        assertEquals(listOf(
            "BeeSonic - Bee Nation.milk",
            "BeeSonic - Black Tiles.milk",
            "BeeSonic - Kinetic Typography.milk",
            "BeeSonic - Liquid Canvas.milk",
            "BeeSonic - Lyric video.milk",
            "BeeSonic - Painted Lyrics.milk",
            "BeeSonic - Parallax Story Lyrics.milk",
            "BeeSonic - Tiled Floor.milk",
            "BeeSonic - Water.milk",
        ), files.map { it.name }.sorted())
        for (file in files) {
            val text = file.readText()
            val samplers = Regex("sampler_([a-z0-9_]+)").findAll(text).map { it.groupValues[1] }.toSet()
            assertTrue("${file.name}: $samplers", samplers.all { it in setOf("main", "noise_lq") || it.substring(3) in setOf("songcover", "songblur", "songpalette", "songtitle", "songlyric", "songlyricold", "songsoft", "storya", "storyb", "storyactors", "storyline0", "storyline1", "storyline2", "paintpaper", "paintcard0", "paintcard1", "paintline0", "paintline1", "paintmove0", "paintmove1", "songwords", "tilemap", "tileitems", "tileart", "tileline0", "tileline1", "tileline2", "noise_lq", "poolitems", "poolgarden") })
            val vars = Regex("song(\\d+)").findAll(text).map { it.groupValues[1].toInt() }.toSet()
            assertTrue("${file.name}: $vars", vars.all { it in 1..SONG_VARS })
            assertTrue(file.name, "shader_body" in text && "MILKDROP_PRESET_VERSION=201" in text)
        }
    }
}
