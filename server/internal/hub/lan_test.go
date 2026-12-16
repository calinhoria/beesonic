package hub

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestLANCheck(t *testing.T) {
	h := New(nil)
	mux := http.NewServeMux()
	h.EnableLAN(mux, "http://192.168.1.90:5082")
	proof := &lanProof{origin: "https://music.example", secret: "random", user: 2}
	h.lan.challenges.Store("test", proof)
	r := &room{conns: map[*conn]struct{}{}}
	c := &conn{h: h, rm: r, proof: proof, dev: Device{ID: "browser"}, out: make(chan []byte, 10)}
	r.conns[c] = struct{}{}
	list := []Device{{Type: "tv", ID: "tv"}, {Type: "speaker", ID: "speaker-linkplay-a"}, c.dev}
	if len(visibleDevices(list, c)) != 1 {
		t.Fatal("remote list exposed local devices")
	}
	for _, test := range []struct {
		addr, origin, xff string
		ok                bool
	}{
		{"192.168.1.120:10", proof.origin, "", true},
		{"192.168.1.120:10", "https://other.example", "", false},
		{"127.0.0.1:10", proof.origin, "203.0.113.1", false},
		{"203.0.113.1:10", proof.origin, "192.168.1.120", false},
	} {
		req := httptest.NewRequest("GET", "/lan-check/test", nil)
		req.RemoteAddr = test.addr
		req.Header.Set("Origin", test.origin)
		req.Header.Set("X-Forwarded-For", test.xff)
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, req)
		if (w.Body.String() == proof.secret) != test.ok {
			t.Fatal(test, w.Code)
		}
	}
	c.verifyLAN("wrong")
	if c.local() {
		t.Fatal("wrong proof accepted")
	}
	c.verifyLAN(proof.secret)
	if len(visibleDevices(list, c)) != 3 {
		t.Fatal("missing verified devices")
	}
	req := httptest.NewRequest("POST", "/rest/speakerControl", nil)
	req.Header.Set("X-BeeSonic-LAN", proof.secret)
	if !h.CanControlSpeaker(req, 2) || h.CanControlSpeaker(req, 3) {
		t.Fatal("proof account scope")
	}
	h.lan.challenges.Delete("test")
	if h.CanControlSpeaker(req, 2) {
		t.Fatal("expired proof accepted")
	}
}
