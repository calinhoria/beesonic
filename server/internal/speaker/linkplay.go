package speaker

import (
	"beesonic/internal/api"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

type linkPlay struct {
	id        string
	preset    int
	names     []string
	lastTitle string
	mu        sync.RWMutex
	addr      string
	started   bool
	last      int64
	pending   int64
}

var localHTTP = &http.Client{Timeout: 4 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func (l *linkPlay) request(cmd string) ([]byte, error) {
	l.mu.RLock()
	addr := l.addr
	l.mu.RUnlock()
	r, err := localHTTP.Get("http://" + addr + "/httpapi.asp?command=" + cmd)
	if err != nil {
		return nil, fmt.Errorf("LinkPlay unavailable")
	}
	defer r.Body.Close()
	b, err := io.ReadAll(io.LimitReader(r.Body, 65536))
	if err != nil || r.StatusCode != 200 || strings.HasPrefix(string(b), "FAIL") {
		return nil, fmt.Errorf("LinkPlay command failed")
	}
	return b, nil
}
func (l *linkPlay) command(cmd string) error {
	_, err := l.request("setPlayerCmd:" + cmd)
	return err
}
func (l *linkPlay) load(t api.OutputTrack, pos int64) error {
	l.preset = 0
	l.started = false
	l.last = 0
	l.pending = pos
	return l.command("play:" + t.URL)
}
func (l *linkPlay) control(cmd string, n int64) error {
	switch cmd {
	case "seek":
		return l.command(fmt.Sprintf("seek:%d", n/1000))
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
			n := l.pending
			l.pending = 0
			return status{waiting: true}, l.control("seek", n)
		}
		l.last = max(total-pos, 0)
	case "pause", "paused":
		s.paused = true
	case "stop", "stopped":
		if !l.started {
			s.waiting = true
		} else if l.last <= 3500 {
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
