package speaker

import (
	"beesonic/internal/api"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

type linkPlay struct {
	id            string
	preset        int
	names         []string
	lastTitle     string
	mu            sync.RWMutex
	addr          string
	started       bool
	last          int64
	sliceDuration int64
	pending       int64
}

var localHTTP = &http.Client{Timeout: 4 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

var errLinkPlayUnavailable = errors.New("LinkPlay unavailable")

func (l *linkPlay) request(cmd string) ([]byte, error) {
	l.mu.RLock()
	addr := l.addr
	l.mu.RUnlock()
	r, err := localHTTP.Get("http://" + addr + "/httpapi.asp?command=" + cmd)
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
	l.last = 0
	l.sliceDuration = 0
	l.pending = pos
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
		if err := l.command(fmt.Sprintf("seek:%d", n/1000)); err != nil {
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
func (l *linkPlay) poll() (status, error) {
	b, err := l.request("getPlayerStatus")
	if err != nil {
		return status{}, err
	}
	var d struct{ Status, Curpos, Totlen, Mode, Vol string }
	if err = json.Unmarshal(b, &d); err != nil {
		return status{}, err
	}
	pos, _ := strconv.ParseInt(d.Curpos, 10, 64)
	total, _ := strconv.ParseInt(d.Totlen, 10, 64)
	// Without the original Xing header, LinkPlay can overestimate a
	// resumed VBR stream's duration. Its position is relative to the slice.
	if l.sliceDuration > 0 {
		total = l.sliceDuration
	}
	vol, _ := strconv.Atoi(d.Vol)
	s := status{pos: pos, vol: vol}
	switch d.Status {
	// Audio Pro C5I firmware 4.2 reports "none" during URL playback.
	case "play", "playing", "none":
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
		l.last = max(total-pos, 0)
	case "pause", "paused":
		s.paused = true
	case "stop", "stopped":
		if !l.started {
			s.waiting = true
		} else if l.last <= 3500 || (total > 0 && pos > 0 && total-pos <= 3500) {
			s.finished = true
		} else {
			return s, fmt.Errorf("speaker stopped")
		}
	default:
		s.waiting = true
	}
	return s, nil
}
func (l *linkPlay) close() {}
