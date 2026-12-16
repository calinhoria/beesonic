package api

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/color"
	"image/jpeg"
	"io"
	"testing"
)

func TestSpeakerTag(t *testing.T) {
	jpeg := []byte{0xff, 0xd8, 0xff, 0xe0, 1, 2, 3}
	tag := id3v23("Café", "Max.On", "", jpeg)
	if string(tag[:5]) != "ID3\x03\x00" {
		t.Fatalf("header % x", tag[:5])
	}
	size := int(tag[6])<<21 | int(tag[7])<<14 | int(tag[8])<<7 | int(tag[9])
	if size != len(tag)-10 {
		t.Fatalf("size %d of %d", size, len(tag)-10)
	}
	frames := map[string][]byte{}
	for i := 10; i < len(tag); {
		n := int(binary.BigEndian.Uint32(tag[i+4 : i+8]))
		frames[string(tag[i:i+4])] = tag[i+10 : i+10+n]
		i += 10 + n
	}
	if _, ok := frames["TALB"]; ok {
		t.Error("an empty album was written")
	}
	if !bytes.Equal(frames["TIT2"], []byte{1, 0xff, 0xfe, 'C', 0, 'a', 0, 'f', 0, 0xe9, 0}) {
		t.Errorf("title % x", frames["TIT2"])
	}
	if !bytes.HasSuffix(frames["APIC"], jpeg) || !bytes.HasPrefix(frames["APIC"], []byte("\x00image/jpeg\x00\x03\x00")) {
		t.Errorf("picture % x", frames["APIC"])
	}

	// The tag, then the file from where its own tag ended; any range reads right across the join.
	file := []byte("OLDTAG" + "audio-frames")
	whole := append(append([]byte{}, tag...), "audio-frames"...)
	r := io.NewSectionReader(tagged{tag, bytes.NewReader(file), 6}, 0, int64(len(whole)))
	for _, at := range []int64{0, 3, int64(len(tag)) - 2, int64(len(tag)), int64(len(tag)) + 4} {
		got := make([]byte, int64(len(whole))-at)
		if _, err := r.ReadAt(got, at); err != nil && err != io.EOF {
			t.Fatal(at, err)
		}
		if !bytes.Equal(got, whole[at:]) {
			t.Fatalf("at %d: %q", at, got)
		}
	}
}

// A TV squeezes a cover into a square: the speaker's cover is the middle square of a wide one.
func TestSquareCover(t *testing.T) {
	wide := image.NewRGBA(image.Rect(0, 0, 160, 90))
	for x := 35; x < 125; x++ { // the middle square is white, the sides black
		for y := 0; y < 90; y++ {
			wide.Set(x, y, color.White)
		}
	}
	var b bytes.Buffer
	if err := jpeg.Encode(&b, wide, nil); err != nil {
		t.Fatal(err)
	}
	out, err := jpeg.Decode(bytes.NewReader(squareJPEG(b.Bytes())))
	if err != nil {
		t.Fatal(err)
	}
	if r := out.Bounds(); r.Dx() != 90 || r.Dy() != 90 {
		t.Fatalf("size %v", r)
	}
	if c, _, _, _ := out.At(20, 45).RGBA(); c < 0xe000 {
		t.Error("the square was not cut from the middle")
	}
}
