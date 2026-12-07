package api

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Saved radio stations: added from Now Playing, edited (name, stream url, logo, website) on web and Android.

func (s *Server) radioLogoDir() string { return filepath.Join(filepath.Dir(s.CacheDir), "radio-logos") }

func (s *Server) radioAPI() {
	go s.localizeRadioLogos()
	s.reg("radioPopular", func(c *Ctx, r *Response) error {
		hs := s.RadioPopular(c.R.Context())
		if hs == nil {
			hs = []RadioHit{}
		}
		r.Ext = map[string]any{"stations": hs}
		return nil
	})
	s.reg("radioInfo", func(c *Ctx, r *Response) error {
		info := s.RadioInfo(songID(c.S1("songId")))
		if info == nil {
			return &apiErr{70, "This song is not a radio station"}
		}
		r.Ext = info
		return nil
	})
	s.reg("radioAdd", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		id, err := s.RadioAdd(songID(c.S1("songId")))
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"id": id}
		return nil
	})
	s.reg("radioAddStation", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		id, err := c.Need("id")
		if err != nil {
			return err
		}
		rid, err := s.RadioAddStation(id)
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"id": rid}
		return nil
	})
	s.reg("radioGet", func(c *Ctx, r *Response) error {
		st, err := s.St.Radio(c.I64("id"))
		if err != nil {
			return notFound("Radio station")
		}
		r.Ext = map[string]any{"id": st.ID, "name": st.Name, "url": st.URL, "cover": st.Cover, "homepage": st.HomePage}
		return nil
	})
	s.reg("radioSave", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		name, err := c.Need("name")
		if err != nil {
			return err
		}
		u, err := c.Need("url")
		if err != nil {
			return err
		}
		if !strings.HasPrefix(u, "http://") && !strings.HasPrefix(u, "https://") {
			return &apiErr{0, "The stream url must start with http:// or https://"}
		}
		id, err := s.saveRadio(c.I64("id"), strings.TrimSpace(name), strings.TrimSpace(u), strings.TrimSpace(c.S1("homepage")), strings.TrimSpace(c.S1("cover")))
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"id": id}
		return nil
	})
	s.reg("radioDelete", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		id := c.I64("id")
		_ = os.Remove(filepath.Join(s.radioLogoDir(), strconv.FormatInt(id, 10)))
		return s.St.DeleteRadio(id)
	})
	// radioLogo: multipart upload ("file") of a logo image for station "id"; the cover then points at /radio-logo/<id>.
	s.reg("radioLogo", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		if err := c.R.ParseMultipartForm(8 << 20); err != nil {
			return &apiErr{0, "Send the image as multipart form data (max 8 MB)"}
		}
		id, _ := strconv.ParseInt(c.R.FormValue("id"), 10, 64)
		if _, err := s.St.Radio(id); err != nil {
			return notFound("Radio station")
		}
		f, _, err := c.R.FormFile("file")
		if err != nil {
			return missing("file")
		}
		defer f.Close()
		b, err := io.ReadAll(io.LimitReader(f, 8<<20))
		if err != nil {
			return err
		}
		if !strings.HasPrefix(http.DetectContentType(b), "image/") {
			return &apiErr{0, "That file is not an image"}
		}
		if err := os.MkdirAll(s.radioLogoDir(), 0o755); err != nil {
			return err
		}
		if err := os.WriteFile(filepath.Join(s.radioLogoDir(), strconv.FormatInt(id, 10)), b, 0o644); err != nil {
			return err
		}
		cover := fmt.Sprintf("/radio-logo/%d?v=%d", id, time.Now().Unix())
		if err := s.St.SetRadioCover(id, cover); err != nil {
			return err
		}
		r.Ext = map[string]any{"cover": cover}
		return nil
	})
}

func songID(v string) int64 {
	n, _ := strconv.ParseInt(strings.TrimPrefix(v, "tr_"), 10, 64)
	return n
}

// ServeRadioLogo serves uploaded station logos at /radio-logo/<id> (public, like any logo).
func (s *Server) ServeRadioLogo(w http.ResponseWriter, r *http.Request) {
	id, err := strconv.ParseInt(strings.TrimPrefix(r.URL.Path, "/radio-logo/"), 10, 64)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	b, err := os.ReadFile(filepath.Join(s.radioLogoDir(), strconv.FormatInt(id, 10)))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", http.DetectContentType(b))
	w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
	http.ServeContent(w, r, "", time.Time{}, bytes.NewReader(b))
}

// radioCover serves the station logo as the cover of a radio placeholder song (true when it answered).
func (s *Server) radioCover(c *Ctx, songID int64) bool {
	p := s.St.SongPathByID(songID)
	if !strings.HasPrefix(filepath.Base(p), ".radio_") {
		return false
	}
	l, ok := s.St.GetRadioLive(filepath.Base(p))
	if !ok {
		return false
	}
	if n, ok := strings.CutPrefix(l.Station, "saved-"); ok { // saved station: its current (stored) logo
		rid, _ := strconv.ParseInt(n, 10, 64)
		if r, err := s.St.Radio(rid); err == nil {
			l.Cover = r.Cover
		}
	}
	if l.Cover == "" {
		return false
	}
	if n, ok := strings.CutPrefix(l.Cover, "/radio-logo/"); ok { // uploaded logo
		id, _ := strconv.ParseInt(strings.SplitN(n, "?", 2)[0], 10, 64)
		b, err := os.ReadFile(filepath.Join(s.radioLogoDir(), strconv.FormatInt(id, 10)))
		if err != nil {
			return false
		}
		c.W.Header().Set("Content-Type", http.DetectContentType(b))
		c.W.Header().Set("Cache-Control", "no-store")
		_, _ = c.W.Write(b)
		return true
	}
	return strings.HasPrefix(l.Cover, "http") && s.proxyImageCC(c, l.Cover, "no-store")
}

// saveRadio stores a station and keeps its logo on disk: a logo given as a web address is downloaded
// into radio-logos/<id> and the station then always points at /radio-logo/<id>.
func (s *Server) saveRadio(id int64, name, url, home, cover string) (int64, error) {
	id, err := s.St.SaveRadio(id, name, url, home, cover)
	if err != nil {
		return id, err
	}
	if strings.HasPrefix(cover, "http://") || strings.HasPrefix(cover, "https://") {
		if err := s.downloadRadioLogo(id, cover); err != nil {
			log.Printf("radio %d: logo %s not saved: %v", id, cover, err)
		}
	}
	return id, nil
}

func (s *Server) downloadRadioLogo(id int64, u string) error {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, "GET", u, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", "beesonic/1.0")
	resp, err := radioHTTP.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil {
		return err
	}
	if !strings.HasPrefix(http.DetectContentType(b), "image/") {
		return fmt.Errorf("not an image")
	}
	if err := os.MkdirAll(s.radioLogoDir(), 0o755); err != nil {
		return err
	}
	if err := os.WriteFile(filepath.Join(s.radioLogoDir(), strconv.FormatInt(id, 10)), b, 0o644); err != nil {
		return err
	}
	return s.St.SetRadioCover(id, fmt.Sprintf("/radio-logo/%d?v=%d", id, time.Now().Unix()))
}

// localizeRadioLogos downloads the logos of stations saved before logos were kept on disk.
func (s *Server) localizeRadioLogos() {
	rs, err := s.St.Radios()
	if err != nil {
		return
	}
	for _, r := range rs {
		if strings.HasPrefix(r.Cover, "http") {
			if err := s.downloadRadioLogo(r.ID, r.Cover); err != nil {
				log.Printf("radio %d: logo %s not saved: %v", r.ID, r.Cover, err)
			}
		}
	}
}
