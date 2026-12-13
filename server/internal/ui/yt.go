package ui

import (
	"beesonic/internal/api"
	"net/http"
	"strconv"
	"strings"

	"beesonic/internal/store"
)

func (s *Server) ytRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /yt/playlist/{id}", s.auth(s.ytPlaylistPage))
	mux.HandleFunc("POST /ui/yt/refresh", s.auth(s.ytRefresh))
	mux.HandleFunc("POST /ui/yt/channel", s.auth(s.ytChannel))
	mux.HandleFunc("POST /ui/yt/add", s.adminOnly(s.ytAdd))
	mux.HandleFunc("GET /ui/yt/add", s.auth(s.ytAddStatus))
	mux.HandleFunc("GET /ui/dl/tracks", s.auth(s.dlTracks))
}

func (s *Server) ytPlaylistPage(w http.ResponseWriter, r *http.Request, u *store.User) {
	if !s.api.YTAllowed(u.ID) {
		http.Redirect(w, r, "/", http.StatusSeeOther)
		return
	}
	id := r.PathValue("id")
	p, tracks, added, err := s.api.YTPage(r.Context(), id)
	if err != nil {
		http.Error(w, "YouTube: "+err.Error(), http.StatusBadGateway)
		return
	}
	s.render(w, r, "ytplaylist", s.pg(u, "home", p.Title, map[string]any{"ID": id, "P": p, "Tracks": tracks, "Added": added, "Admin": u.Admin, "Adding": s.api.YTProgress(id)}))
}

func (s *Server) ytRefresh(w http.ResponseWriter, r *http.Request, u *store.User) {
	key := r.FormValue("section")
	if err := s.api.RefreshSection(r.Context(), u.ID, key); err != nil {
		http.Error(w, "Could not refresh: "+err.Error(), http.StatusBadGateway)
		return
	}
	for _, sec := range s.api.HomeSections(u.ID) {
		if sec.Key == key {
			s.frag(w, "ytsection", sec)
			return
		}
	}
	http.NotFound(w, r)
}

func (s *Server) ytAdd(w http.ResponseWriter, r *http.Request, u *store.User) {
	id := r.FormValue("id")
	start := s.api.YTAddStart
	if r.FormValue("songs") == "1" {
		start = s.api.YTDownloadAll
	}
	if _, err := start(r.Context(), u.ID, id); err != nil {
		http.Error(w, err.Error(), http.StatusBadGateway)
		return
	}
	s.frag(w, "ytaddstate", map[string]any{"ID": id, "P": s.api.YTProgress(id)})
}

func (s *Server) ytAddStatus(w http.ResponseWriter, r *http.Request, u *store.User) {
	id := r.URL.Query().Get("id")
	s.frag(w, "ytaddstate", map[string]any{"ID": id, "P": s.api.YTProgress(id)})
}

// ytIDs resolves yt refs for the shared play helper: "ytpl:<id>[#index]" (playlist or Home card) and "yts:<videoId>".
func (s *Server) ytIDs(r *http.Request, u *store.User, kind, rest string) (ids []int64, idx int, name string, err error) {
	switch kind {
	case "ytpl":
		pid, sidx, _ := strings.Cut(rest, "#")
		idx, _ = strconv.Atoi(sidx)
		return s.api.YTPlay(r.Context(), u.ID, pid, idx, nil)
	default:
		q := r.URL.Query()
		d, _ := strconv.Atoi(q.Get("duration"))
		return s.api.YTPlay(r.Context(), u.ID, "", 0, &api.YTOne{ID: rest, Title: q.Get("title"), Artist: q.Get("artist"), Cover: q.Get("cover"), Duration: d})
	}
}
