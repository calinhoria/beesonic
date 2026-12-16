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

// GuestName is the start of the name of the account a TV is on until somebody picks it. Each TV has its own, named
// after the app's device id: its playback is its own, and its token works for that device only. Nobody can sign in
// with it: its password is random and told to no one.
const GuestName = "TV guest"

// IsGuest tells a TV's own account from a person's.
func IsGuest(name string) bool {
	n, g := strings.ToLower(name), strings.ToLower(GuestName)
	return n == g || strings.HasPrefix(n, g+" ")
}

// notGuestSQL is IsGuest, for a query on the column name.
const notGuestSQL = `NOT (lower(name)=lower(?) OR lower(name) LIKE lower(?) || ' %')`

// GuestNameFor is the name of the account of the TV with this device id.
func GuestNameFor(device string) string { return GuestName + " " + device }

// Guest returns the account of the TV with this device id, making it the first time. The first TVs of this server
// shared one account, called just "TV guest": an old TV that has no device id to give still gets that one.
func (s *Store) Guest(device string) (*User, error) {
	name := GuestName
	if device != "" {
		name = GuestNameFor(device)
	}
	if u, err := s.UserByName(name); err == nil {
		return u, nil
	}
	var n int
	_ = s.DB.QueryRow(`SELECT COUNT(*) FROM users WHERE NOT `+notGuestSQL, GuestName, GuestName).Scan(&n)
	if n >= maxGuests {
		return nil, errors.New("too many TVs")
	}
	return s.createUser(name, RandHex(24), "", false)
}

// maxGuests is how many TVs of their own the server keeps accounts for.
const maxGuests = 100

// ValidDevice tells an id a TV could have from one that should not become part of an account's name.
func ValidDevice(id string) bool {
	if id == "" || len(id) > 64 {
		return false
	}
	for _, c := range id {
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_') {
			return false
		}
	}
	return true
}

// ClaimTV binds a TV's device id to a secret that only that TV knows, the first time the TV asks, so that another
// device at home that has learned the id from a device list cannot ask for the TV's account. It reports whether the
// secret is the TV's.
func (s *Store) ClaimTV(device, secret string) bool {
	sum := sha256.Sum256([]byte(secret))
	h := hex.EncodeToString(sum[:])
	key := "tv_secret:" + device
	// The first to ask keeps it, whoever asks at the same time.
	if _, err := s.DB.Exec(`INSERT OR IGNORE INTO settings(k,v) VALUES(?,?)`, key, h); err != nil {
		return false
	}
	return hmac.Equal([]byte(s.Setting(key)), []byte(h))
}

// TVClaims lists the device ids that a TV has claimed, so an admin can see them and free one.
func (s *Store) TVClaims() []string {
	rows, err := s.DB.Query(`SELECT substr(k, 11) FROM settings WHERE k LIKE 'tv\_secret:%' ESCAPE '\' ORDER BY k`)
	if err != nil {
		return nil
	}
	defer rows.Close()
	var out []string
	for rows.Next() {
		var d string
		if rows.Scan(&d) == nil {
			out = append(out, d)
		}
	}
	return out
}

// ForgetTV frees a claimed device id: the next TV to ask for it binds its own secret. It is for an admin, when another
// device took the id before the TV did, or the TV was reset and lost its secret.
func (s *Store) ForgetTV(device string) error {
	_, err := s.DB.Exec(`DELETE FROM settings WHERE k=?`, "tv_secret:"+device)
	return err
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
