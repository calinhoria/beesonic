package scanner

import (
	"context"
	"os"
	"path/filepath"
	"testing"

	"beesonic/internal/store"
)

// A disk that cannot be read must not empty the library: songs, and the likes on them, go only when their files are gone.
func TestUnreadableFolderKeepsItsSongs(t *testing.T) {
	if os.Getuid() == 0 {
		t.Skip("root reads everything")
	}
	music := t.TempDir()
	dir := filepath.Join(music, "album")
	if err := os.Mkdir(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	for name, text := range map[string]string{"album/a.mp3": "a", "b.mp3": "b", "list.m3u": "b.mp3\n"} {
		if err := os.WriteFile(filepath.Join(music, name), []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if _, err := st.CreateUser("admin", "secret", "", true); err != nil {
		t.Fatal(err)
	}
	s := New(st, []string{music})
	check := func(when string, songs, playlists int) {
		t.Helper()
		s.run(context.Background(), false)
		var n, p int
		if err := st.DB.QueryRow(`SELECT (SELECT count(*) FROM songs), (SELECT count(*) FROM playlists)`).Scan(&n, &p); err != nil {
			t.Fatal(err)
		}
		if n != songs || p != playlists {
			t.Fatalf("%s: %d songs, %d playlists; want %d, %d", when, n, p, songs, playlists)
		}
	}
	check("first", 2, 1)
	if err := os.Chmod(dir, 0); err != nil {
		t.Fatal(err)
	}
	if _, err := os.ReadDir(dir); err == nil {
		_ = os.Chmod(dir, 0o755)
		t.Skip("folders cannot be closed here")
	}
	check("a folder cannot be read", 2, 1)
	_ = os.Chmod(dir, 0o755)
	away := music + "-away"
	if err := os.Rename(music, away); err != nil {
		t.Fatal(err)
	}
	check("the drive is missing", 2, 1)
	if err := os.Rename(away, music); err != nil {
		t.Fatal(err)
	}
	if err := os.RemoveAll(dir); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(filepath.Join(music, "list.m3u")); err != nil {
		t.Fatal(err)
	}
	check("deleted", 1, 0)
}
