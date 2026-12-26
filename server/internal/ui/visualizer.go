package ui

import (
	"cmp"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"

	"beesonic/internal/store"
)

// The browser's visualizer (BelViz and projectM) is a folder beside the database, not part of the program: its pictures are a
// hundred megabytes, and a server works without it. scripts/visualizer.sh makes the folder.
type visualizer struct {
	dir  string
	mu   sync.Mutex
	made map[string]vizList // by pack
}

type vizList struct {
	at  time.Time // of the pack's folder, when the list was made
	raw []byte
}

type vizPreset struct {
	ID    string   `json:"id"`
	Title string   `json:"title"`
	Files []string `json:"files"`
}

// UseVisualizer serves the visualizer's files from dir, now or as soon as they are there.
func (s *Server) UseVisualizer(dir string) { s.viz.dir = dir }

var (
	vizName = regexp.MustCompile(`(?m)^name = "([^"\n]+)"`)
	vizFile = regexp.MustCompile(`(?i)"([^"\n]+\.(?:png|jpe?g|webp|bmp|ttf|otf|wgsl))"`)
)

// vizPacks are the folders with presets, and how their files end.
var vizPacks = map[string]string{"themes": ".belviz", "panels": ".belviz", "scenes": ".belviz", "party": ".belviz", "milkdrop": ".milk", "milkdrop-full": ".milk"}

// list is every preset of a pack, those of BelViz with the files they read, as JSON; read again only when the folder changed.
func (v *visualizer) list(pack string) ([]byte, error) {
	ending, ok := vizPacks[pack]
	if !ok {
		return nil, os.ErrNotExist
	}
	folder := filepath.Join(v.dir, pack)
	fi, err := os.Stat(folder)
	if err != nil {
		return nil, err
	}
	v.mu.Lock()
	defer v.mu.Unlock()
	if l, ok := v.made[pack]; ok && fi.ModTime().Equal(l.at) {
		return l.raw, nil
	}
	found, err := filepath.Glob(filepath.Join(folder, "*"+ending))
	if err != nil {
		return nil, err
	}
	all := make([]vizPreset, 0, len(found))
	for _, f := range found {
		p := vizPreset{ID: strings.TrimSuffix(filepath.Base(f), ending), Files: []string{}}
		p.Title = p.ID
		if ending == ".milk" { // called by its file's name, and needs nothing else
			all = append(all, p)
			continue
		}
		text, err := os.ReadFile(f)
		if err != nil {
			continue
		}
		if m := vizName.FindSubmatch(text); m != nil {
			p.Title = string(m[1])
		}
		for _, m := range vizFile.FindAllSubmatch(text, -1) {
			if name := string(m[1]); filepath.IsLocal(name) && !slices.Contains(p.Files, name) {
				p.Files = append(p.Files, name)
			}
		}
		all = append(all, p)
	}
	slices.SortFunc(all, func(a, b vizPreset) int { return strings.Compare(strings.ToLower(a.Title), strings.ToLower(b.Title)) })
	raw, err := json.Marshal(all)
	if err == nil {
		if v.made == nil {
			v.made = map[string]vizList{}
		}
		v.made[pack] = vizList{fi.ModTime(), raw}
	}
	return raw, err
}

func (s *Server) visualizerList(w http.ResponseWriter, r *http.Request, _ *store.User) {
	raw, err := s.viz.list(cmp.Or(r.URL.Query().Get("pack"), "themes"))
	if s.viz.dir == "" || err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-cache")
	_, _ = w.Write(raw)
}

func (s *Server) visualizerFile(w http.ResponseWriter, r *http.Request, _ *store.User) {
	name := r.PathValue("path")
	if s.viz.dir == "" || !filepath.IsLocal(name) {
		http.NotFound(w, r)
		return
	}
	file := filepath.Join(s.viz.dir, filepath.FromSlash(name))
	if fi, err := os.Stat(file); err != nil || !fi.Mode().IsRegular() {
		http.NotFound(w, r)
		return
	}
	h := w.Header()
	switch filepath.Ext(name) { // not left to the system's own table
	case ".js":
		h.Set("Content-Type", "text/javascript; charset=utf-8")
	case ".wasm":
		h.Set("Content-Type", "application/wasm")
	case ".belviz", ".milk", ".ttf", ".otf", ".wgsl":
		h.Set("Content-Type", "application/octet-stream")
	}
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Cache-Control", "private, no-cache") // asked again each time, answered with 304
	if strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		if _, err := os.Stat(file + ".gz"); err == nil {
			h.Set("Content-Encoding", "gzip")
			h.Set("Vary", "Accept-Encoding")
			file += ".gz"
		}
	}
	http.ServeFile(w, r, file)
}
