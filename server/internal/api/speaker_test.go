package api

import (
	"beesonic/internal/hub"
	"beesonic/internal/store"
	"context"
	"net/http/httptest"
	"strings"
	"testing"
)

// A speaker is the home's: every account at home reaches its controls, by its device id; only a POST changes it.
func TestSpeakerControlsAreTheHomes(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	owner, err := st.CreateUser("listener", "test-password", "", false)
	if err != nil {
		t.Fatal(err)
	}
	if _, err = st.CreateUser("other", "test-password", "", false); err != nil {
		t.Fatal(err)
	}
	h := hub.New(st)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	o := h.AddOutput(ctx, owner, "test", "Test")
	defer o.Close()
	s := &OutputStreams{Server: New(st, nil, nil, nil, t.TempDir())}
	s.Server.Hub = h
	s.RegisterControls()
	ch, remove := s.AttachControls("speaker-test")
	defer remove()
	call := func(user, method, remote string) string {
		req := httptest.NewRequest(method, "/rest/speakerControl?f=json&u="+user+"&p=test-password", strings.NewReader("device=speaker-test&action=eq&value=2"))
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		req.RemoteAddr = remote
		w := httptest.NewRecorder()
		s.Server.ServeHTTP(w, req)
		return w.Body.String()
	}
	if !strings.Contains(call("listener", "GET", "192.168.1.5:1"), "failed") || !strings.Contains(call("listener", "POST", "198.51.100.9:1"), "failed") {
		t.Fatal("a GET, or a request from outside the home, reached the speaker")
	}
	done := make(chan struct{})
	defer close(done)
	go func() {
		for {
			select {
			case cmd := <-ch:
				if cmd.Action != "eq" || cmd.Value != 2 || cmd.User == nil {
					t.Error("wrong command")
				}
				cmd.Reply <- SpeakerSettings{EQ: cmd.Value}
			case <-done:
				return
			}
		}
	}()
	for _, u := range []string{"listener", "other"} {
		if b := call(u, "POST", "192.168.1.5:1"); !strings.Contains(b, `"eq":2`) {
			t.Fatal(u, b)
		}
	}
}
