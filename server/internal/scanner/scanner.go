// Package scanner indexes the music folders into the store and reports live progress.
package scanner

import (
	"context"
	"log"
	"mime"
	"os"
	"path/filepath"
	"runtime/debug"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"beesonic/internal/store"

	"github.com/dhowden/tag"
)

var audioExt = map[string]string{
	"mp3": "audio/mpeg", "flac": "audio/flac", "m4a": "audio/mp4", "m4b": "audio/mp4", "mp4": "audio/mp4",
	"aac": "audio/aac", "ogg": "audio/ogg", "oga": "audio/ogg", "opus": "audio/ogg", "wav": "audio/x-wav",
}

var coverNames = []string{"cover", "folder", "front", "album", "albumart", "artwork"}
var coverExts = []string{".jpg", ".jpeg", ".png", ".webp"}

// Status is a point-in-time snapshot of the scan, pushed to clients over WebSocket.
type Status struct {
	Scanning bool   `json:"scanning"`
	Phase    string `json:"phase"` // idle | discovering | indexing | finalizing
	Total    int64  `json:"total"`
	Done     int64  `json:"done"`
	Added    int64  `json:"added"`
	Updated  int64  `json:"updated"`
	Removed  int64  `json:"removed"`
	Skipped  int64  `json:"skipped"`
	Errors   int64  `json:"errors"`
	Artwork  int64  `json:"artwork"` // albums that gained cover art during this scan
	Current  string `json:"current"`
	Started  int64  `json:"started"`  // unix ms
	Finished int64  `json:"finished"` // unix ms
	Elapsed  int64  `json:"elapsedMs"`
	Songs    int    `json:"songs"`
	Albums   int    `json:"albums"`
	Artists  int    `json:"artists"`
}

type Scanner struct {
	st    *store.Store
	roots []string

	cancel                                                   atomic.Pointer[context.CancelFunc]
	running                                                  atomic.Bool
	mu                                                       sync.Mutex
	cur                                                      Status
	curFile                                                  atomic.Value // string
	total, done, added, updated, removed, skipped, errs, art atomic.Int64

	OnUpdate func(Status) // called ≤4×/s while scanning and once on finish
}

func New(st *store.Store, roots []string) *Scanner {
	return &Scanner{st: st, roots: roots}
}

func (s *Scanner) Roots() []string { return s.roots }

func (s *Scanner) Status() Status {
	s.mu.Lock()
	st := s.cur
	s.mu.Unlock()
	if st.Scanning {
		st.Total, st.Done = s.total.Load(), s.done.Load()
		st.Added, st.Updated, st.Removed = s.added.Load(), s.updated.Load(), s.removed.Load()
		st.Skipped, st.Errors, st.Artwork = s.skipped.Load(), s.errs.Load(), s.art.Load()
		if c, ok := s.curFile.Load().(string); ok {
			st.Current = c
		}
		st.Elapsed = time.Now().UnixMilli() - st.Started
	}
	return st
}

func (s *Scanner) setPhase(p string) {
	s.mu.Lock()
	s.cur.Phase = p
	s.mu.Unlock()
}

// Start launches a scan in the background. It reports false if one is already running.
// Start looks at the date and size of every file, and with full reads all of them again.
func (s *Scanner) Start(ctx context.Context, full bool) bool {
	return s.start(ctx, func(ctx context.Context) { s.run(ctx, full) })
}

func (s *Scanner) start(ctx context.Context, work func(context.Context)) bool {
	if holds.Load() > 0 {
		return false // a YouTube download owns placeholder rows a scan would delete
	}
	if !s.running.CompareAndSwap(false, true) {
		return false
	}
	for _, c := range []*atomic.Int64{&s.total, &s.done, &s.added, &s.updated, &s.removed, &s.skipped, &s.errs, &s.art} {
		c.Store(0)
	}
	s.mu.Lock()
	s.cur = Status{Scanning: true, Phase: "discovering", Started: time.Now().UnixMilli()}
	s.mu.Unlock()
	rctx, cancel := context.WithCancel(ctx)
	s.cancel.Store(&cancel)
	go func() {
		defer cancel()
		defer s.running.Store(false)
		stop := make(chan struct{})
		if s.OnUpdate != nil {
			go func() {
				t := time.NewTicker(250 * time.Millisecond)
				defer t.Stop()
				for {
					select {
					case <-t.C:
						s.OnUpdate(s.Status())
					case <-stop:
						return
					}
				}
			}()
		}
		work(rctx)
		close(stop)
		defer debug.FreeOSMemory() // hand scan garbage back to the OS promptly
		st := s.Status()
		st.Scanning, st.Phase = false, "idle"
		st.Finished = time.Now().UnixMilli()
		st.Elapsed = st.Finished - st.Started
		st.Total, st.Done = s.total.Load(), s.done.Load()
		st.Added, st.Updated, st.Removed = s.added.Load(), s.updated.Load(), s.removed.Load()
		st.Skipped, st.Errors, st.Artwork = s.skipped.Load(), s.errs.Load(), s.art.Load()
		st.Current = ""
		st.Songs, st.Albums, st.Artists = s.st.CountSongs(), s.st.CountAlbums(), s.st.CountArtists()
		s.mu.Lock()
		s.cur = st
		s.mu.Unlock()
		if s.OnUpdate != nil {
			s.OnUpdate(st)
		}
	}()
	return true
}

// Init loads the last known library counts so Status is meaningful before the first scan.
func (s *Scanner) Init() {
	s.mu.Lock()
	s.cur.Phase = "idle"
	s.cur.Songs, s.cur.Albums, s.cur.Artists = s.st.CountSongs(), s.st.CountAlbums(), s.st.CountArtists()
	s.mu.Unlock()
}

func isAudio(name string) (string, bool) {
	ext := strings.ToLower(strings.TrimPrefix(filepath.Ext(name), "."))
	_, ok := audioExt[ext]
	return ext, ok
}

func (s *Scanner) count(ctx context.Context, dir string) {
	ents, err := os.ReadDir(dir)
	if err != nil || ctx.Err() != nil {
		return
	}
	for _, e := range ents {
		if strings.HasPrefix(e.Name(), ".") {
			continue
		}
		if e.IsDir() {
			s.count(ctx, filepath.Join(dir, e.Name()))
		} else if _, ok := isAudio(e.Name()); ok {
			s.total.Add(1)
		}
	}
}

type run struct {
	s       *Scanner
	ctx     context.Context
	full    bool
	gen     int64
	mf      int64
	tx      *store.ScanTx
	pending int
	began   time.Time
	artists map[string]int64
	albums  map[[2]string]int64
	changed bool
	m3u     []string
	partial bool               // something could not be read: what was not found may still be there
	seen    map[int64]struct{} // unchanged songs found on disk: kept in memory, not written to the database
}

func (s *Scanner) run(ctx context.Context, full bool) {
	gen := time.Now().UnixNano()
	var m3u []string
	complete := true // every folder was read, so a playlist file that was not found is gone
	for _, r := range s.roots {
		s.count(ctx, r)
	}
	s.setPhase("indexing")
	for i, root := range s.roots {
		if ctx.Err() != nil {
			return
		}
		r := &run{s: s, ctx: ctx, full: full, gen: gen, mf: int64(i + 1),
			artists: map[string]int64{}, albums: map[[2]string]int64{}, seen: map[int64]struct{}{}}
		if err := r.root(root); err != nil {
			log.Printf("scan %s: %v", root, err)
			complete = false
			continue
		}
		if ctx.Err() != nil {
			return // incomplete walk: never delete on a partial pass
		}
		s.setPhase("finalizing")
		s.curFile.Store("")
		n, err := s.st.FinishScan(r.mf, gen, r.changed, r.partial, r.seen)
		if err != nil {
			log.Printf("finish scan: %v", err)
		}
		s.removed.Add(n)
		m3u = append(m3u, r.m3u...)
		if r.partial {
			log.Printf("scan %s: not everything could be read, so nothing is removed from the library", root)
			complete = false
		}
		s.setPhase("indexing")
	}
	if ctx.Err() == nil {
		s.setPhase("playlists")
		s.importPlaylists(m3u, complete)
	}
}

func (r *run) begin() error {
	if r.tx != nil {
		return nil
	}
	tx, err := r.s.st.BeginScan()
	r.tx, r.began = tx, time.Now()
	return err
}

func (r *run) flush(force bool) error {
	if r.tx == nil || (!force && r.pending < 300 && time.Since(r.began) < time.Second) {
		return nil
	}
	err := r.tx.Commit()
	r.tx, r.pending = nil, 0
	if !force {
		time.Sleep(100 * time.Millisecond) // let waiting writers (API, sync) take the lock
	}
	return err
}

func (r *run) root(path string) error {
	if err := r.begin(); err != nil {
		return err
	}
	id, err := r.tx.Folder(r.mf, 0, path, filepath.Base(path), r.gen)
	if err != nil {
		return err
	}
	if err := r.dir(path, id); err != nil {
		if r.tx != nil {
			r.tx.Rollback()
			r.tx = nil
		}
		return err
	}
	return r.flush(true)
}

func findCover(ents []os.DirEntry) string {
	best, rank := "", 1<<30
	for _, e := range ents {
		if e.IsDir() {
			continue
		}
		n := strings.ToLower(e.Name())
		ext := filepath.Ext(n)
		base := strings.TrimSuffix(n, ext)
		okExt := false
		for _, x := range coverExts {
			if x == ext {
				okExt = true
			}
		}
		if !okExt {
			continue
		}
		for i, c := range coverNames {
			if base == c && i < rank {
				best, rank = e.Name(), i
			}
		}
	}
	return best
}

func (r *run) dir(dir string, folderID int64) error {
	ents, err := os.ReadDir(dir)
	if err != nil {
		r.s.errs.Add(1)
		if !os.IsNotExist(err) || dir == r.s.roots[r.mf-1] {
			r.partial = true // a folder deleted meanwhile is gone; a bad disk or a missing drive is not
			log.Printf("scan %s: %v", dir, err)
		}
		return nil
	}
	sort.Slice(ents, func(i, j int) bool { return ents[i].Name() < ents[j].Name() })
	cover := findCover(ents)
	touched := map[int64]bool{}
	for _, e := range ents {
		if r.ctx.Err() != nil {
			return r.ctx.Err()
		}
		name := e.Name()
		if strings.HasPrefix(name, ".") {
			continue
		}
		full := filepath.Join(dir, name)
		if e.IsDir() {
			if err := r.begin(); err != nil {
				return err
			}
			id, err := r.tx.Folder(r.mf, folderID, full, name, r.gen)
			if err != nil {
				return err
			}
			if err := r.dir(full, id); err != nil {
				return err
			}
			continue
		}
		ext, ok := isAudio(name)
		if !ok {
			if isPlaylistFile(name) {
				r.m3u = append(r.m3u, full)
			}
			continue
		}
		r.s.curFile.Store(full)
		if err := r.begin(); err != nil {
			return err
		}
		album, err := r.file(full, ext, folderID)
		if err != nil {
			r.s.errs.Add(1)
			r.partial = r.partial || !os.IsNotExist(err)
			log.Printf("scan %s: %v", full, err)
		} else if album > 0 {
			touched[album] = true
		}
		r.s.done.Add(1)
		r.pending++
		if err := r.flush(false); err != nil {
			return err
		}
	}
	if cover != "" && len(touched) > 0 {
		if err := r.begin(); err != nil {
			return err
		}
		cp := filepath.Join(dir, cover)
		for al := range touched {
			if err := r.tx.AlbumCoverPath(al, cp); err != nil {
				return err
			}
			r.s.art.Add(1)
		}
	}
	return nil
}

func atoi(a, _ int) int { return a }

func (r *run) file(path, ext string, folderID int64) (int64, error) {
	fi, err := os.Stat(path)
	if err != nil {
		return 0, err
	}
	id, mt, sz := r.tx.SongState(path)
	if id > 0 && !r.full && mt == fi.ModTime().Unix() && sz == fi.Size() {
		r.s.skipped.Add(1)
		r.seen[id] = struct{}{}
		return 0, r.tx.Touch(id, folderID)
	}
	f, err := os.Open(path)
	if err != nil {
		return 0, err
	}
	defer f.Close()

	rec := &store.SongRec{
		MF: r.mf, FolderID: folderID, Path: path, MTime: fi.ModTime().Unix(), Size: fi.Size(),
		Suffix: ext, Mime: audioExt[ext], Now: time.Now().Unix(), Gen: r.gen,
	}
	if m := mime.TypeByExtension("." + ext); m == "" && rec.Mime == "" {
		rec.Mime = "application/octet-stream"
	}
	title := strings.TrimSuffix(filepath.Base(path), filepath.Ext(path))
	artist, albumArtist, album := "", "", ""
	if md, err := tag.ReadFrom(f); err == nil {
		if t := strings.TrimSpace(md.Title()); t != "" {
			title = t
		}
		artist = strings.TrimSpace(md.Artist())
		albumArtist = strings.TrimSpace(md.AlbumArtist())
		album = strings.TrimSpace(md.Album())
		rec.Genre = strings.TrimSpace(md.Genre())
		rec.Year = md.Year()
		rec.Track = atoi(md.Track())
		rec.Disc = atoi(md.Disc())
		rec.Composer = strings.TrimSpace(md.Composer())
		rec.Comment = strings.TrimSpace(md.Comment())
		rec.HasArt = md.Picture() != nil
	}
	in := probe(f, fi.Size(), ext)
	rec.Duration = int(in.Duration + 0.5)
	rec.Bitrate, rec.SampleRate, rec.Channels, rec.BitDepth = in.Bitrate, in.SampleRate, in.Channels, in.BitDepth

	if artist == "" {
		artist = albumArtist
	}
	if artist == "" {
		artist = "Unknown Artist"
	}
	if albumArtist == "" {
		albumArtist = artist
	}
	if album == "" {
		album = filepath.Base(filepath.Dir(path))
	}
	rec.Title = title
	rec.Search = store.Fold(title + " " + artist + " " + album)

	if rec.ArtistID, err = r.artist(artist); err != nil {
		return 0, err
	}
	aaID := rec.ArtistID
	if albumArtist != artist {
		if aaID, err = r.artist(albumArtist); err != nil {
			return 0, err
		}
	}
	key := [2]string{store.Fold(albumArtist), store.Fold(album)}
	alID, ok := r.albums[key]
	if !ok {
		if alID, err = r.tx.Album(aaID, r.mf, album, rec.Now); err != nil {
			return 0, err
		}
		if len(r.albums) > 20000 {
			r.albums = map[[2]string]int64{}
		}
		r.albums[key] = alID
	}
	rec.AlbumID = alID
	if _, err = r.tx.UpsertSong(rec); err != nil {
		return 0, err
	}
	r.changed = true
	if id > 0 {
		r.s.updated.Add(1)
	} else {
		r.s.added.Add(1)
	}
	return alID, nil
}

func (r *run) artist(name string) (int64, error) {
	k := store.Fold(name)
	if id, ok := r.artists[k]; ok {
		return id, nil
	}
	id, err := r.tx.Artist(name)
	if err != nil {
		return 0, err
	}
	if len(r.artists) > 20000 {
		r.artists = map[string]int64{}
	}
	r.artists[k] = id
	return id, nil
}

// Stop cancels a running scan. Work already committed stays; nothing is deleted on a partial pass.
func (s *Scanner) Stop() bool {
	if c := s.cancel.Load(); c != nil && s.running.Load() {
		(*c)()
		return true
	}
	return false
}
