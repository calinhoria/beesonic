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
	g, err := s.Guest()
	if err != nil {
		t.Fatal(err)
	}
	again, err := s.Guest()
	if err != nil || again.ID != g.ID {
		t.Fatalf("second guest: %v %v", again, err)
	}
	us, err := s.Users()
	if err != nil || len(us) != 0 || s.UserCount() != 0 {
		t.Fatalf("guest is listed: %d users, count %d, %v", len(us), s.UserCount(), err)
	}
	u, _, err := s.UserByTVToken(s.TVToken(g, time.Now().Add(TVTokenLife)))
	if err != nil || u.Name != GuestName || u.Admin {
		t.Fatalf("guest token: %v %v", u, err)
	}
}
