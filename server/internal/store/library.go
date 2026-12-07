package store

import (
	"database/sql"
	"errors"
	"strconv"
	"strings"
)

type Song struct {
	ID, MF, FolderID, AlbumID, ArtistID int64
	Title                               string
	Track, Disc, Year                   int
	Genre                               string
	Duration, Bitrate                   int
	Size                                int64
	Suffix, Mime                        string
	SampleRate, Channels, BitDepth      int
	Created                             int64
	HasArt                              bool
	Comment, Composer                   string
	Path                                string
	Album, Artist                       string
	AlbumArtistID                       int64
	AlbumArtist                         string
	Starred, LastPlayed                 int64
	Rating, PlayCount                   int
}

type Album struct {
	ID, ArtistID        int64
	Artist              string
	MF                  int64
	Name                string
	Year                int
	Genre               string
	SongCount, Duration int
	Created, CoverSong  int64
	CoverPath           string
	Starred, LastPlayed int64
	Rating, PlayCount   int
}

type Artist struct {
	ID         int64
	Name       string
	AlbumCount int
	Starred    int64
	Rating     int
}

type Folder struct {
	ID, MF, ParentID int64
	Path, Name       string
}

type Genre struct {
	Name                  string
	SongCount, AlbumCount int
}

const songSel = `SELECT s.id,s.mf,s.folder_id,s.album_id,s.artist_id,s.title,s.track,s.disc,s.year,s.genre,s.duration,
s.bitrate,s.size,s.suffix,s.mime,s.sample_rate,s.channels,s.bit_depth,s.created,s.has_art,s.comment,s.composer,s.path,
al.name,ar.name,aa.id,aa.name,COALESCE(a.starred,0),COALESCE(a.rating,0),COALESCE(a.play_count,0),COALESCE(a.last_played,0)
FROM songs s JOIN albums al ON al.id=s.album_id JOIN artists ar ON ar.id=s.artist_id JOIN artists aa ON aa.id=al.artist_id
LEFT JOIN annotations a ON a.user_id=? AND a.kind='song' AND a.item_id=s.id `

const albumSel = `SELECT al.id,al.artist_id,ar.name,al.mf,al.name,al.year,al.genre,al.song_count,al.duration,al.created,
al.cover_song,al.cover_path,COALESCE(a.starred,0),COALESCE(a.rating,0),COALESCE(a.play_count,0),COALESCE(a.last_played,0)
FROM albums al JOIN artists ar ON ar.id=al.artist_id
LEFT JOIN annotations a ON a.user_id=? AND a.kind='album' AND a.item_id=al.id `

const artistSel = `SELECT ar.id,ar.name,ar.album_count,COALESCE(a.starred,0),COALESCE(a.rating,0)
FROM artists ar LEFT JOIN annotations a ON a.user_id=? AND a.kind='artist' AND a.item_id=ar.id `

func (s *Store) songs(uid int64, tail string, args ...any) ([]*Song, error) {
	rows, err := s.DB.Query(songSel+tail, append([]any{uid}, args...)...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*Song
	for rows.Next() {
		x := &Song{}
		var art int
		if err := rows.Scan(&x.ID, &x.MF, &x.FolderID, &x.AlbumID, &x.ArtistID, &x.Title, &x.Track, &x.Disc, &x.Year,
			&x.Genre, &x.Duration, &x.Bitrate, &x.Size, &x.Suffix, &x.Mime, &x.SampleRate, &x.Channels, &x.BitDepth,
			&x.Created, &art, &x.Comment, &x.Composer, &x.Path, &x.Album, &x.Artist, &x.AlbumArtistID, &x.AlbumArtist,
			&x.Starred, &x.Rating, &x.PlayCount, &x.LastPlayed); err != nil {
			return nil, err
		}
		x.HasArt = art == 1
		out = append(out, x)
	}
	return out, rows.Err()
}

func (s *Store) albums(uid int64, tail string, args ...any) ([]*Album, error) {
	rows, err := s.DB.Query(albumSel+tail, append([]any{uid}, args...)...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*Album
	for rows.Next() {
		x := &Album{}
		if err := rows.Scan(&x.ID, &x.ArtistID, &x.Artist, &x.MF, &x.Name, &x.Year, &x.Genre, &x.SongCount, &x.Duration,
			&x.Created, &x.CoverSong, &x.CoverPath, &x.Starred, &x.Rating, &x.PlayCount, &x.LastPlayed); err != nil {
			return nil, err
		}
		out = append(out, x)
	}
	return out, rows.Err()
}

func (s *Store) artists(uid int64, tail string, args ...any) ([]*Artist, error) {
	rows, err := s.DB.Query(artistSel+tail, append([]any{uid}, args...)...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*Artist
	for rows.Next() {
		x := &Artist{}
		if err := rows.Scan(&x.ID, &x.Name, &x.AlbumCount, &x.Starred, &x.Rating); err != nil {
			return nil, err
		}
		out = append(out, x)
	}
	return out, rows.Err()
}

// ---- songs ----

func (s *Store) Song(uid, id int64) (*Song, error) {
	r, err := s.songs(uid, `WHERE s.id=?`, id)
	if err != nil {
		return nil, err
	}
	if len(r) == 0 {
		return nil, ErrNotFound
	}
	return r[0], nil
}

func (s *Store) SongPath(id int64) (path string, err error) {
	err = s.DB.QueryRow(`SELECT path FROM songs WHERE id=?`, id).Scan(&path)
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNotFound
	}
	return
}

// SongsByIDs returns songs in the order of ids (missing ids are skipped).
func (s *Store) SongsByIDs(uid int64, ids []int64) ([]*Song, error) {
	if len(ids) == 0 {
		return nil, nil
	}
	var out []*Song
	for start := 0; start < len(ids); start += 400 {
		end := min(start+400, len(ids))
		chunk := ids[start:end]
		ph := strings.TrimSuffix(strings.Repeat("?,", len(chunk)), ",")
		args := make([]any, len(chunk))
		for i, v := range chunk {
			args[i] = v
		}
		got, err := s.songs(uid, `WHERE s.id IN (`+ph+`)`, args...)
		if err != nil {
			return nil, err
		}
		m := make(map[int64]*Song, len(got))
		for _, g := range got {
			m[g.ID] = g
		}
		for _, id := range chunk {
			if g, ok := m[id]; ok {
				out = append(out, g)
			}
		}
	}
	return out, nil
}

const songOrder = ` ORDER BY s.disc,s.track,s.title COLLATE NOCASE`

func (s *Store) SongsByAlbum(uid, album int64) ([]*Song, error) {
	return s.songs(uid, `WHERE s.album_id=?`+songOrder, album)
}
func (s *Store) SongsByFolder(uid, folder int64) ([]*Song, error) {
	return s.songs(uid, `WHERE s.folder_id=?`+songOrder, folder)
}
func (s *Store) SongsByArtist(uid, artist int64, limit int) ([]*Song, error) {
	return s.songs(uid, `WHERE s.artist_id=? OR aa.id=? ORDER BY COALESCE(a.play_count,0) DESC, s.title COLLATE NOCASE LIMIT ?`, artist, artist, limit)
}

type SongFilter struct {
	Genre            string
	FromYear, ToYear int
	MF               int64
	Query            string
	Starred          bool
	AfterID          int64  // beesonic extension: only songs added after this id (offline sync)
	Sort             string // "title" | "recent" | "played"
	Downloaded       bool   // leave out placeholders: YouTube songs not fetched and radio stations
}

func (f SongFilter) where() (string, []any) {
	var w []string
	var a []any
	if f.Genre != "" {
		w = append(w, `s.genre=? COLLATE NOCASE`)
		a = append(a, f.Genre)
	}
	if f.FromYear > 0 {
		w = append(w, `s.year>=?`)
		a = append(a, f.FromYear)
	}
	if f.ToYear > 0 {
		w = append(w, `s.year<=?`)
		a = append(a, f.ToYear)
	}
	if f.MF > 0 {
		w = append(w, `s.mf=?`)
		a = append(a, f.MF)
	}
	if f.AfterID > 0 {
		w = append(w, `s.id>?`)
		a = append(a, f.AfterID)
	}
	if f.Downloaded {
		w = append(w, `s.path NOT LIKE '%/.yt\_%' ESCAPE '\' AND s.path NOT LIKE '%/.radio\_%' ESCAPE '\'`)
	}
	if f.Starred {
		w = append(w, `a.starred IS NOT NULL`)
	}
	if f.Sort == "played" {
		w = append(w, `a.play_count>0`)
	}
	for _, t := range tokens(f.Query) {
		w = append(w, `s.search LIKE ? ESCAPE '\'`)
		a = append(a, like(t))
	}
	if len(w) == 0 {
		return "", a
	}
	return "WHERE " + strings.Join(w, " AND "), a
}

func (s *Store) FilterSongs(uid int64, f SongFilter, limit, offset int) ([]*Song, error) {
	w, a := f.where()
	order := ` ORDER BY s.title COLLATE NOCASE`
	switch f.Sort {
	case "random":
		order = ` ORDER BY RANDOM()`
	case "id":
		order = ` ORDER BY s.id ASC`
	case "recent":
		order = ` ORDER BY s.created DESC`
	case "starred":
		order = ` ORDER BY a.starred DESC`
	case "played":
		order = ` ORDER BY a.play_count DESC, a.last_played DESC`
	}
	return s.songs(uid, w+order+` LIMIT ? OFFSET ?`, append(a, limit, offset)...)
}

func (s *Store) CountSongsAfter(id int64) (n int) {
	_ = s.DB.QueryRow(`SELECT COUNT(*) FROM songs WHERE id>?`, id).Scan(&n)
	return
}

func (s *Store) CountSongs() (n int) {
	_ = s.DB.QueryRow(`SELECT COUNT(*) FROM songs`).Scan(&n)
	return
}

// ---- albums ----

func (s *Store) Album(uid, id int64) (*Album, error) {
	r, err := s.albums(uid, `WHERE al.id=?`, id)
	if err != nil {
		return nil, err
	}
	if len(r) == 0 {
		return nil, ErrNotFound
	}
	return r[0], nil
}

func (s *Store) AlbumsByArtist(uid, artist int64) ([]*Album, error) {
	return s.albums(uid, `WHERE al.artist_id=? ORDER BY al.year DESC, al.name COLLATE NOCASE`, artist)
}

type AlbumFilter struct {
	Type             string
	Genre            string
	FromYear, ToYear int
	MF               int64
	Query            string
}

func (s *Store) AlbumList(uid int64, f AlbumFilter, limit, offset int) ([]*Album, error) {
	w := []string{`al.song_count>0`}
	var a []any
	order := ` ORDER BY al.name COLLATE NOCASE`
	switch f.Type {
	case "random":
		order = ` ORDER BY RANDOM()`
	case "newest":
		order = ` ORDER BY al.created DESC, al.id DESC`
	case "highest":
		w = append(w, `a.rating>0`)
		order = ` ORDER BY a.rating DESC`
	case "frequent":
		w = append(w, `a.play_count>0`)
		order = ` ORDER BY a.play_count DESC`
	case "recent":
		w = append(w, `a.last_played>0`)
		order = ` ORDER BY a.last_played DESC`
	case "starred":
		w = append(w, `a.starred IS NOT NULL`)
		order = ` ORDER BY a.starred DESC`
	case "alphabeticalByArtist":
		order = ` ORDER BY ar.name COLLATE NOCASE, al.year, al.name COLLATE NOCASE`
	case "byYear":
		lo, hi := f.FromYear, f.ToYear
		dir := "ASC"
		if lo > hi {
			lo, hi, dir = hi, lo, "DESC"
		}
		w = append(w, `al.year BETWEEN ? AND ?`)
		a = append(a, lo, hi)
		order = ` ORDER BY al.year ` + dir + `, al.name COLLATE NOCASE`
	case "byGenre":
		w = append(w, `al.genre=? COLLATE NOCASE`)
		a = append(a, f.Genre)
	}
	if f.Type != "byGenre" && f.Genre != "" {
		w = append(w, `al.genre=? COLLATE NOCASE`)
		a = append(a, f.Genre)
	}
	if f.MF > 0 {
		w = append(w, `al.mf=?`)
		a = append(a, f.MF)
	}
	for _, t := range tokens(f.Query) {
		w = append(w, `(al.search LIKE ? ESCAPE '\' OR ar.search LIKE ? ESCAPE '\')`)
		a = append(a, like(t), like(t))
	}
	return s.albums(uid, `WHERE `+strings.Join(w, " AND ")+order+` LIMIT ? OFFSET ?`, append(a, limit, offset)...)
}

func (s *Store) CountAlbums() (n int) {
	_ = s.DB.QueryRow(`SELECT COUNT(*) FROM albums WHERE song_count>0`).Scan(&n)
	return
}

// ---- artists ----

func (s *Store) Artist(uid, id int64) (*Artist, error) {
	r, err := s.artists(uid, `WHERE ar.id=?`, id)
	if err != nil {
		return nil, err
	}
	if len(r) == 0 {
		return nil, ErrNotFound
	}
	return r[0], nil
}

func (s *Store) ArtistByName(uid int64, name string) (*Artist, error) {
	r, err := s.artists(uid, `WHERE ar.name=? COLLATE NOCASE`, name)
	if err != nil {
		return nil, err
	}
	if len(r) == 0 {
		return nil, ErrNotFound
	}
	return r[0], nil
}

func (s *Store) ListArtists(uid int64, query string, limit, offset int) ([]*Artist, error) {
	w := `WHERE ar.album_count>0`
	var a []any
	for _, t := range tokens(query) {
		w += ` AND ar.search LIKE ? ESCAPE '\'`
		a = append(a, like(t))
	}
	return s.artists(uid, w+` ORDER BY ar.name COLLATE NOCASE LIMIT ? OFFSET ?`, append(a, limit, offset)...)
}

func (s *Store) StarredArtists(uid int64) ([]*Artist, error) {
	return s.artists(uid, `WHERE a.starred IS NOT NULL ORDER BY a.starred DESC`)
}

func (s *Store) CountArtists() (n int) {
	_ = s.DB.QueryRow(`SELECT COUNT(*) FROM artists WHERE album_count>0`).Scan(&n)
	return
}

// ---- folders ----

func (s *Store) Folder(id int64) (*Folder, error) {
	f := &Folder{}
	err := s.DB.QueryRow(`SELECT id,mf,parent_id,path,name FROM folders WHERE id=?`, id).Scan(&f.ID, &f.MF, &f.ParentID, &f.Path, &f.Name)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, ErrNotFound
	}
	return f, err
}

func (s *Store) Subfolders(parent int64) ([]*Folder, error) {
	rows, err := s.DB.Query(`SELECT id,mf,parent_id,path,name FROM folders WHERE parent_id=? ORDER BY name COLLATE NOCASE`, parent)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*Folder
	for rows.Next() {
		f := &Folder{}
		if err := rows.Scan(&f.ID, &f.MF, &f.ParentID, &f.Path, &f.Name); err != nil {
			return nil, err
		}
		out = append(out, f)
	}
	return out, rows.Err()
}

// RootFolder returns the folder row of a music folder root path.
func (s *Store) RootFolder(mf int64) (*Folder, error) {
	f := &Folder{}
	err := s.DB.QueryRow(`SELECT id,mf,parent_id,path,name FROM folders WHERE mf=? AND parent_id=0 LIMIT 1`, mf).Scan(&f.ID, &f.MF, &f.ParentID, &f.Path, &f.Name)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, ErrNotFound
	}
	return f, err
}

// ---- genres ----

func (s *Store) Genres() ([]Genre, error) {
	rows, err := s.DB.Query(`SELECT genre,COUNT(*),COUNT(DISTINCT album_id) FROM songs WHERE genre<>'' GROUP BY genre COLLATE NOCASE ORDER BY genre COLLATE NOCASE`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Genre
	for rows.Next() {
		var g Genre
		if err := rows.Scan(&g.Name, &g.SongCount, &g.AlbumCount); err != nil {
			return nil, err
		}
		out = append(out, g)
	}
	return out, rows.Err()
}

// ---- helpers ----

func tokens(q string) []string {
	return strings.Fields(strings.ToLower(strings.Trim(strings.TrimSpace(q), `"`)))
}

func like(t string) string {
	r := strings.NewReplacer(`\`, `\\`, `%`, `\%`, `_`, `\_`)
	return "%" + r.Replace(t) + "%"
}

func Itoa(i int64) string { return strconv.FormatInt(i, 10) }
