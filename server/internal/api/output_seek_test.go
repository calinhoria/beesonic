package api

import (
	"beesonic/internal/store"
	"bytes"
	"net/http/httptest"
	"os"
	"testing"
)

func TestSpeakerStreamOrigin(t *testing.T) {
	dir := t.TempDir()
	st, err := store.Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	u, err := st.CreateUser("listener", "test-password", "", false)
	if err != nil {
		t.Fatal(err)
	}
	// MPEG-1 Layer III at 48 kHz, alternating 128 and 160 kbps.
	// Each frame lasts 24 ms, regardless of its byte length.
	data := id3v23("Original", "", "", nil)
	var start int
	for i := -1; i < 100; i++ {
		frame := make([]byte, 384)
		frame[2] = 0x94
		if i%2 == 1 {
			frame = make([]byte, 480)
			frame[2] = 0xa4
		}
		frame[0], frame[1] = 0xff, 0xfb
		if i == -1 {
			copy(frame[36:], "Xing")
		}
		if i == 50 {
			start = len(data)
		}
		frame[100] = byte(i)
		data = append(data, frame...)
	}
	path := dir + "/song.mp3"
	if err := os.WriteFile(path, data, 0600); err != nil {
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
	if _, err := st.DB.Exec("INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,created,duration,mime) VALUES(1,0,1,1,?,0,?,'Song',0,2,'audio/mpeg')", path, len(data)); err != nil {
		t.Fatal(err)
	}
	streams := OutputStreams{Server: New(st, nil, nil, nil, dir)}
	track, release, origin, err := streams.OpenAt(u.ID, 1, 1200)
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	w := httptest.NewRecorder()
	streams.ServeHTTP(w, httptest.NewRequest("GET", track.URL, nil))
	body := w.Body.Bytes()
	if origin != 1200 || w.Code != 200 || !bytes.Equal(body[id3Size(bytes.NewReader(body)):], data[start:]) {
		t.Fatalf("wrong stream at %d ms, status %d, bytes %d", origin, w.Code, len(body))
	}
	req := httptest.NewRequest("GET", track.URL, nil)
	req.Header.Set("Range", "bytes=-512")
	w = httptest.NewRecorder()
	streams.ServeHTTP(w, req)
	if w.Code != 206 || !bytes.Equal(w.Body.Bytes(), data[len(data)-512:]) {
		t.Fatal("range does not match sliced stream")
	}
}
