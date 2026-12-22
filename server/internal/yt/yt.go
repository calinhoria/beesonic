// Package yt downloads YouTube audio with yt-dlp exactly like the user's ytdl.sh does, and lets the first bytes be
// streamed while the file is still being fetched. Nothing is stored for searches; only played songs become library songs.
package yt

import (
	"bytes"
	"context"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"time"

	"beesonic/internal/scanner"
	"beesonic/internal/store"
)

//go:embed ytm.py
var ytmPy []byte

//go:embed ytnorm.py
var ytnormPy []byte

//go:embed ytsave.py
var ytsavePy []byte

//go:embed backend_pytubefix.py
var pytubefixPy []byte

// scriptBackends are the python backends shipped with beesonic; one is offered when its module imports.
var scriptBackends = []struct {
	name, module, file string
	src                []byte
}{
	{"pytubefix", "pytubefix", "backend_pytubefix.py", pytubefixPy},
}

// Track is one YouTube Music song as returned by search / playlist calls (never stored).
type Track struct {
	ID       string `json:"id"`
	Title    string `json:"title"`
	Artist   string `json:"artist"`
	Album    string `json:"album,omitempty"`
	Duration int    `json:"duration"`
	Cover    string `json:"cover,omitempty"`
}

type Manager struct {
	st    *store.Store
	sc    *scanner.Scanner
	music string // first music root: downloads land here, like ytdl.sh
	work  string // helper scripts and small temporary files
	tmp   string // where songs are fetched and converted, see downloadFolder
	dbp   string
	env   []string
	bin   string

	mu    sync.Mutex
	jobs  map[string]*job
	meta  map[string]Track
	after map[string][]string
	// OnProgress is called (from several goroutines) whenever a download changes state or moves by about 1%.
	OnProgress func(Progress)
	prog       map[string]Progress
	// OnFail is called with the placeholder song id when a download failed and its row was removed.
	OnFail func(songID int64)
	// OnItem is called when a queue item changed state or counters.
	OnItem func(it store.DLItem)
	// OnBatchDone writes the playlist of a finished batch (files: library file names in playlist order).
	OnBatchDone func(it store.DLItem, files []string) error

	q    queue
	bk   backends
	urls map[string]cachedURL
}

// Who started a download, for the log: the user and where from (search | play | playlist).
type Who struct {
	User   int64
	Source string
}

// Progress is the live state of one video being fetched: queued | downloading | converting | done | error.
type Progress struct {
	ID    string  `json:"id"`
	Song  int64   `json:"sid"`
	Item  int64   `json:"item"`
	State string  `json:"st"`
	Pct   float64 `json:"p"`
}

func (m *Manager) emit(j *job, state string, pct float64) {
	pr := Progress{ID: j.id, Song: j.songID, Item: j.itemID, State: state, Pct: pct}
	m.mu.Lock()
	if m.prog == nil {
		m.prog = map[string]Progress{}
	}
	if state == "done" || state == "error" {
		delete(m.prog, j.id)
	} else {
		m.prog[j.id] = pr
	}
	cb := m.OnProgress
	m.mu.Unlock()
	if cb != nil {
		cb(pr)
	}
}

// ProgressOf returns the live progress of a video, if it is being fetched.
func (m *Manager) ProgressOf(id string) (Progress, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	p, ok := m.prog[id]
	return p, ok
}

type job struct {
	id       string
	songID   int64
	tmp      string
	started  chan struct{} // closed once the temp file has data
	finished chan struct{} // closed when the whole job ended
	itemID   int64
	ctx      context.Context
	cancel   context.CancelFunc
	stopped  bool // killed by pause / cancel (guarded by Manager.mu)
	dlDone   bool // audio fully downloaded (conversion running)
	err      error
	final    string
}

var pctRe = regexp.MustCompile(`^\[download\]\s+([0-9.]+)%`)
var idRe = regexp.MustCompile(`^[A-Za-z0-9_-]{11}$`)

// downloadFolder is where songs are fetched and converted before they go to the library: a folder of our own in dir, such
// as on another disk to spare an SD card, or work when dir is not set or cannot be used.
func downloadFolder(dir, work string) string {
	if dir == "" {
		return work
	}
	own := filepath.Join(dir, "beesonic-ytdl")
	_ = os.RemoveAll(own) // what a restart left
	err := os.MkdirAll(own, 0o755)
	if err == nil {
		probe := filepath.Join(own, "probe")
		if err = os.WriteFile(probe, []byte("x"), 0o644); err == nil {
			_ = os.Remove(probe)
			return own
		}
	}
	log.Printf("yt: BEESONIC_YT_TMP cannot be used, downloads go through %s: %v", work, err)
	return work
}

func New(st *store.Store, sc *scanner.Scanner, music, dataDir string) *Manager {
	m := &Manager{st: st, sc: sc, music: music, work: filepath.Join(dataDir, "ytdl"), dbp: filepath.Join(dataDir, "beesonic.db"),
		jobs: map[string]*job{}, meta: map[string]Track{}, after: map[string][]string{}}
	_ = os.RemoveAll(m.work)
	_ = os.MkdirAll(m.work, 0o755)
	_ = os.WriteFile(filepath.Join(m.work, "ytm.py"), ytmPy, 0o644)
	_ = os.WriteFile(filepath.Join(m.work, "ytnorm.py"), ytnormPy, 0o644)
	_ = os.WriteFile(filepath.Join(m.work, "ytsave.py"), ytsavePy, 0o644)
	for _, b := range scriptBackends {
		_ = os.WriteFile(filepath.Join(m.work, b.file), b.src, 0o644)
	}
	m.tmp = downloadFolder(os.Getenv("BEESONIC_YT_TMP"), m.work)
	path := os.Getenv("PATH")
	if extra := os.Getenv("BEESONIC_YT_PATH"); extra != "" {
		path = extra + string(os.PathListSeparator) + path
	}
	m.env = append(os.Environ(), "PATH="+path, "XDG_CACHE_HOME="+filepath.Join(m.work, "cache"), "PYTHONUNBUFFERED=1")
	if py := os.Getenv("BEESONIC_YT_PYPATH"); py != "" {
		m.env = append(m.env, "PYTHONPATH="+py)
	}
	for _, d := range filepath.SplitList(path) {
		if p := filepath.Join(d, exe("yt-dlp")); fileExists(p) {
			m.bin = p
			break
		}
	}
	// A restart loses every running job: drop their placeholder rows so the next scan/queue does not see ghosts.
	if n, _ := st.DeleteSongsByPathPrefix(filepath.Join(music, ".yt_"), time.Now().Unix()+60, false); n > 0 {
		log.Printf("yt: removed %d stale placeholders", n)
	}
	_, _ = st.DeleteSongsByPathPrefix(filepath.Join(music, ".radio_"), time.Now().Unix()+60, false)
	go func() { // placeholders of playlists that were never fully played would otherwise linger as empty albums
		for range time.Tick(30 * time.Minute) {
			m.mu.Lock()
			idle := len(m.jobs) == 0
			m.mu.Unlock()
			if idle {
				_, _ = st.DeleteSongsByPathPrefix(filepath.Join(music, ".yt_"), time.Now().Add(-2*time.Hour).Unix(), true)
				_, _ = st.DeleteSongsByPathPrefix(filepath.Join(music, ".radio_"), time.Now().Add(-24*time.Hour).Unix(), true)
			}
		}
	}()
	return m
}

// Start runs the download queue; call it once the On* hooks are set.
func (m *Manager) Start() { m.startQueue() }

// Enabled: some backend can fetch YouTube audio.
func (m *Manager) Enabled() bool { return len(m.Backends()) > 0 }

func fileExists(p string) bool { _, err := os.Stat(p); return err == nil }

// exe is a program's file name on this system.
func exe(name string) string {
	if runtime.GOOS == "windows" {
		return name + ".exe"
	}
	return name
}

// python is the interpreter's command: Windows installs call it "python".
var python = func() string {
	if runtime.GOOS == "windows" {
		return "python"
	}
	return "python3"
}()

func (m *Manager) cmd(ctx context.Context, name string, args ...string) *exec.Cmd {
	c := exec.CommandContext(ctx, name, args...)
	c.Env = m.env
	return c
}

// ---- search / browse (ytmusicapi helper) ----

func (m *Manager) ytm(ctx context.Context, args ...string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	var out, errb bytes.Buffer
	c := m.cmd(ctx, python, append([]string{filepath.Join(m.work, "ytm.py")}, args...)...)
	c.Stdout, c.Stderr = &out, &errb
	if err := c.Run(); err != nil {
		return nil, fmt.Errorf("youtube: %v: %s", err, lastLines(errb.String(), 2))
	}
	return out.Bytes(), nil
}

type Playlist struct {
	ID     string  `json:"id"`
	Title  string  `json:"title"`
	Author string  `json:"author"`
	Cover  string  `json:"cover"`
	Tracks []Track `json:"tracks"`
}

type PlaylistHit struct {
	ID       string `json:"id"`
	Title    string `json:"title"`
	Subtitle string `json:"subtitle"`
	Count    string `json:"count"`
	Cover    string `json:"cover"`
}

type Card struct {
	Section  string `json:"section"`
	ID       string `json:"id"`
	Title    string `json:"title"`
	Subtitle string `json:"subtitle"`
	Cover    string `json:"cover"`
}

func (m *Manager) SearchSongs(ctx context.Context, q string) ([]Track, error) {
	b, err := m.ytm(ctx, "search", q, "songs")
	if err != nil {
		return nil, err
	}
	var out []Track
	return out, json.Unmarshal(b, &out)
}

func (m *Manager) SearchPlaylists(ctx context.Context, q string) ([]PlaylistHit, error) {
	b, err := m.ytm(ctx, "search", q, "playlists")
	if err != nil {
		return nil, err
	}
	var out []PlaylistHit
	return out, json.Unmarshal(b, &out)
}

func (m *Manager) Playlist(ctx context.Context, id string) (*Playlist, error) {
	b, err := m.ytm(ctx, "playlist", id)
	if err != nil {
		return nil, err
	}
	p := &Playlist{}
	return p, json.Unmarshal(b, p)
}

func (m *Manager) Explore(ctx context.Context, country string) ([]Card, error) {
	b, err := m.ytm(ctx, "explore", country)
	if err != nil {
		return nil, err
	}
	var out []Card
	return out, json.Unmarshal(b, &out)
}

// ChannelPlaylists lists the public playlists of a channel; url is its /playlists page.
func (m *Manager) ChannelPlaylists(ctx context.Context, url string) ([]Card, error) {
	b, err := m.ytm(ctx, "channel", url)
	if err != nil {
		return nil, err
	}
	var out []Card
	return out, json.Unmarshal(b, &out)
}

// ---- library lookup / placeholders ----

func placeholderPath(music, id string) string { return filepath.Join(music, ".yt_"+id+".mp3") }

// VideoID extracts the YouTube id from a path of the form "<anything>_<id>.mp3" (ytdl.sh naming) or a placeholder.
func VideoID(path string) string {
	b := strings.TrimSuffix(filepath.Base(path), ".mp3")
	if len(b) < 12 {
		return ""
	}
	id := b[len(b)-11:]
	if idRe.MatchString(id) && (b[len(b)-12] == '_' || strings.HasPrefix(b, ".yt_")) {
		return id
	}
	return ""
}

func IsPlaceholder(path string) bool { return strings.HasPrefix(filepath.Base(path), ".yt_") }

// InLibrary returns the song id of a finished library file for this video, or 0.
func (m *Manager) InLibrary(id string) int64 { return m.st.SongByYTID(id).Real }

// InLibraryMany answers InLibrary for many videos with one query.
func (m *Manager) InLibraryMany(ids []string) map[string]int64 {
	got, _ := m.st.SongsByYTIDs(ids)
	out := make(map[string]int64, len(got))
	for id, y := range got {
		if y.Real != 0 {
			out[id] = y.Real
		}
	}
	return out
}

// Resolve gives every track a song id (existing library song, pending placeholder, or a new placeholder) and starts the
// download of tracks[start]; the following two are fetched when its stream is requested.
func (m *Manager) Resolve(tracks []Track, start int, who Who) ([]int64, error) {
	ids := make([]int64, len(tracks))
	m.mu.Lock()
	for i, t := range tracks {
		if !idRe.MatchString(t.ID) {
			m.mu.Unlock()
			return nil, errors.New("bad video id")
		}
		m.meta[t.ID] = t
		var nx []string
		for j := i + 1; j < len(tracks) && j <= i+2; j++ {
			nx = append(nx, tracks[j].ID)
		}
		m.after[t.ID] = nx
	}
	m.mu.Unlock()
	var pend []scanner.PlaceholderItem
	var pendIdx []int
	vids := make([]string, len(tracks))
	for i, t := range tracks {
		vids[i] = t.ID
	}
	have, err := m.st.SongsByYTIDs(vids)
	if err != nil {
		return nil, err
	}
	for i, t := range tracks {
		if sid := have[t.ID].Any(); sid != 0 { // the downloaded song, else its pending placeholder
			ids[i] = sid
			continue
		}
		pend = append(pend, scanner.PlaceholderItem{Path: placeholderPath(m.music, t.ID), PH: scanner.Placeholder{Title: t.Title, Artist: t.Artist, Duration: t.Duration}})
		pendIdx = append(pendIdx, i)
	}
	if len(pend) > 0 {
		got, err := m.sc.IngestPlaceholders(pend)
		if err != nil {
			return nil, err
		}
		for k, i := range pendIdx {
			ids[i] = got[k]
		}
	}
	if start >= 0 && start < len(tracks) {
		m.Play(tracks[start].ID, ids[start], who.User)
	}
	return ids, nil
}

func (m *Manager) songFor(t Track) (int64, error) {
	if sid := m.st.SongByYTID(t.ID).Any(); sid != 0 {
		return sid, nil
	}
	return m.sc.Ingest(placeholderPath(m.music, t.ID), &scanner.Placeholder{Title: t.Title, Artist: t.Artist, Duration: t.Duration})
}

// ---- yt-dlp ----

func isBotCheck(s string) bool {
	s = strings.ToLower(s)
	return strings.Contains(s, "sign in to confirm") || strings.Contains(s, "not a bot") || strings.Contains(s, "http error 403")
}

// fetchAudio streams the video through the active backend into <tmp>/audio (Serve plays that file while it grows),
// then turns it into the library MP3 ("<title>_<id>.mp3", tags, cover) like yt-dlp did.
func (m *Manager) fetchAudio(j *job) error {
	_ = os.RemoveAll(j.tmp)
	if err := os.MkdirAll(j.tmp, 0o755); err != nil {
		return err
	}
	b := m.Backend("")
	if b == nil {
		return errors.New("no YouTube backend is available")
	}
	f, err := os.Create(filepath.Join(j.tmp, "audio"))
	if err != nil {
		return err
	}
	var once sync.Once
	w := &firstWrite{w: f, first: func() { once.Do(func() { close(j.started) }) }}
	lastPct, lastAt := -10.0, time.Time{}
	info, err := b.Stream(j.ctx, j.id, w, func(p float64) {
		if (p-lastPct >= 1 || p < lastPct) && time.Since(lastAt) > 250*time.Millisecond {
			lastPct, lastAt = p, time.Now()
			m.emit(j, "downloading", p)
		}
	})
	_ = f.Close()
	once.Do(func() { close(j.started) })
	if err != nil {
		return err
	}
	m.mu.Lock()
	j.dlDone = true
	m.mu.Unlock()
	m.emit(j, "converting", 100)
	raw, _ := json.Marshal(info)
	infoPath := filepath.Join(j.tmp, "info.json")
	if err := os.WriteFile(infoPath, raw, 0o644); err != nil {
		return err
	}
	var out, errb bytes.Buffer
	c := m.cmd(context.Background(), python, filepath.Join(m.work, "ytsave.py"), filepath.Join(j.tmp, "audio"), infoPath, m.music, j.id, j.tmp)
	c.Stdout, c.Stderr = &out, &errb
	if err := c.Run(); err != nil {
		return fmt.Errorf("save: %v: %s", err, lastLines(errb.String(), 2))
	}
	j.final = strings.TrimSpace(out.String())
	if archive := filepath.Join(m.music, "archive.txt"); !archiveHas(archive, j.id) {
		appendArchive(archive, j.id)
	}
	return nil
}

// firstWrite calls first once, when the first bytes arrive.
type firstWrite struct {
	w     io.Writer
	first func()
	done  bool
}

func (f *firstWrite) Write(p []byte) (int, error) {
	n, err := f.w.Write(p)
	if n > 0 && !f.done {
		f.done = true
		f.first()
	}
	return n, err
}

func (m *Manager) finish(j *job) error {
	final := j.final
	if final == "" {
		return errors.New("downloaded file not found")
	}
	// same artist/title cleanup ytdl.sh runs, for this one file
	nc := m.cmd(context.Background(), python, filepath.Join(m.work, "ytnorm.py"), final, m.dbp)
	if out, err := nc.CombinedOutput(); err != nil {
		log.Printf("yt: normalize %s: %v %s", j.id, err, lastLines(string(out), 2))
	}
	if j.songID != 0 {
		if other := m.st.SongIDByPath(final); other != 0 && other != j.songID {
			_ = m.st.DeleteSong(other) // a scan that was already running picked the file up under a new id
		}
		if err := m.st.SetSongPath(j.songID, final); err != nil {
			return err
		}
	}
	id, err := m.sc.Ingest(final, nil)
	if err != nil {
		return err
	}
	if j.songID == 0 {
		j.songID = id
	}
	return nil
}

func archiveHas(path, id string) bool {
	b, err := os.ReadFile(path)
	if err != nil {
		return false
	}
	return bytes.Contains(b, []byte("youtube "+id+"\n")) || bytes.HasSuffix(b, []byte("youtube "+id))
}

func appendArchive(path, id string) {
	if f, err := os.OpenFile(path, os.O_APPEND|os.O_WRONLY|os.O_CREATE, 0o664); err == nil {
		fmt.Fprintf(f, "youtube %s\n", id)
		f.Close()
	}
}

// growing returns the audio a job is fetching (complete once the job converts it), if it holds bytes yet.
func growing(dir string) string {
	p := filepath.Join(dir, "audio")
	if fi, err := os.Stat(p); err == nil && fi.Size() > 0 {
		return p
	}
	return ""
}

func lastLines(s string, n ...int) string {
	k := 3
	if len(n) > 0 {
		k = n[0]
	}
	var ls []string
	for _, l := range strings.Split(strings.TrimSpace(s), "\n") {
		if l = strings.TrimSpace(l); l != "" {
			ls = append(ls, l)
		}
	}
	if len(ls) > k {
		ls = ls[len(ls)-k:]
	}
	return strings.Join(ls, " | ")
}

// ---- streaming a pending song ----

// Serve streams the audio of a song whose file does not exist yet (a placeholder) while it downloads.
// It reports false when the path is not a pending YouTube song. Without save the song is only listened to: it is
// streamed and no download is started.
func (m *Manager) Serve(w http.ResponseWriter, r *http.Request, path string, user int64, save bool) bool {
	id := VideoID(path)
	if id == "" || !IsPlaceholder(path) {
		return false
	}
	if m.Backend("") == nil {
		return false
	}
	sid := m.st.SongIDByPath(path)
	// Not downloading yet: it goes to the front of the queue (the running download finishes first).
	if m.jobOf(id) == nil {
		if !save {
			if err := m.StreamTo(w, r, id, ""); err != nil {
				log.Printf("yt: stream %s: %v", id, err)
				http.Error(w, "youtube stream failed", http.StatusBadGateway)
			}
			return true
		}
		m.Play(id, sid, user)
	}
	// A backend that resolves a direct URL plays at once and seeks, while the queue saves the file.
	if src, ok := m.directURL(r.Context(), id); ok {
		if started, _ := proxy(w, r, src); started {
			return true
		}
	}
	var j *job
	for j == nil { // wait for its turn, for the song to be finished meanwhile, or for the listener to leave
		if j = m.jobOf(id); j != nil {
			break
		}
		if p := m.st.SongPathByID(sid); p == "" || !IsPlaceholder(p) {
			return m.serveDone(w, r, sid)
		}
		select {
		case <-r.Context().Done():
			return true
		case <-time.After(200 * time.Millisecond):
		}
	}
	select {
	case <-j.started:
	case <-j.finished:
	case <-r.Context().Done():
		return true
	}
	f := growing(j.tmp)
	if f == "" {
		return m.serveDone(w, r, sid)
	}
	fh, err := os.Open(f)
	if err != nil {
		http.Error(w, "not ready", http.StatusServiceUnavailable)
		return true
	}
	defer fh.Close()
	w.Header().Set("Content-Type", sniffAudio(fh))
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	fl, _ := w.(http.Flusher)
	buf := make([]byte, 64<<10)
	for {
		n, err := fh.Read(buf)
		if n > 0 {
			if _, werr := w.Write(buf[:n]); werr != nil {
				return true
			}
			if fl != nil {
				fl.Flush()
			}
		}
		if err == io.EOF || n == 0 {
			m.mu.Lock()
			done := j.dlDone
			m.mu.Unlock()
			select {
			case <-j.finished:
				return true
			default:
			}
			if done {
				// one more drain pass then stop: the source file is complete
				if n2, _ := fh.Read(buf); n2 > 0 {
					_, _ = w.Write(buf[:n2])
					continue
				}
				return true
			}
			select {
			case <-r.Context().Done():
				return true
			case <-time.After(80 * time.Millisecond):
			}
			continue
		}
		if err != nil {
			return true
		}
	}
}

// serveDone streams a song whose download already ended (or reports the failure).
func (m *Manager) serveDone(w http.ResponseWriter, r *http.Request, sid int64) bool {
	if p := m.st.SongPathByID(sid); p != "" && !IsPlaceholder(p) {
		if fh, err := os.Open(p); err == nil {
			defer fh.Close()
			fi, _ := fh.Stat()
			w.Header().Set("Content-Type", "audio/mpeg")
			http.ServeContent(w, r, filepath.Base(p), fi.ModTime(), fh)
			return true
		}
	}
	http.Error(w, "youtube download failed", http.StatusBadGateway)
	return true
}

// MusicDir is where downloads (and playlist .m3u files) are written.
func (m *Manager) MusicDir() string { return m.music }

// sniffAudio names the container of a partial download from its first bytes.
func sniffAudio(f *os.File) string {
	var b [12]byte
	n, _ := f.ReadAt(b[:], 0)
	return sniffBytes(b[:n])
}

// CoverURL returns the YouTube thumbnail of a pending (placeholder) song, known from the search result.
func (m *Manager) CoverURL(path string) string {
	if !IsPlaceholder(path) {
		return ""
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.meta[VideoID(path)].Cover
}
