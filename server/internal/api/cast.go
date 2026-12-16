package api

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/http"
	"time"
)

// Tickets survive range requests, but expire on restart or after two hours.
var castKey = func() []byte {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return b
}()

type castTicket struct {
	Query string `json:"query" xml:"query,attr"`
	Mime  string `json:"mime" xml:"mime,attr"`
}

func castSignature(user, song, until int64) string {
	mac := hmac.New(sha256.New, castKey)
	fmt.Fprintf(mac, "%d/%d/%d", user, song, until)
	return hex.EncodeToString(mac.Sum(nil))
}

func (s *Server) castTicket(c *Ctx, r *Response) error {
	id, err := c.IDOf("id", "tr")
	if err != nil {
		return err
	}
	user := c.User.ID
	song, err := s.St.Song(user, id)
	if err != nil {
		return notFound("Song")
	}
	until := time.Now().Add(2 * time.Hour).Unix()
	c.W.Header().Set("Cache-Control", "no-store")
	r.CastTicket = &castTicket{fmt.Sprintf("uid=%d&id=%d&until=%d&sig=%s", user, id, until, castSignature(user, id, until)), song.Mime}
	return nil
}

func (s *Server) castStream(c *Ctx, r *Response) error {
	h := c.W.Header()
	h.Set("Access-Control-Allow-Origin", "*")
	h.Set("Access-Control-Allow-Headers", "Range")
	h.Set("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
	h.Set("Cache-Control", "private, no-store")
	if c.R.Method == http.MethodOptions {
		c.W.WriteHeader(204)
		return errHandled
	}
	user, id, until := c.I64("uid"), c.I64("id"), c.I64("until")
	if (c.R.Method != http.MethodGet && c.R.Method != http.MethodHead) || until <= time.Now().Unix() || !hmac.Equal([]byte(c.S1("sig")), []byte(castSignature(user, id, until))) {
		http.Error(c.W, "Invalid or expired ticket", 403)
		return errHandled
	}
	u, err := s.St.UserByID(user)
	if err != nil || u == nil {
		return notFound("User")
	}
	c.User = u
	c.R.Form.Set("format", "raw")
	return s.stream(c, false)
}
