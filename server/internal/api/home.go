package api

import (
	"context"
	"slices"
	"sort"
	"strconv"

	"beesonic/internal/store"
	"beesonic/internal/yt"
)

// HomeItem is one tile on Home. Kind is "album", "playlist" or "yt" (a YouTube playlist card).
type HomeItem struct {
	Kind     string `json:"kind"`
	ID       string `json:"id"`
	Title    string `json:"title"`
	Subtitle string `json:"subtitle,omitempty"`
	Cover    string `json:"cover,omitempty"` // coverArt id for album/playlist, absolute URL for yt
	Fetched  int64  `json:"fetched,omitempty"`
	Starred  bool   `json:"starred,omitempty"`
}

// HomeSection is one row of Home. Kind is "playlists" (compact tiles), "albums" or "yt".
type HomeSection struct {
	Key   string     `json:"key"`
	Title string     `json:"title"`
	Kind  string     `json:"kind"`
	More  string     `json:"more,omitempty"`
	Items []HomeItem `json:"items"`
	// Playlists only: the same tiles three ways, "fav" (starred, newest star first), "added" (newest first) and
	// "played" (last played first). Items is "added", for apps that show one list.
	Lists map[string][]HomeItem `json:"lists,omitempty"`
}

// HomeSections builds Home for a user; the web UI and getHome (Android) share it so both show the same thing.
func (s *Server) HomeSections(uid int64) []HomeSection {
	var out []HomeSection
	if pls, _ := s.St.Playlists(uid); len(pls) > 0 {
		marks, _ := s.St.PlaylistMarks(uid)
		tiles := func(keep func(*store.Playlist) bool, less func(a, b *store.Playlist) bool, n int) []HomeItem {
			l := slices.Clone(pls)
			if keep != nil {
				l = slices.DeleteFunc(l, func(p *store.Playlist) bool { return !keep(p) })
			}
			sort.SliceStable(l, func(i, j int) bool { return less(l[i], l[j]) })
			items := []HomeItem{}
			for _, p := range l[:min(len(l), n)] {
				id := strconv.FormatInt(p.ID, 10)
				items = append(items, HomeItem{Kind: "playlist", ID: id, Title: p.Name, Cover: "pl_" + id, Starred: marks[p.ID].Starred > 0})
			}
			return items
		}
		added := tiles(nil, func(a, b *store.Playlist) bool { return a.Created > b.Created }, 6)
		sec := HomeSection{Key: "playlists", Kind: "playlists", Items: added, Lists: map[string][]HomeItem{
			"added": added,
			"fav": tiles(func(p *store.Playlist) bool { return marks[p.ID].Starred > 0 },
				func(a, b *store.Playlist) bool { return marks[a.ID].Starred > marks[b.ID].Starred }, 12),
			"played": tiles(func(p *store.Playlist) bool { return marks[p.ID].LastPlayed > 0 },
				func(a, b *store.Playlist) bool { return marks[a.ID].LastPlayed > marks[b.ID].LastPlayed }, 6),
		}}
		out = append(out, sec)
	}
	for _, d := range []struct{ key, title, sort, more string }{
		{"newest", "Recently added", "recent", "/songs"},
		{"played", "Most played", "played", "/songs"},
		{"starred", "Favorite songs", "starred", "/starred"},
	} {
		songs, _ := s.St.FilterSongs(uid, store.SongFilter{Sort: d.sort, Starred: d.sort == "starred", Downloaded: d.sort == "recent"}, 8, 0)
		if len(songs) == 0 {
			continue
		}
		sec := HomeSection{Key: d.key, Title: d.title, Kind: "songs", More: d.more}
		for _, sg := range songs {
			id := strconv.FormatInt(sg.ID, 10)
			sec.Items = append(sec.Items, HomeItem{Kind: "song", ID: id, Title: sg.Title, Subtitle: sg.Artist, Cover: "tr_" + id})
		}
		out = append(out, sec)
	}
	if hits := s.RadioHome(context.Background()); len(hits) > 0 {
		sec := HomeSection{Key: "radio", Title: "Internet Radios", Kind: "radio"}
		for _, h := range hits {
			sec.Items = append(sec.Items, HomeItem{Kind: "radio", ID: h.ID, Title: h.Name, Subtitle: h.Subtitle, Cover: h.Cover})
		}
		out = append(out, sec)
	}
	if s.YTAllowed(uid) {
		cards, _ := s.St.YTCards()
		for _, d := range []struct{ key, title string }{{channelSection(uid), "Your YouTube playlists"}, {"singles", "New singles"}, {"releases", "New albums & EPs"},
			{"charts", "Trending on YouTube Music"}, {"featured", "Featured playlists"}, {"moods", "Moods & moments"}} {
			sec := HomeSection{Key: d.key, Title: d.title, Kind: "yt"}
			for _, c := range cards {
				if c.Section == d.key {
					sec.Items = append(sec.Items, HomeItem{Kind: "yt", ID: c.ID, Title: c.Title, Subtitle: c.Subtitle, Cover: c.Cover, Fetched: c.Fetched})
				}
			}
			if len(sec.Items) > 0 {
				out = append(out, sec)
			}
		}
	}
	return out
}

// YTPlay resolves YouTube tracks (a playlist/card, or one track) into song ids for set_queue.
func (s *Server) YTPlay(ctx context.Context, user int64, playlist string, index int, one *YTOne) (ids []int64, idx int, name string, err error) {
	return s.ytQueue(ctx, user, playlist, index, one, true)
}

// ytQueue gives YouTube tracks their song ids. With fetch the server also downloads the one about to play; without
// it nothing is downloaded, for a client that streams from YouTube itself and only needs ids for the shared queue.
func (s *Server) ytQueue(ctx context.Context, user int64, playlist string, index int, one *YTOne, fetch bool) (ids []int64, idx int, name string, err error) {
	if s.YT == nil {
		return nil, 0, "", &apiErr{0, "YouTube support is not available on this server"}
	}
	prefs := s.prefs(user)
	if prefs.NoYoutube {
		return nil, 0, "", ytOff()
	}
	var tracks = []ytTrack{}
	if playlist != "" {
		p, e := s.ytPlaylist(ctx, playlist)
		if e != nil {
			return nil, 0, "", e
		}
		tracks, name = p.Tracks, p.Title
	} else if one != nil {
		tracks = []ytTrack{{ID: one.ID, Title: one.Title, Artist: one.Artist, Duration: one.Duration, Cover: one.Cover}}
		name = one.Title
		index = 0
	}
	if len(tracks) == 0 {
		return nil, 0, "", &apiErr{70, "empty playlist"}
	}
	if index < 0 || index >= len(tracks) {
		index = 0
	}
	start := index
	if !fetch || prefs.NoAutoDownload {
		start = -1
	}
	ids, err = s.YT.Resolve(tracks, start, yt.Who{User: user, Source: "play"})
	return ids, index, name, err
}

type YTOne struct {
	ID, Title, Artist, Cover string
	Duration                 int
}
