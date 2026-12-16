package api

import (
	"bytes"
	"encoding/binary"
	"io"
	"net/http"
	"unicode/utf16"
)

// A speaker that shows what it plays (a TV over DLNA) reads the title, artist and cover from the MP3's own tag, and
// streams lose theirs (see stream: YouTube songs carry a 1–2 MB one). A speaker's stream gets a small ID3v2.3 tag of
// its own instead: v2.3 is what TVs read, and the cover is a small JPEG.

func id3Text(id, s string) []byte {
	if s == "" {
		return nil
	}
	// Encoding 1: UTF-16 with a byte-order mark, which every v2.3 reader takes.
	b := []byte{1, 0xff, 0xfe}
	for _, u := range utf16.Encode([]rune(s)) {
		b = binary.LittleEndian.AppendUint16(b, u)
	}
	return id3Frame(id, b)
}

func id3Frame(id string, data []byte) []byte {
	b := append([]byte(id), 0, 0, 0, 0, 0, 0)
	binary.BigEndian.PutUint32(b[4:8], uint32(len(data))) // v2.3 frame sizes are plain, not syncsafe
	return append(b, data...)
}

// id3v23 builds the tag. jpeg may be nil.
func id3v23(title, artist, album string, jpeg []byte) []byte {
	var frames []byte
	frames = append(frames, id3Text("TIT2", title)...)
	frames = append(frames, id3Text("TPE1", artist)...)
	frames = append(frames, id3Text("TALB", album)...)
	if len(jpeg) > 0 {
		pic := append([]byte{0}, "image/jpeg"...)
		pic = append(pic, 0, 3, 0) // front cover, no description
		frames = append(frames, id3Frame("APIC", append(pic, jpeg...))...)
	}
	n := len(frames)
	head := []byte{'I', 'D', '3', 3, 0, 0, byte(n >> 21 & 0x7f), byte(n >> 14 & 0x7f), byte(n >> 7 & 0x7f), byte(n & 0x7f)}
	return append(head, frames...)
}

// tagged reads as the tag followed by the audio, for http.ServeContent (ranges and all).
type tagged struct {
	tag   []byte
	audio io.ReaderAt
	off   int64 // where the audio starts in the file
}

func (t tagged) ReadAt(p []byte, at int64) (int, error) {
	n := 0
	if at < int64(len(t.tag)) {
		n = copy(p, t.tag[at:])
		if n == len(p) {
			return n, nil
		}
	}
	m, err := t.audio.ReadAt(p[n:], max(at-int64(len(t.tag)), 0)+t.off)
	return n + m, err
}

// memWriter keeps what a handler writes: the speaker's cover, made by coverArt.
type memWriter struct {
	h    http.Header
	code int
	bytes.Buffer
}

func (m *memWriter) Header() http.Header { return m.h }
func (m *memWriter) WriteHeader(c int)   { m.code = c }
