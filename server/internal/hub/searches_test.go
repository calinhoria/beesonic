package hub

import (
	"encoding/json"
	"fmt"
	"slices"
	"testing"

	"beesonic/internal/store"
)

func TestRecentSearchesAreKeptPerAccountAndSent(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	h := New(st)
	r := h.room(1)
	c := &conn{h: h, rm: r, out: make(chan []byte, 64), cancel: func() {}}
	r.conns[c] = struct{}{}
	for i := range 20 {
		h.command(c, &msg{C: "search", Q: fmt.Sprintf("song %d", i)})
	}
	h.command(c, &msg{C: "search", Q: "  SONG   5 "})
	h.command(c, &msg{C: "search", Q: "x"}) // too short to keep
	h.command(c, &msg{C: "searchDel", Q: "song 19"})

	l, _ := st.RecentSearches(1)
	want := []string{"SONG 5", "song 18", "song 17", "song 16", "song 15", "song 14", "song 13", "song 12", "song 11", "song 10", "song 9", "song 8", "song 7", "song 6"}
	if !slices.Equal(l, want) {
		t.Fatalf("kept %q", l)
	}
	var last []byte
	for len(c.out) > 0 {
		last = <-c.out
	}
	var m struct {
		T string   `json:"t"`
		Q []string `json:"q"`
	}
	if json.Unmarshal(last, &m) != nil || m.T != "searches" || !slices.Equal(m.Q, want) {
		t.Fatalf("sent %s", last)
	}
	if l, _ := st.RecentSearches(2); len(l) != 0 {
		t.Fatalf("another account has %q", l)
	}
	h.command(c, &msg{C: "searchClear"})
	if l, _ := st.RecentSearches(1); len(l) != 0 {
		t.Fatalf("after clear: %q", l)
	}
}
