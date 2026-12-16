package api

import (
	"beesonic/internal/store"
	"net/http"
	"net/url"
	"strconv"
	"sync"
)

// A fresh unguessable path for each load. Range requests stay valid until
// the controller releases the track, including during long pauses.
type OutputStreams struct {
	Server   *Server
	Base     string
	streams  sync.Map
	controls sync.Map
	keys     sync.Map
}
type outputTrack struct{ user, song int64 }

func (s *OutputStreams) Open(user, song int64) (string, string, func(), error) {
	t, err := s.Server.St.Song(user, song)
	if err != nil {
		return "", "", nil, err
	}
	path := "/speaker/" + store.RandHex(24)
	s.streams.Store(path, outputTrack{user, song})
	return s.Base + path, t.Mime, func() { s.streams.Delete(path) }, nil
}
func (s *OutputStreams) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Access-Control-Allow-Headers", "Range")
	w.Header().Set("Cache-Control", "private, no-store")
	if r.Method == "OPTIONS" {
		w.WriteHeader(204)
		return
	}
	if k, ok := s.keys.Load(r.URL.Path); ok {
		k.(*keyTrigger).serve(w, r)
		return
	}
	v, ok := s.streams.Load(r.URL.Path)
	if !ok || (r.Method != "GET" && r.Method != "HEAD") {
		http.NotFound(w, r)
		return
	}
	t := v.(outputTrack)
	u, err := s.Server.St.UserByID(t.user)
	if err != nil || u == nil {
		http.NotFound(w, r)
		return
	}
	r.Form = url.Values{"id": {strconv.FormatInt(t.song, 10)}, "format": {"raw"}}
	if err := s.Server.stream(&Ctx{S: s.Server, W: w, R: r, User: u}, false); err != nil && err != errHandled {
		http.NotFound(w, r)
	}
}
