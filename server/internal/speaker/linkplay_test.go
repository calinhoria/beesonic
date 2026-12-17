package speaker

import (
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestLeavePreset(t *testing.T) {
	for _, tc := range []struct {
		code  int
		body  string
		retry bool
	}{
		{503, "", true},
		{400, "", false},
		{200, "FAIL", false},
		{200, "OK", false},
	} {
		t.Run(fmt.Sprint(tc.code, tc.body), func(t *testing.T) {
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.URL.Query().Get("command") != "setPlayerCmd:stop" {
					t.Error("expected stop")
				}
				w.WriteHeader(tc.code)
				fmt.Fprint(w, tc.body)
			}))
			defer server.Close()
			l := linkPlay{addr: strings.TrimPrefix(server.URL, "http://"), preset: 2}
			retry, err := l.leavePreset(true)
			if retry != tc.retry || (l.preset == 2) != tc.retry || (err == nil) != (tc.body == "OK") {
				t.Fatalf("retry=%v preset=%d err=%v", retry, l.preset, err)
			}
		})
	}
}

func TestLinkPlaySeekRecovery(t *testing.T) {
	for _, manual := range []bool{false, true} {
		t.Run(fmt.Sprintf("manual=%v", manual), func(t *testing.T) {
			var attempts int
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				cmd := r.URL.Query().Get("command")
				if cmd == "getPlayerStatus" {
					fmt.Fprint(w, `{"status":"play","mode":"10","curpos":"500"}`)
					return
				}
				attempts++
				want := "setPlayerCmd:seek:30"
				if attempts == 2 && manual {
					want = "setPlayerCmd:seek:90"
				}
				if cmd != want || attempts > 2 {
					t.Errorf("unexpected command %s on attempt %d", cmd, attempts)
				}
				if attempts == 1 {
					w.WriteHeader(503)
				}
			}))
			defer server.Close()
			l := linkPlay{addr: strings.TrimPrefix(server.URL, "http://"), pending: 30000}
			if _, err := l.poll(); !errors.Is(err, errLinkPlayUnavailable) || l.pending != 30000 {
				t.Fatalf("initial seek: %v pending=%d", err, l.pending)
			}
			if manual {
				if err := l.control("seek", 90000); err != nil {
					t.Fatal(err)
				}
			} else if s, err := l.poll(); err != nil || !s.seekConfirmed || s.waiting {
				t.Fatalf("successful retry must bypass the expired load timeout: %+v %v", s, err)
			}
			if s, err := l.poll(); err != nil || s.seekConfirmed || s.pos != 500 || l.pending != 0 {
				t.Fatalf("unexpected poll after recovery: %+v %v pending=%d", s, err, l.pending)
			}
		})
	}
}

func TestLoadingIgnoresPreviousTrackClock(t *testing.T) {
	for _, name := range []string{"load", "stop", "none"} {
		t.Run(name, func(t *testing.T) {
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				fmt.Fprintf(w, `{"status":%q,"curpos":"104143","totlen":"122000"}`, name)
			}))
			defer server.Close()
			l := linkPlay{addr: strings.TrimPrefix(server.URL, "http://")}
			s, err := l.poll()
			if err != nil || s.pos != -1 || s.duration != 0 || s.finished {
				t.Fatalf("previous clock leaked: %+v %v", s, err)
			}
		})
	}
}

// Birou reports "none" for the buffered tail of a track while it keeps playing.
func TestBufferedTailKeepsPlaying(t *testing.T) {
	reports := []string{`"status":"play","curpos":"355000"`, `"status":"none","curpos":"356214"`, `"status":"none","curpos":"357236"`, `"status":"none","curpos":"357236"`}
	i := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, `{%s,"totlen":"365000","mode":"10","vol":"20"}`, reports[i])
		i++
	}))
	defer server.Close()
	l := linkPlay{addr: strings.TrimPrefix(server.URL, "http://")}
	for n, want := range []bool{false, false, false, true} {
		s, err := l.poll()
		if err != nil || s.unknown != want || s.paused || s.finished || s.waiting {
			t.Fatalf("report %d: %+v %v", n, s, err)
		}
	}
}

// A playing position moves on by half the request time; a paused one does not.
func TestPositionCountsReturnTrip(t *testing.T) {
	reports := []string{"play", "pause"}
	i := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		time.Sleep(200 * time.Millisecond)
		fmt.Fprintf(w, `{"status":%q,"curpos":"10000","totlen":"200000","mode":"10","vol":"20"}`, reports[i])
		i++
	}))
	defer server.Close()
	l := linkPlay{addr: strings.TrimPrefix(server.URL, "http://"), started: true}
	if s, err := l.poll(); err != nil || s.pos < 10090 || s.pos > 10140 {
		t.Fatalf("playing: %+v %v", s, err)
	}
	if s, err := l.poll(); err != nil || s.pos != 10000 || !s.paused {
		t.Fatalf("paused: %+v %v", s, err)
	}
}

func TestSeekRoundsToNearestSecond(t *testing.T) {
	var got []string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		got = append(got, r.URL.Query().Get("command"))
		fmt.Fprint(w, "OK")
	}))
	defer server.Close()
	l := linkPlay{addr: strings.TrimPrefix(server.URL, "http://")}
	for _, ms := range []int64{84900, 84400} {
		if err := l.control("seek", ms); err != nil {
			t.Fatal(err)
		}
	}
	if len(got) != 2 || got[0] != "setPlayerCmd:seek:85" || got[1] != "setPlayerCmd:seek:84" {
		t.Fatalf("seeks: %v", got)
	}
}
