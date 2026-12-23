package store

import (
	"database/sql"
	"strings"
)

// Scan-side write API: used only by the scanner.

type ScanTx struct {
	tx           *sql.Tx
	store        *Store
	catalogDirty bool
}

func (s *Store) BeginScan() (*ScanTx, error) {
	tx, err := s.DB.Begin()
	if err != nil {
		return nil, err
	}
	return &ScanTx{tx: tx, store: s}, nil
}
func (t *ScanTx) Commit() error {
	if err := t.tx.Commit(); err != nil {
		return err
	}
	if t.catalogDirty {
		t.store.catalogChanged()
	}
	return nil
}
func (t *ScanTx) Rollback() error { return t.tx.Rollback() }

func Fold(s string) string { return strings.ToLower(s) }

func (t *ScanTx) Folder(mf, parent int64, path, name string, gen int64) (int64, error) {
	var id int64
	err := t.tx.QueryRow(`INSERT INTO folders(mf,parent_id,path,name,seen) VALUES(?,?,?,?,?)
ON CONFLICT(path) DO UPDATE SET parent_id=excluded.parent_id,name=excluded.name,seen=excluded.seen,mf=excluded.mf RETURNING id`,
		mf, parent, path, name, gen).Scan(&id)
	return id, err
}

func (t *ScanTx) Artist(name string) (int64, error) {
	var id int64
	err := t.tx.QueryRow(`INSERT INTO artists(name,search) VALUES(?,?)
ON CONFLICT(name) DO UPDATE SET search=excluded.search RETURNING id`, name, Fold(name)).Scan(&id)
	return id, err
}

func (t *ScanTx) Album(artist, mf int64, name string, now int64) (int64, error) {
	var id int64
	err := t.tx.QueryRow(`INSERT INTO albums(artist_id,mf,name,search,created) VALUES(?,?,?,?,?)
ON CONFLICT(artist_id,name) DO UPDATE SET mf=excluded.mf RETURNING id`, artist, mf, name, Fold(name), now).Scan(&id)
	return id, err
}

func (t *ScanTx) AlbumCoverPath(album int64, path string) error {
	_, err := t.tx.Exec(`UPDATE albums SET cover_path=? WHERE id=? AND cover_path<>?`, path, album, path)
	return err
}

// SongState returns the stored mtime/size for a path (id 0 if unknown).
func (t *ScanTx) SongState(path string) (id, mtime, size int64) {
	_ = t.tx.QueryRow(`SELECT id,mtime,size FROM songs WHERE path=?`, path).Scan(&id, &mtime, &size)
	return
}

// Touch notes an unchanged song. It writes only if the song moved to another folder: rewriting every row on each scan
// (the old "seen" stamp) rewrote the whole songs table to the SD card at every start and every hour.
func (t *ScanTx) Touch(id, folder int64) error {
	_, err := t.tx.Exec(`UPDATE songs SET folder_id=? WHERE id=? AND folder_id IS NOT ?`, folder, id, folder)
	return err
}

type SongRec struct {
	MF, FolderID, AlbumID, ArtistID int64
	Path                            string
	MTime, Size                     int64
	Title, Search                   string
	Track, Disc, Year               int
	Genre                           string
	Duration, Bitrate               int
	SampleRate, Channels, BitDepth  int
	Suffix, Mime                    string
	Comment, Composer               string
	HasArt                          bool
	Now, Gen                        int64
}

func (t *ScanTx) UpsertSong(r *SongRec) (id int64, err error) {
	art := 0
	if r.HasArt {
		art = 1
	}
	err = t.tx.QueryRow(`INSERT INTO songs(mf,folder_id,album_id,artist_id,path,mtime,size,title,search,track,disc,year,genre,
duration,bitrate,sample_rate,channels,bit_depth,suffix,mime,comment,composer,has_art,created,seen)
VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
ON CONFLICT(path) DO UPDATE SET mf=excluded.mf,folder_id=excluded.folder_id,album_id=excluded.album_id,artist_id=excluded.artist_id,
mtime=excluded.mtime,size=excluded.size,title=excluded.title,search=excluded.search,track=excluded.track,disc=excluded.disc,
year=excluded.year,genre=excluded.genre,duration=excluded.duration,bitrate=excluded.bitrate,sample_rate=excluded.sample_rate,
channels=excluded.channels,bit_depth=excluded.bit_depth,suffix=excluded.suffix,mime=excluded.mime,comment=excluded.comment,
composer=excluded.composer,has_art=excluded.has_art,seen=excluded.seen RETURNING id`,
		r.MF, r.FolderID, r.AlbumID, r.ArtistID, r.Path, r.MTime, r.Size, r.Title, r.Search, r.Track, r.Disc, r.Year, r.Genre,
		r.Duration, r.Bitrate, r.SampleRate, r.Channels, r.BitDepth, r.Suffix, r.Mime, r.Comment, r.Composer, art, r.Now, r.Gen).Scan(&id)
	if err == nil {
		t.catalogDirty = true
	}
	return
}

// Finish removes everything not seen in generation gen for the given music folder and refreshes aggregates.
func (s *Store) FinishScan(mf, gen int64, changed, partial bool, unchanged map[int64]struct{}) (removed int64, err error) {
	defer func() {
		if changed || removed > 0 {
			s.catalogChanged()
		}
	}()
	// Songs not (re)written in this scan and not found unchanged on disk are gone, unless the disk could not be read.
	rows, err := s.DB.Query(`SELECT id FROM songs WHERE mf=? AND seen<>?`, mf, gen)
	if err != nil {
		return 0, err
	}
	var gone []int64
	for rows.Next() {
		var id int64
		if rows.Scan(&id) == nil {
			if _, ok := unchanged[id]; !ok && !partial {
				gone = append(gone, id)
			}
		}
	}
	rows.Close()
	if err = s.deleteSongs(gone); err != nil {
		return 0, err
	}
	removed = int64(len(gone))
	if !partial {
		if _, err = s.DB.Exec(`DELETE FROM folders WHERE mf=? AND seen<>?`, mf, gen); err != nil {
			return
		}
	}
	if changed || removed > 0 {
		if err = s.tidy(); err != nil {
			return
		}
	}
	return removed, s.pruneFolders(mf)
}

func (s *Store) deleteSongs(ids []int64) error {
	if len(ids) == 0 {
		return nil
	}
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	for _, id := range ids {
		if _, err := tx.Exec(`DELETE FROM songs WHERE id=?`, id); err != nil {
			tx.Rollback()
			return err
		}
	}
	return tx.Commit()
}

// tidy drops albums, artists and likes left without their songs and refreshes the totals.
func (s *Store) tidy() error {
	for _, q := range []string{
		`DELETE FROM albums WHERE NOT EXISTS (SELECT 1 FROM songs WHERE album_id=albums.id)`,
		aggregateUpdates[0],
		`DELETE FROM artists WHERE NOT EXISTS (SELECT 1 FROM albums WHERE artist_id=artists.id)
 AND NOT EXISTS (SELECT 1 FROM songs WHERE artist_id=artists.id)`,
		aggregateUpdates[1],
		`DELETE FROM annotations WHERE
 (kind='song' AND item_id NOT IN (SELECT id FROM songs)) OR
 (kind='album' AND item_id NOT IN (SELECT id FROM albums)) OR
 (kind='artist' AND item_id NOT IN (SELECT id FROM artists))`,
	} {
		if _, err := s.DB.Exec(q); err != nil {
			return err
		}
	}
	return nil
}

// pruneFolders drops empty folders, the deepest first.
func (s *Store) pruneFolders(mf int64) error {
	for {
		r, err := s.DB.Exec(`DELETE FROM folders WHERE mf=? AND parent_id<>0
 AND NOT EXISTS (SELECT 1 FROM songs WHERE folder_id=folders.id)
 AND NOT EXISTS (SELECT 1 FROM folders c WHERE c.parent_id=folders.id)`, mf)
		if err != nil {
			return err
		}
		if n, _ := r.RowsAffected(); n == 0 {
			return nil
		}
	}
}
