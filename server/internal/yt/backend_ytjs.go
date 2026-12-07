package yt

import (
	"bufio"
	"context"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"sync"
	"time"
)

// YouTube.js backend: a long-running node helper (backend_ytjs.mjs) keeps a BotGuard PO token minter and an
// Innertube session, and resolves direct audio URLs in a fraction of a second. beesonic proxies / downloads them.
//
// The helper runs from its own folder, which needs the node packages (once, as the beesonic user):
//
//	npm install --prefix <dir> youtubei.js bgutils-js jsdom
//
// <dir> is BEESONIC_YTJS_DIR, default <data dir>/ytjs. The backend is offered when node and the packages are there.

//go:embed backend_ytjs.mjs
var ytjsMjs []byte

const ytjsScript = "beesonic-ytjs.mjs"

func (m *Manager) ytjsDir() string {
	if d := os.Getenv("BEESONIC_YTJS_DIR"); d != "" {
		return d
	}
	return filepath.Join(filepath.Dir(m.work), "ytjs")
}

// newYtjsBackend returns the backend when node and the helper's packages are installed.
func (m *Manager) newYtjsBackend() *ytjsBackend {
	dir := m.ytjsDir()
	for _, p := range []string{"youtubei.js", "bgutils-js", "jsdom"} {
		if !fileExists(filepath.Join(dir, "node_modules", p, "package.json")) {
			return nil
		}
	}
	if m.cmd(context.Background(), "node", "--version").Run() != nil {
		return nil
	}
	if err := os.WriteFile(filepath.Join(dir, ytjsScript), ytjsMjs, 0o644); err != nil {
		log.Printf("ytjs: %v", err)
		return nil
	}
	return &ytjsBackend{m: m, dir: dir}
}

type ytjsBackend struct {
	m   *Manager
	dir string

	mu      sync.Mutex
	in      io.WriteCloser // nil: helper not running
	n       int
	pending map[int]chan ytjsReply
}

type ytjsReply struct {
	N     int    `json:"n"`
	Error string `json:"error"`
	URL   string `json:"url"`
	Mime  string `json:"mime"`
	Size  int64  `json:"size"`
	Info  *Info  `json:"info"`
}

func (b *ytjsBackend) Name() string { return "youtubei.js" }

func (b *ytjsBackend) URL(ctx context.Context, id string) (URLSource, bool, error) {
	r, err := b.call(ctx, "url", id)
	if err != nil {
		return URLSource{}, false, err
	}
	return URLSource{URL: r.URL, Mime: r.Mime, Size: r.Size}, true, nil
}

// Stream fetches the direct URL in 10 MiB ranges (like the proxy) and writes it to w.
func (b *ytjsBackend) Stream(ctx context.Context, id string, w io.Writer, progress func(float64)) (Info, error) {
	var info ytjsReply
	var infoErr error
	done := make(chan struct{})
	go func() { info, infoErr = b.call(ctx, "info", id); close(done) }()
	src, _, err := b.URL(ctx, id)
	if err != nil {
		<-done
		return Info{}, err
	}
	size := src.Size
	if size <= 0 {
		if size, err = upstreamSize(ctx, src); err != nil {
			<-done
			return Info{}, err
		}
	}
	for pos := int64(0); pos < size; {
		body, err := upstream(ctx, src, pos, min(pos+proxyChunk, size)-1)
		if err != nil {
			<-done
			return Info{}, err
		}
		n, err := io.Copy(w, body)
		body.Close()
		pos += n
		if err != nil {
			<-done
			return Info{}, err
		}
		if n == 0 {
			<-done
			return Info{}, errors.New("upstream sent nothing")
		}
		if progress != nil {
			progress(float64(pos) * 100 / float64(size))
		}
	}
	<-done
	if infoErr != nil {
		return Info{}, infoErr
	}
	if info.Info == nil {
		return Info{}, errors.New("youtubei.js: no info")
	}
	return *info.Info, nil
}

const errHelperExited = "helper exited"

// call sends one request to the helper (starting it if needed) and waits for its reply; a request the helper
// exited under (its idle exit can race a new request) is sent once more to a new helper.
func (b *ytjsBackend) call(ctx context.Context, cmd, id string) (ytjsReply, error) {
	r, err := b.call1(ctx, cmd, id)
	if err != nil && r.Error == errHelperExited {
		r, err = b.call1(ctx, cmd, id)
	}
	return r, err
}

func (b *ytjsBackend) call1(ctx context.Context, cmd, id string) (ytjsReply, error) {
	b.mu.Lock()
	if b.in == nil {
		if err := b.start(); err != nil {
			b.mu.Unlock()
			return ytjsReply{}, fmt.Errorf("youtubei.js: %v", err)
		}
	}
	b.n++
	n := b.n
	ch := make(chan ytjsReply, 1)
	b.pending[n] = ch
	line, _ := json.Marshal(map[string]any{"n": n, "cmd": cmd, "id": id})
	_, err := b.in.Write(append(line, '\n'))
	b.mu.Unlock()
	if err != nil { // the helper is gone; its reader resets b.in
		b.drop(n)
		return ytjsReply{Error: errHelperExited}, fmt.Errorf("youtubei.js: %v", err)
	}
	t := time.NewTimer(60 * time.Second)
	defer t.Stop()
	select {
	case r := <-ch:
		if r.Error != "" {
			return r, fmt.Errorf("youtubei.js: %s", r.Error)
		}
		return r, nil
	case <-ctx.Done():
		b.drop(n)
		return ytjsReply{}, ctx.Err()
	case <-t.C:
		b.drop(n)
		return ytjsReply{}, errors.New("youtubei.js: timed out")
	}
}

func (b *ytjsBackend) drop(n int) {
	b.mu.Lock()
	delete(b.pending, n)
	b.mu.Unlock()
}

// start runs the helper; b.mu is held. It exits when its stdin closes (beesonic stopped).
// It works on 2 requests at a time, which keeps it under ~200 MB.
func (b *ytjsBackend) start() error {
	c := exec.Command("node", ytjsScript)
	c.Dir = b.dir
	c.Env = b.m.env
	in, err := c.StdinPipe()
	if err != nil {
		return err
	}
	stdout, err := c.StdoutPipe()
	if err != nil {
		return err
	}
	stderr, err := c.StderrPipe()
	if err != nil {
		return err
	}
	if err := c.Start(); err != nil {
		return err
	}
	b.in, b.pending = in, map[int]chan ytjsReply{}
	logged := make(chan struct{})
	go func() {
		sc := bufio.NewScanner(stderr)
		for sc.Scan() {
			log.Printf("ytjs: %s", sc.Text())
		}
		close(logged)
	}()
	go func() {
		sc := bufio.NewScanner(stdout)
		sc.Buffer(make([]byte, 64<<10), 4<<20)
		for sc.Scan() {
			var r ytjsReply
			if json.Unmarshal(sc.Bytes(), &r) != nil {
				continue
			}
			b.mu.Lock()
			ch := b.pending[r.N]
			delete(b.pending, r.N)
			b.mu.Unlock()
			if ch != nil {
				ch <- r
			}
		}
		<-logged
		if err := c.Wait(); err != nil {
			log.Printf("ytjs: helper exited: %v", err)
		}
		b.mu.Lock()
		if b.in == in {
			b.in = nil
		}
		for n, ch := range b.pending {
			ch <- ytjsReply{N: n, Error: errHelperExited}
			delete(b.pending, n)
		}
		b.mu.Unlock()
		in.Close()
	}()
	return nil
}
