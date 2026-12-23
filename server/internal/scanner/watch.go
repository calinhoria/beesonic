package scanner

import (
	"context"
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/fsnotify/fsnotify"
)

// Watch adds songs the moment new audio files appear under the music folders, and reads a song again when its file has
// changed. It ignores deletions: the daily check, or playing such a song, takes it out. A file is only read once its
// size has stopped changing (so copies and downloads are complete).
func (s *Scanner) Watch(ctx context.Context) {
	w, err := fsnotify.NewWatcher()
	if err != nil {
		log.Printf("watcher: %v", err)
		return
	}
	defer w.Close()
	add := func(root string) {
		filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
			if err != nil {
				return nil
			}
			if d.IsDir() {
				if p != root && strings.HasPrefix(d.Name(), ".") {
					return filepath.SkipDir
				}
				if err := w.Add(p); err != nil {
					log.Printf("watcher: %s: %v", p, err)
				}
			}
			return nil
		})
	}
	for _, r := range s.roots {
		add(r)
	}
	log.Printf("watcher: watching %d music folder(s) for new files", len(s.roots))

	var mu sync.Mutex
	pending := map[string]*time.Timer{}
	schedule := func(p string) {
		mu.Lock()
		defer mu.Unlock()
		if t, ok := pending[p]; ok {
			t.Reset(3 * time.Second)
			return
		}
		pending[p] = time.AfterFunc(3*time.Second, func() {
			mu.Lock()
			delete(pending, p)
			mu.Unlock()
			s.ingestNew(ctx, p)
		})
	}
	for {
		select {
		case <-ctx.Done():
			return
		case err := <-w.Errors:
			if err != nil {
				log.Printf("watcher: %v", err)
			}
		case e := <-w.Events:
			base := filepath.Base(e.Name)
			if strings.HasPrefix(base, ".") {
				continue
			}
			if e.Op&fsnotify.Create != 0 {
				if fi, err := os.Stat(e.Name); err == nil && fi.IsDir() {
					add(e.Name)
					// files may have landed before the watch was in place
					filepath.WalkDir(e.Name, func(p string, d fs.DirEntry, err error) error {
						if err == nil && !d.IsDir() {
							if _, ok := isAudio(d.Name()); ok {
								schedule(p)
							}
						}
						return nil
					})
					continue
				}
			}
			// a new file shows up as Create, and keeps emitting Write while it is being copied
			if e.Op&(fsnotify.Create|fsnotify.Write) != 0 {
				if _, ok := isAudio(base); ok {
					schedule(e.Name)
				}
			}
		}
	}
}

func (s *Scanner) ingestNew(ctx context.Context, p string) {
	if ctx.Err() != nil {
		return
	}
	fi, err := os.Stat(p)
	if err != nil || fi.IsDir() {
		return
	}
	// wait until the size is stable
	for i := 0; i < 20; i++ {
		time.Sleep(time.Second)
		f2, err := os.Stat(p)
		if err != nil {
			return
		}
		if f2.Size() == fi.Size() {
			break
		}
		fi = f2
	}
	id, mtime, size := s.st.SongState(p)
	if id != 0 && mtime == fi.ModTime().Unix() && size == fi.Size() {
		return
	}
	if _, err := s.Ingest(p, nil); err != nil {
		log.Printf("watcher: %s: %v", filepath.Base(p), err)
		return
	}
	if id != 0 {
		log.Printf("watcher: updated %s", filepath.Base(p))
		return
	}
	log.Printf("watcher: added %s", filepath.Base(p))
}
