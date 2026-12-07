package hub

import (
	"context"
	"encoding/json"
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
	h := New(st)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		u := users[r.URL.Query().Get("as")]
		if tok := BearerToken(r); tok != "" {
			u, _, _ = st.UserByTVToken(tok)
		}
		h.Serve(w, r, u)
	}))
	defer srv.Close()
	dial := func(query, token string) client {
		hdr := http.Header{}
		if token != "" {
			hdr.Set("Authorization", "Bearer "+token)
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

	tv := dial("as=ann&device=tv1&type=tv&shared=1&name=TV", "")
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
