package hub

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"beesonic/internal/store"

	"github.com/coder/websocket"
)

func TestAtHome(t *testing.T) {
	h := New(nil)
	h.HomeHost = "home.example"
	h.lookup = func(string) ([]net.IP, error) { return []net.IP{net.ParseIP("203.0.113.7")}, nil }
	for _, c := range []struct {
		remote, forwarded string
		want              bool
	}{
		{"192.168.1.20:5000", "", true},
		{"203.0.113.7:5000", "", true},
		{"198.51.100.9:5000", "", false},
		{"198.51.100.9:5000", "192.168.1.2", false},         // a stranger cannot claim to be somebody else
		{"127.0.0.1:5000", "203.0.113.7", true},             // at home, through the proxy and the public name
		{"127.0.0.1:5000", "198.51.100.9", false},           // outside, through the proxy
		{"127.0.0.1:5000", "10.0.0.1, 198.51.100.9", false}, // what the client wrote itself does not count
		{"127.0.0.1:5000", "", true},
	} {
		r := &http.Request{RemoteAddr: c.remote, Header: http.Header{}}
		if c.forwarded != "" {
			r.Header.Set("X-Forwarded-For", c.forwarded)
		}
		if got := h.atHome(r); got != c.want {
			t.Errorf("%s via %q: %v", c.forwarded, c.remote, got)
		}
	}
	// A LAN URL (set with the speakers) does not end the hairpin check: TVs never run the LAN proof.
	h.EnableLAN(http.NewServeMux(), "http://192.168.1.90:5082")
	if !h.atHome(&http.Request{RemoteAddr: "203.0.113.7:5000", Header: http.Header{}}) {
		t.Error("the home's public name stopped counting as home once a LAN URL was set")
	}
}

type client struct {
	t  *testing.T
	ws *websocket.Conn
}

// until reads messages until one satisfies ok.
func (c client) until(what string, ok func(m map[string]any) bool) map[string]any {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	for {
		_, data, err := c.ws.Read(ctx)
		if err != nil {
			c.t.Fatalf("waiting for %s: %v", what, err)
		}
		var m map[string]any
		_ = json.Unmarshal(data, &m)
		if ok(m) {
			return m
		}
	}
}

// Two accounts and one TV: the TV is offered to the other account, whose pick signs it in as them and plays there.
func TestSharedTV(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	users := map[string]*store.User{}
	for _, name := range []string{"ann", "bob"} {
		if users[name], err = st.CreateUser(name, "secret-"+name, "", name == "bob"); err != nil {
			t.Fatal(err)
		}
	}
	// A TV nobody has picked is taken by a pick; one an account has is asked for (TestTakeOverByRequest).
	if users["guest"], err = st.Guest("tv1"); err != nil {
		t.Fatal(err)
	}
	h := New(st)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		u := users[r.URL.Query().Get("as")]
		if tok := BearerToken(r); tok != "" {
			if tu, _, err := st.UserByTVToken(tok); err == nil {
				u = tu
			}
		}
		h.Serve(w, r, u)
	}))
	defer srv.Close()
	dial := func(query, token string) client {
		hdr := http.Header{}
		if token != "" {
			hdr.Set("Authorization", "Bearer "+token)
		} else if strings.Contains(query, "shared=1") {
			hdr.Set("Authorization", "Bearer a-tv-token") // a TV signs in with one
		}
		ws, _, err := websocket.Dial(context.Background(), "ws"+strings.TrimPrefix(srv.URL, "http")+"/?"+query, &websocket.DialOptions{HTTPHeader: hdr})
		if err != nil {
			t.Fatal(err)
		}
		return client{t, ws}
	}
	sees := func(id string, shared bool) func(map[string]any) bool {
		return func(m map[string]any) bool {
			list, _ := m["d"].([]any)
			for _, d := range list {
				if d := d.(map[string]any); d["id"] == id {
					return (d["shared"] == true) == shared
				}
			}
			return false
		}
	}

	tv := dial("as=guest&device=tv1&type=tv&shared=1&name=TV", "")
	defer tv.ws.CloseNow()
	bob := dial("as=bob&device=phone&type=android", "")
	defer bob.ws.CloseNow()
	bob.until("the TV on offer", sees("tv1", true))

	if err := bob.ws.Write(context.Background(), websocket.MessageText, []byte(`{"t":"cmd","c":"transfer","device":"tv1","play":true}`)); err != nil {
		t.Fatal(err)
	}
	invite := tv.until("the invitation", func(m map[string]any) bool { return m["t"] == "join" })
	token, _ := invite["token"].(string)
	if invite["user"] != "bob" || token == "" {
		t.Fatalf("invitation %v", invite)
	}
	if u, _, err := st.UserByTVToken(token); err != nil || u.Name != "bob" || u.Admin {
		t.Fatalf("token signs in %+v, %v", u, err)
	}

	again := dial("device=tv1&type=tv&shared=1&name=TV", token)
	defer again.ws.CloseNow()
	again.until("playback handed over", func(m map[string]any) bool {
		s, _ := m["s"].(map[string]any)
		return m["t"] == "state" && s["active"] == "tv1"
	})
	bob.until("the TV as bob's own", sees("tv1", false))

	// A changed password ends the TV's access.
	if _, err := st.DB.Exec(`UPDATE users SET password='other' WHERE name='bob'`); err != nil {
		t.Fatal(err)
	}
	if _, _, err := st.UserByTVToken(token); err == nil {
		t.Error("the token outlived the password")
	}
}

// A phone is its own remote: the account's other devices neither list it nor can play on it, unless it asked for that.
func TestPhoneIsNotATarget(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	ann, err := st.CreateUser("ann", "secret", "", false)
	if err != nil {
		t.Fatal(err)
	}
	h := New(st)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { h.Serve(w, r, ann) }))
	defer srv.Close()
	dial := func(query string) client {
		hdr := http.Header{}
		if strings.Contains(query, "shared=1") {
			hdr.Set("Authorization", "Bearer a-tv-token") // a TV signs in with one
		}
		ws, _, err := websocket.Dial(context.Background(), "ws"+strings.TrimPrefix(srv.URL, "http")+"/?"+query, &websocket.DialOptions{HTTPHeader: hdr})
		if err != nil {
			t.Fatal(err)
		}
		return client{t, ws}
	}
	listed := func(id string, want bool) func(map[string]any) bool {
		return func(m map[string]any) bool {
			if m["t"] != "devices" {
				return false
			}
			found := false
			list, _ := m["d"].([]any)
			for _, d := range list {
				found = found || d.(map[string]any)["id"] == id
			}
			return found == want
		}
	}
	web := dial("device=web&type=web&name=Browser")
	defer web.ws.CloseNow()
	phone := dial("device=p1&type=phone&name=Phone")
	defer phone.ws.CloseNow()
	web.until("web without the phone", listed("p1", false))
	phone.until("phone listing itself", listed("p1", true))

	// Playing on it is refused too.
	if err := web.ws.Write(context.Background(), websocket.MessageText, []byte(`{"t":"cmd","c":"transfer","device":"p1","play":true}`)); err != nil {
		t.Fatal(err)
	}
	time.Sleep(200 * time.Millisecond)
	if a := activeOf(h, ann.ID); a != "" {
		t.Fatalf("playback went to the phone: %q", a)
	}

	open := dial("device=p2&type=phone&name=Open&target=1")
	defer open.ws.CloseNow()
	web.until("web with the opted-in phone", listed("p2", true))
}

// Playback moved off a picked TV sends the TV back to its own account, with the queue it had, and the TV's own
// playback is no longer the picker's.
func TestTVReleased(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	for _, q := range []string{
		`INSERT INTO artists(id,name) VALUES(1,'a')`,
		`INSERT INTO albums(id,artist_id,name,created) VALUES(1,1,'a',0)`,
		`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(7,1,1,1,'/m/7.mp3',0,1,'seven',200,0)`,
		`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(8,1,1,1,'/m/8.mp3',0,1,'eight',200,0)`,
	} {
		if _, err := st.DB.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	ann, err := st.CreateUser("ann", "secret", "", false)
	if err != nil {
		t.Fatal(err)
	}
	h := New(st)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { h.Serve(w, r, ann) }))
	defer srv.Close()
	dial := func(query string) client {
		hdr := http.Header{}
		if strings.Contains(query, "shared=1") {
			hdr.Set("Authorization", "Bearer a-tv-token") // a TV signs in with one
		}
		ws, _, err := websocket.Dial(context.Background(), "ws"+strings.TrimPrefix(srv.URL, "http")+"/?"+query, &websocket.DialOptions{HTTPHeader: hdr})
		if err != nil {
			t.Fatal(err)
		}
		return client{t, ws}
	}
	send := func(c client, s string) {
		if err := c.ws.Write(context.Background(), websocket.MessageText, []byte(s)); err != nil {
			t.Fatal(err)
		}
	}
	tv := dial("device=tv1&type=tv&name=TV&shared=1")
	defer tv.ws.CloseNow()
	phone := dial("device=p1&type=phone&name=Phone")
	defer phone.ws.CloseNow()
	phone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })

	room := h.room(ann.ID)
	room.mu.Lock()
	room.s.Queue, room.s.Index, room.s.PosMs = []int64{7, 8}, 1, 42000
	room.mu.Unlock()
	send(phone, `{"t":"cmd","c":"transfer","device":"tv1","play":true}`)
	tv.until("handed over", func(m map[string]any) bool { s, _ := m["s"].(map[string]any); return s["active"] == "tv1" })

	send(phone, `{"t":"cmd","c":"transfer","device":"p1","play":true}`)
	rel := tv.until("the release", func(m map[string]any) bool { return m["t"] == "release" })
	tok, _ := rel["token"].(string)
	g, _, err := st.UserByTVToken(tok)
	if err != nil || g.Name != store.GuestNameFor("tv1") {
		t.Fatalf("release token: %+v %v", g, err)
	}
	q, err := st.LoadQueue(g.ID)
	if err != nil || len(q.IDs) != 2 || q.Current != 1 || q.Position < 42000 {
		t.Fatalf("the TV's own queue: %+v %v", q, err)
	}
	if a := activeOf(h, ann.ID); a != "p1" {
		t.Errorf("playback is on %q, want the phone", a)
	}
}

// A TV nobody has picked can be joined by an account at home: it controls the TV's own session, and leaves. A TV on
// somebody's account cannot be joined.
func TestJoinSession(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	for _, q := range []string{
		`INSERT INTO artists(id,name) VALUES(1,'a')`,
		`INSERT INTO albums(id,artist_id,name,created) VALUES(1,1,'a',0)`,
		`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(7,1,1,1,'/m/7.mp3',0,1,'seven',200,0)`,
	} {
		if _, err := st.DB.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	ann, _ := st.CreateUser("ann", "secret", "", false)
	bob, _ := st.CreateUser("bob", "secret", "", false)
	guest, err := st.Guest("tv1")
	if err != nil {
		t.Fatal(err)
	}
	h := New(st)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		u := map[string]*store.User{"ann": ann, "bob": bob, "guest": guest}[r.URL.Query().Get("as")]
		h.Serve(w, r, u)
	}))
	defer srv.Close()
	dial := func(query string) client {
		hdr := http.Header{}
		if strings.Contains(query, "shared=1") {
			hdr.Set("Authorization", "Bearer a-tv-token") // a TV signs in with one
		}
		ws, _, err := websocket.Dial(context.Background(), "ws"+strings.TrimPrefix(srv.URL, "http")+"/?"+query, &websocket.DialOptions{HTTPHeader: hdr})
		if err != nil {
			t.Fatal(err)
		}
		return client{t, ws}
	}
	send := func(c client, s string) {
		if err := c.ws.Write(context.Background(), websocket.MessageText, []byte(s)); err != nil {
			t.Fatal(err)
		}
	}
	tv := dial("as=guest&device=tv1&type=tv&name=TV&shared=1")
	defer tv.ws.CloseNow()
	tv.until("hello", func(m map[string]any) bool { return m["t"] == "hello" }) // registered before anybody joins
	phone := dial("as=ann&device=p1&type=phone&name=Phone")
	defer phone.ws.CloseNow()
	phone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })

	send(phone, `{"t":"cmd","c":"joinsession","device":"tv1"}`)
	phone.until("joined", func(m map[string]any) bool { return m["t"] == "joined" && m["device"] == "tv1" })
	send(phone, `{"t":"cmd","c":"volume","vol":33}`)
	send(phone, `{"t":"cmd","c":"youtube","on":false}`) // settings stay the TV's
	time.Sleep(200 * time.Millisecond)
	gr := h.room(guest.ID)
	gr.mu.Lock()
	if gr.s.NoYoutube {
		t.Error("a joined phone changed the TV's settings")
	}
	if gr.s.Volume != 33 {
		t.Errorf("volume %d: the joined phone could not control the TV's session", gr.s.Volume)
	}
	gr.mu.Unlock()
	// It is not one of the TV's devices.
	tv.until("devices without the phone", func(m map[string]any) bool {
		if m["t"] != "devices" {
			return false
		}
		list, _ := m["d"].([]any)
		return len(list) == 1
	})

	// Playing from the joined phone makes the TV the one that plays.
	send(phone, `{"t":"cmd","c":"set_queue","ids":[7],"index":0,"play":true}`)
	tv.until("the TV told to play", func(m map[string]any) bool {
		s, _ := m["s"].(map[string]any)
		return m["t"] == "state" && s["active"] == "tv1" && s["playing"] == true
	})

	send(phone, `{"t":"cmd","c":"leavesession"}`)
	phone.until("left", func(m map[string]any) bool { return m["t"] == "joined" && m["device"] == "" })

	// A TV on an account is not joinable.
	h.share.mu.Lock()
	h.share.tvs["tv1"].user = bob
	h.share.mu.Unlock()
	send(phone, `{"t":"cmd","c":"joinsession","device":"tv1"}`)
	time.Sleep(200 * time.Millisecond)
	ar := h.room(ann.ID)
	ar.mu.Lock()
	for c := range ar.conns {
		if c.part.Load() {
			t.Error("joined a TV on somebody's account")
		}
	}
	ar.mu.Unlock()
}

func activeOf(h *Hub, uid int64) string {
	r := h.room(uid)
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.s.Active
}

// An account's own TV also requires LAN access.
func TestOwnTVFromAway(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.DB.Close()
	ann, _ := st.CreateUser("ann", "secret", "", false)
	h := New(st)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { h.Serve(w, r, ann) }))
	defer srv.Close()
	dial := func(query string, away bool) client {
		hdr := http.Header{}
		if strings.Contains(query, "shared=1") {
			hdr.Set("Authorization", "Bearer a-tv-token")
		}
		if away {
			hdr.Set("X-Forwarded-For", "198.51.100.9") // through the proxy, from outside
		}
		ws, _, err := websocket.Dial(context.Background(), "ws"+strings.TrimPrefix(srv.URL, "http")+"/?"+query, &websocket.DialOptions{HTTPHeader: hdr})
		if err != nil {
			t.Fatal(err)
		}
		return client{t, ws}
	}
	tv := dial("device=tv1&type=tv&name=TV&shared=1", false)
	defer tv.ws.CloseNow()
	phone := dial("device=p1&type=phone&name=Phone", true)
	defer phone.ws.CloseNow()
	phone.until("filtered devices", func(m map[string]any) bool {
		if m["t"] != "devices" {
			return false
		}
		for _, d := range m["d"].([]any) {
			if d.(map[string]any)["id"] == "tv1" {
				t.Fatal("remote client saw TV")
			}
		}
		return true
	})
	if err := phone.ws.Write(context.Background(), websocket.MessageText, []byte(`{"t":"cmd","c":"transfer","device":"tv1","play":false}`)); err != nil {
		t.Fatal(err)
	}
	if err := phone.ws.Write(context.Background(), websocket.MessageText, []byte(`{"t":"ping"}`)); err != nil {
		t.Fatal(err)
	}
	phone.until("barrier after transfer", func(m map[string]any) bool { return m["t"] == "pong" })
	r := h.room(ann.ID)
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.s.Active == "tv1" {
		t.Fatal("remote transfer to TV succeeded")
	}
}

// rig is a hub with accounts, and sockets dialed into it as them.
type rig struct {
	t     *testing.T
	st    *store.Store
	h     *Hub
	users map[string]*store.User
	srv   *httptest.Server
}

func newRig(t *testing.T, names ...string) *rig {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.DB.Close() })
	g := &rig{t: t, st: st, h: New(st), users: map[string]*store.User{}}
	for _, n := range names {
		if g.users[n], err = st.CreateUser(n, "secret-"+n, "", false); err != nil {
			t.Fatal(err)
		}
	}
	g.srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		g.h.Serve(w, r, g.users[r.URL.Query().Get("as")])
	}))
	t.Cleanup(g.srv.Close)
	return g
}

func (g *rig) dial(query string) client {
	hdr := http.Header{}
	if strings.Contains(query, "shared=1") {
		hdr.Set("Authorization", "Bearer a-tv-token")
	}
	ws, _, err := websocket.Dial(context.Background(), "ws"+strings.TrimPrefix(g.srv.URL, "http")+"/?"+query, &websocket.DialOptions{HTTPHeader: hdr})
	if err != nil {
		g.t.Fatal(err)
	}
	g.t.Cleanup(func() { ws.CloseNow() })
	c := client{g.t, ws}
	if strings.Contains(query, "type=tv") { // registered before anybody joins or asks
		c.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	}
	return c
}

func (c client) send(s string) {
	if err := c.ws.Write(context.Background(), websocket.MessageText, []byte(s)); err != nil {
		c.t.Fatal(err)
	}
}

func (g *rig) active(uid int64) string { return activeOf(g.h, uid) }

// A room is made once for an account and stays, however devices come and go.
func TestRoomsStay(t *testing.T) {
	g := newRig(t, "ann")
	ann := g.users["ann"]
	first := g.h.room(ann.ID)
	for i := 0; i < 20; i++ {
		a := g.dial("as=ann&device=a&type=web")
		b := g.dial("as=ann&device=b&type=web")
		a.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
		b.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
		a.ws.CloseNow()
		b.ws.CloseNow()
		time.Sleep(5 * time.Millisecond)
		if g.h.room(ann.ID) != first {
			t.Fatalf("round %d: a second room for the account", i)
		}
	}
	g.h.mu.Lock()
	n := len(g.h.rooms)
	g.h.mu.Unlock()
	if n != 1 {
		t.Errorf("%d rooms", n)
	}
}

// Joining an account's session is the owner's to allow, and to take back.
func TestJoinIsTheOwners(t *testing.T) {
	g := newRig(t, "ann", "bob")
	ann, bob := g.users["ann"], g.users["bob"]
	for _, q := range []string{
		`INSERT INTO artists(id,name) VALUES(1,'a')`,
		`INSERT INTO albums(id,artist_id,name,created) VALUES(1,1,'a',0)`,
		`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(7,1,1,1,'/m/7.mp3',0,1,'seven',200,0)`,
		`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(8,1,1,1,'/m/8.mp3',0,1,'eight',200,0)`,
	} {
		if _, err := g.st.DB.Exec(q); err != nil {
			t.Fatal(err)
		}
	}
	tv := g.dial("as=ann&device=tv1&type=tv&shared=1&name=TV")
	aphone := g.dial("as=ann&device=ap&type=web&name=Ann")
	bphone := g.dial("as=bob&device=bp&type=web&name=Bob")
	aphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	bphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	aphone.send(`{"t":"cmd","c":"set_queue","ids":[7,8],"index":0,"play":true}`)
	aphone.send(`{"t":"cmd","c":"transfer","device":"tv1","play":true}`)
	tv.until("playing", func(m map[string]any) bool { s, _ := m["s"].(map[string]any); return s["active"] == "tv1" })

	// Off by default: the TV is offered without joining, and a join is refused.
	bphone.until("the TV, not joinable", func(m map[string]any) bool {
		list, _ := m["d"].([]any)
		for _, d := range list {
			if d := d.(map[string]any); d["id"] == "tv1" {
				return d["join"] != true && d["host"] == "ann"
			}
		}
		return false
	})
	bphone.send(`{"t":"cmd","c":"joinsession","device":"tv1"}`)
	time.Sleep(200 * time.Millisecond)
	if g.h.room(bob.ID).hasPart() {
		t.Fatal("joined a session that is not open")
	}

	aphone.send(`{"t":"cmd","c":"allowjoin","on":true}`)
	bphone.until("the TV, joinable", func(m map[string]any) bool {
		list, _ := m["d"].([]any)
		for _, d := range list {
			if d := d.(map[string]any); d["id"] == "tv1" {
				return d["join"] == true
			}
		}
		return false
	})
	bphone.send(`{"t":"cmd","c":"joinsession","device":"tv1"}`)
	bphone.until("joined", func(m map[string]any) bool { return m["t"] == "joined" && m["device"] == "tv1" })
	aphone.until("the owner told who is in", func(m map[string]any) bool {
		gs, _ := m["guests"].([]any)
		return m["t"] == "session" && len(gs) == 1 && gs[0] == "bob"
	})

	// A guest skips and adds, but cannot replace the queue.
	bphone.send(`{"t":"cmd","c":"set_queue","ids":[8],"index":0,"play":true}`)
	bphone.send(`{"t":"cmd","c":"next"}`)
	aphone.until("the skip", func(m map[string]any) bool {
		s, _ := m["s"].(map[string]any)
		q, _ := s["queue"].([]any)
		return m["t"] == "state" && s["index"] == float64(1) && len(q) == 2
	})

	// Turned off: everybody is out.
	aphone.send(`{"t":"cmd","c":"allowjoin","on":false}`)
	bphone.until("sent out", func(m map[string]any) bool { return m["t"] == "sessionended" })
	bphone.send(`{"t":"cmd","c":"leavesession"}`)
	bphone.until("back", func(m map[string]any) bool { return m["t"] == "joined" && m["device"] == "" })
	_ = ann
}

func (r *room) hasPart() bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	for c := range r.conns {
		if c.part.Load() {
			return true
		}
	}
	return false
}

// A TV that an account has is taken only when that account says yes, and an account asks once a session.
func TestTakeOverByRequest(t *testing.T) {
	g := newRig(t, "ann", "bob")
	tv := g.dial("as=ann&device=tv1&type=tv&shared=1&name=TV")
	aphone := g.dial("as=ann&device=ap&type=web&name=Ann")
	bphone := g.dial("as=bob&device=bp&type=web&name=Bob")
	aphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	bphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })

	// A plain pick (the web, an older phone app) of a TV that is somebody's asks for it, as requesttake does.
	bphone.send(`{"t":"cmd","c":"transfer","device":"tv1","play":true}`)
	rq := aphone.until("the request", func(m map[string]any) bool { return m["t"] == "takeover" })
	if rq["from"] != "bob" || rq["tv"] != "TV" {
		t.Fatalf("request %v", rq)
	}
	aphone.send(fmt.Sprintf(`{"t":"cmd","c":"takeanswer","rid":%v,"on":false}`, rq["rid"]))
	if r := bphone.until("the answer", func(m map[string]any) bool { return m["t"] == "takeresult" }); r["ok"] != false {
		t.Fatalf("answer %v", r)
	}
	// Once: not again in this session.
	bphone.send(`{"t":"cmd","c":"requesttake","device":"tv1"}`)
	if r := bphone.until("refused", func(m map[string]any) bool { return m["t"] == "takeresult" }); r["why"] != "asked" {
		t.Fatalf("second request %v", r)
	}

	// Somebody else asks, and is let have it.
	g2 := g
	cara, err := g2.st.CreateUser("cara", "secret", "", false)
	if err != nil {
		t.Fatal(err)
	}
	g2.users["cara"] = cara
	cphone := g.dial("as=cara&device=cp&type=web&name=Cara")
	cphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	cphone.send(`{"t":"cmd","c":"requesttake","device":"tv1","play":true}`)
	rq = aphone.until("the request", func(m map[string]any) bool { return m["t"] == "takeover" })
	aphone.send(fmt.Sprintf(`{"t":"cmd","c":"takeanswer","rid":%v,"on":true}`, rq["rid"]))
	join := tv.until("the TV sent to her", func(m map[string]any) bool { return m["t"] == "join" })
	if join["user"] != "cara" {
		t.Fatalf("join %v", join)
	}
	if r := cphone.until("the result", func(m map[string]any) bool { return m["t"] == "takeresult" }); r["ok"] != true {
		t.Fatalf("result %v", r)
	}
}

// Cases the first tests of joining and asking missed.
func TestJoinAndAskEdges(t *testing.T) {
	g := newRig(t, "ann", "bob", "cara")
	ann, bob, cara := g.users["ann"], g.users["bob"], g.users["cara"]
	tv := g.dial("as=ann&device=tv1&type=tv&shared=1&name=TV")
	aphone := g.dial("as=ann&device=ap&type=web&name=Ann")
	bphone := g.dial("as=bob&device=bp&type=web&name=Bob")
	aphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	bphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })

	// Joining one's own session does nothing, and does not strand the phone.
	aphone.send(`{"t":"cmd","c":"allowjoin","on":true}`)
	aphone.send(`{"t":"cmd","c":"joinsession","device":"tv1"}`)
	time.Sleep(150 * time.Millisecond)
	if g.h.room(ann.ID).hasPart() {
		t.Error("an account joined its own session")
	}

	// The one that asked is not given a TV that has changed hands meanwhile.
	bphone.send(`{"t":"cmd","c":"requesttake","device":"tv1"}`)
	rq := aphone.until("the request", func(m map[string]any) bool { return m["t"] == "takeover" })
	g.h.share.mu.Lock()
	g.h.share.tvs["tv1"].rm = g.h.room(cara.ID) // as if cara had it now
	g.h.share.mu.Unlock()
	aphone.send(fmt.Sprintf(`{"t":"cmd","c":"takeanswer","rid":%v,"on":true}`, rq["rid"]))
	if r := bphone.until("the answer", func(m map[string]any) bool { return m["t"] == "takeresult" }); r["ok"] != false || r["why"] != "gone" {
		t.Errorf("answer %v", r)
	}
	_ = tv
	_ = bob

	// Somebody who is not the owner cannot answer, and an answer counts once.
	g.h.share.mu.Lock()
	g.h.share.tvs["tv1"].rm = g.h.room(ann.ID)
	delete(g.h.share.asked, "tv1")
	g.h.share.mu.Unlock()
	bphone.send(`{"t":"cmd","c":"requesttake","device":"tv1"}`)
	rq = aphone.until("the request", func(m map[string]any) bool { return m["t"] == "takeover" })
	bphone.send(fmt.Sprintf(`{"t":"cmd","c":"takeanswer","rid":%v,"on":true}`, rq["rid"]))
	time.Sleep(150 * time.Millisecond)
	g.h.share.mu.Lock()
	pending := len(g.h.share.reqs)
	g.h.share.mu.Unlock()
	if pending != 1 {
		t.Errorf("the requester answered for the owner: %d pending", pending)
	}
	aphone.send(fmt.Sprintf(`{"t":"cmd","c":"takeanswer","rid":%v,"on":false}`, rq["rid"]))
	aphone.send(fmt.Sprintf(`{"t":"cmd","c":"takeanswer","rid":%v,"on":true}`, rq["rid"]))
	bphone.until("denied", func(m map[string]any) bool { return m["t"] == "takeresult" && m["ok"] == false })
}

// A request nobody can answer is not a try; and a deleted account keeps no queue.
func TestAwayAndForget(t *testing.T) {
	g := newRig(t, "ann", "bob")
	ann := g.users["ann"]
	tv := g.dial("as=ann&device=tv1&type=tv&shared=1&name=TV") // the owner has only the TV on
	bphone := g.dial("as=bob&device=bp&type=web&name=Bob")
	bphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	for i := 0; i < 2; i++ {
		bphone.send(`{"t":"cmd","c":"requesttake","device":"tv1"}`)
		if r := bphone.until("away", func(m map[string]any) bool { return m["t"] == "takeresult" }); r["why"] != "away" {
			t.Fatalf("try %d: %v", i, r)
		}
	}
	_ = tv

	r := g.h.room(ann.ID)
	r.mu.Lock()
	r.s.Queue, r.dirty = []int64{1, 2}, true
	r.mu.Unlock()
	if err := g.st.DeleteUser(ann.ID); err != nil {
		t.Fatal(err)
	}
	g.h.Forget(ann.ID)
	g.h.flush(r, true)
	time.Sleep(200 * time.Millisecond)
	if q, err := g.st.LoadQueue(ann.ID); err == nil && len(q.IDs) > 0 {
		t.Errorf("a deleted account has a queue again: %v", q.IDs)
	}
}

// In somebody else's session a guest adds and plays one song at a time, takes nothing out, and sees the host's queue.
func TestJoinedGuestRules(t *testing.T) {
	g := newRig(t, "ann", "bob")
	bob := g.users["bob"]
	for i := 7; i <= 10; i++ {
		for _, q := range []string{
			`INSERT OR IGNORE INTO artists(id,name) VALUES(1,'a')`,
			`INSERT OR IGNORE INTO albums(id,artist_id,name,created) VALUES(1,1,'a',0)`,
			fmt.Sprintf(`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(%d,1,1,1,'/m/%d.mp3',0,1,'s%d',200,0)`, i, i, i),
		} {
			if _, err := g.st.DB.Exec(q); err != nil {
				t.Fatal(err)
			}
		}
	}
	g.dial("as=ann&device=tv1&type=tv&shared=1&name=TV")
	aphone := g.dial("as=ann&device=ap&type=web&name=Ann")
	bphone := g.dial("as=bob&device=bp&type=web&name=Bob")
	aphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	bphone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })
	aphone.send(`{"t":"cmd","c":"set_queue","ids":[7,8],"index":0,"play":true}`)
	aphone.send(`{"t":"cmd","c":"transfer","device":"tv1","play":true}`)
	aphone.send(`{"t":"cmd","c":"allowjoin","on":true}`)
	bphone.until("TV joinable", func(m map[string]any) bool {
		list, _ := m["d"].([]any)
		for _, d := range list {
			if d := d.(map[string]any); d["id"] == "tv1" {
				return d["join"] == true
			}
		}
		return false
	})
	bphone.send(`{"t":"cmd","c":"joinsession","device":"tv1"}`)
	j := bphone.until("joined", func(m map[string]any) bool { return m["t"] == "joined" && m["device"] == "tv1" })
	if j["guest"] != false {
		t.Errorf("joined %v: the session is somebody's", j)
	}

	// The same queue, not the guest's own.
	if q := g.h.Session(bob.ID, "bp").Queue; len(q) != 2 || q[0] != 7 {
		t.Errorf("a joined phone sees %v", q)
	}
	// Joining is the phone's: another client of the account (no device, or another one) reads and saves its own.
	if q := g.h.Session(bob.ID, "").Queue; len(q) != 0 {
		t.Errorf("a client that did not join sees %v", q)
	}
	if q := g.h.Session(bob.ID, "other").Queue; len(q) != 0 {
		t.Errorf("another device of the account sees %v", q)
	}

	bphone.send(`{"t":"cmd","c":"play_one","ids":[9]}`)
	aphone.until("the song added and playing", func(m map[string]any) bool {
		s, _ := m["s"].(map[string]any)
		q, _ := s["queue"].([]any)
		return m["t"] == "state" && len(q) == 3 && q[1] == float64(9) && s["index"] == float64(1) && s["playing"] == true
	})
	for _, c := range []string{
		`{"t":"cmd","c":"add_queue","ids":[10,8],"next":false}`, // not two at once
		`{"t":"cmd","c":"set_queue","ids":[10],"index":0,"play":true}`,
		`{"t":"cmd","c":"remove","index":0}`,
		`{"t":"cmd","c":"move","from":0,"to":2}`,
		`{"t":"cmd","c":"clear"}`,
	} {
		bphone.send(c)
	}
	bphone.send(`{"t":"cmd","c":"add_queue","ids":[10],"next":false}`) // one is fine, and is the proof the rest were seen
	aphone.until("only the one added", func(m map[string]any) bool {
		s, _ := m["s"].(map[string]any)
		q, _ := s["queue"].([]any)
		return m["t"] == "state" && len(q) == 4 && q[0] == float64(7) && q[3] == float64(10)
	})
}

func TestReconnectDoesNotStartPlayback(t *testing.T) {
	for _, kind := range []string{"phone", "web", "tv"} {
		t.Run(kind, func(t *testing.T) {
			g := newRig(t, "ann")
			uid := g.users["ann"].ID
			query := "as=ann&device=client&type=" + kind
			first := g.dial(query)
			first.until("first state", func(m map[string]any) bool { return m["t"] == "state" })
			r := g.h.room(uid)
			r.mu.Lock()
			r.s.Active, r.s.Playing, r.s.PosMs, r.s.TsMs = "client", true, 37000, nowMs()
			r.mu.Unlock()
			second := g.dial(query)
			second.until("paused on reconnect", func(m map[string]any) bool { return m["t"] == "state" })
			if s := g.h.Snapshot(uid); s.Playing || s.Active != "" || s.PosMs < 37000 {
				t.Fatalf("reconnected player: %+v", s)
			}
			r.mu.Lock()
			r.s.Active, r.s.Playing = "speaker-cast-office", true
			r.mu.Unlock()
			third := g.dial(query)
			third.until("reconnected remote", func(m map[string]any) bool { return m["t"] == "state" })
			if s := g.h.Snapshot(uid); s.Active != "speaker-cast-office" || !s.Playing {
				t.Fatal("remote reconnect interrupted speaker")
			}
		})
	}
}

func TestLinkPlayResetBeforeAdvance(t *testing.T) {
	g := newRig(t, "ann")
	u := g.users["ann"]
	o := g.h.AddOutput(context.Background(), u, "linkplay-test", "Birou")
	defer o.Close()
	r := g.h.room(u.ID)
	r.mu.Lock()
	r.s.Active, r.s.Playing, r.s.PosMs = o.c.dev.ID, true, 42000
	r.s.Track = &Track{ID: 1, Dur: 43}
	r.s.Queue = []int64{1, 2}
	r.counted = true
	r.observed = rendererSample{device: r.s.Active, song: 1, pos: 42000, status: "play"}
	r.mu.Unlock()
	o.Report(o.Snapshot(), 0, true)
	for index, want := range []string{"stop", "pending"} {
		for {
			select {
			case b := <-o.Changes():
				var m struct {
					T string
					S State
				}
				if err := json.Unmarshal(b, &m); err != nil {
					t.Fatal(err)
				}
				if m.T != "state" {
					continue
				}
				if m.S.Index != index || m.S.PosMs != 0 || m.S.Playing || m.S.RendererStatus != want {
					t.Fatalf("expected %s at zero: %+v", want, m.S)
				}
			default:
				t.Fatalf("missing %s event", want)
			}
			break
		}
	}
}
