package scanner

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"time"

	"beesonic/internal/store"
)

// Placeholder describes a song whose audio is still being downloaded: it gets a row (and so an id the shared
// queue can hold) before the file exists.
type Placeholder struct {
	Title, Artist string
	Duration      int
}

// holds counts running downloads: a periodic scan would delete placeholder rows, so scans wait.
var holds atomic.Int32

func (s *Scanner) Hold()    { holds.Add(1) }
func (s *Scanner) Release() { holds.Add(-1) }

// Ingest adds or refreshes one file outside a full scan and returns its song id. With a placeholder the file need
// not exist yet; a later Ingest of the same path (after the row was re-pointed) fills in the real tags.
func (s *Scanner) Ingest(path string, ph *Placeholder) (int64, error) {
	root, mf := "", int64(0)
	for i, r := range s.roots {
		if strings.HasPrefix(path, r+string(filepath.Separator)) {
			root, mf = r, int64(i+1)
			break
		}
	}
	if root == "" {
		return 0, fmt.Errorf("%s is outside the music folders", path)
	}
	tx, err := s.st.BeginScan()
	if err != nil {
		return 0, err
	}
	r := &run{s: s, ctx: context.Background(), full: true, gen: time.Now().UnixNano(), mf: mf, tx: tx, began: time.Now(),
		artists: map[string]int64{}, albums: map[[2]string]int64{}}
	fid, err := tx.Folder(mf, 0, root, filepath.Base(root), r.gen)
	if err != nil {
		tx.Rollback()
		return 0, err
	}
	if ph == nil {
		if _, err := r.file(path, strings.TrimPrefix(strings.ToLower(filepath.Ext(path)), "."), fid); err != nil {
			tx.Rollback()
			return 0, err
		}
	} else {
		artist := strings.TrimSpace(ph.Artist)
		if artist == "" {
			artist = "Unknown Artist"
		}
		album := filepath.Base(filepath.Dir(path))
		aid, err := tx.Artist(artist)
		if err != nil {
			tx.Rollback()
			return 0, err
		}
		alid, err := tx.Album(aid, mf, album, time.Now().Unix())
		if err != nil {
			tx.Rollback()
			return 0, err
		}
		rec := &store.SongRec{MF: mf, FolderID: fid, AlbumID: alid, ArtistID: aid, Path: path, Size: 0, MTime: 0,
			Title: ph.Title, Search: store.Fold(ph.Title + " " + artist + " " + album), Duration: ph.Duration,
			Suffix: "mp3", Mime: "audio/mpeg", Now: time.Now().Unix(), Gen: r.gen}
		if _, err := tx.UpsertSong(rec); err != nil {
			tx.Rollback()
			return 0, err
		}
	}
	if err := tx.Commit(); err != nil {
		return 0, err
	}
	_ = s.st.RefreshAggregates()
	id := s.st.SongIDByPath(path)
	if id == 0 {
		if _, err := os.Stat(path); err != nil {
			return 0, err
		}
	}
	return id, nil
}

// PlaceholderItem pairs a not-yet-existing file path with its placeholder metadata.
type PlaceholderItem struct {
	Path string
	PH   Placeholder
}

// IngestPlaceholders creates many placeholder rows in one transaction (one aggregate refresh) and returns their ids.
func (s *Scanner) IngestPlaceholders(items []PlaceholderItem) ([]int64, error) {
	if len(items) == 0 {
		return nil, nil
	}
	root, mf := "", int64(0)
	for i, r := range s.roots {
		if strings.HasPrefix(items[0].Path, r+string(filepath.Separator)) {
			root, mf = r, int64(i+1)
			break
		}
	}
	if root == "" {
		return nil, fmt.Errorf("outside the music folders")
	}
	tx, err := s.st.BeginScan()
	if err != nil {
		return nil, err
	}
	gen := time.Now().UnixNano()
	fid, err := tx.Folder(mf, 0, root, filepath.Base(root), gen)
	if err != nil {
		tx.Rollback()
		return nil, err
	}
	for _, it := range items {
		artist := strings.TrimSpace(it.PH.Artist)
		if artist == "" {
			artist = "Unknown Artist"
		}
		aid, err := tx.Artist(artist)
		if err != nil {
			tx.Rollback()
			return nil, err
		}
		alid, err := tx.Album(aid, mf, filepath.Base(filepath.Dir(it.Path)), time.Now().Unix())
		if err != nil {
			tx.Rollback()
			return nil, err
		}
		rec := &store.SongRec{MF: mf, FolderID: fid, AlbumID: alid, ArtistID: aid, Path: it.Path, Title: it.PH.Title,
			Search: store.Fold(it.PH.Title + " " + artist), Duration: it.PH.Duration, Suffix: "mp3", Mime: "audio/mpeg", Now: time.Now().Unix(), Gen: gen}
		if _, err := tx.UpsertSong(rec); err != nil {
			tx.Rollback()
			return nil, err
		}
	}
	if err := tx.Commit(); err != nil {
		return nil, err
	}
	_ = s.st.RefreshAggregates()
	ids := make([]int64, len(items))
	for i, it := range items {
		ids[i] = s.st.SongIDByPath(it.Path)
	}
	return ids, nil
}
