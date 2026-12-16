package com.beesonic.tv.data

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Who the TV is: a token the server gave it, for the guest or for whoever picked this TV last. Nothing is typed. */
data class Account(val server: String, val user: String, val token: String) {
    val guest: Boolean get() = user.startsWith(GUEST)

    companion object {
        /** The start of the name of the account the server keeps for a TV nobody has picked: its own, for this TV only. */
        const val GUEST = "TV guest"
    }
}

/** One thing to play. A library song has a [songId]; anything on YouTube has a [videoId]; a library file that came from YouTube has both. */
data class Song(
    val title: String,
    val artist: String,
    val cover: String,
    val songId: Long = 0,
    val videoId: String? = null,
    val durationSec: Int = 0,
    /** File name on the server; null while it has not been asked for. */
    val file: String? = null,
    val radio: Boolean = false,
    val album: String = "",
    /** A YouTube search result the library already has. */
    val inLibrary: Boolean = false,
) {
    /** The server only has a placeholder: asking it for the audio would start a download there, so the TV streams it from YouTube itself. */
    val onlyOnYoutube: Boolean get() = songId == 0L || file?.startsWith(".yt_") == true
}

data class Card(val kind: String, val id: String, val title: String, val subtitle: String, val cover: String, val starred: Boolean = false)
/** [lists]: for "playlists", the tiles as "fav", "added" and "played" (empty from an older server). */
data class Section(val key: String, val title: String, val kind: String, val items: List<Card>, val lists: Map<String, List<Card>> = emptyMap())
data class Station(val card: Card, val saved: Boolean)
/** What the library search found, in the groups the web shows. */
data class Found(val songs: List<Song> = emptyList(), val playlists: List<Card> = emptyList(), val albums: List<Card> = emptyList(), val artists: List<Card> = emptyList()) {
    val isEmpty get() = songs.isEmpty() && playlists.isEmpty() && albums.isEmpty() && artists.isEmpty()
}

private val videoIdRe = Regex("^[A-Za-z0-9_-]{11}$")

/** The YouTube id in a file name of the form "<anything>_<id>.mp3", or of a ".yt_<id>.mp3" placeholder (the server's rule). */
fun videoIdOfFile(name: String): String? {
    if (!name.endsWith(".mp3")) return null
    val base = name.substringAfterLast('/').removeSuffix(".mp3")
    if (base.length < 12) return null
    val id = base.takeLast(11)
    return id.takeIf { videoIdRe.matches(it) && (base[base.length - 12] == '_' || base.startsWith(".yt_")) }
}

class ApiException(message: String) : Exception(message)

/** Asks the server for the guest account, which it gives to TVs on its home network. */
suspend fun guestAccount(server: String, device: String, secret: String): Account = withContext(Dispatchers.IO) {
    val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).build()
    val request = Request.Builder().url("${server.trimEnd('/')}/tv/guest?device=${java.net.URLEncoder.encode(device, "UTF-8")}").header("X-BeeSonic-TV", "1").header("X-BeeSonic-TV-Secret", secret).post(ByteArray(0).toRequestBody()).build()
    http.newCall(request).execute().use { r ->
        if (r.code == 403) throw ApiException("The server does not see this TV on its home network")
        if (!r.isSuccessful) throw ApiException("HTTP ${r.code} from $server. The server may need updating.")
        val o = JSONObject(r.body!!.string())
        Account(server, o.getString("user"), o.getString("token"))
    }
}

/** The beesonic server calls the TV needs. Nothing here makes the server download anything. */
class Api(@Volatile var account: Account, private val cacheDir: File) {
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun url(method: String, vararg params: Pair<String, String>): String {
        val b = "${account.server.trimEnd('/')}/rest/$method".toHttpUrl().newBuilder()
            .addQueryParameter("apiKey", account.token)
            .addQueryParameter("v", "1.16.1").addQueryParameter("c", "beesonic-tv").addQueryParameter("f", "json")
        params.forEach { b.addQueryParameter(it.first, it.second) }
        return b.build().toString()
    }

    fun coverUrl(coverId: String, size: Int = 360) = url("getCoverArt", "id" to coverId, "size" to "$size")
    /** A person's picture; a 404 means none, and the letter is drawn instead. */
    fun avatarUrl(name: String) = url("getAvatar", "username" to name)
    /** The first name of the signed-in person ("" when none is set; shown only, edited on the web and the phone). */
    suspend fun firstName(): String = parse(raw("getUser")).optJSONObject("user")?.optString("firstName").orEmpty()
    fun streamUrl(songId: Long) = url("stream", "id" to "tr_$songId")

    private suspend fun raw(method: String, vararg params: Pair<String, String>): String = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url(method, *params)).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("HTTP ${r.code}")
            r.body!!.string()
        }
    }

    private fun parse(body: String): JSONObject {
        val root = JSONObject(body).getJSONObject("subsonic-response")
        if (root.optString("status") != "ok") throw ApiException(root.optJSONObject("error")?.optString("message") ?: "Request failed")
        return root
    }

    private suspend fun call(method: String, vararg params: Pair<String, String>) = parse(raw(method, *params))

    suspend fun ping() { call("ping") }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
    private fun JSONObject.ext() = optJSONObject("beesonic") ?: optJSONObject("castbox") ?: JSONObject()
    private fun number(id: String) = id.substringAfter('_').toLongOrNull() ?: 0L

    /** A server-relative picture (an uploaded station logo) needs the server in front; coverArt ids need the cover call. */
    private fun picture(kind: String, cover: String): String = when {
        cover.isEmpty() -> ""
        cover.startsWith("http") -> cover
        cover.startsWith("/") -> account.server.trimEnd('/') + cover
        kind == "yt" || kind == "radio" -> cover
        else -> coverUrl(cover)
    }

    // ---------- Home, kept on disk so it shows at once ----------

    private fun homeFile() = File(cacheDir, "home-" + md5(account.server + "|" + account.user) + ".json")

    private fun sections(root: JSONObject) = root.ext().optJSONArray("sections").objects().map { s ->
        fun cards(a: org.json.JSONArray?) = a.objects().map {
            val kind = it.optString("kind")
            Card(kind, it.optString("id"), it.optString("title"), it.optString("subtitle"), picture(kind, it.optString("cover")), it.optBoolean("starred"))
        }
        val lists = s.optJSONObject("lists")
        Section(s.optString("key"), s.optString("title"), s.optString("kind"), cards(s.optJSONArray("items")),
            lists?.keys()?.asSequence()?.associateWith { cards(lists.optJSONArray(it)) }.orEmpty())
    }

    /** The Home of last time, or null. */
    suspend fun cachedHome(): List<Section>? = withContext(Dispatchers.IO) {
        runCatching { sections(parse(homeFile().readText())) }.getOrNull()
    }

    suspend fun freshHome(): List<Section> {
        val body = raw("getHome")
        val result = sections(parse(body))
        withContext(Dispatchers.IO) { runCatching { homeFile().writeText(body) } }
        return result
    }

    // ---------- library ----------

    private fun librarySong(o: JSONObject): Song {
        val id = number(o.optString("id"))
        val file = o.optString("path").substringAfterLast('/')
        val video = videoIdOfFile(file)
        // A song the server has not downloaded has no picture of its own yet; YouTube's is there.
        val cover = if (video != null && file.startsWith(".yt_")) "https://i.ytimg.com/vi/$video/hqdefault.jpg" else coverUrl("tr_$id", 600)
        return Song(o.optString("title"), o.optString("artist"), cover, id, video, o.optInt("duration"), file, file.startsWith(".radio_"), o.optString("album"))
    }

    /** The timed lyrics of a library song (the server finds them online when the song has none of its own); empty when there are none or they are not timed. */
    suspend fun lyrics(id: Long): List<com.beesonic.tv.viz.Lyric> {
        val sets = call("getLyricsBySongId", "id" to "tr_$id").optJSONObject("lyricsList")?.optJSONArray("structuredLyrics").objects()
        val timed = sets.firstOrNull { it.optBoolean("synced") } ?: return emptyList()
        return timed.optJSONArray("line").objects().filter { it.has("start") }
            .map { com.beesonic.tv.viz.Lyric(it.getLong("start"), it.optString("value")) }
            .sortedBy { it.startMs }
    }

    suspend fun song(id: Long): Song = librarySong(call("getSong", "id" to "tr_$id").getJSONObject("song"))

    suspend fun playlists(): List<Card> = call("getPlaylists").optJSONObject("playlists")?.optJSONArray("playlist").objects().map {
        val id = number(it.optString("id"))
        Card("playlist", "$id", it.optString("name"), "${it.optInt("songCount")} songs", coverUrl("pl_$id"))
    }

    /** Whether each playlist opened so far is a favorite, by id. */
    val playlistStars = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    suspend fun starPlaylist(id: String, on: Boolean) {
        call(if (on) "star" else "unstar", "id" to "pl_$id")
        playlistStars[id] = on
    }

    suspend fun playlist(id: String): Pair<String, List<Song>> {
        val p = call("getPlaylist", "id" to "pl_$id").getJSONObject("playlist")
        playlistStars[id] = p.optString("starred").isNotEmpty()
        return p.optString("name") to p.optJSONArray("entry").objects().map(::librarySong)
    }

    suspend fun album(id: String): Pair<String, List<Song>> {
        val a = call("getAlbum", "id" to "al_$id").getJSONObject("album")
        return a.optString("name") to a.optJSONArray("song").objects().map(::librarySong)
    }

    /** The songs of the shared queue, whatever order they are in. */
    suspend fun queueSongs(): List<Song> = call("getPlayQueue").optJSONObject("playQueue")?.optJSONArray("entry").objects().map(::librarySong)

    suspend fun artistAlbums(id: String): List<Card> = call("getArtist", "id" to "ar_$id").getJSONObject("artist").optJSONArray("album").objects().map(::albumCard)

    private fun albumCard(o: JSONObject): Card {
        val id = number(o.optString("id"))
        val year = o.optInt("year")
        return Card("album", "$id", o.optString("name").ifEmpty { o.optString("title") }, o.optString("artist") + if (year > 0) " · $year" else "", coverUrl("al_$id"))
    }

    /** Library search with the groups of the web's quick search, songs and playlists first. [kind]: all, or only
     *  songs, playlists, albums or artists (more of that kind, none of the others). */
    suspend fun searchLibrary(q: String, kind: String = "all"): Found {
        if (kind == "playlists") return Found(playlists = playlists().filter { it.title.contains(q, ignoreCase = true) })
        val (songN, albumN, artistN) = when (kind) {
            "songs" -> Triple(100, 0, 0)
            "albums" -> Triple(0, 60, 0)
            "artists" -> Triple(0, 0, 60)
            else -> Triple(30, 4, 4)
        }
        val r = call("search3", "query" to q, "songCount" to "$songN", "albumCount" to "$albumN", "artistCount" to "$artistN").optJSONObject("searchResult3")
        val artists = r?.optJSONArray("artist").objects().map {
            val id = number(it.optString("id"))
            val n = it.optInt("albumCount")
            Card("artist", "$id", it.optString("name"), "$n album" + if (n == 1) "" else "s", coverUrl("ar_$id"))
        }
        val lists = if (kind == "all") playlists().filter { it.title.contains(q, ignoreCase = true) }.take(20) else emptyList()
        return Found(r?.optJSONArray("song").objects().map(::librarySong), lists, r?.optJSONArray("album").objects().map(::albumCard), artists)
    }

    // ---------- YouTube (the TV streams the audio itself) ----------

    private fun youtubeSong(o: JSONObject) = Song(
        o.optString("title"), o.optString("artist"), o.optString("cover"), videoId = o.optString("id"), durationSec = o.optInt("duration"),
        inLibrary = o.optBoolean("inLibrary"),
    )

    /** Has the server read one YouTube section of Home again. */
    suspend fun refreshSection(key: String) { call("ytRefreshSection", "section" to key) }

    suspend fun youtubePlaylist(id: String): Pair<String, List<Song>> {
        val e = call("ytPlaylist", "id" to id).ext()
        return e.optString("title") to e.optJSONArray("tracks").objects().map(::youtubeSong)
    }

    suspend fun youtubeSongs(q: String): List<Song> = call("ytSearch", "q" to q, "type" to "songs").ext().optJSONArray("songs").objects().map(::youtubeSong)

    suspend fun youtubePlaylists(q: String): List<Card> = call("ytSearch", "q" to q, "type" to "playlists").ext().optJSONArray("playlists").objects()
        .map { Card("yt", it.optString("id"), it.optString("title"), it.optString("subtitle"), it.optString("cover")) }

    private fun ids(e: JSONObject): List<Long> = e.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getLong(it) } } ?: emptyList()

    /**
     * Song ids for the shared queue, for a whole YouTube playlist or one song. "ytQueue" downloads nothing on the
     * server; it is not the "ytPlay" of the other clients, which does.
     */
    private suspend fun youtubeQueue(vararg params: Pair<String, String>): List<Long> = try {
        ids(call("ytQueue", *params).ext())
    } catch (e: ApiException) {
        throw ApiException("YouTube did not start: ${e.message}. The server may need updating.")
    }

    suspend fun youtubeListIds(playlist: String): List<Long> = youtubeQueue("playlist" to playlist)

    /** Saves a YouTube song to the library; true when it was there already. */
    suspend fun youtubeDownload(s: Song): Boolean =
        call("ytDownload", "id" to s.videoId.orEmpty(), "title" to s.title, "artist" to s.artist, "duration" to "${s.durationSec}", "cover" to s.cover)
            .ext().optBoolean("inLibrary")

    suspend fun youtubeSongIds(s: Song): List<Long> =
        youtubeQueue("id" to s.videoId.orEmpty(), "title" to s.title, "artist" to s.artist, "duration" to "${s.durationSec}", "cover" to s.cover)

    // ---------- radio ----------

    private fun stations(e: JSONObject) = e.optJSONArray("stations").objects().map {
        Station(Card("radio", it.optString("id"), it.optString("name"), it.optString("subtitle"), picture("radio", it.optString("cover"))), it.optBoolean("saved"))
    }

    suspend fun radioPopular() = stations(call("radioPopular").ext())
    suspend fun radioSearch(q: String) = stations(call("radioSearch", "q" to q).ext())
    suspend fun radioAdd(id: String) { call("radioAddStation", "id" to id) }

    /** The ids to queue for a station (a saved one brings the other saved ones with it) and where it is in them. */
    suspend fun radioIds(id: String): Pair<List<Long>, Int> {
        val e = call("radioPlay", "id" to id).ext()
        val ids = ids(e)
        if (ids.isEmpty()) throw ApiException("This station did not start")
        return ids to e.optInt("index")
    }
}
