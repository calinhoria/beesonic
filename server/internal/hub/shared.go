package hub

// A shared TV (the living room one) is offered to every account at home, in the same Devices list as its own devices.
// Whoever picks it gets it: the server sends the TV a token for that account, the TV reconnects as them, and the
// server hands it their playback.

import (
	"encoding/json"
	"net"
	"net/http"
	"slices"
	"strings"
	"sync"
	"time"

	"beesonic/internal/store"
)

const joinTimeout = 30 * time.Second

// join is somebody's pick of a TV, waiting for the TV to come back as them.
type join struct {
	uid   int64
	play  *bool
	until time.Time
}

type sharing struct {
	mu    sync.Mutex // never held while taking another lock
	tvs   map[string]*conn
	joins map[string]join
}

// shareTV offers a TV to everyone; the same TV's earlier connection, perhaps as somebody else, is closed.
func (h *Hub) shareTV(c *conn) {
	h.share.mu.Lock()
	old := h.share.tvs[c.dev.ID]
	h.share.tvs[c.dev.ID] = c
	h.share.mu.Unlock()
	if old != nil && old != c {
		old.close()
	}
}

func (h *Hub) unshareTV(c *conn) bool {
	h.share.mu.Lock()
	defer h.share.mu.Unlock()
	if h.share.tvs[c.dev.ID] != c {
		return false
	}
	delete(h.share.tvs, c.dev.ID)
	return true
}

// sharedTVs are the offered TVs.
func (h *Hub) sharedTVs() []Device {
	h.share.mu.Lock()
	defer h.share.mu.Unlock()
	out := make([]Device, 0, len(h.share.tvs))
	for _, c := range h.share.tvs {
		d := c.dev
		d.Shared = true
		out = append(out, d)
	}
	slices.SortFunc(out, func(a, b Device) int { return strings.Compare(a.Name+a.ID, b.Name+b.ID) })
	return out
}

// invite handles the pick of a TV that is signed in as somebody else. It reports whether the pick was that.
func (h *Hub) invite(c *conn, id string, play *bool) bool {
	if !c.home || c.user == nil {
		return false
	}
	h.share.mu.Lock()
	tv := h.share.tvs[id]
	if tv == nil || tv.rm.uid == c.rm.uid {
		h.share.mu.Unlock()
		return false
	}
	h.share.joins[id] = join{uid: c.rm.uid, play: play, until: time.Now().Add(joinTimeout)}
	h.share.mu.Unlock()
	b, _ := json.Marshal(map[string]any{"t": "join", "user": c.user.Name, "token": h.st.TVToken(c.user, time.Now().Add(store.TVTokenLife))})
	tv.send(b)
	return true
}

// takeJoin is the pick that brought this TV to this account, if one did.
func (h *Hub) takeJoin(id string, uid int64) (join, bool) {
	h.share.mu.Lock()
	defer h.share.mu.Unlock()
	j, ok := h.share.joins[id]
	if !ok || j.uid != uid {
		return join{}, false
	}
	delete(h.share.joins, id)
	return j, time.Now().Before(j.until)
}

// pushDevicesAll tells every account that the TVs on offer changed. No room may be locked.
func (h *Hub) pushDevicesAll() {
	h.mu.Lock()
	rooms := make([]*room, 0, len(h.rooms))
	for _, r := range h.rooms {
		rooms = append(rooms, r)
	}
	h.mu.Unlock()
	for _, r := range rooms {
		r.mu.Lock()
		h.pushDevices(r)
		r.mu.Unlock()
	}
}

// AtHome reports whether the request comes from the home network.
func (h *Hub) AtHome(req *http.Request) bool { return h.atHome(req) }

// atHome reports whether the request comes from the home network: from a private address, from an IPv6 network this
// machine is on, or from the public address of homeHost, which is how a phone at home looks when it comes in through
// the home's own public name. A proxy on this machine says who the client is.
func (h *Hub) atHome(req *http.Request) bool {
	host, _, err := net.SplitHostPort(req.RemoteAddr)
	if err != nil {
		return false
	}
	ip := net.ParseIP(host)
	if ip != nil && ip.IsLoopback() {
		if f := req.Header.Values("X-Forwarded-For"); len(f) > 0 {
			// The last one is what the proxy saw; anything before it the client could have made up.
			parts := strings.Split(f[len(f)-1], ",")
			ip = net.ParseIP(strings.TrimSpace(parts[len(parts)-1]))
		}
	}
	if ip == nil {
		return false
	}
	if ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
		return true
	}
	if ip.To4() == nil {
		addrs, _ := net.InterfaceAddrs()
		for _, a := range addrs {
			if n, ok := a.(*net.IPNet); ok && n.IP.To4() == nil && n.IP.IsGlobalUnicast() && n.IP.Mask(net.CIDRMask(64, 128)).Equal(ip.Mask(net.CIDRMask(64, 128))) {
				return true
			}
		}
	}
	if h.HomeHost != "" {
		ips, _ := h.lookup(h.HomeHost)
		return slices.ContainsFunc(ips, ip.Equal)
	}
	return false
}
