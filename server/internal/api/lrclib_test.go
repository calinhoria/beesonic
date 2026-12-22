package api

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"beesonic/internal/store"
)

// A fake LRCLIB: timed lyrics for one song, 404 for the rest, 503 while busy is set.
func fakeLRCLIB(t *testing.T, busy *atomic.Bool) (*atomic.Int32, func()) {
	var asked atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked.Add(1)
		if !strings.HasPrefix(r.Header.Get("User-Agent"), "BeeSonic/") {
			t.Errorf("user agent %q", r.Header.Get("User-Agent"))
		}
		if busy.Load() {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		q := r.URL.Query()
		if r.URL.Path != "/api/get" || q.Get("artist_name") != "Ana" || q.Get("track_name") != "Song" {
			w.WriteHeader(http.StatusNotFound)
			_, _ = w.Write([]byte(`{"statusCode":404,"name":"TrackNotFound"}`))
			return
		}
		if q.Get("album_name") != "Album" || q.Get("duration") != "200" {
			t.Errorf("query %v", q)
		}
		_, _ = w.Write([]byte(`{"instrumental":false,"plainLyrics":"One\nTwo","syncedLyrics":"[00:01.50] One\n[00:03.00] Two\n"}`))
	}))
	old := lrclibURL
	lrclibURL = srv.URL
	return &asked, func() { lrclibURL = old; srv.Close() }
}

func TestOnlineLyrics(t *testing.T) {
	var busy atomic.Bool
	asked, done := fakeLRCLIB(t, &busy)
	defer done()
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	s := &Server{St: st, OnlineLyrics: true}
	dir := t.TempDir()
	song := &store.Song{Title: "Song", Artist: "Ana", Album: "Album", Duration: 200, Path: filepath.Join(dir, "song.mp3")}

	lines, synced := s.songLyrics(song)
	if !synced || len(lines) != 2 || *lines[0].Start != 1500 || lines[1].Value != "Two" {
		t.Fatalf("lines %+v synced %v", lines, synced)
	}
	// Kept: the same song (in other letters too) is not asked for again.
	again := *song
	again.Artist = "ANA "
	if lines, _ := s.songLyrics(&again); len(lines) != 2 || asked.Load() != 1 {
		t.Fatalf("asked %d times", asked.Load())
	}

	// None found is kept too, until it is old.
	other := &store.Song{Title: "Other", Artist: "Bo", Duration: 100, Path: filepath.Join(dir, "other.mp3")}
	if lines, _ := s.songLyrics(other); len(lines) != 0 {
		t.Fatal(lines)
	}
	s.songLyrics(other)
	if asked.Load() != 2 {
		t.Fatalf("asked %d times", asked.Load())
	}
	if err := st.SaveOnlineLyrics("Bo", "Other", 100, "", time.Now().Add(-lyricsRetry-time.Hour)); err != nil {
		t.Fatal(err)
	}
	s.songLyrics(other)
	if asked.Load() != 3 {
		t.Fatalf("asked %d times", asked.Load())
	}

	// A failure is not kept: asked again next time.
	busy.Store(true)
	third := &store.Song{Title: "Third", Artist: "Cy", Path: filepath.Join(dir, "third.mp3")}
	s.songLyrics(third)
	s.songLyrics(third)
	if asked.Load() != 5 {
		t.Fatalf("asked %d times", asked.Load())
	}
	busy.Store(false)

	// The song's own lyrics come first, and then LRCLIB is not asked.
	own := &store.Song{Title: "Song", Artist: "Ana", Album: "Album", Duration: 200, Path: filepath.Join(dir, "own.mp3")}
	if err := os.WriteFile(filepath.Join(dir, "own.lrc"), []byte("[00:00.10]Mine\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if lines, _ := s.songLyrics(own); len(lines) != 1 || lines[0].Value != "Mine" || asked.Load() != 5 {
		t.Fatalf("lines %+v asked %d", lines, asked.Load())
	}

	// Turned off: nothing is asked.
	s.OnlineLyrics = false
	if lines, _ := s.songLyrics(&store.Song{Title: "New", Artist: "Dee", Path: filepath.Join(dir, "new.mp3")}); len(lines) != 0 || asked.Load() != 5 {
		t.Fatal("asked while off")
	}
}
