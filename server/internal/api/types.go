package api

import "encoding/xml"

// One set of structs serves both the XML and JSON encodings of the Subsonic protocol.

type Response struct {
	CastTicket *castTicket `xml:"castTicket,omitempty" json:"castTicket,omitempty"`

	XMLName       xml.Name `xml:"subsonic-response" json:"-"`
	Xmlns         string   `xml:"xmlns,attr" json:"-"`
	Status        string   `xml:"status,attr" json:"status"`
	Version       string   `xml:"version,attr" json:"version"`
	Type          string   `xml:"type,attr" json:"type"`
	ServerVersion string   `xml:"serverVersion,attr" json:"serverVersion"`
	OpenSubsonic  bool     `xml:"openSubsonic,attr" json:"openSubsonic"`

	Error *Error `xml:"error,omitempty" json:"error,omitempty"`

	License        *License       `xml:"license,omitempty" json:"license,omitempty"`
	MusicFolders   *MusicFolders  `xml:"musicFolders,omitempty" json:"musicFolders,omitempty"`
	Indexes        *Indexes       `xml:"indexes,omitempty" json:"indexes,omitempty"`
	Directory      *Directory     `xml:"directory,omitempty" json:"directory,omitempty"`
	Genres         *Genres        `xml:"genres,omitempty" json:"genres,omitempty"`
	Artists        *Artists       `xml:"artists,omitempty" json:"artists,omitempty"`
	Artist         *ArtistID3     `xml:"artist,omitempty" json:"artist,omitempty"`
	Album          *AlbumID3      `xml:"album,omitempty" json:"album,omitempty"`
	Song           *Child         `xml:"song,omitempty" json:"song,omitempty"`
	ArtistInfo     *ArtistInfo    `xml:"artistInfo,omitempty" json:"artistInfo,omitempty"`
	ArtistInfo2    *ArtistInfo    `xml:"artistInfo2,omitempty" json:"artistInfo2,omitempty"`
	AlbumInfo      *AlbumInfo     `xml:"albumInfo,omitempty" json:"albumInfo,omitempty"`
	SimilarSongs   *SongList      `xml:"similarSongs,omitempty" json:"similarSongs,omitempty"`
	SimilarSongs2  *SongList      `xml:"similarSongs2,omitempty" json:"similarSongs2,omitempty"`
	TopSongs       *SongList      `xml:"topSongs,omitempty" json:"topSongs,omitempty"`
	AlbumList      *AlbumList     `xml:"albumList,omitempty" json:"albumList,omitempty"`
	AlbumList2     *AlbumList2    `xml:"albumList2,omitempty" json:"albumList2,omitempty"`
	RandomSongs    *SongList      `xml:"randomSongs,omitempty" json:"randomSongs,omitempty"`
	SongsByGenre   *SongList      `xml:"songsByGenre,omitempty" json:"songsByGenre,omitempty"`
	NowPlaying     *NowPlaying    `xml:"nowPlaying,omitempty" json:"nowPlaying,omitempty"`
	Starred        *Starred       `xml:"starred,omitempty" json:"starred,omitempty"`
	Starred2       *Starred2      `xml:"starred2,omitempty" json:"starred2,omitempty"`
	SearchResult   *SearchResult  `xml:"searchResult,omitempty" json:"searchResult,omitempty"`
	SearchResult2  *SearchResult2 `xml:"searchResult2,omitempty" json:"searchResult2,omitempty"`
	SearchResult3  *SearchResult2 `xml:"searchResult3,omitempty" json:"searchResult3,omitempty"`
	Playlists      *Playlists     `xml:"playlists,omitempty" json:"playlists,omitempty"`
	Playlist       *Playlist      `xml:"playlist,omitempty" json:"playlist,omitempty"`
	Lyrics         *Lyrics        `xml:"lyrics,omitempty" json:"lyrics,omitempty"`
	LyricsList     *LyricsList    `xml:"lyricsList,omitempty" json:"lyricsList,omitempty"`
	PlayQueue      *PlayQueue     `xml:"playQueue,omitempty" json:"playQueue,omitempty"`
	PlayQueueIdx   *PlayQueue     `xml:"playQueueByIndex,omitempty" json:"playQueueByIndex,omitempty"`
	Bookmarks      *Bookmarks     `xml:"bookmarks,omitempty" json:"bookmarks,omitempty"`
	Shares         *Shares        `xml:"shares,omitempty" json:"shares,omitempty"`
	User           *User          `xml:"user,omitempty" json:"user,omitempty"`
	Users          *Users         `xml:"users,omitempty" json:"users,omitempty"`
	Radios         *Radios        `xml:"internetRadioStations,omitempty" json:"internetRadioStations,omitempty"`
	ScanStatus     *ScanStatus    `xml:"scanStatus,omitempty" json:"scanStatus,omitempty"`
	ChatMessages   *ChatMessages  `xml:"chatMessages,omitempty" json:"chatMessages,omitempty"`
	Podcasts       *Empty         `xml:"podcasts,omitempty" json:"podcasts,omitempty"`
	NewestPodcasts *Empty         `xml:"newestPodcasts,omitempty" json:"newestPodcasts,omitempty"`
	Videos         *Empty         `xml:"videos,omitempty" json:"videos,omitempty"`
	Extensions     []Extension    `xml:"openSubsonicExtensions,omitempty" json:"openSubsonicExtensions,omitempty"`
	TokenInfo      *TokenInfo     `xml:"tokenInfo,omitempty" json:"tokenInfo,omitempty"`
	// Ext carries beesonic extension payloads (YouTube, home); JSON only.
	Ext any `xml:"-" json:"beesonic,omitempty"`
	// OldExt is the same payload under the name that apps from before the rename read.
	OldExt any `xml:"-" json:"castbox,omitempty"`
}

type Empty struct{}

type Error struct {
	Code    int    `xml:"code,attr" json:"code"`
	Message string `xml:"message,attr" json:"message"`
}

type License struct {
	Valid bool   `xml:"valid,attr" json:"valid"`
	Email string `xml:"email,attr,omitempty" json:"email,omitempty"`
}

type Extension struct {
	Name     string `xml:"name,attr" json:"name"`
	Versions []int  `xml:"versions" json:"versions"`
}

type TokenInfo struct {
	Username string `xml:"username,attr" json:"username"`
}

type MusicFolders struct {
	Folder []MusicFolder `xml:"musicFolder" json:"musicFolder"`
}
type MusicFolder struct {
	ID   int64  `xml:"id,attr" json:"id"`
	Name string `xml:"name,attr" json:"name"`
}

type Indexes struct {
	LastModified    int64   `xml:"lastModified,attr" json:"lastModified"`
	IgnoredArticles string  `xml:"ignoredArticles,attr" json:"ignoredArticles"`
	Index           []Index `xml:"index" json:"index,omitempty"`
	Child           []Child `xml:"child" json:"child,omitempty"`
}
type Index struct {
	Name   string        `xml:"name,attr" json:"name"`
	Artist []IndexArtist `xml:"artist" json:"artist"`
}
type IndexArtist struct {
	ID      string `xml:"id,attr" json:"id"`
	Name    string `xml:"name,attr" json:"name"`
	Starred string `xml:"starred,attr,omitempty" json:"starred,omitempty"`
}

type Directory struct {
	ID        string  `xml:"id,attr" json:"id"`
	Parent    string  `xml:"parent,attr,omitempty" json:"parent,omitempty"`
	Name      string  `xml:"name,attr" json:"name"`
	Starred   string  `xml:"starred,attr,omitempty" json:"starred,omitempty"`
	PlayCount int64   `xml:"playCount,attr,omitempty" json:"playCount,omitempty"`
	Child     []Child `xml:"child" json:"child,omitempty"`
}

type ArtistRef struct {
	ID   string `xml:"id,attr" json:"id"`
	Name string `xml:"name,attr" json:"name"`
}
type ItemGenre struct {
	Name string `xml:"name,attr" json:"name"`
}

type Child struct {
	ID                 string      `xml:"id,attr" json:"id"`
	Parent             string      `xml:"parent,attr,omitempty" json:"parent,omitempty"`
	IsDir              bool        `xml:"isDir,attr" json:"isDir"`
	Title              string      `xml:"title,attr" json:"title"`
	Album              string      `xml:"album,attr,omitempty" json:"album,omitempty"`
	Artist             string      `xml:"artist,attr,omitempty" json:"artist,omitempty"`
	Track              int         `xml:"track,attr,omitempty" json:"track,omitempty"`
	Year               int         `xml:"year,attr,omitempty" json:"year,omitempty"`
	Genre              string      `xml:"genre,attr,omitempty" json:"genre,omitempty"`
	CoverArt           string      `xml:"coverArt,attr,omitempty" json:"coverArt,omitempty"`
	Size               int64       `xml:"size,attr,omitempty" json:"size,omitempty"`
	ContentType        string      `xml:"contentType,attr,omitempty" json:"contentType,omitempty"`
	Suffix             string      `xml:"suffix,attr,omitempty" json:"suffix,omitempty"`
	Duration           int         `xml:"duration,attr,omitempty" json:"duration,omitempty"`
	BitRate            int         `xml:"bitRate,attr,omitempty" json:"bitRate,omitempty"`
	Path               string      `xml:"path,attr,omitempty" json:"path,omitempty"`
	PlayCount          int         `xml:"playCount,attr,omitempty" json:"playCount,omitempty"`
	DiscNumber         int         `xml:"discNumber,attr,omitempty" json:"discNumber,omitempty"`
	Created            string      `xml:"created,attr,omitempty" json:"created,omitempty"`
	AlbumID            string      `xml:"albumId,attr,omitempty" json:"albumId,omitempty"`
	ArtistID           string      `xml:"artistId,attr,omitempty" json:"artistId,omitempty"`
	Type               string      `xml:"type,attr,omitempty" json:"type,omitempty"`
	IsVideo            bool        `xml:"isVideo,attr" json:"isVideo"`
	Starred            string      `xml:"starred,attr,omitempty" json:"starred,omitempty"`
	UserRating         int         `xml:"userRating,attr,omitempty" json:"userRating,omitempty"`
	Played             string      `xml:"played,attr,omitempty" json:"played,omitempty"`
	BitDepth           int         `xml:"bitDepth,attr,omitempty" json:"bitDepth,omitempty"`
	SamplingRate       int         `xml:"samplingRate,attr,omitempty" json:"samplingRate,omitempty"`
	ChannelCount       int         `xml:"channelCount,attr,omitempty" json:"channelCount,omitempty"`
	MediaType          string      `xml:"mediaType,attr,omitempty" json:"mediaType,omitempty"`
	DisplayArtist      string      `xml:"displayArtist,attr,omitempty" json:"displayArtist,omitempty"`
	DisplayAlbumArtist string      `xml:"displayAlbumArtist,attr,omitempty" json:"displayAlbumArtist,omitempty"`
	DisplayComposer    string      `xml:"displayComposer,attr,omitempty" json:"displayComposer,omitempty"`
	Artists            []ArtistRef `xml:"artists" json:"artists,omitempty"`
	AlbumArtists       []ArtistRef `xml:"albumArtists" json:"albumArtists,omitempty"`
	Genres             []ItemGenre `xml:"genres" json:"genres,omitempty"`
}

type Genres struct {
	Genre []GenreEntry `xml:"genre" json:"genre"`
}
type GenreEntry struct {
	Value      string `xml:",chardata" json:"value"`
	SongCount  int    `xml:"songCount,attr" json:"songCount"`
	AlbumCount int    `xml:"albumCount,attr" json:"albumCount"`
}

type Artists struct {
	IgnoredArticles string      `xml:"ignoredArticles,attr" json:"ignoredArticles"`
	Index           []ArtistIdx `xml:"index" json:"index"`
}
type ArtistIdx struct {
	Name   string      `xml:"name,attr" json:"name"`
	Artist []ArtistID3 `xml:"artist" json:"artist"`
}

type ArtistID3 struct {
	ID         string     `xml:"id,attr" json:"id"`
	Name       string     `xml:"name,attr" json:"name"`
	CoverArt   string     `xml:"coverArt,attr,omitempty" json:"coverArt,omitempty"`
	AlbumCount int        `xml:"albumCount,attr" json:"albumCount"`
	Starred    string     `xml:"starred,attr,omitempty" json:"starred,omitempty"`
	UserRating int        `xml:"userRating,attr,omitempty" json:"userRating,omitempty"`
	Album      []AlbumID3 `xml:"album" json:"album,omitempty"`
}

type AlbumID3 struct {
	ID            string      `xml:"id,attr" json:"id"`
	Name          string      `xml:"name,attr" json:"name"`
	Version       string      `xml:"version,attr,omitempty" json:"version,omitempty"`
	Artist        string      `xml:"artist,attr,omitempty" json:"artist,omitempty"`
	ArtistID      string      `xml:"artistId,attr,omitempty" json:"artistId,omitempty"`
	CoverArt      string      `xml:"coverArt,attr,omitempty" json:"coverArt,omitempty"`
	SongCount     int         `xml:"songCount,attr" json:"songCount"`
	Duration      int         `xml:"duration,attr" json:"duration"`
	PlayCount     int         `xml:"playCount,attr,omitempty" json:"playCount,omitempty"`
	Created       string      `xml:"created,attr,omitempty" json:"created,omitempty"`
	Starred       string      `xml:"starred,attr,omitempty" json:"starred,omitempty"`
	Year          int         `xml:"year,attr,omitempty" json:"year,omitempty"`
	Genre         string      `xml:"genre,attr,omitempty" json:"genre,omitempty"`
	UserRating    int         `xml:"userRating,attr,omitempty" json:"userRating,omitempty"`
	Played        string      `xml:"played,attr,omitempty" json:"played,omitempty"`
	DisplayArtist string      `xml:"displayArtist,attr,omitempty" json:"displayArtist,omitempty"`
	MediaType     string      `xml:"mediaType,attr,omitempty" json:"mediaType,omitempty"`
	Artists       []ArtistRef `xml:"artists" json:"artists,omitempty"`
	Genres        []ItemGenre `xml:"genres" json:"genres,omitempty"`
	Song          []Child     `xml:"song" json:"song,omitempty"`
}

type ArtistInfo struct {
	Biography      string      `xml:"biography,omitempty" json:"biography,omitempty"`
	MusicBrainzID  string      `xml:"musicBrainzId,omitempty" json:"musicBrainzId,omitempty"`
	LastFmURL      string      `xml:"lastFmUrl,omitempty" json:"lastFmUrl,omitempty"`
	SmallImageURL  string      `xml:"smallImageUrl,omitempty" json:"smallImageUrl,omitempty"`
	MediumImageURL string      `xml:"mediumImageUrl,omitempty" json:"mediumImageUrl,omitempty"`
	LargeImageURL  string      `xml:"largeImageUrl,omitempty" json:"largeImageUrl,omitempty"`
	Similar        []ArtistID3 `xml:"similarArtist" json:"similarArtist,omitempty"`
}
type AlbumInfo struct {
	Notes         string `xml:"notes,omitempty" json:"notes,omitempty"`
	MusicBrainzID string `xml:"musicBrainzId,omitempty" json:"musicBrainzId,omitempty"`
	LastFmURL     string `xml:"lastFmUrl,omitempty" json:"lastFmUrl,omitempty"`
}

type SongList struct {
	Song []Child `xml:"song" json:"song,omitempty"`
}
type AlbumList struct {
	Album []Child `xml:"album" json:"album,omitempty"`
}
type AlbumList2 struct {
	Album []AlbumID3 `xml:"album" json:"album,omitempty"`
}

type NowPlaying struct {
	Entry []NowPlayingEntry `xml:"entry" json:"entry,omitempty"`
}
type NowPlayingEntry struct {
	Child
	Username   string `xml:"username,attr" json:"username"`
	MinutesAgo int    `xml:"minutesAgo,attr" json:"minutesAgo"`
	PlayerID   int    `xml:"playerId,attr" json:"playerId"`
	PlayerName string `xml:"playerName,attr,omitempty" json:"playerName,omitempty"`
}

type Starred struct {
	Artist []IndexArtist `xml:"artist" json:"artist,omitempty"`
	Album  []Child       `xml:"album" json:"album,omitempty"`
	Song   []Child       `xml:"song" json:"song,omitempty"`
}
type Starred2 struct {
	Artist []ArtistID3 `xml:"artist" json:"artist,omitempty"`
	Album  []AlbumID3  `xml:"album" json:"album,omitempty"`
	Song   []Child     `xml:"song" json:"song,omitempty"`
	// beesonic extension (search3 with afterId): songs still to sync after that id.
	SongsLeft *int `xml:"songsLeft,attr,omitempty" json:"songsLeft,omitempty"`
}
type SearchResult struct {
	Offset    int     `xml:"offset,attr" json:"offset"`
	TotalHits int     `xml:"totalHits,attr" json:"totalHits"`
	Match     []Child `xml:"match" json:"match,omitempty"`
}
type SearchResult2 struct {
	Artist []ArtistID3 `xml:"artist" json:"artist,omitempty"`
	Album  []AlbumID3  `xml:"album" json:"album,omitempty"`
	Song   []Child     `xml:"song" json:"song,omitempty"`
	// beesonic extension (search3 with afterId): songs still to sync after that id.
	SongsLeft *int `xml:"songsLeft,attr,omitempty" json:"songsLeft,omitempty"`
}

type Playlists struct {
	Playlist []Playlist `xml:"playlist" json:"playlist,omitempty"`
}
type Playlist struct {
	ID        string `xml:"id,attr" json:"id"`
	Name      string `xml:"name,attr" json:"name"`
	Comment   string `xml:"comment,attr,omitempty" json:"comment,omitempty"`
	Owner     string `xml:"owner,attr,omitempty" json:"owner,omitempty"`
	Public    bool   `xml:"public,attr" json:"public"`
	SongCount int    `xml:"songCount,attr" json:"songCount"`
	Duration  int    `xml:"duration,attr" json:"duration"`
	Created   string `xml:"created,attr" json:"created"`
	Changed   string `xml:"changed,attr" json:"changed"`
	CoverArt  string `xml:"coverArt,attr,omitempty" json:"coverArt,omitempty"`
	// Starred is when the user starred the playlist (a BeeSonic addition: star accepts "pl_" ids).
	Starred string  `xml:"starred,attr,omitempty" json:"starred,omitempty"`
	Entry   []Child `xml:"entry" json:"entry,omitempty"`
}

type Lyrics struct {
	Artist string `xml:"artist,attr,omitempty" json:"artist,omitempty"`
	Title  string `xml:"title,attr,omitempty" json:"title,omitempty"`
	Value  string `xml:",chardata" json:"value"`
}
type LyricsList struct {
	Structured []StructuredLyrics `xml:"structuredLyrics" json:"structuredLyrics,omitempty"`
}
type StructuredLyrics struct {
	DisplayArtist string      `xml:"displayArtist,attr,omitempty" json:"displayArtist,omitempty"`
	DisplayTitle  string      `xml:"displayTitle,attr,omitempty" json:"displayTitle,omitempty"`
	Lang          string      `xml:"lang,attr" json:"lang"`
	Offset        int         `xml:"offset,attr,omitempty" json:"offset,omitempty"`
	Synced        bool        `xml:"synced,attr" json:"synced"`
	Line          []LyricLine `xml:"line" json:"line"`
}
type LyricLine struct {
	Start *int64 `xml:"start,attr,omitempty" json:"start,omitempty"`
	Value string `xml:",chardata" json:"value"`
}

type PlayQueue struct {
	Current      string  `xml:"current,attr,omitempty" json:"current,omitempty"`
	CurrentIndex *int    `xml:"currentIndex,attr,omitempty" json:"currentIndex,omitempty"`
	Position     int64   `xml:"position,attr,omitempty" json:"position,omitempty"`
	Username     string  `xml:"username,attr" json:"username"`
	Changed      string  `xml:"changed,attr" json:"changed"`
	ChangedBy    string  `xml:"changedBy,attr" json:"changedBy"`
	Entry        []Child `xml:"entry" json:"entry,omitempty"`
}

type Bookmarks struct {
	Bookmark []Bookmark `xml:"bookmark" json:"bookmark,omitempty"`
}
type Bookmark struct {
	Position int64  `xml:"position,attr" json:"position"`
	Username string `xml:"username,attr" json:"username"`
	Comment  string `xml:"comment,attr,omitempty" json:"comment,omitempty"`
	Created  string `xml:"created,attr" json:"created"`
	Changed  string `xml:"changed,attr" json:"changed"`
	Entry    Child  `xml:"entry" json:"entry"`
}

type Shares struct {
	Share []Share `xml:"share" json:"share,omitempty"`
}
type Share struct {
	ID          string  `xml:"id,attr" json:"id"`
	URL         string  `xml:"url,attr" json:"url"`
	Description string  `xml:"description,attr,omitempty" json:"description,omitempty"`
	Username    string  `xml:"username,attr" json:"username"`
	Created     string  `xml:"created,attr" json:"created"`
	Expires     string  `xml:"expires,attr,omitempty" json:"expires,omitempty"`
	LastVisited string  `xml:"lastVisited,attr,omitempty" json:"lastVisited,omitempty"`
	VisitCount  int64   `xml:"visitCount,attr" json:"visitCount"`
	Entry       []Child `xml:"entry" json:"entry,omitempty"`
}

type User struct {
	Username          string  `xml:"username,attr" json:"username"`
	Email             string  `xml:"email,attr,omitempty" json:"email,omitempty"`
	FirstName         string  `xml:"firstName,attr,omitempty" json:"firstName,omitempty"`
	LastName          string  `xml:"lastName,attr,omitempty" json:"lastName,omitempty"`
	ScrobblingEnabled bool    `xml:"scrobblingEnabled,attr" json:"scrobblingEnabled"`
	AdminRole         bool    `xml:"adminRole,attr" json:"adminRole"`
	SettingsRole      bool    `xml:"settingsRole,attr" json:"settingsRole"`
	DownloadRole      bool    `xml:"downloadRole,attr" json:"downloadRole"`
	UploadRole        bool    `xml:"uploadRole,attr" json:"uploadRole"`
	PlaylistRole      bool    `xml:"playlistRole,attr" json:"playlistRole"`
	CoverArtRole      bool    `xml:"coverArtRole,attr" json:"coverArtRole"`
	CommentRole       bool    `xml:"commentRole,attr" json:"commentRole"`
	PodcastRole       bool    `xml:"podcastRole,attr" json:"podcastRole"`
	StreamRole        bool    `xml:"streamRole,attr" json:"streamRole"`
	JukeboxRole       bool    `xml:"jukeboxRole,attr" json:"jukeboxRole"`
	ShareRole         bool    `xml:"shareRole,attr" json:"shareRole"`
	VideoConvRole     bool    `xml:"videoConversionRole,attr" json:"videoConversionRole"`
	Folder            []int64 `xml:"folder" json:"folder,omitempty"`
}
type Users struct {
	User []User `xml:"user" json:"user"`
}

type Radios struct {
	Station []Radio `xml:"internetRadioStation" json:"internetRadioStation,omitempty"`
}
type Radio struct {
	ID          string `xml:"id,attr" json:"id"`
	Name        string `xml:"name,attr" json:"name"`
	StreamURL   string `xml:"streamUrl,attr" json:"streamUrl"`
	HomePageURL string `xml:"homePageUrl,attr,omitempty" json:"homePageUrl,omitempty"`
}

type ScanStatus struct {
	Scanning bool   `xml:"scanning,attr" json:"scanning"`
	Count    int64  `xml:"count,attr" json:"count"`
	Folder   int64  `xml:"folderCount,attr,omitempty" json:"folderCount,omitempty"`
	LastScan string `xml:"lastScan,attr,omitempty" json:"lastScan,omitempty"`
}

type ChatMessages struct {
	Message []ChatMessage `xml:"chatMessage" json:"chatMessage,omitempty"`
}
type ChatMessage struct {
	Username string `xml:"username,attr" json:"username"`
	Time     int64  `xml:"time,attr" json:"time"`
	Message  string `xml:"message,attr" json:"message"`
}
