package hub

import (
	"beesonic/internal/store"
	"context"
	"encoding/json"
	"errors"
	"maps"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
)

// Output is a speaker the server drives (LinkPlay, Google Cast). It takes part in the transfer, progress and
// end-of-track protocol like any device, and its lifetime is independent of browser and phone connections.
//
// A speaker is the home's, not one account's: it sits in the room of whoever picked it last (its holder), is offered
// to every other account at home, and moves to the room of the next one who picks it (see pickOutput). o.mu is taken
// before any room's lock and guards the connection's room and user, which a move changes.
type Output struct {
	c      *conn
	ctx    context.Context
	mu     sync.Mutex
	holder atomic.Pointer[room]
	owner  atomic.Pointer[store.User]
}

// AddOutput adds a speaker, held at first by u.
func (h *Hub) AddOutput(ctx context.Context, u *store.User, id, name string) *Output {
	r := h.room(u.ID)
	ctx, cancel := context.WithCancel(ctx)
	c := &conn{home: true, h: h, rm: r, user: u, cancel: cancel, out: make(chan []byte, 128), dev: Device{ID: "speaker-" + id, Name: name, Type: "speaker"}}
	o := &Output{c: c, ctx: ctx}
	o.holder.Store(r)
	o.owner.Store(u)
	h.share.mu.Lock()
	h.share.outs[c.dev.ID] = o
	h.share.mu.Unlock()
	r.mu.Lock()
	r.conns[c] = struct{}{}
	h.pushDevices(r)
	r.mu.Unlock()
	go h.pushDevicesAll()
	return o
}
func (o *Output) Done() <-chan struct{}  { return o.ctx.Done() }
func (o *Output) Changes() <-chan []byte { return o.c.out }
func (o *Output) Close() {
	h := o.c.h
	h.share.mu.Lock()
	if h.share.outs[o.c.dev.ID] == o {
		delete(h.share.outs, o.c.dev.ID)
	}
	h.share.mu.Unlock()
	o.mu.Lock()
	o.c.close()
	h.drop(o.c.rm, o.c)
	o.mu.Unlock()
	h.pushDevicesAll()
}

// User is the account that holds the speaker just now: its library is what the speaker streams.
func (o *Output) User() *store.User { return o.owner.Load() }

// busy reports whether the holder is listening on the speaker just now: then it is asked for, not taken. A speaker
// playing from its own keys is in its guest session, where there is nobody to ask: it is free to pick.
func (o *Output) busy() bool {
	r := o.holder.Load()
	if u := o.owner.Load(); u != nil && store.IsGuest(u.Name) {
		return false
	}
	return r.playsOn(o.c.dev.ID) && r.playing.Load()
}

// moveTo gives the speaker to u: it leaves the holder's room (whose playback stops there, paused, with its queue
// kept) and joins u's. Nothing plays on it until u's room sends playback to it.
func (o *Output) moveTo(u *store.User) {
	h := o.c.h
	o.mu.Lock()
	old := o.c.rm
	if old.uid == u.ID {
		o.mu.Unlock()
		return
	}
	nr := h.room(u.ID)
	old.mu.Lock()
	delete(old.conns, o.c)
	if old.s.Active == o.c.dev.ID {
		old.settle()
		old.s.Active, old.s.Playing = "", false
		h.pushState(old)
	}
	h.pushDevices(old)
	old.mu.Unlock()
	nr.mu.Lock()
	o.c.rm, o.c.user = nr, u
	nr.conns[o.c] = struct{}{}
	h.pushDevices(nr)
	nr.mu.Unlock()
	o.holder.Store(nr)
	o.owner.Store(u)
	o.mu.Unlock()
	// A new holder is a new session: everybody may ask for it once again.
	h.share.mu.Lock()
	delete(h.share.asked, o.c.dev.ID)
	h.share.mu.Unlock()
	go h.pushDevicesAll()
}

// output is the speaker with that device id, if there is one.
func (h *Hub) output(id string) *Output {
	h.share.mu.Lock()
	defer h.share.mu.Unlock()
	return h.share.outs[id]
}

// sharedOutputs are the speakers as an account other than their holder's sees them: free ones as plain devices
// (a pick takes them), busy ones as shared, with whose they are (a pick asks for them). r is the asking room.
func (h *Hub) sharedOutputs(r *room) []Device {
	h.share.mu.Lock()
	defer h.share.mu.Unlock()
	out := make([]Device, 0, len(h.share.outs))
	for id, o := range h.share.outs {
		if o.holder.Load() == r || h.speakerHidden(id) {
			continue
		}
		d := o.c.dev
		d.Unavailable = o.Unavailable()
		if o.busy() {
			d.Shared, d.Active = true, true
			if u := o.owner.Load(); u != nil {
				d.Host = u.Name
			}
		}
		out = append(out, d)
	}
	slices.SortFunc(out, func(a, b Device) int { return strings.Compare(a.Name+a.ID, b.Name+b.ID) })
	return out
}

// pickOutput handles the pick of a speaker that another account holds. A free one comes here at once, and the
// room's own transfer then plays on it (false); a busy one is asked for (true: nothing more to do).
func (h *Hub) pickOutput(c *conn, id string, play *bool) bool {
	o := h.output(id)
	if o == nil || c.user == nil || !c.local() || c.part.Load() || o.holder.Load() == c.rm {
		return false
	}
	if o.busy() {
		h.requestTake(c, id, play)
		return true
	}
	o.moveTo(c.user)
	return false
}

// giveOutput hands the speaker to user, playing their session on it (after its holder said yes, or was not there to
// ask).
func (h *Hub) giveOutput(user *store.User, id string, play *bool) bool {
	o := h.output(id)
	if o == nil || o.Unavailable() {
		return false
	}
	o.moveTo(user)
	r := h.room(user.ID)
	r.mu.Lock()
	defer r.mu.Unlock()
	if _, ok := r.conns[o.c]; !ok {
		return false
	}
	h.activate(r, o.c, id, play)
	return true
}

// SpeakerAccess reports whether u may drive the speaker's own controls (volume, EQ, its stations and keys). Anybody at
// home may read them; changing them is for its holder, or anybody while it is free. With take, it comes to u, as a
// station started or a key saved from u's device is u's listening.
func (h *Hub) SpeakerAccess(id string, u *store.User, change, take bool) bool {
	o := h.output(id)
	if o == nil || o.Unavailable() || u == nil || h.speakerHidden(id) {
		return false
	}
	mine := o.owner.Load().ID == u.ID
	if !change || mine {
		return true
	}
	if o.busy() {
		return false
	}
	if take {
		o.moveTo(u)
	}
	return true
}

func (o *Output) Snapshot() State {
	o.mu.Lock()
	defer o.mu.Unlock()
	r := o.c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.s.Active != o.c.dev.ID {
		return State{}
	}
	s := r.s
	s.Queue = nil
	if s.Playing && !s.linkPlaying() {
		s.PosMs += max(0, nowMs()-s.TsMs)
	}
	return s
}
func (o *Output) Report(s State, pos int64, finished bool) {
	if s.Track == nil {
		return
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	m := &msg{Song: s.Track.ID, Index: &s.Index, Pos: &pos}
	if finished {
		o.c.h.ended(o.c, m)
	} else {
		o.c.h.progress(o.c, m)
	}
}
func (o *Output) Fail() {
	o.mu.Lock()
	defer o.mu.Unlock()
	r := o.c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.s.Active != o.c.dev.ID {
		return
	}
	r.settle()
	r.s.Playing = false
	r.s.Active = ""
	o.c.h.pushState(r)
	o.c.h.pushDevices(r)
}

func (o *Output) Controls(s State, playing bool, volume int) {
	o.mu.Lock()
	defer o.mu.Unlock()
	r := o.c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.s.Active != o.c.dev.ID || r.s.V != s.V {
		return
	}
	r.settle()
	r.s.Playing = playing
	r.s.Volume = max(0, min(100, volume))
	o.c.h.pushState(r)
}

// A hardware station is separate from the queue. Keep the queue paused at
// its current position and the output selected for shared volume commands.
func (o *Output) Station(name string, volume int) {
	o.mu.Lock()
	defer o.mu.Unlock()
	r := o.c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if name == "" && r.s.Active != o.c.dev.ID {
		return
	}
	r.settle()
	r.s.Active = o.c.dev.ID
	r.s.Playing = false
	r.s.SpeakerPreset = name
	r.s.Volume = max(0, min(volume, 100))
	o.c.h.pushState(r)
	o.c.h.pushDevices(r)
}

// Recall plays what a physical key was saved with, in u's room: the speaker's own guest session.
func (o *Output) Recall(u *store.User, ids []int64, name string) {
	if len(ids) == 0 {
		return
	}
	if u != nil {
		o.moveTo(u)
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	r := o.c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	r.s.Queue, _ = uniqueIDs(ids[:min(maxQueue, len(ids))], 0)
	r.s.Index, r.s.PosMs, r.s.TsMs = 0, 0, nowMs()
	r.s.Src, r.s.Active, r.s.Playing = name, o.c.dev.ID, true
	r.s.Shuffle, r.s.Endless, r.s.Repeat = false, false, "off"
	r.orig, r.curSong = nil, 0
	o.c.h.loadTrack(r)
	o.c.h.pushState(r)
	o.c.h.pushDevices(r)
}

// ---- hidden speakers ----

// A speaker can be hidden by an admin (a TV's DLNA renderer nobody wants in the list): it is left out of every device
// list, cannot be picked or controlled, and stays hidden across restarts. The setting keeps id → name, so a hidden
// speaker that is off can still be shown again.
const hiddenSetting = "speakers_hidden"

func (h *Hub) hiddenSpeakers() map[string]string {
	if p := h.hidden.Load(); p != nil {
		return *p
	}
	m := map[string]string{}
	if h.st != nil {
		_ = json.Unmarshal([]byte(h.st.Setting(hiddenSetting)), &m)
	}
	h.hidden.Store(&m)
	return m
}

func (h *Hub) speakerHidden(id string) bool {
	if !strings.HasPrefix(id, "speaker-") {
		return false
	}
	_, ok := h.hiddenSpeakers()[id]
	return ok
}

// SpeakerInfo is a speaker as the admin's list shows it.
type SpeakerInfo struct {
	ID, Name string
	Hidden   bool
	Found    bool // discovered just now
}

// Speakers lists the speakers found and the hidden ones, by name.
func (h *Hub) Speakers() []SpeakerInfo {
	hidden := h.hiddenSpeakers()
	h.share.mu.Lock()
	out := make([]SpeakerInfo, 0, len(h.share.outs)+len(hidden))
	for id, o := range h.share.outs {
		_, hid := hidden[id]
		out = append(out, SpeakerInfo{ID: id, Name: o.c.dev.Name, Hidden: hid, Found: true})
	}
	h.share.mu.Unlock()
	for id, name := range hidden {
		if !slices.ContainsFunc(out, func(s SpeakerInfo) bool { return s.ID == id }) {
			out = append(out, SpeakerInfo{ID: id, Name: name, Hidden: true})
		}
	}
	slices.SortFunc(out, func(a, b SpeakerInfo) int { return strings.Compare(a.Name+a.ID, b.Name+b.ID) })
	return out
}

// HideSpeaker hides a speaker, or shows it again. Hiding one that plays stops it there.
func (h *Hub) HideSpeaker(id string, hide bool) error {
	if !strings.HasPrefix(id, "speaker-") {
		return errors.New("not a speaker")
	}
	h.hideMu.Lock()
	m := maps.Clone(h.hiddenSpeakers())
	o := h.output(id)
	if hide {
		name := m[id]
		if o != nil {
			name = o.c.dev.Name
		}
		m[id] = name
	} else {
		delete(m, id)
	}
	b, _ := json.Marshal(m)
	var err error
	if h.st != nil {
		err = h.st.SetSetting(hiddenSetting, string(b))
	}
	if err == nil {
		h.hidden.Store(&m)
	}
	h.hideMu.Unlock()
	if err != nil {
		return err
	}
	if hide && o != nil {
		o.mu.Lock()
		r := o.c.rm
		r.mu.Lock()
		if r.s.Active == id {
			r.settle()
			r.s.Active, r.s.Playing = "", false
			h.pushState(r)
		}
		r.mu.Unlock()
		o.mu.Unlock()
	}
	h.pushDevicesAll()
	return nil
}

// The driver consumes requested state. Clients see the last observation,
// even while a play, pause or seek request is in flight.
type rendererSample struct {
	device, status          string
	song, pos, at, duration int64
	volume                  int
}

func (s State) linkPlaying() bool {
	return strings.HasPrefix(s.Active, "speaker-linkplay-") && s.SpeakerPreset == ""
}

func (r *room) publicState() State {
	s := r.s
	if !s.linkPlaying() {
		return s
	}
	a := r.observed
	if a.device != s.Active || s.Track == nil || a.song != s.Track.ID {
		if s.Playing {
			s.RendererStatus = "pending"
			s.Playing = false
		}
		return s
	}
	s.RendererStatus = a.status
	s.Playing = a.status == "play"
	s.PosMs, s.TsMs, s.Volume = a.pos, a.at, a.volume
	if a.duration > 0 {
		track := *s.Track
		track.Dur = int(a.duration / 1000)
		s.Track = &track
	}
	return s
}

// ObserveLinkPlay discards responses to requests superseded during network I/O.
func (o *Output) ObserveLinkPlay(s State, status string, pos, duration int64, volume int) bool {
	o.mu.Lock()
	defer o.mu.Unlock()
	r := o.c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.s.Active != o.c.dev.ID || r.s.V != s.V || r.s.Track == nil || s.Track == nil || r.s.Track.ID != s.Track.ID || r.s.Index != s.Index {
		return false
	}
	a := r.observed
	if a.device == "" {
		a = rendererSample{device: r.s.Active, song: s.Track.ID, pos: s.PosMs, volume: s.Volume}
	}
	if status == "unknown" && a.status == "unknown" && pos < 0 && volume < 0 {
		return true
	}
	a.status = status
	if pos >= 0 {
		a.pos = pos
	}
	if duration > 0 {
		a.duration = duration
	}
	if volume >= 0 && volume <= 100 {
		a.volume = volume
	}
	a.at = nowMs()
	r.observed = a
	if status == "play" || status == "pause" {
		changed := r.s.Playing != (status == "play") || r.s.Volume != a.volume
		r.s.Playing = status == "play"
		r.s.Volume = a.volume
		r.s.PosMs, r.s.TsMs = a.pos, a.at
		r.posDirty = true
		if r.s.Playing {
			o.c.h.maybeCount(r, a.pos)
		}
		if changed {
			o.c.h.pushState(r)
			return true
		}
	}
	r.broadcastState()
	o.c.h.trackNow(r)
	return true
}

func (o *Output) Unavailable() bool { return o.c.unavailable.Load() }

// Disconnect preserves the queue independently of discovery. Only a
// subsequent explicit transfer may resume interrupted playback.
func (o *Output) Disconnect() {
	o.mu.Lock()
	r := o.c.rm
	r.mu.Lock()
	o.c.unavailable.Store(true)
	if r.s.Active == o.c.dev.ID {
		r.s.PosMs = r.publicState().PosMs
		if r.s.Playing {
			r.resumeOutput = o.c.dev.ID
		}
		r.s.Active, r.s.Playing, r.s.SpeakerPreset = "", false, ""
		o.c.h.pushState(r)
	}
	r.mu.Unlock()
	o.mu.Unlock()
	o.c.h.pushDevicesAll()
}

func (o *Output) Rediscovered() {
	if o.c.unavailable.Swap(false) {
		o.c.h.pushDevicesAll()
	}
}
