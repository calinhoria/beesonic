package api

import (
	"beesonic/internal/store"
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestCastTicket(t *testing.T) {
	dir := t.TempDir()
	st, err := store.Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if _, err := st.CreateUser("alice", "fixture-password", "", false); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "fixture.mp3")
	if err := os.WriteFile(path, []byte("abcdef"), 0600); err != nil {
		t.Fatal(err)
	}
	for _, sql := range []string{
		"INSERT INTO artists(id,name,album_count) VALUES(1,'Artist',1)",
		"INSERT INTO albums(id,artist_id,name,song_count,created) VALUES(1,1,'Album',1,0)",
	} {
		if _, err := st.DB.Exec(sql); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := st.DB.Exec("INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,created) VALUES(1,0,1,1,?,0,6,'Song',0)", path); err != nil {
		t.Fatal(err)
	}
	s := New(st, nil, nil, nil, dir)
	get := func(url string) *httptest.ResponseRecorder {
		r := httptest.NewRequest("GET", "/rest/"+url, nil)
		r.Header.Set("Range", "bytes=2-4")
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
		return w
	}
	var result struct {
		Root Response `json:"subsonic-response"`
	}
	w := get("castTicket?f=json&u=alice&p=fixture-password&id=tr_1")
	if err := json.Unmarshal(w.Body.Bytes(), &result); err != nil || result.Root.CastTicket == nil {
		t.Fatal(w.Body.String())
	}
	q := result.Root.CastTicket.Query
	w = get("castStream?" + q)
	if w.Code != 206 || w.Body.String() != "cde" {
		t.Fatalf("%d %s", w.Code, w.Body.String())
	}
	for _, bad := range []string{"", strings.Replace(q, "&id=1", "&id=2", 1), strings.Replace(q, "uid=1", "uid=2", 1), "uid=1&id=1&until=1&sig=" + castSignature(1, 1, 1)} {
		if get("castStream?"+bad).Code != 403 {
			t.Errorf("accepted %s", bad)
		}
	}
}
