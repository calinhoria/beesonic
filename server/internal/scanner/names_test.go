package scanner

import (
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"

	"beesonic/internal/store"
)

type library struct {
	*testing.T
	music string
	st    *store.Store
	s     *Scanner
}

func newLibrary(t *testing.T, files ...string) *library {
	l := &library{T: t, music: filepath.Join(t.TempDir(), "music")}
	l.write(files...)
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	if _, err := st.CreateUser("admin", "secret", "", true); err != nil {
		t.Fatal(err)
	}
	l.st, l.s = st, New(st, []string{l.music})
	return l
}

func (l *library) write(files ...string) {
	for _, f := range files {
		p := filepath.Join(l.music, f)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			l.Fatal(err)
		}
		if err := os.WriteFile(p, []byte(f), 0o644); err != nil {
			l.Fatal(err)
		}
	}
}

// settle gives every folder an old date: one of the last seconds is not relied on.
func (l *library) settle(age time.Duration) {
	_ = filepath.WalkDir(l.music, func(p string, d os.DirEntry, err error) error {
		if err == nil && d.IsDir() {
			at := time.Now().Add(-age)
			_ = os.Chtimes(p, at, at)
		}
		return nil
	})
}

func (l *library) check(when string, sweep bool, songs int) {
	l.Helper()
	l.s.byName(context.Background(), sweep)
	if n := l.st.CountSongs(); n != songs {
		l.Fatalf("%s: %d songs, want %d", when, n, songs)
	}
}

func TestCheckByName(t *testing.T) {
	l := newLibrary(t, "a.mp3", "one/b.mp3", "one/deep/c.mp3", "empty/readme.txt")
	l.settle(3 * time.Hour)
	l.check("first", false, 3)

	// A file with an old date is new all the same.
	l.write("one/old.mp3")
	old := time.Now().Add(-1000 * time.Hour)
	_ = os.Chtimes(filepath.Join(l.music, "one/old.mp3"), old, old)
	l.check("a song in a folder whose parent has not changed", false, 4)
	l.write("empty/d.mp3", "two/e.mp3")
	l.check("a song in a folder that had none, and a new folder", false, 6)

	if err := os.Remove(filepath.Join(l.music, "a.mp3")); err != nil {
		t.Fatal(err)
	}
	l.check("start removes nothing", false, 6)
	l.check("the daily check does", true, 5)
	if err := os.RemoveAll(filepath.Join(l.music, "one")); err != nil {
		t.Fatal(err)
	}
	l.check("a folder is gone", true, 2)
	if got := l.st.FolderDates(1); len(got) != 3 {
		t.Fatalf("folders remembered: %v", got)
	}
}

// Nothing is read or written when nothing changed: that is the point of it.
func TestUnchangedFolderIsNotListed(t *testing.T) {
	l := newLibrary(t, "a.mp3", "one/b.mp3")
	l.settle(3 * time.Hour)
	l.check("first", false, 2)
	dates := l.st.FolderDates(1)
	p := &listing{ctx: context.Background(), dates: dates, inside: map[string][]string{l.music: {filepath.Join(l.music, "one")}},
		seen: map[string]int64{}, found: map[string]struct{}{},
		load: func() (map[string]int64, error) { t.Fatal("a folder was listed"); return nil, nil }}
	p.walk(l.music)
	if len(p.seen) != 2 || p.partial {
		t.Fatalf("seen %v, partial %v", p.seen, p.partial)
	}
	var before, after int
	_ = l.st.DB.QueryRow(`SELECT total_changes()`).Scan(&before)
	l.st.DB.SetMaxOpenConns(1)
	_ = l.st.DB.QueryRow(`SELECT total_changes()`).Scan(&before)
	l.check("start", false, 2)
	l.check("daily", true, 2)
	_ = l.st.DB.QueryRow(`SELECT total_changes()`).Scan(&after)
	if after != before {
		t.Fatalf("%d rows written with nothing changed", after-before)
	}
}

func TestMissingDriveKeepsTheLibrary(t *testing.T) {
	l := newLibrary(t, "a.mp3", "one/b.mp3")
	l.check("first", false, 2)
	away := l.music + "-away"
	if err := os.Rename(l.music, away); err != nil {
		t.Fatal(err)
	}
	l.check("the folder is missing", true, 2)
	if err := os.Mkdir(l.music, 0o755); err != nil {
		t.Fatal(err)
	}
	l.check("the drive is not mounted", true, 2)
	if l.s.Gone(filepath.Join(l.music, "one/b.mp3")) || l.s.Gone(filepath.Join(l.music, "a.mp3")) {
		t.Fatal("a song on a drive that is not mounted counts as deleted")
	}
	if err := os.Remove(l.music); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(away, l.music); err != nil {
		t.Fatal(err)
	}
	l.check("back again", true, 2)
}

func TestUnreadableFolderInDailyCheck(t *testing.T) {
	if os.Getuid() == 0 {
		t.Skip("root reads everything")
	}
	l := newLibrary(t, "a.mp3", "one/b.mp3")
	l.check("first", false, 2)
	dir := filepath.Join(l.music, "one")
	_ = os.Chmod(dir, 0)
	defer os.Chmod(dir, 0o755)
	if _, err := os.ReadDir(dir); err == nil {
		t.Skip("folders cannot be closed here")
	}
	_ = os.Remove(filepath.Join(l.music, "a.mp3"))
	l.check("a folder cannot be read", true, 2)
	if l.s.Gone(filepath.Join(dir, "b.mp3")) {
		t.Fatal("a song that cannot be read counts as deleted")
	}
}

func TestSongWhoseFileIsGone(t *testing.T) {
	l := newLibrary(t, "a.mp3", "one/b.mp3", "list.m3u")
	l.check("first", false, 2)
	b := filepath.Join(l.music, "one/b.mp3")
	if l.s.Gone(b) || l.s.Gone("/elsewhere/x.mp3") || l.s.Gone(filepath.Join(l.music, ".yt_abc.mp3")) {
		t.Fatal("not gone")
	}
	id := l.st.SongIDByPath(b)
	if err := os.Remove(b); err != nil {
		t.Fatal(err)
	}
	if !l.s.Gone(b) {
		t.Fatal("the last song of a folder is gone, and leaves the folder empty")
	}
	if err := os.RemoveAll(filepath.Dir(b)); err != nil {
		t.Fatal(err)
	}
	if !l.s.Gone(b) {
		t.Fatal("a deleted album is gone")
	}
	if err := l.st.RemoveSong(id); err != nil {
		t.Fatal(err)
	}
	if n := l.st.CountSongs(); n != 1 || l.st.SongIDByPath(b) != 0 {
		t.Fatalf("%d songs left", n)
	}
}

// A song edited while the server runs is read again.
func TestWatcherReadsAnEditedSong(t *testing.T) {
	l := newLibrary(t, "a.mp3")
	l.check("first", false, 1)
	p := filepath.Join(l.music, "a.mp3")
	if err := os.WriteFile(p, []byte("a longer text"), 0o644); err != nil {
		t.Fatal(err)
	}
	l.s.ingestNew(context.Background(), p)
	if _, _, size := l.st.SongState(p); size != 13 || l.st.CountSongs() != 1 {
		t.Fatalf("size %d, %d songs", size, l.st.CountSongs())
	}
}

// "Scan for changes" finds new and deleted songs without looking at the others.
func TestManualScanIsByName(t *testing.T) {
	l := newLibrary(t, "a.mp3", "one/b.mp3")
	l.check("first", false, 2)
	if err := os.Rename(filepath.Join(l.music, "one/b.mp3"), filepath.Join(l.music, "one/c.mp3")); err != nil {
		t.Fatal(err)
	}
	if !l.s.StartManual(t.Context(), false) {
		t.Fatal("not started")
	}
	for l.s.running.Load() {
		time.Sleep(5 * time.Millisecond)
	}
	if l.st.CountSongs() != 2 || l.st.SongIDByPath(filepath.Join(l.music, "one/c.mp3")) == 0 {
		t.Fatal("a renamed song was not followed")
	}
	if st := l.s.Status(); st.Total != 1 {
		t.Fatalf("%d files opened, not 1", st.Total)
	}
}
