package api

import (
	"bytes"
	_ "embed"
	"net"
	"net/http"
	"sync"
	"time"
)

// LinkPlay may fetch a preset URL twice (probe and playback). Return a
// short silent MP3 while the normal output worker starts the saved queue.
//
//go:embed silence.mp3
var silence []byte

type keyTrigger struct {
	mu      sync.Mutex
	last    time.Time
	address func() string
	recall  func()
}

func (s *OutputStreams) RegisterKey(path string, address func() string, recall func()) func() {
	k := &keyTrigger{address: address, recall: recall}
	s.keys.Store(path, k)
	return func() { s.keys.CompareAndDelete(path, k) }
}
func (k *keyTrigger) serve(w http.ResponseWriter, r *http.Request) {
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	if host != k.address() || (r.Method != "GET" && r.Method != "HEAD") {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "audio/mpeg")
	http.ServeContent(w, r, "preset.mp3", time.Time{}, bytes.NewReader(silence))
	if r.Method == "GET" {
		k.mu.Lock()
		defer k.mu.Unlock()
		if time.Since(k.last) > 3*time.Second {
			k.last = time.Now()
			time.AfterFunc(350*time.Millisecond, k.recall)
		}
	}
}
