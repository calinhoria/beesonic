package ui

import (
	"encoding/json"
	"fmt"
	"net/http"
	"runtime"
	"sort"
	"strconv"
	"strings"

	"beesonic/internal/store"
)

const pageSize = 48

func (s *Server) pageRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /{$}", s.auth(s.home))
	mux.HandleFunc("GET /albums", s.auth(s.albums))
	mux.HandleFunc("GET /album/{id}", s.auth(s.album))
	mux.HandleFunc("GET /artists", s.auth(s.artists))
	mux.HandleFunc("GET /artist/{id}", s.auth(s.artist))
	mux.HandleFunc("GET /songs", s.auth(s.songs))
	mux.HandleFunc("GET /starred", s.auth(s.starred))
	mux.HandleFunc("GET /downloads", s.auth(s.downloads))
	mux.HandleFunc("GET /search", s.auth(func(w http.ResponseWriter, r *http.Request, _ *store.User) {
		http.Redirect(w, r, "/", http.StatusSeeOther)
	}))
	mux.HandleFunc("GET /playlists", s.auth(s.playlists))
	mux.HandleFunc("GET /playlist/{id}", s.auth(s.playlist))
	mux.HandleFunc("GET /settings", s.auth(s.settings))
	mux.HandleFunc("GET /ui/queue", s.auth(s.queue))
	mux.HandleFunc("GET /ui/ids", s.auth(s.ids))
	mux.HandleFunc("GET /ui/quick", s.auth(s.quick))
	mux.HandleFunc("GET /ui/playlist-menu", s.auth(s.playlistMenu))
	s.ytRoutes(mux)

	mux.HandleFunc("POST /ui/star", s.auth(s.star))
	mux.HandleFunc("POST /ui/playlist", s.auth(s.playlistCreate))
	mux.HandleFunc("POST /ui/playlist/{id}/add", s.auth(s.playlistAdd))
	mux.HandleFunc("POST /ui/playlist/{id}/remove", s.auth(s.playlistRemove))
	mux.HandleFunc("DELETE /ui/playlist/{id}", s.auth(s.playlistDelete))
	mux.HandleFunc("POST /ui/scan", s.adminOnly(s.scanStart))
	mux.HandleFunc("POST /ui/scan/stop", s.adminOnly(func(w http.ResponseWriter, r *http.Request, u *store.User) {
		s.scan.Stop()
		w.WriteHeader(http.StatusNoContent)
	}))
	mux.HandleFunc("GET /ui/scan", s.auth(s.scanWidget))
	mux.HandleFunc("POST /ui/password", s.auth(s.password))
	mux.HandleFunc("POST /ui/radio-country", s.adminOnly(s.radioCountry))
	mux.HandleFunc("POST /ui/apikey", s.auth(s.apiKey))
	mux.HandleFunc("POST /ui/users", s.adminOnly(s.userCreate))
	mux.HandleFunc("DELETE /ui/users/{id}", s.adminOnly(s.userDelete))
	mux.HandleFunc("POST /ui/speakers/{id}", s.adminOnly(func(w http.ResponseWriter, r *http.Request, u *store.User) {
		if err := s.hub.HideSpeaker(r.PathValue("id"), r.FormValue("hide") == "1"); err != nil {
			http.Error(w, err.Error(), 400)
			return
		}
		w.Header().Set("HX-Refresh", "true")
	}))
	mux.HandleFunc("DELETE /ui/tvs/{device}", s.adminOnly(func(w http.ResponseWriter, r *http.Request, u *store.User) {
		if err := s.st.ForgetTV(r.PathValue("device")); err != nil {
			http.Error(w, err.Error(), 500)
			return
		}
		w.Header().Set("HX-Refresh", "true")
	}))
}

func (s *Server) pg(u *store.User, nav, title string, data any) *Page {
	return &Page{User: u, Nav: nav, Title: title, Data: data}
}

func pathID(r *http.Request) int64 {
	n, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	return n
}

// ---- home ----

func (s *Server) home(w http.ResponseWriter, r *http.Request, u *store.User) {
	s.api.InitRadioCountry(r)
	secs := s.api.HomeSections(u.ID)
	empty := true
	for _, sec := range secs {
		if sec.Kind != "yt" {
			empty = false
		}
	}
	s.render(w, r, "home", s.pg(u, "home", "Home", map[string]any{"Sections": secs, "Empty": empty && len(secs) == 0}))
}

// ---- albums ----

var albumSorts = []struct{ Key, Label, Type string }{
	{"newest", "Newest", "newest"}, {"name", "A–Z", "alphabeticalByName"}, {"artist", "Artist", "alphabeticalByArtist"},
	{"recent", "Recently played", "recent"}, {"frequent", "Most played", "frequent"}, {"random", "Shuffle", "random"},
	{"starred", "Starred", "starred"},
}

func (s *Server) albums(w http.ResponseWriter, r *http.Request, u *store.User) {
	q := r.URL.Query()
	sort := q.Get("sort")
	typ := "newest"
	for _, o := range albumSorts {
		if o.Key == sort {
			typ = o.Type
		}
	}
	if sort == "" {
		sort = "newest"
	}
	page := max(qInt(r, "page", 0), 0)
	genre := q.Get("genre")
	list, _ := s.st.AlbumList(u.ID, store.AlbumFilter{Type: typ, Genre: genre}, pageSize+1, page*pageSize)
	more := len(list) > pageSize
	if more {
		list = list[:pageSize]
	}
	next := ""
	if more && typ != "random" {
		qq := q
		qq.Set("page", strconv.Itoa(page+1))
		next = "/albums?" + qq.Encode()
	}
	data := map[string]any{"Albums": list, "Next": next, "Sort": sort, "Sorts": albumSorts, "Genre": genre}
	if page > 0 && r.Header.Get("HX-Request") == "true" {
		s.frag(w, "albumgrid-more", data)
		return
	}
	data["Genres"], _ = s.st.Genres()
	s.render(w, r, "albums", s.pg(u, "albums", "Albums", data))
}

func (s *Server) album(w http.ResponseWriter, r *http.Request, u *store.User) {
	a, err := s.st.Album(u.ID, pathID(r))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	songs, _ := s.st.SongsByAlbum(u.ID, a.ID)
	discs := 0
	for _, sg := range songs {
		discs = max(discs, sg.Disc)
	}
	s.render(w, r, "album", s.pg(u, "albums", a.Name, map[string]any{"Album": a, "Songs": songs, "MultiDisc": discs > 1}))
}

// ---- artists ----

func (s *Server) artists(w http.ResponseWriter, r *http.Request, u *store.User) {
	page := max(qInt(r, "page", 0), 0)
	list, _ := s.st.ListArtists(u.ID, "", pageSize+1, page*pageSize)
	more := len(list) > pageSize
	if more {
		list = list[:pageSize]
	}
	next := ""
	if more {
		next = "/artists?page=" + strconv.Itoa(page+1)
	}
	data := map[string]any{"Artists": list, "Next": next}
	if page > 0 && r.Header.Get("HX-Request") == "true" {
		s.frag(w, "artistgrid-more", data)
		return
	}
	s.render(w, r, "artists", s.pg(u, "artists", "Artists", data))
}

func (s *Server) artist(w http.ResponseWriter, r *http.Request, u *store.User) {
	a, err := s.st.Artist(u.ID, pathID(r))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	albums, _ := s.st.AlbumsByArtist(u.ID, a.ID)
	top, _ := s.st.SongsByArtist(u.ID, a.ID, 5)
	s.render(w, r, "artist", s.pg(u, "artists", a.Name, map[string]any{"Artist": a, "Albums": albums, "Top": top}))
}

// ---- songs ----

var songSorts = []struct{ Key, Label string }{{"title", "A–Z"}, {"recent", "Newest"}, {"starred", "Starred"}, {"random", "Shuffle"}}

func (s *Server) songs(w http.ResponseWriter, r *http.Request, u *store.User) {
	q := r.URL.Query()
	sort := q.Get("sort")
	if sort == "" {
		sort = "title"
	}
	page := max(qInt(r, "page", 0), 0)
	f := store.SongFilter{Sort: sort, Genre: q.Get("genre"), Starred: sort == "starred"}
	list, _ := s.st.FilterSongs(u.ID, f, 101, page*100)
	more := len(list) > 100
	if more {
		list = list[:100]
	}
	next := ""
	if more && sort != "random" {
		qq := q
		qq.Set("page", strconv.Itoa(page+1))
		next = "/songs?" + qq.Encode()
	}
	data := map[string]any{"Songs": list, "Next": next, "Sort": sort, "Sorts": songSorts, "Offset": page * 100}
	if page > 0 && r.Header.Get("HX-Request") == "true" {
		s.frag(w, "songrows-more", data)
		return
	}
	s.render(w, r, "songs", s.pg(u, "songs", "Songs", data))
}

func (s *Server) starred(w http.ResponseWriter, r *http.Request, u *store.User) {
	songs, _ := s.st.StarredSongs(u.ID)
	albums, _ := s.st.StarredAlbums(u.ID)
	artists, _ := s.st.StarredArtists(u.ID)
	s.render(w, r, "starred", s.pg(u, "starred", "Starred", map[string]any{"Songs": songs, "Albums": albums, "Artists": artists}))
}

// downloads shows the YouTube download log: running jobs (live over the WebSocket) and finished ones, 50 per page.
func (s *Server) downloads(w http.ResponseWriter, r *http.Request, u *store.User) {
	page := max(qInt(r, "page", 0), 0)
	done, total, _ := s.api.YTDownloads(false, page*50, 50)
	next := ""
	if (page+1)*50 < total {
		next = "/downloads?page=" + strconv.Itoa(page+1)
	}
	data := map[string]any{"Done": done, "Total": total, "Next": next, "Admin": u.Admin}
	if page > 0 && r.Header.Get("HX-Request") == "true" {
		s.frag(w, "dlrows-more", data)
		return
	}
	data["Active"], _, _ = s.api.YTDownloads(true, 0, 200)
	data["Parallel"] = s.api.YTParallel()
	data["Backend"], data["Backends"] = s.api.YTBackend(), s.api.YTBackends()
	s.render(w, r, "downloads", s.pg(u, "downloads", "Downloads", data))
}

// dlTracks is the song list of one download item (a playlist batch, expanded).
func (s *Server) dlTracks(w http.ResponseWriter, r *http.Request, u *store.User) {
	ts, _ := s.st.DLTracks(int64(qInt(r, "id", 0)))
	s.frag(w, "dltracks", ts)
}

// quickLimits is how many of each kind the palette shows: a few of each, or more of the one kind asked for
// (songs, playlists, albums, artists) and none of the others.
func quickLimits(kind string) (songs, playlists, albums, artists int) {
	switch kind {
	case "songs":
		return 30, 0, 0, 0
	case "playlists":
		return 0, 30, 0, 0
	case "albums":
		return 0, 0, 30, 0
	case "artists":
		return 0, 0, 0, 30
	}
	return 6, 4, 4, 4
}

// quick feeds the Ctrl/Cmd+K palette: a few of each kind, compact rows. With nothing typed it shows the
// account's recent searches.
func (s *Server) quick(w http.ResponseWriter, r *http.Request, u *store.User) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	kind := r.URL.Query().Get("kind")
	data := map[string]any{"Q": q, "YTOK": s.api.YTAllowed(u.ID), "Kind": kind}
	src := r.URL.Query().Get("src")
	if q == "" && src != "radio" {
		data["Recent"], _ = s.st.RecentSearches(u.ID)
	}
	switch src {
	case "yt":
		if q != "" && s.api.YTAllowed(u.ID) {
			songs, pls, err := s.api.YTSearch(r.Context(), q)
			if kind != "songs" && kind != "playlists" {
				kind = ""
			}
			nSongs, nLists, _, _ := quickLimits(kind)
			songs, pls = songs[:min(len(songs), nSongs)], pls[:min(len(pls), nLists)]
			data["YSongs"], data["YPlaylists"] = songs, pls
			if err != nil {
				data["Err"] = err.Error()
			}
		}
		s.frag(w, "quickyt", data)
		return
	case "radio":
		s.api.InitRadioCountry(r)
		if q != "" {
			hits, err := s.api.RadioSearch(r.Context(), q)
			data["Radios"] = hits
			if err != nil {
				data["Err"] = err.Error()
			}
		} else {
			data["Radios"] = s.api.RadioPopular(r.Context())
		}
		s.frag(w, "quickradio", data)
		return
	}
	if q != "" {
		nSongs, nLists, nAlbums, nArtists := quickLimits(kind)
		if nSongs > 0 {
			data["Songs"], _ = s.st.FilterSongs(u.ID, store.SongFilter{Query: q}, nSongs, 0)
		}
		if nAlbums > 0 {
			data["Albums"], _ = s.st.AlbumList(u.ID, store.AlbumFilter{Query: q}, nAlbums, 0)
		}
		if nArtists > 0 {
			data["Artists"], _ = s.st.ListArtists(u.ID, q, nArtists, 0)
		}
		var pls []*store.Playlist
		if nLists > 0 {
			all, _ := s.st.Playlists(u.ID)
			lq := strings.ToLower(q)
			for _, p := range all {
				if strings.Contains(strings.ToLower(p.Name), lq) && len(pls) < nLists {
					pls = append(pls, p)
				}
			}
		}
		data["Playlists"] = pls
	}
	s.frag(w, "quickresults", data)
}

// ---- playlists ----

var playlistSorts = []struct{ Key, Label string }{{"added", "Added"}, {"updated", "Updated"}, {"name", "A–Z"}, {"songs", "Most songs"}}

func (s *Server) playlists(w http.ResponseWriter, r *http.Request, u *store.User) {
	l, _ := s.st.Playlists(u.ID)
	sortKey := r.URL.Query().Get("sort")
	switch sortKey {
	case "updated":
		sort.SliceStable(l, func(i, j int) bool { return l[i].Changed > l[j].Changed })
	case "name":
		sort.SliceStable(l, func(i, j int) bool { return strings.ToLower(l[i].Name) < strings.ToLower(l[j].Name) })
	case "songs":
		sort.SliceStable(l, func(i, j int) bool { return l[i].SongCount > l[j].SongCount })
	default:
		sortKey = "added"
		sort.SliceStable(l, func(i, j int) bool {
			return l[i].Created > l[j].Created || (l[i].Created == l[j].Created && l[i].ID > l[j].ID)
		})
	}
	if r.Header.Get("HX-Target") == "playlist-grid" {
		s.frag(w, "playlistgrid", l)
		return
	}
	s.render(w, r, "playlists", s.pg(u, "playlists", "Playlists", map[string]any{"List": l, "Sort": sortKey, "Sorts": playlistSorts}))
}

func (s *Server) playlist(w http.ResponseWriter, r *http.Request, u *store.User) {
	p, err := s.st.Playlist(u.ID, pathID(r))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	songs, _ := s.st.PlaylistSongs(u.ID, p.ID)
	marks, _ := s.st.PlaylistMarks(u.ID)
	s.render(w, r, "playlist", s.pg(u, "playlists", p.Name, map[string]any{"P": p, "Songs": songs, "Mine": p.OwnerID == u.ID, "Starred": marks[p.ID].Starred}))
}

func (s *Server) playlistMenu(w http.ResponseWriter, r *http.Request, u *store.User) {
	l, _ := s.st.Playlists(u.ID)
	var mine []*store.Playlist
	for _, p := range l {
		if p.OwnerID == u.ID {
			mine = append(mine, p)
		}
	}
	s.frag(w, "playlistmenu", map[string]any{"Playlists": mine, "Songs": r.URL.Query().Get("songs")})
}

func parseIDs(v string) []int64 {
	var out []int64
	for _, p := range strings.Split(v, ",") {
		if n, err := strconv.ParseInt(strings.TrimSpace(p), 10, 64); err == nil {
			out = append(out, n)
		}
	}
	if len(out) > 2000 {
		out = out[:2000]
	}
	return out
}

func (s *Server) playlistCreate(w http.ResponseWriter, r *http.Request, u *store.User) {
	_ = r.ParseForm()
	name := strings.TrimSpace(r.FormValue("name"))
	if name == "" {
		http.Error(w, "name required", 400)
		return
	}
	id, err := s.st.CreatePlaylist(u.ID, name, parseIDs(r.FormValue("songs")))
	if err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	if r.FormValue("songs") != "" {
		w.Header().Set("HX-Trigger", `{"toast":"Added to “`+template_escape(name)+`”"}`)
		w.WriteHeader(http.StatusNoContent)
		return
	}
	w.Header().Set("HX-Redirect", "/playlist/"+strconv.FormatInt(id, 10))
}

func template_escape(s string) string {
	return strings.NewReplacer(`"`, "", `\`, "", "<", "", ">", "").Replace(s)
}

func (s *Server) ownedPlaylist(w http.ResponseWriter, r *http.Request, u *store.User) (int64, bool) {
	id := pathID(r)
	owner, err := s.st.PlaylistOwner(id)
	if err != nil || (owner != u.ID && !u.Admin) {
		http.Error(w, "not found", 404)
		return 0, false
	}
	return id, true
}

func (s *Server) playlistAdd(w http.ResponseWriter, r *http.Request, u *store.User) {
	id, ok := s.ownedPlaylist(w, r, u)
	if !ok {
		return
	}
	_ = r.ParseForm()
	if err := s.st.UpdatePlaylist(id, store.PlaylistEdit{Add: parseIDs(r.FormValue("songs"))}); err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	w.Header().Set("HX-Trigger", `{"toast":"Added to playlist"}`)
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) playlistRemove(w http.ResponseWriter, r *http.Request, u *store.User) {
	id, ok := s.ownedPlaylist(w, r, u)
	if !ok {
		return
	}
	_ = r.ParseForm()
	pos, _ := strconv.Atoi(r.FormValue("pos"))
	if err := s.st.UpdatePlaylist(id, store.PlaylistEdit{RemoveIdx: []int{pos}}); err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	w.Header().Set("HX-Refresh", "true")
}

func (s *Server) playlistDelete(w http.ResponseWriter, r *http.Request, u *store.User) {
	id, ok := s.ownedPlaylist(w, r, u)
	if !ok {
		return
	}
	_ = s.st.DeletePlaylist(id)
	w.Header().Set("HX-Redirect", "/playlists")
}

// ---- star ----

func (s *Server) star(w http.ResponseWriter, r *http.Request, u *store.User) {
	_ = r.ParseForm()
	kind := r.FormValue("kind")
	id, _ := strconv.ParseInt(r.FormValue("id"), 10, 64)
	if kind != "song" && kind != "album" && kind != "artist" && kind != "playlist" || id == 0 {
		http.Error(w, "bad request", 400)
		return
	}
	on := r.FormValue("on") == "1"
	if err := s.st.SetStar(u.ID, kind, id, on); err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	s.frag(w, "starbtn", map[string]any{"Kind": kind, "ID": id, "On": on, "Big": r.FormValue("big") == "1"})
}

// ---- queue ----

func (s *Server) queue(w http.ResponseWriter, r *http.Request, u *store.User) {
	st := s.hub.Session(u.ID, r.FormValue("device"))
	songs, _ := s.st.SongsByIDs(u.ID, st.Queue)
	// SongsByIDs skips missing/duplicated ids poorly for duplicates; rebuild in queue order.
	by := make(map[int64]*store.Song, len(songs))
	for _, sg := range songs {
		by[sg.ID] = sg
	}
	type row struct {
		Idx     int
		Song    *store.Song
		Current bool
	}
	rows := make([]row, 0, len(st.Queue))
	next, left := 0, 0 // the songs after the current one, and their length
	for i, id := range st.Queue {
		if sg, ok := by[id]; ok {
			rows = append(rows, row{i, sg, i == st.Index})
			if i > st.Index {
				next++
				left += int(sg.Duration)
			}
		}
	}
	s.frag(w, "queue", map[string]any{"Rows": rows, "Index": st.Index, "Next": next, "Left": left})
}

// ---- settings & admin ----

func (s *Server) settings(w http.ResponseWriter, r *http.Request, u *store.User) {
	var ms runtime.MemStats
	runtime.ReadMemStats(&ms)
	data := map[string]any{"Roots": s.scan.Roots(), "Host": r.Host, "HeapMB": float64(ms.HeapAlloc) / 1e6,
		"SysMB": float64(ms.Sys-ms.HeapReleased) / 1e6, "Goroutines": runtime.NumGoroutine(), "Conns": s.hub.Connections()}
	data["RadioCountry"] = s.api.RadioCountry()
	data["YT"], data["YTChannel"] = s.api.YTEnabled(), s.api.YTChannel(u.ID)
	if u.Admin {
		data["Users"], _ = s.st.Users()
		data["TVs"] = s.st.TVClaims()
		data["Speakers"] = s.hub.Speakers()
	}
	s.render(w, r, "settings", s.pg(u, "settings", "Settings", data))
}

func (s *Server) scanStart(w http.ResponseWriter, r *http.Request, u *store.User) {
	_ = r.ParseForm()
	s.scan.StartManual(bgCtx, r.FormValue("full") == "1")
	s.frag(w, "scanwidget", s.scan.Status())
}

func (s *Server) scanWidget(w http.ResponseWriter, r *http.Request, u *store.User) {
	s.frag(w, "scanwidget", s.scan.Status())
}

func (s *Server) radioCountry(w http.ResponseWriter, r *http.Request, u *store.User) {
	_ = r.ParseForm()
	msg := "Saved."
	if err := s.api.SetRadioCountry(r.FormValue("country")); err != nil {
		msg = err.Error()
	}
	s.frag(w, "notice", msg)
}

func (s *Server) ytChannel(w http.ResponseWriter, r *http.Request, u *store.User) {
	_ = r.ParseForm()
	in := strings.TrimSpace(r.FormValue("channel"))
	n, err := s.api.SetYTChannel(r.Context(), u.ID, in)
	msg := fmt.Sprintf("Saved. %d public playlists are on Home.", n)
	switch {
	case err != nil:
		msg = err.Error()
	case in == "":
		msg = "Removed."
	case n == 0:
		msg = "Saved, but that channel has no public playlists."
	}
	s.frag(w, "notice", msg)
}

func (s *Server) password(w http.ResponseWriter, r *http.Request, u *store.User) {
	_ = r.ParseForm()
	cur, nw := r.FormValue("current"), r.FormValue("new")
	msg := "Password updated."
	switch {
	case cur != u.Password:
		msg = "Current password is wrong."
	case len(nw) < 6:
		msg = "Use at least 6 characters."
	default:
		if err := s.st.UpdateUser(u.ID, &nw, nil, nil); err != nil {
			msg = err.Error()
		}
	}
	s.frag(w, "notice", msg)
}

func (s *Server) apiKey(w http.ResponseWriter, r *http.Request, u *store.User) {
	k, err := s.st.RotateAPIKey(u.ID)
	if err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	s.frag(w, "apikey", k)
}

func (s *Server) userCreate(w http.ResponseWriter, r *http.Request, u *store.User) {
	_ = r.ParseForm()
	_, err := s.st.CreateUser(r.FormValue("username"), r.FormValue("password"), "", r.FormValue("admin") == "1")
	if err != nil {
		w.Header().Set("HX-Retarget", "#user-notice")
		s.frag(w, "notice", "Could not create user: "+err.Error())
		return
	}
	w.Header().Set("HX-Refresh", "true")
}

func (s *Server) userDelete(w http.ResponseWriter, r *http.Request, u *store.User) {
	id := pathID(r)
	if id == u.ID {
		http.Error(w, "cannot delete yourself", 400)
		return
	}
	if err := s.st.DeleteUser(id); err != nil {
		http.Error(w, err.Error(), 500)
		return
	}
	s.hub.Forget(id)
	w.Header().Set("HX-Refresh", "true")
}

// ids resolves album:/artist:/playlist: references to song ids for "play" buttons.
func (s *Server) ids(w http.ResponseWriter, r *http.Request, u *store.User) {
	kind, idStr, _ := strings.Cut(r.URL.Query().Get("ref"), ":")
	id, _ := strconv.ParseInt(idStr, 10, 64)
	var songs []*store.Song
	name := ""
	switch kind {
	case "album":
		songs, _ = s.st.SongsByAlbum(u.ID, id)
		if a, err := s.st.Album(u.ID, id); err == nil {
			name = a.Name
		}
	case "playlist":
		songs, _ = s.st.PlaylistSongs(u.ID, id)
		if p, err := s.st.Playlist(u.ID, id); err == nil {
			name = p.Name
		}
	case "song":
		if sg, err := s.st.Song(u.ID, id); err == nil {
			songs = []*store.Song{sg}
		}
	case "artist":
		if a, err := s.st.Artist(u.ID, id); err == nil {
			name = a.Name
		}
		albums, _ := s.st.AlbumsByArtist(u.ID, id)
		for i := len(albums) - 1; i >= 0 && len(songs) < 2000; i-- {
			l, _ := s.st.SongsByAlbum(u.ID, albums[i].ID)
			songs = append(songs, l...)
		}
	case "radio":
		ids, idx, nm, err := s.api.RadioPlayQueue(idStr)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadGateway)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Cache-Control", "no-store")
		_ = json.NewEncoder(w).Encode(map[string]any{"ids": ids, "name": nm, "index": idx})
		return
	case "ytpl", "yts":
		ids, idx, nm, err := s.ytIDs(r, u, kind, idStr)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadGateway)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Cache-Control", "no-store")
		_ = json.NewEncoder(w).Encode(map[string]any{"ids": ids, "name": nm, "index": idx})
		return
	default:
		http.Error(w, "bad ref", 400)
		return
	}
	ids := make([]int64, 0, len(songs))
	for _, sg := range songs {
		ids = append(ids, sg.ID)
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	_ = json.NewEncoder(w).Encode(map[string]any{"ids": ids, "name": name})
}
