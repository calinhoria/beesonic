package api

import (
	"crypto/sha256"
	"database/sql"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"beesonic/internal/store"
)

func TestOfflineCatalog(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	for _, name := range []string{"alice", "bob"} {
		if _, err := st.CreateUser(name, "fixture-password", "", false); err != nil {
			t.Fatal(err)
		}
	}
	exec := func(statement string) {
		t.Helper()
		if _, err := st.DB.Exec(statement); err != nil {
			t.Fatal(err)
		}
	}
	exec(`INSERT INTO artists(id,name,album_count) VALUES(1,'Ștefan',1)`)
	exec(`INSERT INTO albums(id,artist_id,name,song_count,created) VALUES(1,1,'Album',1,0)`)
	exec(`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,created)
VALUES(1,0,1,1,'/private/fixture.mp3',0,12,'Song',0)`)
	exec(`INSERT INTO playlists(id,name,owner_id,public,created,changed) VALUES(1,'Alice’s playlist',1,0,0,0),(2,'Bob’s playlist',2,0,0,0),(3,'Public',2,1,0,0)`)
	exec(`INSERT INTO playlist_songs(playlist_id,pos,song_id) VALUES(1,0,1),(1,1,1)`)
	if err := st.SetStar(1, "song", 1, true); err != nil {
		t.Fatal(err)
	}
	s := New(st, nil, nil, nil, t.TempDir())

	get := func(user, password, etag string) *httptest.ResponseRecorder {
		t.Helper()
		q := url.Values{"f": {"json"}, "u": {user}, "p": {password}}
		request := httptest.NewRequest(http.MethodGet, "/rest/offlineCatalog?"+q.Encode(), nil)
		request.Header.Set("If-None-Match", etag)
		w := httptest.NewRecorder()
		s.ServeHTTP(w, request)
		return w
	}
	open := func(w *httptest.ResponseRecorder) *sql.DB {
		t.Helper()
		if w.Code != http.StatusOK || w.Header().Get("Content-Type") != "application/vnd.sqlite3" {
			t.Fatalf("download status=%d type=%q", w.Code, w.Header().Get("Content-Type"))
		}
		if w.Header().Get("ETag") != fmt.Sprintf(`"%x"`, sha256.Sum256(w.Body.Bytes())) {
			t.Fatal("ETag does not match the file")
		}
		p := filepath.Join(t.TempDir(), "catalog.db")
		if err := os.WriteFile(p, w.Body.Bytes(), 0600); err != nil {
			t.Fatal(err)
		}
		db, err := sql.Open("sqlite", p)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { db.Close() })
		return db
	}
	check := func(db *sql.DB, query string, expected int) {
		t.Helper()
		var got int
		if err := db.QueryRow(query).Scan(&got); err != nil || got != expected {
			t.Fatalf("%s: got %d, want %d, err=%v", query, got, expected, err)
		}
	}

	if unauthenticated := get("alice", "wrong", ""); unauthenticated.Header().Get("Content-Type") == "application/vnd.sqlite3" {
		t.Fatal("unauthenticated request received a database")
	}
	first := get("alice", "fixture-password", "")
	db := open(first)
	tag := first.Header().Get("ETag")
	check(db, "PRAGMA user_version", 1)
	check(db, "SELECT count(*) FROM songs WHERE instr(search, 'ștefan') > 0", 1)
	check(db, "SELECT count(*) FROM playlists WHERE id IN (1,3)", 2)
	check(db, "SELECT count(*) FROM playlists WHERE id=2", 0)
	check(db, "SELECT count(*) FROM playlist_songs WHERE playlist=1", 2)
	check(db, "SELECT count(*) FROM liked", 1)
	check(db, "SELECT count(*) FROM sqlite_master WHERE name IN ('users','annotations','settings','play_queue')", 0)
	var song string
	if err := db.QueryRow("SELECT data FROM songs WHERE id=1").Scan(&song); err != nil || strings.Contains(song, "/private/") {
		t.Fatalf("song exposed a filesystem path or was missing: %s (%v)", song, err)
	}

	cached := &s.catalog.data[0]
	if err := st.RecordPlay(1, 1, 123); err != nil {
		t.Fatal(err)
	}
	same := get("alice", "fixture-password", tag)
	if same.Code != http.StatusNotModified || same.Body.Len() != 0 || cached != &s.catalog.data[0] {
		t.Fatal("unchanged catalog was downloaded or rebuilt after a play")
	}
	bob := open(get("bob", "fixture-password", tag))
	check(bob, "SELECT count(*) FROM playlists WHERE id IN (2,3)", 2)
	check(bob, "SELECT count(*) FROM playlists WHERE id=1", 0)
	check(bob, "SELECT count(*) FROM liked", 0)

	// A process restart can rebuild the cache, but produces the same file for the same catalog.
	s = New(st, nil, nil, nil, s.CacheDir)
	if unchanged := get("alice", "fixture-password", tag); unchanged.Code != http.StatusNotModified {
		t.Fatal("unchanged data produced a different ETag after restart")
	}
	exec(`UPDATE songs SET title='Edited' WHERE id=1`)
	st.OnCatalogChange()
	edited := get("alice", "fixture-password", tag)
	check(open(edited), "SELECT count(*) FROM songs WHERE title='Edited'", 1)
	if err := st.DeleteSong(1); err != nil {
		t.Fatal(err)
	}
	removed := open(get("alice", "fixture-password", edited.Header().Get("ETag")))
	check(removed, "SELECT count(*) FROM songs", 0)
	check(removed, "SELECT count(*) FROM playlist_songs", 0)
}

func TestRemoveLegacyCatalogRevision(t *testing.T) {
	dir := t.TempDir()
	st, err := store.Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := st.DB.Exec(`CREATE TABLE offline_catalog_revision(id INTEGER PRIMARY KEY, revision INTEGER);
CREATE TRIGGER offline_catalog_songs_insert AFTER INSERT ON songs
BEGIN UPDATE offline_catalog_revision SET revision=revision+1; END`); err != nil {
		t.Fatal(err)
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	st, err = store.Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	var count int
	if err := st.DB.QueryRow(`SELECT count(*) FROM sqlite_schema WHERE name IN ('offline_catalog_revision','offline_catalog_songs_insert')`).Scan(&count); err != nil || count != 0 {
		t.Fatalf("legacy metadata still present: %d, %v", count, err)
	}
}
