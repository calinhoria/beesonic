// Package speaker drives receivers as account-scoped outputs of the playback hub.
package speaker

import (
	"beesonic/internal/api"
	"beesonic/internal/hub"
	"beesonic/internal/store"
	"context"
	"fmt"
	"github.com/vishen/go-chromecast/dns"
	"log"
	"net"
	"time"
)

type status struct {
	pos                       int64
	vol                       int
	paused, finished, waiting bool
}
type receiver interface {
	load(url, mime, title, artist string, pos int64) error
	control(cmd string, n int64) error
	poll() (status, error)
	close()
}

func Run(ctx context.Context, h *hub.Hub, streams *api.OutputStreams, user, link string) {
	u, err := streams.Server.St.UserByName(user)
	if err != nil || u == nil {
		log.Print("speaker account unavailable")
		return
	}
	go discoverLinkPlay(ctx, link, func(child context.Context, id, name string, device *linkPlay) <-chan struct{} {
		device.id = "speaker-linkplay-" + id
		o := h.AddOutput(child, u, "linkplay-"+id, name+" · LinkPlay")
		go drive(o, streams, u, device)
		return o.Done()
	})
	type found struct {
		cancel context.CancelFunc
		seen   time.Time
		addr   string
	}
	devices := map[string]found{}
	for ctx.Err() == nil {
		scan, cancel := context.WithTimeout(ctx, 6*time.Second)
		ch, err := dns.DiscoverCastDNSEntries(scan, nil)
		if err == nil {
			for d := range ch {
				if !d.AddrV4.IsPrivate() || d.UUID == "" || d.Port < 1 {
					continue
				}
				addr := net.JoinHostPort(d.GetAddr(), fmt.Sprint(d.Port))
				prev := devices[d.UUID]
				if prev.addr != addr {
					if prev.cancel != nil {
						prev.cancel()
					}
					child, stop := context.WithCancel(ctx)
					prev = found{cancel: stop, addr: addr}
					go drive(h.AddOutput(child, u, "cast-"+d.UUID, d.DeviceName+" · Google Cast"), streams, u, &cast{addr: addr})
					log.Printf("Cast output discovered: %s", d.DeviceName)
				}
				prev.seen = time.Now()
				devices[d.UUID] = prev
			}
		}
		cancel()
		for id, d := range devices {
			if time.Since(d.seen) > 3*time.Minute {
				d.cancel()
				delete(devices, id)
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(24 * time.Second):
		}
	}
}

func drive(o *hub.Output, streams *api.OutputStreams, u *store.User, d receiver) {
	defer o.Close()
	link, _ := d.(*linkPlay)
	var controls chan api.SpeakerCommand
	if link != nil && link.id != "" {
		var detach func()
		controls, detach = streams.AttachControls(u.ID, link.id)
		defer detach()
	}
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	var release func()
	var song int64
	var playing bool
	var volume int
	var loaded time.Time
	var version int64
	var pos, stamp int64
	clear := func(stop bool) {
		if release != nil {
			if stop {
				_ = d.control("stop", 0)
			}
			release()
			release = nil
		}
		song = 0
		d.close()
	}
	defer func() { clear(true) }()
	step := func(poll bool) error {
		s := o.Snapshot()
		if s.Track == nil || s.Active == "" {
			if song != 0 {
				clear(true)
			}
			return nil
		}
		if song != s.Track.ID {
			if !s.Playing {
				if song != 0 {
					clear(true)
				}
				return nil
			}
			if release != nil {
				release()
				release = nil
			}
			url, mime, revoke, err := streams.Open(u.ID, s.Track.ID)
			if err != nil {
				return err
			}
			release = revoke
			if err = d.load(url, mime, s.Track.Title, s.Track.Artist, s.PosMs); err != nil {
				return err
			}
			song = s.Track.ID
			playing = true
			volume = s.Volume
			loaded = time.Now()
			version = s.V
			pos = s.PosMs
			stamp = time.Now().UnixMilli()
			log.Printf("speaker playback started: track %d", song)
			return nil
		}
		if version != s.V {
			expected := pos
			if playing {
				expected += time.Now().UnixMilli() - stamp
			}
			if diff := s.PosMs - expected; diff > 1800 || diff < -1800 {
				if err := d.control("seek", s.PosMs); err != nil {
					return err
				}
			}
			if playing != s.Playing {
				cmd := "pause"
				if s.Playing {
					cmd = "play"
				}
				if err := d.control(cmd, 0); err != nil {
					return err
				}
				playing = s.Playing
			}
			if volume != s.Volume {
				if err := d.control("volume", int64(s.Volume)); err != nil {
					return err
				}
				volume = s.Volume
			}
			version = s.V
			pos = s.PosMs
			stamp = time.Now().UnixMilli()
		}
		if !poll {
			return nil
		}
		state, err := d.poll()
		if err != nil {
			return err
		}
		if state.waiting {
			if time.Since(loaded) > 20*time.Second {
				return fmt.Errorf("receiver timed out")
			}
			return nil
		}
		if state.finished {
			clear(false)
			o.Report(s, 0, true)
			return nil
		}
		pos = state.pos
		stamp = time.Now().UnixMilli()
		o.Report(s, pos, false)
		if playing == state.paused || state.vol != volume {
			playing = !state.paused
			volume = state.vol
			o.Controls(s, playing, volume)
		}
		return nil
	}
	for {
		poll := false
		select {
		case <-o.Done():
			return
		case cmd := <-controls:
			settings, takeover := link.settings(cmd)
			if takeover {
				// A hardware preset replaces the network stream. Do not send
				// STOP to the speaker after the station has started.
				clear(false)
				o.Fail()
			}
			cmd.Reply <- settings
			continue
		case <-o.Changes():
		case <-tick.C:
			poll = true
		}
		if err := step(poll); err != nil {
			log.Printf("speaker: %v", err)
			clear(false)
			o.Fail()
		}
	}
}
