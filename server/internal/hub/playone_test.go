package hub

import "testing"

// Only a playlist replaces the queue: anything else goes in after the playing song and plays.
func TestPlayKeepsTheQueue(t *testing.T) {
	g := newRig(t, "ann")
	c := g.dial("as=ann&device=web&type=web&name=Web")
	queue := func(what string, index int, want ...float64) {
		c.until(what, func(m map[string]any) bool {
			s, _ := m["s"].(map[string]any)
			q, _ := s["queue"].([]any)
			if m["t"] != "state" || len(q) != len(want) || s["index"] != float64(index) {
				return false
			}
			for i, v := range want {
				if q[i] != v {
					return false
				}
			}
			return true
		})
	}
	c.send(`{"t":"cmd","c":"set_queue","ids":[1,2,3],"index":0,"play":true}`)
	queue("the playlist", 0, 1, 2, 3)
	c.send(`{"t":"cmd","c":"play_one","ids":[9]}`)
	queue("one song", 1, 1, 9, 2, 3)
	c.send(`{"t":"cmd","c":"play_one","ids":[7,3,8]}`)
	queue("an album", 2, 1, 9, 7, 3, 8, 2)
	c.send(`{"t":"cmd","c":"play_one","ids":[1]}`)
	queue("a song already there", 0, 1, 9, 7, 3, 8, 2)
}
