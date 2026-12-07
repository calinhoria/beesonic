package api

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"net/http"
	"os"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

type catalogExports struct {
	mu    sync.Mutex
	dirty atomic.Bool
	user  int64
	data  []byte
	etag  string
}

func (s *Server) registerCatalog() {
	s.reg("offlineCatalog", func(c *Ctx, _ *Response) error {
		if c.R.Method != http.MethodGet && c.R.Method != http.MethodHead {
			c.W.Header().Set("Allow", "GET, HEAD")
			http.Error(c.W, "Method not allowed", http.StatusMethodNotAllowed)
			return errHandled
		}
		data, etag, err := s.catalogExport(c.R.Context(), c.User.ID)
		if err != nil {
			http.Error(c.W, "Could not export catalog", http.StatusServiceUnavailable)
			return errHandled
		}
		c.W.Header().Set("Content-Type", "application/vnd.sqlite3")
		c.W.Header().Set("Content-Disposition", `attachment; filename="beesonic-catalog.db"`)
		c.W.Header().Set("Cache-Control", "private, no-cache")
		c.W.Header().Set("ETag", etag)
		http.ServeContent(c.W, c.R, "beesonic-catalog.db", time.Time{}, bytes.NewReader(data))
		return errHandled
	})
}

// Keep only the most recently requested account in RAM. A response keeps its own
// reference to the immutable bytes if a later request replaces the cached copy.
func (s *Server) catalogExport(ctx context.Context, user int64) ([]byte, string, error) {
	cache := &s.catalog
	cache.mu.Lock()
	defer cache.mu.Unlock()

	if cache.dirty.Swap(false) {
		cache.data = nil
	}
	if cache.user == user && cache.data != nil {
		return cache.data, cache.etag, nil
	}
	// The Pi has /dev/shm on tmpfs. Never fall back to the microSD on Linux.
	dir := os.TempDir()
	if runtime.GOOS == "linux" {
		dir = "/dev/shm"
	}
	tmp, err := os.CreateTemp(dir, "beesonic-catalog-*.db")
	if err != nil {
		return nil, "", err
	}
	path := tmp.Name()
	defer os.Remove(path)
	if err := tmp.Close(); err != nil {
		return nil, "", err
	}
	if err := s.buildCatalogExport(ctx, user, path); err != nil {
		return nil, "", err
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, "", err
	}
	sum := sha256.Sum256(data)
	cache.user, cache.data, cache.etag = user, data, `"`+hex.EncodeToString(sum[:])+`"`
	return cache.data, cache.etag, nil
}

// Version 1 matches LibrarySnapshot on Android. There are no source DB tables,
// credentials, artwork, local paths, or playlists belonging to another account.
const catalogSchema = `
PRAGMA user_version=1;
CREATE TABLE songs(id INTEGER PRIMARY KEY, title TEXT NOT NULL, search TEXT NOT NULL, album INTEGER NOT NULL, disc INTEGER NOT NULL, track INTEGER NOT NULL, data TEXT NOT NULL);
CREATE TABLE albums(id INTEGER PRIMARY KEY, name TEXT NOT NULL, search TEXT NOT NULL, artist INTEGER NOT NULL, data TEXT NOT NULL);
CREATE TABLE artists(id INTEGER PRIMARY KEY, name TEXT NOT NULL, search TEXT NOT NULL, data TEXT NOT NULL);
CREATE TABLE playlists(id INTEGER PRIMARY KEY, name TEXT NOT NULL, search TEXT NOT NULL, data TEXT NOT NULL);
CREATE TABLE playlist_songs(playlist INTEGER NOT NULL, position INTEGER NOT NULL, song INTEGER NOT NULL, PRIMARY KEY(playlist, position)) WITHOUT ROWID;
CREATE TABLE liked(position INTEGER PRIMARY KEY, song INTEGER NOT NULL);`

const catalogIndexes = `
CREATE INDEX songs_title ON songs(title COLLATE NOCASE, id);
CREATE INDEX songs_album ON songs(album, disc, track, title, id);
CREATE INDEX albums_name ON albums(name COLLATE NOCASE, id);
CREATE INDEX albums_artist ON albums(artist, name COLLATE NOCASE, id);
CREATE INDEX artists_name ON artists(name COLLATE NOCASE, id);`

func (s *Server) buildCatalogExport(ctx context.Context, user int64, path string) error {
	source, err := s.St.DB.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return err
	}
	defer source.Rollback()
	out, err := sql.Open("sqlite", path)
	if err != nil {
		return err
	}
	defer out.Close()
	dest, err := out.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer dest.Rollback()
	if _, err := dest.ExecContext(ctx, catalogSchema); err != nil {
		return err
	}

	for _, copy := range []struct {
		query, insert string
		searchColumn  int
		args          []any
	}{
		{`SELECT s.id,s.title,s.title||' '||ar.name||' '||al.name,s.album_id,s.disc,s.track,
json_patch(json_object('id','tr_'||s.id,'title',s.title,'artist',ar.name,'album',al.name,'albumId','al_'||al.id,
'artistId','ar_'||ar.id,'duration',s.duration),
CASE WHEN a.starred IS NULL THEN '{}' ELSE '{"starred":true}' END)
FROM songs s JOIN albums al ON al.id=s.album_id JOIN artists ar ON ar.id=s.artist_id
LEFT JOIN annotations a ON a.user_id=? AND a.kind='song' AND a.item_id=s.id ORDER BY s.id`,
			"INSERT INTO songs VALUES (?,?,?,?,?,?,?)", 2, []any{user}},
		{`SELECT al.id,al.name,al.name||' '||ar.name,al.artist_id,
json_object('id','al_'||al.id,'name',al.name,'artist',ar.name,'artistId','ar_'||ar.id,
'year',al.year,'songCount',al.song_count,'duration',al.duration)
FROM albums al JOIN artists ar ON ar.id=al.artist_id WHERE al.song_count>0 ORDER BY al.id`,
			"INSERT INTO albums VALUES (?,?,?,?,?)", 2, nil},
		{`SELECT id,name,name,json_object('id','ar_'||id,'name',name,'albumCount',album_count)
FROM artists WHERE album_count>0 ORDER BY id`,
			"INSERT INTO artists VALUES (?,?,?,?)", 2, nil},
		{`SELECT p.id,p.name,p.name,json_object('id','pl_'||p.id,'name',p.name,'owner',u.name,
'created',strftime('%Y-%m-%dT%H:%M:%SZ',p.created,'unixepoch'),
'changed',strftime('%Y-%m-%dT%H:%M:%SZ',p.changed,'unixepoch'),
'songCount',(SELECT count(*) FROM playlist_songs WHERE playlist_id=p.id),
'duration',(SELECT coalesce(sum(s.duration),0) FROM playlist_songs ps JOIN songs s ON s.id=ps.song_id WHERE ps.playlist_id=p.id))
FROM playlists p JOIN users u ON u.id=p.owner_id WHERE p.owner_id=? OR p.public=1 ORDER BY p.id`,
			"INSERT INTO playlists VALUES (?,?,?,?)", 2, []any{user}},
		{`SELECT ps.playlist_id,ps.pos,ps.song_id FROM playlist_songs ps JOIN playlists p ON p.id=ps.playlist_id
JOIN users u ON u.id=p.owner_id WHERE p.owner_id=? OR p.public=1 ORDER BY ps.playlist_id,ps.pos`,
			"INSERT INTO playlist_songs VALUES (?,?,?)", -1, []any{user}},
		{`SELECT row_number() OVER (ORDER BY a.starred DESC,s.id)-1,s.id FROM annotations a
JOIN songs s ON s.id=a.item_id WHERE a.user_id=? AND a.kind='song' AND a.starred IS NOT NULL ORDER BY 1`,
			"INSERT INTO liked VALUES (?,?)", -1, []any{user}},
	} {
		if err := copyCatalogRows(ctx, source, dest, copy.query, copy.insert, copy.searchColumn, copy.args); err != nil {
			return err
		}
	}
	if _, err := dest.ExecContext(ctx, catalogIndexes); err != nil {
		return err
	}
	return dest.Commit()
}

func copyCatalogRows(ctx context.Context, source, dest *sql.Tx, query, insert string, searchColumn int, args []any) error {
	rows, err := source.QueryContext(ctx, query, args...)
	if err != nil {
		return err
	}
	defer rows.Close()
	columns, err := rows.Columns()
	if err != nil {
		return err
	}
	stmt, err := dest.PrepareContext(ctx, insert)
	if err != nil {
		return err
	}
	defer stmt.Close()
	values, scan := make([]any, len(columns)), make([]any, len(columns))
	for i := range values {
		scan[i] = &values[i]
	}
	for rows.Next() {
		if err := rows.Scan(scan...); err != nil {
			return err
		}
		if searchColumn >= 0 {
			values[searchColumn] = strings.ToLower(values[searchColumn].(string))
		}
		if _, err := stmt.ExecContext(ctx, values...); err != nil {
			return err
		}
	}
	return rows.Err()
}
