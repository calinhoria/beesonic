package hub

import (
	"beesonic/internal/store"
	"context"
)

// Output participates in the existing transfer, progress and end-of-track protocol.
// Its lifetime is independent of browser and phone connections.
type Output struct {
	c   *conn
	ctx context.Context
}

func (h *Hub) AddOutput(ctx context.Context, u *store.User, id, name string) *Output {
	r := h.room(u.ID)
	ctx, cancel := context.WithCancel(ctx)
	c := &conn{h: h, rm: r, user: u, cancel: cancel, out: make(chan []byte, 128), dev: Device{ID: "speaker-" + id, Name: name, Type: "speaker"}}
	r.mu.Lock()
	defer r.mu.Unlock()
	r.conns[c] = struct{}{}
	h.pushDevices(r)
	return &Output{c, ctx}
}
func (o *Output) Done() <-chan struct{}  { return o.ctx.Done() }
func (o *Output) Changes() <-chan []byte { return o.c.out }
func (o *Output) Close()                 { o.c.close(); o.c.h.drop(o.c.rm, o.c) }
func (o *Output) Snapshot() State {
	r := o.c.rm
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.s.Active != o.c.dev.ID {
		return State{}
	}
	s := r.s
	s.Queue = nil
	if s.Playing {
		s.PosMs += max(0, nowMs()-s.TsMs)
	}
	return s
}
func (o *Output) Report(s State, pos int64, finished bool) {
	if s.Track == nil {
		return
	}
	m := &msg{Song: s.Track.ID, Index: &s.Index, Pos: &pos}
	if finished {
		o.c.h.ended(o.c, m)
	} else {
		o.c.h.progress(o.c, m)
	}
}
func (o *Output) Fail() {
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

func (o *Output) Recall(ids []int64, name string) {
	if len(ids) == 0 {
		return
	}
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
