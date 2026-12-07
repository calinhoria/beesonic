package yt

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
)

// A Backend fetches the audio of one YouTube video, as YouTube serves it (no conversion). Backends are swappable so
// different approaches can be tried; the active one is a server setting. Saving to the library (MP3, tags, cover,
// file name) is the same for every backend: see save.
type Backend interface {
	Name() string
	// Stream writes the audio to w and returns the video's metadata. progress gets 0..100 when known.
	Stream(ctx context.Context, id string, w io.Writer, progress func(float64)) (Info, error)
	// URL resolves a direct audio URL that can be proxied with Range requests (seeking). ok is false when the
	// backend cannot do that; callers then use Stream.
	URL(ctx context.Context, id string) (src URLSource, ok bool, err error)
}

// Info is what the library file is tagged with (the field names of yt-dlp's info JSON).
type Info struct {
	Title       string   `json:"title"`
	Uploader    string   `json:"uploader"`
	UploadDate  string   `json:"upload_date"` // YYYYMMDD
	Description string   `json:"description"`
	Categories  []string `json:"categories"`
	Thumbnail   string   `json:"thumbnail"`
	Duration    float64  `json:"duration"`
}

// URLSource is a direct audio URL.
type URLSource struct {
	URL     string            `json:"url"`
	Mime    string            `json:"mime"`
	Size    int64             `json:"size"`
	Headers map[string]string `json:"headers"`
}

const backendKey = "yt_backend"

func watchURL(id string) string { return "https://www.youtube.com/watch?v=" + id }

// ---- yt-dlp ----

type ytdlpBackend struct{ m *Manager }

func (b ytdlpBackend) Name() string { return "yt-dlp" }

func (b ytdlpBackend) URL(context.Context, string) (URLSource, bool, error) {
	return URLSource{}, false, nil
}

// Stream runs yt-dlp with the audio written to stdout; a bot check is retried once with the cookies file.
func (b ytdlpBackend) Stream(ctx context.Context, id string, w io.Writer, progress func(float64)) (Info, error) {
	cw := &countWriter{w: w}
	info, err := b.run(ctx, id, cw, progress, false)
	if err != nil && ctx.Err() == nil && cw.n == 0 && isBotCheck(err.Error()) {
		if ck := filepath.Join(filepath.Dir(b.m.work), "yt-cookies.txt"); fileExists(ck) {
			info, err = b.run(ctx, id, cw, progress, true)
		}
	}
	return info, err
}

func (b ytdlpBackend) run(ctx context.Context, id string, w io.Writer, progress func(float64), cookies bool) (Info, error) {
	dir, err := os.MkdirTemp(b.m.work, "ytdlp-")
	if err != nil {
		return Info{}, err
	}
	defer os.RemoveAll(dir)
	infoPath := filepath.Join(dir, "info.json")
	args := []string{"--no-warnings", "--newline", "--concurrent-fragments", "5", "--no-playlist",
		"-f", "234/139/140/bestaudio", "-o", "-", "--print-to-file", "%()j", infoPath, "--no-simulate"}
	if cfg := os.Getenv("BEESONIC_YT_CONFIG"); cfg != "" {
		args = append([]string{"--config-locations", cfg}, args...)
	}
	if cookies {
		if c, err := os.ReadFile(filepath.Join(filepath.Dir(b.m.work), "yt-cookies.txt")); err == nil {
			ck := filepath.Join(dir, "cookies.txt")
			_ = os.WriteFile(ck, c, 0o600)
			args = append(args, "--cookies", ck)
		}
	}
	args = append(args, watchURL(id))
	c := b.m.cmd(ctx, b.m.bin, args...)
	c.Dir = dir
	c.Stdout = w
	errText, err := runWithProgress(c, progress)
	if err != nil {
		return Info{}, fmt.Errorf("yt-dlp: %s", errText)
	}
	var info Info
	raw, err := os.ReadFile(infoPath)
	if err == nil {
		err = json.Unmarshal(raw, &info)
	}
	return info, err
}

// ---- script backends (python): "<script> stream|url <id> <info.json>" ----
//
//	stream: audio bytes on stdout, "progress <0..100>" lines on stderr
//	url:    {"url","mime","size","headers"} on stdout
//	both write the video's metadata (Info) to <info.json>; exit code 3 from url means "not supported".

type scriptBackend struct {
	m      *Manager
	name   string
	script string
}

func (b scriptBackend) Name() string { return b.name }

func (b scriptBackend) Stream(ctx context.Context, id string, w io.Writer, progress func(float64)) (Info, error) {
	dir, err := os.MkdirTemp(b.m.work, b.name+"-")
	if err != nil {
		return Info{}, err
	}
	defer os.RemoveAll(dir)
	infoPath := filepath.Join(dir, "info.json")
	c := b.m.cmd(ctx, python, b.script, "stream", id, infoPath)
	c.Stdout = w
	if errText, err := runWithProgress(c, progress); err != nil {
		return Info{}, fmt.Errorf("%s: %s", b.name, lastPart(errText))
	}
	var info Info
	raw, err := os.ReadFile(infoPath)
	if err == nil {
		err = json.Unmarshal(raw, &info)
	}
	return info, err
}

func (b scriptBackend) URL(ctx context.Context, id string) (URLSource, bool, error) {
	dir, err := os.MkdirTemp(b.m.work, b.name+"-")
	if err != nil {
		return URLSource{}, false, err
	}
	defer os.RemoveAll(dir)
	var out, errb bytes.Buffer
	c := b.m.cmd(ctx, python, b.script, "url", id, filepath.Join(dir, "info.json"))
	c.Stdout, c.Stderr = &out, &errb
	if err := c.Run(); err != nil {
		var ee *exec.ExitError
		if errors.As(err, &ee) && ee.ExitCode() == 3 {
			return URLSource{}, false, nil
		}
		return URLSource{}, false, fmt.Errorf("%s: %s", b.name, lastLines(errb.String(), 1))
	}
	var src URLSource
	if err := json.Unmarshal(out.Bytes(), &src); err != nil || src.URL == "" {
		return URLSource{}, false, fmt.Errorf("%s: no url", b.name)
	}
	return src, true, nil
}

// runWithProgress runs a command, turning yt-dlp "[download] 42.1%" or "progress 42.1" lines on stderr into
// progress calls, and returns the last stderr lines when it fails.
func runWithProgress(c *exec.Cmd, progress func(float64)) (string, error) {
	stderr, err := c.StderrPipe()
	if err != nil {
		return "", err
	}
	if err := c.Start(); err != nil {
		return err.Error(), err
	}
	var lines []string
	sc := bufio.NewScanner(stderr)
	for sc.Scan() {
		ln := sc.Text()
		var v string
		if mm := pctRe.FindStringSubmatch(ln); mm != nil {
			v = mm[1]
		} else if rest, ok := strings.CutPrefix(ln, "progress "); ok {
			v = rest
		} else {
			lines = append(lines, ln)
			if len(lines) > 20 {
				lines = lines[1:]
			}
			continue
		}
		if p, err := strconv.ParseFloat(strings.TrimSpace(v), 64); err == nil && progress != nil {
			progress(p)
		}
	}
	err = c.Wait()
	return lastLines(strings.Join(lines, "\n"), 3), err
}

// lastPart is the last of lastLines' " | "-joined lines: a python traceback's actual error.
func lastPart(s string) string {
	if i := strings.LastIndex(s, " | "); i >= 0 {
		return s[i+3:]
	}
	return s
}

type countWriter struct {
	w io.Writer
	n int64
}

func (c *countWriter) Write(p []byte) (int, error) {
	n, err := c.w.Write(p)
	c.n += int64(n)
	return n, err
}

// ---- registry ----

type backends struct {
	once sync.Once
	list []Backend
}

// Backends lists the backends usable on this server (yt-dlp if installed, script backends whose module imports,
// youtubei.js when its node packages are installed).
func (m *Manager) Backends() []Backend {
	m.bk.once.Do(func() {
		if m.bin != "" {
			m.bk.list = append(m.bk.list, ytdlpBackend{m})
		}
		for _, s := range scriptBackends {
			path := filepath.Join(m.work, s.file)
			if m.cmd(context.Background(), python, "-c", "import "+s.module).Run() == nil {
				m.bk.list = append(m.bk.list, scriptBackend{m: m, name: s.name, script: path})
			}
		}
		if b := m.newYtjsBackend(); b != nil {
			m.bk.list = append(m.bk.list, b)
		}
	})
	return m.bk.list
}

// Backend returns a backend by name, else the active one (setting), else the first available.
func (m *Manager) Backend(name string) Backend {
	all := m.Backends()
	if name == "" {
		name = m.st.Setting(backendKey)
	}
	for _, b := range all {
		if b.Name() == name {
			return b
		}
	}
	if len(all) > 0 {
		return all[0]
	}
	return nil
}

// SetBackend makes a backend the active one.
func (m *Manager) SetBackend(name string) error {
	for _, b := range m.Backends() {
		if b.Name() == name {
			return m.st.SetSetting(backendKey, name)
		}
	}
	return fmt.Errorf("unknown backend %q", name)
}

// ActiveBackend is the name of the backend downloads and playback use.
func (m *Manager) ActiveBackend() string {
	if b := m.Backend(""); b != nil {
		return b.Name()
	}
	return ""
}
