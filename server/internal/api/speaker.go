package api

import (
	"context"
	"encoding/json"
	"time"
)

type SpeakerSettings struct {
	Loading bool     `json:"loading"`
	Mute    bool     `json:"mute"`
	EQ      int      `json:"eq"`
	Presets []string `json:"presets"`
	Preset  int      `json:"preset"`
	Error   string   `json:"error,omitempty"`
}
type SpeakerCommand struct {
	Action string
	Value  int
	Reply  chan SpeakerSettings
}
type speakerKey struct {
	user int64
	id   string
}

func (s *OutputStreams) AttachControls(user int64, id string) (chan SpeakerCommand, func()) {
	key := speakerKey{user, id}
	ch := make(chan SpeakerCommand)
	s.controls.Store(key, ch)
	return ch, func() { s.controls.CompareAndDelete(key, ch) }
}

// Use the existing authenticated REST dispatch. A client can address only an
// output registered to this account, never an arbitrary LAN URL or command.
func (s *OutputStreams) RegisterControls() {
	s.Server.reg("speakerControl", func(c *Ctx, r *Response) error {
		if c.R.Method != "POST" {
			return generic("POST required")
		}
		ch, ok := s.controls.Load(speakerKey{c.User.ID, c.S1("device")})
		if !ok {
			return notFound("Speaker")
		}
		cmd := SpeakerCommand{c.S1("action"), c.Int("value", -1), make(chan SpeakerSettings, 1)}
		ctx, cancel := context.WithTimeout(c.R.Context(), 12*time.Second)
		defer cancel()
		select {
		case ch.(chan SpeakerCommand) <- cmd:
		case <-ctx.Done():
			return generic("Speaker busy")
		}
		select {
		case settings := <-cmd.Reply:
			c.W.Header().Set("Content-Type", "application/json")
			c.W.Header().Set("Cache-Control", "no-store")
			_ = json.NewEncoder(c.W).Encode(map[string]any{"speaker": settings})
			return errHandled
		case <-ctx.Done():
			return generic("Speaker timed out")
		}
	})
}
