package hub

import (
	"reflect"
	"testing"

	"beesonic/internal/store"
)

func TestPrefsAreKeptPerAccount(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	if _, err := st.CreateUser("ann", "secret", "", false); err != nil { // account 1
		t.Fatal(err)
	}
	h := New(st)
	r := h.room(1)
	c := &conn{h: h, rm: r, out: make(chan []byte, 8), cancel: func() {}}
	r.conns[c] = struct{}{}
	off := false
	h.command(c, &msg{C: "youtube", On: &off})
	h.command(c, &msg{C: "autodownload", On: &off})
	on := true
	h.command(c, &msg{C: "hidedevice", Device: "speaker-dlna-x", On: &on})
	h.command(c, &msg{C: "hidedevice", Device: "tv1", On: &on})
	h.command(c, &msg{C: "hidedevice", Device: "tv1", On: &off}) // shown again
	h.flush(r, true)

	again := New(st)
	if p := again.Prefs(1); !p.NoYoutube || !p.NoAutoDownload || !reflect.DeepEqual(p.HiddenDevices, []string{"speaker-dlna-x"}) {
		t.Fatalf("after a restart: %+v", p)
	}
	if p := again.Prefs(2); !reflect.DeepEqual(p, Prefs{}) {
		t.Fatalf("another account changed too: %+v", p)
	}
}
