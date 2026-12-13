package hub

import (
	"testing"

	"beesonic/internal/store"
)

func TestPrefsAreKeptPerAccount(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	h := New(st)
	r := h.room(1)
	c := &conn{h: h, rm: r, out: make(chan []byte, 8), cancel: func() {}}
	r.conns[c] = struct{}{}
	off := false
	h.command(c, &msg{C: "youtube", On: &off})
	h.command(c, &msg{C: "autodownload", On: &off})
	h.flush(r, true)

	again := New(st)
	if p := again.Prefs(1); !p.NoYoutube || !p.NoAutoDownload {
		t.Fatalf("after a restart: %+v", p)
	}
	if p := again.Prefs(2); p != (Prefs{}) {
		t.Fatalf("another account changed too: %+v", p)
	}
}
