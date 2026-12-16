package api

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/draw"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"io"
	"net/http"
	"strconv"
	"strings"

	xdraw "golang.org/x/image/draw"
	_ "golang.org/x/image/webp"
)

const avatarSize = 256

var avatarGate = make(chan struct{}, 1)

func (s *Server) registerAvatar() {
	// getAvatar: the profile picture of "username" (or of the caller); anybody signed in sees everybody's, the home shares
	// one library. A person without one is a plain 404 so that the client draws its letter badge.
	s.reg("getAvatar", func(c *Ctx, r *Response) error {
		uid := c.User.ID
		if n := strings.TrimSpace(c.S1("username")); n != "" && !strings.EqualFold(n, c.User.Name) {
			u, err := s.St.UserByName(n)
			if err != nil {
				http.NotFound(c.W, c.R)
				return errHandled
			}
			uid = u.ID
		}
		img, ver, ok := s.St.Avatar(uid)
		if !ok {
			http.NotFound(c.W, c.R)
			return errHandled
		}
		h := c.W.Header()
		tag := `"` + strconv.FormatInt(ver, 36) + `"`
		h.Set("ETag", tag)
		// Always asks again (a cheap 304), so a new picture shows at once without a version in every url.
		h.Set("Cache-Control", "private, no-cache")
		if c.R.Header.Get("If-None-Match") == tag {
			c.W.WriteHeader(http.StatusNotModified)
			return errHandled
		}
		h.Set("Content-Type", "image/jpeg")
		_, _ = c.W.Write(img)
		return errHandled
	})
	// setAvatar: multipart upload ("file") of any picture; it is centred, cut square and kept at 256 px.
	s.reg("setAvatar", func(c *Ctx, r *Response) error {
		if err := c.R.ParseMultipartForm(16 << 20); err != nil {
			return generic("Send the image as multipart form data (max 16 MB)")
		}
		f, _, err := c.R.FormFile("file")
		if err != nil {
			return missing("file")
		}
		defer f.Close()
		b, err := io.ReadAll(io.LimitReader(f, 16<<20))
		if err != nil {
			return err
		}
		out, err := squareAvatar(b)
		if err != nil {
			return generic("That file is not a picture I can read (JPEG, PNG, GIF or WebP)")
		}
		ver, err := s.St.SetAvatar(c.User.ID, out)
		if err != nil {
			return err
		}
		r.Ext = map[string]any{"version": ver}
		return nil
	})
	// setProfile: the caller's own first and last name.
	s.reg("setProfile", func(c *Ctx, r *Response) error {
		first, last := strings.TrimSpace(c.S1("firstName")), strings.TrimSpace(c.S1("lastName"))
		if len([]rune(first)) > 40 || len([]rune(last)) > 60 {
			return generic("That name is too long")
		}
		return s.St.SetNames(c.User.ID, first, last)
	})
	s.reg("deleteAvatar", func(c *Ctx, r *Response) error { return s.St.DeleteAvatar(c.User.ID) })
}

// squareAvatar cuts the middle square out of a picture (turned upright by its EXIF orientation) and scales it to 256 px.
func squareAvatar(b []byte) ([]byte, error) {
	avatarGate <- struct{}{} // one picture at a time: a big one takes a lot of memory
	defer func() { <-avatarGate }()
	cfg, _, err := image.DecodeConfig(bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	if cfg.Width*cfg.Height > 24_000_000 {
		return nil, image.ErrFormat
	}
	src, _, err := image.Decode(bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	bd := src.Bounds()
	side := min(bd.Dx(), bd.Dy())
	x0, y0 := bd.Min.X+(bd.Dx()-side)/2, bd.Min.Y+(bd.Dy()-side)/2
	crop := image.Rect(x0, y0, x0+side, y0+side)
	dst := image.NewRGBA(image.Rect(0, 0, avatarSize, avatarSize))
	draw.Draw(dst, dst.Bounds(), image.White, image.Point{}, draw.Src) // a transparent PNG gets a white ground
	xdraw.CatmullRom.Scale(dst, dst.Bounds(), src, crop, xdraw.Over, nil)
	var out bytes.Buffer
	if err := jpeg.Encode(&out, upright(dst, exifOrientation(b)), &jpeg.Options{Quality: 88}); err != nil {
		return nil, err
	}
	return out.Bytes(), nil
}

// exifOrientation reads the orientation (1..8) of a JPEG; 1 when there is none.
func exifOrientation(b []byte) int {
	if len(b) < 4 || b[0] != 0xFF || b[1] != 0xD8 {
		return 1
	}
	i := 2
	for i+4 <= len(b) && b[i] == 0xFF {
		m, n := b[i+1], int(binary.BigEndian.Uint16(b[i+2:]))
		if m == 0xDA || n < 2 {
			break
		}
		if m == 0xE1 && i+4+n-2 <= len(b) {
			seg := b[i+4 : i+2+n]
			if len(seg) > 14 && string(seg[:6]) == "Exif\x00\x00" {
				t := seg[6:]
				var bo binary.ByteOrder = binary.BigEndian
				if string(t[:2]) == "II" {
					bo = binary.LittleEndian
				}
				off := int(bo.Uint32(t[4:]))
				if off+2 <= len(t) {
					cnt := int(bo.Uint16(t[off:]))
					for k := 0; k < cnt; k++ {
						e := off + 2 + k*12
						if e+12 > len(t) {
							break
						}
						if bo.Uint16(t[e:]) == 0x0112 {
							if v := int(bo.Uint16(t[e+8:])); v >= 1 && v <= 8 {
								return v
							}
						}
					}
				}
			}
		}
		i += 2 + n
	}
	return 1
}

// upright turns the (square, small) picture the way its EXIF orientation says, mirrored ones included. The middle
// square of a turned picture is the turned middle square, so it can be cut first and turned after.
func upright(src *image.RGBA, o int) *image.RGBA {
	n := src.Bounds().Dx()
	if o <= 1 || o > 8 {
		return src
	}
	d := image.NewRGBA(src.Bounds())
	for y := 0; y < n; y++ {
		for x := 0; x < n; x++ {
			var dx, dy int
			switch o {
			case 2:
				dx, dy = n-1-x, y
			case 3:
				dx, dy = n-1-x, n-1-y
			case 4:
				dx, dy = x, n-1-y
			case 5:
				dx, dy = y, x
			case 6:
				dx, dy = n-1-y, x
			case 7:
				dx, dy = n-1-y, n-1-x
			case 8:
				dx, dy = y, n-1-x
			}
			d.SetRGBA(dx, dy, src.RGBAAt(x, y))
		}
	}
	return d
}
