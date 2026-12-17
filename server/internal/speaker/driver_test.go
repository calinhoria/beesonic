package speaker

import (
	"beesonic/internal/api"
	"beesonic/internal/hub"
	"beesonic/internal/store"
	"context"
	"github.com/coder/websocket"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestQueueAfterDisconnect(t *testing.T) {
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
	live := os.Getenv("TEST_LINKPLAY")
	file := dir + "/sample.mp3"
	if live != "" {
		file = os.Getenv("TEST_AUDIO")
	} else if err := os.WriteFile(file, []byte("sample"), 0600); err != nil {
		t.Fatal(err)
	}
	for _, sql := range []string{
		"INSERT INTO artists(id,name,album_count) VALUES(1,'Artist',1)",
		"INSERT INTO albums(id,artist_id,name,song_count,created) VALUES(1,1,'Album',2,0)",
	} {
		if _, err := st.DB.Exec(sql); err != nil {
			t.Fatal(err)
		}
	}
	for i, path := range []string{file, file + ".mp3"} {
		if i == 1 {
			path = dir + "/second.mp3"
			if err = os.Symlink(file, path); err != nil {
				t.Fatal(err)
			}
			defer os.Remove(path)
		}
		if _, err := st.DB.Exec("INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,created,duration,mime) VALUES(?,0,1,1,?,0,6,'Song',0,7,'audio/mpeg')", i+1, path); err != nil {
			t.Fatal(err)
		}
	}
	h := hub.New(st)
	streams := &api.OutputStreams{Server: api.New(st, h, nil, nil, dir)}
	if live == "" {
		track, release, err := streams.OpenLAN(u.ID, 1)
		if err != nil {
			t.Fatal(err)
		}
		release()
		if track.URL != "/speaker/1.mp3" || track.Cover != "/speaker/art/1.jpg" {
			t.Fatal(track.URL, track.Cover)
		}
		fresh := api.OutputStreams{Server: streams.Server}
		for _, tc := range []struct {
			addr, proxy string
			code        int
		}{
			{"192.168.1.7:1234", "", 206}, {"192.168.1.9:1234", "", 206}, {"203.0.113.1:1234", "", 404}, {"127.0.0.1:1234", "203.0.113.1", 404},
		} {
			req := httptest.NewRequest("GET", track.URL, nil)
			req.RemoteAddr = tc.addr
			req.Header.Set("X-Forwarded-For", tc.proxy)
			req.Header.Set("Range", "bytes=1-3")
			w := httptest.NewRecorder()
			fresh.ServeHTTP(w, req)
			if w.Code != tc.code || (tc.code == 206 && w.Body.String() != "amp") {
				t.Fatalf("%v: %d", tc, w.Code)
			}
		}
	}
	var fetched atomic.Int32
	web := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { streams.ServeHTTP(w, r); fetched.Add(1) }))
	if live != "" {
		web.Listener.Close()
		web.Listener, err = net.Listen("tcp", os.Getenv("TEST_BIND")+":0")
		if err != nil {
			t.Fatal(err)
		}
	}
	web.Start()
	defer web.Close()
	streams.Base = web.URL
	ws := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { h.Serve(w, r, u) }))
	defer ws.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
	defer cancel()
	o := h.AddOutput(ctx, u, "linkplay-test", "Test")
	var failedPoll, offline atomic.Bool
	var misses, recoverySeeks atomic.Int32
	var stopRequests, seeks, volumes atomic.Int32
	mocked := live == ""
	if live == "" {
		var playing atomic.Bool
		mock := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			cmd := r.URL.Query().Get("command")
			if cmd == "getPlayerStatus" && offline.Load() {
				misses.Add(1)
				http.Error(w, "offline", http.StatusServiceUnavailable)
				return
			}
			if url, ok := strings.CutPrefix(cmd, "setPlayerCmd:play:"); ok {
				resp, e := http.Get(url)
				if e != nil {
					t.Error(e)
					return
				}
				resp.Body.Close()
				if resp.StatusCode != 200 {
					t.Error(resp.Status)
				}
				playing.Store(true)
			} else if strings.HasPrefix(cmd, "setPlayerCmd:seek:") {
				if fetched.Load() == 3 && cmd == "setPlayerCmd:seek:1" {
					recoverySeeks.Add(1)
				} else {
					seeks.Add(1)
				}
			} else if strings.HasPrefix(cmd, "setPlayerCmd:vol:") {
				volumes.Add(1)
			} else if cmd == "setPlayerCmd:stop" {
				if stopRequests.Add(1) == 1 {
					http.Error(w, "unavailable", http.StatusServiceUnavailable)
					return
				}
				playing.Store(false)
			} else if playing.Load() && failedPoll.CompareAndSwap(false, true) {
				http.Error(w, "unavailable", http.StatusServiceUnavailable)
				return
			} else if playing.Load() && fetched.Load() >= 2 {
				w.Write([]byte(`{"status":"play","mode":"10","vol":"20","curpos":"1000","totlen":"7000"}`))
			} else if playing.Swap(false) {
				w.Write([]byte(`{"status":"play","mode":"10","vol":"20","curpos":"1000","totlen":"7000"}`))
			} else {
				w.Write([]byte(`{"status":"stop"}`))
			}
		}))
		defer mock.Close()
		live = strings.TrimPrefix(mock.URL, "http://")
	}
	done := make(chan struct{})
	go func() { defer close(done); drive(o, streams, u, &linkPlay{addr: live}) }()
	defer func() { cancel(); <-done }()
	c, _, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(ws.URL, "http")+"?device=testphone", nil)
	if err != nil {
		t.Fatal(err)
	}
	for _, cmd := range []string{`{"t":"cmd","c":"set_queue","ids":[1,2]}`, `{"t":"cmd","c":"transfer","device":"speaker-linkplay-test","play":true}`} {
		if err = c.Write(ctx, websocket.MessageText, []byte(cmd)); err != nil {
			t.Fatal(err)
		}
	}
	c.Close(websocket.StatusNormalClosure, "bye")
	for ctx.Err() == nil {
		s := o.Snapshot()
		if s.Index == 1 && s.Playing && fetched.Load() >= 2 {
			if !mocked {
				time.Sleep(2 * time.Second)
				return
			}
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if ctx.Err() != nil {
		t.Fatalf("no second track, requests=%d", fetched.Load())
	}
	c, _, err = websocket.Dial(ctx, "ws"+strings.TrimPrefix(ws.URL, "http")+"?device=testphone", nil)
	if err != nil {
		t.Fatal(err)
	}
	defer c.CloseNow()
	for {
		_, b, err := c.Read(ctx)
		if err != nil {
			t.Fatal("phone did not reconnect to the active speaker:", err)
		}
		if strings.Contains(string(b), `"rendererStatus":"play"`) && strings.Contains(string(b), `"posMs":1000`) {
			break
		}
	}
	// The renderer clock stays at 1000 ms while the phone sends unrelated
	// commands. Only an explicit seek may reposition the receiver.
	time.Sleep(2100 * time.Millisecond)
	send := func(cmd string) {
		t.Helper()
		if err := c.Write(ctx, websocket.MessageText, []byte(cmd)); err != nil {
			t.Fatal(err)
		}
	}
	send(`{"t":"cmd","c":"volume","vol":37}`)
	for ctx.Err() == nil && volumes.Load() == 0 {
		time.Sleep(10 * time.Millisecond)
	}
	if volumes.Load() == 0 || seeks.Load() != 0 || h.Snapshot(u.ID).PosMs != 1000 {
		t.Fatal("clock drift or volume changed playback position")
	}
	offline.Store(true)
	for ctx.Err() == nil && !o.Unavailable() {
		time.Sleep(20 * time.Millisecond)
	}
	frozen := h.Snapshot(u.ID)
	if !o.Unavailable() || misses.Load() != 5 || frozen.Playing || frozen.PosMs != 1000 || frozen.Index != 1 {
		t.Fatalf("offline after %d requests: %+v", misses.Load(), frozen)
	}
	send(`{"t":"cmd","c":"transfer","device":"speaker-linkplay-test","play":true}`)
	time.Sleep(1200 * time.Millisecond)
	if misses.Load() != 5 || o.Snapshot().Active != "" {
		t.Fatal("offline device still polled or selected")
	}
	offline.Store(false)
	o.Rediscovered()
	time.Sleep(1100 * time.Millisecond)
	if fetched.Load() != 2 || o.Snapshot().Active != "" {
		t.Fatal("rediscovery resumed without confirmation")
	}
	send(`{"t":"cmd","c":"transfer","device":"speaker-linkplay-test","play":false}`)
	for ctx.Err() == nil && recoverySeeks.Load() == 0 {
		time.Sleep(20 * time.Millisecond)
	}
	if recoverySeeks.Load() != 1 || fetched.Load() != 3 {
		t.Fatal("missing explicit resume")
	}
	send(`{"t":"cmd","c":"seek","pos":2000}`)
	for ctx.Err() == nil && seeks.Load() == 0 {
		time.Sleep(10 * time.Millisecond)
	}
	if seeks.Load() != 1 {
		t.Fatal("explicit seek was not sent exactly once")
	}
	if err := c.Write(ctx, websocket.MessageText, []byte(`{"t":"cmd","c":"transfer","device":"testphone","play":true}`)); err != nil {
		t.Fatal(err)
	}
	for ctx.Err() == nil && stopRequests.Load() < 2 {
		time.Sleep(50 * time.Millisecond)
	}
	if stopRequests.Load() != 2 {
		t.Fatalf("speaker stop was not retried, requests=%d", stopRequests.Load())
	}
}
