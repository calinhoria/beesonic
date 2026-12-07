package yt

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// ParseID takes a video id or any usual YouTube link (watch?v=, youtu.be/, /shorts/, /embed/, /live/, music.youtube.com).
func ParseID(s string) string {
	s = strings.TrimSpace(s)
	if idRe.MatchString(s) {
		return s
	}
	if m := linkRe.FindStringSubmatch(s); m != nil {
		return m[1]
	}
	return ""
}

var linkRe = regexp.MustCompile(`(?:[?&]v=|youtu\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})(?:[^A-Za-z0-9_-]|$)`)

// StreamTo sends a video's audio through a backend ("" = the active one) without saving anything: a direct URL is
// proxied with Range support (seekable), otherwise the backend's stream is relayed as it arrives. An error means
// nothing was written yet.
func (m *Manager) StreamTo(w http.ResponseWriter, r *http.Request, id, backend string) error {
	b := m.Backend(backend)
	if b == nil {
		return errors.New("no YouTube backend is available")
	}
	if backend != "" && b.Name() != backend {
		return fmt.Errorf("unknown backend %q", backend)
	}
	src, ok, err := b.URL(r.Context(), id)
	if err != nil {
		return err
	}
	if ok {
		if started, err := proxy(w, r, src); !started {
			return err
		}
		return nil
	}
	sw := &sniffWriter{w: w}
	if _, err := b.Stream(r.Context(), id, sw, nil); err != nil && !sw.started {
		return err
	}
	return nil
}

// directURL is the active backend's direct URL for a video, cached for 30 minutes (players re-request on every seek).
func (m *Manager) directURL(ctx context.Context, id string) (URLSource, bool) {
	b := m.Backend("")
	if b == nil {
		return URLSource{}, false
	}
	key := b.Name() + ":" + id
	m.mu.Lock()
	if c, ok := m.urls[key]; ok && time.Since(c.at) < 30*time.Minute {
		m.mu.Unlock()
		return c.src, true
	}
	m.mu.Unlock()
	src, ok, err := b.URL(ctx, id)
	if err != nil || !ok {
		return URLSource{}, false
	}
	m.mu.Lock()
	if m.urls == nil {
		m.urls = map[string]cachedURL{}
	}
	m.urls[key] = cachedURL{src, time.Now()}
	m.mu.Unlock()
	return src, true
}

type cachedURL struct {
	src URLSource
	at  time.Time
}

const proxyChunk = 10 << 20 // like yt-dlp's http_chunk_size for YouTube

// proxy serves a direct audio URL honouring the client's Range, fetching it upstream in 10 MiB ranges.
// started reports whether a response was begun (after that, errors can only cut the stream).
func proxy(w http.ResponseWriter, r *http.Request, src URLSource) (started bool, err error) {
	size := src.Size
	if size <= 0 {
		if size, err = upstreamSize(r.Context(), src); err != nil {
			return false, err
		}
	}
	start, end := int64(0), size-1
	partial := false
	if rg := r.Header.Get("Range"); strings.HasPrefix(rg, "bytes=") {
		a, b, _ := strings.Cut(strings.TrimPrefix(rg, "bytes="), "-")
		if v, err := strconv.ParseInt(a, 10, 64); err == nil && v < size {
			start, partial = v, true
		}
		if v, err := strconv.ParseInt(b, 10, 64); err == nil && v >= start && v < size {
			end, partial = v, true
		}
	}
	// fetch the first piece before answering, so a refused URL can still fall back
	first, err := upstream(r.Context(), src, start, min(start+proxyChunk, end+1)-1)
	if err != nil {
		return false, err
	}
	defer first.Close()
	h := w.Header()
	mime := src.Mime
	if mime == "" {
		mime = "audio/mp4"
	}
	h.Set("Content-Type", mime)
	h.Set("Accept-Ranges", "bytes")
	h.Set("Cache-Control", "no-store")
	h.Set("Content-Length", strconv.FormatInt(end-start+1, 10))
	if partial {
		h.Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, size))
		w.WriteHeader(http.StatusPartialContent)
	} else {
		w.WriteHeader(http.StatusOK)
	}
	body := first
	for pos := start; pos <= end; {
		n, err := io.Copy(w, body)
		body.Close()
		if err != nil {
			return true, err
		}
		pos += n
		if pos > end {
			break
		}
		if n == 0 {
			return true, errors.New("upstream sent nothing")
		}
		if body, err = upstream(r.Context(), src, pos, min(pos+proxyChunk, end+1)-1); err != nil {
			return true, err
		}
	}
	return true, nil
}

func upstream(ctx context.Context, src URLSource, from, to int64) (io.ReadCloser, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, src.URL, nil)
	if err != nil {
		return nil, err
	}
	for k, v := range src.Headers {
		req.Header.Set(k, v)
	}
	req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", from, to))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode != http.StatusPartialContent && resp.StatusCode != http.StatusOK {
		resp.Body.Close()
		return nil, fmt.Errorf("upstream: %s", resp.Status)
	}
	return resp.Body, nil
}

// upstreamSize asks for one byte to learn the total size from Content-Range.
func upstreamSize(ctx context.Context, src URLSource) (int64, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, src.URL, nil)
	if err != nil {
		return 0, err
	}
	for k, v := range src.Headers {
		req.Header.Set(k, v)
	}
	req.Header.Set("Range", "bytes=0-0")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return 0, err
	}
	resp.Body.Close()
	if _, total, ok := strings.Cut(resp.Header.Get("Content-Range"), "/"); ok {
		if n, err := strconv.ParseInt(total, 10, 64); err == nil {
			return n, nil
		}
	}
	return 0, fmt.Errorf("upstream: %s, size unknown", resp.Status)
}

// sniffWriter sets the Content-Type from the first bytes and flushes as data comes in.
type sniffWriter struct {
	w       http.ResponseWriter
	started bool
}

func (s *sniffWriter) Write(p []byte) (int, error) {
	if !s.started {
		s.started = true
		s.w.Header().Set("Content-Type", sniffBytes(p))
		s.w.Header().Set("Cache-Control", "no-store")
		s.w.WriteHeader(http.StatusOK)
	}
	n, err := s.w.Write(p)
	if f, ok := s.w.(http.Flusher); ok {
		f.Flush()
	}
	return n, err
}

// sniffBytes names the container from the first bytes (yt-dlp's HLS audio is raw ADTS AAC).
func sniffBytes(b []byte) string {
	switch {
	case len(b) >= 8 && string(b[4:8]) == "ftyp":
		return "audio/mp4"
	case len(b) >= 4 && b[0] == 0x1A && b[1] == 0x45 && b[2] == 0xDF && b[3] == 0xA3:
		return "audio/webm"
	}
	return "audio/aac"
}
