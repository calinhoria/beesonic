package store

import (
	"fmt"
	"slices"
	"testing"
)

func TestRadioNext(t *testing.T) {
	s, err := Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer s.DB.Close()
	exec := func(q string, args ...any) {
		if _, err := s.DB.Exec(q, args...); err != nil {
			t.Fatal(err)
		}
	}
	// 30 artists with one song each; songs 1-6 share a playlist.
	for i := 1; i <= 30; i++ {
		exec(`INSERT INTO artists(id,name) VALUES(?,?)`, i, fmt.Sprint("artist ", i))
		exec(`INSERT INTO albums(id,artist_id,name,created) VALUES(?,?,?,0)`, i, i, "a")
		path := fmt.Sprintf("/m/%d.mp3", i)
		switch i {
		case 29:
			path = "/m/.yt_abcdefghijk.mp3" // not downloaded
		case 30:
			path = "/m/.radio_1.mp3"
		}
		exec(`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(?,1,?,?,?,0,1,?,200,0)`, i, i, i, path, fmt.Sprint("song ", i))
	}
	exec(`INSERT INTO playlists(id,name,owner_id,created,changed) VALUES(1,'p',1,0,0)`)
	for i := 1; i <= 6; i++ {
		exec(`INSERT INTO playlist_songs(playlist_id,pos,song_id) VALUES(1,?,?)`, i, i)
	}

	near := 0
	for range 40 {
		got, err := s.RadioNext(1, []int64{1}, []int64{1, 2}, 5)
		if err != nil {
			t.Fatal(err)
		}
		if len(got) != 5 {
			t.Fatalf("got %d songs, want 5", len(got))
		}
		seen := map[int64]bool{}
		for _, id := range got {
			if id == 1 || id == 2 || id == 29 || id == 30 || seen[id] {
				t.Fatalf("picked %v: queued, not playable or twice", got)
			}
			seen[id] = true
			if id <= 6 {
				near++
			}
		}
	}
	// The four playlist neighbours left should be picked far more often than 4 songs of 26 by chance (about 0.8 a time).
	if near < 90 {
		t.Errorf("playlist neighbours picked %d times in 40 rounds", near)
	}
	if got, _ := s.RadioNext(1, []int64{30}, []int64{30}, 5); len(got) != 0 {
		t.Errorf("after a radio station: %v", got)
	}
	// A small library goes on with what it has, never with what is queued.
	all := []int64{}
	for i := int64(1); i <= 26; i++ {
		all = append(all, i)
	}
	got, _ := s.RadioNext(1, all, all, 5)
	slices.Sort(got)
	if !slices.Equal(got, []int64{27, 28}) {
		t.Errorf("nearly everything queued: %v", got)
	}
}
