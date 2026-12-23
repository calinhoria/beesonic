// Package store is the SQLite persistence layer.
package store

import (
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

var ErrNotFound = errors.New("not found")

type Store struct {
	DB *sql.DB
	// OnChange is told which kinds of data changed ("home", "playlists", "starred", "library") so clients can refresh.
	OnChange        func(kinds ...string)
	OnCatalogChange func()
}

func (s *Store) catalogChanged() {
	if s.OnCatalogChange != nil {
		s.OnCatalogChange()
	}
}

func (s *Store) changed(kinds ...string) {
	for _, kind := range kinds {
		if kind == "library" || kind == "playlists" || kind == "starred" {
			s.catalogChanged()
			break
		}
	}
	if s.OnChange != nil {
		s.OnChange(kinds...)
	}
}

const schema = `
CREATE TABLE IF NOT EXISTS settings(k TEXT PRIMARY KEY, v TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS users(
  id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE, password TEXT NOT NULL,
  email TEXT NOT NULL DEFAULT '', is_admin INTEGER NOT NULL DEFAULT 0,
  api_key TEXT NOT NULL UNIQUE, created INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS avatars(
  user_id INTEGER PRIMARY KEY, img BLOB NOT NULL, ver INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS folders(
  id INTEGER PRIMARY KEY, mf INTEGER NOT NULL, parent_id INTEGER NOT NULL DEFAULT 0,
  path TEXT NOT NULL UNIQUE, name TEXT NOT NULL, seen INTEGER NOT NULL DEFAULT 0);
CREATE INDEX IF NOT EXISTS folders_parent ON folders(parent_id);
CREATE TABLE IF NOT EXISTS folder_dates(path TEXT PRIMARY KEY, mf INTEGER NOT NULL, date INTEGER NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS artists(
  id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE, search TEXT NOT NULL DEFAULT '',
  album_count INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS albums(
  id INTEGER PRIMARY KEY, artist_id INTEGER NOT NULL REFERENCES artists(id), mf INTEGER NOT NULL DEFAULT 1,
  name TEXT NOT NULL COLLATE NOCASE, search TEXT NOT NULL DEFAULT '', year INTEGER NOT NULL DEFAULT 0,
  genre TEXT NOT NULL DEFAULT '', song_count INTEGER NOT NULL DEFAULT 0, duration INTEGER NOT NULL DEFAULT 0,
  created INTEGER NOT NULL, cover_song INTEGER NOT NULL DEFAULT 0, cover_path TEXT NOT NULL DEFAULT '',
  UNIQUE(artist_id,name));
CREATE INDEX IF NOT EXISTS albums_created ON albums(created);
CREATE INDEX IF NOT EXISTS albums_genre ON albums(genre);
CREATE TABLE IF NOT EXISTS songs(
  id INTEGER PRIMARY KEY, mf INTEGER NOT NULL DEFAULT 1, folder_id INTEGER NOT NULL,
  album_id INTEGER NOT NULL REFERENCES albums(id), artist_id INTEGER NOT NULL REFERENCES artists(id),
  path TEXT NOT NULL UNIQUE, mtime INTEGER NOT NULL, size INTEGER NOT NULL,
  title TEXT NOT NULL, search TEXT NOT NULL DEFAULT '', track INTEGER NOT NULL DEFAULT 0, disc INTEGER NOT NULL DEFAULT 0,
  year INTEGER NOT NULL DEFAULT 0, genre TEXT NOT NULL DEFAULT '', duration INTEGER NOT NULL DEFAULT 0,
  bitrate INTEGER NOT NULL DEFAULT 0, sample_rate INTEGER NOT NULL DEFAULT 0, channels INTEGER NOT NULL DEFAULT 0,
  bit_depth INTEGER NOT NULL DEFAULT 0, suffix TEXT NOT NULL DEFAULT '', mime TEXT NOT NULL DEFAULT '',
  comment TEXT NOT NULL DEFAULT '', composer TEXT NOT NULL DEFAULT '', has_art INTEGER NOT NULL DEFAULT 0,
  created INTEGER NOT NULL, seen INTEGER NOT NULL DEFAULT 0);
CREATE INDEX IF NOT EXISTS songs_album ON songs(album_id);
CREATE INDEX IF NOT EXISTS songs_artist ON songs(artist_id);
CREATE INDEX IF NOT EXISTS songs_folder ON songs(folder_id);
CREATE INDEX IF NOT EXISTS songs_genre ON songs(genre);
CREATE TABLE IF NOT EXISTS annotations(
  user_id INTEGER NOT NULL, kind TEXT NOT NULL, item_id INTEGER NOT NULL,
  starred INTEGER, rating INTEGER NOT NULL DEFAULT 0, play_count INTEGER NOT NULL DEFAULT 0, last_played INTEGER,
  PRIMARY KEY(user_id,kind,item_id)) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS playlists(
  id INTEGER PRIMARY KEY, name TEXT NOT NULL, owner_id INTEGER NOT NULL, comment TEXT NOT NULL DEFAULT '',
  public INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL, changed INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS playlist_songs(
  playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE, pos INTEGER NOT NULL,
  song_id INTEGER NOT NULL REFERENCES songs(id) ON DELETE CASCADE, PRIMARY KEY(playlist_id,pos)) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS play_queue(
  user_id INTEGER PRIMARY KEY, ids TEXT NOT NULL DEFAULT '', cur INTEGER NOT NULL DEFAULT 0,
  position INTEGER NOT NULL DEFAULT 0, changed INTEGER NOT NULL DEFAULT 0, changed_by TEXT NOT NULL DEFAULT '',
  extra TEXT NOT NULL DEFAULT '{}');
CREATE TABLE IF NOT EXISTS bookmarks(
  user_id INTEGER NOT NULL, song_id INTEGER NOT NULL, position INTEGER NOT NULL, comment TEXT NOT NULL DEFAULT '',
  created INTEGER NOT NULL, changed INTEGER NOT NULL, PRIMARY KEY(user_id,song_id)) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS shares(
  id TEXT PRIMARY KEY, user_id INTEGER NOT NULL, description TEXT NOT NULL DEFAULT '', created INTEGER NOT NULL,
  expires INTEGER NOT NULL DEFAULT 0, visits INTEGER NOT NULL DEFAULT 0, last_visit INTEGER NOT NULL DEFAULT 0,
  ids TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS radios(
  id INTEGER PRIMARY KEY, name TEXT NOT NULL, stream_url TEXT NOT NULL, home_url TEXT NOT NULL DEFAULT '');
CREATE TABLE IF NOT EXISTS chat(id INTEGER PRIMARY KEY, user TEXT NOT NULL, ts INTEGER NOT NULL, msg TEXT NOT NULL);
`

// Open opens (and migrates) the database in dir with a deliberately small memory profile.
func Open(dir string) (*Store, error) {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return nil, err
	}
	// A data folder from before the rename to BeeSonic keeps its library: the database takes the new name.
	file := filepath.Join(dir, "beesonic.db")
	if _, err := os.Stat(file); os.IsNotExist(err) {
		for _, end := range []string{"-wal", "-shm", ""} {
			old := filepath.Join(dir, "castbox.db"+end)
			if err := os.Rename(old, file+end); err != nil && !os.IsNotExist(err) {
				return nil, err
			}
		}
	}
	dsn := "file:" + file +
		"?_txlock=immediate&_pragma=busy_timeout(10000)&_pragma=journal_mode(WAL)&_pragma=synchronous(NORMAL)" +
		"&_pragma=foreign_keys(1)&_pragma=cache_size(-2048)&_pragma=temp_store(2)&_pragma=mmap_size(0)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(6)
	db.SetMaxIdleConns(2)
	db.SetConnMaxIdleTime(2 * time.Minute)
	if _, err := db.Exec(schema); err != nil {
		return nil, err
	}
	migrate(db)
	migrateYT(db)
	s := &Store{DB: db}
	s.ensureSearches()
	s.ensureLyrics()
	if err := s.removeLegacyCatalogRevision(); err != nil {
		db.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error { return s.DB.Close() }

func RandHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// ---- settings ----

func (s *Store) Setting(k string) string {
	var v string
	_ = s.DB.QueryRow(`SELECT v FROM settings WHERE k=?`, k).Scan(&v)
	return v
}

func (s *Store) SetSetting(k, v string) error {
	_, err := s.DB.Exec(`INSERT INTO settings(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v`, k, v)
	return err
}

// ---- users ----

type User struct {
	ID        int64
	Name      string
	Password  string
	Email     string
	Admin     bool
	APIKey    string
	Created   int64
	FirstName string
	LastName  string
}

const userCols = `id,name,password,email,is_admin,api_key,created,first_name,last_name`

func scanUser(r interface{ Scan(...any) error }) (*User, error) {
	u := &User{}
	var adm int
	if err := r.Scan(&u.ID, &u.Name, &u.Password, &u.Email, &adm, &u.APIKey, &u.Created, &u.FirstName, &u.LastName); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return nil, ErrNotFound
		}
		return nil, err
	}
	u.Admin = adm == 1
	return u, nil
}

func (s *Store) UserByName(n string) (*User, error) {
	return scanUser(s.DB.QueryRow(`SELECT `+userCols+` FROM users WHERE name=?`, n))
}
func (s *Store) UserByID(id int64) (*User, error) {
	return scanUser(s.DB.QueryRow(`SELECT `+userCols+` FROM users WHERE id=?`, id))
}
func (s *Store) UserByKey(k string) (*User, error) {
	return scanUser(s.DB.QueryRow(`SELECT `+userCols+` FROM users WHERE api_key=?`, k))
}

func (s *Store) Users() ([]*User, error) {
	rows, err := s.DB.Query(`SELECT `+userCols+` FROM users WHERE `+notGuestSQL+` ORDER BY name`, GuestName, GuestName)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*User
	for rows.Next() {
		u, err := scanUser(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, u)
	}
	return out, rows.Err()
}

func (s *Store) CreateUser(name, pass, email string, admin bool) (*User, error) {
	if IsGuest(strings.TrimSpace(name)) {
		return nil, errors.New("that name is kept for TVs")
	}
	return s.createUser(name, pass, email, admin)
}

func (s *Store) createUser(name, pass, email string, admin bool) (*User, error) {
	name = strings.TrimSpace(name)
	if name == "" || pass == "" {
		return nil, errors.New("name and password required")
	}
	a := 0
	if admin {
		a = 1
	}
	res, err := s.DB.Exec(`INSERT INTO users(name,password,email,is_admin,api_key,created) VALUES(?,?,?,?,?,?)`,
		name, pass, email, a, RandHex(16), time.Now().Unix())
	if err != nil {
		return nil, err
	}
	id, _ := res.LastInsertId()
	return s.UserByID(id)
}

func (s *Store) UpdateUser(id int64, pass, email *string, admin *bool) error {
	if pass != nil && *pass != "" {
		if _, err := s.DB.Exec(`UPDATE users SET password=? WHERE id=?`, *pass, id); err != nil {
			return err
		}
	}
	if email != nil {
		if _, err := s.DB.Exec(`UPDATE users SET email=? WHERE id=?`, *email, id); err != nil {
			return err
		}
	}
	if admin != nil {
		a := 0
		if *admin {
			a = 1
		}
		if _, err := s.DB.Exec(`UPDATE users SET is_admin=? WHERE id=?`, a, id); err != nil {
			return err
		}
	}
	return nil
}

func (s *Store) RotateAPIKey(id int64) (string, error) {
	k := RandHex(16)
	_, err := s.DB.Exec(`UPDATE users SET api_key=? WHERE id=?`, k, id)
	return k, err
}

func (s *Store) DeleteUser(id int64) error {
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, q := range []string{
		`DELETE FROM annotations WHERE user_id=?`, `DELETE FROM playlists WHERE owner_id=?`,
		`DELETE FROM play_queue WHERE user_id=?`, `DELETE FROM bookmarks WHERE user_id=?`,
		`DELETE FROM shares WHERE user_id=?`, `DELETE FROM users WHERE id=?`,
		`DELETE FROM yt_cards WHERE section='user:'||?`, `DELETE FROM settings WHERE k='yt_channel:'||?`,
		`DELETE FROM search_history WHERE user_id=?`, `DELETE FROM avatars WHERE user_id=?`,
	} {
		if _, err := tx.Exec(q, id); err != nil {
			return err
		}
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	s.catalogChanged()
	return nil
}

func (s *Store) UserCount() int {
	var n int
	_ = s.DB.QueryRow(`SELECT COUNT(*) FROM users WHERE `+notGuestSQL, GuestName, GuestName).Scan(&n)
	return n
}

// SetNames sets the first and last name shown for an account (either may be empty).
func (s *Store) SetNames(id int64, first, last string) error {
	_, err := s.DB.Exec(`UPDATE users SET first_name=?, last_name=? WHERE id=?`, strings.TrimSpace(first), strings.TrimSpace(last), id)
	return err
}

// Display is the name to greet a person with: the first name, else the username.
func (u *User) Display() string {
	if u.FirstName != "" {
		return u.FirstName
	}
	return u.Name
}

// Full is first and last name together, empty when none is set.
func (u *User) Full() string { return strings.TrimSpace(u.FirstName + " " + u.LastName) }
