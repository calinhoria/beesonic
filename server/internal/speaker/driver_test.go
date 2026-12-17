package speaker

import (
	"beesonic/internal/api"
	"beesonic/internal/hub"
	"beesonic/internal/store"
	"bytes"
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
	} else {
		frame := make([]byte, 384)
		copy(frame, []byte{0xff, 0xfb, 0x94, 0})
		if err := os.WriteFile(file, bytes.Repeat(frame, 292), 0600); err != nil {
			t.Fatal(err)
		}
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
	o := h.AddOutput(ctx, u, "test", "Test")
	var failedPoll atomic.Bool
	var stopRequests atomic.Int32
	mocked := live == ""
	if live == "" {
		var playing atomic.Bool
		mock := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			cmd := r.URL.Query().Get("command")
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
				w.Write([]byte(`{"status":"none","mode":"10","vol":"20","curpos":"4000","totlen":"22000"}`))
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
	commands := []string{`{"t":"cmd","c":"set_queue","ids":[1,2]}`}
	if mocked {
		// Resume a seven-second track at 2s. The receiver reports a 22s
		// duration for the remaining five seconds, then clears its position.
		commands = append(commands, `{"t":"cmd","c":"seek","pos":2000}`)
	}
	commands = append(commands, `{"t":"cmd","c":"transfer","device":"speaker-test","play":true}`)
	for _, cmd := range commands {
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
		if strings.Contains(string(b), `"active":"speaker-test"`) {
			break
		}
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
