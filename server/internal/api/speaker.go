package api

import (
	"context"
	"encoding/json"
	"time"

	"beesonic/internal/store"
)

type SpeakerSettings struct {
	Volume  int      `json:"volume"`
	Loading bool     `json:"loading"`
	Mute    bool     `json:"mute"`
	EQ      int      `json:"eq"`
	Presets []string `json:"presets"`
	Preset  int      `json:"preset"`
	Error   string   `json:"error,omitempty"`
}
type SpeakerCommand struct {
	Source   string
	SourceID int64
	Expected string
	Replace  bool
	Action   string
	Value    int
	Reply    chan SpeakerSettings
	// User is who sent it: a key saved from a device plays that account's library.
	User *store.User
}

// AttachControls registers a speaker's controls by its device id. The speaker is the home's: who may use them is the
// hub's to say (SpeakerAccess).
func (s *OutputStreams) AttachControls(id string) (chan SpeakerCommand, func()) {
	ch := make(chan SpeakerCommand)
	s.controls.Store(id, ch)
	return ch, func() { s.controls.CompareAndDelete(id, ch) }
}

// speakerChanges: the actions that change the speaker, and those that also make it the sender's (it starts playing
// something of theirs). Anything else only reads.
var speakerChanges = map[string]bool{"stop": true, "volume": true, "mute": true, "eq": true, "preset": true, "save": true}
var speakerTakes = map[string]bool{"preset": true, "save": true}

// Use the existing authenticated REST dispatch. A client can address only a
// speaker the server found, never an arbitrary LAN URL or command.
func (s *OutputStreams) RegisterControls() {
	s.Server.reg("speakerControl", func(c *Ctx, r *Response) error {
		if c.R.Method != "POST" {
			return generic("POST required")
		}
		h := s.Server.Hub
		if h == nil || !h.CanControlSpeaker(c.R, c.User.ID) {
			return notFound("Speaker")
		}
		id, action := c.S1("device"), c.S1("action")
		ch, ok := s.controls.Load(id)
		if !ok {
			return notFound("Speaker")
		}
		if !h.SpeakerAccess(id, c.User, speakerChanges[action], speakerTakes[action]) {
			return generic("Somebody else is listening on this speaker")
		}
		cmd := SpeakerCommand{Action: action, Value: c.Int("value", -1), Source: c.S1("source"), SourceID: c.I64("sourceId"), Expected: c.S1("expected"), Replace: c.Bool("replace"), User: c.User, Reply: make(chan SpeakerSettings, 1)}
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
