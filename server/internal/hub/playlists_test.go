package hub

import (
	"strconv"
	"testing"
	"time"

	"beesonic/internal/store"
)

func TestStartingAPlaylistIsNotedForLastPlayed(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	u, err := st.CreateUser("ana", "pw", "", false)
	if err != nil {
		t.Fatal(err)
	}
	a, _ := st.CreatePlaylist(u.ID, "Road trip", nil)
	b, _ := st.CreatePlaylist(u.ID, "Chill", nil)
	h := New(st)
	h.notePlaylist(u.ID, "", "Road trip")                 // by the queue's source name
	h.notePlaylist(u.ID, "playlist:"+itoa(b), "Whatever") // by reference
	h.notePlaylist(u.ID, "", "Not a playlist")
	m, _ := st.PlaylistMarks(u.ID)
	if m[a].LastPlayed == 0 || m[b].LastPlayed == 0 || len(m) != 2 {
		t.Fatalf("marks %+v", m)
	}
	if err := st.SetStar(u.ID, "playlist", b, true); err != nil {
		t.Fatal(err)
	}
	if m, _ := st.PlaylistMarks(u.ID); m[b].Starred < time.Now().Unix()-5 || m[a].Starred != 0 {
		t.Fatalf("stars %+v", m)
	}
}

func itoa(n int64) string { return strconv.FormatInt(n, 10) }
