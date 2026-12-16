package api

import (
	"bytes"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"testing"
)

func TestSquareAvatar(t *testing.T) {
	// A wide picture: left half red, right half blue; the middle square keeps both, at 256 px.
	src := image.NewRGBA(image.Rect(0, 0, 400, 200))
	for y := 0; y < 200; y++ {
		for x := 0; x < 400; x++ {
			c := color.RGBA{255, 0, 0, 255}
			if x >= 200 {
				c = color.RGBA{0, 0, 255, 255}
			}
			src.Set(x, y, c)
		}
	}
	var in bytes.Buffer
	if err := png.Encode(&in, src); err != nil {
		t.Fatal(err)
	}
	out, err := squareAvatar(in.Bytes())
	if err != nil {
		t.Fatal(err)
	}
	im, err := jpeg.Decode(bytes.NewReader(out))
	if err != nil {
		t.Fatal(err)
	}
	if b := im.Bounds(); b.Dx() != avatarSize || b.Dy() != avatarSize {
		t.Fatalf("size %v", b)
	}
	if r, _, _, _ := im.At(20, 128).RGBA(); r>>8 < 200 {
		t.Fatalf("left should be red")
	}
	if _, _, b, _ := im.At(235, 128).RGBA(); b>>8 < 200 {
		t.Fatalf("right should be blue")
	}
	if _, err := squareAvatar([]byte("not a picture")); err == nil {
		t.Fatal("garbage accepted")
	}
}
