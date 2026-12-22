package store

import (
	"strings"
	"time"
)

// MaxSearches is how many recent searches an account keeps.
const MaxSearches = 15

func (s *Store) ensureSearches() {
	_, _ = s.DB.Exec(`CREATE TABLE IF NOT EXISTS search_history(user_id INTEGER NOT NULL, q TEXT NOT NULL, ts INTEGER NOT NULL,
		PRIMARY KEY(user_id, q))`)
}

// CleanSearch is a search as it is kept: trimmed, single spaces, at most 100 characters; "" when too short to keep.
func CleanSearch(q string) string {
	q = strings.Join(strings.Fields(q), " ")
	if r := []rune(q); len(r) > 100 {
		q = string(r[:100])
	}
	if len([]rune(q)) < 2 {
		return ""
	}
	return q
}

// RecentSearches are the account's last searches, newest first.
func (s *Store) RecentSearches(uid int64) ([]string, error) {
	rows, err := s.DB.Query(`SELECT q FROM search_history WHERE user_id=? ORDER BY ts DESC, rowid DESC LIMIT ?`, uid, MaxSearches)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []string{}
	for rows.Next() {
		var q string
		if err := rows.Scan(&q); err != nil {
			return nil, err
		}
		out = append(out, q)
	}
	return out, rows.Err()
}

// AddSearch puts q at the top of the account's recent searches (once, whatever its case) and forgets the oldest
// beyond MaxSearches.
func (s *Store) AddSearch(uid int64, q string) error {
	if q = CleanSearch(q); q == "" {
		return nil
	}
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.Exec(`DELETE FROM search_history WHERE user_id=? AND lower(q)=lower(?)`, uid, q); err != nil {
		return err
	}
	if _, err := tx.Exec(`INSERT INTO search_history(user_id, q, ts) VALUES(?,?,?)`, uid, q, time.Now().UnixNano()); err != nil {
		return err
	}
	if _, err := tx.Exec(`DELETE FROM search_history WHERE user_id=? AND q NOT IN
		(SELECT q FROM search_history WHERE user_id=? ORDER BY ts DESC, rowid DESC LIMIT ?)`, uid, uid, MaxSearches); err != nil {
		return err
	}
	return tx.Commit()
}

// RemoveSearch forgets one recent search.
func (s *Store) RemoveSearch(uid int64, q string) error {
	_, err := s.DB.Exec(`DELETE FROM search_history WHERE user_id=? AND q=?`, uid, q)
	return err
}

// ClearSearches forgets all the account's recent searches.
func (s *Store) ClearSearches(uid int64) error {
	_, err := s.DB.Exec(`DELETE FROM search_history WHERE user_id=?`, uid)
	return err
}
