package api

import (
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"time"

	"beesonic/internal/store"
)

// LRCLIB (https://lrclib.net) has timed lyrics for many songs; a song without lyrics of its own gets them from there,
// once, and the server keeps them.
var (
	lrclibURL  = "https://lrclib.net"
	lrclibHTTP = &http.Client{Timeout: 8 * time.Second}
)

// lyricsRetry is how long "LRCLIB has none" holds before it is asked again: it adds songs over time.
const lyricsRetry = 14 * 24 * time.Hour

type lrclibTrack struct {
	Instrumental bool   `json:"instrumental"`
	PlainLyrics  string `json:"plainLyrics"`
	SyncedLyrics string `json:"syncedLyrics"`
}

// songLyrics are a song's lyrics: its own (a .lrc or .txt beside it, or its tags), else those found online.
func (s *Server) songLyrics(sg *store.Song) ([]LyricLine, bool) {
	if lines, synced := loadLyrics(sg.Path); len(lines) > 0 {
		return lines, synced
	}
	return parseLyrics(s.onlineLyrics(sg))
}

// onlineLyrics are a song's lyrics from LRCLIB, timed ones when it has them: kept ones, or asked for now. "" for none.
func (s *Server) onlineLyrics(sg *store.Song) string {
	if !s.OnlineLyrics || sg.Title == "" || sg.Artist == "" {
		return ""
	}
	kept, at, ok, err := s.St.OnlineLyrics(sg.Artist, sg.Title, sg.Duration)
	if err == nil && ok && (kept != "" || time.Since(at) < lyricsRetry) {
		return kept
	}
	// One request at a time, as LRCLIB asks; a second device asking for the same song finds the first one's answer.
	s.lyricsMu.Lock()
	defer s.lyricsMu.Unlock()
	if kept, at, ok, err := s.St.OnlineLyrics(sg.Artist, sg.Title, sg.Duration); err == nil && ok && (kept != "" || time.Since(at) < lyricsRetry) {
		return kept
	}
	text, found, err := fetchLRCLIB(sg.Artist, sg.Title, sg.Album, sg.Duration)
	if err != nil {
		// Not known either way (offline, busy): asked again next time.
		log.Printf("lyrics: %s - %s: %v", sg.Artist, sg.Title, err)
		return ""
	}
	if !found {
		text = ""
	}
	if err := s.St.SaveOnlineLyrics(sg.Artist, sg.Title, sg.Duration, text, time.Now()); err != nil {
		log.Printf("lyrics: keep: %v", err)
	}
	return text
}

// fetchLRCLIB asks LRCLIB for one song. found is false when it has no lyrics for it (or only says it is instrumental).
func fetchLRCLIB(artist, title, album string, duration int) (text string, found bool, err error) {
	q := url.Values{"artist_name": {artist}, "track_name": {title}}
	if album != "" {
		q.Set("album_name", album)
	}
	if duration > 0 && duration <= 3600 {
		q.Set("duration", fmt.Sprint(duration))
	}
	req, err := http.NewRequest(http.MethodGet, lrclibURL+"/api/get?"+q.Encode(), nil)
	if err != nil {
		return "", false, err
	}
	// LRCLIB asks every client to say what it is.
	req.Header.Set("User-Agent", "BeeSonic/"+ServerVersion+" (https://github.com/calinhoria/beesonic)")
	resp, err := lrclibHTTP.Do(req)
	if err != nil {
		return "", false, err
	}
	defer resp.Body.Close()
	switch resp.StatusCode {
	case http.StatusOK:
	case http.StatusNotFound:
		return "", false, nil
	default:
		return "", false, fmt.Errorf("LRCLIB answered %s", resp.Status)
	}
	var t lrclibTrack
	if err := json.NewDecoder(http.MaxBytesReader(nil, resp.Body, 1<<20)).Decode(&t); err != nil {
		return "", false, err
	}
	if t.SyncedLyrics != "" {
		return t.SyncedLyrics, true, nil
	}
	if t.PlainLyrics != "" && !t.Instrumental {
		return t.PlainLyrics, true, nil
	}
	return "", false, nil
}
