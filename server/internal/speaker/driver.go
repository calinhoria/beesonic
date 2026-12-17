// Package speaker drives receivers as account-scoped outputs of the playback hub.
package speaker

import (
	"beesonic/internal/api"
	"beesonic/internal/hub"
	"beesonic/internal/store"
	"context"
	"errors"
	"fmt"
	"github.com/vishen/go-chromecast/dns"
	"io"
	"log"
	"net"
	"time"
)

type status struct {
	duration                  int64
	unknown                   bool
	pos                       int64
	vol                       int
	paused, finished, waiting bool
	seekConfirmed             bool
}
type receiver interface {
	load(t api.OutputTrack, pos int64) error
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
		device.selected = func() bool { return o.Unavailable() || o.Snapshot().Active != "" }
		device.rediscovered = func() {
			if o.Unavailable() && device.statusAvailable() {
				o.Rediscovered()
			}
		}
		go drive(o, streams, u, device)
		return o.Done()
	})
	go discoverDLNA(ctx, func(child context.Context, id, name string, d *dlna) <-chan struct{} {
		o := h.AddOutput(child, u, "dlna-"+id, name+" · DLNA")
		d.rediscovered = o.Rediscovered
		go drive(o, streams, u, d)
		return o.Done()
	})
	type found struct {
		output  *hub.Output
		stopped <-chan struct{}
		cancel  context.CancelFunc
		seen    time.Time
		addr    string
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
						<-prev.stopped
					}
					child, stop := context.WithCancel(ctx)
					output := h.AddOutput(child, u, "cast-"+d.UUID, d.DeviceName+" · Google Cast")
					stopped := make(chan struct{})
					prev = found{cancel: stop, addr: addr, output: output, stopped: stopped}
					go func() {
						defer close(stopped)
						drive(output, streams, u, &cast{addr: addr})
					}()
					log.Printf("Cast output discovered: %s", d.DeviceName)
				}
				prev.output.Rediscovered()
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

func lostConnection(err error) bool {
	var networkError net.Error
	return errors.As(err, &networkError) || errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF)
}

func drive(o *hub.Output, streams *api.OutputStreams, u *store.User, d receiver) {
	defer o.Close()
	link, _ := d.(*linkPlay)
	var controls chan api.SpeakerCommand
	var bank *presetBank
	var triggers <-chan savedKey
	if link != nil && link.id != "" {
		bank = newBank(link, streams, u.ID)
		defer bank.close()
		triggers = bank.trigger
		var detach func()
		controls, detach = streams.AttachControls(link.id)
		defer detach()
	}
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	var release func()
	var song int64
	var playing bool
	var volume int
	var station, idleSelected bool
	var loaded time.Time
	var version int64
	var seekID uint64
	var pos, stamp int64
	var failures int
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
	stopTrack := func() error {
		if link == nil {
			clear(true)
			return nil
		}
		if err := link.control("stop", 0); err != nil {
			return err
		}
		clear(false)
		return nil
	}
	step := func(poll bool) error {
		s := o.Snapshot()
		if o.Unavailable() {
			return nil
		}
		if station {
			if s.Active == "" || s.Playing || s.SpeakerPreset == "" {
				var err error
				station, err = link.leavePreset(!s.Playing)
				if err != nil {
					return err
				}
			} else {
				if s.Volume != volume {
					if err := link.control("volume", int64(s.Volume)); err != nil {
						return err
					}
					volume = s.Volume
				} else if poll {
					st, _ := link.settings(api.SpeakerCommand{Action: "status"})
					if st.Error != "" {
						return errLinkPlayUnavailable
					}
					if st.Preset > 0 && st.Preset <= len(link.names) && link.names[st.Preset-1] != s.SpeakerPreset {
						o.Station(link.names[st.Preset-1], st.Volume)
						volume = st.Volume
					} else if st.Preset == 0 {
						station = false
						o.Station("", st.Volume)
					} else if st.Volume != volume {
						volume = st.Volume
						o.Controls(s, false, volume)
					}
				}
				return nil
			}
		}
		// The user can select a speaker that is already playing from its
		// physical buttons. Do not copy the phone volume onto it on connect.
		if link != nil && !station && s.Active != "" && !s.Playing && song == 0 {
			if idleSelected && s.Volume != volume {
				if err := link.control("volume", int64(s.Volume)); err != nil {
					return err
				}
				volume = s.Volume
			} else if !idleSelected || poll {
				remote, _ := link.settings(api.SpeakerCommand{Action: "status"})
				if remote.Error != "" {
					return errLinkPlayUnavailable
				}
				volume = remote.Volume
				idleSelected = true
				if remote.Preset != 0 && remote.Preset <= len(link.names) {
					station = true
					o.Station(link.names[remote.Preset-1], volume)
				} else if volume != s.Volume {
					o.Controls(s, false, volume)
				}
			}
			return nil
		}
		idleSelected = false
		if s.Track == nil || s.Active == "" {
			if song != 0 {
				return stopTrack()
			}
			return nil
		}
		if song != s.Track.ID {
			if !s.Playing {
				if song != 0 {
					return stopTrack()
				}
				return nil
			}
			// The holder's library: the speaker may have changed hands since it started.
			track, revoke, err := streams.OpenLAN(o.User().ID, s.Track.ID)
			if err != nil {
				return err
			}
			if err = d.load(track, s.PosMs); err != nil {
				if link == nil || !errors.Is(err, errLinkPlayUnavailable) {
					revoke()
					return err
				}
				// The speaker may already have accepted the URL. Keep it
				// valid and poll for confirmation instead of replaying LOAD.
				link.pending, link.started = 0, false
			}
			if release != nil {
				release()
			}
			release = revoke
			song = s.Track.ID
			playing = true
			volume = s.Volume
			loaded = time.Now()
			version = s.V
			pos = s.PosMs
			stamp = time.Now().UnixMilli()
			seekID = s.SeekID
			if err != nil {
				return err
			}
			log.Printf("speaker load accepted: track %d", song)
			return nil
		}
		if version != s.V {
			seek := s.SeekID != seekID
			if link == nil {
				expected := pos
				if playing {
					expected += time.Now().UnixMilli() - stamp
				}
				diff := s.PosMs - expected
				seek = diff > 1800 || diff < -1800
			}
			if seek {
				if err := d.control("seek", s.PosMs); err != nil {
					return err
				}
				seekID = s.SeekID
			}
			if playing != s.Playing {
				cmd := "pause"
				if s.Playing {
					cmd = "play"
				}
				if err := d.control(cmd, 0); err != nil {
					if link != nil && cmd == "play" && errors.Is(err, errLinkPlayUnavailable) {
						// Reconcile the uncertain result with the next poll.
						playing = true
					}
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
		if link != nil && failures > 0 && err == nil && state.waiting {
			clear(false)
			o.Fail()
			return nil
		}
		if link != nil && (err != nil || state.unknown || state.waiting || state.seekConfirmed) {
			if err != nil || state.seekConfirmed {
				o.ObserveLinkPlay(s, "unknown", -1, 0, -1)
			} else {
				o.ObserveLinkPlay(s, "unknown", state.pos, state.duration, state.vol)
			}
			return err
		}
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
			if link != nil && (!s.Playing || failures > 0) {
				clear(false)
				if s.Playing {
					o.Fail()
				}
				return nil
			}
			clear(false)
			o.Report(s, 0, true)
			return nil
		}
		if link != nil {
			name := "play"
			if state.paused {
				name = "pause"
			}
			if o.ObserveLinkPlay(s, name, state.pos, state.duration, state.vol) {
				playing = !state.paused
				if state.vol >= 0 {
					volume = state.vol
				}
			}
			return nil
		}
		pos = state.pos
		stamp = time.Now().UnixMilli()
		o.Report(s, pos, false)
		// A renderer that cannot tell its volume (-1) keeps the session's.
		if playing == state.paused || (state.vol >= 0 && state.vol != volume) {
			playing = !state.paused
			if state.vol >= 0 {
				volume = state.vol
			}
			o.Controls(s, playing, volume)
		}
		return nil
	}
	for {
		poll := false
		select {
		case <-o.Done():
			return
		case key := <-triggers:
			if !bank.current(key) {
				continue
			}
			ids, name, err := bank.resolve(key)
			if err != nil {
				log.Print(err)
				continue
			}
			// The keys are the speaker's: what they play is in its own guest
			// session, as a TV's is, and touches nobody's queue.
			who, err := streams.Server.St.Guest(link.id)
			if err != nil {
				log.Print(err)
				continue
			}
			station = false
			link.preset = 0
			clear(false)
			o.Recall(who, ids, name)
			continue
		case cmd := <-controls:
			if cmd.Action == "save" {
				if err := bank.save(cmd); err != nil {
					cmd.Reply <- api.SpeakerSettings{Error: err.Error()}
					continue
				}
				cmd.Action = "read"
			}
			settings, takeover := link.settings(cmd)
			if takeover {
				// A hardware preset replaces the network stream. Do not send
				// STOP to the speaker after the station has started.
				clear(false)
				if settings.Preset > 0 && settings.Preset <= len(settings.Presets) {
					station = true
					volume = settings.Volume
					o.Station(settings.Presets[settings.Preset-1], volume)
				} else {
					o.Fail()
				}
			} else if cmd.Action == "stop" && settings.Error == "" && station {
				station = false
				o.Station("", settings.Volume)
			} else if cmd.Action == "volume" && settings.Error == "" {
				volume = settings.Volume
				snapshot := o.Snapshot()
				if snapshot.Active != "" {
					o.Controls(snapshot, snapshot.Playing, volume)
				}
			}
			cmd.Reply <- settings
			continue
		case <-o.Changes():
		case <-tick.C:
			poll = true
		}
		if failures > 0 && !poll {
			continue
		}
		if err := step(poll); err != nil {
			// A buffered stream can keep playing even if a LinkPlay control
			// request times out. Keep its stream and retry on the next tick.
			current := o.Snapshot()
			if errors.Is(err, errLinkPlayUnavailable) && link != nil && (song != 0 || station || current.Active != "") {
				if !station && current.Active != "" {
					o.ObserveLinkPlay(current, "unknown", -1, 0, -1)
				}
				failures++
				if failures >= 5 {
					log.Printf("LinkPlay %s unavailable after five failed requests", link.id)
					o.Disconnect()
					clear(false)
					station, idleSelected = false, false
					link.preset = 0
					failures = 0
					continue
				}
				if failures == 1 {
					log.Printf("speaker: %v, retrying control", err)
				}

				continue
			}
			log.Printf("speaker: %v", err)
			clear(false)
			if link == nil && lostConnection(err) {
				o.Disconnect()
			} else {
				o.Fail()
			}
		}
		failures = 0
	}
}
