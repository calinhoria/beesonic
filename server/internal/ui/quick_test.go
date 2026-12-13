package ui

import (
	"net/http/httptest"
	"strings"
	"testing"

	"beesonic/internal/api"
	"beesonic/internal/store"
)

func TestQuickShowsRecentSearchesWhenNothingIsTyped(t *testing.T) {
	s := &Server{static: map[string]*asset{}}
	s.loadTemplates()
	for _, frag := range []string{"quickresults", "quickyt"} {
		w := httptest.NewRecorder()
		s.frag(w, frag, map[string]any{"Q": "", "Recent": []string{"daft punk", `a "quote"`}})
		body := w.Body.String()
		if w.Code != 200 || !strings.Contains(body, "Recent searches") || !strings.Contains(body, `data-text="daft punk"`) ||
			!strings.Contains(body, `data-text="a &#34;quote&#34;"`) {
			t.Fatalf("%s: %d %s", frag, w.Code, body)
		}
	}
	w := httptest.NewRecorder()
	s.frag(w, "quickresults", map[string]any{"Q": "zz", "Kind": "albums"})
	if !strings.Contains(w.Body.String(), "No albums match") {
		t.Fatalf("filtered miss: %s", w.Body.String())
	}
}

func TestQuickLimits(t *testing.T) {
	if s, p, a, r := quickLimits("albums"); s != 0 || p != 0 || a == 0 || r != 0 {
		t.Fatal("albums only")
	}
	if s, p, a, r := quickLimits(""); s == 0 || p == 0 || a == 0 || r == 0 {
		t.Fatal("all kinds")
	}
}

func TestQuickResultsHaveActions(t *testing.T) {
	s := &Server{static: map[string]*asset{}}
	s.loadTemplates()
	w := httptest.NewRecorder()
	s.frag(w, "quickresults", map[string]any{"Q": "x",
		"Songs":     []*store.Song{{ID: 7, Title: "Song"}},
		"Playlists": []*store.Playlist{{ID: 8, Name: "List", SongCount: 2}},
		"Albums":    []*store.Album{{ID: 9, Name: "Album"}},
		"Artists":   []*store.Artist{{ID: 10, Name: "Artist"}},
	})
	body := w.Body.String()
	for _, want := range []string{
		`data-mode="next" data-ref="song:7"`, `data-mode="queue" data-ref="song:7"`, `data-action="pl-add" data-id="7"`, `data-action="song-dl" data-id="7"`,
		`data-mode="next" data-ref="playlist:8"`, `data-mode="queue" data-ref="album:9"`, `data-ref="artist:10" data-shuffle="1"`, `data-mode="next" data-ref="artist:10"`,
	} {
		if !strings.Contains(body, want) {
			t.Errorf("missing %s", want)
		}
	}
	if w.Code != 200 {
		t.Fatal(body)
	}
}

func TestHomePlaylistsHaveThreeLists(t *testing.T) {
	s := &Server{static: map[string]*asset{}}
	s.loadTemplates()
	tile := func(id string, fav bool) api.HomeItem {
		return api.HomeItem{Kind: "playlist", ID: id, Title: "P" + id, Cover: "pl_" + id, Starred: fav}
	}
	render := func(lists map[string][]api.HomeItem) string {
		var b strings.Builder
		data := map[string]any{"Data": map[string]any{"Sections": []api.HomeSection{{Key: "playlists", Kind: "playlists", Items: lists["added"], Lists: lists}}}}
		if err := s.pages["home"].ExecuteTemplate(&b, "content", data); err != nil {
			t.Fatal(err)
		}
		return b.String()
	}
	with := render(map[string][]api.HomeItem{"fav": {tile("2", true)}, "added": {tile("1", false), tile("2", true)}, "played": {}})
	for _, want := range []string{`data-plsort="fav" aria-pressed="true"`, `data-pllist="fav">`, `data-pllist="added" hidden`, `data-pllist="played" hidden`,
		`No playlist played yet.`, `data-star-kind="playlist"`} {
		if !strings.Contains(with, want) {
			t.Errorf("with favorites: missing %s", want)
		}
	}
	without := render(map[string][]api.HomeItem{"fav": {}, "added": {tile("1", false)}, "played": {tile("1", false)}})
	for _, want := range []string{`data-plsort="added" aria-pressed="true"`, `data-pllist="added">`, `data-pllist="fav" hidden`, `No favorite playlists yet.`} {
		if !strings.Contains(without, want) {
			t.Errorf("without favorites: missing %s", want)
		}
	}
}

func TestQueueRowsHaveActions(t *testing.T) {
	s := &Server{static: map[string]*asset{}}
	s.loadTemplates()
	type row struct {
		Idx     int
		Song    *store.Song
		Current bool
	}
	w := httptest.NewRecorder()
	s.frag(w, "queue", map[string]any{"Rows": []row{{0, &store.Song{ID: 5, AlbumID: 6, ArtistID: 7, Starred: 1}, true}, {1, &store.Song{ID: 8}, false}}})
	body := w.Body.String()
	for _, want := range []string{`data-action="queue-next" data-idx="1"`, `data-action="queue-remove" data-idx="0"`,
		`data-action="song-menu" data-id="5" data-album="6" data-artist="7" data-starred="1"`} {
		if !strings.Contains(body, want) {
			t.Errorf("missing %s", want)
		}
	}
	if strings.Contains(body, `data-action="queue-next" data-idx="0"`) {
		t.Error("the playing song cannot be played next")
	}
}
