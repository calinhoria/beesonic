package store

import (
	"database/sql"
	"errors"
	"time"
)

// SetAvatar keeps a user's profile picture (already cut to size, a JPEG) and returns its version.
func (s *Store) SetAvatar(uid int64, img []byte) (int64, error) {
	ver := time.Now().UnixMilli()
	_, err := s.DB.Exec(`INSERT INTO avatars(user_id,img,ver) VALUES(?,?,?) ON CONFLICT(user_id) DO UPDATE SET img=excluded.img, ver=excluded.ver`, uid, img, ver)
	return ver, err
}

// Avatar returns a user's profile picture and its version; ok is false when they have none.
func (s *Store) Avatar(uid int64) (img []byte, ver int64, ok bool) {
	err := s.DB.QueryRow(`SELECT img, ver FROM avatars WHERE user_id=?`, uid).Scan(&img, &ver)
	if errors.Is(err, sql.ErrNoRows) || err != nil {
		return nil, 0, false
	}
	return img, ver, true
}

// DeleteAvatar removes a user's profile picture.
func (s *Store) DeleteAvatar(uid int64) error {
	_, err := s.DB.Exec(`DELETE FROM avatars WHERE user_id=?`, uid)
	return err
}

// AvatarVersions maps user id to the version of their picture, for pages that list people.
func (s *Store) AvatarVersions() map[int64]int64 {
	out := map[int64]int64{}
	rows, err := s.DB.Query(`SELECT user_id, ver FROM avatars`)
	if err != nil {
		return out
	}
	defer rows.Close()
	for rows.Next() {
		var id, v int64
		if rows.Scan(&id, &v) == nil {
			out[id] = v
		}
	}
	return out
}
