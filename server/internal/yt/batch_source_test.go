package yt

import (
	"path/filepath"
	"testing"

	"beesonic/internal/store"
)

// "Download all" is a batch without a playlist; asking to add the playlist while it runs turns it into one with it.
func TestDownloadAllThenAddToLibrary(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	it := store.DLItem{Kind: "batch", YTID: "PL1", Title: "List", Source: SourceSongs}
	if err := st.DLAdd(&it, []store.DLTrack{{YTID: "aaaaaaaaaaa"}}, false); err != nil {
		t.Fatal(err)
	}
	m := &Manager{st: st}
	for _, step := range []struct{ ask, want string }{{SourceSongs, SourceSongs}, {"playlist", "playlist"}, {SourceSongs, "playlist"}} {
		got, err := m.AddBatch("PL1", nil, Who{Source: step.ask})
		if err != nil || got.ID != it.ID || got.Source != step.want {
			t.Fatalf("asking %q: got item %d source %q err %v", step.ask, got.ID, got.Source, err)
		}
	}
}
