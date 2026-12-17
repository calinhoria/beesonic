package speaker

import (
	"beesonic/internal/api"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

type linkPlay struct {
	id           string
	preset       int
	names        []string
	lastTitle    string
	mu           sync.RWMutex
	addr         string
	started      bool
	selected     func() bool
	rediscovered func()
	pending      int64
	lastPos      int64
}

var localHTTP = &http.Client{Timeout: 4 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

var statusHTTP = &http.Client{Timeout: 2 * time.Second, CheckRedirect: localHTTP.CheckRedirect}

var errLinkPlayUnavailable = errors.New("LinkPlay unavailable")

func (l *linkPlay) request(cmd string) ([]byte, error) {
	l.mu.RLock()
	addr := l.addr
	l.mu.RUnlock()
	client := localHTTP
	if cmd == "getPlayerStatus" {
		client = statusHTTP
	}
	r, err := client.Get("http://" + addr + "/httpapi.asp?command=" + cmd)
	if err != nil {
		return nil, errLinkPlayUnavailable
	}
	defer r.Body.Close()
	b, err := io.ReadAll(io.LimitReader(r.Body, 65536))
	if err != nil || r.StatusCode >= 500 {
		return nil, errLinkPlayUnavailable
	}
	if r.StatusCode != 200 || strings.HasPrefix(string(b), "FAIL") {
		return nil, fmt.Errorf("LinkPlay command failed")
	}
	return b, nil
}
func (l *linkPlay) command(cmd string) error {
	_, err := l.request("setPlayerCmd:" + cmd)
	return err
}
func (l *linkPlay) load(t api.OutputTrack, pos int64) error {
	if err := l.command("play:" + t.URL); err != nil {
		return err
	}
	l.preset = 0
	l.started = false
	l.pending = pos
	l.lastPos = -1
	return nil
}

// leavePreset reports whether the driver still needs to retry the stop.
func (l *linkPlay) leavePreset(stop bool) (bool, error) {
	var err error
	if stop {
		err = l.command("stop")
		if errors.Is(err, errLinkPlayUnavailable) {
			return true, err
		}
	}
	l.preset = 0
	return false, err
}

func (l *linkPlay) control(cmd string, n int64) error {
	switch cmd {
	case "seek":
		log.Printf("LinkPlay seek requested: %d ms", n)
		if err := l.command(fmt.Sprintf("seek:%d", (n+500)/1000)); err != nil {
			return err
		}
		l.pending = 0
		return nil
	case "volume":
		return l.command(fmt.Sprintf("vol:%d", n))
	case "play":
		return l.command("resume")
	}
	return l.command(cmd)
}

// Discovery can succeed while the player service is still booting.
func (l *linkPlay) statusAvailable() bool {
	b, err := l.request("getPlayerStatus")
	var reply struct{ Status string }
	return err == nil && json.Unmarshal(b, &reply) == nil && reply.Status != ""
}

func (l *linkPlay) poll() (status, error) {
	sent := time.Now()
	b, err := l.request("getPlayerStatus")
	rtt := time.Since(sent)
	if err != nil {
		return status{}, errLinkPlayUnavailable
	}
	var d struct{ Status, Curpos, Totlen, Mode, Vol string }
	if err = json.Unmarshal(b, &d); err != nil || d.Status == "" {
		return status{}, errLinkPlayUnavailable
	}
	pos, posErr := strconv.ParseInt(d.Curpos, 10, 64)
	total, _ := strconv.ParseInt(d.Totlen, 10, 64)
	vol, volErr := strconv.Atoi(d.Vol)
	if volErr != nil {
		vol = -1
	}
	s := status{pos: pos, vol: vol, duration: total}
	if posErr != nil {
		s.pos = -1
	}
	advanced := l.lastPos >= 0 && s.pos > l.lastPos
	l.lastPos = s.pos
	if (d.Status == "play" || d.Status == "playing" || d.Status == "pause" || d.Status == "paused") && s.pos < 0 {
		s.unknown = true
		return s, nil
	}
	switch d.Status {
	case "play", "playing":
		if d.Mode != "10" && d.Mode != "0" {
			return s, fmt.Errorf("speaker changed source (%s)", d.Mode)
		}
		l.started = true
		if l.pending >= 1000 {
			if err := l.control("seek", l.pending); err != nil {
				return status{}, err
			}
			return status{seekConfirmed: true}, nil
		}
	case "none":
		// About 19 s before the end Birou reports "none" while it keeps
		// playing, apparently preparing a gapless next track. Only the
		// clock tells.
		if !l.started || !advanced {
			s.unknown = true
		}
	case "pause", "paused":
		s.paused = true
	case "stop", "stopped":
		// Stop before the first play report is part of loading. Explicit
		// BeeSonic stops release the stream before the next poll.
		s.waiting = !l.started
		s.finished = l.started
	default:
		s.unknown = true
	}
	// During loading Birou can still report the preceding track's times.
	if !l.started && (s.waiting || s.unknown) {
		s.pos, s.duration = -1, 0
	}
	// The speaker read its clock about halfway through the request; the
	// song has moved on by the return half when the reply arrives.
	if !s.paused && !s.unknown && !s.waiting && !s.finished && s.pos >= 0 {
		s.pos += rtt.Milliseconds() / 2
	}
	return s, nil
}
func (l *linkPlay) close() {}
