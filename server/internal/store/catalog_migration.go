package store

// Remove the revision table and triggers installed by the first catalog release.
func (s *Store) removeLegacyCatalogRevision() error {
	var exists bool
	if err := s.DB.QueryRow(`SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='table' AND name='offline_catalog_revision')`).Scan(&exists); err != nil || !exists {
		return err
	}
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, table := range []string{"songs", "albums", "artists", "playlists", "playlist_songs", "users", "annotations"} {
		for _, action := range []string{"insert", "update", "delete"} {
			if _, err := tx.Exec("DROP TRIGGER IF EXISTS offline_catalog_" + table + "_" + action); err != nil {
				return err
			}
		}
	}
	if _, err := tx.Exec("DROP TABLE offline_catalog_revision"); err != nil {
		return err
	}
	return tx.Commit()
}
