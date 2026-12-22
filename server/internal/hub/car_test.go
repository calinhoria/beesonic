package hub

import "testing"

// A phone that enters a car takes playback from the TV, the web player or a speaker with a transfer that does not say
// whether to play: the music goes on from where it was, and paused music stays paused.
func TestTransferKeepsPlayingOrPaused(t *testing.T) {
	for _, from := range []struct{ name, query string }{
		{"tv", "device=other&type=tv&name=TV"},
		{"web", "device=other&type=web&name=Web"},
	} {
		for _, playing := range []bool{true, false} {
			g := newRig(t, "ann")
			ann := g.users["ann"]
			other := g.dial("as=ann&" + from.query)
			phone := g.dial("as=ann&device=p1&type=phone&name=Phone")
			phone.until("hello", func(m map[string]any) bool { return m["t"] == "hello" })

			room := g.h.room(ann.ID)
			room.mu.Lock()
			room.s.Queue, room.s.Index, room.s.PosMs, room.s.TsMs = []int64{7, 8}, 1, 42000, nowMs()
			room.s.Active, room.s.Playing = "other", playing
			room.mu.Unlock()

			phone.send(`{"t":"cmd","c":"transfer","device":"p1"}`)
			m := other.until("the phone taking over", func(m map[string]any) bool {
				s, _ := m["s"].(map[string]any)
				return s["active"] == "p1"
			})
			s := m["s"].(map[string]any)
			if s["playing"] != playing {
				t.Errorf("%s, playing %v: playing is %v afterwards", from.name, playing, s["playing"])
			}
			if pos, _ := s["posMs"].(float64); pos < 42000 || pos > 50000 || s["index"] != float64(1) {
				t.Errorf("%s, playing %v: went on at song %v, %v ms", from.name, playing, s["index"], s["posMs"])
			}
		}
	}
}
