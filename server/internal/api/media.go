package api

import (
	"beesonic/internal/yt"
	"bufio"
	"bytes"
	"context"
	"crypto/sha1"
	"encoding/hex"
	"errors"
	"fmt"
	"image"
	"image/color"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"beesonic/internal/store"

	"github.com/dhowden/tag"
	xdraw "golang.org/x/image/draw"
)

func (s *Server) registerMedia() {
	s.reg("stream", func(c *Ctx, r *Response) error { return s.stream(c, false) })
	s.reg("download", func(c *Ctx, r *Response) error { return s.stream(c, true) })
	s.reg("getCoverArt", s.coverArt)
	s.registerAvatar()
	s.reg("hls", func(c *Ctx, r *Response) error { return generic("HLS is not supported") })
	s.reg("getLyrics", func(c *Ctx, r *Response) error {
		title := c.S1("title")
		if title == "" {
			return missing("title")
		}
		songs, err := s.St.FilterSongs(c.User.ID, store.SongFilter{Query: title}, 20, 0)
		if err != nil {
			return err
		}
		l := &Lyrics{Artist: c.S1("artist"), Title: title}
		var matching []*store.Song
		for _, sg := range songs {
			if a := c.S1("artist"); a == "" || strings.EqualFold(a, sg.Artist) {
				matching = append(matching, sg)
			}
		}
		show := func(sg *store.Song, lines []LyricLine) {
			var b strings.Builder
			for _, ln := range lines {
				b.WriteString(ln.Value + "\n")
			}
			l.Artist, l.Title, l.Value = sg.Artist, sg.Title, strings.TrimSpace(b.String())
		}
		found := false
		for _, sg := range matching {
			if lines, _ := loadLyrics(sg.Path); len(lines) > 0 {
				show(sg, lines)
				found = true
				break
			}
		}
		// Online only for the best match: one request, not one for each song with that title.
		if !found && len(matching) > 0 {
			if lines, _ := parseLyrics(s.onlineLyrics(matching[0])); len(lines) > 0 {
				show(matching[0], lines)
			}
		}
		r.Lyrics = l
		return nil
	})
	s.reg("getLyricsBySongId", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("id", "tr")
		if err != nil {
			return err
		}
		sg, err := s.St.Song(c.User.ID, id)
		if err != nil {
			return notFound("Song")
		}
		out := &LyricsList{}
		if lines, synced := s.songLyrics(sg); len(lines) > 0 {
			out.Structured = append(out.Structured, StructuredLyrics{DisplayArtist: sg.Artist, DisplayTitle: sg.Title,
				Lang: "xxx", Synced: synced, Line: lines})
		}
		r.LyricsList = out
		return nil
	})
}

// ---- streaming ----

var mimeByFormat = map[string]string{"mp3": "audio/mpeg", "opus": "audio/ogg", "ogg": "audio/ogg", "aac": "audio/aac", "flac": "audio/flac"}

func (s *Server) stream(c *Ctx, download bool) error {
	id, err := c.IDOf("id", "tr")
	if err != nil {
		return err
	}
	sg, err := s.St.Song(c.User.ID, id)
	if err != nil {
		return notFound("Song")
	}
	f, err := os.Open(sg.Path)
	if err != nil {
		if download {
			// A download is a complete file. Only playback may use an upstream or growing stream.
			http.NotFound(c.W, c.R)
			return errHandled
		}
		if s.YT != nil {
			prefs := s.prefs(c.User.ID)
			if prefs.NoYoutube && yt.IsPlaceholder(sg.Path) {
				return ytOff()
			}
			if s.YT.Serve(c.W, c.R, sg.Path, c.User.ID, !prefs.NoAutoDownload) {
				return errHandled
			}
		}
		if s.radioServe(c.W, c.R, sg.Path) {
			return errHandled
		}
		return notFound("File")
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return notFound("File")
	}

	format := strings.ToLower(c.S1("format"))
	maxBR := c.Int("maxBitRate", 0)
	transcode := !download && s.ffmpeg != "" && format != "raw" &&
		((format != "" && format != sg.Suffix) || (maxBR > 0 && sg.Bitrate > maxBR))
	if transcode {
		if format == "" {
			format = "mp3"
		}
		if _, ok := mimeByFormat[format]; !ok {
			transcode = false
		}
	}
	h := c.W.Header()
	if !transcode {
		h.Set("Content-Type", sg.Mime)
		if c.tag != nil && sg.Mime == "audio/mpeg" && !download {
			off := max(id3Size(f), c.audioOffset)
			if off >= fi.Size() {
				off = 0
			}
			h.Set("ETag", fmt.Sprintf(`"t%x-%x-%x"`, fi.ModTime().UnixNano(), off, len(c.tag)))
			size := int64(len(c.tag)) + fi.Size() - off
			http.ServeContent(c.W, c.R, filepath.Base(sg.Path), time.Time{}, io.NewSectionReader(tagged{c.tag, f, off}, 0, size))
			return errHandled
		}
		if download {
			h.Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, strings.ReplaceAll(filepath.Base(sg.Path), `"`, "")))
		}
		if !download {
			// Streams start at the first audio frame: an MP3's ID3 tag (YouTube songs embed the cover, up to ~2 MB)
			// would otherwise have to arrive before a browser plays anything. Players get tags and covers from the
			// API; downloads keep the whole file.
			if off := id3Size(f); off > 0 && off < fi.Size() {
				// a validator of its own, so a client never mixes these bytes with a cached copy of the whole file
				h.Set("ETag", fmt.Sprintf(`"a%x-%x"`, fi.ModTime().UnixNano(), off))
				http.ServeContent(c.W, c.R, filepath.Base(sg.Path), time.Time{}, io.NewSectionReader(f, off, fi.Size()-off))
				return errHandled
			}
		}
		http.ServeContent(c.W, c.R, filepath.Base(sg.Path), fi.ModTime(), f)
		return errHandled
	}

	select {
	case s.transSem <- struct{}{}:
		defer func() { <-s.transSem }()
	case <-c.R.Context().Done():
		return errHandled
	}
	br := maxBR
	if br <= 0 || br > 320 {
		br = 192
	}
	args := []string{"-v", "error", "-nostdin"}
	if t := c.Int("timeOffset", 0); t > 0 {
		args = append(args, "-ss", strconv.Itoa(t))
	}
	args = append(args, "-i", sg.Path, "-map", "0:a:0", "-vn", "-b:a", strconv.Itoa(br)+"k")
	switch format {
	case "mp3":
		args = append(args, "-c:a", "libmp3lame", "-f", "mp3")
	case "opus", "ogg":
		args = append(args, "-c:a", "libopus", "-f", "ogg")
	case "aac":
		args = append(args, "-c:a", "aac", "-f", "adts")
	case "flac":
		args = []string{"-v", "error", "-nostdin", "-i", sg.Path, "-map", "0:a:0", "-vn", "-c:a", "flac", "-f", "flac"}
	}
	args = append(args, "-")
	ctx, cancel := context.WithCancel(c.R.Context())
	defer cancel()
	cmd := exec.CommandContext(ctx, s.ffmpeg, args...)
	out, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	if err := cmd.Start(); err != nil {
		return err
	}
	h.Set("Content-Type", mimeByFormat[format])
	h.Set("Cache-Control", "no-store")
	bw := bufio.NewWriterSize(c.W, 32<<10)
	_, _ = io.Copy(bw, out)
	_ = bw.Flush()
	_ = cmd.Wait()
	return errHandled
}

// ---- lyrics ----

var lrcTime = regexp.MustCompile(`\[(\d+):(\d+)(?:[.:](\d+))?\]`)

func loadLyrics(songPath string) ([]LyricLine, bool) {
	base := strings.TrimSuffix(songPath, filepath.Ext(songPath))
	var text string
	for _, ext := range []string{".lrc", ".txt"} {
		if b, err := os.ReadFile(base + ext); err == nil && len(b) < 1<<20 {
			text = string(b)
			break
		}
	}
	if text == "" {
		if f, err := os.Open(songPath); err == nil {
			if md, err := tag.ReadFrom(f); err == nil {
				text = md.Lyrics()
			}
			f.Close()
		}
	}
	return parseLyrics(text)
}

// parseLyrics reads lyrics text: timed (LRC) lines, sorted, and true; or plain lines and false.
func parseLyrics(text string) ([]LyricLine, bool) {
	if text == "" {
		return nil, false
	}
	var lines []LyricLine
	synced := false
	for _, ln := range strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n") {
		ms := lrcTime.FindAllStringSubmatchIndex(ln, -1)
		if len(ms) == 0 {
			if t := strings.TrimSpace(ln); t != "" && !strings.HasPrefix(t, "[") {
				lines = append(lines, LyricLine{Value: t})
			}
			continue
		}
		synced = true
		body := strings.TrimSpace(ln[ms[len(ms)-1][1]:])
		for _, m := range ms {
			mm, _ := strconv.Atoi(ln[m[2]:m[3]])
			ss, _ := strconv.Atoi(ln[m[4]:m[5]])
			frac := 0
			if m[6] >= 0 {
				f := ln[m[6]:m[7]]
				frac, _ = strconv.Atoi((f + "00")[:3])
			}
			start := int64(mm*60000 + ss*1000 + frac)
			lines = append(lines, LyricLine{Start: &start, Value: body})
		}
	}
	if synced {
		var sy []LyricLine
		for _, l := range lines {
			if l.Start != nil {
				sy = append(sy, l)
			}
		}
		sortLines(sy)
		return sy, true
	}
	return lines, false
}

func sortLines(l []LyricLine) {
	for i := 1; i < len(l); i++ {
		for j := i; j > 0 && *l[j].Start < *l[j-1].Start; j-- {
			l[j], l[j-1] = l[j-1], l[j]
		}
	}
}

// ---- cover art ----

type artSrc struct {
	path     string
	embedded bool
}

func (s *Server) resolveCover(uid int64, kind string, id int64) (artSrc, bool) {
	albumSrc := func(a *store.Album) (artSrc, bool) {
		if a.CoverPath != "" {
			return artSrc{path: a.CoverPath}, true
		}
		if a.CoverSong > 0 {
			if p, err := s.St.SongPath(a.CoverSong); err == nil {
				return artSrc{path: p, embedded: true}, true
			}
		}
		return artSrc{}, false
	}
	switch kind {
	case "tr":
		sg, err := s.St.Song(uid, id)
		if err != nil {
			return artSrc{}, false
		}
		if sg.HasArt {
			return artSrc{path: sg.Path, embedded: true}, true
		}
		if a, err := s.St.Album(uid, sg.AlbumID); err == nil {
			return albumSrc(a)
		}
	case "al":
		if a, err := s.St.Album(uid, id); err == nil {
			return albumSrc(a)
		}
	case "ar":
		albums, _ := s.St.AlbumsByArtist(uid, id)
		for _, a := range albums {
			if src, ok := albumSrc(a); ok {
				return src, true
			}
		}
	case "fo":
		songs, _ := s.St.SongsByFolder(uid, id)
		if len(songs) > 0 {
			return s.resolveCover(uid, "al", songs[0].AlbumID)
		}
	case "pl":
		songs, _ := s.St.PlaylistSongs(uid, id)
		for _, sg := range songs {
			if src, ok := s.resolveCover(uid, "tr", sg.ID); ok {
				return src, true
			}
		}
	}
	return artSrc{}, false
}

func (s *Server) coverArt(c *Ctx, _ *Response) error {
	v, err := c.Need("id")
	if err != nil {
		return err
	}
	kind, id, ok := parseID(v)
	if !ok {
		return notFound("Cover art")
	}
	if kind == "" {
		kind = "al"
	}
	if kind == "pl" {
		if done, err := s.playlistCover(c, id); done || err != nil {
			if err != nil {
				return err
			}
			return errHandled
		}
	}
	if kind == "tr" {
		if done := s.radioCover(c, id); done {
			return errHandled
		}
	}
	if kind == "tr" && s.YT != nil {
		if u := s.YT.CoverURL(s.St.SongPathByID(id)); u != "" && s.proxyImage(c, u) {
			return errHandled
		}
	}
	src, ok := s.resolveCover(c.User.ID, kind, id)
	if !ok {
		return notFound("Cover art")
	}
	fi, err := os.Stat(src.path)
	if err != nil {
		return notFound("Cover art")
	}
	// Covers are cut once into a few fixed sizes and kept on disk: the image is read from the file (an MP3's tag can
	// hold a 2 MB PNG) only the first time. A request gets the smallest size at least as big as it asked for.
	size := coverSize(c.Int("size", 0))
	sum := sha1.Sum([]byte(fmt.Sprintf("%s|%d|%v", src.path, fi.ModTime().UnixNano(), src.embedded)))
	key := hex.EncodeToString(sum[:8])
	h := c.W.Header()
	h.Set("Cache-Control", "private, max-age=2592000")
	h.Set("ETag", `"`+key+strconv.Itoa(size)+`"`)
	if c.R.Header.Get("If-None-Match") == h.Get("ETag") {
		c.W.WriteHeader(http.StatusNotModified)
		return errHandled
	}
	cachePath := func(n int) string { return filepath.Join(s.CacheDir, "art", key[:2], fmt.Sprintf("%s_%d.jpg", key, n)) }
	serve := func() bool {
		f, err := os.Open(cachePath(size))
		if err != nil {
			return false
		}
		defer f.Close()
		h.Set("Content-Type", "image/jpeg")
		http.ServeContent(c.W, c.R, "", fi.ModTime(), f)
		return true
	}
	if serve() {
		return errHandled
	}
	select {
	case s.artSem <- struct{}{}:
		defer func() { <-s.artSem }()
	case <-c.R.Context().Done():
		return errHandled
	}
	if serve() { // made by another request meanwhile
		return errHandled
	}
	data, err := readArt(src)
	if err != nil || len(data) == 0 {
		return notFound("Cover art")
	}
	cuts, err := cutCover(data)
	if err != nil {
		h.Set("Content-Type", http.DetectContentType(data)) // an image Go cannot decode: as it is
		_, _ = c.W.Write(data)
		return errHandled
	}
	for n, b := range cuts {
		cp := cachePath(n)
		if os.MkdirAll(filepath.Dir(cp), 0o755) == nil {
			tmp := cp + ".tmp"
			if os.WriteFile(tmp, b, 0o644) == nil && os.Rename(tmp, cp) != nil {
				os.Remove(tmp)
			}
		}
	}
	h.Set("Content-Type", "image/jpeg")
	_, _ = c.W.Write(cuts[size])
	return errHandled
}

// coverSizes are the sizes covers are cut to (longest side, pixels); no size asked means the largest.
var coverSizes = []int{64, 128, 256, 512, 768, 1024}

func coverSize(asked int) int {
	for _, n := range coverSizes {
		if asked > 0 && asked <= n {
			return n
		}
	}
	return coverSizes[len(coverSizes)-1]
}

// cutCover decodes an image once and makes a JPEG for every cover size, scaled with Catmull-Rom (never upscaled:
// sizes above the original get the original's size).
func cutCover(data []byte) (map[int][]byte, error) {
	cfg, _, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil {
		return nil, err
	}
	if cfg.Width*cfg.Height > 25_000_000 {
		return nil, errors.New("image too large")
	}
	img, _, err := image.Decode(bytes.NewReader(data))
	if err != nil {
		return nil, err
	}
	b := img.Bounds()
	sw, sh := b.Dx(), b.Dy()
	out := map[int][]byte{}
	var prev []byte
	for _, n := range coverSizes {
		dw, dh := sw, sh
		if sw > n || sh > n {
			if sw >= sh {
				dw, dh = n, max(sh*n/sw, 1)
			} else {
				dw, dh = max(sw*n/sh, 1), n
			}
		} else if prev != nil { // the original fits: same image as the size before
			out[n] = prev
			continue
		}
		dst := image.NewRGBA(image.Rect(0, 0, dw, dh))
		xdraw.Draw(dst, dst.Bounds(), image.NewUniform(color.Black), image.Point{}, xdraw.Src) // transparent -> black
		xdraw.CatmullRom.Scale(dst, dst.Bounds(), img, b, xdraw.Over, nil)
		var buf bytes.Buffer
		if err := jpeg.Encode(&buf, dst, &jpeg.Options{Quality: 85}); err != nil {
			return nil, err
		}
		out[n] = buf.Bytes()
		if dw == sw && dh == sh {
			prev = out[n]
		}
	}
	return out, nil
}

func readArt(src artSrc) ([]byte, error) {
	if !src.embedded {
		fi, err := os.Stat(src.path)
		if err != nil || fi.Size() > 32<<20 {
			return nil, os.ErrInvalid
		}
		return os.ReadFile(src.path)
	}
	f, err := os.Open(src.path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	md, err := tag.ReadFrom(f)
	if err != nil {
		return nil, err
	}
	if p := md.Picture(); p != nil {
		return p.Data, nil
	}
	return nil, os.ErrNotExist
}

var _ = time.Now

var thumbCache = struct {
	sync.Mutex
	m map[string][2]any
}{m: map[string][2]any{}}

// proxyImage serves a remote thumbnail (YouTube cover of a song that is still downloading), cached in memory.
func (s *Server) proxyImage(c *Ctx, u string) bool {
	return s.proxyImageCC(c, u, "private, max-age=300")
}

// proxyImageCC is proxyImage with its own Cache-Control (radio songs reuse ids, so their logos must not be cached).
func (s *Server) proxyImageCC(c *Ctx, u, cc string) bool {
	thumbCache.Lock()
	e, ok := thumbCache.m[u]
	thumbCache.Unlock()
	if !ok {
		req, _ := http.NewRequestWithContext(c.R.Context(), "GET", u, nil)
		resp, err := radioHTTP.Do(req)
		if err != nil || resp.StatusCode != 200 {
			return false
		}
		defer resp.Body.Close()
		b, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
		if err != nil || len(b) == 0 {
			return false
		}
		e = [2]any{b, resp.Header.Get("Content-Type")}
		thumbCache.Lock()
		if len(thumbCache.m) > 300 {
			thumbCache.m = map[string][2]any{}
		}
		thumbCache.m[u] = e
		thumbCache.Unlock()
	}
	ct, _ := e[1].(string)
	if ct == "" {
		ct = "image/jpeg"
	}
	c.W.Header().Set("Content-Type", ct)
	c.W.Header().Set("Cache-Control", cc)
	_, _ = c.W.Write(e[0].([]byte))
	return true
}

// id3Size is the length of the ID3v2 tag at the start of a file (0 if there is none).
func id3Size(f io.ReaderAt) int64 {
	var b [10]byte
	if _, err := f.ReadAt(b[:], 0); err != nil || string(b[:3]) != "ID3" || b[3] == 0xff || b[4] == 0xff {
		return 0
	}
	for _, v := range b[6:10] {
		if v&0x80 != 0 { // not a syncsafe size: not a tag
			return 0
		}
	}
	n := (int64(b[6])<<21 | int64(b[7])<<14 | int64(b[8])<<7 | int64(b[9])) + 10
	if b[5]&0x10 != 0 { // footer present
		n += 10
	}
	return n
}
