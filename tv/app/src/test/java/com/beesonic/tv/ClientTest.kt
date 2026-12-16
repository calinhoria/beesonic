package com.beesonic.tv

import com.beesonic.tv.data.Account
import com.beesonic.tv.data.Api
import com.beesonic.tv.data.guestAccount
import com.beesonic.tv.data.videoIdOfFile
import com.beesonic.tv.youtube.Youtube
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ClientTest {
    @Test
    fun videoIdFromFileName() {
        assertEquals("dQw4w9WgXcQ", videoIdOfFile("Never Gonna_dQw4w9WgXcQ.mp3"))
        assertEquals("dQw4w9WgXcQ", videoIdOfFile(".yt_dQw4w9WgXcQ.mp3"))
        assertNull(videoIdOfFile("01 Some ordinary song.mp3"))
        assertNull(videoIdOfFile("Never Gonna_dQw4w9WgXcQ.flac"))
    }

    private fun status(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
        setRequestProperty("Range", "bytes=0-65535")
        responseCode.also { disconnect() }
    }

    /** Real network. Run with BEESONIC_TEST=http://server on its home network; BEESONIC_TEST_TOKEN is an account's TV token. */
    @Test
    fun serverAndYoutube() = runBlocking {
        val server = System.getenv("BEESONIC_TEST")
        assumeTrue(server != null)
        val dir = File.createTempFile("cbtv", "").apply { delete(); mkdirs() }
        val guest = guestAccount(server!!, "test-tv", "test-secret")
        val visitor = Api(guest, dir)
        visitor.ping()
        val shown = visitor.freshHome()
        println("guest home: " + shown.joinToString { "${it.key}=${it.items.size}" })
        assertTrue(shown.all { it.kind == "yt" || it.kind == "radio" })
        val token = System.getenv("BEESONIC_TEST_TOKEN")
        assumeTrue(token != null)
        val api = Api(Account(server, "admin", token!!), dir)
        api.ping()
        assertNull(api.cachedHome())
        val home = api.freshHome()
        println("home: " + home.joinToString { "${it.key}=${it.items.size}" })
        assertEquals(home.size, api.cachedHome()!!.size)

        val library = home.first { it.kind == "songs" }.items.first()
        val song = api.song(library.id.toLong())
        println("library song: file=${song.file} video=${song.videoId} youtubeOnly=${song.onlyOnYoutube}")
        assertTrue(status(api.streamUrl(song.songId)) in listOf(200, 206))
        println("playlists: ${api.playlists().size}, search: ${api.searchLibrary("test").songs.size}, radios: ${api.radioPopular().size}")

        val card = home.first { it.key == "featured" }.items.first()
        val tracks = api.youtubePlaylist(card.id).second
        println("youtube list '${card.title}': ${tracks.size}")
        for (t in tracks.take(3)) {
            val started = System.currentTimeMillis()
            val s = Youtube.resolve(t.videoId!!)
            println("${t.title}: ${System.currentTimeMillis() - started} ms, audio ${status(s.audioUrl)}, video ${s.videoUrl?.let(::status)}, still=${s.staticVideo}")
            assertTrue(status(s.audioUrl) in listOf(200, 206))
        }
        println("youtube search: ${api.youtubeSongs("abba").size} songs, ${api.youtubePlaylists("abba").size} lists")
        // Ids for the shared queue, without the server downloading anything.
        val ids = api.youtubeListIds(card.id)
        assertEquals(tracks.size.coerceAtMost(ids.size), ids.size)
        val queued = api.song(ids.first())
        println("queued: ids=${ids.size} file=${queued.file} youtubeOnly=${queued.onlyOnYoutube}")
    }
}
