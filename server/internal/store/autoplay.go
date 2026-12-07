package store

// Radio mode: what to play after the queue, picked from the library.
//
// Songs are scored by how they relate to the last ones played. Sharing a playlist says the most (somebody put them
// together; a small playlist says more than a huge one), then the same artist, a real genre and a close year; favourites
// get a little extra. The year also brings songs of its own, for a song that nothing else is known about. A few songs from anywhere keep it from going round in a circle. The pick is random with those
// scores as weights, so the same start does not give the same evening twice.

import (
	"math"
	"math/rand/v2"
	"slices"
	"sort"
	"strings"
	"time"
)

const (
	radioMinSec = 60
	radioMaxSec = 600 // longer files are mostly mixes and full albums
	radioRest   = 6 * time.Hour
)

// Genres that say nothing about the music: YouTube's categories end up in downloaded files.
var vagueGenres = map[string]bool{"": true, "music": true, "people & blogs": true, "entertainment": true, "other": true, "unknown": true}

type radioSong struct {
	id, artist int64
	year, dur  int
	genre      string
	title      string
	starred    bool
	plays      int
	last       int64
	playable   bool
	station    bool
}

func radioTitle(s string) string { return strings.Join(strings.Fields(strings.ToLower(s)), " ") }

// RadioNext picks up to n songs to follow a queue. seeds are the songs just played, the current one last; exclude are
// the songs that must not come back (the queue).
func (s *Store) RadioNext(uid int64, seeds, exclude []int64, n int) ([]int64, error) {
	if len(seeds) > 5 {
		seeds = seeds[len(seeds)-5:]
	}
	seedInfo, err := s.radioSongs(uid, seeds)
	if err != nil {
		return nil, err
	}
	if len(seeds) > 0 {
		if cur := seedInfo[seeds[len(seeds)-1]]; cur != nil && cur.station {
			return nil, nil
		}
	}
	score := map[int64]float64{}
	weight := []float64{1, 0.7, 0.5, 0.35, 0.25} // the current song counts the most
	for i := range seeds {
		seed := seedInfo[seeds[len(seeds)-1-i]]
		// A song streamed from YouTube is not picked, but its artist and playlists still count.
		if seed == nil || seed.station {
			continue
		}
		w := weight[i]
		// Playlists holding this song, the smallest first.
		rows, err := s.DB.Query(`SELECT p.id,COUNT(*) FROM playlists p JOIN playlist_songs x ON x.playlist_id=p.id
WHERE (p.owner_id=? OR p.public=1) AND p.id IN (SELECT playlist_id FROM playlist_songs WHERE song_id=?)
GROUP BY p.id ORDER BY COUNT(*) LIMIT 8`, uid, seed.id)
		if err != nil {
			return nil, err
		}
		var lists [][2]int64
		for rows.Next() {
			var l [2]int64
			if err := rows.Scan(&l[0], &l[1]); err != nil {
				rows.Close()
				return nil, err
			}
			lists = append(lists, l)
		}
		rows.Close()
		for _, l := range lists {
			add := 4 * w / math.Sqrt(math.Max(float64(l[1]), 4))
			if err := s.radioAdd(score, add, `SELECT song_id FROM playlist_songs WHERE playlist_id=? ORDER BY random() LIMIT 200`, l[0]); err != nil {
				return nil, err
			}
		}
		if err := s.radioAdd(score, 0.6*w, `SELECT id FROM songs WHERE artist_id=? ORDER BY random() LIMIT 40`, seed.artist); err != nil {
			return nil, err
		}
		if !vagueGenres[strings.ToLower(seed.genre)] {
			if err := s.radioAdd(score, 0.5*w, `SELECT id FROM songs WHERE genre=? ORDER BY random() LIMIT 80`, seed.genre); err != nil {
				return nil, err
			}
		}
	}
	// Songs from around the same year: what there is to go on for a song that is in no playlist.
	if len(seeds) > 0 {
		if cur := seedInfo[seeds[len(seeds)-1]]; cur != nil && cur.year > 0 {
			if err := s.radioAdd(score, 0.15, `SELECT id FROM songs WHERE year BETWEEN ? AND ? ORDER BY random() LIMIT 80`, cur.year-3, cur.year+3); err != nil {
				return nil, err
			}
		}
	}
	// Favourites, and a few from anywhere.
	if err := s.radioAdd(score, 0.15, `SELECT item_id FROM annotations WHERE user_id=? AND kind='song' AND (starred IS NOT NULL OR play_count>1) ORDER BY random() LIMIT 40`, uid); err != nil {
		return nil, err
	}
	if err := s.radioAdd(score, 0.05, `SELECT id FROM songs ORDER BY random() LIMIT 60`); err != nil {
		return nil, err
	}

	ids := make([]int64, 0, len(score))
	for id := range score {
		ids = append(ids, id)
	}
	info, err := s.radioSongs(uid, ids)
	if err != nil {
		return nil, err
	}
	queued, err := s.radioSongs(uid, exclude)
	if err != nil {
		return nil, err
	}
	// The same song can be in the library twice, as different files.
	heard := map[string]bool{}
	for _, q := range queued {
		heard[radioTitle(q.title)] = true
	}
	gone := map[int64]bool{}
	for _, id := range exclude {
		gone[id] = true
	}
	year := 0
	if len(seeds) > 0 {
		if cur := seedInfo[seeds[len(seeds)-1]]; cur != nil {
			year = cur.year
		}
	}

	type pick struct {
		s   *radioSong
		key float64
	}
	rested := time.Now().Add(-radioRest).Unix()
	var fresh, recent []pick
	for id, c := range info {
		if !c.playable || gone[id] || heard[radioTitle(c.title)] || (c.dur > 0 && (c.dur < radioMinSec || c.dur > radioMaxSec)) {
			continue
		}
		v := score[id]
		if year > 0 && c.year > 0 && c.year >= year-3 && c.year <= year+3 {
			v += 0.15
		}
		if c.starred {
			v += 0.2
		}
		v += float64(min(c.plays, 10)) * 0.015
		// Weighted random order: a higher score makes a higher key more likely.
		p := pick{c, math.Pow(rand.Float64(), 1/(v*v+0.001))}
		if c.last > rested {
			recent = append(recent, p)
		} else {
			fresh = append(fresh, p)
		}
	}
	byKey := func(l []pick) {
		sort.Slice(l, func(i, j int) bool { return l[i].key > l[j].key })
	}
	byKey(fresh)
	byKey(recent)

	// Not the artist that just played, and one song of an artist at a time, unless there is nothing else.
	used := map[int64]bool{}
	for _, id := range seeds[max(len(seeds)-2, 0):] {
		if seed := seedInfo[id]; seed != nil {
			used[seed.artist] = true
		}
	}
	var out []int64
	for _, strict := range []bool{true, false} {
		// Songs played in the last hours only when the rest is used up.
		for _, p := range append(slices.Clone(fresh), recent...) {
			if len(out) >= n {
				return out, nil
			}
			title := radioTitle(p.s.title)
			if heard[title] || (strict && used[p.s.artist]) {
				continue
			}
			heard[title], used[p.s.artist] = true, true
			out = append(out, p.s.id)
		}
	}
	return out, nil
}

// radioAdd adds score to every song the query names.
func (s *Store) radioAdd(score map[int64]float64, add float64, query string, args ...any) error {
	rows, err := s.DB.Query(query, args...)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var id int64
		if err := rows.Scan(&id); err != nil {
			return err
		}
		score[id] += add
	}
	return rows.Err()
}

// radioSongs reads what the picking needs about some songs. YouTube placeholders and radio stations are not playable.
func (s *Store) radioSongs(uid int64, ids []int64) (map[int64]*radioSong, error) {
	out := make(map[int64]*radioSong, len(ids))
	for chunk := range slices.Chunk(ids, 500) {
		args := []any{uid}
		for _, id := range chunk {
			args = append(args, id)
		}
		rows, err := s.DB.Query(`SELECT s.id,s.artist_id,s.year,s.duration,s.genre,s.title,a.starred IS NOT NULL,COALESCE(a.play_count,0),
COALESCE(a.last_played,0),s.path NOT LIKE '%/.yt\_%' ESCAPE '\' AND s.path NOT LIKE '%/.radio\_%' ESCAPE '\',
s.path LIKE '%/.radio\_%' ESCAPE '\'
FROM songs s LEFT JOIN annotations a ON a.user_id=? AND a.kind='song' AND a.item_id=s.id
WHERE s.id IN (?`+strings.Repeat(",?", len(chunk)-1)+`)`, args...)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			c := &radioSong{}
			if err := rows.Scan(&c.id, &c.artist, &c.year, &c.dur, &c.genre, &c.title, &c.starred, &c.plays, &c.last, &c.playable, &c.station); err != nil {
				rows.Close()
				return nil, err
			}
			out[c.id] = c
		}
		err = rows.Err()
		rows.Close()
		if err != nil {
			return nil, err
		}
	}
	return out, nil
}
