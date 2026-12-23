package store

// What the check by name needs: see scanner/names.go.

// SongPaths returns the id of every song of a music folder by its path.
func (s *Store) SongPaths(mf int64) (map[string]int64, error) {
	rows, err := s.DB.Query(`SELECT path,id FROM songs WHERE mf=?`, mf)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	m := map[string]int64{}
	for rows.Next() {
		var path string
		var id int64
		if err := rows.Scan(&path, &id); err != nil {
			return nil, err
		}
		m[path] = id
	}
	return m, rows.Err()
}

// SongState returns the stored date and size of the file at a path (id 0 if unknown).
func (s *Store) SongState(path string) (id, mtime, size int64) {
	_ = s.DB.QueryRow(`SELECT id,mtime,size FROM songs WHERE path=?`, path).Scan(&id, &mtime, &size)
	return
}

// FolderDates returns the date each folder had when it was last listed.
func (s *Store) FolderDates(mf int64) map[string]int64 {
	m := map[string]int64{}
	rows, err := s.DB.Query(`SELECT path,date FROM folder_dates WHERE mf=?`, mf)
	if err != nil {
		return m
	}
	defer rows.Close()
	for rows.Next() {
		var path string
		var date int64
		if rows.Scan(&path, &date) == nil {
			m[path] = date
		}
	}
	return m
}

// SaveFolderDates writes only the dates that changed. With all, folders that were not found are forgotten.
func (s *Store) SaveFolderDates(mf int64, old, now map[string]int64, all bool) error {
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for path, date := range now {
		if was, ok := old[path]; ok && was == date {
			continue
		}
		if _, err := tx.Exec(`INSERT INTO folder_dates(path,mf,date) VALUES(?,?,?)
ON CONFLICT(path) DO UPDATE SET mf=excluded.mf,date=excluded.date`, path, mf, date); err != nil {
			return err
		}
	}
	for path := range old {
		if _, ok := now[path]; !ok && all {
			if _, err := tx.Exec(`DELETE FROM folder_dates WHERE path=?`, path); err != nil {
				return err
			}
		}
	}
	return tx.Commit()
}

// FinishNames removes the given songs and brings albums, artists and folders up to date.
func (s *Store) FinishNames(mf int64, gone []int64) error {
	defer s.catalogChanged()
	if err := s.deleteSongs(gone); err != nil {
		return err
	}
	if err := s.tidy(); err != nil {
		return err
	}
	return s.pruneFolders(mf)
}

// RemoveSong takes a song whose file is gone out of the library.
func (s *Store) RemoveSong(id int64) error {
	var mf int64
	if err := s.DB.QueryRow(`SELECT mf FROM songs WHERE id=?`, id).Scan(&mf); err != nil {
		return err
	}
	err := s.FinishNames(mf, []int64{id})
	s.changed("library", "home", "playlists", "starred")
	return err
}
