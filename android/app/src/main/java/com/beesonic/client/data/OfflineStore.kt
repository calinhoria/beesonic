package com.beesonic.client.data

import android.content.Context
import android.net.ConnectivityManager
import android.os.StatFs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Songs kept on the phone for trips without a connection.
 *
 * Three ways in: a playlist can be pinned (kept until unpinned), single songs can be pinned from the track menu, and
 * "auto cache" keeps what you play and what is coming up next. Everything counts against one budget (number of songs);
 * when it is full the least recently used song that is not pinned makes room. The default budget is derived from free space.
 */
class OfflineStore(ctx: Context, private val prefs: Prefs, private val api: Api) {
    class Entry(val track: Track, val size: Long, val lastUsed: Long, val pins: Set<String>, val uri: String = "")
    class PlaylistPin(val name: String, val ids: List<Long>)

    private val appCtx = ctx.applicationContext
    /** The index of what is saved stays in the app's private storage; the songs themselves go to the folder chosen in Settings. */
    private val dir = File(appCtx.filesDir, "offline").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    // Own threads at background priority: downloading never competes with the UI or the app's own network calls.
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(WORKERS + 2) { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "offline-dl").apply { isDaemon = true }
    }
    private val scope = CoroutineScope(SupervisorJob() + pool.asCoroutineDispatcher())

    // The live list is a concurrent map (cheap per-song updates); the StateFlow the UI watches is a snapshot published at most once a second.
    private val map = ConcurrentHashMap<Long, Entry>()
    private val _entries = MutableStateFlow<Map<Long, Entry>>(emptyMap())
    private var pubJob: Job? = null
    /** Which song owns which file (document id): beesonic only ever deletes or reuses files it owns. */
    private val docOwner = ConcurrentHashMap<String, Long>()
    private fun docIdOf(uri: String) = runCatching { DocumentsContract.getDocumentId(Uri.parse(uri)) }.getOrNull()
    private fun put(id: Long, e: Entry) {
        map.put(id, e)?.let { old -> if (old.uri != e.uri) docIdOf(old.uri)?.let { docOwner.remove(it) } }
        docIdOf(e.uri)?.let { docOwner[it] = id }
    }
    private fun drop(id: Long) { map.remove(id)?.let { e -> docIdOf(e.uri)?.let { docOwner.remove(it) } } }
    private fun clearMap() { map.clear(); docOwner.clear() }
    private fun publish() {
        _saved.value = map.size
        if (pubJob?.isActive == true) return; pubJob = scope.launch { delay(800); _entries.value = HashMap(map) } }
    val entries: StateFlow<Map<Long, Entry>> = _entries
    private val _playlists = MutableStateFlow<Map<Long, PlaylistPin>>(emptyMap())
    val playlists: StateFlow<Map<Long, PlaylistPin>> = _playlists
    private val _progress = MutableStateFlow<Map<Long, Float>>(emptyMap())
    /** Songs downloading right now, 0..1. */
    val progress: StateFlow<Map<Long, Float>> = _progress
    private val _pending = MutableStateFlow(0)
    private val _total = MutableStateFlow(0)
    private val _done = MutableStateFlow(0)
    private val _filling = MutableStateFlow(false)
    /** Progress of the current download job: songs finished out of all songs that job will save. */
    val total: StateFlow<Int> = _total
    val done: StateFlow<Int> = _done
    // What the notification and Settings show: songs on the phone out of all songs the phone should hold
    // (the whole library while "All songs" syncs, otherwise what is saved plus what is queued).
    private val _saved = MutableStateFlow(0)
    private val _library = MutableStateFlow(0)
    val saved: StateFlow<Int> = _saved
    val target: Flow<Int> = combine(_saved, _pending, _library) { s, p, l -> if (l > 0) maxOf(l, s) else s + p }.distinctUntilChanged()
    val busy: Flow<Boolean> = combine(_pending, _filling) { p, f -> p > 0 || f }.distinctUntilChanged()
    private val receivedBytes = java.util.concurrent.atomic.AtomicLong()
    val totalReceivedBytes: Long get() = receivedBytes.get()
    fun isBusy() = _pending.value > 0 || _filling.value
    /** Songs queued or downloading. */
    val pending: StateFlow<Int> = _pending
    private val _note = MutableStateFlow("")
    val note: StateFlow<String> = _note

    private class Job1(val t: Track, val pin: String?, val sync: Boolean)
    private val queue = Channel<Job1>(Channel.UNLIMITED)
    private val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
    /** Done once the folder has been listed. Until then a song that is there would be downloaded a second time. */
    @Volatile private var listed = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val inFlight = ConcurrentHashMap.newKeySet<Long>()
    private var persistJob: Job? = null

    init {
        // Loading a big index (thousands of songs) must not run on the main thread: it froze the splash screen.
        val first = listed
        scope.launch { load(); scan(); first.complete(Unit); ready.complete(Unit); repeat(WORKERS) { scope.launch { for (j in queue) process(j.t, j.pin, j.sync) } } }
    }

    // ---- lookups ----
    private val _folder = MutableStateFlow(prefs.cacheTree)
    /** The folder songs are saved in (URI string), empty until chosen in Settings. */
    val folder: StateFlow<String> = _folder
    fun hasFolder() = _folder.value.isNotEmpty()
    fun folderName(): String = Uri.decode(_folder.value.substringAfterLast("/")).substringAfter(":", Uri.decode(_folder.value.substringAfterLast("/")))

    /** Picks the folder. Songs saved in an earlier folder stay there but are forgotten by the app. */
    fun setFolder(uri: Uri?) {
        if (uri != null) appCtx.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val v = uri?.toString() ?: ""
        if (v == prefs.cacheTree) return
        prefs.cacheTree = v; _folder.value = v
        clearMap(); publish(); _playlists.value = emptyMap(); prefs.syncMark = 0; persistSoon()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        listed = gate
        scope.launch { try { scan() } finally { gate.complete(Unit) }; applyBudget() }
    }

    fun has(id: Long) = map[id]?.uri?.isNotEmpty() == true
    fun uri(id: Long): Uri? = map[id]?.uri?.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
    private val artCache = object : android.util.LruCache<Long, ByteArray>(40) {}
    /** The cover embedded in the saved mp3, read from the file itself (nothing extra is stored). */
    fun embeddedCover(id: Long): ByteArray? {
        artCache.get(id)?.let { return it }
        val u = uri(id) ?: return null
        val b = runCatching { android.media.MediaMetadataRetriever().let { r -> try { r.setDataSource(appCtx, u); r.embeddedPicture } finally { r.release() } } }.getOrNull()
        if (b != null) artCache.put(id, b)
        return b
    }
    fun usedBytes() = map.values.sumOf { it.size }
    fun freeBytes() = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(0L)
    fun isPinnedPlaylist(id: Long) = _playlists.value.containsKey(id)

    fun pinnedPlaylist(id: Long): PlaylistDetail? {
        val pin = _playlists.value[id] ?: return null
        val tracks = pin.ids.mapNotNull { map[it]?.track }
        return PlaylistDetail(PlaylistItem(id, pin.name, tracks.size, "", tracks.sumOf { it.durationSec }, 0, 0), tracks)
    }

    /** Budget in songs: the user's choice, or a default of at most 1000 songs that uses no more than a quarter of the space available to us. */
    fun defaultBudget(): Int = (((freeBytes() + usedBytes()) * 0.25) / AVG_SONG).toLong().coerceIn(50, 1000).toInt()
    /** -1 in prefs means "all songs": no song limit, only the phone's free space (a 2 GB reserve is left alone). */
    fun unlimited() = prefs.offlineBudget < 0
    fun budget(): Int = if (unlimited()) Int.MAX_VALUE else prefs.offlineBudget.takeIf { it > 0 } ?: defaultBudget()

    fun touch(id: Long) {
        val e = map[id] ?: return
        put(id, Entry(e.track, e.size, System.currentTimeMillis(), e.pins, e.uri)); publish()
        persistSoon()
    }

    // ---- what to keep ----
    /** Queue songs for download. [pin] marks them as kept ("manual", "pl:<id>"); null means auto cache (evictable). */
    fun cache(tracks: List<Track>, pin: String? = null, sync: Boolean = false) {
        if (!hasFolder()) { _note.value = "Choose an offline folder in Settings first"; return }
        for (t in tracks) {
            if (has(t.id)) { if (pin != null) addPin(t.id, pin) } else { _pending.update { it + 1 }; if (!sync) _total.update { it + 1 }; if (sync) open.add(t.id); queue.trySend(Job1(t, pin, sync)) }
        }
    }

    fun pinPlaylist(id: Long, name: String, tracks: List<Track>) {
        _playlists.update { it + (id to PlaylistPin(name, tracks.map { t -> t.id })) }
        persistSoon()
        cache(tracks, "pl:$id")
    }

    fun unpinPlaylist(id: Long) {
        _playlists.update { it - id }
        for ((k, e) in map.entries.toList()) if ("pl:$id" in e.pins) put(k, Entry(e.track, e.size, e.lastUsed, e.pins - "pl:$id", e.uri))
        publish()
        persistSoon()
    }

    fun remove(id: Long) {
        map[id]?.uri?.takeIf { it.isNotEmpty() }?.let { runCatching { DocumentsContract.deleteDocument(appCtx.contentResolver, Uri.parse(it)) } }
        drop(id); publish()
        persistSoon()
    }

    fun clearAuto() { map.filter { it.value.pins.isEmpty() }.keys.forEach { remove(it) } }
    fun clearAll() { map.keys.toList().forEach { remove(it) }; _playlists.value = emptyMap(); prefs.syncMark = 0; persistSoon() }

    /** Called when a song starts playing: keeps it (auto cache) along with the next few in the queue. */
    fun onPlayed(t: Track, upcoming: List<Track>) {
        touch(t.id)
        if (!prefs.offlineAuto) return
        cache(listOf(t) + upcoming)
    }

    /** Tops the cache up to the budget: favourites first, then what the Home page shows, then random songs. */
    // ---- "All songs" sync: resumes after the last song that was completely saved ----
    private val open = java.util.concurrent.ConcurrentSkipListSet<Long>()   // queued by the sync, not finished yet
    @Volatile private var failedMin = Long.MAX_VALUE
    @Volatile private var maxQueued = 0L
    private var syncJob: kotlinx.coroutines.Job? = null
    @Volatile private var lastSync = 0L

    /** Starts (or stops) the sync to match the chosen budget. Called when the option changes, at app start and when the folder changes. */
    fun applyBudget(force: Boolean = true) {
        if (unlimited() && hasFolder()) {
            if (syncJob?.isActive == true) return
            if (!force && System.currentTimeMillis() - lastSync < 10 * 60_000) return
            lastSync = System.currentTimeMillis()
            syncJob = scope.launch { do { syncAgain = false; sync() } while (syncAgain) }
        } else if (force) {
            syncJob?.cancel(); syncJob = null
            // Drop what the sync had queued; songs already saved stay.
            _filling.value = false
        }
    }

    @Volatile private var syncAgain = false

    /** The server has new songs: fetch them now. A pass that is already running is followed by one more. */
    fun libraryChanged() {
        if (!unlimited() || !hasFolder()) return
        syncAgain = true
        if (syncJob?.isActive == true) return
        lastSync = System.currentTimeMillis()
        syncJob = scope.launch { while (syncAgain) { syncAgain = false; sync() } }
    }

    private suspend fun sync() {
        ready.await()
        listed.await()
        _filling.value = true
        failedMin = Long.MAX_VALUE; maxQueued = prefs.syncMark
        try {
            var after = prefs.syncMark
            var first = true
            val t0 = System.currentTimeMillis()
            runCatching { _library.value = api.songsAfter(0, 1).second }
            var next: kotlinx.coroutines.Deferred<Pair<List<Track>, Int>>? = scope.async { api.songsAfter(after, PAGE) }
            while (unlimited()) {
                val (page, left) = next!!.await()
                if (first) { first = false; _total.update { it + left }; if (left == 0) break }
                if (page.isEmpty()) break
                // Ask for the following page right away, while this one is being settled.
                val last = page.last().id
                next = scope.async { api.songsAfter(last, PAGE) }
                // Songs already saved (or already sitting in the folder under their server name) are settled here, without any queueing.
                val (have, need) = page.partition { has(it.id) || adoptByName(it, null, it.file) }
                _done.update { it + have.size }
                while (prefs.offlineWifiOnly && metered() && unlimited()) { _note.value = "Waiting for Wi-Fi…"; delay(5000) }
                if (_note.value == "Waiting for Wi-Fi…") _note.value = ""
                // One free-space reading per batch: queue what fits (server sizes), keep the 2 GB reserve.
                var room = freeBytes() - RESERVE
                val fits = need.takeWhile { t -> (room - t.size).also { room = it } >= 0 }
                cache(fits, sync = true)
                if (fits.size < need.size) {
                    _total.update { (it - (need.size - fits.size)).coerceAtLeast(0) }
                    _note.value = "Phone storage is full"
                    break
                }
                after = last; maxQueued = after
                markProgress()
                android.util.Log.i("OfflineSync", "page up to id $last: ${have.size} present, ${need.size} to download, ${System.currentTimeMillis() - t0} ms since start")
                while (_pending.value > WORKERS * 4 && unlimited()) delay(300)
            }
            next?.cancel()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Throwable) { _note.value = e.message ?: "Could not sync" }
        finally {
            _filling.value = false
            // Wait for the queued songs, then close the books.
            while (_pending.value > 0 && unlimited()) delay(500)
            markProgress()
            _total.value = _done.value + _pending.value
            _library.value = 0
            resetIfIdle()
        }
    }

    /** Moves the saved mark forward to just before the oldest song that is still open or failed. */
    private fun markProgress() {
        val floor = minOf(open.firstOrNull() ?: Long.MAX_VALUE, failedMin)
        val mark = if (floor == Long.MAX_VALUE) maxQueued else floor - 1
        if (mark > prefs.syncMark) prefs.syncMark = mark
    }

    private fun resetIfIdle() { if (_pending.value == 0 && !_filling.value) { _total.value = 0; _done.value = 0 } }

    // ---- downloading ----
    /**
     * Files found in the folder by name (name -> size) and their document ids. The phone's storage does not tell
     * "Song.mp3" from "song.mp3", so neither do these.
     */
    private val folderFiles = java.util.concurrent.ConcurrentSkipListMap<String, Long>(String.CASE_INSENSITIVE_ORDER)
    private val folderDocs = java.util.concurrent.ConcurrentSkipListMap<String, String>(String.CASE_INSENSITIVE_ORDER)
    private val parts: MutableSet<String> = ConcurrentHashMap.newKeySet()   // .part files being written right now

    /** The name used when another file already has the server's name: "Title_x (123).mp3". */
    private fun altName(name: String, id: Long): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($id)${name.substring(dot)}" else "$name ($id)"
    }

    /**
     * Adopts a file already in the folder (under the server name, or the collision name) when its size matches the server's.
     * Files of other songs and files beesonic did not write are never touched; only beesonic's own damaged copy is deleted.
     */
    private fun adoptByName(t: Track, pin: String?, name: String): Boolean {
        if (name.isBlank()) return false
        for (n in listOf(name, altName(name, t.id))) {
            val local = folderFiles[n] ?: continue
            val docId = folderDocs[n] ?: continue
            if (local <= 0L) continue
            val owner = docOwner[docId]
            if (owner != null && owner != t.id) continue
            if (t.size > 0 && local != t.size) {
                if (owner == t.id) {
                    runCatching { DocumentsContract.deleteDocument(appCtx.contentResolver, DocumentsContract.buildDocumentUriUsingTree(Uri.parse(_folder.value), docId)) }
                    folderFiles.remove(n); folderDocs.remove(n); drop(t.id)
                }
                continue
            }
            put(t.id, Entry(t, local, System.currentTimeMillis(), setOfNotNull(pin), DocumentsContract.buildDocumentUriUsingTree(Uri.parse(_folder.value), docId).toString())); publish()
            persistSoon()
            return true
        }
        return false
    }

    private fun metered() = runCatching { appCtx.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered }.getOrDefault(false)

    private suspend fun process(t: Track, pin: String?, sync: Boolean) {
        var ok = false
        if (!inFlight.add(t.id)) { _done.update { it + 1 }; _pending.update { (it - 1).coerceAtLeast(0) }; return }
        if (sync && !unlimited()) { inFlight.remove(t.id); open.remove(t.id); _pending.update { (it - 1).coerceAtLeast(0) }; resetIfIdle(); return }
        try {
            listed.await()
            if (has(t.id)) { pin?.let { addPin(t.id, it) }; ok = true; return }
            if (prefs.offlineWifiOnly && pin != "manual" && metered()) {
                _note.value = "Waiting for Wi-Fi…"
                if (!sync) return
                // The sync waits for Wi-Fi instead of counting the song as failed.
                while (prefs.offlineWifiOnly && metered() && unlimited()) delay(5000)
                if (!unlimited()) return
                _note.value = ""
            }
            // The sync checks space once per batch (from the server's file sizes); single songs check here.
            if (!sync && freeBytes() < RESERVE) { _note.value = "Phone storage is almost full"; return }
            if (!makeRoom(pin != null)) { _note.value = "Cache budget is full"; return }
            val cr = appCtx.contentResolver
            val treeUri = Uri.parse(_folder.value)
            val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
            // Already in the folder under the server's own file name: just remember it.
            if (adoptByName(t, pin, t.file)) { ok = true; return }
            var size = 0L
            var doc: Uri? = null
            var partName: String? = null
            try {
                api.http.newCall(Request.Builder().url(api.downloadUrl(t.id)).build()).execute().use { r ->
                    if (!r.isSuccessful) error("Server answered ${r.code}")
                    val body = r.body ?: error("Empty response")
                    // The file keeps the name it has on the server (from the download headers).
                    val name = Regex("filename=\"([^\"]+)\"").find(r.header("Content-Disposition") ?: "")?.groupValues?.get(1)
                        ?.replace(Regex("[\\\\/]"), "_")?.takeIf { it.isNotBlank() } ?: t.file.ifBlank { "${t.artist} - ${t.title}.mp3".replace(Regex("[\\\\/:*?\"<>|]"), "_") }
                    if (adoptByName(t, pin, name)) { ok = true; return }
                    // Another file (the user's, or another song's) already has this name: save under "name (id)" next to it.
                    val target = if (folderFiles.containsKey(name)) altName(name, t.id) else name
                    // Written as "<name>.beesonic-part" and renamed only when the whole song arrived, so a stopped download never looks like a song.
                    val part = "$target$PART"
                    parts.add(part); partName = part
                    folderDocs[part]?.let { id -> runCatching { DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(treeUri, id)) } }
                    val d = DocumentsContract.createDocument(cr, parent, "application/octet-stream", part) ?: error("Cannot write to the chosen folder")
                    doc = d
                    val total = body.contentLength().coerceAtLeast(1)
                    var lastTick = 0L
                    body.byteStream().use { input ->
                        (cr.openOutputStream(d, "w") ?: error("Cannot write to the chosen folder")).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                out.write(buf, 0, n); size += n
                                receivedBytes.addAndGet(n.toLong())
                                val now = System.currentTimeMillis()
                                if (now - lastTick > 300) { lastTick = now; _progress.update { it + (t.id to size.toFloat() / total) } }
                            }
                        }
                    }
                    val fin = DocumentsContract.renameDocument(cr, d, target) ?: error("Cannot finish the file")
                    doc = fin; parts.remove(part); folderDocs.remove(part)
                    folderFiles[target] = size; folderDocs[target] = DocumentsContract.getDocumentId(fin)
                }
            } catch (e: Throwable) {
                doc?.let { runCatching { DocumentsContract.deleteDocument(cr, it) } }
                partName?.let { parts.remove(it) }
                throw e
            }
            put(t.id, Entry(t, size, System.currentTimeMillis(), setOfNotNull(pin), doc.toString())); publish()
            persistSoon()
            ok = true
            if (_note.value.isNotEmpty()) _note.value = ""
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _note.value = "Could not cache “${t.title}”: ${e.message}"
            delay(500)
        } finally {
            inFlight.remove(t.id)
            _progress.update { it - t.id }
            if (sync) { open.remove(t.id); if (!ok) failedMin = minOf(failedMin, t.id) }
            _done.update { it + 1 }
            if (sync && _done.value % 20 == 0) markProgress()
            _pending.update { (it - 1).coerceAtLeast(0) }
            resetIfIdle()
        }
    }

    /** Evicts least recently used unpinned songs until there is room; explicit pins may exceed the budget. */
    private fun makeRoom(explicit: Boolean): Boolean {
        val limit = budget()
        while (map.size >= limit) {
            val victim = map.filter { it.value.pins.isEmpty() }.minByOrNull { it.value.lastUsed }?.key
            if (victim == null) return explicit
            remove(victim)
        }
        return true
    }

    private fun addPin(id: Long, pin: String) {
        val e = map[id] ?: return
        if (pin in e.pins) return
        put(id, Entry(e.track, e.size, e.lastUsed, e.pins + pin, e.uri)); publish()
        persistSoon()
    }

    // ---- persistence ----
    private fun persistSoon() {
        // Not cancelled by newer changes: during a long download the index is still written every few seconds.
        if (persistJob?.isActive == true) return
        persistJob = scope.launch {
            delay(4000)
            val songs = JSONArray()
            map.forEach { (id, e) ->
                songs.put(JSONObject().put("id", id).put("title", e.track.title).put("artist", e.track.artist).put("album", e.track.album)
                    .put("albumId", e.track.albumId).put("artistId", e.track.artistId).put("dur", e.track.durationSec).put("size", e.size)
                    .put("used", e.lastUsed).put("uri", e.uri).put("tree", _folder.value).put("pins", JSONArray(e.pins.toList())))
            }
            val pls = JSONArray()
            _playlists.value.forEach { (id, p) -> pls.put(JSONObject().put("id", id).put("name", p.name).put("ids", JSONArray(p.ids))) }
            val tmp = File(dir, "index.json.tmp")
            tmp.writeText(JSONObject().put("songs", songs).put("playlists", pls).toString())
            tmp.renameTo(indexFile)
        }
    }

    private fun load() {
        runCatching {
            val o = JSONObject(indexFile.readText())
            val m = HashMap<Long, Entry>()
            val a = o.optJSONArray("songs") ?: JSONArray()
            for (i in 0 until a.length()) {
                val s = a.getJSONObject(i); val id = s.getLong("id")
                val uri = s.optString("uri"); if (uri.isEmpty() || s.optString("tree") != _folder.value) continue
                val pins = s.optJSONArray("pins")?.let { p -> (0 until p.length()).map { p.getString(it) }.toSet() } ?: emptySet()
                m[id] = Entry(Track(id, s.optString("title"), s.optString("artist"), s.optString("album"), s.optLong("albumId"), s.optLong("artistId"), s.optInt("dur")),
                    s.optLong("size"), s.optLong("used"), pins, uri)
            }
            clearMap(); m.forEach { (k, v) -> put(k, v) }; publish()
            val pm = HashMap<Long, PlaylistPin>()
            val pa = o.optJSONArray("playlists") ?: JSONArray()
            for (i in 0 until pa.length()) {
                val p = pa.getJSONObject(i); val ids = p.optJSONArray("ids")
                pm[p.getLong("id")] = PlaylistPin(p.optString("name"), if (ids == null) emptyList() else (0 until ids.length()).map { ids.getLong(it) })
            }
            _playlists.value = pm
        }
    }

    /** Reads the chosen folder once: forgets songs whose file was removed by hand and adopts `... [id].mp3` files the app did not know about. */
    private fun scan() {
        if (!hasFolder()) return
        val t0 = System.currentTimeMillis()
        runCatching {
            val tree = Uri.parse(_folder.value)
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val present = HashSet<String>()
            // Not cleared first: songs being saved meanwhile are looked up in these.
            val before = folderFiles.keys.toList()
            val seen = java.util.TreeSet(String.CASE_INSENSITIVE_ORDER)
            val found = HashMap<Long, Entry>()
            val stale = ArrayList<String>()
            val re = Regex("^(.*?) - (.*) \\[(\\d+)\\]\\.mp3$")
            appCtx.contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0); present.add(docId)
                    val fname = c.getString(1) ?: continue
                    if (fname.endsWith(PART)) { if (fname !in parts) stale.add(docId); continue }
                    folderFiles[fname] = c.getLong(2); folderDocs[fname] = docId; seen.add(fname)
                    val m = re.find(fname) ?: continue
                    val id = m.groupValues[3].toLongOrNull() ?: continue
                    if (c.getLong(2) <= 0L) continue
                    found[id] = Entry(Track(id, m.groupValues[2], m.groupValues[1], "", 0L, 0L, 0), c.getLong(2), c.getLong(3), emptySet(), DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString())
                }
            } ?: return@runCatching
            before.filterNot { it in seen }.forEach { folderFiles.remove(it); folderDocs.remove(it) }
            // Leftovers of downloads that were interrupted are removed here.
            stale.forEach { id -> runCatching { DocumentsContract.deleteDocument(appCtx.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) } }
            val gone = map.filter { (_, e) -> e.uri.isNotEmpty() && runCatching { DocumentsContract.getDocumentId(Uri.parse(e.uri)) }.getOrNull() !in present }.keys
            val adopt = found.filterKeys { !has(it) }
            android.util.Log.i("OfflineSync", "folder scan: ${present.size} files in ${System.currentTimeMillis() - t0} ms")
            if (gone.isNotEmpty() || adopt.isNotEmpty()) { gone.forEach { drop(it) }; adopt.forEach { (k, v) -> put(k, v) }; publish(); persistSoon() }
        }
    }

    fun verify() = scope.launch { scan() }

    companion object { const val WORKERS = 5
        const val PAGE = 500
        const val RESERVE = 2_000_000_000L
        /** Suffix of files being downloaded; only these are cleaned up (other apps' .part files are left alone). */
        const val PART = ".beesonic-part"
        const val AVG_SONG = 5_500_000L }
}
