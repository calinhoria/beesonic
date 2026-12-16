package store

import (
	"testing"
	"time"
)

// The guest is not an account people see, and a server that has only the guest still needs its first admin.
func TestGuest(t *testing.T) {
	s, err := Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer s.DB.Close()
	g, err := s.Guest("")
	if err != nil {
		t.Fatal(err)
	}
	again, err := s.Guest("")
	if err != nil || again.ID != g.ID {
		t.Fatalf("second guest: %v %v", again, err)
	}
	us, err := s.Users()
	if err != nil || len(us) != 0 || s.UserCount() != 0 {
		t.Fatalf("guest is listed: %d users, count %d, %v", len(us), s.UserCount(), err)
	}
	own, err := s.Guest("tv1")
	if err != nil || own.ID == g.ID || own.Name != GuestNameFor("tv1") || !IsGuest(own.Name) {
		t.Fatalf("a TV's own guest: %v %v", own, err)
	}
	for _, n := range []string{"TV guest sneaky", "tv guest sneaky"} {
		if _, err := s.CreateUser(n, "x", "", false); err == nil {
			t.Errorf("a person took %q", n)
		}
	}
	if !s.ClaimTV("tv1", "mine") || !s.ClaimTV("tv1", "mine") || s.ClaimTV("tv1", "yours") {
		t.Error("a TV's id is not bound to its secret")
	}
	if c := s.TVClaims(); len(c) != 1 || c[0] != "tv1" {
		t.Errorf("claims %v", c)
	}
	if err := s.ForgetTV("tv1"); err != nil || !s.ClaimTV("tv1", "yours") || s.ClaimTV("tv1", "mine") {
		t.Error("a forgotten id is not free for the next TV")
	}
	if ValidDevice("a b") || ValidDevice("") || !ValidDevice("a1-_B") {
		t.Error("device id check")
	}
	if s.UserCount() != 0 {
		t.Errorf("TV accounts are counted as people: %d", s.UserCount())
	}
	u, _, err := s.UserByTVToken(s.TVToken(g, time.Now().Add(TVTokenLife)))
	if err != nil || u.Name != GuestName || u.Admin {
		t.Fatalf("guest token: %v %v", u, err)
	}
}
