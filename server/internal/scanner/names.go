package scanner

import (
	"context"
	"errors"
	"io"
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// A check by name. A folder's list of names is one cheap read, while each file's date and size is a read of its own, spread
// over the disk: asking for 30,000 of them is hard on an SD card. So only files the library does not know are opened.

// StartNew looks for files that came while the server was off. A folder whose own date has not changed since it was
// last listed has nothing added, removed or renamed in it, and is not even listed. Nothing is removed from the library.
func (s *Scanner) StartNew(ctx context.Context) bool {
	return s.start(ctx, func(ctx context.Context) { s.byName(ctx, false) })
}

// StartSweep lists every folder, adds new files and removes songs whose files are gone.
func (s *Scanner) StartSweep(ctx context.Context) bool {
	return s.start(ctx, func(ctx context.Context) { s.byName(ctx, true) })
}

// StartManual is a scan somebody asked for: by name, or with full every file read again.
func (s *Scanner) StartManual(ctx context.Context, full bool) bool {
	if full {
		return s.Start(ctx, true)
	}
	return s.StartSweep(ctx)
}

// newFiles are the unknown songs of one folder.
type newFiles struct {
	dir, cover string
	names      []string
}

type listing struct {
	ctx     context.Context
	sweep   bool
	dates   map[string]int64    // folders as they were last listed
	inside  map[string][]string // the folders in each of them
	known   map[string]int64    // songs in the library by path, loaded when the first folder is listed
	load    func() (map[string]int64, error)
	seen    map[string]int64    // folders found now
	found   map[string]struct{} // known songs found on disk (sweep only)
	fresh   []newFiles
	m3u     []string
	partial bool // something could not be read: what was not found may still be there
}

func (l *listing) fail(dir string, err error) {
	l.partial = true
	log.Printf("check %s: %v", dir, err)
}

func (l *listing) walk(dir string) {
	if l.ctx.Err() != nil {
		return
	}
	fi, err := os.Stat(dir)
	if err != nil {
		if !errors.Is(err, fs.ErrNotExist) || len(l.seen) == 0 {
			l.fail(dir, err) // a folder deleted meanwhile is gone; a bad disk or a missing drive is not
		}
		return
	}
	date := fi.ModTime().UnixNano()
	if old, ok := l.dates[dir]; ok && !l.sweep && old == date {
		l.seen[dir] = date
		for _, d := range l.inside[dir] { // its folders can have changed without changing it
			l.walk(d)
		}
		return
	}
	if l.known == nil {
		if l.known, err = l.load(); err != nil {
			l.known = nil
			l.fail(dir, err)
			return
		}
	}
	// Some disks keep dates in steps of 2 seconds, and the root of a FAT disk has none: such a date proves nothing.
	if age := time.Since(fi.ModTime()); fi.ModTime().Unix() <= 0 || age < 3*time.Second {
		date = 0
	}
	ents, err := os.ReadDir(dir)
	if err != nil {
		l.fail(dir, err)
		return
	}
	l.seen[dir] = date
	n := newFiles{dir: dir}
	for _, e := range ents {
		name := e.Name()
		if strings.HasPrefix(name, ".") {
			continue
		}
		path := filepath.Join(dir, name)
		if e.IsDir() {
			l.walk(path)
		} else if _, ok := isAudio(name); ok {
			if _, ok := l.known[path]; !ok {
				n.names = append(n.names, name)
			} else if l.sweep {
				l.found[path] = struct{}{}
			}
		} else if isPlaylistFile(name) {
			l.m3u = append(l.m3u, path)
		}
	}
	if len(n.names) > 0 {
		n.cover = findCover(ents)
		l.fresh = append(l.fresh, n)
	}
}

func (s *Scanner) byName(ctx context.Context, sweep bool) {
	var m3u []string
	complete, changed := true, false
	for i, root := range s.roots {
		mf := int64(i + 1)
		l := &listing{ctx: ctx, sweep: sweep, dates: s.st.FolderDates(mf), inside: map[string][]string{}, seen: map[string]int64{}, found: map[string]struct{}{},
			load: func() (map[string]int64, error) { return s.st.SongPaths(mf) }}
		for d := range l.dates {
			if d != root {
				l.inside[filepath.Dir(d)] = append(l.inside[filepath.Dir(d)], d)
			}
		}
		l.walk(root)
		if ctx.Err() != nil {
			return
		}
		added := s.addNew(ctx, mf, root, l)
		if ctx.Err() != nil {
			return
		}
		var gone []int64
		if sweep && !l.partial {
			for path, id := range l.known {
				// Hidden names are songs that YouTube and the radio have yet to fetch: they have no file.
				if _, ok := l.found[path]; !ok && !strings.HasPrefix(filepath.Base(path), ".") {
					gone = append(gone, id)
				}
			}
			if len(gone) > 0 && len(l.found) == 0 && added == 0 {
				l.partial = true // an empty folder is what a drive that is not mounted looks like
				log.Printf("check %s: no songs at all, so nothing is removed from the library", root)
				gone = nil
			}
		}
		if added > 0 || len(gone) > 0 {
			if err := s.st.FinishNames(mf, gone); err != nil {
				log.Printf("check %s: %v", root, err)
			} else {
				s.removed.Add(int64(len(gone)))
			}
			changed = true
		}
		if err := s.st.SaveFolderDates(mf, l.dates, l.seen, !l.partial); err != nil {
			log.Printf("check %s: %v", root, err)
		}
		complete = complete && !l.partial
		m3u = append(m3u, l.m3u...)
	}
	s.setPhase("playlists")
	s.curFile.Store("")
	s.importPlaylists(m3u, sweep && complete)
	if a, r := s.added.Load(), s.removed.Load(); changed {
		log.Printf("check: %d songs added, %d removed", a, r)
		if s.OnUpdate != nil {
			s.OnUpdate(s.Status()) // a check can be over before the first tick: the clients still hear that it ran
		}
	}
}

// addNew indexes the unknown files and returns how many it added.
func (s *Scanner) addNew(ctx context.Context, mf int64, root string, l *listing) int {
	if len(l.fresh) == 0 {
		return 0
	}
	for _, n := range l.fresh {
		s.total.Add(int64(len(n.names)))
	}
	s.setPhase("indexing")
	r := &run{s: s, ctx: ctx, gen: time.Now().UnixNano(), mf: mf, artists: map[string]int64{}, albums: map[[2]string]int64{},
		seen: map[int64]struct{}{}}
	added := 0
	folders := map[string]int64{}
	var folder func(dir string) (int64, error)
	folder = func(dir string) (int64, error) {
		if id, ok := folders[dir]; ok {
			return id, nil
		}
		var parent int64
		var err error
		if dir != root {
			if parent, err = folder(filepath.Dir(dir)); err != nil {
				return 0, err
			}
		}
		id, err := r.tx.Folder(mf, parent, dir, filepath.Base(dir), r.gen)
		if err == nil {
			folders[dir] = id
		}
		return id, err
	}
	one := func(n newFiles) error {
		if err := r.begin(); err != nil {
			return err
		}
		id, err := folder(n.dir)
		if err != nil {
			return err
		}
		touched := map[int64]bool{}
		for _, name := range n.names {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			path := filepath.Join(n.dir, name)
			s.curFile.Store(path)
			if err := r.begin(); err != nil {
				return err
			}
			ext, _ := isAudio(name)
			if album, err := r.file(path, ext, id); err != nil {
				s.errs.Add(1)
				l.seen[n.dir] = 0 // looked at again next time
				log.Printf("check %s: %v", path, err)
			} else {
				added++
				if album > 0 {
					touched[album] = true
				}
			}
			s.done.Add(1)
			r.pending++
			if err := r.flush(false); err != nil {
				return err
			}
		}
		if n.cover != "" && len(touched) > 0 {
			if err := r.begin(); err != nil {
				return err
			}
			for al := range touched {
				if err := r.tx.AlbumCoverPath(al, filepath.Join(n.dir, n.cover)); err != nil {
					return err
				}
				s.art.Add(1)
			}
		}
		return r.flush(true)
	}
	for _, n := range l.fresh {
		if err := one(n); err != nil {
			if r.tx != nil {
				_ = r.tx.Rollback()
				r.tx, r.pending = nil, 0
			}
			if ctx.Err() != nil {
				return added
			}
			l.seen[n.dir] = 0
			// Rolled back rows may be in these.
			r.artists, r.albums = map[string]int64{}, map[[2]string]int64{}
			clear(folders)
			log.Printf("check %s: %v", n.dir, err)
		}
	}
	return added
}

// Gone tells that a song's file has been deleted, not that its disk is missing, unmounted or unreadable.
func (s *Scanner) Gone(path string) bool {
	root := ""
	for _, r := range s.roots {
		if strings.HasPrefix(path, r+string(filepath.Separator)) {
			root = r
			break
		}
	}
	if root == "" || strings.HasPrefix(filepath.Base(path), ".") {
		return false
	}
	if _, err := os.Lstat(path); !errors.Is(err, fs.ErrNotExist) {
		return false
	}
	// Deleting the last song leaves an empty folder, but an empty music folder is what an unmounted drive looks like.
	for dir := filepath.Dir(path); ; dir = filepath.Dir(dir) {
		f, err := os.Open(dir)
		if errors.Is(err, fs.ErrNotExist) && dir != root {
			continue
		}
		if err != nil {
			return false
		}
		_, err = f.Readdirnames(1)
		f.Close()
		if errors.Is(err, io.EOF) && dir != root {
			continue
		}
		return err == nil
	}
}
