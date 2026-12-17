package com.beesonic.client.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class ApiException(msg: String) : Exception(msg)

/** OpenSubsonic REST client (token auth) + session-cookie login used by the sync WebSocket. */
class Api(context: Context, private val prefs: Prefs, cacheDir: java.io.File, private val filesDir: java.io.File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val localCandidate = LocalServer(context, prefs, scope).candidate
    private val _localConnection = MutableStateFlow<String?>(null)
    val localConnection: StateFlow<String?> = _localConnection
    val serverAddress: String get() = _localConnection.value?.takeIf { it == localCandidate.value } ?: prefs.server

    fun useLocalAddress(address: String?) { _localConnection.value = address }

    @Volatile internal var lanProof: String? = null

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS).followRedirects(false)
        .cookieJar(object : okhttp3.CookieJar {
            private val jar = ConcurrentHashMap<String, List<okhttp3.Cookie>>()
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) { jar[url.host] = cookies }
            override fun loadForRequest(url: okhttp3.HttpUrl) = jar[url.host] ?: emptyList()
        }).build()
    private val localLoginHttp = http.newBuilder().callTimeout(2, TimeUnit.SECONDS).build()

    private val salt = (1..8).map { "abcdefghijklmnopqrstuvwxyz0123456789".random() }.joinToString("")
    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun authQuery(b: okhttp3.HttpUrl.Builder, salt: String = this.salt) {
        b.addQueryParameter("u", prefs.user).addQueryParameter("t", md5(prefs.password + salt)).addQueryParameter("s", salt)
            .addQueryParameter("v", "1.16.1").addQueryParameter("c", "beesonic-android").addQueryParameter("f", "json")
    }

    fun url(method: String, vararg params: Pair<String, String>): String {
        val b = "$serverAddress/rest/$method".toHttpUrl().newBuilder()
        authQuery(b)
        params.forEach { b.addQueryParameter(it.first, it.second) }
        return b.build().toString()
    }

    /** Cover URLs use the install's fixed salt so they are the same on every app start: the image cache hits. */
    fun coverUrl(coverId: String, size: Int): String {
        val b = "$serverAddress/rest/getCoverArt".toHttpUrl().newBuilder()
        authQuery(b, prefs.coverSalt)
        b.addQueryParameter("id", coverId).addQueryParameter("size", size.toString())
        return b.build().toString()
    }
    private val _avatarVer = MutableStateFlow(0)
    /** Bumps when this account's picture changes, so every image of it is asked for again. */
    val avatarVer: StateFlow<Int> = _avatarVer
    /** A person's picture (404 when they have none: the badge is drawn instead). */
    fun avatarUrl(name: String, ver: Int): String {
        val b = "$serverAddress/rest/getAvatar".toHttpUrl().newBuilder()
        authQuery(b, prefs.coverSalt)
        b.addQueryParameter("username", name).addQueryParameter("v2", ver.toString())
        return b.build().toString()
    }
    /** Reads the account's names from the server and keeps them. */
    suspend fun refreshProfile() {
        val u = call("getUser").optJSONObject("user") ?: return
        prefs.firstName = u.optString("firstName"); prefs.lastName = u.optString("lastName")
    }
    suspend fun setProfile(first: String, last: String) {
        call("setProfile", "firstName" to first.trim(), "lastName" to last.trim())
        prefs.firstName = first.trim(); prefs.lastName = last.trim()
    }
    suspend fun setAvatar(bytes: ByteArray, mime: String) = withContext(Dispatchers.IO) {
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("file", "avatar", bytes.toRequestBody(mime.toMediaTypeOrNull())).build()
        http.newCall(Request.Builder().url(url("setAvatar")).post(body).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("HTTP ${r.code}")
            val root = JSONObject(r.body!!.string()).getJSONObject("subsonic-response")
            if (root.optString("status") != "ok") throw ApiException(root.optJSONObject("error")?.optString("message") ?: "Upload failed")
        }
        _avatarVer.value++
    }
    suspend fun deleteAvatar() { call("deleteAvatar"); _avatarVer.value++ }
    fun streamUrl(songId: Long) = url("stream", "id" to "tr_$songId")
    fun downloadUrl(songId: Long) = url("download", "id" to "tr_$songId")

    private suspend fun call(method: String, vararg params: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(method, *params)).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("HTTP ${r.code}")
            val root = JSONObject(r.body!!.string()).getJSONObject("subsonic-response")
            if (root.optString("status") != "ok") throw ApiException(root.optJSONObject("error")?.optString("message") ?: "Request failed")
            root
        }
    }

    // ---------- view cache ----------
    // Home, playlists, albums, artists and likes are kept in memory and on disk. A cached answer is returned at once; the server says
    // over the WebSocket ("changed") when something is different, and only then is the data fetched again. Nothing reloads on every visit.
    private val viewDir = java.io.File(cacheDir, "views").apply { mkdirs() }
    private val mem = ConcurrentHashMap<String, JSONObject>()
    private val checked = ConcurrentHashMap.newKeySet<String>()      // already compared with the server in this session
    private val _changes = MutableStateFlow(0)
    private val gen = java.util.concurrent.atomic.AtomicInteger()
    /** Bumps whenever cached data was replaced or invalidated: screens reload from the cache when it changes. */
    val changes: StateFlow<Int> = _changes
    private val _libraryChanges = MutableStateFlow(0)
    /** Bumps when the server says songs were added or removed. */
    val libraryChanges: StateFlow<Int> = _libraryChanges
    private val _catalog = MutableStateFlow<LibrarySnapshot?>(null)
    val catalog: StateFlow<LibrarySnapshot?> = _catalog
    private val _catalogProgress = MutableStateFlow<String?>(null)
    val catalogProgress: StateFlow<String?> = _catalogProgress
    private var catalogAccount: String? = null
    private val catalogLock = Mutex()

    private fun viewKey(tag: String, method: String, params: Array<out Pair<String, String>>) =
        tag + "_" + md5(prefs.server + "|" + prefs.user + "|" + method + params.joinToString("&") { it.first + "=" + it.second })
    private fun viewFile(key: String) = java.io.File(viewDir, "$key.json")

    private suspend fun cached(tag: String, method: String, vararg params: Pair<String, String>): JSONObject {
        val key = viewKey(tag, method, params)
        val hit = mem[key] ?: runCatching { viewFile(key).takeIf { it.exists() }?.let { JSONObject(it.readText()) } }.getOrNull()
        if (hit != null) {
            mem[key] = hit
            // First use in this session: show what we have and compare with the server quietly (covers changes made while the app was closed).
            if (checked.add(key)) scope.launch {
                val g = gen.get()
                runCatching { call(method, *params) }.onSuccess { fresh ->
                    // Dropped if the server reported a change meanwhile: that answer may already be out of date.
                    if (g == gen.get() && fresh.toString() != hit.toString()) { store(key, fresh); _changes.update { it + 1 } }
                }
            }
            return hit
        }
        val g = gen.get()
        val r = call(method, *params)
        if (g == gen.get()) { store(key, r); checked.add(key) }
        return r
    }

    private fun store(key: String, v: JSONObject) {
        mem[key] = v
        runCatching { viewFile(key).writeText(v.toString()) }
    }

    /** Called when the server reports changes ("home", "playlists", "starred", "library"): drops those cached views. */
    fun invalidate(kinds: Collection<String>) {
        gen.incrementAndGet()
        if ("library" in kinds) _libraryChanges.update { it + 1 }
        val tags = HashSet<String>()
        for (k in kinds) { tags.add(k); tags.add("home"); if (k == "library") tags.add("library") }
        mem.keys.filter { k -> tags.any { k.startsWith(it + "_") } }.forEach { mem.remove(it); checked.remove(it) }
        viewDir.listFiles()?.filter { f -> tags.any { f.name.startsWith(it + "_") } }?.forEach { it.delete() }
        _changes.update { it + 1 }
    }

    /** Validates credentials against the server and establishes the cookie used for WebSocket auth. */
    suspend fun login(server: String, user: String, pass: String) {
        if (prefs.server != server.trim().trimEnd('/') || prefs.user != user) prefs.localAddress = ""
        useLocalAddress(null)
        prefs.server = server; prefs.user = user; prefs.password = pass
        try {
            call("ping")
            cookieLogin(prefs.server)
        } catch (e: Exception) {
            prefs.password = ""
            throw if (e is ApiException) e else ApiException(e.message ?: "Cannot reach server")
        }
    }

    suspend fun cookieLogin(address: String, local: Boolean = false) = withContext(Dispatchers.IO) {
        val body = FormBody.Builder().add("username", prefs.user).add("password", prefs.password).build()
        val client = if (local) localLoginHttp else http
        client.newCall(Request.Builder().url("$address/login").post(body).build()).execute().use { r ->
            if (r.code == 401 || r.code == 403) throw ApiException("Wrong username or password")
            if (r.code >= 400) throw ApiException("Login failed (HTTP ${r.code})")
        }
    }

    // ---------- parsing ----------
    private fun num(s: String?): Long = s?.substringAfter('_')?.toLongOrNull() ?: 0L
    private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
    private fun JSONObject.ts(k: String): Long = optString(k).takeIf { it.isNotEmpty() }?.let { runCatching { java.time.Instant.parse(it).epochSecond }.getOrDefault(0L) } ?: 0L

    fun track(o: JSONObject) = Track(
        id = num(o.optString("id")), title = o.optString("title"), artist = o.optString("artist"), album = o.optString("album"),
        albumId = num(o.optString("albumId")), artistId = num(o.optString("artistId")), durationSec = o.optInt("duration"),
        starred = o.has("starred"), file = o.optString("path").substringAfterLast('/'), size = o.optLong("size"),
    )
    private fun album(o: JSONObject) = AlbumItem(num(o.optString("id")), o.optString("name").ifEmpty { o.optString("title") }, o.optString("artist"),
        num(o.optString("artistId")), o.optInt("year"), o.optInt("songCount"), o.optInt("duration"))
    private fun artist(o: JSONObject) = ArtistItem(num(o.optString("id")), o.optString("name"), o.optInt("albumCount"))
    private fun playlist(o: JSONObject) = PlaylistItem(num(o.optString("id")), o.optString("name"), o.optInt("songCount"), o.optString("owner"),
        o.optInt("duration"), o.ts("created"), o.ts("changed"), o.optString("starred").isNotEmpty())

    private fun catalogKey() = md5(prefs.server + "\u0000" + prefs.user)
    private fun catalogFile(key: String) = java.io.File(filesDir, "catalog-v2-$key.db")

    private fun openCatalog(file: java.io.File): LibrarySnapshot {
        val count = android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT count(*) FROM songs", null).use { it.moveToFirst(); it.getInt(0) }
        }
        return LibrarySnapshot(file, count, file.lastModified())
    }

    suspend fun loadCatalog() = catalogLock.withLock {
        withContext(Dispatchers.IO) {
            val key = catalogKey()
            if (catalogAccount == key && _catalog.value != null) return@withContext
            val file = catalogFile(key)
            val snapshot = if (file.isFile) runCatching { openCatalog(file) }.getOrNull() else null
            ensureActive()
            if (key == catalogKey()) {
                catalogAccount = key
                _catalog.value = snapshot
            }
        }
    }

    suspend fun refreshCatalog(maxAgeMillis: Long = 0L) = catalogLock.withLock {
        try {
            withContext(Dispatchers.IO) {
                val key = catalogKey()
                if (!prefs.loggedIn || prefs.offlineBudget >= 0) return@withContext
                val file = catalogFile(key)
                if (System.currentTimeMillis() - file.lastModified() in 0L until maxAgeMillis) return@withContext

                _catalogProgress.value = "Checking catalog…"
                val request = Request.Builder().url(url("offlineCatalog"))
                val currentTag = if (file.isFile) file.inputStream().buffered().use { input ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val size = input.read(buffer)
                        if (size < 0) break
                        digest.update(buffer, 0, size)
                    }
                    catalogTag(digest)
                } else null
                currentTag?.let { request.header("If-None-Match", it) }
                http.newCall(request.build()).execute().use { response ->
                    ensureActive()
                    if (key != catalogKey() || !prefs.loggedIn || prefs.offlineBudget >= 0) return@withContext
                    if (response.code == 304) {
                        check(currentTag != null) { "Server returned an unchanged catalog without a local copy" }
                        check(file.setLastModified(System.currentTimeMillis())) { "Could not record catalog check time" }
                        _catalog.value = openCatalog(file)
                        catalogAccount = key
                        return@withContext
                    }
                    val body = response.body
                    if (response.code != 200 || body?.contentType()?.toString() != "application/vnd.sqlite3") {
                        throw ApiException("Server did not return an offline catalog")
                    }
                    _catalogProgress.value = "Downloading catalog…"
                    val pending = java.io.File.createTempFile("catalog-", ".db.tmp", filesDir)
                    try {
                        val digest = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            pending.outputStream().use { output ->
                                while (true) {
                                    ensureActive()
                                    val size = input.read(buffer)
                                    if (size < 0) break
                                    output.write(buffer, 0, size)
                                    digest.update(buffer, 0, size)
                                }
                                output.fd.sync()
                            }
                        }
                        check(response.header("ETag") == catalogTag(digest)) { "Catalog checksum did not match" }
                        val count = validateCatalog(pending)
                        ensureActive()
                        if (key != catalogKey() || !prefs.loggedIn || prefs.offlineBudget >= 0) return@withContext
                        android.system.Os.rename(pending.path, file.path)
                        _catalog.value = LibrarySnapshot(file, count, file.lastModified())
                        catalogAccount = key
                    } finally {
                        android.database.sqlite.SQLiteDatabase.deleteDatabase(pending)
                    }
                }
            }
        } finally {
            _catalogProgress.value = null
        }
    }

    private fun catalogTag(digest: MessageDigest) = digest.digest().joinToString("", prefix = "\"", postfix = "\"") {
        "%02x".format(it)
    }

    private fun validateCatalog(file: java.io.File): Int {
        return android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
            check(db.version == 1) { "Unsupported catalog version" }
            db.rawQuery("PRAGMA quick_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok") { "Catalog is corrupt" } }
            db.rawQuery("SELECT count(*) FROM songs", null).use { it.moveToFirst(); it.getInt(0) }
        }
    }

    // ---------- browsing ----------
    suspend fun albumList(type: String, size: Int = 30, offset: Int = 0): List<AlbumItem> =
        cached("library", "getAlbumList2", "type" to type, "size" to "$size", "offset" to "$offset").optJSONObject("albumList2")?.optJSONArray("album").objs().map(::album)

    suspend fun artists(): List<ArtistItem> {
        val idx = cached("library", "getArtists").optJSONObject("artists")?.optJSONArray("index").objs()
        return idx.flatMap { it.optJSONArray("artist").objs().map(::artist) }
    }

    suspend fun artistDetail(id: Long): ArtistDetail {
        val a = call("getArtist", "id" to "ar_$id").getJSONObject("artist")
        return ArtistDetail(artist(a), a.optJSONArray("album").objs().map(::album))
    }

    suspend fun albumDetail(id: Long): AlbumDetail {
        val a = call("getAlbum", "id" to "al_$id").getJSONObject("album")
        return AlbumDetail(album(a), a.optJSONArray("song").objs().map(::track))
    }

    suspend fun playlists(): List<PlaylistItem> = cached("playlists", "getPlaylists").optJSONObject("playlists")?.optJSONArray("playlist").objs().map(::playlist)

    suspend fun playlistDetail(id: Long): PlaylistDetail {
        val p = call("getPlaylist", "id" to "pl_$id").getJSONObject("playlist")
        return PlaylistDetail(playlist(p), p.optJSONArray("entry").objs().map(::track))
    }

    suspend fun search(q: String, songs: Int = 20, albums: Int = 10, artists: Int = 10): SearchResult {
        val r = call("search3", "query" to q, "songCount" to "$songs", "albumCount" to "$albums", "artistCount" to "$artists").optJSONObject("searchResult3")
        return SearchResult(r?.optJSONArray("song").objs().map(::track), r?.optJSONArray("album").objs().map(::album), r?.optJSONArray("artist").objs().map(::artist))
    }

    suspend fun allSongs(offset: Int, n: Int): List<Track> = call("search3", "query" to "", "songCount" to "$n", "songOffset" to "$offset", "albumCount" to "0", "artistCount" to "0").optJSONObject("searchResult3")?.optJSONArray("song").objs().map(::track)
    /** Songs added after [afterId], oldest first, plus how many are still left to sync (beesonic extension of search3). */
    suspend fun songsAfter(afterId: Long, n: Int): Pair<List<Track>, Int> {
        val r = call("search3", "query" to "", "songCount" to "$n", "afterId" to "$afterId", "albumCount" to "0", "artistCount" to "0").optJSONObject("searchResult3")
        return (r?.optJSONArray("song").objs().map(::track)) to (r?.optInt("songsLeft", 0) ?: 0)
    }
    suspend fun starredSongs(): List<Track> = cached("starred", "getStarred2").optJSONObject("starred2")?.optJSONArray("song").objs().map(::track)
    suspend fun randomSongs(n: Int = 100): List<Track> = call("getRandomSongs", "size" to "$n").optJSONObject("randomSongs")?.optJSONArray("song").objs().map(::track)
    suspend fun playQueueEntries(): List<Track> = call("getPlayQueue", "device" to prefs.deviceId).optJSONObject("playQueue")?.optJSONArray("entry").objs().map(::track)

    suspend fun star(songId: Long, on: Boolean) { call(if (on) "star" else "unstar", "id" to "tr_$songId") }
    suspend fun starPlaylist(id: Long, on: Boolean) { call(if (on) "star" else "unstar", "id" to "pl_$id"); invalidate(listOf("home")) }
    suspend fun addToPlaylist(playlistId: Long, songId: Long) { call("updatePlaylist", "playlistId" to "pl_$playlistId", "songIdToAdd" to "tr_$songId") }
    suspend fun createPlaylist(name: String, songId: Long?) {
        if (songId != null) call("createPlaylist", "name" to name, "songId" to "tr_$songId") else call("createPlaylist", "name" to name)
    }

    // ---------- home + YouTube (server-built, identical to the web UI) ----------
    private fun JSONObject.ext(): JSONObject = optJSONObject("beesonic") ?: JSONObject()

    suspend fun home(refresh: Boolean = false): List<HomeSection> {
        // The last Home seen is also kept outside the view cache, which drops entries whenever the server reports a change.
        val kept = java.io.File(filesDir, viewKey("home", "getHome", emptyArray()) + ".json")
        val response = try {
            if (refresh) {
                val key = viewKey("home", "getHome", emptyArray())
                val generation = gen.get()
                call("getHome").also { if (generation == gen.get()) store(key, it) }
            } else cached("home", "getHome")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (refresh || !kept.exists()) throw e
            JSONObject(kept.readText())
        }
        runCatching { kept.writeText(response.toString()) }
        fun items(a: JSONArray?) = a.objs().map {
            HomeItem(it.optString("kind"), it.optString("id"), it.optString("title"), it.optString("subtitle"), it.optString("cover"), it.optBoolean("starred"))
        }
        return response.ext().optJSONArray("sections").objs().map { s ->
            val lists = s.optJSONObject("lists")
            HomeSection(s.optString("key"), s.optString("title"), s.optString("kind"), items(s.optJSONArray("items")),
                lists?.keys()?.asSequence()?.associateWith { items(lists.optJSONArray(it)) }.orEmpty())
        }
    }

    private fun ytTrack(o: JSONObject) = YtTrack(o.optString("id"), o.optString("title"), o.optString("artist"), o.optInt("duration"), o.optString("cover"), o.optBoolean("inLibrary"), o.optString("state"), o.optDouble("pct", 0.0).toFloat())

    suspend fun ytSongs(q: String): List<YtTrack> = call("ytSearch", "q" to q, "type" to "songs").ext().optJSONArray("songs").objs().map(::ytTrack)
    suspend fun ytPlaylists(q: String): List<YtPlaylistHit> = call("ytSearch", "q" to q, "type" to "playlists").ext().optJSONArray("playlists").objs()
        .map { YtPlaylistHit(it.optString("id"), it.optString("title"), it.optString("subtitle"), it.optString("cover")) }

    suspend fun ytPlaylist(id: String): YtPlaylist {
        val e = call("ytPlaylist", "id" to id).ext()
        return YtPlaylist(id, e.optString("title"), e.optString("author"), e.optString("cover"), e.optJSONArray("tracks").objs().map(::ytTrack), e.optBoolean("added"),
            e.optJSONObject("adding")?.let { YtAddProg(it.optString("state"), it.optInt("done"), it.optInt("total"), it.optString("error")) })
    }

    private fun ytPlayOf(e: JSONObject) = YtPlay((e.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getLong(it) } } ?: emptyList()), e.optInt("index"), e.optString("name"))
    suspend fun ytPlayPlaylist(id: String, index: Int): YtPlay = ytPlayOf(call("ytPlay", "playlist" to id, "index" to "$index").ext())
    suspend fun ytDownload(t: YtTrack): YtDownloadStart =
        call("ytDownload", "id" to t.id, "title" to t.title, "artist" to t.artist, "duration" to "${t.durationSec}", "cover" to t.cover).ext()
            .let { YtDownloadStart(it.optLong("song"), it.optBoolean("inLibrary")) }

    private fun dlTrack(o: JSONObject) = DlTrack(o.optInt("idx"), o.optString("ytId"), o.optString("title"), o.optString("artist"), o.optString("state"),
        o.optString("error"), o.optLong("song"), o.optDouble("pct", 0.0).toFloat())

    suspend fun ytDownloads(active: Boolean, offset: Int, size: Int): DlPage {
        val e = call("ytDownloads", "type" to if (active) "active" else "done", "offset" to "$offset", "size" to "$size").ext()
        return DlPage(e.optJSONArray("downloads").objs().map {
            DlItem(it.optLong("id"), it.optString("kind"), it.optString("ytId"), it.optString("title"), it.optString("artist"), it.optString("cover"),
                it.optString("user"), it.optString("source"), it.optString("state"), it.optString("error"), it.optInt("total"), it.optInt("done"),
                it.optInt("failed"), it.optLong("created"), it.optLong("finished"), it.optLong("song"), it.optJSONArray("tracks").objs().map(::dlTrack),
                it.optString("current"), it.optDouble("pct", 0.0).toFloat(), it.optString("stage"))
        }, e.optInt("total"), e.optInt("parallel", 1), e.optBoolean("admin"))
    }

    suspend fun ytDownloadTracks(id: Long): List<DlTrack> = call("ytDownloadTracks", "id" to "$id").ext().optJSONArray("tracks").objs().map(::dlTrack)

    /** action: pause | resume | cancel (one item, or all with id = null) or parallel (n). */
    suspend fun ytDownloadCtl(action: String, id: Long? = null, n: Int = 1) {
        val p = mutableListOf("action" to action)
        if (action == "parallel") p += "n" to "$n" else if (id == null) p += "all" to "1" else p += "id" to "$id"
        call("ytDownloadCtl", *p.toTypedArray())
    }

    suspend fun ytPlayTrack(t: YtTrack): YtPlay =
        ytPlayOf(call("ytPlay", "id" to t.id, "title" to t.title, "artist" to t.artist, "duration" to "${t.durationSec}", "cover" to t.cover).ext())

    suspend fun radioSearch(q: String): List<YtPlaylistHit> = call("radioSearch", "q" to q).ext().optJSONArray("stations").objs()
        .map { YtPlaylistHit(it.optString("id"), it.optString("name"), it.optString("subtitle"), it.optString("cover"), it.optBoolean("saved")) }
    suspend fun radioPlay(id: String): YtPlay = ytPlayOf(call("radioPlay", "id" to id).ext())
    suspend fun radioPopular(): List<YtPlaylistHit> = call("radioPopular").ext().optJSONArray("stations").objs()
        .map { YtPlaylistHit(it.optString("id"), it.optString("name"), it.optString("subtitle"), it.optString("cover"), it.optBoolean("saved")) }
    private fun station(e: JSONObject, id: Long) = RadioStation(id, e.optString("name"), e.optString("url"), e.optString("cover"), e.optString("homepage"))
    /** The station behind a playing radio song, or null when the song is not a radio. */
    suspend fun radioInfo(songId: Long): Pair<RadioStation, Boolean>? = runCatching { call("radioInfo", "songId" to "tr_$songId").ext() }.getOrNull()?.let {
        val id = it.optLong("savedId"); station(it, id) to (id > 0)
    }
    /** Saves a station straight from a search result. */
    suspend fun radioAddStation(id: String): Long = call("radioAddStation", "id" to id).ext().optLong("id")
    suspend fun radioAdd(songId: Long): Long = call("radioAdd", "songId" to "tr_$songId").ext().optLong("id")
    suspend fun radioGet(id: Long): RadioStation = station(call("radioGet", "id" to "$id").ext(), id)
    suspend fun radioSave(r: RadioStation): Long =
        call("radioSave", "id" to "${r.id}", "name" to r.name, "url" to r.url, "cover" to r.cover, "homepage" to r.homepage).ext().optLong("id")
    suspend fun radioDelete(id: Long) { call("radioDelete", "id" to "$id") }
    /** Uploads a logo image for a saved station; returns the new cover path. */
    suspend fun radioLogo(id: Long, bytes: ByteArray, mime: String): String = withContext(Dispatchers.IO) {
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM).addFormDataPart("id", "$id")
            .addFormDataPart("file", "logo", bytes.toRequestBody(mime.toMediaTypeOrNull())).build()
        http.newCall(Request.Builder().url(url("radioLogo")).post(body).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("HTTP ${r.code}")
            val root = JSONObject(r.body!!.string()).getJSONObject("subsonic-response")
            if (root.optString("status") != "ok") throw ApiException(root.optJSONObject("error")?.optString("message") ?: "Upload failed")
            root.ext().optString("cover")
        }
    }
    /** Server-relative covers (uploaded logos, "/radio-logo/…") need the server address in front. */
    fun absUrl(u: String) = if (u.startsWith("/")) serverAddress.trimEnd('/') + u else u
    suspend fun ytAddPlaylist(id: String) { call("ytAddPlaylist", "id" to id) }
    suspend fun ytRefreshSection(key: String) = withContext(Dispatchers.IO) {
        // Reading YouTube again can take a while on a small server.
        val slow = http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()
        slow.newCall(Request.Builder().url(url("ytRefreshSection", "section" to key)).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("HTTP ${r.code}")
            val root = JSONObject(r.body!!.string()).getJSONObject("subsonic-response")
            if (root.optString("status") != "ok") throw ApiException(root.optJSONObject("error")?.optString("message") ?: "Request failed")
        }
    }
}
