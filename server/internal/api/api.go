// Package api implements the OpenSubsonic REST API.
package api

import (
	"beesonic/internal/yt"
	"context"
	"crypto/md5"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os/exec"
	"path"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"beesonic/internal/hub"
	"beesonic/internal/scanner"
	"beesonic/internal/store"
)

const (
	apiVersion = "1.16.1"
	ServerName = "beesonic"
)

type Server struct {
	St       *store.Store
	Hub      *hub.Hub
	Scan     *scanner.Scanner
	Roots    []string
	CacheDir string
	// CookieAuth lets the bundled web UI authenticate media requests with its session cookie.
	CookieAuth func(*http.Request) *store.User
	// YT downloads/streams YouTube audio (nil when yt-dlp is unavailable).
	YT *yt.Manager
	ys ytState
	rs radioState
	// Emit broadcasts a JSON event to every connected device (set by main to the hub).
	Emit func(any)
	// OnlineLyrics lets songs without lyrics of their own get them from LRCLIB (on unless turned off in main).
	OnlineLyrics bool
	lyricsMu     sync.Mutex

	ffmpeg   string
	transSem chan struct{}
	artSem   chan struct{}
	handlers map[string]handler
	lastScan atomic.Int64
	catalog  catalogExports
}

// ServerVersion is set by release builds (-ldflags "-X beesonic/internal/api.ServerVersion=…").
var ServerVersion = "1.0.1-beta"

type handler func(c *Ctx, r *Response) error

type Ctx struct {
	S    *Server
	W    http.ResponseWriter
	R    *http.Request
	User *store.User
	// tag, when set, goes in front of an MP3 stream instead of the file's own (a speaker's stream, see id3tag.go).
	tag         []byte
	audioOffset int64
}

type apiErr struct {
	Code int
	Msg  string
}

func (e *apiErr) Error() string { return e.Msg }

func missing(k string) error  { return &apiErr{10, "Required parameter is missing: " + k} }
func notFound(w string) error { return &apiErr{70, w + " not found"} }
func forbidden() error        { return &apiErr{50, "User is not authorized for the given operation"} }
func generic(m string) error  { return &apiErr{0, m} }

// errHandled signals the handler already wrote the response (media endpoints).
var bgCtx = context.Background()

var errHandled = errors.New("handled")

func New(st *store.Store, h *hub.Hub, sc *scanner.Scanner, roots []string, cacheDir string) *Server {
	s := &Server{St: st, Hub: h, Scan: sc, Roots: roots, CacheDir: cacheDir,
		transSem: make(chan struct{}, 3), artSem: make(chan struct{}, 2)}
	if p, err := exec.LookPath("ffmpeg"); err == nil {
		s.ffmpeg = p
	}
	s.handlers = map[string]handler{}
	s.registerSystem()
	s.registerBrowse()
	s.registerLists()
	s.registerCatalog()
	st.OnCatalogChange = func() { s.catalog.dirty.Store(true) }
	s.registerMedia()
	s.reg("castTicket", s.castTicket)
	s.reg("castStream", s.castStream)
	s.registerUserData()
	s.ytAPI()
	s.radioAPI()
	s.ys.pl = map[string]*cachedPL{}
	return s
}

func (s *Server) reg(names string, h handler) {
	for _, n := range strings.Split(names, ",") {
		s.handlers[n] = h
	}
}

// ---- params ----

func (c *Ctx) S1(k string) string { return c.R.Form.Get(k) }
func (c *Ctx) Need(k string) (string, error) {
	v := c.R.Form.Get(k)
	if v == "" {
		return "", missing(k)
	}
	return v, nil
}
func (c *Ctx) List(k string) []string { return c.R.Form[k] }
func (c *Ctx) Int(k string, def int) int {
	if v, err := strconv.Atoi(c.R.Form.Get(k)); err == nil {
		return v
	}
	return def
}
func (c *Ctx) I64(k string) int64 {
	v, _ := strconv.ParseInt(c.R.Form.Get(k), 10, 64)
	return v
}
func (c *Ctx) Bool(k string) bool {
	v := strings.ToLower(c.R.Form.Get(k))
	return v == "true" || v == "1"
}
func (c *Ctx) Has(k string) bool { _, ok := c.R.Form[k]; return ok }

// ---- ids ----

func mk(kind string, id int64) string { return kind + "_" + strconv.FormatInt(id, 10) }

func parseID(s string) (kind string, id int64, ok bool) {
	if i := strings.IndexByte(s, '_'); i > 0 {
		kind, s = s[:i], s[i+1:]
	}
	n, err := strconv.ParseInt(s, 10, 64)
	return kind, n, err == nil
}

// idOf parses an id that must be of the given kind (or bare).
func idOf(s, kind string) (int64, error) {
	k, n, ok := parseID(s)
	if !ok || (k != "" && k != kind) {
		return 0, notFound("Item")
	}
	return n, nil
}

func (c *Ctx) IDOf(param, kind string) (int64, error) {
	v, err := c.Need(param)
	if err != nil {
		return 0, err
	}
	return idOf(v, kind)
}

func (c *Ctx) IDs(param, kind string) []int64 {
	var out []int64
	for _, v := range c.List(param) {
		if n, err := idOf(v, kind); err == nil {
			out = append(out, n)
		}
	}
	return out
}

func ts(unix int64) string {
	if unix <= 0 {
		return ""
	}
	return time.Unix(unix, 0).UTC().Format("2006-01-02T15:04:05.000Z")
}

// ---- dispatch ----

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	name := strings.TrimSuffix(path.Base(r.URL.Path), ".view")
	limit := int64(1 << 20)
	if name == "setAvatar" || name == "radioLogo" {
		limit = 17 << 20 // a picture upload
	}
	r.Body = http.MaxBytesReader(w, r.Body, limit)
	_ = r.ParseForm()
	c := &Ctx{S: s, W: w, R: r}
	resp := &Response{Xmlns: "http://subsonic.org/restapi", Status: "ok", Version: apiVersion,
		Type: ServerName, ServerVersion: ServerVersion, OpenSubsonic: true}

	h, ok := s.handlers[name]
	var err error
	switch {
	case !ok:
		err = &apiErr{70, "Unknown endpoint: " + name}
	case name == "castStream":
		// The handler verifies a scoped ticket instead of account credentials.
	case name == "getOpenSubsonicExtensions":
		// public per spec
	default:
		c.User, err = s.authenticate(c, name)
		if err == nil && store.IsGuest(c.User.Name) && !guestMay[name] {
			err = &apiErr{50, "A TV nobody has picked has YouTube and radio only"}
		}
		if err == nil && ytUses[name] && s.prefs(c.User.ID).NoYoutube {
			err = ytOff()
		}
	}
	if err == nil && ok {
		err = h(c, resp)
	}
	if errors.Is(err, errHandled) {
		return
	}
	if err != nil {
		var ae *apiErr
		if !errors.As(err, &ae) {
			ae = &apiErr{0, err.Error()}
		}
		resp.Status, resp.Error = "failed", &Error{ae.Code, ae.Msg}
		if ae.Code == 40 || ae.Code == 44 {
			time.Sleep(250 * time.Millisecond) // slow down credential guessing
		}
	}
	s.write(w, r, resp)
}

func (s *Server) write(w http.ResponseWriter, r *http.Request, resp *Response) {
	w.Header().Set("Cache-Control", "no-store")
	// The Castbox apps send "castbox-…" as their client name.
	if strings.HasPrefix(r.Form.Get("c"), "castbox") {
		resp.OldExt, resp.Ext = resp.Ext, nil
	}
	switch f := r.Form.Get("f"); f {
	case "json", "jsonp":
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		b, _ := json.Marshal(map[string]any{"subsonic-response": resp})
		if cb := r.Form.Get("callback"); f == "jsonp" && cb != "" {
			w.Header().Set("Content-Type", "text/javascript; charset=utf-8")
			fmt.Fprintf(w, "%s(%s);", sanitizeCallback(cb), b)
			return
		}
		_, _ = w.Write(b)
	default:
		w.Header().Set("Content-Type", "text/xml; charset=utf-8")
		_, _ = w.Write([]byte(xml.Header))
		_ = xml.NewEncoder(w).Encode(resp)
	}
}

func sanitizeCallback(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r == '_' || r == '.' || r >= '0' && r <= '9' || r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' {
			b.WriteRune(r)
		}
	}
	return b.String()
}

// guestMay is what a TV nobody has picked needs: its Home, YouTube, radio and what it queues from them.
var guestMay = map[string]bool{"ping": true, "getOpenSubsonicExtensions": true, "getHome": true, "getCoverArt": true, "stream": true,
	"getSong": true, "getPlayQueue": true, "ytSearch": true, "ytPlaylist": true, "ytQueue": true, "ytRefreshSection": true,
	"radioPopular": true, "radioSearch": true, "radioPlay": true, "radioAddStation": true}

var cookieOK = map[string]bool{"ytSearch": true, "ytPlaylist": true, "ytPlay": true, "ytQueue": true, "ytAddPlaylist": true, "ytStatus": true, "ytDownload": true, "ytDownloads": true, "ytDownloadTracks": true, "ytDownloadCtl": true, "ytStream": true, "ytRefreshSection": true, "getHome": true, "getRadioCountry": true, "setRadioCountry": true, "radioPlay": true, "radioSearch": true, "radioPopular": true, "radioInfo": true, "radioAdd": true, "radioAddStation": true, "radioGet": true, "radioSave": true, "radioDelete": true, "radioLogo": true, "stream": true, "download": true, "getCoverArt": true, "getAvatar": true, "setAvatar": true, "setProfile": true, "deleteAvatar": true,
	"getLyrics": true, "getLyricsBySongId": true}

// cookieWrite are the cookie calls that change an account. The cookie is SameSite=Lax, which a link from another site
// still carries, so these take the cookie only on a POST that the server's own page sent.
var cookieWrite = map[string]bool{"setAvatar": true, "setProfile": true, "deleteAvatar": true}

func sameOriginPost(r *http.Request) bool {
	if r.Method != http.MethodPost {
		return false
	}
	if site := r.Header.Get("Sec-Fetch-Site"); site != "" {
		return site == "same-origin"
	}
	o, err := url.Parse(r.Header.Get("Origin"))
	return err == nil && o.Host != "" && o.Host == r.Host
}

func (s *Server) authenticate(c *Ctx, name string) (*store.User, error) {
	f := c.R.Form
	u, p, t, salt, key := f.Get("u"), f.Get("p"), f.Get("t"), f.Get("s"), f.Get("apiKey")
	switch {
	case key != "":
		if u != "" || p != "" || t != "" {
			return nil, &apiErr{43, "Multiple conflicting authentication mechanisms provided"}
		}
		var usr *store.User
		var err error
		if store.IsTVToken(key) {
			usr, _, err = s.St.UserByTVToken(key)
		} else {
			usr, err = s.St.UserByKey(key)
		}
		if err != nil {
			return nil, &apiErr{44, "Invalid API key"}
		}
		return usr, nil
	case u == "":
		if cookieOK[name] && s.CookieAuth != nil && (!cookieWrite[name] || sameOriginPost(c.R)) {
			if usr := s.CookieAuth(c.R); usr != nil {
				return usr, nil
			}
		}
		return nil, &apiErr{10, "Required parameter is missing: u"}
	}
	usr, err := s.St.UserByName(u)
	bad := &apiErr{40, "Wrong username or password"}
	if err != nil {
		return nil, bad
	}
	switch {
	case t != "" && salt != "":
		sum := md5.Sum([]byte(usr.Password + salt))
		if subtle.ConstantTimeCompare([]byte(hex.EncodeToString(sum[:])), []byte(strings.ToLower(t))) != 1 {
			return nil, bad
		}
	case p != "":
		if strings.HasPrefix(p, "enc:") {
			if b, err := hex.DecodeString(p[4:]); err == nil {
				p = string(b)
			}
		}
		if subtle.ConstantTimeCompare([]byte(p), []byte(usr.Password)) != 1 {
			return nil, bad
		}
	default:
		return nil, &apiErr{10, "Required parameter is missing: p or t/s"}
	}
	return usr, nil
}

func (c *Ctx) admin() error {
	if c.User == nil || !c.User.Admin {
		return forbidden()
	}
	return nil
}

// ---- converters ----

func (s *Server) relPath(sg *store.Song) string {
	if sg.MF >= 1 && int(sg.MF) <= len(s.Roots) {
		if rel, err := filepath.Rel(s.Roots[sg.MF-1], sg.Path); err == nil {
			return filepath.ToSlash(rel)
		}
	}
	return filepath.Base(sg.Path)
}

func (s *Server) child(sg *store.Song) Child {
	ch := Child{
		ID: mk("tr", sg.ID), Parent: mk("fo", sg.FolderID), Title: sg.Title, Album: sg.Album, Artist: sg.Artist,
		Track: sg.Track, Year: sg.Year, Genre: sg.Genre, Size: sg.Size, ContentType: sg.Mime, Suffix: sg.Suffix,
		Duration: sg.Duration, BitRate: sg.Bitrate, Path: s.relPath(sg), PlayCount: sg.PlayCount, DiscNumber: sg.Disc,
		Created: ts(sg.Created), AlbumID: mk("al", sg.AlbumID), ArtistID: mk("ar", sg.ArtistID), Type: "music",
		Starred: ts(sg.Starred), UserRating: sg.Rating, Played: ts(sg.LastPlayed),
		BitDepth: sg.BitDepth, SamplingRate: sg.SampleRate, ChannelCount: sg.Channels, MediaType: "song",
		DisplayArtist: sg.Artist, DisplayAlbumArtist: sg.AlbumArtist, DisplayComposer: sg.Composer,
		Artists:      []ArtistRef{{mk("ar", sg.ArtistID), sg.Artist}},
		AlbumArtists: []ArtistRef{{mk("ar", sg.AlbumArtistID), sg.AlbumArtist}},
	}
	if sg.HasArt {
		ch.CoverArt = mk("tr", sg.ID)
	} else {
		ch.CoverArt = mk("al", sg.AlbumID)
	}
	if sg.Genre != "" {
		ch.Genres = []ItemGenre{{sg.Genre}}
	}
	return ch
}

func (s *Server) children(songs []*store.Song) []Child {
	out := make([]Child, len(songs))
	for i, sg := range songs {
		out[i] = s.child(sg)
	}
	return out
}

func hasCover(a *store.Album) bool { return a.CoverSong > 0 || a.CoverPath != "" }

func albumID3(a *store.Album) AlbumID3 {
	x := AlbumID3{
		ID: mk("al", a.ID), Name: a.Name, Artist: a.Artist, ArtistID: mk("ar", a.ArtistID), SongCount: a.SongCount,
		Duration: a.Duration, PlayCount: a.PlayCount, Created: ts(a.Created), Starred: ts(a.Starred), Year: a.Year,
		Genre: a.Genre, UserRating: a.Rating, Played: ts(a.LastPlayed), DisplayArtist: a.Artist, MediaType: "album",
		Artists: []ArtistRef{{mk("ar", a.ArtistID), a.Artist}},
	}
	if hasCover(a) {
		x.CoverArt = mk("al", a.ID)
	}
	if a.Genre != "" {
		x.Genres = []ItemGenre{{a.Genre}}
	}
	return x
}

func albumChild(a *store.Album) Child {
	ch := Child{ID: mk("al", a.ID), Parent: mk("ar", a.ArtistID), IsDir: true, Title: a.Name, Album: a.Name,
		Artist: a.Artist, Year: a.Year, Genre: a.Genre, Created: ts(a.Created), Starred: ts(a.Starred),
		PlayCount: a.PlayCount, UserRating: a.Rating, ArtistID: mk("ar", a.ArtistID), Duration: a.Duration}
	if hasCover(a) {
		ch.CoverArt = mk("al", a.ID)
	}
	return ch
}

func artistID3(a *store.Artist) ArtistID3 {
	return ArtistID3{ID: mk("ar", a.ID), Name: a.Name, CoverArt: mk("ar", a.ID), AlbumCount: a.AlbumCount,
		Starred: ts(a.Starred), UserRating: a.Rating}
}

func (s *Server) albumsID3(l []*store.Album) []AlbumID3 {
	out := make([]AlbumID3, len(l))
	for i, a := range l {
		out[i] = albumID3(a)
	}
	return out
}
