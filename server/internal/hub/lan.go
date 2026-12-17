package hub

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"net"
	"net/http"
	"net/url"
	"slices"
	"strings"
	"sync"
	"sync/atomic"

	"beesonic/internal/store"
)

// Public DNS and the source of a hairpin NAT connection can be different.
// Bind a short-lived LAN challenge to the authenticated WebSocket. The LAN
// endpoint never receives account credentials and never accepts proxy traffic.
type lanChecks struct {
	origin     string
	challenges sync.Map
}
type lanProof struct {
	origin  string
	secret  string
	granted atomic.Bool
	user    int64
}

func (h *Hub) EnableLAN(mux *http.ServeMux, base string) {
	u, err := url.Parse(base)
	if err != nil || !net.ParseIP(u.Hostname()).IsPrivate() || u.User != nil || (u.Scheme != "http" && u.Scheme != "https") {
		return
	}
	h.lan.origin = u.Scheme + "://" + u.Host
	mux.HandleFunc("/lan-check/", h.lan.serve)
}
func (l *lanChecks) serve(w http.ResponseWriter, r *http.Request) {
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	ip := net.ParseIP(host)
	v, ok := l.challenges.Load(strings.TrimPrefix(r.URL.Path, "/lan-check/"))
	if !ok || !ip.IsPrivate() || r.Header.Get("X-Forwarded-For") != "" || r.Header.Get("Forwarded") != "" {
		http.NotFound(w, r)
		return
	}
	proof := v.(*lanProof)
	if origin := r.Header.Get("Origin"); origin != "" {
		if origin != proof.origin {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Access-Control-Allow-Origin", origin)
		w.Header().Set("Access-Control-Allow-Private-Network", "true")
		w.Header().Set("Access-Control-Allow-Methods", "GET")
	}
	w.Header().Set("Cache-Control", "no-store")
	if r.Method == "OPTIONS" {
		w.WriteHeader(204)
		return
	}
	if r.Method != "GET" {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "text/plain")
	_, _ = w.Write([]byte(proof.secret))
}

func (c *conn) local() bool { return c.home || (c.proof != nil && c.proof.granted.Load()) }
func (c *conn) checkLAN(ctx context.Context) {
	id := store.RandHex(20)
	c.h.lan.challenges.Store(id, c.proof)
	defer c.h.lan.challenges.Delete(id)
	b, _ := json.Marshal(map[string]string{"t": "lan", "url": c.h.lan.origin + "/lan-check/" + id})
	c.send(b)
	<-ctx.Done()
}
func (c *conn) verifyLAN(secret string) {
	if c.proof == nil || subtle.ConstantTimeCompare([]byte(c.proof.secret), []byte(secret)) != 1 || c.proof.granted.Swap(true) {
		return
	}
	c.rm.mu.Lock()
	defer c.rm.mu.Unlock()
	c.h.pushDevices(c.rm)
	c.send(c.rm.stateMessage(true))
}

func (h *Hub) CanControlSpeaker(req *http.Request, user int64) bool {
	if h.atHome(req) {
		return true
	}
	value := req.Header.Get("X-BeeSonic-LAN")
	if value == "" {
		return false
	}
	verified := false
	h.lan.challenges.Range(func(_, v any) bool {
		p := v.(*lanProof)
		verified = p.user == user && p.granted.Load() && subtle.ConstantTimeCompare([]byte(p.secret), []byte(value)) == 1
		return !verified
	})
	return verified
}

func internalDevice(d Device) bool { return d.Type == "tv" || d.Type == "speaker" }
func (r *room) internal(id string) bool {
	if id == "" {
		return false
	}
	for c := range r.conns {
		if c.dev.ID == id {
			return internalDevice(c.dev)
		}
	}
	return false
}
func (r *room) stateMessage(local bool) []byte {
	s := r.publicState()
	if !local && r.internal(s.Active) {
		s.Active, s.SpeakerPreset, s.Playing, s.RendererStatus = "", "", false, ""
	}
	b, _ := json.Marshal(map[string]any{"t": "state", "s": s, "now": nowMs()})
	return b
}
func (r *room) broadcastState() {
	home := r.stateMessage(true)
	var away []byte
	for c := range r.conns {
		if c.local() {
			c.send(home)
		} else {
			if away == nil {
				away = r.stateMessage(false)
			}
			c.send(away)
		}
	}
}
func visibleDevices(list []Device, c *conn) []Device {
	return slices.DeleteFunc(slices.Clone(list), func(d Device) bool {
		return !c.local() && internalDevice(d)
	})
}
