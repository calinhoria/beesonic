package yt

import (
	"context"
	"errors"
	"log"
	"os"
	"path/filepath"
	"strconv"

	"time"

	"beesonic/internal/store"
)

// The download queue: every download (a searched song, a played song, a whole playlist) is an item in the database,
// and one loop hands out its songs to yt-dlp, `parallel` at a time (1 by default), in queue order. An item can be
// paused, resumed or cancelled; a played song goes to the front.

type queue struct {
	wake     chan struct{}
	active   int // songs being worked on (guarded by Manager.mu)
	parallel int
}

const parallelKey = "yt_parallel"

func (m *Manager) startQueue() {
	n, _ := strconv.Atoi(m.st.Setting(parallelKey))
	m.q = queue{wake: make(chan struct{}, 1), parallel: clampParallel(n)}
	m.st.DLRecover() // what a restart interrupted goes back in the queue
	go m.loop()
	m.poke()
}

func clampParallel(n int) int { return min(max(n, 1), 4) }

func (m *Manager) poke() {
	select {
	case m.q.wake <- struct{}{}:
	default:
	}
}

func (m *Manager) loop() {
	tick := time.NewTicker(time.Minute)
	for {
		select {
		case <-m.q.wake:
		case <-tick.C:
		}
		m.fill()
	}
}

// fill starts queued songs until `parallel` are running or the queue is empty. Only the loop calls it.
func (m *Manager) fill() {
	for {
		m.mu.Lock()
		full := m.q.active >= m.q.parallel
		m.mu.Unlock()
		if full {
			return
		}
		t, err := m.st.DLClaim()
		if err != nil {
			return // nothing queued
		}
		m.mu.Lock()
		m.q.active++
		m.mu.Unlock()
		m.itemChanged(t.ItemID)
		go m.runTrack(t)
	}
}

// runTrack downloads one queued song and records how it ended.
func (m *Manager) runTrack(t *store.DLTrack) {
	defer func() {
		m.mu.Lock()
		m.q.active--
		m.mu.Unlock()
		m.poke()
	}()
	if sid := m.InLibrary(t.YTID); sid != 0 {
		m.trackEnd(t, "done", "", sid)
		return
	}
	if m.Backend("") == nil {
		m.trackEnd(t, "error", "no YouTube backend is available", 0)
		return
	}
	m.mu.Lock()
	if _, ok := m.meta[t.YTID]; !ok {
		m.meta[t.YTID] = Track{ID: t.YTID, Title: t.Title, Artist: t.Artist, Duration: t.Duration, Cover: t.Cover}
	}
	j, own := m.jobs[t.YTID], false
	if j == nil { // (another item may already be fetching the same video: then wait for it)
		own = true
		sid := t.SongID
		if sid == 0 {
			sid = m.st.SongByYTID(t.YTID).Placeholder
		}
		ctx, cancel := context.WithCancel(context.Background())
		j = &job{id: t.YTID, songID: sid, itemID: t.ItemID, tmp: filepath.Join(m.work, t.YTID), started: make(chan struct{}),
			finished: make(chan struct{}), ctx: ctx, cancel: cancel}
		m.jobs[t.YTID] = j
	}
	m.mu.Unlock()
	if own {
		m.fetch(j)
	} else {
		<-j.finished
	}
	m.mu.Lock()
	stopped := j.stopped
	m.mu.Unlock()
	switch {
	case j.err == nil:
		m.trackEnd(t, "done", "", j.songID)
	case stopped: // by pause / cancel
		if it, _ := m.st.DLItem(t.ItemID); it.State == "canceled" {
			if own {
				m.dropPlaceholder(j.songID)
				m.emit(j, "error", 0)
			}
			m.trackEnd(t, "canceled", "", 0)
			return
		}
		if own {
			m.emit(j, "queued", 0)
		}
		m.st.DLTrackEnd(t.ID, "pending", "", 0)
		m.itemChanged(t.ItemID)
	default:
		if own {
			m.dropPlaceholder(j.songID)
		}
		m.trackEnd(t, "error", j.err.Error(), 0)
	}
}

// fetch runs yt-dlp for one video and moves the result into the library.
func (m *Manager) fetch(j *job) {
	m.sc.Hold()
	defer m.sc.Release()
	m.emit(j, "downloading", 0)
	err := m.fetchAudio(j)
	m.mu.Lock()
	stopped := j.stopped
	m.mu.Unlock()
	if err == nil {
		err = m.finish(j)
	} else if stopped {
		err = context.Canceled
	}
	j.err = err
	switch {
	case err == nil:
		m.emit(j, "done", 100)
	case !stopped:
		log.Printf("yt: %s failed: %v", j.id, err)
		m.emit(j, "error", 0)
	}
	m.mu.Lock()
	delete(m.jobs, j.id)
	m.mu.Unlock()
	close(j.finished)
	j.cancel()
	_ = os.RemoveAll(j.tmp)
}

// dropPlaceholder removes the song row of a download that will not happen (failed or cancelled).
func (m *Manager) dropPlaceholder(sid int64) {
	if sid == 0 || !IsPlaceholder(m.st.SongPathByID(sid)) {
		return
	}
	_ = m.st.DeleteSong(sid)
	if m.OnFail != nil {
		m.OnFail(sid)
	}
}

// trackEnd records a song's outcome and closes its item once no song of it is left.
func (m *Manager) trackEnd(t *store.DLTrack, state, errMsg string, sid int64) {
	m.st.DLTrackEnd(t.ID, state, errMsg, sid)
	if m.st.DLRecount(t.ItemID) == 0 {
		m.finishItem(t.ItemID)
	}
	m.itemChanged(t.ItemID)
}

// finishItem marks a queued/running item whose songs all ended: a batch writes its playlist first, unless only the
// songs were asked for.
func (m *Manager) finishItem(id int64) {
	it, err := m.st.DLItem(id)
	if err != nil || (it.State != "queued" && it.State != "running") {
		return
	}
	tracks, _ := m.st.DLTracks(id)
	if it.Kind != "batch" {
		if it.Done > 0 {
			m.st.DLSetState(id, "done", "")
		} else if len(tracks) > 0 {
			m.st.DLSetState(id, "error", tracks[0].Error)
		} else {
			m.st.DLSetState(id, "error", "nothing to download")
		}
		return
	}
	var files []string
	for _, t := range tracks {
		if t.State != "done" || t.SongID == 0 {
			continue
		}
		if p := m.st.SongPathByID(t.SongID); p != "" && !IsPlaceholder(p) {
			if rel, err := filepath.Rel(m.music, p); err == nil {
				files = append(files, rel)
			}
		}
	}
	if len(files) == 0 {
		m.st.DLSetState(id, "error", "no song could be downloaded")
		return
	}
	if m.OnBatchDone != nil && it.Source != SourceSongs {
		if err := m.OnBatchDone(it, files); err != nil {
			m.st.DLSetState(id, "error", err.Error())
			return
		}
	}
	m.st.DLSetState(id, "done", "")
}

func (m *Manager) itemChanged(id int64) {
	if m.OnItem == nil {
		return
	}
	if it, err := m.st.DLItem(id); err == nil {
		m.OnItem(it)
	}
}

// ---- adding ----

func (m *Manager) add(it store.DLItem, tracks []Track, songIDs []int64, front bool) (store.DLItem, error) {
	ts := make([]store.DLTrack, len(tracks))
	m.mu.Lock()
	for i, t := range tracks {
		ts[i] = store.DLTrack{YTID: t.ID, Title: t.Title, Artist: t.Artist, Duration: t.Duration, Cover: t.Cover}
		if songIDs != nil {
			ts[i].SongID = songIDs[i]
		}
		if _, ok := m.meta[t.ID]; !ok {
			m.meta[t.ID] = t
		}
	}
	m.mu.Unlock()
	if err := m.st.DLAdd(&it, ts, front); err != nil {
		return it, err
	}
	m.itemChanged(it.ID)
	m.poke()
	return it, nil
}

// Download queues one video (a search result) and returns its song id, which can be queued for playing at once:
// the placeholder becomes the real song when the download ends.
func (m *Manager) Download(t Track, who Who) (sid int64, inLibrary bool, err error) {
	if !idRe.MatchString(t.ID) {
		return 0, false, errors.New("bad video id")
	}
	if sid := m.InLibrary(t.ID); sid != 0 {
		return sid, true, nil
	}
	m.mu.Lock()
	m.meta[t.ID] = t
	m.mu.Unlock()
	if sid, err = m.songFor(t); err != nil {
		return 0, false, err
	}
	if m.st.DLOpen("single", t.ID) == 0 {
		it := store.DLItem{Kind: "single", YTID: t.ID, Title: t.Title, Artist: t.Artist, Cover: t.Cover, UserID: who.User, Source: who.Source}
		if _, err := m.add(it, []Track{t}, []int64{sid}, false); err != nil {
			return 0, false, err
		}
	}
	return sid, false, nil
}

// SourceSongs marks a batch that downloads a playlist's songs without adding the playlist to the library.
const SourceSongs = "songs"

// AddBatch queues a whole playlist (id: the page id it was opened with). A batch already in the queue is returned;
// one that was only downloading the songs gets the playlist too when that is now asked for.
func (m *Manager) AddBatch(id string, p *Playlist, who Who) (store.DLItem, error) {
	if open := m.st.DLOpen("batch", id); open != 0 {
		it, err := m.st.DLItem(open)
		if err == nil && it.Source == SourceSongs && who.Source != SourceSongs {
			if err = m.st.DLSetSource(open, who.Source); err == nil {
				it.Source = who.Source
				m.itemChanged(open)
			}
		}
		return it, err
	}
	var tracks []Track
	for _, t := range p.Tracks {
		if idRe.MatchString(t.ID) {
			tracks = append(tracks, t)
		}
	}
	if len(tracks) == 0 {
		return store.DLItem{}, errors.New("empty playlist")
	}
	it := store.DLItem{Kind: "batch", YTID: id, Title: p.Title, Artist: p.Author, Cover: p.Cover, UserID: who.User, Source: who.Source}
	return m.add(it, tracks, nil, false)
}

// Play puts a song the user started playing at the front of the queue, with the next two of its list right behind.
func (m *Manager) Play(id string, sid int64, user int64) {
	m.mu.Lock()
	order := append([]string{id}, m.after[id]...)
	m.mu.Unlock()
	for i := len(order) - 1; i >= 0; i-- { // each goes before everything, so the played song ends up first
		vid := order[i]
		if m.InLibrary(vid) != 0 {
			continue
		}
		if open := m.st.DLOpen("single", vid); open != 0 {
			m.st.DLToFront(open)
			m.itemChanged(open)
			continue
		}
		m.mu.Lock()
		t := m.meta[vid]
		m.mu.Unlock()
		if t.ID == "" {
			t = Track{ID: vid, Title: vid}
		}
		s := sid
		if vid != id || s == 0 {
			var err error
			if s, err = m.songFor(t); err != nil {
				continue
			}
		}
		it := store.DLItem{Kind: "single", YTID: vid, Title: t.Title, Artist: t.Artist, Cover: t.Cover, UserID: user, Source: "play"}
		_, _ = m.add(it, []Track{t}, []int64{s}, true)
	}
	m.poke()
}

// ---- control ----

func (m *Manager) killItem(id int64) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, j := range m.jobs {
		if j.itemID == id {
			j.stopped = true
			j.cancel()
		}
	}
}

// Pause stops an item; its running song goes back to waiting and the next item starts.
func (m *Manager) Pause(id int64) {
	if m.st.DLPause(id) {
		m.killItem(id)
		m.itemChanged(id)
		m.poke()
	}
}

// Resume puts a paused item back in the queue.
func (m *Manager) Resume(id int64) {
	if m.st.DLResume(id) {
		if m.st.DLRecount(id) == 0 { // everything ended while it was paused
			m.finishItem(id)
		}
		m.itemChanged(id)
		m.poke()
	}
}

// Cancel drops an item: songs already downloaded stay in the library, the rest is not fetched, no playlist is written.
func (m *Manager) Cancel(id int64) {
	if !m.st.DLSetState(id, "canceled", "") {
		return
	}
	for _, sid := range m.st.DLCancelTracks(id) {
		m.dropPlaceholder(sid)
	}
	m.killItem(id)
	m.st.DLRecount(id)
	m.itemChanged(id)
	m.poke()
}

func (m *Manager) PauseAll() {
	for _, id := range m.st.DLOpenItems("") {
		m.Pause(id)
	}
}

// ResumeAll resumes paused items and retries failed ones.
func (m *Manager) ResumeAll() {
	for _, id := range m.st.DLOpenItems("paused") {
		m.Resume(id)
	}
	for _, id := range m.st.DLRetryFailed() {
		m.st.DLRecount(id)
		m.itemChanged(id)
	}
	m.poke()
}

func (m *Manager) CancelAll() {
	for _, id := range m.st.DLOpenItems("") {
		m.Cancel(id)
	}
}

// Parallel is how many songs download at the same time.
func (m *Manager) Parallel() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.q.parallel
}

func (m *Manager) SetParallel(n int) {
	n = clampParallel(n)
	_ = m.st.SetSetting(parallelKey, strconv.Itoa(n))
	m.mu.Lock()
	m.q.parallel = n
	m.mu.Unlock()
	m.poke()
}

// ItemLive is the song of an item being fetched right now and its progress.
func (m *Manager) ItemLive(itemID int64) (Progress, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, p := range m.prog {
		if p.Item == itemID {
			return p, true
		}
	}
	return Progress{}, false
}

func (m *Manager) jobOf(id string) *job {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.jobs[id]
}
