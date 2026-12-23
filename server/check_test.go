package main

import (
	"testing"
	"time"
)

func TestNextAt(t *testing.T) {
	loc, err := time.LoadLocation("Europe/Bucharest")
	if err != nil {
		t.Skip(err)
	}
	for _, c := range [][2]string{{"2026-12-23 03:59", "2026-12-23 04:00"}, {"2026-12-23 04:00", "2026-12-24 04:00"},
		{"2026-12-31 23:00", "2027-01-01 04:00"}, {"2026-10-24 12:00", "2026-10-25 04:00"}, {"2026-03-28 12:00", "2026-03-29 04:00"}} {
		now, _ := time.ParseInLocation("2006-01-02 15:04", c[0], loc)
		if got := nextAt(now, 4, 0).Format("2006-01-02 15:04"); got != c[1] {
			t.Errorf("after %s: %s, want %s", c[0], got, c[1])
		}
	}
}
