package api

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"

	"beesonic/internal/hub"
	"beesonic/internal/store"
	"beesonic/internal/yt"
)

type ytTrack = yt.Track

type ytProg struct {
	Name        string `json:"name"`
	State       string `json:"state"` // running | done | error
	Error       string `json:"error,omitempty"`
	TotalTracks int    `json:"total"`
	DoneTracks  int    `json:"done"`
	// SongsOnly: the songs are downloaded, the playlist is not added to the library.
	SongsOnly bool `json:"songs,omitempty"`
}

type ytState struct {
	mu    sync.Mutex
	pl    map[string]*cachedPL
	cards sync.Mutex
}

type cachedPL struct {
	p  *yt.Playlist
	at time.Time
}

func (s *Server) ytPlaylist(ctx context.Context, id string) (*yt.Playlist, error) {
	s.ys.mu.Lock()
	if c := s.ys.pl[id]; c != nil && time.Since(c.at) < 20*time.Minute {
		s.ys.mu.Unlock()
		return c.p, nil
	}
	s.ys.mu.Unlock()
	// a Home card may already hold its tracks
	if card, err := s.St.YTCard(id); err == nil && card.Tracks != "" && time.Since(time.Unix(card.Fetched, 0)) < 12*time.Hour {
		p := &yt.Playlist{ID: card.YTID, Title: card.Title, Cover: card.Cover}
		if json.Unmarshal([]byte(card.Tracks), &p.Tracks) == nil && len(p.Tracks) > 0 {
			return p, nil
		}
	}
	yid := id
	if card, err := s.St.YTCard(id); err == nil {
		yid = card.YTID
	}
	p, err := s.YT.Playlist(ctx, yid)
	if err != nil {
		return nil, err
	}
	s.ys.mu.Lock()
	s.ys.pl[id] = &cachedPL{p, time.Now()}
	s.ys.mu.Unlock()
	return p, nil
}

type YTTrack struct {
	yt.Track
	InLibrary bool    `json:"inLibrary"`
	State     string  `json:"state,omitempty"` // queued | downloading | converting while being fetched
	Pct       float64 `json:"pct,omitempty"`
}

func (s *Server) ytTracks(ts []yt.Track) []YTTrack {
	out := make([]YTTrack, len(ts))
	vids := make([]string, len(ts))
	for i, t := range ts {
		vids[i] = t.ID
	}
	have := s.YT.InLibraryMany(vids)
	for i, t := range ts {
		out[i] = YTTrack{Track: t, InLibrary: have[t.ID] != 0}
		if p, ok := s.YT.ProgressOf(t.ID); ok {
			out[i].State, out[i].Pct = p.State, p.Pct
		}
	}
	return out
}

// prefs are the account's YouTube settings.
func (s *Server) prefs(uid int64) hub.Prefs {
	if s.Hub == nil {
		return hub.Prefs{}
	}
	return s.Hub.Prefs(uid)
}

// YTAllowed reports whether this account has YouTube: the server can do it and the account has not turned it off.
func (s *Server) YTAllowed(uid int64) bool { return s.YT != nil && !s.prefs(uid).NoYoutube }

func ytOff() error { return &apiErr{50, "YouTube is turned off for this account"} }

// ytUses are the calls that bring something from YouTube; an account with YouTube off may not make them.
var ytUses = map[string]bool{"ytSearch": true, "ytPlaylist": true, "ytPlay": true, "ytQueue": true, "ytAddPlaylist": true,
	"ytDownload": true, "ytStream": true, "ytRefreshSection": true}

func (s *Server) ytAPI() {
	need := func() error {
		if s.YT == nil {
			return &apiErr{0, "YouTube support is not available on this server"}
		}
		return nil
	}
	s.reg("ytSearch", func(c *Ctx, r *Response) error {
		if err := need(); err != nil {
			return err
		}
		q, err := c.Need("q")
		if err != nil {
			return err
		}
		if c.S1("type") == "playlists" {
			ps, err := s.YT.SearchPlaylists(c.R.Context(), q)
			if err != nil {
				return err
			}
			r.Ext = map[string]any{"playlists": ps}
			return nil
		}
		ts, err := s.YT.SearchSongs(c.R.Context(), q)
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"songs": s.ytTracks(ts)}
		return nil
	})
	s.reg("ytPlaylist", func(c *Ctx, r *Response) error {
		if err := need(); err != nil {
			return err
		}
		id, err := c.Need("id")
		if err != nil {
			return err
		}
		p, err := s.ytPlaylist(c.R.Context(), id)
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"id": id, "title": p.Title, "author": p.Author, "cover": p.Cover, "tracks": s.ytTracks(p.Tracks),
			"added": s.ytAdded(p, id), "adding": s.YTProgress(id)}
		return nil
	})
	// ytPlay turns YouTube tracks into (pending) library song ids; the client then sends the normal set_queue.
	// ytQueue does the same without downloading anything, for a client that streams from YouTube itself.
	resolve := func(c *Ctx, r *Response, fetch bool) error {
		var one *YTOne
		if c.S1("playlist") == "" {
			id, err := c.Need("id")
			if err != nil {
				return err
			}
			one = &YTOne{ID: id, Title: c.S1("title"), Artist: c.S1("artist"), Cover: c.S1("cover"), Duration: c.Int("duration", 0)}
		}
		ids, idx, name, err := s.ytQueue(c.R.Context(), c.User.ID, c.S1("playlist"), c.Int("index", 0), one, fetch)
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"ids": ids, "index": idx, "name": name}
		return nil
	}
	s.reg("ytPlay", func(c *Ctx, r *Response) error { return resolve(c, r, true) })
	s.reg("ytQueue", func(c *Ctx, r *Response) error { return resolve(c, r, false) })
	s.reg("radioSearch", func(c *Ctx, r *Response) error {
		q, err := c.Need("q")
		if err != nil {
			return err
		}
		hs, err := s.RadioSearch(c.R.Context(), q)
		if err != nil {
			return err
		}
		if hs == nil {
			hs = []RadioHit{}
		}
		r.Ext = map[string]any{"stations": hs}
		return nil
	})
	s.reg("radioPlay", func(c *Ctx, r *Response) error {
		id, err := c.Need("id")
		if err != nil {
			return err
		}
		ids, idx, name, err := s.RadioPlayQueue(id)
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"ids": ids, "index": idx, "name": name}
		return nil
	})
	s.reg("getRadioCountry", func(c *Ctx, r *Response) error {
		r.Ext = map[string]any{"country": s.RadioCountry()}
		return nil
	})
	s.reg("setRadioCountry", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		return s.SetRadioCountry(c.S1("country"))
	})
	s.reg("getHome", func(c *Ctx, r *Response) error {
		s.InitRadioCountry(c.R)
		sections := s.HomeSections(c.User.ID)
		// A TV nobody has picked yet has YouTube and radio; the library is for accounts.
		if c.User.Name == store.GuestName {
			sections = slices.DeleteFunc(sections, func(h HomeSection) bool { return h.Kind != "yt" && h.Kind != "radio" })
			if !slices.ContainsFunc(sections, func(h HomeSection) bool { return h.Kind == "radio" }) {
				// No station saved on this server yet: the popular ones, so that radio is there.
				sec := HomeSection{Key: "radio", Title: "Internet Radios", Kind: "radio"}
				for _, h := range s.RadioPopular(c.R.Context()) {
					sec.Items = append(sec.Items, HomeItem{Kind: "radio", ID: h.ID, Title: h.Name, Subtitle: h.Subtitle, Cover: h.Cover})
				}
				if len(sec.Items) > 0 {
					sections = append([]HomeSection{sec}, sections...)
				}
			}
		}
		r.Ext = map[string]any{"sections": sections}
		return nil
	})
	s.reg("ytAddPlaylist", func(c *Ctx, r *Response) error {
		if err := need(); err != nil {
			return err
		}
		if err := c.admin(); err != nil {
			return err
		}
		pid, err := c.Need("id")
		if err != nil {
			return err
		}
		pr, err := s.YTAddStart(c.R.Context(), c.User.ID, pid)
		if err != nil {
			return err
		}
		r.Ext = pr
		return nil
	})
	// ytDownload fetches one song into the library ("download" / "download and play next" on a search result) and
	// returns its song id, which can be queued right away.
	s.reg("ytDownload", func(c *Ctx, r *Response) error {
		if err := need(); err != nil {
			return err
		}
		id, err := c.Need("id")
		if err != nil {
			return err
		}
		t := yt.Track{ID: id, Title: c.S1("title"), Artist: c.S1("artist"), Cover: c.S1("cover"), Duration: c.Int("duration", 0)}
		sid, inLib, err := s.YT.Download(t, yt.Who{User: c.User.ID, Source: "search"})
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"song": sid, "inLibrary": inLib}
		return nil
	})
	// ytDownloads pages the download log: type=active (running, with live progress) or done (finished or failed).
	s.reg("ytDownloads", func(c *Ctx, r *Response) error {
		ds, total, err := s.YTDownloads(c.S1("type") == "active", c.Int("offset", 0), c.Int("size", 50))
		if err != nil {
			return err
		}
		par := 1
		if s.YT != nil {
			par = s.YT.Parallel()
		}
		r.Ext = map[string]any{"downloads": ds, "total": total, "parallel": par, "admin": c.User.Admin,
			"backend": s.YTBackend(), "backends": s.YTBackends()}
		return nil
	})
	// ytStream sends the audio of a YouTube video (id=<id or link>) through a backend (backend=<name>, default the
	// active one), as YouTube serves it; seekable when the backend gives a direct URL. Nothing is saved.
	s.reg("ytStream", func(c *Ctx, r *Response) error {
		if err := need(); err != nil {
			return err
		}
		id := yt.ParseID(c.S1("id"))
		if id == "" {
			id = yt.ParseID(c.S1("url"))
		}
		if id == "" {
			return &apiErr{10, "pass a YouTube video id or link as id"}
		}
		if err := s.YT.StreamTo(c.W, c.R, id, c.S1("backend")); err != nil {
			return &apiErr{0, err.Error()}
		}
		return errHandled
	})
	// ytDownloadTracks lists the songs of one queue item (to expand a playlist batch).
	s.reg("ytDownloadTracks", func(c *Ctx, r *Response) error {
		id := int64(c.Int("id", 0))
		ts, err := s.St.DLTracks(id)
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"tracks": ts}
		return nil
	})
	// ytDownloadCtl: action=pause|resume|cancel with id=<item> or all=1; action=parallel with n=1..4. Admins only.
	s.reg("ytDownloadCtl", func(c *Ctx, r *Response) error {
		if err := need(); err != nil {
			return err
		}
		if err := c.admin(); err != nil {
			return err
		}
		return s.YTControl(c.S1("action"), int64(c.Int("id", 0)), c.S1("all") == "1", c.Int("n", 1), c.S1("name"))
	})
	s.reg("ytStatus", func(c *Ctx, r *Response) error {
		out := map[string]*ytProg{}
		items, _, _ := s.St.DLList(true, 0, 200)
		for _, it := range items {
			if it.Kind == "batch" {
				out[it.YTID] = progOf(it)
			}
		}
		r.Ext = out
		return nil
	})
	s.reg("ytRefreshSection", func(c *Ctx, r *Response) error {
		if err := need(); err != nil {
			return err
		}
		key, err := c.Need("section")
		if err != nil {
			return err
		}
		return s.RefreshSection(c.R.Context(), c.User.ID, key)
	})
}

var badName = regexp.MustCompile(`[\\/:*?"<>|\x00-\x1f]`)

// ytKey is the YouTube playlist id of a page (a Home card id resolves to the playlist behind it).
func ytKey(p *yt.Playlist, pageID string) string {
	if p.ID != "" {
		return p.ID
	}
	return pageID
}

// ytAdded: beesonic added this exact YouTube playlist and its playlist is in the library database.
func (s *Server) ytAdded(p *yt.Playlist, pageID string) bool {
	return s.St.YTPlaylistInLibrary(ytKey(p, pageID))
}

// ytM3U picks the .m3u for a YouTube playlist: the one written for it before, else "<title>.m3u", else
// "<title> (2).m3u", ... so a playlist file that belongs to something else (e.g. made by ytdl.sh) is never overwritten.
func (s *Server) ytM3U(key, title string) string {
	if p := s.St.YTPlaylistM3U(key); p != "" {
		return p
	}
	music := s.YT.MusicDir()
	base := badName.ReplaceAllString(title, "_")
	for n := 1; ; n++ {
		name := base
		if n > 1 {
			name = fmt.Sprintf("%s (%d)", base, n)
		}
		p := filepath.Join(music, name+".m3u")
		if s.St.M3UClaimed(p, key) {
			continue
		}
		fi, err := os.Stat(p)
		if os.IsNotExist(err) {
			return p
		}
		// a file beesonic itself wrote before this link was recorded (owned by beesonic's own user) is reused;
		// one written by anyone else (ytdl.sh, by hand) is left alone
		if err == nil && fileOwner(fi) == os.Getuid() {
			return p
		}
	}
}

// UseYT wires the YouTube manager: a finished playlist batch writes its .m3u + 2x2 cover, and every queue change is
// pushed to all devices ("dl"; batches also as "ytadd" for the playlist page).
func (s *Server) UseYT(m *yt.Manager) {
	s.YT = m
	m.OnBatchDone = s.ytBatchDone
	m.OnItem = func(it store.DLItem) {
		if s.Emit == nil {
			return
		}
		s.Emit(map[string]any{"t": "dl", "id": it.ID, "state": it.State, "done": it.Done, "failed": it.Failed, "total": it.Total})
		if it.Kind == "batch" {
			pr := progOf(it)
			s.Emit(map[string]any{"t": "ytadd", "id": it.YTID, "state": pr.State, "done": pr.DoneTracks, "total": pr.TotalTracks, "err": pr.Error, "songs": pr.SongsOnly})
		}
	}
}

// ytBatchDone writes the playlist of a finished batch (like ytdl.sh on the playlist url): .m3u + 2x2 cover.
func (s *Server) ytBatchDone(it store.DLItem, files []string) error {
	key := it.YTID
	if card, err := s.St.YTCard(it.YTID); err == nil {
		key = card.YTID // a Home card id: the playlist behind it
	}
	m3u := s.ytM3U(key, it.Title)
	if err := os.WriteFile(m3u, []byte(strings.Join(files, "\n")+"\n"), 0o664); err != nil {
		return err
	}
	if err := s.St.SetYTPlaylist(key, m3u); err != nil {
		log.Printf("yt: record playlist %s: %v", key, err)
	}
	s.ytCollage(s.YT.MusicDir(), strings.TrimSuffix(filepath.Base(m3u), ".m3u")+".jpg", files)
	go s.Scan.Start(context.Background(), false)
	return nil
}

// progOf is a batch as the playlist page's "Adding to library" state.
func progOf(it store.DLItem) *ytProg {
	pr := &ytProg{Name: it.Title, State: "running", TotalTracks: it.Total, DoneTracks: it.Done + it.Failed, SongsOnly: it.Source == yt.SourceSongs}
	switch it.State {
	case "done":
		pr.State = "done"
	case "error", "canceled":
		pr.State, pr.Error = "error", it.Error
		if it.State == "canceled" {
			pr.Error = "cancelled"
		}
	case "paused":
		pr.State = "paused"
	}
	return pr
}

// ytCollage reproduces ytdl.sh's playlist cover: the first four embedded covers as a 2x2 grid.
func (s *Server) ytCollage(music, out string, files []string) {
	ff, err := exec.LookPath("ffmpeg")
	if err != nil {
		return
	}
	tmp, _ := os.MkdirTemp("", "ytcov")
	defer os.RemoveAll(tmp)
	n := 0
	for _, f := range files {
		if n >= 4 {
			break
		}
		dst := filepath.Join(tmp, fmt.Sprintf("cover_%d.jpg", n))
		if exec.Command(ff, "-nostdin", "-y", "-i", filepath.Join(music, f), "-an", "-vcodec", "copy", dst).Run() == nil {
			if fi, err := os.Stat(dst); err == nil && fi.Size() > 0 {
				n++
			}
		}
	}
	if n == 0 {
		return
	}
	for i := n; i < 4; i++ {
		b, _ := os.ReadFile(filepath.Join(tmp, fmt.Sprintf("cover_%d.jpg", n-1)))
		_ = os.WriteFile(filepath.Join(tmp, fmt.Sprintf("cover_%d.jpg", i)), b, 0o644)
	}
	flt := "[0:v]scale=300:300:force_original_aspect_ratio=increase,crop=300:300[a];[1:v]scale=300:300:force_original_aspect_ratio=increase,crop=300:300[b];" +
		"[2:v]scale=300:300:force_original_aspect_ratio=increase,crop=300:300[c];[3:v]scale=300:300:force_original_aspect_ratio=increase,crop=300:300[d];" +
		"[a][b]hstack=inputs=2[top];[c][d]hstack=inputs=2[bottom];[top][bottom]vstack=inputs=2[out]"
	args := []string{"-nostdin", "-y"}
	for i := 0; i < 4; i++ {
		args = append(args, "-i", filepath.Join(tmp, fmt.Sprintf("cover_%d.jpg", i)))
	}
	args = append(args, "-filter_complex", flt, "-map", "[out]", filepath.Join(music, out))
	if err := exec.Command(ff, args...).Run(); err != nil {
		log.Printf("yt: collage: %v", err)
	}
}

// ---- Home cards cache ----

const cardTTL = 12 * time.Hour

// exploreSections are the Home sections that YouTube Music's explore page fills.
var exploreSections = []string{"singles", "releases", "charts", "featured", "moods"}

// exploreCards reads the chart and mood cards from YouTube, by section.
func (s *Server) exploreCards(ctx context.Context) (map[string][]*store.YTCard, error) {
	cs, err := s.YT.Explore(ctx, "ZZ")
	if err != nil {
		return nil, err
	}
	by := map[string][]*store.YTCard{}
	seen := map[string]bool{}
	for _, c := range cs {
		id := c.Section + ":" + c.ID
		if seen[id] {
			continue
		}
		seen[id] = true
		by[c.Section] = append(by[c.Section], &store.YTCard{ID: id, Section: c.Section, Title: c.Title, Subtitle: c.Subtitle, YTID: c.ID, Cover: c.Cover})
	}
	return by, nil
}

// RefreshCards re-fetches the chart + mood card lists (titles/covers); tracks are filled lazily per card.
func (s *Server) RefreshCards(ctx context.Context) error {
	if s.YT == nil {
		return nil
	}
	s.ys.cards.Lock()
	defer s.ys.cards.Unlock()
	by, err := s.exploreCards(ctx)
	if err != nil {
		return err
	}
	for sec, l := range by {
		if err := s.St.ReplaceYTSection(sec, l); err != nil {
			return err
		}
	}
	return nil
}

// RefreshSection re-fetches one YouTube section of a user's Home (the refresh button beside its title): which cards it
// has, and the songs in them.
func (s *Server) RefreshSection(ctx context.Context, uid int64, key string) error {
	if s.YT == nil {
		return &apiErr{0, "YouTube support is not available on this server"}
	}
	if s.prefs(uid).NoYoutube {
		return ytOff()
	}
	own := key == channelSection(uid)
	if !own && !slices.Contains(exploreSections, key) {
		return notFound("Section")
	}
	s.ys.cards.Lock()
	defer s.ys.cards.Unlock()
	var cards []*store.YTCard
	if own {
		u, ok := channelURL(s.YTChannel(uid))
		if !ok {
			return notFound("Section")
		}
		l, err := s.fetchChannel(ctx, uid, u)
		if err != nil {
			return err
		}
		cards = l
	} else {
		by, err := s.exploreCards(ctx)
		if err != nil {
			return err
		}
		cards = by[key]
	}
	// An empty answer is more likely a hiccup than a section that is gone: what is shown stays.
	if len(cards) == 0 {
		return &apiErr{0, "YouTube sent nothing for this section"}
	}
	if err := s.St.ReplaceYTSection(key, cards); err != nil {
		return err
	}
	s.ys.mu.Lock()
	for _, c := range cards {
		delete(s.ys.pl, c.ID)
	}
	s.ys.mu.Unlock()
	return s.St.ClearYTSectionTracks(key)
}

// RunCards keeps the Home cards fresh: fill when empty, refresh after the TTL.
func (s *Server) RunCards(ctx context.Context) {
	if s.YT == nil {
		return
	}
	for {
		stale := false
		for _, sec := range exploreSections {
			if n, oldest := s.St.YTCardsAge(sec); n == 0 || time.Since(time.Unix(oldest, 0)) > cardTTL {
				stale = true
			}
		}
		if stale {
			if err := s.RefreshCards(ctx); err != nil {
				log.Printf("yt: cards: %v", err)
				select {
				case <-ctx.Done():
					return
				case <-time.After(10 * time.Minute):
				}
				continue
			}
		}
		s.refreshChannels(ctx)
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Hour):
		}
	}
}

// YTDownloadAll queues every song of a YouTube playlist without adding the playlist to the library.
func (s *Server) YTDownloadAll(ctx context.Context, user int64, pid string) (*ytProg, error) {
	return s.ytBatch(ctx, user, pid, yt.SourceSongs)
}

// YTAddStart queues a whole YouTube playlist for the library (or reports the batch already queued).
func (s *Server) YTAddStart(ctx context.Context, user int64, pid string) (*ytProg, error) {
	return s.ytBatch(ctx, user, pid, "playlist")
}

func (s *Server) ytBatch(ctx context.Context, user int64, pid, source string) (*ytProg, error) {
	if s.YT == nil {
		return nil, &apiErr{0, "YouTube support is not available on this server"}
	}
	if s.prefs(user).NoYoutube {
		return nil, ytOff()
	}
	p, err := s.ytPlaylist(ctx, pid)
	if err != nil {
		return nil, err
	}
	it, err := s.YT.AddBatch(pid, p, yt.Who{User: user, Source: source})
	if err != nil {
		return nil, err
	}
	return progOf(it), nil
}

// YTDownloads pages the queue: active = unfinished items in queue order (with their songs and live progress),
// otherwise finished items, newest first.
func (s *Server) YTDownloads(active bool, offset, size int) ([]store.DLItem, int, error) {
	size = min(max(size, 1), 200)
	ds, total, err := s.St.DLList(active, max(offset, 0), size)
	if err != nil || !active {
		return ds, total, err
	}
	for i := range ds {
		d := &ds[i]
		if d.Kind == "batch" {
			d.Tracks, _ = s.St.DLTracks(d.ID)
		}
		if s.YT != nil {
			if p, ok := s.YT.ItemLive(d.ID); ok {
				d.Pct, d.Stage = p.Pct, p.State
				for k := range d.Tracks {
					if d.Tracks[k].YTID == p.ID {
						d.Current = d.Tracks[k].Title
						d.Tracks[k].Pct = p.Pct
					}
				}
			}
		}
	}
	return ds, total, nil
}

// YTControl pauses / resumes / cancels one queue item or all of them, or sets how many songs download at once.
func (s *Server) YTControl(action string, id int64, all bool, n int, name string) error {
	if s.YT == nil {
		return &apiErr{0, "YouTube support is not available on this server"}
	}
	switch {
	case action == "parallel":
		s.YT.SetParallel(n)
	case action == "backend":
		return s.YT.SetBackend(name)
	case action == "pause" && all:
		s.YT.PauseAll()
	case action == "resume" && all:
		s.YT.ResumeAll()
	case action == "cancel" && all:
		s.YT.CancelAll()
	case action == "pause" && id != 0:
		s.YT.Pause(id)
	case action == "resume" && id != 0:
		s.YT.Resume(id)
	case action == "cancel" && id != 0:
		s.YT.Cancel(id)
	default:
		return &apiErr{10, "unknown action"}
	}
	return nil
}

// YTProgress is the queued batch of a playlist page as "Adding to library" progress (nil if none is queued).
func (s *Server) YTProgress(pid string) *ytProg {
	if id := s.St.DLOpen("batch", pid); id != 0 {
		if it, err := s.St.DLItem(id); err == nil {
			return progOf(it)
		}
	}
	return nil
}

// YTSearch returns only songs and playlists; nothing is stored.
func (s *Server) YTSearch(ctx context.Context, q string) (songs []YTTrack, pls []yt.PlaylistHit, err error) {
	if s.YT == nil {
		return nil, nil, &apiErr{0, "YouTube support is not available on this server"}
	}
	var (
		wg sync.WaitGroup
		e1 error
		tr []yt.Track
	)
	wg.Add(1)
	go func() { defer wg.Done(); tr, e1 = s.YT.SearchSongs(ctx, q) }()
	pls, err = s.YT.SearchPlaylists(ctx, q)
	wg.Wait()
	if e1 != nil && err != nil {
		return nil, nil, e1
	}
	return s.ytTracks(tr), pls, nil
}

// YTPage returns a YouTube playlist (or Home card) for its page.
func (s *Server) YTPage(ctx context.Context, id string) (*yt.Playlist, []YTTrack, bool, error) {
	if s.YT == nil {
		return nil, nil, false, &apiErr{0, "YouTube support is not available on this server"}
	}
	p, err := s.ytPlaylist(ctx, id)
	if err != nil {
		return nil, nil, false, err
	}
	return p, s.ytTracks(p.Tracks), s.ytAdded(p, id), nil
}

// YTEnabled reports whether YouTube features are available.
func (s *Server) YTEnabled() bool { return s.YT != nil }

// YTBackend is the active download backend; YTBackends lists the available ones.
func (s *Server) YTBackend() string {
	if s.YT == nil {
		return ""
	}
	return s.YT.ActiveBackend()
}

func (s *Server) YTBackends() []string {
	out := []string{}
	if s.YT != nil {
		for _, b := range s.YT.Backends() {
			out = append(out, b.Name())
		}
	}
	return out
}

// YTParallel is how many songs download at once.
func (s *Server) YTParallel() int {
	if s.YT == nil {
		return 1
	}
	return s.YT.Parallel()
}
