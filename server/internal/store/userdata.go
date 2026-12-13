package store

import (
	"database/sql"
	"errors"
	"strconv"
	"strings"
	"time"
)

// ---- annotations ----

func (s *Store) SetStar(uid int64, kind string, id int64, on bool) error {
	defer s.changed("starred", "home")
	var v any
	if on {
		v = time.Now().Unix()
	}
	_, err := s.DB.Exec(`INSERT INTO annotations(user_id,kind,item_id,starred) VALUES(?,?,?,?)
ON CONFLICT(user_id,kind,item_id) DO UPDATE SET starred=excluded.starred`, uid, kind, id, v)
	return err
}

func (s *Store) SetRating(uid int64, kind string, id int64, r int) error {
	_, err := s.DB.Exec(`INSERT INTO annotations(user_id,kind,item_id,rating) VALUES(?,?,?,?)
ON CONFLICT(user_id,kind,item_id) DO UPDATE SET rating=excluded.rating`, uid, kind, id, r)
	return err
}

// RecordPlay bumps play counts for a song and its album/artist.
func (s *Store) RecordPlay(uid, songID int64, ts int64) error {
	defer s.changed("home")
	var album, artist int64
	if err := s.DB.QueryRow(`SELECT s.album_id,al.artist_id FROM songs s JOIN albums al ON al.id=s.album_id WHERE s.id=?`, songID).Scan(&album, &artist); err != nil {
		return err
	}
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, it := range []struct {
		k string
		i int64
	}{{"song", songID}, {"album", album}, {"artist", artist}} {
		if _, err := tx.Exec(`INSERT INTO annotations(user_id,kind,item_id,play_count,last_played) VALUES(?,?,?,1,?)
ON CONFLICT(user_id,kind,item_id) DO UPDATE SET play_count=play_count+1,last_played=excluded.last_played`, uid, it.k, it.i, ts); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// PlaylistMark is when the user starred a playlist and last played it (unix seconds, 0 = never).
type PlaylistMark struct{ Starred, LastPlayed int64 }

// PlaylistMarks are the user's stars and plays of playlists, by playlist id.
func (s *Store) PlaylistMarks(uid int64) (map[int64]PlaylistMark, error) {
	rows, err := s.DB.Query(`SELECT item_id, COALESCE(starred,0), COALESCE(last_played,0) FROM annotations WHERE user_id=? AND kind='playlist'`, uid)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[int64]PlaylistMark{}
	for rows.Next() {
		var id int64
		var m PlaylistMark
		if err := rows.Scan(&id, &m.Starred, &m.LastPlayed); err != nil {
			return nil, err
		}
		out[id] = m
	}
	return out, rows.Err()
}

// PlaylistPlayed notes that the user started playing a playlist.
func (s *Store) PlaylistPlayed(uid, id int64) error {
	defer s.changed("home")
	_, err := s.DB.Exec(`INSERT INTO annotations(user_id,kind,item_id,play_count,last_played) VALUES(?,'playlist',?,1,?)
ON CONFLICT(user_id,kind,item_id) DO UPDATE SET play_count=play_count+1,last_played=excluded.last_played`, uid, id, time.Now().Unix())
	return err
}

func (s *Store) StarredSongs(uid int64) ([]*Song, error) {
	return s.songs(uid, `WHERE a.starred IS NOT NULL ORDER BY a.starred DESC`)
}
func (s *Store) StarredAlbums(uid int64) ([]*Album, error) {
	return s.albums(uid, `WHERE a.starred IS NOT NULL ORDER BY a.starred DESC`)
}

// ---- playlists ----

type Playlist struct {
	ID, OwnerID      int64
	Owner            string
	Name, Comment    string
	Public           bool
	Created, Changed int64
	SongCount        int
	Duration         int
}

const plSel = `SELECT p.id,p.owner_id,u.name,p.name,p.comment,p.public,p.created,p.changed,
(SELECT COUNT(*) FROM playlist_songs ps WHERE ps.playlist_id=p.id),
(SELECT COALESCE(SUM(s.duration),0) FROM playlist_songs ps JOIN songs s ON s.id=ps.song_id WHERE ps.playlist_id=p.id)
FROM playlists p JOIN users u ON u.id=p.owner_id `

func (s *Store) playlists(tail string, args ...any) ([]*Playlist, error) {
	rows, err := s.DB.Query(plSel+tail, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*Playlist
	for rows.Next() {
		p := &Playlist{}
		var pub int
		if err := rows.Scan(&p.ID, &p.OwnerID, &p.Owner, &p.Name, &p.Comment, &pub, &p.Created, &p.Changed, &p.SongCount, &p.Duration); err != nil {
			return nil, err
		}
		p.Public = pub == 1
		out = append(out, p)
	}
	return out, rows.Err()
}

// Playlists lists those owned by uid or public.
func (s *Store) Playlists(uid int64) ([]*Playlist, error) {
	return s.playlists(`WHERE p.owner_id=? OR p.public=1 ORDER BY p.name COLLATE NOCASE`, uid)
}

func (s *Store) Playlist(uid, id int64) (*Playlist, error) {
	r, err := s.playlists(`WHERE p.id=? AND (p.owner_id=? OR p.public=1)`, id, uid)
	if err != nil {
		return nil, err
	}
	if len(r) == 0 {
		return nil, ErrNotFound
	}
	return r[0], nil
}

func (s *Store) PlaylistSongs(uid, id int64) ([]*Song, error) {
	return s.songs(uid, `JOIN playlist_songs ps ON ps.song_id=s.id WHERE ps.playlist_id=? ORDER BY ps.pos`, id)
}

func (s *Store) CreatePlaylist(uid int64, name string, songs []int64) (int64, error) {
	defer s.changed("playlists", "home")
	now := time.Now().Unix()
	tx, err := s.DB.Begin()
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	res, err := tx.Exec(`INSERT INTO playlists(name,owner_id,created,changed) VALUES(?,?,?,?)`, name, uid, now, now)
	if err != nil {
		return 0, err
	}
	id, _ := res.LastInsertId()
	if err := appendSongs(tx, id, songs); err != nil {
		return 0, err
	}
	return id, tx.Commit()
}

func appendSongs(tx *sql.Tx, pl int64, songs []int64) error {
	var pos int
	_ = tx.QueryRow(`SELECT COALESCE(MAX(pos)+1,0) FROM playlist_songs WHERE playlist_id=?`, pl).Scan(&pos)
	for _, sid := range songs {
		if _, err := tx.Exec(`INSERT INTO playlist_songs(playlist_id,pos,song_id) VALUES(?,?,?)`, pl, pos, sid); err != nil {
			return err
		}
		pos++
	}
	return nil
}

// ReplacePlaylistSongs rewrites a playlist's songs (createPlaylist with playlistId).
func (s *Store) ReplacePlaylistSongs(id int64, songs []int64) error {
	defer s.changed("playlists", "home")
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.Exec(`DELETE FROM playlist_songs WHERE playlist_id=?`, id); err != nil {
		return err
	}
	if err := appendSongs(tx, id, songs); err != nil {
		return err
	}
	_, _ = tx.Exec(`UPDATE playlists SET changed=? WHERE id=?`, time.Now().Unix(), id)
	return tx.Commit()
}

type PlaylistEdit struct {
	Name, Comment *string
	Public        *bool
	Add           []int64
	RemoveIdx     []int
}

func (s *Store) UpdatePlaylist(id int64, e PlaylistEdit) error {
	defer s.changed("playlists", "home")
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if e.Name != nil {
		if _, err := tx.Exec(`UPDATE playlists SET name=? WHERE id=?`, *e.Name, id); err != nil {
			return err
		}
	}
	if e.Comment != nil {
		if _, err := tx.Exec(`UPDATE playlists SET comment=? WHERE id=?`, *e.Comment, id); err != nil {
			return err
		}
	}
	if e.Public != nil {
		p := 0
		if *e.Public {
			p = 1
		}
		if _, err := tx.Exec(`UPDATE playlists SET public=? WHERE id=?`, p, id); err != nil {
			return err
		}
	}
	if len(e.RemoveIdx) > 0 {
		rows, err := tx.Query(`SELECT song_id FROM playlist_songs WHERE playlist_id=? ORDER BY pos`, id)
		if err != nil {
			return err
		}
		var ids []int64
		for rows.Next() {
			var v int64
			_ = rows.Scan(&v)
			ids = append(ids, v)
		}
		rows.Close()
		rm := map[int]bool{}
		for _, i := range e.RemoveIdx {
			rm[i] = true
		}
		var keep []int64
		for i, v := range ids {
			if !rm[i] {
				keep = append(keep, v)
			}
		}
		if _, err := tx.Exec(`DELETE FROM playlist_songs WHERE playlist_id=?`, id); err != nil {
			return err
		}
		if err := appendSongs(tx, id, keep); err != nil {
			return err
		}
	}
	if err := appendSongs(tx, id, e.Add); err != nil {
		return err
	}
	if _, err := tx.Exec(`UPDATE playlists SET changed=? WHERE id=?`, time.Now().Unix(), id); err != nil {
		return err
	}
	return tx.Commit()
}

func (s *Store) DeletePlaylist(id int64) error {
	defer s.changed("playlists", "home")
	_, err := s.DB.Exec(`DELETE FROM playlists WHERE id=?`, id)
	return err
}

func (s *Store) PlaylistOwner(id int64) (int64, error) {
	var o int64
	err := s.DB.QueryRow(`SELECT owner_id FROM playlists WHERE id=?`, id).Scan(&o)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, ErrNotFound
	}
	return o, err
}

// ---- play queue ----

type PlayQueue struct {
	IDs       []int64
	Current   int
	Position  int64 // ms
	Changed   int64 // unix ms
	ChangedBy string
	Extra     string // JSON blob (shuffle/repeat/volume)
}

func (s *Store) LoadQueue(uid int64) (*PlayQueue, error) {
	q := &PlayQueue{}
	var ids string
	err := s.DB.QueryRow(`SELECT ids,cur,position,changed,changed_by,extra FROM play_queue WHERE user_id=?`, uid).
		Scan(&ids, &q.Current, &q.Position, &q.Changed, &q.ChangedBy, &q.Extra)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, ErrNotFound
	}
	if err != nil {
		return nil, err
	}
	for _, p := range strings.Split(ids, ",") {
		if v, err := strconv.ParseInt(p, 10, 64); err == nil {
			q.IDs = append(q.IDs, v)
		}
	}
	return q, nil
}

func (s *Store) SaveQueue(uid int64, q *PlayQueue) error {
	var b strings.Builder
	for i, id := range q.IDs {
		if i > 0 {
			b.WriteByte(',')
		}
		b.WriteString(strconv.FormatInt(id, 10))
	}
	if q.Extra == "" {
		q.Extra = "{}"
	}
	_, err := s.DB.Exec(`INSERT INTO play_queue(user_id,ids,cur,position,changed,changed_by,extra) VALUES(?,?,?,?,?,?,?)
ON CONFLICT(user_id) DO UPDATE SET ids=excluded.ids,cur=excluded.cur,position=excluded.position,
changed=excluded.changed,changed_by=excluded.changed_by,extra=excluded.extra`,
		uid, b.String(), q.Current, q.Position, q.Changed, q.ChangedBy, q.Extra)
	return err
}

// ---- bookmarks ----

type Bookmark struct {
	SongID           int64
	Position         int64
	Comment          string
	Created, Changed int64
}

func (s *Store) Bookmarks(uid int64) ([]Bookmark, error) {
	rows, err := s.DB.Query(`SELECT song_id,position,comment,created,changed FROM bookmarks WHERE user_id=? ORDER BY changed DESC`, uid)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Bookmark
	for rows.Next() {
		var b Bookmark
		if err := rows.Scan(&b.SongID, &b.Position, &b.Comment, &b.Created, &b.Changed); err != nil {
			return nil, err
		}
		out = append(out, b)
	}
	return out, rows.Err()
}

func (s *Store) SaveBookmark(uid, song, pos int64, comment string) error {
	now := time.Now().Unix()
	_, err := s.DB.Exec(`INSERT INTO bookmarks(user_id,song_id,position,comment,created,changed) VALUES(?,?,?,?,?,?)
ON CONFLICT(user_id,song_id) DO UPDATE SET position=excluded.position,comment=excluded.comment,changed=excluded.changed`,
		uid, song, pos, comment, now, now)
	return err
}

func (s *Store) DeleteBookmark(uid, song int64) error {
	_, err := s.DB.Exec(`DELETE FROM bookmarks WHERE user_id=? AND song_id=?`, uid, song)
	return err
}

// ---- shares ----

type Share struct {
	ID, Username, Description           string
	UserID                              int64
	Created, Expires, Visits, LastVisit int64
	IDs                                 []int64
}

func (s *Store) scanShares(q string, args ...any) ([]*Share, error) {
	rows, err := s.DB.Query(`SELECT sh.id,sh.user_id,u.name,sh.description,sh.created,sh.expires,sh.visits,sh.last_visit,sh.ids
FROM shares sh JOIN users u ON u.id=sh.user_id `+q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*Share
	for rows.Next() {
		x := &Share{}
		var ids string
		if err := rows.Scan(&x.ID, &x.UserID, &x.Username, &x.Description, &x.Created, &x.Expires, &x.Visits, &x.LastVisit, &ids); err != nil {
			return nil, err
		}
		for _, p := range strings.Split(ids, ",") {
			if v, err := strconv.ParseInt(p, 10, 64); err == nil {
				x.IDs = append(x.IDs, v)
			}
		}
		out = append(out, x)
	}
	return out, rows.Err()
}

func (s *Store) Shares(uid int64, all bool) ([]*Share, error) {
	if all {
		return s.scanShares(`ORDER BY sh.created DESC`)
	}
	return s.scanShares(`WHERE sh.user_id=? ORDER BY sh.created DESC`, uid)
}

func (s *Store) Share(id string) (*Share, error) {
	r, err := s.scanShares(`WHERE sh.id=?`, id)
	if err != nil {
		return nil, err
	}
	if len(r) == 0 {
		return nil, ErrNotFound
	}
	return r[0], nil
}

func (s *Store) CreateShare(uid int64, desc string, expires int64, ids []int64) (string, error) {
	id := RandHex(6)
	parts := make([]string, len(ids))
	for i, v := range ids {
		parts[i] = strconv.FormatInt(v, 10)
	}
	_, err := s.DB.Exec(`INSERT INTO shares(id,user_id,description,created,expires,ids) VALUES(?,?,?,?,?,?)`,
		id, uid, desc, time.Now().Unix(), expires, strings.Join(parts, ","))
	return id, err
}

func (s *Store) UpdateShare(id, desc string, expires int64) error {
	_, err := s.DB.Exec(`UPDATE shares SET description=?,expires=? WHERE id=?`, desc, expires, id)
	return err
}
func (s *Store) DeleteShare(id string) error {
	_, err := s.DB.Exec(`DELETE FROM shares WHERE id=?`, id)
	return err
}
func (s *Store) VisitShare(id string) {
	_, _ = s.DB.Exec(`UPDATE shares SET visits=visits+1,last_visit=? WHERE id=?`, time.Now().Unix(), id)
}

// ---- radios ----

type Radio struct {
	ID                         int64
	Name, URL, HomePage, Cover string
}

const radioCols = `id,name,stream_url,home_url,cover`

func scanRadio(sc interface{ Scan(...any) error }) (Radio, error) {
	var r Radio
	err := sc.Scan(&r.ID, &r.Name, &r.URL, &r.HomePage, &r.Cover)
	return r, err
}

func (s *Store) Radios() ([]Radio, error) {
	rows, err := s.DB.Query(`SELECT ` + radioCols + ` FROM radios ORDER BY name COLLATE NOCASE`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Radio
	for rows.Next() {
		r, err := scanRadio(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, r)
	}
	return out, rows.Err()
}

func (s *Store) Radio(id int64) (Radio, error) {
	return scanRadio(s.DB.QueryRow(`SELECT `+radioCols+` FROM radios WHERE id=?`, id))
}

// SaveRadio inserts (id 0) or updates a station and returns its id.
func (s *Store) SaveRadio(id int64, name, url, home, cover string) (int64, error) {
	defer s.changed("home", "radios")
	if id == 0 {
		res, err := s.DB.Exec(`INSERT INTO radios(name,stream_url,home_url,cover) VALUES(?,?,?,?)`, name, url, home, cover)
		if err != nil {
			return 0, err
		}
		return res.LastInsertId()
	}
	_, err := s.DB.Exec(`UPDATE radios SET name=?,stream_url=?,home_url=?,cover=? WHERE id=?`, name, url, home, cover, id)
	return id, err
}

func (s *Store) SetRadioCover(id int64, cover string) error {
	defer s.changed("home", "radios")
	_, err := s.DB.Exec(`UPDATE radios SET cover=? WHERE id=?`, cover, id)
	return err
}

func (s *Store) DeleteRadio(id int64) error {
	defer s.changed("home", "radios")
	_, err := s.DB.Exec(`DELETE FROM radios WHERE id=?`, id)
	return err
}

// RadioLive remembers which station a live-stream placeholder file plays (survives restarts).
type RadioLive struct{ File, Station, Name, Cover, URL string }

func (s *Store) SetRadioLive(l RadioLive) error {
	_, err := s.DB.Exec(`INSERT INTO radio_live(file,station,name,cover,url) VALUES(?,?,?,?,?)
ON CONFLICT(file) DO UPDATE SET station=excluded.station,name=excluded.name,cover=excluded.cover,url=excluded.url`, l.File, l.Station, l.Name, l.Cover, l.URL)
	return err
}

func (s *Store) GetRadioLive(file string) (RadioLive, bool) {
	l := RadioLive{File: file}
	err := s.DB.QueryRow(`SELECT station,name,cover,url FROM radio_live WHERE file=?`, file).Scan(&l.Station, &l.Name, &l.Cover, &l.URL)
	return l, err == nil
}

// ---- chat ----

type ChatMsg struct {
	User string
	TS   int64
	Msg  string
}

func (s *Store) Chat(since int64) ([]ChatMsg, error) {
	rows, err := s.DB.Query(`SELECT user,ts,msg FROM (SELECT user,ts,msg FROM chat WHERE ts>? ORDER BY ts DESC LIMIT 100) ORDER BY ts`, since)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []ChatMsg
	for rows.Next() {
		var c ChatMsg
		if err := rows.Scan(&c.User, &c.TS, &c.Msg); err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

func (s *Store) AddChat(user, msg string) error {
	_, err := s.DB.Exec(`INSERT INTO chat(user,ts,msg) VALUES(?,?,?)`, user, time.Now().UnixMilli(), msg)
	_, _ = s.DB.Exec(`DELETE FROM chat WHERE id NOT IN (SELECT id FROM chat ORDER BY id DESC LIMIT 200)`)
	return err
}
