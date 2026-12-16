package speaker

import (
	"beesonic/internal/api"
	"beesonic/internal/hub"
	"beesonic/internal/store"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/coder/websocket"
)

func TestSlotPreservesNeighbors(t *testing.T) {
	raw := "<KeyList><Key1></Key1><Key2><Name>A &amp; B</Name></Key2></KeyList>"
	prefix, old, suffix, ok := slot(raw, 1)
	if !ok || old != "" {
		t.Fatal("empty slot unavailable")
	}
	body := keyBody("Rock & Roll", "http://host/example")
	edited := prefix + body + suffix
	_, other, _, ok := slot(edited, 2)
	if !ok || other != "<Name>A &amp; B</Name>" {
		t.Fatal("changed neighbor")
	}
	names := presetNames([]byte("<Envelope><Body><GetKeyMappingResponse><QueueContext>"+escaped(edited)+"</QueueContext></GetKeyMappingResponse></Body></Envelope>"), 2)
	if len(names) != 2 || names[0] != "Rock & Roll" {
		t.Fatal(names)
	}
}

func TestConnectedStationVolume(t *testing.T) {
	dir := t.TempDir()
	st, err := store.Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	u, err := st.CreateUser("listener", "test-password", "", false)
	if err != nil {
		t.Fatal(err)
	}
	h := hub.New(st)
	streams := &api.OutputStreams{Server: api.New(st, h, nil, nil, dir)}
	var vol atomic.Int32
	vol.Store(21)
	speaker := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		cmd := r.URL.Query().Get("command")
		if cmd == "setPlayerCmd:vol:26" {
			vol.Store(26)
		}
		fmt.Fprintf(w, `{"status":"play","mode":"10","Title":"526164696F","vol":"%d"}`, vol.Load())
	}))
	defer speaker.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	o := h.AddOutput(ctx, u, "linkplay-test", "Birou")
	done := make(chan struct{})
	go func() {
		defer close(done)
		drive(o, streams, u, &linkPlay{addr: strings.TrimPrefix(speaker.URL, "http://"), names: []string{"Radio"}})
	}()
	defer func() { cancel(); <-done }()
	ws := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { h.Serve(w, r, u) }))
	defer ws.Close()
	c, _, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(ws.URL, "http")+"?device=phone", nil)
	if err != nil {
		t.Fatal(err)
	}
	defer c.CloseNow()
	send := func(m map[string]any) {
		m["t"] = "cmd"
		b, _ := json.Marshal(m)
		if err := c.Write(ctx, websocket.MessageText, b); err != nil {
			t.Fatal(err)
		}
	}
	send(map[string]any{"c": "transfer", "device": "speaker-linkplay-test"})
	for o.Snapshot().SpeakerPreset == "" && ctx.Err() == nil {
		time.Sleep(10 * time.Millisecond)
	}
	if s := o.Snapshot(); s.SpeakerPreset != "Radio" || s.Volume != 21 {
		t.Fatal(s)
	}
	send(map[string]any{"c": "volume", "vol": 26})
	for vol.Load() != 26 && ctx.Err() == nil {
		time.Sleep(10 * time.Millisecond)
	}
	if vol.Load() != 26 {
		t.Fatal("station volume not routed")
	}
}
