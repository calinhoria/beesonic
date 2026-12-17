package scanner

import (
	"bufio"
	"io"
)

// MP3Offset finds a Layer III frame boundary by counting samples, including
// variable bitrate files. Zero requests the receiver's native seek fallback.
func MP3Offset(f io.ReaderAt, start, ms int64) int64 {
	if ms <= 0 {
		return 0
	}
	r := bufio.NewReaderSize(io.NewSectionReader(f, start, 1<<63-1), 64*1024)
	off := start
	var elapsed float64
	for {
		h, err := r.Peek(4)
		if err != nil || h[0] != 0xff || h[1]&0xe6 != 0xe2 {
			return 0
		}
		version, rateIndex := h[1]>>3&3, h[2]>>2&3
		if version == 1 || rateIndex == 3 {
			return 0
		}
		rate := [3]int{44100, 48000, 32000}[rateIndex]
		row, samples := 2, 1152
		if version != 3 {
			row, samples = 4, 576
			rate /= 2
			if version == 0 {
				rate /= 2
			}
		}
		kbps := mpegBitrates[row][h[2]>>4]
		if kbps == 0 {
			return 0
		}
		size := samples*125*kbps/rate + int(h[2]>>1&1)
		frame, err := r.Peek(size)
		if err != nil {
			return 0
		}
		next := elapsed + float64(samples)*1000/float64(rate)
		// A Xing/Info header describes the full song and must not prefix a slice.
		if off == start {
			side := 32
			if version != 3 {
				side = 17
			}
			if h[3]>>6 == 3 {
				side = 17
				if version != 3 {
					side = 9
				}
			}
			if len(frame) >= 8+side {
				marker := string(frame[4+side : 8+side])
				if marker == "Xing" || marker == "Info" {
					next = elapsed
				}
			}
		}
		if next > float64(ms) {
			return off
		}
		r.Discard(size)
		off += int64(size)
		elapsed = next
	}
}
