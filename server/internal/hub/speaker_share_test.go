package hub

import (
	"context"
	"fmt"
	"testing"
	"time"
)

// A speaker is the home's: free, a pick of any account takes it; busy, it is asked for, and taken when nobody of its
// holder's is on to answer. Its controls follow the same rule.
func TestSharedSpeaker(t *testing.T) {
	g := newRig(t, "ann", "bob", "cara")
	for i := 7; i <= 8; i++ {
		for _, q := range []string{
			`INSERT OR IGNORE INTO artists(id,name) VALUES(1,'a')`,
			`INSERT OR IGNORE INTO albums(id,artist_id,name,created) VALUES(1,1,'a',0)`,
			fmt.Sprintf(`INSERT INTO songs(id,folder_id,album_id,artist_id,path,mtime,size,title,duration,created) VALUES(%d,1,1,1,'/m/%d.mp3',0,1,'s%d',200,0)`, i, i, i),
		} {
			if _, err := g.st.DB.Exec(q); err != nil {
				t.Fatal(err)
			}
		}
	}
	ann, bob, cara := g.users["ann"], g.users["bob"], g.users["cara"]
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	o := g.h.AddOutput(ctx, ann, "lp", "Speaker")
	go func() { // the driver's side: read what the speaker is told
		for {
			select {
			case <-o.Changes():
			case <-o.Done():
				return
			}
		}
	}()
	speaker := func(shared bool, host string) func(map[string]any) bool {
		return func(m map[string]any) bool {
			list, _ := m["d"].([]any)
			for _, d := range list {
				if d := d.(map[string]any); d["id"] == "speaker-lp" {
					return (d["shared"] == true) == shared && (host == "" || d["host"] == host)
				}
			}
			return false
		}
	}

	aphone := g.dial("as=ann&device=ap&type=web&name=Ann")
	bphone := g.dial("as=bob&device=bp&type=web&name=Bob")
	bphone.until("the free speaker, as a plain device", speaker(false, ""))

	// Free: bob's pick takes it from ann's room and plays there.
	bphone.send(`{"t":"cmd","c":"set_queue","ids":[7,8],"index":0}`)
	bphone.send(`{"t":"cmd","c":"transfer","device":"speaker-lp","play":true}`)
	bphone.until("playing on the speaker", func(m map[string]any) bool {
		s, _ := m["s"].(map[string]any)
		return m["t"] == "state" && s["active"] == "speaker-lp" && s["playing"] == true
	})
	if o.User().ID != bob.ID || g.active(ann.ID) != "" {
		t.Fatalf("holder %s, ann's active %q", o.User().Name, g.active(ann.ID))
	}

	// Busy: ann sees whose it is, and her pick asks bob.
	aphone.until("bob listening on it", speaker(true, "bob"))
	if g.h.SpeakerAccess("speaker-lp", ann, true, false) || !g.h.SpeakerAccess("speaker-lp", ann, false, false) {
		t.Error("ann may change, or may not read, the speaker bob listens on")
	}
	aphone.send(`{"t":"cmd","c":"transfer","device":"speaker-lp","play":true}`)
	rq := bphone.until("the request", func(m map[string]any) bool { return m["t"] == "takeover" })
	if rq["from"] != "ann" || rq["tv"] != "Speaker" {
		t.Fatalf("request %v", rq)
	}
	bphone.send(fmt.Sprintf(`{"t":"cmd","c":"takeanswer","rid":%v,"on":false}`, rq["rid"]))
	if r := aphone.until("the answer", func(m map[string]any) bool { return m["t"] == "takeresult" }); r["ok"] != false {
		t.Fatalf("answer %v", r)
	}

	// Bob's phone goes; the speaker plays on. With nobody of bob's to ask, cara gets it.
	bphone.ws.CloseNow()
	time.Sleep(100 * time.Millisecond)
	cphone := g.dial("as=cara&device=cp&type=web&name=Cara")
	cphone.until("bob listening on it", speaker(true, "bob"))
	cphone.send(`{"t":"cmd","c":"set_queue","ids":[8],"index":0}`)
	cphone.send(`{"t":"cmd","c":"requesttake","device":"speaker-lp","play":true}`)
	if r := cphone.until("the result", func(m map[string]any) bool { return m["t"] == "takeresult" }); r["ok"] != true {
		t.Fatalf("result %v", r)
	}
	if o.User().ID != cara.ID || g.active(cara.ID) != "speaker-lp" || g.active(bob.ID) != "" {
		t.Fatalf("holder %s, cara %q, bob %q", o.User().Name, g.active(cara.ID), g.active(bob.ID))
	}

	// Paused, it is free again: a station started from ann's phone brings it to her.
	cphone.send(`{"t":"cmd","c":"pause"}`)
	// Ann can still have a "free" event from the previous handover buffered.
	cphone.until("confirmed pause", func(m map[string]any) bool {
		s, _ := m["s"].(map[string]any)
		return m["t"] == "state" && s["active"] == "speaker-lp" && s["playing"] == false
	})
	aphone.until("free again", speaker(false, ""))
	if !g.h.SpeakerAccess("speaker-lp", ann, true, true) || o.User().ID != ann.ID {
		t.Error("a free speaker did not come to the one who started a station on it")
	}
}

// A hidden speaker is in nobody's list and cannot be picked; shown again, it is back.
func TestHiddenSpeaker(t *testing.T) {
	g := newRig(t, "ann", "bob")
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	o := g.h.AddOutput(ctx, g.users["ann"], "tv", "Sharp · DLNA")
	go func() {
		for {
			select {
			case <-o.Changes():
			case <-o.Done():
				return
			}
		}
	}()
	listed := func(m map[string]any) (bool, bool) {
		if m["t"] != "devices" {
			return false, false
		}
		list, _ := m["d"].([]any)
		for _, d := range list {
			if d.(map[string]any)["id"] == "speaker-tv" {
				return true, true
			}
		}
		return true, false
	}
	aphone := g.dial("as=ann&device=ap&type=web&name=Ann")
	bphone := g.dial("as=bob&device=bp&type=web&name=Bob")
	bphone.until("the speaker", func(m map[string]any) bool { d, in := listed(m); return d && in })
	if err := g.h.HideSpeaker("speaker-tv", true); err != nil {
		t.Fatal(err)
	}
	for _, c := range []client{aphone, bphone} { // the holder's own list too
		c.until("the speaker gone", func(m map[string]any) bool { d, in := listed(m); return d && !in })
	}
	bphone.send(`{"t":"cmd","c":"transfer","device":"speaker-tv","play":true}`)
	time.Sleep(150 * time.Millisecond)
	if o.User().Name != "ann" || g.h.SpeakerAccess("speaker-tv", g.users["bob"], false, false) {
		t.Fatal("a hidden speaker was taken or reached")
	}
	if s := g.h.Speakers(); len(s) != 1 || !s[0].Hidden || !s[0].Found {
		t.Fatalf("admin list %+v", s)
	}
	// Hidden across a restart: a new hub reads it back.
	if !New(g.st).speakerHidden("speaker-tv") {
		t.Fatal("not kept")
	}
	if err := g.h.HideSpeaker("speaker-tv", false); err != nil {
		t.Fatal(err)
	}
	bphone.until("the speaker back", func(m map[string]any) bool { d, in := listed(m); return d && in })
}

// An account hides a device from its own list only: it is marked hidden for that account, and for nobody else.
func TestHideDevicePerAccount(t *testing.T) {
	g := newRig(t, "ann", "bob")
	g.dial("as=ann&device=tv1&type=tv&name=TV")
	aphone := g.dial("as=ann&device=ap&type=web&name=Ann")
	aweb := g.dial("as=ann&device=aw&type=web&name=Web")
	hidden := func(want bool) func(map[string]any) bool {
		return func(m map[string]any) bool {
			list, _ := m["d"].([]any)
			for _, d := range list {
				if d := d.(map[string]any); d["id"] == "tv1" {
					return (d["hidden"] == true) == want
				}
			}
			return false
		}
	}
	aweb.until("the TV", hidden(false))
	aphone.send(`{"t":"cmd","c":"hidedevice","device":"tv1","on":true}`)
	aweb.until("hidden on the account's other device too", hidden(true))
	aphone.send(`{"t":"cmd","c":"hidedevice","device":"tv1","on":false}`)
	aweb.until("shown again", hidden(false))
}

// A speaker's own keys play in its guest session: the holder's queue stays, and the speaker is free to pick.
func TestKeyPlaysInTheSpeakersOwnSession(t *testing.T) {
	g := newRig(t, "ann")
	guest, err := g.st.Guest("speaker-linkplay-test")
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	o := g.h.AddOutput(ctx, g.users["ann"], "linkplay-test", "Test")
	defer o.Close()
	mine := g.h.room(g.users["ann"].ID)
	mine.mu.Lock()
	mine.s.Queue, mine.s.Active, mine.s.Playing = []int64{1, 2}, "speaker-linkplay-test", true
	mine.mu.Unlock()
	o.Recall(guest, []int64{9}, "key")
	mine.mu.Lock()
	queue, active := len(mine.s.Queue), mine.s.Active
	mine.mu.Unlock()
	if queue != 2 || active != "" || o.User().ID != guest.ID || o.busy() {
		t.Fatalf("queue %d, active %q, holder %s, busy %v", queue, active, o.User().Name, o.busy())
	}
}
