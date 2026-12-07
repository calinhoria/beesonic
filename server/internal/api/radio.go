package api

import (
	"context"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"beesonic/internal/scanner"
	"beesonic/internal/store"
)

// RadioHit is one internet radio station: a saved one ("saved-<id>") or one from the TuneIn Romania directory ("ti-<guide>").
type RadioHit struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	Subtitle string `json:"subtitle"`
	Cover    string `json:"cover"`
	Homepage string `json:"homepage,omitempty"`
	Saved    bool   `json:"saved,omitempty"`
	url      string
}

// markSaved flags directory stations already saved (matched by name), so lists can show them as added.
func (s *Server) markSaved(hs []RadioHit) []RadioHit {
	saved, err := s.St.Radios()
	if err != nil || len(saved) == 0 {
		return hs
	}
	names := map[string]bool{}
	for _, r := range saved {
		names[fold(r.Name)] = true
	}
	for i := range hs {
		if names[fold(hs[i].Name)] {
			hs[i].Saved = true
		}
	}
	return hs
}

type radioState struct {
	mu   sync.Mutex
	hits map[string]RadioHit // station id -> hit, from recent listings (the client only ever sends ids, never urls)
	live map[string]string   // placeholder file name -> stream url
}

var radioHTTP = &http.Client{Timeout: 12 * time.Second}

// TuneIn's public directory has proper station logos and a "most popular" list per country; only Romania is used.
const tuneRO = "r101287"

var tune = struct {
	sync.Mutex
	popular, all     []RadioHit
	popularAt, allAt time.Time
}{}

func savedHit(r store.Radio) RadioHit {
	return RadioHit{ID: fmt.Sprintf("saved-%d", r.ID), Name: r.Name, Subtitle: "Saved station", Cover: r.Cover, Homepage: r.HomePage, Saved: true, url: r.URL}
}

// tuneLogo upgrades TuneIn's small square logo (145 px) to the large one.
func tuneLogo(u string) string {
	u = strings.Replace(u, "/logoq.", "/logog.", 1)
	return strings.Replace(u, "http://", "https://", 1)
}

var genreRe = regexp.MustCompile(`^(.*?)\s*\(([^()]*)\)\s*$`)

var freqRe = regexp.MustCompile(`\s+(\d{2,4})(?:[.,](\d{1,2}))?\s*(?:FM|MHz|AM|kHz)?$`)

// cleanRadioName drops a trailing broadcast frequency: "Europa FM 106.7" -> "Europa FM", "Kiss FM Romania 96" -> "Kiss FM Romania".
func cleanRadioName(n string) string {
	n = strings.TrimSpace(n)
	m := freqRe.FindStringSubmatchIndex(n)
	if m == nil {
		return n
	}
	v, _ := strconv.ParseFloat(n[m[2]:m[3]], 64)
	if (v >= 87 && v <= 108) || (m[4] < 0 && v >= 150 && v <= 1700) { // FM MHz, or AM/LW kHz
		if c := strings.TrimSpace(n[:m[0]]); c != "" {
			return c
		}
	}
	return n
}

// tuneBrowse returns the stations of one TuneIn listing (and the links it contains, for paging by letter).
func tuneBrowse(ctx context.Context, u string) (hits []RadioHit, links []string, err error) {
	req, _ := http.NewRequestWithContext(ctx, "GET", u+"&render=json&formats=mp3,aac", nil)
	req.Header.Set("User-Agent", "beesonic/1.0")
	resp, err := radioHTTP.Do(req)
	if err != nil {
		return nil, nil, err
	}
	defer resp.Body.Close()
	type outline struct {
		Type     string    `json:"type"`
		Item     string    `json:"item"`
		Text     string    `json:"text"`
		URL      string    `json:"URL"`
		Guide    string    `json:"guide_id"`
		Image    string    `json:"image"`
		Bitrate  string    `json:"bitrate"`
		Formats  string    `json:"formats"`
		Children []outline `json:"children"`
	}
	var doc struct {
		Body []outline `json:"body"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 8<<20)).Decode(&doc); err != nil {
		return nil, nil, err
	}
	var walk func([]outline)
	walk = func(xs []outline) {
		for _, x := range xs {
			switch {
			case x.Item == "station" && x.Guide != "":
				name, genre := strings.TrimSpace(x.Text), ""
				if m := genreRe.FindStringSubmatch(name); m != nil {
					name, genre = m[1], m[2]
				}
				sub := strings.Join(nonEmpty(genre, strings.ToUpper(x.Formats), func() string {
					if x.Bitrate != "" {
						return x.Bitrate + " kbps"
					}
					return ""
				}()), " · ")
				hits = append(hits, RadioHit{ID: "ti-" + x.Guide, Name: cleanRadioName(name), Subtitle: sub, Cover: tuneLogo(x.Image)})
			case x.Type == "link" && x.URL != "":
				links = append(links, x.URL)
			}
			walk(x.Children)
		}
	}
	walk(doc.Body)
	return hits, links, nil
}

// RadioPopular is TuneIn's most popular list for Romania (Kiss FM, Magic FM, Europa FM, Pro FM, ...), cached 12 h.
func (s *Server) RadioPopular(ctx context.Context) []RadioHit {
	tune.Lock()
	defer tune.Unlock()
	if time.Since(tune.popularAt) > 12*time.Hour || len(tune.popular) == 0 {
		if hs, _, err := tuneBrowse(ctx, "https://opml.radiotime.com/Browse.ashx?id="+tuneRO+"&filter=s:popular"); err == nil && len(hs) > 0 {
			tune.popular, tune.popularAt = hs, time.Now()
		}
	}
	out := append([]RadioHit(nil), tune.popular...)
	s.rememberRadios(out)
	return s.markSaved(out)
}

// tuneAll is every Romanian station in TuneIn (fetched letter by letter, cached 24 h), searched locally.
func tuneAll(ctx context.Context) []RadioHit {
	tune.Lock()
	defer tune.Unlock()
	if time.Since(tune.allAt) < 24*time.Hour && len(tune.all) > 0 {
		return tune.all
	}
	_, letters, err := tuneBrowse(ctx, "https://opml.radiotime.com/Browse.ashx?id="+tuneRO+"&pivot=name&filter=country")
	if err != nil || len(letters) == 0 {
		return tune.all
	}
	var mu sync.Mutex
	var wg sync.WaitGroup
	seen := map[string]bool{}
	var all []RadioHit
	sem := make(chan struct{}, 5)
	for _, l := range letters {
		wg.Add(1)
		go func(l string) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			// Each letter comes in pages of 25 with a "More Stations" (offset=) link.
			var hs []RadioHit
			for page, u := 0, l; u != "" && page < 40; page++ {
				h, links, err := tuneBrowse(ctx, u)
				if err != nil {
					break
				}
				hs = append(hs, h...)
				u = ""
				for _, ln := range links {
					if strings.Contains(ln, "offset=") {
						u = ln
					}
				}
			}
			mu.Lock()
			for _, h := range hs {
				if !seen[h.ID] {
					seen[h.ID] = true
					all = append(all, h)
				}
			}
			mu.Unlock()
		}(l)
	}
	wg.Wait()
	if len(all) > 0 {
		tune.all, tune.allAt = all, time.Now()
	}
	return tune.all
}

var foldRepl = strings.NewReplacer("ă", "a", "â", "a", "î", "i", "ș", "s", "ş", "s", "ț", "t", "ţ", "t")

func fold(s string) string { return foldRepl.Replace(strings.ToLower(s)) }

// radioMatch: "pro fm" also finds "PROFM 102.8" (spaces ignored).
func radioMatch(name, fq string) bool {
	fn := fold(name)
	return strings.Contains(fn, fq) || strings.Contains(strings.ReplaceAll(fn, " ", ""), strings.ReplaceAll(fq, " ", ""))
}

// RadioSearch lists saved stations matching q first, then Romanian stations from TuneIn (popular ones first).
func (s *Server) RadioSearch(ctx context.Context, q string) ([]RadioHit, error) {
	fq := fold(strings.TrimSpace(q))
	var out []RadioHit
	if saved, err := s.St.Radios(); err == nil {
		for _, r := range saved {
			if radioMatch(r.Name, fq) {
				out = append(out, savedHit(r))
			}
		}
	}
	seen := map[string]bool{}
	ctx2, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	savedName := map[string]bool{}
	for _, h := range out {
		savedName[fold(h.Name)] = true
	}
	known := map[string]bool{}
	for _, h := range append(s.RadioPopular(ctx2), tuneAll(ctx2)...) {
		known[h.ID] = true
		if !seen[h.ID] && !savedName[fold(h.Name)] && radioMatch(h.Name, fq) && len(out) < 60 {
			seen[h.ID] = true
			out = append(out, h)
		}
	}
	// Some big stations (Radio ZU) are missing from TuneIn's Romania listing: also ask TuneIn's search, keeping Romanian stations only.
	for _, h := range tuneSearchRO(ctx2, q, known) {
		if !seen[h.ID] && !savedName[fold(h.Name)] && len(out) < 60 {
			seen[h.ID] = true
			out = append(out, h)
		}
	}
	s.rememberRadios(out)
	return out, nil
}

// RadioHome returns only the saved stations (none saved: the Home section is hidden).
func (s *Server) RadioHome(ctx context.Context) []RadioHit {
	var out []RadioHit
	if saved, err := s.St.Radios(); err == nil {
		for _, r := range saved {
			out = append(out, savedHit(r))
		}
	}
	s.rememberRadios(out)
	return out
}

func nonEmpty(v ...string) []string {
	var o []string
	for _, x := range v {
		if x != "" {
			o = append(o, x)
		}
	}
	return o
}

func (s *Server) rememberRadios(hs []RadioHit) {
	s.rs.mu.Lock()
	defer s.rs.mu.Unlock()
	if s.rs.hits == nil || len(s.rs.hits) > 5000 {
		s.rs.hits = map[string]RadioHit{}
	}
	for _, h := range hs {
		s.rs.hits[h.ID] = h
	}
}

func radioPath(music, id string) string {
	h := sha1.Sum([]byte(id))
	return filepath.Join(music, ".radio_"+hex.EncodeToString(h[:6])+".mp3")
}

// tuneStream asks TuneIn for the station's current stream; playlist links (.m3u/.pls) are opened to the first stream.
func tuneStream(ctx context.Context, guide string) (string, error) {
	hs := struct {
		Body []struct {
			URL string `json:"url"`
		} `json:"body"`
	}{}
	req, _ := http.NewRequestWithContext(ctx, "GET", "https://opml.radiotime.com/Tune.ashx?render=json&formats=mp3,aac&id="+url.QueryEscape(guide), nil)
	req.Header.Set("User-Agent", "beesonic/1.0")
	resp, err := radioHTTP.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&hs); err != nil {
		return "", err
	}
	for _, b := range hs.Body {
		if strings.Contains(b.URL, "notcompatible") { // TuneIn won't hand out this station's stream
			continue
		}
		if u := playlistTarget(ctx, b.URL); u != "" {
			return u, nil
		}
	}
	if d, ok := tuneDescribe(ctx, guide); ok {
		if u := radioBrowserStream(ctx, d.Name); u != "" {
			return u, nil
		}
	}
	return "", &apiErr{70, "Station is offline"}
}

type tuneDesc struct {
	Name, Logo, URL string
	Region          int
}

var tuneDescs = struct {
	sync.Mutex
	m map[string]tuneDesc
}{m: map[string]tuneDesc{}}

// tuneDescribe returns a station's name, logo, website and country (cached).
func tuneDescribe(ctx context.Context, guide string) (tuneDesc, bool) {
	tuneDescs.Lock()
	d, ok := tuneDescs.m[guide]
	tuneDescs.Unlock()
	if ok {
		return d, true
	}
	req, _ := http.NewRequestWithContext(ctx, "GET", "https://opml.radiotime.com/Describe.ashx?render=json&id="+url.QueryEscape(guide), nil)
	req.Header.Set("User-Agent", "beesonic/1.0")
	resp, err := radioHTTP.Do(req)
	if err != nil {
		return d, false
	}
	defer resp.Body.Close()
	var doc struct {
		Body []struct {
			Name   string `json:"name"`
			Logo   string `json:"logo"`
			URL    string `json:"url"`
			Region int    `json:"country_region_id"`
		} `json:"body"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&doc) != nil || len(doc.Body) == 0 {
		return d, false
	}
	b := doc.Body[0]
	d = tuneDesc{Name: b.Name, Logo: b.Logo, URL: b.URL, Region: b.Region}
	tuneDescs.Lock()
	tuneDescs.m[guide] = d
	tuneDescs.Unlock()
	return d, true
}

// tuneSearchRO runs TuneIn's full-text search and keeps the Romanian stations not already in "known".
func tuneSearchRO(ctx context.Context, q string, known map[string]bool) []RadioHit {
	req, _ := http.NewRequestWithContext(ctx, "GET", "https://api.tunein.com/profiles?fullTextSearch=true&formats=mp3,aac&partnerId=RadioTime&query="+url.QueryEscape(q), nil)
	req.Header.Set("User-Agent", "beesonic/1.0")
	resp, err := radioHTTP.Do(req)
	if err != nil {
		return nil
	}
	defer resp.Body.Close()
	type item struct {
		GuideId, Type, Title, Subtitle string
		Children                       []item
	}
	var doc struct{ Items []item }
	if json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&doc) != nil {
		return nil
	}
	var cand []item
	var walk func([]item)
	walk = func(xs []item) {
		for _, x := range xs {
			if x.Type == "Station" && strings.HasPrefix(x.GuideId, "s") && !known["ti-"+x.GuideId] && len(cand) < 12 {
				cand = append(cand, x)
			}
			walk(x.Children)
		}
	}
	walk(doc.Items)
	res := make([]*RadioHit, len(cand))
	var wg sync.WaitGroup
	for i, c := range cand {
		wg.Add(1)
		go func(i int, c item) {
			defer wg.Done()
			d, ok := tuneDescribe(ctx, c.GuideId)
			if !ok || fmt.Sprintf("r%d", d.Region) != tuneRO {
				return
			}
			res[i] = &RadioHit{ID: "ti-" + c.GuideId, Name: cleanRadioName(c.Title), Subtitle: c.Subtitle, Cover: tuneLogo(d.Logo), Homepage: d.URL}
		}(i, c)
	}
	wg.Wait()
	var out []RadioHit
	for _, h := range res {
		if h != nil {
			out = append(out, *h)
		}
	}
	return out
}

// radioBrowserStream finds a Romanian station's stream on radio-browser.info (used when TuneIn withholds it).
func radioBrowserStream(ctx context.Context, name string) string {
	req, _ := http.NewRequestWithContext(ctx, "GET", "https://de1.api.radio-browser.info/json/stations/search?countrycode=RO&order=votes&reverse=true&hidebroken=true&limit=5&name="+url.QueryEscape(cleanRadioName(name)), nil)
	req.Header.Set("User-Agent", "beesonic/1.0")
	resp, err := radioHTTP.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	var xs []struct {
		URL string `json:"url_resolved"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&xs) != nil {
		return ""
	}
	for _, x := range xs {
		if u := playlistTarget(ctx, x.URL); u != "" && !strings.Contains(strings.ToLower(u), ".m3u8") {
			return u
		}
	}
	return ""
}

func playlistTarget(ctx context.Context, u string) string {
	if !strings.HasPrefix(u, "http") {
		return ""
	}
	lu := strings.ToLower(strings.SplitN(u, "?", 2)[0])
	if !strings.HasSuffix(lu, ".m3u") && !strings.HasSuffix(lu, ".pls") {
		return u
	}
	req, _ := http.NewRequestWithContext(ctx, "GET", u, nil)
	resp, err := radioHTTP.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
	for _, ln := range strings.Split(string(b), "\n") {
		ln = strings.TrimSpace(ln)
		if i := strings.Index(ln, "http"); i >= 0 && !strings.HasPrefix(ln, "#") {
			return strings.TrimSpace(ln[i:])
		}
	}
	return ""
}

// stationFor resolves a station id to its name, logo, homepage and stream url.
func (s *Server) stationFor(ctx context.Context, id string) (RadioHit, error) {
	if n, ok := strings.CutPrefix(id, "saved-"); ok {
		rid, _ := strconv.ParseInt(n, 10, 64)
		r, err := s.St.Radio(rid)
		if err != nil {
			return RadioHit{}, &apiErr{70, "Unknown station"}
		}
		return savedHit(r), nil
	}
	s.rs.mu.Lock()
	h, ok := s.rs.hits[id]
	s.rs.mu.Unlock()
	guide, isTune := strings.CutPrefix(id, "ti-")
	if !isTune {
		if ok && h.url != "" {
			return h, nil
		}
		return RadioHit{}, &apiErr{70, "Unknown station, search again"}
	}
	if !ok {
		h = RadioHit{ID: id, Name: "Internet radio"}
		if d, ok := tuneDescribe(ctx, guide); ok {
			h.Name, h.Cover, h.Homepage = cleanRadioName(d.Name), tuneLogo(d.Logo), d.URL
		}
	}
	u, err := tuneStream(ctx, guide)
	if err != nil {
		return RadioHit{}, err
	}
	h.url = u
	return h, nil
}

// RadioPlay makes a live-stream placeholder song for a station and returns its song id.
func (s *Server) RadioPlay(id string) (int64, string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	h, err := s.stationFor(ctx, id)
	if err != nil {
		return 0, "", err
	}
	path := radioPath(s.Roots[0], id)
	base := filepath.Base(path)
	s.rs.mu.Lock()
	if s.rs.live == nil {
		s.rs.live = map[string]string{}
	}
	s.rs.live[base] = h.url
	s.rs.mu.Unlock()
	_ = s.St.SetRadioLive(store.RadioLive{File: base, Station: id, Name: h.Name, Cover: h.Cover, URL: h.url})
	sid, err := s.Scan.Ingest(path, &scanner.Placeholder{Title: h.Name, Artist: "Internet Radio"})
	return sid, h.Name, err
}

// RadioInfo describes the station behind a radio placeholder song (nil when the song is not a radio).
func (s *Server) RadioInfo(songID int64) map[string]any {
	sg, err := s.St.Song(0, songID)
	if err != nil {
		return nil
	}
	l, ok := s.St.GetRadioLive(filepath.Base(sg.Path))
	if !ok {
		return nil
	}
	out := map[string]any{"station": l.Station, "name": l.Name, "cover": l.Cover, "url": l.URL, "homepage": "", "savedId": 0}
	if n, ok := strings.CutPrefix(l.Station, "saved-"); ok {
		rid, _ := strconv.ParseInt(n, 10, 64)
		if r, err := s.St.Radio(rid); err == nil {
			out["savedId"], out["name"], out["cover"], out["url"], out["homepage"] = r.ID, r.Name, r.Cover, r.URL, r.HomePage
		}
	}
	return out
}

// RadioAdd saves the station behind a playing radio song and returns the saved station id.
func (s *Server) RadioAdd(songID int64) (int64, error) {
	sg, err := s.St.Song(0, songID)
	if err != nil {
		return 0, err
	}
	base := filepath.Base(sg.Path)
	l, ok := s.St.GetRadioLive(base)
	if !ok {
		return 0, &apiErr{70, "This song is not a radio station"}
	}
	if n, ok := strings.CutPrefix(l.Station, "saved-"); ok {
		return strconv.ParseInt(n, 10, 64)
	}
	id, err := s.saveRadio(0, l.Name, l.URL, "", l.Cover)
	if err != nil {
		return 0, err
	}
	// The song now plays the saved station, so the Now Playing menu offers "Edit".
	l.Station = fmt.Sprintf("saved-%d", id)
	_ = s.St.SetRadioLive(l)
	return id, nil
}

// radioServe proxies a live station for a radio placeholder song; false if the path is not one.
func (s *Server) radioServe(w http.ResponseWriter, r *http.Request, path string) bool {
	base := filepath.Base(path)
	if !strings.HasPrefix(base, ".radio_") {
		return false
	}
	s.rs.mu.Lock()
	u := s.rs.live[base]
	s.rs.mu.Unlock()
	if u == "" {
		// After a restart: the station is known from the database.
		l, ok := s.St.GetRadioLive(base)
		if !ok {
			return false
		}
		u = l.URL
		if n, ok := strings.CutPrefix(l.Station, "saved-"); ok {
			if rid, err := strconv.ParseInt(n, 10, 64); err == nil {
				if r, err := s.St.Radio(rid); err == nil {
					u = r.URL
				}
			}
		}
	}
	req, _ := http.NewRequestWithContext(r.Context(), "GET", u, nil)
	req.Header.Set("User-Agent", "beesonic/1.0")
	resp, err := (&http.Client{}).Do(req)
	if err != nil || resp.StatusCode != 200 {
		http.Error(w, "station unavailable", http.StatusBadGateway)
		return true
	}
	defer resp.Body.Close()
	ct := resp.Header.Get("Content-Type")
	if ct == "" || strings.HasPrefix(ct, "text/") {
		ct = "audio/mpeg"
	}
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(200)
	fl, _ := w.(http.Flusher)
	buf := make([]byte, 16<<10)
	for {
		n, err := resp.Body.Read(buf)
		if n > 0 {
			if _, werr := w.Write(buf[:n]); werr != nil {
				return true
			}
			if fl != nil {
				fl.Flush()
			}
		}
		if err != nil {
			return true
		}
	}
}

func ccParam(cc string) string {
	if cc == "" {
		return ""
	}
	return "&countrycode=" + url.QueryEscape(cc)
}

// RadioCountry is the ISO country code radio search is limited to ("" = worldwide).
func (s *Server) RadioCountry() string {
	v := strings.ToUpper(s.St.Setting("radio_country"))
	if v == "-" {
		return ""
	}
	return v
}

// SetRadioCountry stores the country ("" or "-" for worldwide).
func (s *Server) SetRadioCountry(cc string) error {
	cc = strings.ToUpper(strings.TrimSpace(cc))
	if cc == "" {
		cc = "-"
	}
	if cc != "-" && len(cc) != 2 {
		return &apiErr{0, "Use a 2-letter country code like RO, or leave empty for worldwide"}
	}
	return s.St.SetSetting("radio_country", cc)
}

// InitRadioCountry picks the country from the client's language (ro-RO -> RO) the first time, if none was set.
func (s *Server) InitRadioCountry(r *http.Request) {
	if s.St.Setting("radio_country") != "" {
		return
	}
	if cc := tzCountry(); cc != "" {
		_ = s.St.SetSetting("radio_country", cc)
		return
	}
	for _, part := range strings.Split(r.Header.Get("Accept-Language"), ",") {
		tag, _, _ := strings.Cut(strings.TrimSpace(part), ";")
		if i := strings.IndexAny(tag, "-_"); i > 0 && len(tag)-i-1 == 2 {
			_ = s.St.SetSetting("radio_country", strings.ToUpper(tag[i+1:]))
			return
		}
	}
}

// tzCountry maps the server's timezone (e.g. Europe/Bucharest) to its country code via zone.tab.
func tzCountry() string {
	zone := os.Getenv("TZ")
	if zone == "" {
		if l, err := os.Readlink("/etc/localtime"); err == nil {
			if _, after, ok := strings.Cut(l, "zoneinfo/"); ok {
				zone = after
			}
		}
	}
	if zone == "" {
		return ""
	}
	b, err := os.ReadFile("/usr/share/zoneinfo/zone.tab")
	if err != nil {
		return ""
	}
	for _, ln := range strings.Split(string(b), "\n") {
		f := strings.Split(ln, "\t")
		if len(f) >= 3 && f[2] == zone && !strings.HasPrefix(ln, "#") {
			return f[0]
		}
	}
	return ""
}

// RadioAddStation saves a station straight from a search result (no need to play it first).
func (s *Server) RadioAddStation(id string) (int64, error) {
	if strings.HasPrefix(id, "saved-") {
		n, _ := strconv.ParseInt(strings.TrimPrefix(id, "saved-"), 10, 64)
		return n, nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	h, err := s.stationFor(ctx, id)
	if err != nil {
		return 0, err
	}
	home := h.Homepage
	if g, ok := strings.CutPrefix(id, "ti-"); ok && home == "" {
		if d, ok := tuneDescribe(ctx, g); ok {
			home = d.URL
		}
	}
	return s.saveRadio(0, h.Name, h.url, home, h.Cover)
}

// RadioPlayQueue plays a station; for a saved station every saved station goes in the queue
// (in Home order) with the chosen one playing, so next/previous switches stations.
func (s *Server) RadioPlayQueue(id string) ([]int64, int, string, error) {
	saved, _ := s.St.Radios()
	inSaved := false
	for _, r := range saved {
		if fmt.Sprintf("saved-%d", r.ID) == id {
			inSaved = true
		}
	}
	if !inSaved {
		sid, name, err := s.RadioPlay(id)
		return []int64{sid}, 0, name, err
	}
	var ids []int64
	idx := 0
	for _, r := range saved {
		rid := fmt.Sprintf("saved-%d", r.ID)
		sid, _, err := s.RadioPlay(rid)
		if err != nil {
			if rid == id {
				return nil, 0, "", err
			}
			continue
		}
		if rid == id {
			idx = len(ids)
		}
		ids = append(ids, sid)
	}
	return ids, idx, "Saved radios", nil
}
