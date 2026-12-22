package api

import (
	"bytes"
	"crypto/sha1"
	"encoding/hex"
	"fmt"
	"image"
	"image/color"
	"image/draw"
	"image/jpeg"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
)

// playlistCover builds (and disk-caches) a 2x2 collage from the covers of a playlist's first songs.
// It reports handled=false when fewer than two distinct covers exist, so the caller falls back to a single cover.
func (s *Server) playlistCover(c *Ctx, id int64) (handled bool, err error) {
	songs, _ := s.St.PlaylistSongs(c.User.ID, id)
	var srcs []artSrc
	seen := map[string]bool{}
	for i, sg := range songs {
		if i >= 60 || len(srcs) == 4 {
			break
		}
		src, ok := s.resolveCover(c.User.ID, "tr", sg.ID)
		if !ok {
			continue
		}
		k := src.path
		if src.embedded {
			k = "e:" + k
		}
		if seen[k] {
			continue
		}
		seen[k] = true
		srcs = append(srcs, src)
	}
	if len(srcs) < 2 {
		return false, nil
	}
	// 2 covers: a b / b a   3 covers: a b / c a   4 covers: a b / c d
	switch len(srcs) {
	case 2:
		srcs = append(srcs, srcs[1], srcs[0])
	case 3:
		srcs = append(srcs, srcs[0])
	}
	size := clamp(c.Int("size", 0), 0, 2000)
	if size == 0 {
		size = 600
	}
	h := sha1.New()
	for _, sr := range srcs {
		mt := int64(0)
		if fi, err := os.Stat(sr.path); err == nil {
			mt = fi.ModTime().UnixNano()
		}
		fmt.Fprintf(h, "%s|%d|%v;", sr.path, mt, sr.embedded)
	}
	key := hex.EncodeToString(h.Sum(nil)[:8])
	hd := c.W.Header()
	hd.Set("Cache-Control", "private, max-age=86400")
	etag := `"pl` + key + strconv.Itoa(size) + `"`
	hd.Set("ETag", etag)
	if c.R.Header.Get("If-None-Match") == etag {
		c.W.WriteHeader(http.StatusNotModified)
		return true, nil
	}
	cp := filepath.Join(s.CacheDir, "art", "pl", fmt.Sprintf("%s_%d.jpg", key, size))
	if b, err := os.ReadFile(cp); err == nil && len(b) > 0 { // empty: the power or the disk went while it was saved
		hd.Set("Content-Type", "image/jpeg")
		_, _ = c.W.Write(b)
		return true, nil
	}
	select {
	case s.artSem <- struct{}{}:
		defer func() { <-s.artSem }()
	case <-c.R.Context().Done():
		return true, nil
	}
	tile := size / 2
	dst := image.NewRGBA(image.Rect(0, 0, tile*2, tile*2))
	draw.Draw(dst, dst.Bounds(), image.NewUniform(color.RGBA{24, 24, 27, 255}), image.Point{}, draw.Src)
	cache := map[string]*image.RGBA{}
	for i, sr := range srcs {
		t := cache[sr.path]
		if t == nil {
			data, err := readArt(sr)
			if err != nil {
				continue
			}
			t = squareTile(data, tile)
			cache[sr.path] = t
		}
		if t != nil {
			draw.Draw(dst, image.Rect((i%2)*tile, (i/2)*tile, (i%2+1)*tile, (i/2+1)*tile), t, image.Point{}, draw.Src)
		}
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, dst, &jpeg.Options{Quality: 82}); err != nil {
		return false, nil
	}
	if os.MkdirAll(filepath.Dir(cp), 0o755) == nil {
		tmp := cp + ".tmp"
		if os.WriteFile(tmp, buf.Bytes(), 0o644) == nil && os.Rename(tmp, cp) != nil {
			os.Remove(tmp)
		}
	}
	hd.Set("Content-Type", "image/jpeg")
	_, _ = c.W.Write(buf.Bytes())
	return true, nil
}

// squareTile center-crops to a square and scales it to n×n (box sampling).
func squareTile(data []byte, n int) *image.RGBA {
	cfg, _, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil || cfg.Width*cfg.Height > 25_000_000 || n < 1 {
		return nil
	}
	img, _, err := image.Decode(bytes.NewReader(data))
	if err != nil {
		return nil
	}
	b := img.Bounds()
	side := min(b.Dx(), b.Dy())
	ox, oy := b.Min.X+(b.Dx()-side)/2, b.Min.Y+(b.Dy()-side)/2
	out := image.NewRGBA(image.Rect(0, 0, n, n))
	for y := 0; y < n; y++ {
		y0, y1 := oy+y*side/n, oy+(y+1)*side/n
		if y1 <= y0 {
			y1 = y0 + 1
		}
		for x := 0; x < n; x++ {
			x0, x1 := ox+x*side/n, ox+(x+1)*side/n
			if x1 <= x0 {
				x1 = x0 + 1
			}
			sy, sx := max((y1-y0)/3, 1), max((x1-x0)/3, 1)
			var r, g, bl, cnt uint64
			for yy := y0; yy < y1; yy += sy {
				for xx := x0; xx < x1; xx += sx {
					cr, cg, cb, _ := img.At(xx, yy).RGBA()
					r, g, bl, cnt = r+uint64(cr), g+uint64(cg), bl+uint64(cb), cnt+1
				}
			}
			out.SetRGBA(x, y, color.RGBA{uint8(r / cnt >> 8), uint8(g / cnt >> 8), uint8(bl / cnt >> 8), 255})
		}
	}
	return out
}
