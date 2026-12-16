package store

import (
	"database/sql"
	"log"
	"path/filepath"
	"strings"
	"time"
)

// migrate adds the columns used by automatic m3u import (errors = already present).
func migrate(db *sql.DB) {
	for _, q := range []string{
		`ALTER TABLE playlists ADD COLUMN source TEXT NOT NULL DEFAULT ''`,
		`ALTER TABLE playlists ADD COLUMN src_mtime INTEGER NOT NULL DEFAULT 0`,
		`ALTER TABLE playlists ADD COLUMN src_size INTEGER NOT NULL DEFAULT 0`,
		`ALTER TABLE playlists ADD COLUMN src_miss INTEGER NOT NULL DEFAULT 0`,
		`ALTER TABLE users ADD COLUMN first_name TEXT NOT NULL DEFAULT ''`,
		`ALTER TABLE users ADD COLUMN last_name TEXT NOT NULL DEFAULT ''`,
		`ALTER TABLE radios ADD COLUMN cover TEXT NOT NULL DEFAULT ''`,
		`CREATE TABLE IF NOT EXISTS radio_live(file TEXT PRIMARY KEY, station TEXT NOT NULL, name TEXT NOT NULL, cover TEXT NOT NULL DEFAULT '', url TEXT NOT NULL)`,
	} {
		// "duplicate column" means it was done before; anything else is worth a line in the log.
		if _, err := db.Exec(q); err != nil && !strings.Contains(err.Error(), "duplicate column") {
			log.Printf("migrate: %v", err)
		}
	}
}

// ImportState describes a previously imported playlist file.
type ImportState struct {
	ID, Mtime, Size, Miss int64
	Found                 bool
}

func (s *Store) ImportStateOf(source string) ImportState {
	var st ImportState
	err := s.DB.QueryRow(`SELECT id,src_mtime,src_size,src_miss FROM playlists WHERE source=?`, source).
		Scan(&st.ID, &st.Mtime, &st.Size, &st.Miss)
	st.Found = err == nil
	return st
}

// FirstAdmin returns the user that owns imported playlists.
func (s *Store) FirstAdmin() (*User, error) {
	us, err := s.Users()
	if err != nil {
		return nil, err
	}
	for _, u := range us {
		if u.Admin {
			return u, nil
		}
	}
	if len(us) > 0 {
		return us[0], nil
	}
	return nil, ErrNotFound
}

func (s *Store) SongIDByPath(p string) int64 {
	var id int64
	_ = s.DB.QueryRow(`SELECT id FROM songs WHERE path=?`, p).Scan(&id)
	return id
}

// SongIDBySuffix finds a song whose path ends with "/"+suffix (case-insensitive); only a unique hit counts.
func (s *Store) SongIDBySuffix(suffix string) int64 {
	esc := strings.NewReplacer(`\`, `\\`, `%`, `\%`, `_`, `\_`).Replace(filepath.ToSlash(suffix))
	rows, err := s.DB.Query(`SELECT id FROM songs WHERE replace(path,'\','/') LIKE ? ESCAPE '\' LIMIT 2`, "%/"+esc)
	if err != nil {
		return 0
	}
	defer rows.Close()
	var ids []int64
	for rows.Next() {
		var id int64
		_ = rows.Scan(&id)
		ids = append(ids, id)
	}
	if len(ids) == 1 {
		return ids[0]
	}
	return 0
}

// SaveImport creates or refreshes the playlist imported from source.
func (s *Store) SaveImport(owner int64, source, name string, created, mtime, size int64, miss int, songs []int64) error {
	now := time.Now().Unix()
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var id int64
	if tx.QueryRow(`SELECT id FROM playlists WHERE source=?`, source).Scan(&id) == nil {
		if _, err := tx.Exec(`DELETE FROM playlist_songs WHERE playlist_id=?`, id); err != nil {
			return err
		}
		if _, err := tx.Exec(`UPDATE playlists SET created=?,changed=?,src_mtime=?,src_size=?,src_miss=? WHERE id=?`, created, now, mtime, size, miss, id); err != nil {
			return err
		}
	} else {
		unique := name
		for n := 2; ; n++ { // never clash with an existing playlist name
			var x int64
			if tx.QueryRow(`SELECT id FROM playlists WHERE owner_id=? AND name=? COLLATE NOCASE`, owner, unique).Scan(&x) != nil {
				break
			}
			unique = name + " (" + itoa(n) + ")"
		}
		res, err := tx.Exec(`INSERT INTO playlists(name,owner_id,comment,public,created,changed,source,src_mtime,src_size,src_miss)
VALUES(?,?,?,1,?,?,?,?,?,?)`, unique, owner, "Imported from "+source, created, now, source, mtime, size, miss)
		if err != nil {
			return err
		}
		id, _ = res.LastInsertId()
	}
	if err := appendSongs(tx, id, songs); err != nil {
		return err
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	s.catalogChanged()
	return nil
}

func itoa(n int) string {
	b := []byte{}
	for ; n > 0; n /= 10 {
		b = append([]byte{byte('0' + n%10)}, b...)
	}
	return string(b)
}

// PruneImports removes imported playlists whose file is gone; returns how many.
func (s *Store) PruneImports(keep map[string]bool) int {
	rows, err := s.DB.Query(`SELECT id,source FROM playlists WHERE source<>''`)
	if err != nil {
		return 0
	}
	var del []int64
	for rows.Next() {
		var id int64
		var src string
		_ = rows.Scan(&id, &src)
		if !keep[src] {
			del = append(del, id)
		}
	}
	rows.Close()
	for _, id := range del {
		_ = s.DeletePlaylist(id)
	}
	return len(del)
}
