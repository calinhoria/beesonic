// Package ui serves the htmx web interface.
package ui

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"html/template"
	"io"
	"io/fs"
	"log"
	"net/http"
	"net/url"
	"path"
	"strconv"
	"strings"
	"time"

	"beesonic/internal/api"
	"beesonic/internal/hub"
	"beesonic/internal/scanner"
	"beesonic/internal/store"
	"beesonic/web"
)

const cookieName = "cb_session"

type Server struct {
	st      *store.Store
	hub     *hub.Hub
	scan    *scanner.Scanner
	api     *api.Server
	secret  []byte
	pages   map[string]*template.Template
	frags   *template.Template
	static  map[string]*asset
	viz     visualizer
	weather weather
}

type asset struct {
	raw, gz []byte
	etag    string
	ctype   string
}

// Page is the root data object handed to every page template.
type Page struct {
	Title string
	Nav   string
	User  *store.User
	Scan  scanner.Status
	Data  any
	Flash string
}

func New(st *store.Store, h *hub.Hub, sc *scanner.Scanner, a *api.Server) *Server {
	s := &Server{st: st, hub: h, scan: sc, api: a, static: map[string]*asset{}}
	sec := st.Setting("session_secret")
	if sec == "" {
		sec = store.RandHex(32)
		_ = st.SetSetting("session_secret", sec)
	}
	s.secret = []byte(sec)
	s.loadStatic()
	s.loadTemplates()
	return s
}

// ---- assets ----

func (s *Server) loadStatic() {
	entries, err := fs.ReadDir(web.FS, "static")
	if err != nil {
		log.Fatal(err)
	}
	for _, e := range entries {
		b, err := web.FS.ReadFile("static/" + e.Name())
		if err != nil {
			continue
		}
		sum := sha256.Sum256(b)
		a := &asset{raw: b, etag: `"` + hex.EncodeToString(sum[:6]) + `"`}
		switch path.Ext(e.Name()) {
		case ".css":
			a.ctype = "text/css; charset=utf-8"
		case ".js":
			a.ctype = "application/javascript; charset=utf-8"
		case ".svg":
			a.ctype = "image/svg+xml"
		case ".webmanifest":
			a.ctype = "application/manifest+json"
		default:
			a.ctype = "application/octet-stream"
		}
		var buf bytes.Buffer
		zw, _ := gzip.NewWriterLevel(&buf, gzip.BestCompression)
		_, _ = zw.Write(b)
		_ = zw.Close()
		a.gz = buf.Bytes()
		s.static[e.Name()] = a
	}
}

func (s *Server) assetURL(name string) string {
	if a, ok := s.static[name]; ok {
		return "/static/" + name + "?v=" + strings.Trim(a.etag, `"`)
	}
	return "/static/" + name
}

func (s *Server) serveStatic(w http.ResponseWriter, r *http.Request) {
	a, ok := s.static[strings.TrimPrefix(r.URL.Path, "/static/")]
	if !ok {
		http.NotFound(w, r)
		return
	}
	h := w.Header()
	h.Set("Content-Type", a.ctype)
	h.Set("ETag", a.etag)
	h.Set("Cache-Control", "public, max-age=31536000, immutable")
	if r.Header.Get("If-None-Match") == a.etag {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	body := a.raw
	if strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		h.Set("Content-Encoding", "gzip")
		h.Set("Vary", "Accept-Encoding")
		body = a.gz
	}
	h.Set("Content-Length", strconv.Itoa(len(body)))
	_, _ = w.Write(body)
}

// ---- templates ----

func (s *Server) loadTemplates() {
	funcs := template.FuncMap{
		"asset": s.assetURL,
		"json": func(v any) (string, error) {
			b, err := json.Marshal(v)
			return string(b), err
		},
		"dur":  fmtDur,
		"long": fmtLong,
		"cover": func(kind string, id any, size int) string {
			return fmt.Sprintf("/rest/getCoverArt?id=%s_%v&size=%d", kind, id, size)
		},
		"coverid": func(sg *store.Song) string { return coverFor(sg) },
		"idlist":  idList,
		"dict":    dict,
		"add":     func(a, b int) int { return a + b },
		"pct": func(a, b int64) int {
			if b <= 0 {
				return 0
			}
			return int(a * 100 / b)
		},
		"seq": func(n int) []int {
			r := make([]int, n)
			for i := range r {
				r[i] = i
			}
			return r
		},
		"ago": ago,
		"stars": func(n int) []bool {
			r := make([]bool, 5)
			for i := range r {
				r[i] = i < n
			}
			return r
		},
		"isoDate":   func(u int64) string { return time.Unix(u, 0).Format("2 Jan 2006") },
		"hasPrefix": strings.HasPrefix,
		"initial": func(n string) string {
			for _, r := range n {
				return strings.ToUpper(string(r))
			}
			return "?"
		},
		// avatar: the person's picture over their letter badge (the picture is dropped again when they have none).
		"avatar": func(n, cls string) template.HTML {
			first := "?"
			for _, r := range n {
				first = strings.ToUpper(string(r))
				break
			}
			return template.HTML(`<span class="relative grid shrink-0 place-items-center overflow-hidden rounded-full bg-zinc-800 font-semibold text-zinc-300 ` + template.HTMLEscapeString(cls) + `">` + template.HTMLEscapeString(first) +
				`<img src="/rest/getAvatar?username=` + url.QueryEscape(n) + `" alt="" loading="lazy" data-avatar class="absolute inset-0 size-full object-cover" onerror="this.remove()"></span>`)
		},
		"icon": func(n string, c ...string) template.HTML {
			cls := "i"
			if len(c) > 0 {
				cls += " " + c[0]
			}
			return template.HTML(`<svg class="` + cls + `" aria-hidden="true"><use href="#i-` + n + `"/></svg>`)
		},
		"greeting": func() string {
			switch h := time.Now().Hour(); {
			case h < 5:
				return "night"
			case h < 12:
				return "morning"
			case h < 18:
				return "afternoon"
			}
			return "evening"
		},
		"mb": func(b int64) string { return fmt.Sprintf("%.1f MB", float64(b)/1e6) },
	}
	read := func(name string) string {
		b, err := web.FS.ReadFile("templates/" + name)
		if err != nil {
			log.Fatalf("template %s: %v", name, err)
		}
		return string(b)
	}
	base := template.Must(template.New("base").Funcs(funcs).Parse(read("layout.html") + read("partials.html")))
	s.frags = base
	s.pages = map[string]*template.Template{}
	entries, _ := fs.ReadDir(web.FS, "templates")
	for _, e := range entries {
		n := e.Name()
		if n == "layout.html" || n == "partials.html" || n == "login.html" || !strings.HasSuffix(n, ".html") {
			continue
		}
		t := template.Must(template.Must(base.Clone()).Parse(read(n)))
		s.pages[strings.TrimSuffix(n, ".html")] = t
	}
	s.pages["login"] = template.Must(template.New("login").Funcs(funcs).Parse(read("login.html")))
}

func fmtDur(sec int) string {
	if sec < 0 {
		sec = 0
	}
	if sec >= 3600 {
		return fmt.Sprintf("%d:%02d:%02d", sec/3600, sec%3600/60, sec%60)
	}
	return fmt.Sprintf("%d:%02d", sec/60, sec%60)
}

func fmtLong(sec int) string {
	h, m := sec/3600, sec%3600/60
	switch {
	case h > 0:
		return fmt.Sprintf("%d hr %d min", h, m)
	case m > 0:
		return fmt.Sprintf("%d min", m)
	}
	return fmt.Sprintf("%d sec", sec)
}

func ago(u int64) string {
	d := time.Since(time.Unix(u, 0))
	switch {
	case d < time.Minute:
		return "just now"
	case d < time.Hour:
		return fmt.Sprintf("%d min ago", int(d.Minutes()))
	case d < 48*time.Hour:
		return fmt.Sprintf("%d hr ago", int(d.Hours()))
	}
	return fmt.Sprintf("%d days ago", int(d.Hours()/24))
}

func coverFor(sg *store.Song) string {
	if sg.HasArt {
		return fmt.Sprintf("tr_%d", sg.ID)
	}
	return fmt.Sprintf("al_%d", sg.AlbumID)
}

func idList(v any) string {
	var b strings.Builder
	add := func(id int64) {
		if b.Len() > 0 {
			b.WriteByte(',')
		}
		b.WriteString(strconv.FormatInt(id, 10))
	}
	switch l := v.(type) {
	case []*store.Song:
		for _, s := range l {
			add(s.ID)
		}
	case []int64:
		for _, id := range l {
			add(id)
		}
	}
	return b.String()
}

func dict(kv ...any) map[string]any {
	m := make(map[string]any, len(kv)/2)
	for i := 0; i+1 < len(kv); i += 2 {
		m[kv[i].(string)] = kv[i+1]
	}
	return m
}

// render writes a full page, or only its content block for htmx navigation.
func (s *Server) render(w http.ResponseWriter, r *http.Request, name string, p *Page) {
	t, ok := s.pages[name]
	if !ok {
		http.Error(w, "no template", 500)
		return
	}
	p.Scan = s.scan.Status()
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Vary", "HX-Request")
	w.Header().Set("Cache-Control", "no-store")
	block := "layout"
	if r.Header.Get("HX-Request") == "true" && r.Header.Get("HX-History-Restore-Request") != "true" {
		block = "content"
	}
	var buf bytes.Buffer
	if err := t.ExecuteTemplate(&buf, block, p); err != nil {
		log.Printf("render %s: %v", name, err)
		http.Error(w, "render error", 500)
		return
	}
	_, _ = w.Write(buf.Bytes())
}

// frag renders a named partial.
func (s *Server) frag(w http.ResponseWriter, name string, data any) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	var buf bytes.Buffer
	if err := s.frags.ExecuteTemplate(&buf, name, data); err != nil {
		log.Printf("frag %s: %v", name, err)
		http.Error(w, "render error", 500)
		return
	}
	_, _ = io.Copy(w, &buf)
}

// ---- sessions ----

func (s *Server) sign(payload string) string {
	m := hmac.New(sha256.New, s.secret)
	m.Write([]byte(payload))
	return hex.EncodeToString(m.Sum(nil))
}

func (s *Server) setSession(w http.ResponseWriter, r *http.Request, uid int64) {
	exp := time.Now().Add(30 * 24 * time.Hour)
	payload := fmt.Sprintf("%d.%d", uid, exp.Unix())
	val := base64.RawURLEncoding.EncodeToString([]byte(payload)) + "." + s.sign(payload)
	http.SetCookie(w, &http.Cookie{Name: cookieName, Value: val, Path: "/", Expires: exp, HttpOnly: true,
		SameSite: http.SameSiteLaxMode, Secure: r.TLS != nil || r.Header.Get("X-Forwarded-Proto") == "https"})
}

// Session returns the logged-in user from the cookie, or nil.
func (s *Server) Session(r *http.Request) *store.User {
	ck, err := r.Cookie(cookieName)
	if err != nil {
		return nil
	}
	parts := strings.SplitN(ck.Value, ".", 2)
	if len(parts) != 2 {
		return nil
	}
	pb, err := base64.RawURLEncoding.DecodeString(parts[0])
	if err != nil || subtle.ConstantTimeCompare([]byte(s.sign(string(pb))), []byte(parts[1])) != 1 {
		return nil
	}
	f := strings.SplitN(string(pb), ".", 2)
	if len(f) != 2 {
		return nil
	}
	uid, _ := strconv.ParseInt(f[0], 10, 64)
	exp, _ := strconv.ParseInt(f[1], 10, 64)
	if time.Now().Unix() > exp {
		return nil
	}
	u, err := s.st.UserByID(uid)
	if err != nil {
		return nil
	}
	return u
}

type authed func(w http.ResponseWriter, r *http.Request, u *store.User)

func sameSite(r *http.Request) bool {
	switch r.Header.Get("Sec-Fetch-Site") {
	case "", "same-origin", "none":
		return true
	}
	return false
}

func (s *Server) auth(h authed) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		u := s.Session(r)
		if u == nil {
			if r.Header.Get("HX-Request") == "true" {
				w.Header().Set("HX-Redirect", "/login")
				return
			}
			http.Redirect(w, r, "/login", http.StatusSeeOther)
			return
		}
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			// CSRF: mutating requests must come from our own htmx pages.
			if r.Header.Get("HX-Request") != "true" || !sameSite(r) {
				http.Error(w, "forbidden", http.StatusForbidden)
				return
			}
		}
		r.Body = http.MaxBytesReader(w, r.Body, 1<<20)
		h(w, r, u)
	}
}

func (s *Server) adminOnly(h authed) http.HandlerFunc {
	return s.auth(func(w http.ResponseWriter, r *http.Request, u *store.User) {
		if !u.Admin {
			http.Error(w, "admin only", http.StatusForbidden)
			return
		}
		h(w, r, u)
	})
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodGet {
		if s.Session(r) != nil {
			http.Redirect(w, r, "/", http.StatusSeeOther)
			return
		}
		s.renderLogin(w, "")
		return
	}
	if !sameSite(r) {
		http.Error(w, "forbidden", 403)
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 4096)
	_ = r.ParseForm()
	u, err := s.st.UserByName(strings.TrimSpace(r.FormValue("username")))
	if err != nil || subtle.ConstantTimeCompare([]byte(u.Password), []byte(r.FormValue("password"))) != 1 {
		time.Sleep(400 * time.Millisecond)
		w.WriteHeader(http.StatusUnauthorized)
		s.renderLogin(w, "Wrong username or password.")
		return
	}
	s.setSession(w, r, u.ID)
	http.Redirect(w, r, "/", http.StatusSeeOther)
}

func (s *Server) renderLogin(w http.ResponseWriter, msg string) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	_ = s.pages["login"].Execute(w, map[string]any{"Error": msg, "CSS": s.assetURL("app.css")})
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request, _ *store.User) {
	http.SetCookie(w, &http.Cookie{Name: cookieName, Value: "", Path: "/", MaxAge: -1, HttpOnly: true})
	w.Header().Set("HX-Redirect", "/login")
}

func (s *Server) wsHandler(w http.ResponseWriter, r *http.Request, u *store.User) {
	s.hub.Serve(w, r, u)
}

// tvGuest signs in a TV at home that nobody has picked yet. The header and the missing Origin keep web pages out:
// a page cannot send the one or leave out the other.
func (s *Server) tvGuest(w http.ResponseWriter, r *http.Request) {
	if r.Header.Get("X-BeeSonic-TV") == "" || r.Header.Get("Origin") != "" || !s.hub.AtHome(r) {
		http.Error(w, "only for a TV on the home network", http.StatusForbidden)
		return
	}
	device := r.FormValue("device")
	if device != "" && !store.ValidDevice(device) {
		http.Error(w, "bad device id", http.StatusBadRequest)
		return
	}
	// A TV that has an id also has a secret; an old one without them gets the account all old TVs share.
	if device != "" && (r.Header.Get("X-BeeSonic-TV-Secret") == "" || !s.st.ClaimTV(device, r.Header.Get("X-BeeSonic-TV-Secret"))) {
		http.Error(w, "this device id belongs to another TV", http.StatusForbidden)
		return
	}
	g, err := s.st.Guest(device)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	_ = json.NewEncoder(w).Encode(map[string]string{"user": g.Name, "token": s.st.TVToken(g, time.Now().Add(store.TVTokenLife))})
}

// ws signs in with the web's session cookie, or with a shared TV's token.
func (s *Server) ws(w http.ResponseWriter, r *http.Request) {
	tok := hub.BearerToken(r)
	if tok == "" {
		s.auth(s.wsHandler)(w, r)
		return
	}
	u, _, err := s.st.UserByTVToken(tok)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	// A TV's own account is for that TV, at home.
	if store.IsGuest(u.Name) && (!s.hub.AtHome(r) || (u.Name != store.GuestName && u.Name != store.GuestNameFor(r.URL.Query().Get("device")))) {
		http.Error(w, "this account is for one TV at home", http.StatusForbidden)
		return
	}
	s.hub.Serve(w, r, u)
}

// Routes mounts all web routes.
func (s *Server) Routes(mux *http.ServeMux) {
	mux.HandleFunc("GET /static/", s.serveStatic)
	mux.HandleFunc("GET /visualizer/list", s.auth(s.visualizerList))
	mux.HandleFunc("GET /visualizer/weather", s.auth(s.weatherNow))
	mux.HandleFunc("GET /visualizer/{path...}", s.auth(s.visualizerFile))
	mux.HandleFunc("/login", s.login)
	mux.HandleFunc("POST /ui/logout", s.auth(s.logout))
	mux.HandleFunc("GET /ws", s.ws)
	mux.HandleFunc("POST /tv/guest", s.tvGuest)
	mux.HandleFunc("GET /share/{id}", s.sharePage)
	mux.HandleFunc("GET /share/{id}/s/{song}", s.shareStream)
	s.pageRoutes(mux)
}

func qInt(r *http.Request, k string, def int) int {
	if v, err := strconv.Atoi(r.URL.Query().Get(k)); err == nil {
		return v
	}
	return def
}

func (s *Server) sharePage(w http.ResponseWriter, r *http.Request) {
	sh, err := s.st.Share(r.PathValue("id"))
	if err != nil || (sh.Expires > 0 && time.Now().Unix() > sh.Expires) {
		http.NotFound(w, r)
		return
	}
	s.st.VisitShare(sh.ID)
	songs, _ := s.st.SongsByIDs(sh.UserID, sh.IDs)
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_ = s.pages["share"].ExecuteTemplate(w, "sharepage", map[string]any{"Share": sh, "Songs": songs, "CSS": s.assetURL("app.css")})
}

func (s *Server) shareStream(w http.ResponseWriter, r *http.Request) {
	sh, err := s.st.Share(r.PathValue("id"))
	if err != nil || (sh.Expires > 0 && time.Now().Unix() > sh.Expires) {
		http.NotFound(w, r)
		return
	}
	id, _ := strconv.ParseInt(r.PathValue("song"), 10, 64)
	ok := false
	for _, v := range sh.IDs {
		ok = ok || v == id
	}
	if !ok {
		http.NotFound(w, r)
		return
	}
	sg, err := s.st.Song(sh.UserID, id)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	q := url.Values{"id": {fmt.Sprintf("tr_%d", id)}}
	_ = q
	w.Header().Set("Content-Type", sg.Mime)
	http.ServeFile(w, r, sg.Path)
}

var bgCtx = context.Background()
