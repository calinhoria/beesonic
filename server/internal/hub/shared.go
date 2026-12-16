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
	outs  map[string]*Output // the speakers, offered to everyone at home (see output.go)
	joins map[string]join
	// asked: the accounts that have asked to take a TV over during the session it is in. An account asks once.
	asked map[string]map[int64]bool
	reqs  map[int64]*takeReq
	next  int64
}

// takeReq is somebody's request to take a TV over, waiting for the account that has it to say yes or no.
type takeReq struct {
	id    int64
	tv    string
	name  string
	from  *conn
	user  *store.User
	uid   int64
	owner int64
	play  *bool
	timer *time.Timer
}

const takeTimeout = 30 * time.Second

// shareTV offers a TV to everyone; the same TV's earlier connection, perhaps as somebody else, is closed.
func (h *Hub) shareTV(c *conn) {
	h.share.mu.Lock()
	old := h.share.tvs[c.dev.ID]
	h.share.tvs[c.dev.ID] = c
	delete(h.share.asked, c.dev.ID) // a new connection is a new session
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
	delete(h.share.asked, c.dev.ID)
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
		if c.user != nil {
			if d.Guest = store.IsGuest(c.user.Name); !d.Guest {
				d.Host = c.user.Name
			}
		}
		// The one playing the session is the one to join: another TV of the same account is only signed in.
		if a := c.rm.activeDev.Load(); a != nil && *a == c.dev.ID {
			d.Active = true
		}
		d.Join = d.Guest || (d.Active && c.rm.allow.Load())
		out = append(out, d)
	}
	slices.SortFunc(out, func(a, b Device) int { return strings.Compare(a.Name+a.ID, b.Name+b.ID) })
	return out
}

// invite handles the pick of a TV that is signed in as somebody else. It reports whether the pick was that.
// A TV that nobody has picked is taken at once; one that an account has is asked for (see requestTake).
func (h *Hub) invite(c *conn, id string, play *bool) bool {
	if !c.local() || c.user == nil {
		return false
	}
	if h.handOver(c.user, c.rm.uid, id, play, true) {
		return true
	}
	// A TV another account has: a plain pick (the web, an older phone app) asks for it, as requesttake does.
	h.share.mu.Lock()
	tv := h.share.tvs[id]
	theirs := tv != nil && tv.user != nil && !store.IsGuest(tv.user.Name) && tv.rm.uid != c.rm.uid
	h.share.mu.Unlock()
	if theirs {
		h.requestTake(c, id, play)
	}
	return theirs
}

// handOver sends the TV to user: it signs in as them and plays what they play. With guestOnly it does so only for a
// TV that is nobody's.
func (h *Hub) handOver(user *store.User, uid int64, id string, play *bool, guestOnly bool) bool {
	h.share.mu.Lock()
	tv := h.share.tvs[id]
	if tv == nil || tv.rm.uid == uid || (guestOnly && (tv.user == nil || !store.IsGuest(tv.user.Name))) {
		h.share.mu.Unlock()
		return false
	}
	h.share.joins[id] = join{uid: uid, play: play, until: time.Now().Add(joinTimeout)}
	h.share.mu.Unlock()
	b, _ := json.Marshal(map[string]any{"t": "join", "user": user.Name, "token": h.st.TVToken(user, time.Now().Add(store.TVTokenLife))})
	tv.send(b)
	return true
}

// requestTake asks the account that has a TV for it. An account asks once in a session, so nobody can be pestered.
func (h *Hub) requestTake(c *conn, id string, play *bool) {
	if !c.local() || c.user == nil || c.part.Load() || c.dev.Type == "tv" {
		return
	}
	h.share.mu.Lock()
	// A TV signed in as an account, or a speaker an account is listening on.
	var name string
	var owner *room
	if tv := h.share.tvs[id]; tv != nil && tv.user != nil && !store.IsGuest(tv.user.Name) {
		name, owner = tv.dev.Name, tv.rm
	} else if o := h.share.outs[id]; o != nil && o.busy() {
		name, owner = o.c.dev.Name, o.holder.Load()
	}
	if owner == nil || owner.uid == c.rm.uid {
		h.share.mu.Unlock()
		return
	}
	speaker := h.share.outs[id] != nil
	if h.share.asked[id][c.user.ID] {
		h.share.mu.Unlock()
		h.takeResult(c, false, name, "asked")
		return
	}
	if h.share.asked[id] == nil {
		h.share.asked[id] = map[int64]bool{}
	}
	h.share.asked[id][c.user.ID] = true
	h.share.next++
	rq := &takeReq{id: h.share.next, tv: id, name: name, from: c, user: c.user, uid: c.rm.uid, owner: owner.uid, play: play}
	h.share.reqs[rq.id] = rq
	h.share.mu.Unlock()

	b, _ := json.Marshal(map[string]any{"t": "takeover", "rid": rq.id, "from": c.user.Name, "tv": name})
	sent := 0
	owner.mu.Lock()
	for o := range owner.conns {
		if !o.part.Load() && !internalDevice(o.dev) { // a person's device, not the TV or a speaker itself
			o.send(b)
			sent++
		}
	}
	owner.mu.Unlock()
	if sent == 0 {
		// Nobody there to answer: that is not a try.
		h.share.mu.Lock()
		delete(h.share.asked[id], c.user.ID)
		h.share.mu.Unlock()
		// A speaker plays in the room for everybody there: with nobody of its holder's on to say no, it is taken.
		h.finishTake(rq.id, speaker, "away")
		return
	}
	h.share.mu.Lock()
	if h.share.reqs[rq.id] != nil {
		rq.timer = time.AfterFunc(takeTimeout, func() { h.finishTake(rq.id, false, "timeout") })
	}
	h.share.mu.Unlock()
}

// answerTake is the account that has the TV saying yes or no.
func (h *Hub) answerTake(c *conn, rid int64, ok bool) {
	h.share.mu.Lock()
	rq := h.share.reqs[rid]
	h.share.mu.Unlock()
	if rq == nil || c.user == nil || c.user.ID != rq.owner || c.part.Load() {
		return
	}
	h.finishTake(rid, ok, "denied")
}

func (h *Hub) finishTake(rid int64, ok bool, why string) {
	h.share.mu.Lock()
	rq := h.share.reqs[rid]
	delete(h.share.reqs, rid)
	h.share.mu.Unlock()
	if rq == nil {
		return
	}
	if rq.timer != nil {
		rq.timer.Stop()
	}
	if ok {
		// The TV may have changed hands since it was asked for, and the one who asked may have left.
		h.share.mu.Lock()
		tv, o := h.share.tvs[rq.tv], h.share.outs[rq.tv]
		same := tv != nil && tv.user != nil && !store.IsGuest(tv.user.Name) && tv.rm.uid == rq.owner
		sameOut := o != nil && o.holder.Load().uid == rq.owner
		h.share.mu.Unlock()
		switch {
		case rq.from.closed.Load():
			ok, why = false, "gone"
		case sameOut:
			if !h.giveOutput(rq.user, rq.tv, rq.play) {
				ok, why = false, "gone"
			}
		case !same || !h.handOver(rq.user, rq.uid, rq.tv, rq.play, false):
			ok, why = false, "gone"
		}
	}
	h.takeResult(rq.from, ok, rq.name, why)
}

func (h *Hub) takeResult(c *conn, ok bool, tv, why string) {
	b, _ := json.Marshal(map[string]any{"t": "takeresult", "ok": ok, "tv": tv, "why": why})
	c.send(b)
}

// release sends a TV that was picked back to its own account, with the queue it had as that account's own, paused.
// The TV's own playback is its own from then on: what it plays changes that account, not the one that picked it.
// r is the room of the account the TV is leaving, locked. It reports whether the TV was let go.
func (h *Hub) release(r *room, tv *conn) bool {
	// Only a TV that is on offer at home has a guest account to go back to.
	if tv.user == nil || store.IsGuest(tv.user.Name) || !tv.home || !h.isSharedTV(tv) {
		return false
	}
	if !store.ValidDevice(tv.dev.ID) {
		return false
	}
	g, err := h.st.Guest(tv.dev.ID)
	if err != nil {
		return false
	}
	r.settle()
	q := r.playQueue(Prefs{})
	q.ChangedBy = tv.dev.ID
	if err := h.st.SaveQueue(g.ID, q); err != nil {
		return false
	}
	b, _ := json.Marshal(map[string]any{"t": "release", "user": g.Name, "token": h.st.TVToken(g, time.Now().Add(store.TVTokenLife))})
	// The TV's own room is there already, perhaps with others in it (phones that joined): it takes the queue too.
	// Done apart from this room's lock, and before the TV is told.
	seed := r.s
	seed.Queue = slices.Clone(r.s.Queue)
	go func() {
		h.mu.Lock()
		old := h.rooms[g.ID]
		h.mu.Unlock()
		if old != nil {
			old.mu.Lock()
			old.adopt(seed)
			h.prune(old)
			h.loadTrack(old)
			h.pushState(old)
			old.mu.Unlock()
		}
		tv.send(b)
	}()
	return true
}

// adopt makes the queue and the way it plays those of seed, paused, with nobody playing. The account's own settings
// stay. r is locked.
func (r *room) adopt(seed State) {
	r.s.Queue, r.s.Index, r.s.PosMs, r.s.Src = seed.Queue, seed.Index, seed.PosMs, seed.Src
	r.s.Shuffle, r.s.Repeat, r.s.Volume, r.s.Endless = seed.Shuffle, seed.Repeat, seed.Volume, seed.Endless
	r.s.Fade, r.s.FadeCurve, r.s.FadeNext = seed.Fade, seed.FadeCurve, seed.FadeNext
	r.s.Playing, r.s.Active, r.s.TsMs = false, "", nowMs()
	r.orig, r.curSong, r.s.Track = nil, 0, nil
	r.dirty = true
}

// playsOn reports whether the session plays on that device just now.
func (r *room) playsOn(id string) bool {
	a := r.activeDev.Load()
	return a != nil && *a == id
}

// isSharedTV reports whether tv is the connection that is on offer for its device.
func (h *Hub) isSharedTV(tv *conn) bool {
	h.share.mu.Lock()
	defer h.share.mu.Unlock()
	return h.share.tvs[tv.dev.ID] == tv
}

// joinSession puts c in the session of a TV, next to whoever else is there (a cast sender, other phones): its queue and
// playback, seen and controlled from here, while c's own session waits. A TV that is nobody's is free to join; one an
// account has only when the account allows it (Prefs.AllowJoin).
func (h *Hub) joinSession(c *conn, id string) {
	if !c.local() || c.part.Load() || c.user == nil || c.dev.Type == "tv" {
		return
	}
	h.share.mu.Lock()
	tv := h.share.tvs[id]
	h.share.mu.Unlock()
	// A TV nobody has is free to join; an account's only if it said so.
	if tv == nil || tv.user == nil || !(store.IsGuest(tv.user.Name) || (tv.rm.allow.Load() && tv.rm.playsOn(id))) {
		return
	}
	host, own := tv.rm, c.rm
	if host == own || host.uid == c.user.ID {
		return // its own session is not joined
	}
	host.mu.Lock()
	if _, here := host.conns[tv]; !here || !(host.guest || (host.allow.Load() && host.s.Active == id)) {
		host.mu.Unlock() // the TV has just gone, or joining has just been turned off
		return
	}
	host.conns[c] = struct{}{}
	c.rm = host
	c.host.Store(host)
	c.part.Store(true)
	host.settle()
	st, _ := json.Marshal(map[string]any{"t": "state", "s": host.s, "now": nowMs()})
	joined, _ := json.Marshal(map[string]any{"t": "joined", "device": id, "name": tv.dev.Name, "guest": host.guest})
	c.send(joined)
	c.send(st)
	h.pushDevices(host)
	h.pushSession(host)
	host.mu.Unlock()
	h.drop(own, c)
}

// leaveSession takes c back to its own session.
func (h *Hub) leaveSession(c *conn) {
	if !c.part.Load() {
		return
	}
	h.drop(c.rm, c)
	c.host.Store(nil)
	c.part.Store(false)
	own := h.room(c.user.ID)
	c.rm = own
	own.mu.Lock()
	own.conns[c] = struct{}{}
	own.settle()
	st, _ := json.Marshal(map[string]any{"t": "state", "s": own.s, "now": nowMs()})
	left, _ := json.Marshal(map[string]any{"t": "joined", "device": ""})
	c.send(left)
	c.send(st)
	h.pushDevices(own)
	own.mu.Unlock()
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

// clientIP is the address the request comes from; a proxy on this machine says who the client is.
func (h *Hub) clientIP(req *http.Request) net.IP {
	host, _, err := net.SplitHostPort(req.RemoteAddr)
	if err != nil {
		return nil
	}
	ip := net.ParseIP(host)
	if ip != nil && ip.IsLoopback() {
		if f := req.Header.Values("X-Forwarded-For"); len(f) > 0 {
			// The last one is what the proxy saw; anything before it the client could have made up.
			parts := strings.Split(f[len(f)-1], ",")
			ip = net.ParseIP(strings.TrimSpace(parts[len(parts)-1]))
		}
	}
	return ip
}

// AtHome reports whether the request comes from the home network.
func (h *Hub) AtHome(req *http.Request) bool { return h.atHome(req) }

// atHome reports whether the request comes from the home network: from a private address, from an IPv6 network this
// machine is on, or from the public address of homeHost, which is how a phone at home looks when it comes in through
// the home's own public name. A proxy on this machine says who the client is.
func (h *Hub) atHome(req *http.Request) bool {
	ip := h.clientIP(req)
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
	// TVs never run the LAN proof, so the hairpin check stays even when there is one.
	if h.HomeHost != "" {
		ips, _ := h.lookup(h.HomeHost)
		return slices.ContainsFunc(ips, ip.Equal)
	}
	return false
}
