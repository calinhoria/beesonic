package api

import (
	"bytes"
	"image"
	"image/png"
	"testing"
)

func TestCutCover(t *testing.T) {
	var buf bytes.Buffer
	if err := png.Encode(&buf, image.NewRGBA(image.Rect(0, 0, 600, 300))); err != nil {
		t.Fatal(err)
	}
	for n, want := range map[int]image.Point{64: {64, 32}, 512: {512, 256}, 1024: {600, 300}} {
		b, err := cutCover(buf.Bytes(), n)
		if err != nil {
			t.Fatal(err)
		}
		if c, _, err := image.DecodeConfig(bytes.NewReader(b)); err != nil || c.Width != want.X || c.Height != want.Y {
			t.Fatalf("%d: %dx%d, want %v (%v)", n, c.Width, c.Height, want, err)
		}
	}
}
