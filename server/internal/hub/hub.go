// Package hub implements Spotify-Connect-style playback state sync over WebSocket.
//
// The server owns one authoritative playback state per user (queue, index, position,
// shuffle/repeat/volume and the "active" device). Every connected device of that user
// receives the state on each change and can send commands; only the active device
// actually produces audio, and it reports progress and track endings back.
package hub

import (
	"context"
	"encoding/json"
	"log"
	"math/rand/v2"
	"net"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"beesonic/internal/store"

	"github.com/coder/websocket"
)

const maxQueue = 2000

// Radio mode: when fewer than endlessLow songs are left, the queue is filled up to endlessFill, and only endlessPast
// played songs are kept behind, so that it can go on for ever.
const (
	endlessLow  = 3
	endlessFill = 8
	endlessPast = 100
)

type Track struct {
	ID      int64  `json:"id"`
	Title   string `json:"title"`
	Artist  string `json:"artist"`
	Album   string `json:"album"`
	AlbumID int64  `json:"albumId"`
	Dur     int    `json:"dur"`
	Starred bool   `json:"starred"`
}

type State struct {
	SpeakerPreset string `json:"speakerPreset,omitempty"`

	V       int64   `json:"v"`
	Queue   []int64 `json:"queue"`
	Index   int     `json:"index"`
	Playing bool    `json:"playing"`
	PosMs   int64   `json:"posMs"`
	TsMs    int64   `json:"ts"`
	Volume  int     `json:"volume"`
	Shuffle bool    `json:"shuffle"`
	Repeat  string  `json:"repeat"` // off | all | one
	Active  string  `json:"active"`
	Track   *Track  `json:"track"`
	By      string  `json:"by"`
	Src     string  `json:"src"` // what the queue was started from: playlist / album / artist name
	// Crossfade, done by the device that plays: seconds (0 = off), the volume curve, and whether skipping fades too.
	Fade      int    `json:"fade"`
	FadeCurve string `json:"fadeCurve"`
	FadeNext  bool   `json:"fadeNext"`
	// Endless is radio mode: the server keeps adding songs like the ones playing.
	Endless bool `json:"endless"`
	Prefs
}

// Prefs are the account's YouTube settings. The zero value is how an account starts: YouTube on, played songs saved.
type Prefs struct {
	NoYoutube      bool `json:"noYoutube"`
	NoAutoDownload bool `json:"noAutoDownload"`
}

// Prefs returns the account's settings.
func (h *Hub) Prefs(uid int64) Prefs {
	r := h.room(uid)
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.s.Prefs
}

var fadeCurves = []string{"equal_power", "linear", "logarithmic", "exponential", "s_curve"}

type Device struct {
	ID     string `json:"id"`
	Name   string `json:"name"`
	Type   string `json:"type"`
	Active bool   `json:"active"`
	// Shared: a TV offered to everyone at home, signed in as somebody else just now.
	Shared bool `json:"shared,omitempty"`
}

type NowPlaying struct {
	UID    int64
	Song   int64
	TS     int64
	Player string
}

type Hub struct {
	st    *store.Store
	mu    sync.Mutex
	rooms map[int64]*room
	now   map[int64]NowPlaying
	nconn atomic.Int64
	share sharing
	// HomeHost is the public name of the home's connection, empty when there is none.
	HomeHost string
	lookup   func(string) ([]net.IP, error)
}

type room struct {
	uid      int64
	mu       sync.Mutex
	s        State
	orig     []int64
	conns    map[*conn]struct{}
	dirty    bool // queue/state changed: saved within 2 s
	posDirty bool // only the play position moved: saved at most every 30 s
	savedAt  time.Time
	curSong  int64
	counted  bool
}

type conn struct {
	h      *Hub
	rm     *room
	ws     *websocket.Conn
	dev    Device
	out    chan []byte
	cancel context.CancelFunc
	closed atomic.Bool
	user   *store.User
	home   bool // on the home network, so it may see and take the shared TVs
}

func New(st *store.Store) *Hub {
	return &Hub{st: st, rooms: map[int64]*room{}, now: map[int64]NowPlaying{}, lookup: net.LookupIP,
		share: sharing{tvs: map[string]*conn{}, joins: map[string]join{}}}
}

func nowMs() int64 { return time.Now().UnixMilli() }

// ---- room lifecycle ----

func (h *Hub) room(uid int64) *room {
	h.mu.Lock()
	defer h.mu.Unlock()
	if r, ok := h.rooms[uid]; ok {
		return r
	}
	r := &room{uid: uid, conns: map[*conn]struct{}{}}
	r.s = State{Queue: []int64{}, Volume: 80, Repeat: "off", FadeCurve: "equal_power", TsMs: nowMs()}
	if q, err := h.st.LoadQueue(uid); err == nil {
		if songs, err := h.st.SongsByIDs(uid, q.IDs); err == nil {
			ids := make([]int64, len(songs))
			for i, s := range songs {
				ids[i] = s.ID
			}
			// keep position of the current item when songs disappeared
			cur := int64(0)
			if q.Current >= 0 && q.Current < len(q.IDs) {
				cur = q.IDs[q.Current]
			}
			r.s.Queue, _ = uniqueIDs(ids, -1)
			r.s.Index = max(slices.Index(r.s.Queue, cur), 0)
		}
		r.s.PosMs = q.Position
		var ex struct {
			Shuffle   bool   `json:"shuffle"`
			Repeat    string `json:"repeat"`
			Volume    int    `json:"volume"`
			Src       string `json:"src"`
			Fade      int    `json:"fade"`
			FadeCurve string `json:"fadeCurve"`
			FadeNext  bool   `json:"fadeNext"`
			Endless   bool   `json:"endless"`
			Prefs
		}
		if json.Unmarshal([]byte(q.Extra), &ex) == nil {
			r.s.Shuffle, r.s.Repeat, r.s.Src = ex.Shuffle, ex.Repeat, ex.Src
			if ex.Volume > 0 {
				r.s.Volume = ex.Volume
			}
			r.s.Fade, r.s.FadeNext, r.s.Endless = ex.Fade, ex.FadeNext, ex.Endless
			r.s.Prefs = ex.Prefs
			if ex.FadeCurve != "" {
				r.s.FadeCurve = ex.FadeCurve
			}
			if r.s.Repeat == "" {
				r.s.Repeat = "off"
			}
		}
	}
	h.loadTrack(r)
	h.rooms[uid] = r
	return r
}

func (h *Hub) loadTrack(r *room) {
	if r.s.Index < 0 || r.s.Index >= len(r.s.Queue) {
		r.s.Track, r.curSong = nil, 0
		return
	}
	id := r.s.Queue[r.s.Index]
	if id == r.curSong && r.s.Track != nil {
		return
	}
	r.curSong, r.counted = id, false
	s, err := h.st.Song(r.uid, id)
	if err != nil {
		r.s.Track = nil
		return
	}
	r.s.Track = &Track{ID: s.ID, Title: s.Title, Artist: s.Artist, Album: s.Album, AlbumID: s.AlbumID, Dur: s.Duration, Starred: s.Starred > 0}
}

func (r *room) settle() {
	n := nowMs()
	if r.s.Playing {
		r.s.PosMs += n - r.s.TsMs
		if r.s.Track != nil && r.s.Track.Dur > 0 {
			r.s.PosMs = min(r.s.PosMs, int64(r.s.Track.Dur)*1000)
		}
	}
	r.s.TsMs = n
}

func (r *room) devices() []Device {
	out := make([]Device, 0, len(r.conns))
	for c := range r.conns {
		d := c.dev
		d.Active = d.ID == r.s.Active
		out = append(out, d)
	}
	slices.SortFunc(out, func(a, b Device) int {
		if a.Name != b.Name {
			if a.Name < b.Name {
				return -1
			}
			return 1
		}
		if a.ID < b.ID {
			return -1
		}
		return 1
	})
	return out
}

// ---- broadcasting ----

func (r *room) broadcast(b []byte) {
	for c := range r.conns {
		c.send(b)
	}
}

func (c *conn) send(b []byte) {
	if c.closed.Load() {
		return
	}
	select {
	case c.out <- b:
	default: // slow consumer: drop the connection rather than buffer unboundedly
		c.close()
	}
}

func (c *conn) close() {
	if c.closed.CompareAndSwap(false, true) {
		c.cancel()
	}
}

func (h *Hub) pushState(r *room) {
	if r.s.Playing || !strings.HasPrefix(r.s.Active, "speaker-linkplay-") {
		r.s.SpeakerPreset = ""
	}
	r.s.V++
	r.dirty = true
	b, _ := json.Marshal(map[string]any{"t": "state", "s": r.s, "now": nowMs()})
	r.broadcast(b)
	h.trackNow(r)
}

func (h *Hub) pushDevices(r *room) {
	own := r.devices()
	all := own
	for _, tv := range h.sharedTVs() {
		if !slices.ContainsFunc(own, func(d Device) bool { return d.ID == tv.ID }) {
			all = append(all, tv)
		}
	}
	// Only devices at home are offered the TVs of other accounts.
	away, _ := json.Marshal(map[string]any{"t": "devices", "d": own})
	home, _ := json.Marshal(map[string]any{"t": "devices", "d": all})
	for c := range r.conns {
		if c.home {
			c.send(home)
		} else {
			c.send(away)
		}
	}
}

// BroadcastAll sends a JSON event to every connected device (e.g. scan progress).
func (h *Hub) BroadcastAll(v any) {
	b, err := json.Marshal(v)
	if err != nil {
		return
	}
	h.mu.Lock()
	rooms := make([]*room, 0, len(h.rooms))
	for _, r := range h.rooms {
		rooms = append(rooms, r)
	}
	h.mu.Unlock()
	for _, r := range rooms {
		r.mu.Lock()
		r.broadcast(b)
		r.mu.Unlock()
	}
}

func (h *Hub) Connections() int64 { return h.nconn.Load() }

// ---- now playing ----

func (h *Hub) trackNow(r *room) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if r.s.Playing && r.s.Track != nil {
		name := "web"
		for c := range r.conns {
			if c.dev.ID == r.s.Active {
				name = c.dev.Name
			}
		}
		h.now[r.uid] = NowPlaying{UID: r.uid, Song: r.s.Track.ID, TS: nowMs(), Player: name}
	} else if np, ok := h.now[r.uid]; ok && np.Player != "rest" {
		delete(h.now, r.uid)
	}
}

func (h *Hub) SetNow(uid, song int64, player string) {
	h.mu.Lock()
	h.now[uid] = NowPlaying{UID: uid, Song: song, TS: nowMs(), Player: player}
	h.mu.Unlock()
}

func (h *Hub) NowPlaying() []NowPlaying {
	h.mu.Lock()
	defer h.mu.Unlock()
	cut := nowMs() - 15*60*1000
	var out []NowPlaying
	for k, v := range h.now {
		if v.TS < cut {
			delete(h.now, k)
			continue
		}
		out = append(out, v)
	}
	return out
}

// ---- public state access (REST / UI) ----

// Snapshot returns a copy of the user's current state with the position extrapolated.
func (h *Hub) Snapshot(uid int64) State {
	r := h.room(uid)
	r.mu.Lock()
	defer r.mu.Unlock()
	r.settle()
	s := r.s
	s.Queue = slices.Clone(s.Queue)
	return s
}

// SetQueueREST applies a Subsonic savePlayQueue to the live state and notifies devices.
func (h *Hub) SetQueueREST(uid int64, ids []int64, current int64, posMs int64, by string) {
	r := h.room(uid)
	r.mu.Lock()
	defer r.mu.Unlock()
	r.settle()
	if len(ids) > maxQueue {
		ids = ids[:maxQueue]
	}
	r.s.Queue, _ = uniqueIDs(ids, -1)
	r.orig = nil
	r.s.Shuffle = false
	r.s.Index = max(slices.Index(r.s.Queue, current), 0)
	r.s.PosMs, r.s.TsMs, r.s.Playing = posMs, nowMs(), false
	r.s.By = by
	h.loadTrack(r)
	h.pushState(r)
}

// ---- flush loop ----

func (h *Hub) Run(ctx context.Context) {
	t := time.NewTicker(2 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-t.C:
			h.flushAll(false)
		case <-ctx.Done():
			h.flushAll(true)
			return
		}
	}
}

func (h *Hub) flushAll(force bool) {
	h.mu.Lock()
	rooms := make([]*room, 0, len(h.rooms))
	for _, r := range h.rooms {
		rooms = append(rooms, r)
	}
	h.mu.Unlock()
	for _, r := range rooms {
		h.flush(r, force)
	}
}

// flush saves the queue to the database: right away when it changed, but a position that merely moved during
// playback only every 30 s (it used to be written every 2 s while anything played).
func (h *Hub) flush(r *room, force bool) {
	r.mu.Lock()
	if !r.dirty && !(r.posDirty && (force || time.Since(r.savedAt) >= 30*time.Second)) {
		r.mu.Unlock()
		return
	}
	r.dirty, r.posDirty, r.savedAt = false, false, time.Now()
	r.settle()
	ex, _ := json.Marshal(map[string]any{"shuffle": r.s.Shuffle, "repeat": r.s.Repeat, "volume": r.s.Volume, "src": r.s.Src,
		"fade": r.s.Fade, "fadeCurve": r.s.FadeCurve, "fadeNext": r.s.FadeNext, "endless": r.s.Endless,
		"noYoutube": r.s.NoYoutube, "noAutoDownload": r.s.NoAutoDownload})
	q := &store.PlayQueue{IDs: slices.Clone(r.s.Queue), Current: r.s.Index, Position: r.s.PosMs,
		Changed: nowMs(), ChangedBy: r.s.By, Extra: string(ex)}
	r.mu.Unlock()
	if err := h.st.SaveQueue(r.uid, q); err != nil {
		log.Printf("hub: save queue: %v", err)
	}
}

// ---- websocket endpoint ----

type msg struct {
	T      string  `json:"t"`
	C      string  `json:"c"`
	IDs    []int64 `json:"ids"`
	Index  *int    `json:"index"`
	Pos    *int64  `json:"pos"`
	Play   *bool   `json:"play"`
	Vol    *int    `json:"vol"`
	On     *bool   `json:"on"`
	Mode   string  `json:"mode"`
	Device string  `json:"device"`
	Song   int64   `json:"song"`
	Src    string  `json:"src"`
	From   *int    `json:"from"`
	To     *int    `json:"to"`
	Next   bool    `json:"next"`
	Client int64   `json:"client"`
	Sec    *int    `json:"sec"`
	Q      string  `json:"q"`
	// Ref is what set_queue plays, when it is one thing: "playlist:12".
	Ref string `json:"ref"`
}

func clip(s string, n int) string {
	if len(s) > n {
		return s[:n]
	}
	return s
}

func (h *Hub) Serve(w http.ResponseWriter, req *http.Request, u *store.User) {
	// Same-origin check that also honours a reverse proxy's X-Forwarded-Host.
	if o := req.Header.Get("Origin"); o != "" {
		ou, err := url.Parse(o)
		if err != nil || (!strings.EqualFold(ou.Host, req.Host) && !strings.EqualFold(ou.Host, req.Header.Get("X-Forwarded-Host"))) {
			http.Error(w, "origin not allowed", http.StatusForbidden)
			return
		}
	}
	ws, err := websocket.Accept(w, req, &websocket.AcceptOptions{CompressionMode: websocket.CompressionDisabled, InsecureSkipVerify: true})
	if err != nil {
		return
	}
	ws.SetReadLimit(256 << 10)
	ctx, cancel := context.WithCancel(context.Background())
	q := req.URL.Query()
	id := clip(q.Get("device"), 64)
	// Reserve the server output namespace for local controllers.
	if strings.HasPrefix(id, "speaker-") {
		id = ""
	}
	if id == "" {
		id = store.RandHex(6)
	}
	c := &conn{h: h, ws: ws, out: make(chan []byte, 64), cancel: cancel, user: u, home: h.atHome(req),
		dev: Device{ID: id, Name: clip(q.Get("name"), 64), Type: clip(q.Get("type"), 16)}}
	if c.dev.Name == "" {
		c.dev.Name = "Browser"
	}
	r := h.room(u.ID)
	c.rm = r
	h.nconn.Add(1)
	searches := h.searchesMsg(u.ID)

	r.mu.Lock()
	for o := range r.conns {
		if o.dev.ID == id { // same device reconnected: replace the stale socket
			delete(r.conns, o)
			o.close()
		}
	}
	r.conns[c] = struct{}{}
	r.settle()
	shared := c.home && c.dev.Type == "tv" && q.Get("shared") == "1"
	if shared {
		h.shareTV(c)
	}
	greeting := map[string]any{"t": "hello", "now": nowMs(), "device": id, "user": u.Name}
	// A TV's token is renewed well before it runs out.
	if tok := BearerToken(req); tok != "" {
		if _, until, err := h.st.UserByTVToken(tok); err == nil && time.Until(until) < store.TVTokenLife/2 {
			greeting["token"] = h.st.TVToken(u, time.Now().Add(store.TVTokenLife))
		}
	}
	hello, _ := json.Marshal(greeting)
	st, _ := json.Marshal(map[string]any{"t": "state", "s": r.s, "now": nowMs()})
	c.send(hello)
	c.send(st)
	if searches != nil {
		c.send(searches)
	}
	h.pushDevices(r)
	if j, ok := h.takeJoin(id, u.ID); ok && shared {
		h.activate(r, c, id, j.play)
	}
	r.mu.Unlock()
	if shared {
		h.pushDevicesAll()
	}

	go c.writer(ctx)
	c.reader(ctx)

	cancel()
	ws.CloseNow()
	h.nconn.Add(-1)
	gone := h.unshareTV(c)
	h.drop(r, c)
	if gone {
		h.pushDevicesAll()
	}
}

// BearerToken is the token in the request's Authorization header, or "".
func BearerToken(req *http.Request) string {
	t, ok := strings.CutPrefix(req.Header.Get("Authorization"), "Bearer ")
	if !ok {
		return ""
	}
	return t
}

// activate gives a TV that has just joined the account's playback. r is locked.
func (h *Hub) activate(r *room, c *conn, id string, play *bool) {
	r.s.Active = id
	if play != nil {
		r.s.Playing = *play && len(r.s.Queue) > 0
	}
	r.s.By = c.dev.ID
	r.s.TsMs = nowMs()
	h.loadTrack(r)
	h.pushState(r)
	h.pushDevices(r)
}

func (c *conn) writer(ctx context.Context) {
	t := time.NewTicker(25 * time.Second)
	defer t.Stop()
	for {
		select {
		case b := <-c.out:
			wc, cancel := context.WithTimeout(ctx, 10*time.Second)
			err := c.ws.Write(wc, websocket.MessageText, b)
			cancel()
			if err != nil {
				c.close()
				return
			}
		case <-t.C:
			pc, cancel := context.WithTimeout(ctx, 10*time.Second)
			err := c.ws.Ping(pc)
			cancel()
			if err != nil {
				c.close()
				return
			}
		case <-ctx.Done():
			return
		}
	}
}

func (c *conn) reader(ctx context.Context) {
	for {
		_, data, err := c.ws.Read(ctx)
		if err != nil {
			return
		}
		var m msg
		if json.Unmarshal(data, &m) != nil {
			continue
		}
		switch m.T {
		case "ping":
			b, _ := json.Marshal(map[string]any{"t": "pong", "now": nowMs(), "client": m.Client})
			c.send(b)
		case "cmd":
			c.h.command(c, &m)
		case "progress":
			c.h.progress(c, &m)
		case "ended":
			c.h.ended(c, &m)
		}
	}
}

func (h *Hub) drop(r *room, c *conn) {
	r.mu.Lock()
	if cur, ok := r.conns[c]; ok {
		_ = cur
		delete(r.conns, c)
		if r.s.Active == c.dev.ID {
			r.settle()
			r.s.Active, r.s.Playing = "", false
			h.pushState(r)
		}
		h.pushDevices(r)
	}
	empty := len(r.conns) == 0
	r.mu.Unlock()
	if empty {
		h.flush(r, true)
		h.mu.Lock()
		r.mu.Lock()
		if len(r.conns) == 0 {
			delete(h.rooms, r.uid)
			delete(h.now, r.uid)
		}
		r.mu.Unlock()
		h.mu.Unlock()
	}
}

// ---- commands ----

func (h *Hub) command(c *conn, m *msg) {
	if h.searchCommand(c, m) {
		return
	}
	if m.C == "transfer" && h.invite(c, m.Device, m.Play) {
		return
	}
	r := c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if _, ok := r.conns[c]; !ok {
		return
	}
	r.settle()
	s := &r.s
	switch m.C {
	case "play":
		if len(s.Queue) > 0 {
			s.Playing = true
			h.claim(r, c)
		}
		if m.Pos != nil {
			s.PosMs = max(*m.Pos, 0)
		}
	case "pause":
		s.Playing = false
	case "toggle":
		if s.Playing {
			s.Playing = false
		} else if len(s.Queue) > 0 {
			s.Playing = true
			h.claim(r, c)
		}
	case "seek":
		if m.Pos != nil {
			s.PosMs = max(*m.Pos, 0)
		}
	case "next":
		h.advance(r, false)
	case "prev":
		if s.PosMs > 3000 || len(s.Queue) == 0 {
			s.PosMs = 0
		} else if s.Index > 0 {
			s.Index--
			s.PosMs = 0
		} else if s.Repeat == "all" {
			s.Index, s.PosMs = len(s.Queue)-1, 0
		} else {
			s.PosMs = 0
		}
	case "play_index":
		if m.Index != nil && *m.Index >= 0 && *m.Index < len(s.Queue) {
			s.Index, s.PosMs, s.Playing = *m.Index, 0, true
			h.claim(r, c)
		}
	case "set_queue":
		ids := m.IDs
		if len(ids) > maxQueue {
			ids = ids[:maxQueue]
		}
		idx := 0
		if m.Index != nil && *m.Index >= 0 && *m.Index < len(ids) {
			idx = *m.Index
		}
		s.Src = strings.TrimSpace(m.Src)
		if len(s.Src) > 120 {
			s.Src = s.Src[:120]
		}
		s.Queue, idx = uniqueIDs(ids, idx)
		idx = max(idx, 0)
		r.orig = nil
		if s.Shuffle && len(s.Queue) > 0 {
			r.orig = slices.Clone(s.Queue)
			s.Queue[0], s.Queue[idx] = s.Queue[idx], s.Queue[0]
			shuffle(s.Queue[1:])
			idx = 0
		}
		go h.notePlaylist(r.uid, m.Ref, s.Src)
		s.Index, s.PosMs = idx, 0
		if m.Pos != nil {
			s.PosMs = max(*m.Pos, 0)
		}
		if m.Play != nil && *m.Play && len(s.Queue) > 0 {
			s.Playing = true
			h.claim(r, c)
		} else {
			s.Playing = false
		}
	case "add_queue":
		// a song already in the queue is moved to the new place instead of being added twice;
		// the playing song stays where it is
		ids, _ := uniqueIDs(m.IDs, -1)
		cur := int64(-1)
		if s.Index < len(s.Queue) {
			cur = s.Queue[s.Index]
		}
		ids = slices.DeleteFunc(ids, func(id int64) bool { return id == cur })
		for _, id := range ids {
			if i := slices.Index(s.Queue, id); i >= 0 {
				s.Queue = slices.Delete(s.Queue, i, i+1)
				if i < s.Index {
					s.Index--
				}
			}
			if r.orig != nil {
				if j := slices.Index(r.orig, id); j >= 0 {
					r.orig = slices.Delete(r.orig, j, j+1)
				}
			}
		}
		if len(s.Queue)+len(ids) > maxQueue {
			ids = ids[:max(maxQueue-len(s.Queue), 0)]
		}
		if m.Next && len(s.Queue) > 0 {
			at := s.Index + 1
			s.Queue = slices.Insert(s.Queue, at, ids...)
		} else {
			s.Queue = append(s.Queue, ids...)
		}
		if r.orig != nil {
			r.orig = append(r.orig, ids...)
		}
	case "remove":
		if m.Index != nil && *m.Index >= 0 && *m.Index < len(s.Queue) {
			i := *m.Index
			id := s.Queue[i]
			s.Queue = slices.Delete(s.Queue, i, i+1)
			if r.orig != nil {
				if j := slices.Index(r.orig, id); j >= 0 {
					r.orig = slices.Delete(r.orig, j, j+1)
				}
			}
			if i < s.Index {
				s.Index--
			} else if i == s.Index {
				s.PosMs = 0
				if s.Index >= len(s.Queue) {
					s.Index = max(len(s.Queue)-1, 0)
					s.Playing = false
				}
			}
		}
	case "move":
		if m.From != nil && m.To != nil && *m.From >= 0 && *m.From < len(s.Queue) && *m.To >= 0 && *m.To < len(s.Queue) {
			cur := int64(0)
			if s.Index < len(s.Queue) {
				cur = s.Queue[s.Index]
			}
			id := s.Queue[*m.From]
			s.Queue = slices.Delete(s.Queue, *m.From, *m.From+1)
			s.Queue = slices.Insert(s.Queue, *m.To, id)
			if cur != 0 {
				s.Index = max(slices.Index(s.Queue, cur), 0)
			}
		}
	case "clear":
		s.Queue, s.Index, s.PosMs, s.Playing, s.Src = []int64{}, 0, 0, false, ""
		r.orig = nil
	case "volume":
		if m.Vol != nil {
			s.Volume = min(max(*m.Vol, 0), 100)
		}
	case "fade":
		if m.Sec != nil {
			s.Fade = 0
			if *m.Sec > 0 {
				s.Fade = min(max(*m.Sec, 3), 12)
			}
		}
		if slices.Contains(fadeCurves, m.Mode) {
			s.FadeCurve = m.Mode
		}
		if m.On != nil {
			s.FadeNext = *m.On
		}
	case "endless":
		if m.On != nil {
			s.Endless = *m.On
		}
	case "youtube":
		if m.On != nil {
			s.NoYoutube = !*m.On
			// Home gains or loses its YouTube rows.
			b, _ := json.Marshal(map[string]any{"t": "changed", "k": []string{"home"}})
			r.broadcast(b)
		}
	case "autodownload":
		if m.On != nil {
			s.NoAutoDownload = !*m.On
		}
	case "shuffle":
		if m.On != nil && *m.On != s.Shuffle {
			s.Shuffle = *m.On
			if s.Shuffle {
				r.orig = slices.Clone(s.Queue)
				if s.Index+1 < len(s.Queue) {
					shuffle(s.Queue[s.Index+1:])
				}
			} else if r.orig != nil && len(r.orig) == len(s.Queue) {
				cur := int64(0)
				if s.Index < len(s.Queue) {
					cur = s.Queue[s.Index]
				}
				s.Queue, r.orig = r.orig, nil
				s.Index = max(slices.Index(s.Queue, cur), 0)
			}
		}
	case "repeat":
		if m.Mode == "off" || m.Mode == "all" || m.Mode == "one" {
			s.Repeat = m.Mode
		}
	case "transfer":
		for o := range r.conns {
			if o.dev.ID == m.Device {
				s.Active = m.Device
				if m.Play != nil {
					s.Playing = *m.Play && len(s.Queue) > 0
				}
				break
			}
		}
	default:
		return
	}
	s.By = c.dev.ID
	s.TsMs = nowMs()
	h.extend(r)
	h.loadTrack(r)
	h.pushState(r)
	if m.C == "transfer" {
		h.pushDevices(r)
	}
}

// claim makes the sender the active device when nobody is (or the active one is gone).
func (h *Hub) claim(r *room, c *conn) {
	if r.s.Active != "" {
		for o := range r.conns {
			if o.dev.ID == r.s.Active {
				return
			}
		}
	}
	r.s.Active = c.dev.ID
	defer h.pushDevices(r)
}

func (h *Hub) advance(r *room, natural bool) {
	s := &r.s
	s.PosMs = 0
	h.extend(r)
	switch {
	case len(s.Queue) == 0:
		s.Playing = false
	case natural && s.Repeat == "one":
		// stay on the same track
	case s.Index+1 < len(s.Queue):
		s.Index++
	case s.Repeat == "all":
		s.Index = 0
	default:
		if natural {
			s.Playing = false
		} else {
			s.Index = 0 // manual "next" on the last track wraps and keeps state
			s.Playing = false
		}
	}
}

func (h *Hub) progress(c *conn, m *msg) {
	r := c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.s.Active != c.dev.ID || m.Pos == nil || r.s.Track == nil || r.s.Track.ID != m.Song {
		return
	}
	r.settle()
	h.maybeCount(r, *m.Pos)
	if d := *m.Pos - r.s.PosMs; d > 1500 || d < -1500 {
		r.s.PosMs, r.s.TsMs = *m.Pos, nowMs()
		h.pushState(r)
	}
	r.posDirty = true
}

func (h *Hub) maybeCount(r *room, pos int64) {
	t := r.s.Track
	if r.counted || t == nil {
		return
	}
	if pos >= 240000 || (t.Dur > 0 && pos >= int64(t.Dur)*500) || (t.Dur > 0 && t.Dur < 30 && pos >= int64(t.Dur)*900) {
		r.counted = true
		go func(uid, id int64) {
			if err := h.st.RecordPlay(uid, id, time.Now().Unix()); err != nil {
				log.Printf("hub: record play: %v", err)
			}
		}(r.uid, t.ID)
	}
}

func (h *Hub) ended(c *conn, m *msg) {
	r := c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.s.Active != c.dev.ID || r.s.Track == nil || r.s.Track.ID != m.Song || (m.Index != nil && *m.Index != r.s.Index) {
		return // stale or duplicate
	}
	r.settle()
	if t := r.s.Track; t != nil {
		h.maybeCount(r, int64(t.Dur)*1000)
	}
	r.s.Playing = true
	h.advance(r, true)
	h.extend(r)
	r.s.By = c.dev.ID
	r.s.TsMs = nowMs()
	h.loadTrack(r)
	if r.s.Repeat == "one" && r.s.Track != nil {
		r.counted = false
	}
	h.pushState(r)
}

// extend adds songs to a queue that is running out, in radio mode. Repeating the queue or a song means there is
// nothing to add.
func (h *Hub) extend(r *room) {
	s := &r.s
	left := len(s.Queue) - 1 - s.Index
	if !s.Endless || s.Repeat != "off" || len(s.Queue) == 0 || left >= endlessLow {
		return
	}
	ids, err := h.st.RadioNext(r.uid, s.Queue[:s.Index+1], s.Queue, endlessFill-left)
	if err != nil {
		log.Printf("hub: radio mode: %v", err)
		return
	}
	// A radio station has no end and nothing to follow it.
	if len(ids) == 0 {
		return
	}
	s.Queue = append(s.Queue, ids...)
	if r.orig != nil {
		r.orig = append(r.orig, ids...)
	}
	if drop := s.Index - endlessPast; drop > 0 {
		if r.orig != nil {
			gone := map[int64]int{}
			for _, id := range s.Queue[:drop] {
				gone[id]++
			}
			r.orig = slices.DeleteFunc(r.orig, func(id int64) bool {
				gone[id]--
				return gone[id] >= 0
			})
		}
		s.Queue = slices.Clone(s.Queue[drop:])
		s.Index -= drop
	}
}

func shuffle(a []int64) {
	rand.Shuffle(len(a), func(i, j int) { a[i], a[j] = a[j], a[i] })
}

// Itoa is a tiny helper for callers.
func Itoa(i int64) string { return strconv.FormatInt(i, 10) }

// uniqueIDs returns ids without repeats (the first time each song appears is kept) and where the
// entry at index keep ended up (-1 when keep is out of range). The result is never nil.
func uniqueIDs(ids []int64, keep int) ([]int64, int) {
	out := make([]int64, 0, len(ids))
	seen := make(map[int64]int, len(ids))
	at := -1
	for i, id := range ids {
		j, dup := seen[id]
		if !dup {
			j = len(out)
			seen[id] = j
			out = append(out, id)
		}
		if i == keep {
			at = j
		}
	}
	return out, at
}

// ---- recent searches ----

// searchesMsg is the account's recent searches as sent to its devices.
func (h *Hub) searchesMsg(uid int64) []byte {
	l, err := h.st.RecentSearches(uid)
	if err != nil {
		log.Printf("hub: recent searches: %v", err)
		return nil
	}
	b, _ := json.Marshal(map[string]any{"t": "searches", "q": l})
	return b
}

// searchCommand keeps the account's recent searches (search: add q, searchDel: forget q, searchClear: forget all)
// and sends the new list to all its devices. It reports whether m was one of these commands.
func (h *Hub) searchCommand(c *conn, m *msg) bool {
	var err error
	uid := c.rm.uid
	switch m.C {
	case "search":
		err = h.st.AddSearch(uid, m.Q)
	case "searchDel":
		err = h.st.RemoveSearch(uid, m.Q)
	case "searchClear":
		err = h.st.ClearSearches(uid)
	default:
		return false
	}
	if err != nil {
		log.Printf("hub: %s: %v", m.C, err)
	}
	if b := h.searchesMsg(uid); b != nil {
		r := c.rm
		r.mu.Lock()
		r.broadcast(b)
		r.mu.Unlock()
	}
	return true
}

// notePlaylist records that a queue was started from a playlist, for "Last played" on Home: the one named by ref
// ("playlist:12"), or else the user's only playlist with the queue's source name.
func (h *Hub) notePlaylist(uid int64, ref, src string) {
	id := int64(0)
	if k, v, ok := strings.Cut(ref, ":"); ok && k == "playlist" {
		id, _ = strconv.ParseInt(v, 10, 64)
	} else if src != "" {
		pls, _ := h.st.Playlists(uid)
		for _, p := range pls {
			if p.Name == src {
				if id != 0 {
					return // two of that name: not known which
				}
				id = p.ID
			}
		}
	}
	if id == 0 {
		return
	}
	if _, err := h.st.Playlist(uid, id); err != nil {
		return
	}
	if err := h.st.PlaylistPlayed(uid, id); err != nil {
		log.Printf("hub: playlist played: %v", err)
	}
}
