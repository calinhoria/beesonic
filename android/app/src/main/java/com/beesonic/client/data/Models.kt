package com.beesonic.client.data

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val artistId: Long = 0,
    val durationSec: Int = 0,
    val starred: Boolean = false,
    /** File name on the server (kept as is when the song is saved offline). */
    val file: String = "",
    /** Size of the file on the server, in bytes (0 when unknown). */
    val size: Long = 0,
)

data class AlbumItem(val id: Long, val name: String, val artist: String, val artistId: Long, val year: Int, val songCount: Int, val durationSec: Int)
data class ArtistItem(val id: Long, val name: String, val albumCount: Int)
data class PlaylistItem(val id: Long, val name: String, val songCount: Int, val owner: String, val durationSec: Int, val created: Long, val changed: Long, val starred: Boolean = false)

data class AlbumDetail(val album: AlbumItem, val tracks: List<Track>)
data class ArtistDetail(val artist: ArtistItem, val albums: List<AlbumItem>)
data class PlaylistDetail(val playlist: PlaylistItem, val tracks: List<Track>)
data class SearchResult(val songs: List<Track>, val albums: List<AlbumItem>, val artists: List<ArtistItem>)

/** [shared]: a TV everyone at home can pick, whoever it is playing for now. */
/** [hidden]: left out of this account's device list (Settings → Devices). [web]: a TV's own settings page at home. */
data class Device(val id: String, val name: String, val type: String, val active: Boolean, val shared: Boolean = false, val guest: Boolean = false, val host: String = "", val join: Boolean = false, val hidden: Boolean = false, val web: String = "", val unavailable: Boolean = false)

/** Mirror of the server's authoritative per-user player state. */
data class PState(
    val v: Long,
    val queue: List<Long>,
    val index: Int,
    val playing: Boolean,
    val posMs: Long,
    val ts: Long,
    val volume: Int,
    val shuffle: Boolean,
    val repeat: String,
    val active: String,
    val track: Track?,
    val by: String,
    val src: String = "",
    val fade: Int = 0,
    val fadeCurve: String = "equal_power",
    val fadeNext: Boolean = false,
    /** Radio mode: the server keeps adding songs to the queue. */
    val endless: Boolean = false,
    /** The account's YouTube settings. */
    val noYoutube: Boolean = false,
    val noAutoDownload: Boolean = false,
    val speakerPreset: String = "",
    /** Counts the position moves a command asked for; the device that plays seeks only when it changes. */
    val seek: Long = 0,
)

/** One Home tile built by the server: kind is album, playlist or yt (cover is a coverArt id, or a URL for yt). */
data class HomeItem(val kind: String, val id: String, val title: String, val subtitle: String, val cover: String, val starred: Boolean = false)
/** [lists]: for "playlists", the tiles as "fav", "added" and "played" (empty from an older server). */
data class HomeSection(val key: String, val title: String, val kind: String, val items: List<HomeItem>, val lists: Map<String, List<HomeItem>> = emptyMap())

data class YtTrack(val id: String, val title: String, val artist: String, val durationSec: Int, val cover: String, val inLibrary: Boolean, val state: String = "", val pct: Float = 0f)
/** Live download state of one YouTube video, pushed by the server over the websocket (queued | downloading | converting | done | error). */
data class YtProg(val st: String, val pct: Float)
/** Progress of an "add playlist to library" job. */
data class YtAddProg(val state: String, val done: Int, val total: Int, val err: String = "")
/** A saved internet radio station (id 0 = not saved). */
data class RadioStation(val id: Long, val name: String, val url: String, val cover: String, val homepage: String)
data class YtPlaylistHit(val id: String, val title: String, val subtitle: String, val cover: String, val saved: Boolean = false)
data class YtPlaylist(val id: String, val title: String, val author: String, val cover: String, val tracks: List<YtTrack>, val added: Boolean, val adding: YtAddProg? = null)
/** Song ids the server prepared for a YouTube play (pending ones start downloading right away). */
data class YtPlay(val ids: List<Long>, val index: Int, val name: String)
/** One entry of the server's download queue: a single song or a playlist batch.
 *  state: queued | running | paused | done | error | canceled; stage of the song being fetched: downloading | converting | queued. */
data class DlItem(
    val id: Long, val kind: String, val ytId: String, val title: String, val artist: String, val cover: String, val user: String, val source: String,
    val state: String, val error: String, val total: Int, val done: Int, val failed: Int, val created: Long, val finished: Long, val song: Long,
    val tracks: List<DlTrack>, val current: String, val pct: Float, val stage: String,
)
/** One song of a queue item (state: pending | running | done | error | canceled). */
data class DlTrack(val idx: Int, val ytId: String, val title: String, val artist: String, val state: String, val error: String, val song: Long, val pct: Float)
data class DlPage(val items: List<DlItem>, val total: Int, val parallel: Int, val admin: Boolean)
/** What "download" returned: the song id to queue, and whether it was already in the library. */
data class YtDownloadStart(val song: Long, val inLibrary: Boolean)
