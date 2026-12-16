package api

import (
	"beesonic/internal/store"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestSpeakerAccountScope(t *testing.T) {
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
	s := &OutputStreams{Server: New(st, nil, nil, nil, t.TempDir())}
	s.RegisterControls()
	ch, remove := s.AttachControls(owner.ID, "speaker-test")
	defer remove()
	call := func(user, method string) string {
		req := httptest.NewRequest(method, "/rest/speakerControl?f=json&u="+user+"&p=test-password", strings.NewReader("device=speaker-test&action=eq&value=2"))
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		w := httptest.NewRecorder()
		s.Server.ServeHTTP(w, req)
		return w.Body.String()
	}
	if !strings.Contains(call("other", "POST"), "failed") || !strings.Contains(call("listener", "GET"), "failed") {
		t.Fatal("access restriction failed")
	}
	done := make(chan struct{})
	defer close(done)
	go func() {
		select {
		case cmd := <-ch:
			if cmd.Action != "eq" || cmd.Value != 2 {
				t.Error("wrong command")
			}
			cmd.Reply <- SpeakerSettings{EQ: cmd.Value}
		case <-done:
		}
	}()
	if b := call("listener", "POST"); !strings.Contains(b, `"eq":2`) {
		t.Fatal(b)
	}
}
