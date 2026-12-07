package scanner

import (
	"bytes"
	"encoding/binary"
	"io"
	"os"
)

// Info holds technical audio properties parsed without external tools.
type Info struct {
	Duration   float64 // seconds
	Bitrate    int     // kbps
	SampleRate int
	Channels   int
	BitDepth   int
}

func probe(f *os.File, size int64, ext string) Info {
	var in Info
	switch ext {
	case "flac":
		in = probeFLAC(f)
	case "mp3":
		in = probeMP3(f, size)
	case "m4a", "m4b", "mp4", "aac":
		if ext != "aac" {
			in = probeMP4(f, size)
		}
	case "ogg", "oga", "opus":
		in = probeOgg(f, size)
	case "wav":
		in = probeWAV(f)
	}
	if in.Bitrate == 0 && in.Duration > 0 {
		in.Bitrate = int(float64(size) * 8 / in.Duration / 1000)
	}
	return in
}

func id3Skip(f *os.File) int64 {
	var h [10]byte
	if _, err := f.ReadAt(h[:], 0); err != nil || string(h[:3]) != "ID3" {
		return 0
	}
	sz := int64(h[6]&0x7f)<<21 | int64(h[7]&0x7f)<<14 | int64(h[8]&0x7f)<<7 | int64(h[9]&0x7f)
	return 10 + sz
}

func probeFLAC(f *os.File) Info {
	off := id3Skip(f)
	var b [42]byte
	if _, err := f.ReadAt(b[:], off); err != nil || string(b[:4]) != "fLaC" {
		return Info{}
	}
	d := b[8:] // STREAMINFO payload starts after 4 magic + 4 header
	sr := int(d[10])<<12 | int(d[11])<<4 | int(d[12])>>4
	ch := int(d[12]>>1&7) + 1
	bps := int(d[12]&1)<<4 | int(d[13])>>4 + 1
	total := uint64(d[13]&0xf)<<32 | uint64(binary.BigEndian.Uint32(d[14:18]))
	in := Info{SampleRate: sr, Channels: ch, BitDepth: bps}
	if sr > 0 {
		in.Duration = float64(total) / float64(sr)
	}
	return in
}

var mpegBitrates = [5][16]int{
	{0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448, 0}, // v1 L1
	{0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 0},    // v1 L2
	{0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0},     // v1 L3
	{0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256, 0},    // v2 L1
	{0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0},         // v2 L2/L3
}

func probeMP3(f *os.File, size int64) Info {
	start := id3Skip(f)
	buf := make([]byte, 64*1024)
	n, _ := f.ReadAt(buf, start)
	buf = buf[:n]
	for i := 0; i+4 <= len(buf); i++ {
		if buf[i] != 0xff || buf[i+1]&0xe0 != 0xe0 {
			continue
		}
		ver := int(buf[i+1] >> 3 & 3) // 0=2.5 2=v2 3=v1
		layer := int(buf[i+1] >> 1 & 3)
		if ver == 1 || layer == 0 {
			continue
		}
		bi := int(buf[i+2] >> 4)
		si := int(buf[i+2] >> 2 & 3)
		if bi == 0 || bi == 15 || si == 3 {
			continue
		}
		v1 := ver == 3
		var row int
		switch {
		case v1 && layer == 3:
			row = 0
		case v1 && layer == 2:
			row = 1
		case v1 && layer == 1:
			row = 2
		case !v1 && layer == 3:
			row = 3
		default:
			row = 4
		}
		kbps := mpegBitrates[row][bi]
		srs := [3]int{44100, 48000, 32000}
		sr := srs[si]
		if ver == 2 {
			sr /= 2
		} else if ver == 0 {
			sr /= 4
		}
		spf := 1152
		if layer == 3 {
			spf = 384
		} else if layer == 1 && !v1 {
			spf = 576
		}
		mono := buf[i+3]>>6 == 3
		ch := 2
		if mono {
			ch = 1
		}
		in := Info{SampleRate: sr, Channels: ch}
		side := 32
		if !v1 {
			side = 17
		}
		if mono {
			side -= 15
			if !v1 {
				side = 9
			}
		}
		xo := i + 4 + side
		if xo+12 <= len(buf) && (string(buf[xo:xo+4]) == "Xing" || string(buf[xo:xo+4]) == "Info") {
			if binary.BigEndian.Uint32(buf[xo+4:])&1 != 0 {
				fr := binary.BigEndian.Uint32(buf[xo+8:])
				in.Duration = float64(fr) * float64(spf) / float64(sr)
				return in
			}
		}
		if vo := i + 36; vo+18 <= len(buf) && string(buf[vo:vo+4]) == "VBRI" {
			fr := binary.BigEndian.Uint32(buf[vo+14:])
			in.Duration = float64(fr) * float64(spf) / float64(sr)
			return in
		}
		audio := size - (start + int64(i))
		if audio > 0 && kbps > 0 {
			in.Duration = float64(audio) * 8 / float64(kbps*1000)
			in.Bitrate = kbps
		}
		return in
	}
	return Info{}
}

func probeMP4(f *os.File, size int64) Info {
	var scan func(off, end int64, depth int) (Info, bool)
	scan = func(off, end int64, depth int) (Info, bool) {
		for off+8 <= end {
			var h [16]byte
			if _, err := f.ReadAt(h[:8], off); err != nil {
				return Info{}, false
			}
			sz := int64(binary.BigEndian.Uint32(h[:4]))
			typ := string(h[4:8])
			hdr := int64(8)
			if sz == 1 {
				if _, err := f.ReadAt(h[8:16], off+8); err != nil {
					return Info{}, false
				}
				sz = int64(binary.BigEndian.Uint64(h[8:16]))
				hdr = 16
			} else if sz == 0 {
				sz = end - off
			}
			if sz < hdr {
				return Info{}, false
			}
			switch typ {
			case "moov":
				if depth == 0 {
					if in, ok := scan(off+hdr, off+sz, 1); ok {
						return in, true
					}
				}
			case "mvhd":
				var b [32]byte
				n, _ := f.ReadAt(b[:], off+hdr)
				if n < 20 {
					return Info{}, false
				}
				var ts uint32
				var dur uint64
				if b[0] == 1 {
					ts = binary.BigEndian.Uint32(b[20:24])
					if n >= 32 {
						dur = binary.BigEndian.Uint64(b[24:32])
					}
				} else {
					ts = binary.BigEndian.Uint32(b[12:16])
					dur = uint64(binary.BigEndian.Uint32(b[16:20]))
				}
				if ts > 0 {
					return Info{Duration: float64(dur) / float64(ts)}, true
				}
			}
			off += sz
		}
		return Info{}, false
	}
	in, _ := scan(0, size, 0)
	return in
}

func probeOgg(f *os.File, size int64) Info {
	var b [512]byte
	n, _ := f.ReadAt(b[:], 0)
	if n < 64 || string(b[:4]) != "OggS" {
		return Info{}
	}
	segs := int(b[26])
	p := 27 + segs
	if p+19 > n {
		return Info{}
	}
	pkt := b[p:n]
	var in Info
	rate := 0
	pre := 0
	switch {
	case bytes.HasPrefix(pkt, []byte("\x01vorbis")) && len(pkt) >= 16:
		in.Channels = int(pkt[11])
		in.SampleRate = int(binary.LittleEndian.Uint32(pkt[12:16]))
		rate = in.SampleRate
	case bytes.HasPrefix(pkt, []byte("OpusHead")):
		in.Channels = int(pkt[9])
		pre = int(binary.LittleEndian.Uint16(pkt[10:12]))
		in.SampleRate = int(binary.LittleEndian.Uint32(pkt[12:16]))
		rate = 48000
	default:
		return Info{}
	}
	tail := int64(64 * 1024)
	if tail > size {
		tail = size
	}
	t := make([]byte, tail)
	if _, err := f.ReadAt(t, size-tail); err != nil && err != io.EOF {
		return in
	}
	if i := bytes.LastIndex(t, []byte("OggS")); i >= 0 && i+14 <= len(t) {
		gp := int64(binary.LittleEndian.Uint64(t[i+6 : i+14]))
		if gp > 0 && rate > 0 {
			in.Duration = float64(gp-int64(pre)) / float64(rate)
		}
	}
	return in
}

func probeWAV(f *os.File) Info {
	var h [12]byte
	if _, err := f.ReadAt(h[:], 0); err != nil || string(h[:4]) != "RIFF" {
		return Info{}
	}
	off := int64(12)
	var in Info
	var byteRate uint32
	for i := 0; i < 32; i++ {
		var c [8]byte
		if _, err := f.ReadAt(c[:], off); err != nil {
			break
		}
		sz := int64(binary.LittleEndian.Uint32(c[4:]))
		switch string(c[:4]) {
		case "fmt ":
			var b [16]byte
			f.ReadAt(b[:], off+8)
			in.Channels = int(binary.LittleEndian.Uint16(b[2:]))
			in.SampleRate = int(binary.LittleEndian.Uint32(b[4:]))
			byteRate = binary.LittleEndian.Uint32(b[8:])
			in.BitDepth = int(binary.LittleEndian.Uint16(b[14:]))
		case "data":
			if byteRate > 0 {
				in.Duration = float64(sz) / float64(byteRate)
			}
			return in
		}
		off += 8 + sz + sz&1
	}
	return in
}
