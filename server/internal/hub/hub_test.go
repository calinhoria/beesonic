package hub

import (
	"fmt"
	"slices"
	"testing"

	"beesonic/internal/store"
)

func TestRadioMode(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	for i := 1; i <= 200; i++ {
		for _, q := range []struct {
			sql  string
			args []any
		}{
			{`INSERT INTO artists(id,name) VALUES(?,?)`, []any{i, fmt.Sprint("artist ", i)}},
			{`INSERT INTO albums(id,artist_id,name,created) VALUES(?,?,'a',0)`, []any{i, i}},
			{`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(?,1,?,?,?,0,1,?,200,0)`,
				[]any{i, i, i, fmt.Sprintf("/m/%d.mp3", i), fmt.Sprint("song ", i)}},
		} {
			if _, err := st.DB.Exec(q.sql, q.args...); err != nil {
				t.Fatal(err)
			}
		}
	}
	h := New(st)
	r := h.room(1)

	r.s.Queue = []int64{1}
	if h.extend(r); len(r.s.Queue) != 1 {
		t.Fatalf("radio mode off, queue grew to %v", r.s.Queue)
	}
	r.s.Endless = true
	r.s.Repeat = "all"
	if h.extend(r); len(r.s.Queue) != 1 {
		t.Fatalf("repeating, queue grew to %v", r.s.Queue)
	}
	r.s.Repeat = "off"
	if h.extend(r); len(r.s.Queue) != 1+endlessFill {
		t.Fatalf("queue %v, want %d songs ahead", r.s.Queue, endlessFill)
	}
	if h.extend(r); len(r.s.Queue) != 1+endlessFill {
		t.Fatalf("enough ahead, queue grew to %d", len(r.s.Queue))
	}

	// Playing on and on: no end, no repeats close by, a bounded queue.
	r.s.Playing = true
	r.orig = slices.Clone(r.s.Queue) // as when shuffle is on
	heard := []int64{1}
	for range 300 {
		h.advance(r, true)
		if !r.s.Playing {
			t.Fatal("stopped at the end of the queue")
		}
		cur := r.s.Queue[r.s.Index]
		if slices.Contains(heard[max(len(heard)-50, 0):], cur) {
			t.Fatalf("song %d again within 50 songs", cur)
		}
		heard = append(heard, cur)
	}
	if n := len(r.s.Queue); n > endlessPast+endlessFill+1 {
		t.Errorf("queue has %d songs", n)
	}
	if len(r.orig) != len(r.s.Queue) {
		t.Errorf("unshuffled queue has %d songs, queue %d", len(r.orig), len(r.s.Queue))
	}
}
