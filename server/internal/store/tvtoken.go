package store

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"strconv"
	"strings"
	"time"
)

// A shared TV is signed in as whoever picked it last, without ever having their password: the server gives it a token
// of its own. It stops working when the password changes, and never carries admin rights.
const (
	tvTokenPrefix = "tv1."
	TVTokenLife   = 30 * 24 * time.Hour
)

// GuestName is the account a shared TV is on until somebody picks it. Nobody can sign in with it: its password is
// random and told to no one.
const GuestName = "TV guest"

// Guest returns that account, making it the first time.
func (s *Store) Guest() (*User, error) {
	if u, err := s.UserByName(GuestName); err == nil {
		return u, nil
	}
	return s.CreateUser(GuestName, RandHex(24), "", false)
}

// IsTVToken tells a TV's token from an account's API key.
func IsTVToken(s string) bool { return strings.HasPrefix(s, tvTokenPrefix) }

func (s *Store) tvSecret() []byte {
	v := s.Setting("tv_secret")
	if v == "" {
		v = RandHex(32)
		_ = s.SetSetting("tv_secret", v)
	}
	return []byte(v)
}

func (s *Store) tvSign(u *User, exp int64) string {
	m := hmac.New(sha256.New, s.tvSecret())
	m.Write([]byte(strconv.FormatInt(u.ID, 10) + "\x00" + strconv.FormatInt(exp, 10) + "\x00" + u.Password))
	return hex.EncodeToString(m.Sum(nil))
}

// TVToken signs a TV in as u until the given time.
func (s *Store) TVToken(u *User, until time.Time) string {
	exp := until.Unix()
	return tvTokenPrefix + strconv.FormatInt(u.ID, 10) + "." + strconv.FormatInt(exp, 10) + "." + s.tvSign(u, exp)
}

// UserByTVToken returns who the token signs in, and until when.
func (s *Store) UserByTVToken(token string) (*User, time.Time, error) {
	bad := errors.New("invalid or expired TV token")
	f := strings.Split(token, ".")
	if len(f) != 4 || !IsTVToken(token) {
		return nil, time.Time{}, bad
	}
	uid, e1 := strconv.ParseInt(f[1], 10, 64)
	exp, e2 := strconv.ParseInt(f[2], 10, 64)
	if e1 != nil || e2 != nil || time.Now().Unix() >= exp {
		return nil, time.Time{}, bad
	}
	u, err := s.UserByID(uid)
	if err != nil || !hmac.Equal([]byte(s.tvSign(u, exp)), []byte(f[3])) {
		return nil, time.Time{}, bad
	}
	u.Admin = false
	return u, time.Unix(exp, 0), nil
}
