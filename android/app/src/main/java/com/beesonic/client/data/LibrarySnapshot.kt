package com.beesonic.client.data

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** A read-only catalog on disk. A query materializes only its requested rows. */
class LibrarySnapshot internal constructor(
    private val file: File,
    val songCount: Int,
    val syncedAt: Long,
) {
    private suspend fun <T> read(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use(block)
    }

    private fun <T> SQLiteDatabase.rows(sql: String, args: Array<String> = emptyArray(), decode: (JSONObject) -> T): List<T> =
        rawQuery(sql, args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(decode(JSONObject(cursor.getString(0)))) }
        }

    suspend fun songs(offset: Int, limit: Int) = read { it.rows(
        "SELECT data FROM songs ORDER BY title COLLATE NOCASE, id LIMIT ? OFFSET ?", arrayOf("$limit", "$offset"), ::catalogTrack,
    ) }

    suspend fun albums(offset: Int, limit: Int) = read { it.rows(
        "SELECT data FROM albums ORDER BY name COLLATE NOCASE, id LIMIT ? OFFSET ?", arrayOf("$limit", "$offset"), ::catalogAlbum,
    ) }

    suspend fun artists(offset: Int, limit: Int) = read { it.rows(
        "SELECT data FROM artists ORDER BY name COLLATE NOCASE, id LIMIT ? OFFSET ?", arrayOf("$limit", "$offset"), ::catalogArtist,
    ) }

    suspend fun playlists() = read { it.rows("SELECT data FROM playlists", decode = ::catalogPlaylist) }
    suspend fun liked(offset: Int, limit: Int) = read { it.rows(
        "SELECT s.data FROM liked l JOIN songs s ON s.id=l.song ORDER BY l.position LIMIT ? OFFSET ?",
        arrayOf("$limit", "$offset"), ::catalogTrack,
    ) }

    suspend fun album(id: Long): AlbumDetail? = read { db ->
        val args = arrayOf("$id")
        db.rows("SELECT data FROM albums WHERE id=?", args, ::catalogAlbum).singleOrNull()?.let {
            AlbumDetail(it, db.rows("SELECT data FROM songs WHERE album=? ORDER BY disc, track, title, id", args, ::catalogTrack))
        }
    }

    suspend fun artist(id: Long): ArtistDetail? = read { db ->
        val args = arrayOf("$id")
        db.rows("SELECT data FROM artists WHERE id=?", args, ::catalogArtist).singleOrNull()?.let {
            ArtistDetail(it, db.rows("SELECT data FROM albums WHERE artist=? ORDER BY name COLLATE NOCASE, id", args, ::catalogAlbum))
        }
    }

    suspend fun playlist(id: Long): PlaylistDetail? = read { db ->
        val args = arrayOf("$id")
        db.rows("SELECT data FROM playlists WHERE id=?", args, ::catalogPlaylist).singleOrNull()?.let {
            PlaylistDetail(it, db.rows(
                "SELECT s.data FROM playlist_songs p JOIN songs s ON s.id=p.song WHERE p.playlist=? ORDER BY p.position",
                args, ::catalogTrack,
            ))
        }
    }

    suspend fun search(query: String): Pair<SearchResult, List<PlaylistItem>> = read { db ->
        val words = query.lowercase(java.util.Locale.ROOT).split(Regex("\\s+")).filter { it.isNotBlank() }
        val filter = words.joinToString(" AND ") { "instr(search, ?) > 0" }.ifEmpty { "1" }
        val args = words.toTypedArray()
        SearchResult(
            db.rows("SELECT data FROM songs WHERE $filter ORDER BY title COLLATE NOCASE, id LIMIT 20", args, ::catalogTrack),
            db.rows("SELECT data FROM albums WHERE $filter ORDER BY name COLLATE NOCASE, id LIMIT 10", args, ::catalogAlbum),
            db.rows("SELECT data FROM artists WHERE $filter ORDER BY name COLLATE NOCASE, id LIMIT 10", args, ::catalogArtist),
        ) to db.rows("SELECT data FROM playlists WHERE $filter ORDER BY name COLLATE NOCASE, id LIMIT 12", args, ::catalogPlaylist)
    }
}

internal fun catalogId(value: String) = value.substringAfter('_').toLongOrNull() ?: 0L
internal fun catalogTrack(o: JSONObject) = Track(
    catalogId(o.optString("id")), o.optString("title"), o.optString("artist"), o.optString("album"),
    catalogId(o.optString("albumId")), catalogId(o.optString("artistId")), o.optInt("duration"), o.has("starred"),
)
internal fun catalogAlbum(o: JSONObject) = AlbumItem(
    catalogId(o.optString("id")), o.optString("name").ifEmpty { o.optString("title") }, o.optString("artist"),
    catalogId(o.optString("artistId")), o.optInt("year"), o.optInt("songCount"), o.optInt("duration"),
)
internal fun catalogArtist(o: JSONObject) = ArtistItem(catalogId(o.optString("id")), o.optString("name"), o.optInt("albumCount"))
internal fun catalogPlaylist(o: JSONObject) = PlaylistItem(
    catalogId(o.optString("id")), o.optString("name"), o.optInt("songCount"), o.optString("owner"), o.optInt("duration"),
    catalogTime(o.optString("created")), catalogTime(o.optString("changed")),
)
private fun catalogTime(value: String) = runCatching { java.time.Instant.parse(value).epochSecond }.getOrDefault(0L)
