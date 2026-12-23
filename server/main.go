// beesonic: a small, fast OpenSubsonic server with a web player and Spotify-Connect-style sync.
package main

import (
	"compress/gzip"
	"context"
	"errors"
	"flag"
	"fmt"
	"log"
	"net/http"
	_ "net/http/pprof"
	"os"
	"os/signal"
	"path/filepath"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"beesonic/internal/api"
	"beesonic/internal/hub"
	"beesonic/internal/scanner"
	"beesonic/internal/speaker"
	"beesonic/internal/store"
	"beesonic/internal/ui"
	"beesonic/internal/yt"
)

func env(k, def string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return def
}

func main() {
	music := flag.String("music", env("BEESONIC_MUSIC", "./music"), "music folder(s), comma separated")
	data := flag.String("data", env("BEESONIC_DATA", "./data"), "data directory (database + cache)")
	addr := flag.String("addr", env("BEESONIC_ADDR", ":4533"), "listen address")
	interval := flag.Duration("scan-interval", mustDur(env("BEESONIC_SCAN_INTERVAL", "0")), "look for new files this often, for network folders that report no changes (0 disables)")
	checkAt := flag.String("check-at", env("BEESONIC_CHECK_AT", "04:00"), "time of the daily check that removes deleted songs (off disables)")
	memMiB, _ := strconv.Atoi(env("BEESONIC_MEMLIMIT_MIB", "192"))
	mem := flag.Int("mem-limit-mib", memMiB, "soft memory limit for the Go runtime in MiB")
	version := flag.Bool("version", false, "print the version and exit")
	onlineLyrics := flag.Bool("online-lyrics", env("BEESONIC_ONLINE_LYRICS", "1") != "0",
		"find lyrics on lrclib.net for songs that have none of their own (sends the song's artist, title, album and length)")
	flag.Parse()
	if *version {
		fmt.Println(api.ServerVersion)
		return
	}

	// Small-footprint runtime tuning: collect earlier and respect a soft ceiling.
	debug.SetGCPercent(50)
	if *mem > 0 {
		debug.SetMemoryLimit(int64(*mem) << 20)
	}

	var roots []string
	for _, p := range strings.Split(*music, ",") {
		if p = strings.TrimSpace(p); p == "" {
			continue
		}
		abs, err := filepath.Abs(p)
		if err != nil {
			log.Fatal(err)
		}
		if err := os.MkdirAll(abs, 0o755); err != nil {
			log.Fatalf("music folder %s: %v", abs, err)
		}
		roots = append(roots, abs)
	}
	if len(roots) == 0 {
		log.Fatal("no music folder configured")
	}

	st, err := store.Open(*data)
	if err != nil {
		log.Fatalf("open store: %v", err)
	}
	defer st.Close()

	if st.UserCount() == 0 {
		pass := env("BEESONIC_ADMIN_PASSWORD", store.RandHex(6))
		name := env("BEESONIC_ADMIN_USER", "admin")
		if _, err := st.CreateUser(name, pass, "", true); err != nil {
			log.Fatalf("create admin: %v", err)
		}
		log.Printf("created admin user %q with password %q (change it in Settings)", name, pass)
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	h := hub.New(st)
	h.HomeHost = os.Getenv("BEESONIC_HOME_HOST")
	sc := scanner.New(st, roots)
	// Tell every device which data changed (coalesced), so they refresh cached views instead of reloading them each time.
	var chMu sync.Mutex
	chKinds := map[string]bool{}
	var chTimer *time.Timer
	notify := func(kinds ...string) {
		chMu.Lock()
		defer chMu.Unlock()
		for _, k := range kinds {
			chKinds[k] = true
		}
		if chTimer == nil {
			chTimer = time.AfterFunc(700*time.Millisecond, func() {
				chMu.Lock()
				ks := make([]string, 0, len(chKinds))
				for k := range chKinds {
					ks = append(ks, k)
				}
				chKinds, chTimer = map[string]bool{}, nil
				chMu.Unlock()
				h.BroadcastAll(map[string]any{"t": "changed", "k": ks})
			})
		}
	}
	st.OnChange = notify
	wasScanning := false
	var scanMu sync.Mutex
	sc.OnUpdate = func(s scanner.Status) {
		h.BroadcastAll(map[string]any{"t": "scan", "s": s})
		scanMu.Lock()
		finished := wasScanning && !s.Scanning
		wasScanning = s.Scanning
		scanMu.Unlock()
		if finished {
			notify("library", "home", "playlists", "starred")
		}
	}
	sc.Init()
	apiSrv := api.New(st, h, sc, roots, filepath.Join(*data, "cache"))
	apiSrv.OnlineLyrics = *onlineLyrics
	apiSrv.Emit = h.BroadcastAll
	web := ui.New(st, h, sc, apiSrv)
	web.UseVisualizer(env("BEESONIC_VISUALIZER", filepath.Join(*data, "visualizer")))
	apiSrv.CookieAuth = web.Session
	if ym := yt.New(st, sc, roots[0], *data); ym.Enabled() {
		apiSrv.UseYT(ym)
		ym.OnProgress = func(p yt.Progress) {
			h.BroadcastAll(map[string]any{"t": "yt", "id": p.ID, "sid": p.Song, "item": p.Item, "st": p.State, "p": p.Pct})
		}
		ym.Start()
		go apiSrv.RunCards(ctx)
		log.Print("youtube: enabled")
	}

	mux := http.NewServeMux()
	h.EnableLAN(mux, env("BEESONIC_LAN_URL", os.Getenv("BEESONIC_SPEAKER_URL")))
	if user, base := os.Getenv("BEESONIC_SPEAKER_USER"), os.Getenv("BEESONIC_SPEAKER_URL"); user != "" && base != "" {
		streams := &api.OutputStreams{Server: apiSrv, Base: strings.TrimRight(base, "/")}
		mux.Handle("/speaker/", streams)
		streams.RegisterControls()
		go speaker.Run(ctx, h, streams, user, os.Getenv("BEESONIC_LINKPLAY"))
	}
	mux.Handle("/rest/", apiSrv)
	mux.HandleFunc("GET /radio-logo/", apiSrv.ServeRadioLogo)
	web.Routes(mux)

	if pa := os.Getenv("BEESONIC_PPROF"); pa != "" { // optional profiling endpoint, e.g. 127.0.0.1:6060
		go func() { log.Println(http.ListenAndServe(pa, nil)) }()
	}
	go h.Run(ctx)
	go sc.StartNew(ctx)
	go sc.Watch(ctx)
	if *checkAt != "off" && *checkAt != "" {
		at, err := time.Parse("15:04", *checkAt)
		if err != nil {
			log.Fatalf("check-at %q: want a time such as 04:00, or off", *checkAt)
		}
		go daily(ctx, at.Hour(), at.Minute(), func() bool { return sc.StartSweep(ctx) })
	}
	if *interval > 0 {
		go func() {
			t := time.NewTicker(*interval)
			defer t.Stop()
			for {
				select {
				case <-t.C:
					sc.StartNew(ctx)
				case <-ctx.Done():
					return
				}
			}
		}()
	}

	srv := &http.Server{
		Addr:              *addr,
		Handler:           recoverer(gzipMW(baseMW(mux))),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
		MaxHeaderBytes:    64 << 10,
	}
	go func() {
		<-ctx.Done()
		sh, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = srv.Shutdown(sh)
	}()
	log.Printf("beesonic %s listening on %s, music: %s", api.ServerVersion, *addr, strings.Join(roots, ", "))
	if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
	log.Print("bye")
}

func mustDur(s string) time.Duration {
	d, err := time.ParseDuration(s)
	if err != nil {
		return time.Hour
	}
	return d
}

func recoverer(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			if v := recover(); v != nil && v != http.ErrAbortHandler {
				log.Printf("panic %s %s: %v", r.Method, r.URL.Path, v)
				http.Error(w, "internal error", http.StatusInternalServerError)
			}
		}()
		next.ServeHTTP(w, r)
	})
}

// ---- gzip for text responses only (never media, never websockets) ----

var gzPool = sync.Pool{New: func() any { w, _ := gzip.NewWriterLevel(nil, 5); return w }}

type gzWriter struct {
	http.ResponseWriter
	gz      *gzip.Writer
	decided bool
}

func compressible(ct string) bool {
	return strings.HasPrefix(ct, "text/") || strings.HasPrefix(ct, "application/json") ||
		strings.HasPrefix(ct, "application/javascript") || strings.HasPrefix(ct, "image/svg")
}

func (g *gzWriter) decide(status int) {
	if g.decided {
		return
	}
	g.decided = true
	h := g.Header()
	if status != http.StatusOK || h.Get("Content-Encoding") != "" || !compressible(h.Get("Content-Type")) {
		return
	}
	h.Del("Content-Length")
	h.Set("Content-Encoding", "gzip")
	h.Add("Vary", "Accept-Encoding")
	g.gz = gzPool.Get().(*gzip.Writer)
	g.gz.Reset(g.ResponseWriter)
}

func (g *gzWriter) WriteHeader(code int) { g.decide(code); g.ResponseWriter.WriteHeader(code) }
func (g *gzWriter) Write(b []byte) (int, error) {
	if !g.decided {
		if g.Header().Get("Content-Type") == "" {
			g.Header().Set("Content-Type", http.DetectContentType(b))
		}
		g.decide(http.StatusOK)
	}
	if g.gz != nil {
		return g.gz.Write(b)
	}
	return g.ResponseWriter.Write(b)
}
func (g *gzWriter) Flush() {
	if g.gz != nil {
		_ = g.gz.Flush()
	}
	if f, ok := g.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}
func (g *gzWriter) Unwrap() http.ResponseWriter { return g.ResponseWriter }
func (g *gzWriter) close() {
	if g.gz != nil {
		_ = g.gz.Close()
		g.gz.Reset(nil)
		gzPool.Put(g.gz)
	}
}

func gzipMW(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p := r.URL.Path
		if !strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") || r.Header.Get("Range") != "" ||
			r.Header.Get("Upgrade") != "" || p == "/ws" || strings.HasPrefix(p, "/static/") ||
			strings.Contains(p, "/stream") || strings.Contains(p, "/download") || strings.Contains(p, "getCoverArt") ||
			strings.HasPrefix(p, "/cover/") {
			next.ServeHTTP(w, r)
			return
		}
		g := &gzWriter{ResponseWriter: w}
		defer g.close()
		next.ServeHTTP(g, r)
	})
}

// nextAt is the first time after now that the clock shows hour:minute.
func nextAt(now time.Time, hour, minute int) time.Time {
	t := time.Date(now.Year(), now.Month(), now.Day(), hour, minute, 0, 0, now.Location())
	if !t.After(now) {
		t = time.Date(now.Year(), now.Month(), now.Day()+1, hour, minute, 0, 0, now.Location())
	}
	return t
}

// daily runs start at hour:minute every day. While it cannot start (a scan or a download is busy) it tries again.
func daily(ctx context.Context, hour, minute int, start func() bool) {
	wait := func(d time.Duration) bool {
		select {
		case <-time.After(d):
			return true
		case <-ctx.Done():
			return false
		}
	}
	for {
		if !wait(time.Until(nextAt(time.Now(), hour, minute))) {
			return
		}
		for i := 0; i < 12 && !start(); i++ {
			if !wait(10 * time.Minute) {
				return
			}
		}
	}
}
