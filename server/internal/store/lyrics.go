package store

import (
	"strings"
	"time"
)

// Lyrics found online (LRCLIB) for songs that have none of their own, kept so each song is asked for once. They are
// kept by artist, title and length, not by song id, so a rescan or a re-download keeps them. Empty lyrics mean none
// were found at that time.
func (s *Store) ensureLyrics() {
	_, _ = s.DB.Exec(`CREATE TABLE IF NOT EXISTS online_lyrics(artist TEXT NOT NULL, title TEXT NOT NULL,
		duration INTEGER NOT NULL, lyrics TEXT NOT NULL, ts INTEGER NOT NULL, PRIMARY KEY(artist, title, duration))`)
}

// lyricsKey is a name as lyrics are kept by: lower case, single spaces.
func lyricsKey(s string) string { return strings.ToLower(strings.Join(strings.Fields(s), " ")) }

// OnlineLyrics are the kept lyrics of a song and when they were looked for; ok is false when they never were.
func (s *Store) OnlineLyrics(artist, title string, duration int) (lyrics string, at time.Time, ok bool, err error) {
	var ts int64
	err = s.DB.QueryRow(`SELECT lyrics, ts FROM online_lyrics WHERE artist=? AND title=? AND duration=?`,
		lyricsKey(artist), lyricsKey(title), duration).Scan(&lyrics, &ts)
	if err != nil {
		if strings.Contains(err.Error(), "no rows") {
			return "", time.Time{}, false, nil
		}
		return "", time.Time{}, false, err
	}
	return lyrics, time.Unix(ts, 0), true, nil
}

// SaveOnlineLyrics keeps what was found for a song: its lyrics, or "" for none.
func (s *Store) SaveOnlineLyrics(artist, title string, duration int, lyrics string, at time.Time) error {
	_, err := s.DB.Exec(`INSERT INTO online_lyrics(artist, title, duration, lyrics, ts) VALUES(?,?,?,?,?)
		ON CONFLICT(artist, title, duration) DO UPDATE SET lyrics=excluded.lyrics, ts=excluded.ts`,
		lyricsKey(artist), lyricsKey(title), duration, lyrics, at.Unix())
	return err
}
