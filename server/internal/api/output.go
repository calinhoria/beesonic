package api

import (
	"beesonic/internal/scanner"
	"beesonic/internal/store"
	"bytes"
	"image"
	"image/draw"
	"image/jpeg"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"sync"
)

// A fresh unguessable path for each load. Range requests stay valid until
// the controller releases the track, including during long pauses.
type OutputStreams struct {
	Server   *Server
	Base     string
	streams  sync.Map
	controls sync.Map
	keys     sync.Map
}
type outputTrack struct {
	user, song  int64
	audioOffset int64
	cover       string // a cover's id ("tr-7", "al-3"); empty for the stream itself
	// the stream's own small tag, made once (a TV asks for the file in several ranges)
	tagOnce *sync.Once
	tag     *[]byte
	info    OutputTrack
}

// OutputTrack is what a speaker is given for a song: where to fetch it and its cover, both without signing in.
type OutputTrack struct {
	URL, Mime, Cover, Title, Artist, Album string
	Seconds                                int
	Size                                   int64
}

func (s *OutputStreams) Open(user, song int64) (OutputTrack, func(), error) {
	track, release, _, err := s.OpenAt(user, song, 0)
	return track, release, err
}

// OpenAt returns the time origin of the stream, in milliseconds. Non-file
// sources and unsupported formats keep their original timeline.
func (s *OutputStreams) OpenAt(user, song, ms int64) (OutputTrack, func(), int64, error) {
	t, err := s.Server.St.Song(user, song)
	if err != nil {
		return OutputTrack{}, nil, 0, err
	}
	var offset, origin int64
	if ms >= 100 && t.Mime == "audio/mpeg" {
		if f, e := os.Open(t.Path); e == nil {
			offset = scanner.MP3Offset(f, id3Size(f), ms)
			f.Close()
			if offset > 0 {
				origin = ms
			}
		}
	}
	path := "/speaker/" + store.RandHex(24)
	info := OutputTrack{Title: t.Title, Artist: t.Artist, Album: t.Album}
	// The song's own picture, else its album's (as getCoverArt names them).
	cover := mk("al", t.AlbumID)
	if t.HasArt {
		cover = mk("tr", t.ID)
	}
	art := "/speaker/" + store.RandHex(24) + ".jpg"
	s.streams.Store(art, outputTrack{user: user, song: song, cover: cover})
	info.Cover = cover
	s.streams.Store(path, outputTrack{user: user, song: song, audioOffset: offset, tagOnce: &sync.Once{}, tag: new([]byte), info: info})
	return OutputTrack{s.Base + path, t.Mime, s.Base + art, t.Title, t.Artist, t.Album, t.Duration, t.Size}, func() { s.streams.Delete(path); s.streams.Delete(art) }, origin, nil
}
func (s *OutputStreams) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Access-Control-Allow-Headers", "Range")
	w.Header().Set("Cache-Control", "private, no-store")
	if r.Method == "OPTIONS" {
		w.WriteHeader(204)
		return
	}
	if k, ok := s.keys.Load(r.URL.Path); ok {
		k.(*keyTrigger).serve(w, r)
		return
	}
	v, ok := s.streams.Load(r.URL.Path)
	if !ok || (r.Method != "GET" && r.Method != "HEAD") {
		http.NotFound(w, r)
		return
	}
	t := v.(outputTrack)
	u, err := s.Server.St.UserByID(t.user)
	if err != nil || u == nil {
		http.NotFound(w, r)
		return
	}
	if t.cover != "" {
		// 256 px fits DLNA's JPEG_SM (640x480), the cover profile TVs accept; Cast and LinkPlay scale it anyway.
		r.Form = url.Values{"id": {t.cover}, "size": {"256"}}
		if err := s.Server.coverArt(&Ctx{S: s.Server, W: w, R: r, User: u}, nil); err != nil && err != errHandled {
			http.NotFound(w, r)
		}
		return
	}
	t.tagOnce.Do(func() { *t.tag = id3v23(t.info.Title, t.info.Artist, t.info.Album, s.cover(r, u, t.info.Cover)) })
	r.Form = url.Values{"id": {strconv.FormatInt(t.song, 10)}, "format": {"raw"}}
	if err := s.Server.stream(&Ctx{S: s.Server, W: w, R: r, User: u, tag: *t.tag, audioOffset: t.audioOffset}, false); err != nil && err != errHandled {
		http.NotFound(w, r)
	}
}

// cover is the speaker's JPEG of a cover id, or nil: a square cut from its middle, as the apps show covers. A TV
// squeezes any picture into a square, and YouTube covers are 16:9.
func (s *OutputStreams) cover(r *http.Request, u *store.User, id string) []byte {
	m := &memWriter{h: http.Header{}, code: 200}
	req := r.Clone(r.Context())
	req.Header = http.Header{}
	req.Form = url.Values{"id": {id}, "size": {"512"}}
	if err := s.Server.coverArt(&Ctx{S: s.Server, W: m, R: req, User: u}, nil); (err != nil && err != errHandled) || m.code != 200 || !bytes.HasPrefix(m.Bytes(), []byte{0xff, 0xd8}) {
		return nil
	}
	return squareJPEG(m.Bytes())
}

// squareJPEG cuts the middle square out of a JPEG; one that is square already, or will not decode, stays as it is.
func squareJPEG(b []byte) []byte {
	img, err := jpeg.Decode(bytes.NewReader(b))
	if err != nil {
		return b
	}
	r := img.Bounds()
	n := min(r.Dx(), r.Dy())
	if r.Dx() == r.Dy() {
		return b
	}
	from := image.Pt(r.Min.X+(r.Dx()-n)/2, r.Min.Y+(r.Dy()-n)/2)
	out := image.NewRGBA(image.Rect(0, 0, n, n))
	draw.Draw(out, out.Bounds(), img, from, draw.Src)
	var buf bytes.Buffer
	if jpeg.Encode(&buf, out, &jpeg.Options{Quality: 88}) != nil {
		return b
	}
	return buf.Bytes()
}
