package store

import (
	"database/sql"
	"strings"
	"time"
)

// YouTube support: a cache table for the Home cards, plus helpers used by the download manager.

func migrateYT(db *sql.DB) {
	_, _ = db.Exec(`CREATE TABLE IF NOT EXISTS yt_cards(
  id TEXT PRIMARY KEY, section TEXT NOT NULL, title TEXT NOT NULL, subtitle TEXT NOT NULL DEFAULT '',
  yt_id TEXT NOT NULL, cover TEXT NOT NULL DEFAULT '', tracks TEXT NOT NULL DEFAULT '', fetched INTEGER NOT NULL DEFAULT 0,
  pos INTEGER NOT NULL DEFAULT 0)`)
	_, _ = db.Exec(`CREATE INDEX IF NOT EXISTS yt_cards_section ON yt_cards(section,pos)`)
	// The YouTube video id of a song, taken from its file name ("<title>_<id>.mp3", or the ".yt_<id>.mp3"
	// placeholder). SQLite computes it from the path and keeps the index current on every insert/update, so
	// "is this video downloaded?" is one indexed lookup instead of a pattern search over every path.
	_, _ = db.Exec(ytColumn) // fails harmlessly once the column exists
	_, _ = db.Exec(ytIndex)
	// Which .m3u beesonic wrote for which YouTube playlist ("Add to library"). The playlist itself is the one the
	// scanner imports from that file (playlists.source = m3u).
	_, _ = db.Exec(`CREATE TABLE IF NOT EXISTS yt_playlists(yt_id TEXT PRIMARY KEY, m3u TEXT NOT NULL, added INTEGER NOT NULL)`)
	migrateDL(db)
}

// YTPlaylistM3U is the .m3u beesonic wrote for a YouTube playlist, or "".
func (s *Store) YTPlaylistM3U(ytID string) string {
	var p string
	_ = s.DB.QueryRow(`SELECT m3u FROM yt_playlists WHERE yt_id=?`, ytID).Scan(&p)
	return p
}

// SetYTPlaylist records the .m3u written for a YouTube playlist.
func (s *Store) SetYTPlaylist(ytID, m3u string) error {
	_, err := s.DB.Exec(`INSERT INTO yt_playlists(yt_id,m3u,added) VALUES(?,?,?)
  ON CONFLICT(yt_id) DO UPDATE SET m3u=excluded.m3u WHERE m3u IS NOT excluded.m3u`, ytID, m3u, time.Now().Unix())
	return err
}

// YTPlaylistInLibrary reports whether beesonic added this YouTube playlist and the library holds the playlist
// imported from the file it wrote.
func (s *Store) YTPlaylistInLibrary(ytID string) bool {
	var one int
	return s.DB.QueryRow(`SELECT 1 FROM yt_playlists y JOIN playlists p ON p.source = y.m3u WHERE y.yt_id=?`, ytID).Scan(&one) == nil
}

// M3UClaimed reports whether a .m3u path is recorded for some YouTube playlist other than ytID.
func (s *Store) M3UClaimed(m3u, ytID string) bool {
	var one int
	return s.DB.QueryRow(`SELECT 1 FROM yt_playlists WHERE m3u=? AND yt_id<>?`, m3u, ytID).Scan(&one) == nil
}

const ytColumn = `ALTER TABLE songs ADD COLUMN yt_id TEXT GENERATED ALWAYS AS (
  CASE WHEN length(path) >= 17 AND substr(path, -4) = '.mp3' AND substr(path, -16, 1) = '_'
        AND substr(path, -15, 11) NOT GLOB '*[^A-Za-z0-9_-]*'
       THEN substr(path, -15, 11) END) VIRTUAL`

const ytIndex = `CREATE INDEX IF NOT EXISTS songs_yt ON songs(yt_id) WHERE yt_id IS NOT NULL`

// YTSong is what the library holds for one YouTube video: the downloaded file's song and/or the placeholder
// (".yt_<id>.mp3", a song whose audio is still to be fetched). Zero means none.
type YTSong struct{ Real, Placeholder int64 }

// Any returns the downloaded song, else the placeholder, else 0.
func (y YTSong) Any() int64 {
	if y.Real != 0 {
		return y.Real
	}
	return y.Placeholder
}

// SongsByYTIDs looks up many videos at once (one indexed query per 500 ids).
func (s *Store) SongsByYTIDs(ids []string) (map[string]YTSong, error) {
	out := make(map[string]YTSong, len(ids))
	for lo := 0; lo < len(ids); lo += 500 {
		chunk := ids[lo:min(lo+500, len(ids))]
		args := make([]any, len(chunk))
		for i, id := range chunk {
			args[i] = id
		}
		rows, err := s.DB.Query(`SELECT yt_id, id, path FROM songs WHERE yt_id IN (?`+strings.Repeat(",?", len(chunk)-1)+`) ORDER BY id`, args...)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			var yid, path string
			var id int64
			if err := rows.Scan(&yid, &id, &path); err != nil {
				rows.Close()
				return nil, err
			}
			y := out[yid]
			if strings.HasPrefix(path[strings.LastIndexByte(path, '/')+1:], ".yt_") {
				if y.Placeholder == 0 {
					y.Placeholder = id
				}
			} else if y.Real == 0 {
				y.Real = id
			}
			out[yid] = y
		}
		err = rows.Err()
		rows.Close()
		if err != nil {
			return nil, err
		}
	}
	return out, nil
}

// SongByYTID looks up one video.
func (s *Store) SongByYTID(id string) YTSong {
	m, _ := s.SongsByYTIDs([]string{id})
	return m[id]
}

// YTCard is one cached YouTube playlist card shown on Home.
type YTCard struct {
	ID, Section, Title, Subtitle, YTID, Cover, Tracks string
	Fetched                                           int64
	Pos                                               int
}

func (s *Store) YTCards() ([]*YTCard, error) {
	rows, err := s.DB.Query(`SELECT id,section,title,subtitle,yt_id,cover,'',fetched,pos FROM yt_cards ORDER BY section,pos`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*YTCard
	for rows.Next() {
		c := &YTCard{}
		if err := rows.Scan(&c.ID, &c.Section, &c.Title, &c.Subtitle, &c.YTID, &c.Cover, &c.Tracks, &c.Fetched, &c.Pos); err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

func (s *Store) YTCard(id string) (*YTCard, error) {
	c := &YTCard{}
	err := s.DB.QueryRow(`SELECT id,section,title,subtitle,yt_id,cover,tracks,fetched,pos FROM yt_cards WHERE id=?`, id).
		Scan(&c.ID, &c.Section, &c.Title, &c.Subtitle, &c.YTID, &c.Cover, &c.Tracks, &c.Fetched, &c.Pos)
	if err == sql.ErrNoRows {
		return nil, ErrNotFound
	}
	return c, err
}

// ReplaceYTSection swaps the cards of a section for fresh ones (cached tracks of cards that stay are kept).
func (s *Store) ReplaceYTSection(section string, cards []*YTCard) error {
	defer s.changed("home")
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	old := map[string]string{}
	rows, _ := tx.Query(`SELECT id,tracks FROM yt_cards WHERE section=?`, section)
	if rows != nil {
		for rows.Next() {
			var id, tr string
			_ = rows.Scan(&id, &tr)
			old[id] = tr
		}
		rows.Close()
	}
	if _, err := tx.Exec(`DELETE FROM yt_cards WHERE section=?`, section); err != nil {
		return err
	}
	now := time.Now().Unix()
	for i, c := range cards {
		if _, err := tx.Exec(`INSERT OR REPLACE INTO yt_cards(id,section,title,subtitle,yt_id,cover,tracks,fetched,pos) VALUES(?,?,?,?,?,?,?,?,?)`,
			c.ID, section, c.Title, c.Subtitle, c.YTID, c.Cover, old[c.ID], now, i); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func (s *Store) SetYTCard(id, title, cover, tracks string) error {
	defer s.changed("home")
	_, err := s.DB.Exec(`UPDATE yt_cards SET title=CASE WHEN ?<>'' THEN ? ELSE title END, cover=CASE WHEN ?<>'' THEN ? ELSE cover END,
tracks=?, fetched=? WHERE id=?`, title, title, cover, cover, tracks, time.Now().Unix(), id)
	return err
}

// ClearYTSectionTracks forgets the songs cached for a section's cards, so that they are read again.
func (s *Store) ClearYTSectionTracks(section string) error {
	_, err := s.DB.Exec(`UPDATE yt_cards SET tracks='' WHERE section=?`, section)
	return err
}

func (s *Store) YTCardsAge(section string) (n int, oldest int64) {
	_ = s.DB.QueryRow(`SELECT COUNT(*),COALESCE(MIN(fetched),0) FROM yt_cards WHERE section=?`, section).Scan(&n, &oldest)
	return
}

// SetSongPath re-points a song row to its final file (used when a placeholder finishes downloading).
func (s *Store) SetSongPath(id int64, path string) error {
	_, err := s.DB.Exec(`UPDATE songs SET path=? WHERE id=?`, path, id)
	return err
}

// DeleteSong removes a song row (a placeholder whose download failed).
func (s *Store) DeleteSong(id int64) error {
	result, err := s.DB.Exec(`DELETE FROM songs WHERE id=?`, id)
	s.PruneEmpty()
	if err == nil {
		if n, _ := result.RowsAffected(); n > 0 {
			s.catalogChanged()
		}
	}
	return err
}

// DeleteSongsByPathPrefix removes stale placeholders.
func (s *Store) DeleteSongsByPathPrefix(prefix string, olderThan int64, keepQueued bool) (int64, error) {
	esc := likeEscape(prefix)
	queued := ""
	if keepQueued { // a long queue must not lose the songs it has not reached yet
		queued = ` AND NOT EXISTS (SELECT 1 FROM play_queue q WHERE ','||q.ids||',' LIKE '%,'||songs.id||',%')`
	}
	// placeholders of songs still waiting in the download queue stay
	r, err := s.DB.Exec(`DELETE FROM songs WHERE path LIKE ? ESCAPE '\' AND created<?
  AND id NOT IN (SELECT song_id FROM dl_tracks WHERE state IN ('pending','running') AND song_id<>0)`+queued, esc+"%", olderThan)
	if err != nil {
		return 0, err
	}
	n, _ := r.RowsAffected()
	s.PruneEmpty()
	if n > 0 {
		s.catalogChanged()
	}
	return n, nil
}

// PruneEmpty drops albums and artists left without songs by deleted placeholders.
func (s *Store) PruneEmpty() {
	_, _ = s.DB.Exec(`DELETE FROM albums WHERE id NOT IN (SELECT DISTINCT album_id FROM songs)`)
	_, _ = s.DB.Exec(`DELETE FROM artists WHERE id NOT IN (SELECT DISTINCT artist_id FROM songs) AND id NOT IN (SELECT DISTINCT artist_id FROM albums)`)
	_ = s.RefreshAggregates()
}

func likeEscape(s string) string {
	out := make([]byte, 0, len(s))
	for i := 0; i < len(s); i++ {
		if s[i] == '\\' || s[i] == '%' || s[i] == '_' {
			out = append(out, '\\')
		}
		out = append(out, s[i])
	}
	return string(out)
}

// RefreshAggregates recomputes album/artist totals after songs were added outside a full scan.
func (s *Store) RefreshAggregates() error {
	changed := false
	defer func() {
		if changed {
			s.catalogChanged()
		}
	}()
	for _, q := range aggregateUpdates {
		result, err := s.DB.Exec(q)
		if err != nil {
			return err
		}
		n, _ := result.RowsAffected()
		changed = changed || n > 0
	}
	return nil
}

// aggregateUpdates recompute album and artist totals, writing only the rows whose values actually changed.
// (Unconditional UPDATEs rewrote all ~16k albums and every artist on each added song, every 30 minutes and at
// every start, which hammered the SD card.)
var aggregateUpdates = func() []string {
	al := map[string]string{
		"song_count": `(SELECT COUNT(*) FROM songs WHERE album_id=albums.id)`,
		"duration":   `(SELECT COALESCE(SUM(duration),0) FROM songs WHERE album_id=albums.id)`,
		"year":       `(SELECT COALESCE(MIN(NULLIF(year,0)),0) FROM songs WHERE album_id=albums.id)`,
		"genre":      `COALESCE((SELECT genre FROM songs WHERE album_id=albums.id AND genre<>'' GROUP BY genre ORDER BY COUNT(*) DESC LIMIT 1),'')`,
		"cover_song": `COALESCE((SELECT id FROM songs WHERE album_id=albums.id AND has_art=1 ORDER BY disc,track LIMIT 1),0)`,
	}
	order := []string{"song_count", "duration", "year", "genre", "cover_song"}
	var set, where []string
	for _, c := range order {
		set = append(set, c+"="+al[c])
		where = append(where, c+" IS NOT "+al[c])
	}
	ar := `(SELECT COUNT(*) FROM albums WHERE artist_id=artists.id)`
	return []string{
		"UPDATE albums SET " + strings.Join(set, ", ") + " WHERE " + strings.Join(where, " OR "),
		"UPDATE artists SET album_count=" + ar + " WHERE album_count IS NOT " + ar,
	}
}()

// ArtistSpelling returns the stored spelling of an artist (case-insensitive match) or "".
func (s *Store) ArtistSpelling(name string) string {
	var n string
	_ = s.DB.QueryRow(`SELECT name FROM artists WHERE name=? COLLATE NOCASE`, name).Scan(&n)
	return n
}

// SongPathByID returns a song's file path or "".
func (s *Store) SongPathByID(id int64) string {
	p, _ := s.SongPath(id)
	return p
}
