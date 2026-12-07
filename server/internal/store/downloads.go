package store

import (
	"database/sql"
	"time"
)

// The YouTube download queue. An item is either a single song or a batch (a playlist); its songs are tracks.
// The downloader takes the first pending track of the first queued item (by pos) until it runs out.
//
// item state:  queued | running | paused | done | error | canceled
// track state: pending | running | done | error | canceled

func migrateDL(db *sql.DB) {
	_, _ = db.Exec(`DROP TABLE IF EXISTS yt_downloads`) // the first, flat download log (never shipped with data)
	_, _ = db.Exec(`CREATE TABLE IF NOT EXISTS dl_items(
  id INTEGER PRIMARY KEY, kind TEXT NOT NULL, yt_id TEXT NOT NULL, title TEXT NOT NULL DEFAULT '', artist TEXT NOT NULL DEFAULT '',
  cover TEXT NOT NULL DEFAULT '', user_id INTEGER NOT NULL DEFAULT 0, source TEXT NOT NULL DEFAULT '', state TEXT NOT NULL,
  error TEXT NOT NULL DEFAULT '', pos INTEGER NOT NULL, total INTEGER NOT NULL DEFAULT 0, done INTEGER NOT NULL DEFAULT 0,
  failed INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL, started INTEGER NOT NULL DEFAULT 0, finished INTEGER NOT NULL DEFAULT 0)`)
	_, _ = db.Exec(`CREATE INDEX IF NOT EXISTS dl_items_active ON dl_items(pos) WHERE state IN ('queued','running','paused')`)
	_, _ = db.Exec(`CREATE INDEX IF NOT EXISTS dl_items_finished ON dl_items(finished DESC, id DESC) WHERE state IN ('done','error','canceled')`)
	_, _ = db.Exec(`CREATE TABLE IF NOT EXISTS dl_tracks(
  id INTEGER PRIMARY KEY, item_id INTEGER NOT NULL, idx INTEGER NOT NULL, yt_id TEXT NOT NULL, title TEXT NOT NULL DEFAULT '',
  artist TEXT NOT NULL DEFAULT '', duration INTEGER NOT NULL DEFAULT 0, cover TEXT NOT NULL DEFAULT '',
  state TEXT NOT NULL DEFAULT 'pending', error TEXT NOT NULL DEFAULT '', song_id INTEGER NOT NULL DEFAULT 0)`)
	_, _ = db.Exec(`CREATE INDEX IF NOT EXISTS dl_tracks_item ON dl_tracks(item_id, idx)`)
	_, _ = db.Exec(`CREATE INDEX IF NOT EXISTS dl_tracks_open ON dl_tracks(yt_id) WHERE state IN ('pending','running')`)
}

// DLItem is one queue entry: a single song or a playlist batch.
type DLItem struct {
	ID       int64     `json:"id"`
	Kind     string    `json:"kind"` // single | batch
	YTID     string    `json:"ytId"` // the video (single) or playlist (batch)
	Title    string    `json:"title"`
	Artist   string    `json:"artist"`
	Cover    string    `json:"cover,omitempty"`
	UserID   int64     `json:"-"`
	User     string    `json:"user,omitempty"`
	Source   string    `json:"source"` // search | play | playlist
	State    string    `json:"state"`
	Error    string    `json:"error,omitempty"`
	Total    int       `json:"total"`
	Done     int       `json:"done"`
	Failed   int       `json:"failed"`
	Created  int64     `json:"created"`
	Started  int64     `json:"started,omitempty"`
	Finished int64     `json:"finished,omitempty"`
	SongID   int64     `json:"song,omitempty"` // single: its song
	Tracks   []DLTrack `json:"tracks,omitempty"`
	// live: the song being fetched right now and its progress
	Current string  `json:"current,omitempty"`
	Pct     float64 `json:"pct,omitempty"`
	Stage   string  `json:"stage,omitempty"` // downloading | converting
}

// DLTrack is one song of an item.
type DLTrack struct {
	ID       int64   `json:"id"`
	ItemID   int64   `json:"-"`
	Idx      int     `json:"idx"`
	YTID     string  `json:"ytId"`
	Title    string  `json:"title"`
	Artist   string  `json:"artist"`
	Duration int     `json:"duration,omitempty"`
	Cover    string  `json:"cover,omitempty"`
	State    string  `json:"state"`
	Error    string  `json:"error,omitempty"`
	SongID   int64   `json:"song,omitempty"`
	Pct      float64 `json:"pct,omitempty"`
}

func isFinal(state string) bool { return state == "done" || state == "error" || state == "canceled" }

// DLAdd queues an item with its tracks, at the end or (front) before everything else. IDs are filled in.
func (s *Store) DLAdd(it *DLItem, tracks []DLTrack, front bool) error {
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var pos int64
	q := `SELECT COALESCE(MAX(pos),0)+1 FROM dl_items WHERE state IN ('queued','running','paused')`
	if front {
		q = `SELECT COALESCE(MIN(pos),1)-1 FROM dl_items WHERE state IN ('queued','running','paused')`
	}
	if err := tx.QueryRow(q).Scan(&pos); err != nil {
		return err
	}
	it.State, it.Total, it.Created = "queued", len(tracks), time.Now().Unix()
	res, err := tx.Exec(`INSERT INTO dl_items(kind,yt_id,title,artist,cover,user_id,source,state,pos,total,created) VALUES(?,?,?,?,?,?,?,?,?,?,?)`,
		it.Kind, it.YTID, it.Title, it.Artist, it.Cover, it.UserID, it.Source, it.State, pos, it.Total, it.Created)
	if err != nil {
		return err
	}
	if it.ID, err = res.LastInsertId(); err != nil {
		return err
	}
	for i := range tracks {
		t := &tracks[i]
		t.ItemID, t.Idx, t.State = it.ID, i, "pending"
		res, err := tx.Exec(`INSERT INTO dl_tracks(item_id,idx,yt_id,title,artist,duration,cover,song_id) VALUES(?,?,?,?,?,?,?,?)`,
			t.ItemID, t.Idx, t.YTID, t.Title, t.Artist, t.Duration, t.Cover, t.SongID)
		if err != nil {
			return err
		}
		t.ID, _ = res.LastInsertId()
	}
	return tx.Commit()
}

// DLOpen returns the unfinished item of this kind for a video (single) or playlist (batch), or 0.
func (s *Store) DLOpen(kind, ytID string) int64 {
	var id int64
	_ = s.DB.QueryRow(`SELECT id FROM dl_items WHERE kind=? AND yt_id=? AND state IN ('queued','running','paused') ORDER BY id LIMIT 1`, kind, ytID).Scan(&id)
	return id
}

// DLSetSource changes what a queue item was asked for.
func (s *Store) DLSetSource(id int64, source string) error {
	_, err := s.DB.Exec(`UPDATE dl_items SET source=? WHERE id=?`, source, id)
	return err
}

// DLPause pauses a queued or running item; DLResume puts a paused one back in the queue.
func (s *Store) DLPause(id int64) bool {
	r, err := s.DB.Exec(`UPDATE dl_items SET state='paused' WHERE id=? AND state IN ('queued','running')`, id)
	return err == nil && affected(r)
}

func (s *Store) DLResume(id int64) bool {
	r, err := s.DB.Exec(`UPDATE dl_items SET state='queued' WHERE id=? AND state='paused'`, id)
	return err == nil && affected(r)
}

func affected(r sql.Result) bool { n, _ := r.RowsAffected(); return n > 0 }

// DLToFront moves an unfinished item before every other one (and un-pauses it).
func (s *Store) DLToFront(id int64) {
	_, _ = s.DB.Exec(`UPDATE dl_items SET pos=(SELECT COALESCE(MIN(pos),1)-1 FROM dl_items WHERE state IN ('queued','running','paused')),
  state=CASE WHEN state='paused' THEN 'queued' ELSE state END WHERE id=? AND state IN ('queued','running','paused')`, id)
}

// DLClaim marks the next pending track (first queued item by pos, then track order) running and returns it.
func (s *Store) DLClaim() (*DLTrack, error) {
	t := &DLTrack{}
	err := s.DB.QueryRow(`SELECT t.id,t.item_id,t.idx,t.yt_id,t.title,t.artist,t.duration,t.cover,t.song_id
  FROM dl_tracks t JOIN dl_items i ON i.id=t.item_id
  WHERE i.state IN ('queued','running') AND t.state='pending' ORDER BY i.pos, t.idx LIMIT 1`).
		Scan(&t.ID, &t.ItemID, &t.Idx, &t.YTID, &t.Title, &t.Artist, &t.Duration, &t.Cover, &t.SongID)
	if err != nil {
		return nil, err // sql.ErrNoRows: nothing to do
	}
	t.State = "running"
	if _, err := s.DB.Exec(`UPDATE dl_tracks SET state='running' WHERE id=?`, t.ID); err != nil {
		return nil, err
	}
	_, err = s.DB.Exec(`UPDATE dl_items SET state='running', started=CASE WHEN started=0 THEN ? ELSE started END WHERE id=? AND state='queued'`, time.Now().Unix(), t.ItemID)
	return t, err
}

// DLTrackEnd records how a track ended: done (with its song), error, or back to pending (paused).
func (s *Store) DLTrackEnd(id int64, state, errMsg string, songID int64) {
	_, _ = s.DB.Exec(`UPDATE dl_tracks SET state=?, error=?, song_id=CASE WHEN ?<>0 THEN ? ELSE song_id END WHERE id=?`, state, errMsg, songID, songID, id)
}

// DLRecount refreshes an item's counters and reports how many of its tracks are still pending or running.
func (s *Store) DLRecount(itemID int64) (open int) {
	_, _ = s.DB.Exec(`UPDATE dl_items SET
  done=(SELECT COUNT(*) FROM dl_tracks WHERE item_id=? AND state='done'),
  failed=(SELECT COUNT(*) FROM dl_tracks WHERE item_id=? AND state='error') WHERE id=?`, itemID, itemID, itemID)
	_ = s.DB.QueryRow(`SELECT COUNT(*) FROM dl_tracks WHERE item_id=? AND state IN ('pending','running')`, itemID).Scan(&open)
	return
}

// DLSetState moves an item to a state; final states stamp the finish time. Only unfinished items move.
func (s *Store) DLSetState(id int64, state, errMsg string) bool {
	fin := int64(0)
	if isFinal(state) {
		fin = time.Now().Unix()
	}
	r, err := s.DB.Exec(`UPDATE dl_items SET state=?, error=?, finished=? WHERE id=? AND state IN ('queued','running','paused')`, state, errMsg, fin, id)
	if err != nil {
		return false
	}
	n, _ := r.RowsAffected()
	return n > 0
}

// DLCancelTracks cancels an item's pending tracks and returns their song ids (placeholders to drop).
func (s *Store) DLCancelTracks(itemID int64) []int64 {
	var ids []int64
	rows, err := s.DB.Query(`SELECT song_id FROM dl_tracks WHERE item_id=? AND state='pending' AND song_id<>0`, itemID)
	if err == nil {
		for rows.Next() {
			var id int64
			if rows.Scan(&id) == nil {
				ids = append(ids, id)
			}
		}
		rows.Close()
	}
	_, _ = s.DB.Exec(`UPDATE dl_tracks SET state='canceled' WHERE item_id=? AND state='pending'`, itemID)
	return ids
}

// DLRetryFailed puts failed downloads back at the end of the queue: items that failed, and finished playlists with
// failed songs. Their failed songs go back to pending (the placeholder of a failed song was removed, so it starts
// over as a new song); songs already downloaded stay done. Returns the items requeued.
func (s *Store) DLRetryFailed() []int64 {
	tx, err := s.DB.Begin()
	if err != nil {
		return nil
	}
	defer tx.Rollback()
	rows, err := tx.Query(`SELECT id FROM dl_items WHERE state='error' OR (state='done' AND failed>0) ORDER BY finished, id`)
	if err != nil {
		return nil
	}
	var ids []int64
	for rows.Next() {
		var id int64
		if rows.Scan(&id) == nil {
			ids = append(ids, id)
		}
	}
	rows.Close()
	for _, id := range ids {
		if _, err := tx.Exec(`UPDATE dl_tracks SET state='pending', error='', song_id=0 WHERE item_id=? AND state='error'`, id); err != nil {
			return nil
		}
		if _, err := tx.Exec(`UPDATE dl_items SET state='queued', error='', finished=0,
  pos=(SELECT COALESCE(MAX(pos),0)+1 FROM dl_items) WHERE id=?`, id); err != nil {
			return nil
		}
	}
	if tx.Commit() != nil {
		return nil
	}
	return ids
}

// DLOpenItems lists the ids of unfinished items, optionally only those in one state.
func (s *Store) DLOpenItems(state string) []int64 {
	q := `SELECT id FROM dl_items WHERE state IN ('queued','running','paused') ORDER BY pos`
	args := []any{}
	if state != "" {
		q = `SELECT id FROM dl_items WHERE state=? ORDER BY pos`
		args = append(args, state)
	}
	rows, err := s.DB.Query(q, args...)
	if err != nil {
		return nil
	}
	defer rows.Close()
	var out []int64
	for rows.Next() {
		var id int64
		if rows.Scan(&id) == nil {
			out = append(out, id)
		}
	}
	return out
}

// DLRecover puts what a restart interrupted back in the queue (paused items stay paused).
func (s *Store) DLRecover() {
	_, _ = s.DB.Exec(`UPDATE dl_tracks SET state='pending' WHERE state='running'`)
	_, _ = s.DB.Exec(`UPDATE dl_items SET state='queued' WHERE state='running'`)
}

const dlCols = `i.id,i.kind,i.yt_id,i.title,i.artist,i.cover,i.user_id,COALESCE(u.name,''),i.source,i.state,i.error,i.total,i.done,i.failed,
  i.created,i.started,i.finished,CASE WHEN i.kind='single' THEN COALESCE((SELECT song_id FROM dl_tracks WHERE item_id=i.id LIMIT 1),0) ELSE 0 END`

func scanItem(sc interface{ Scan(...any) error }) (DLItem, error) {
	var d DLItem
	err := sc.Scan(&d.ID, &d.Kind, &d.YTID, &d.Title, &d.Artist, &d.Cover, &d.UserID, &d.User, &d.Source, &d.State, &d.Error,
		&d.Total, &d.Done, &d.Failed, &d.Created, &d.Started, &d.Finished, &d.SongID)
	return d, err
}

// DLItem returns one item (without tracks).
func (s *Store) DLItem(id int64) (DLItem, error) {
	return scanItem(s.DB.QueryRow(`SELECT `+dlCols+` FROM dl_items i LEFT JOIN users u ON u.id=i.user_id WHERE i.id=?`, id))
}

// DLList pages unfinished items in queue order (active) or finished ones, newest first.
func (s *Store) DLList(active bool, offset, size int) ([]DLItem, int, error) {
	where, order := `i.state IN ('done','error','canceled')`, `i.finished DESC, i.id DESC`
	if active {
		where, order = `i.state IN ('queued','running','paused')`, `i.pos`
	}
	var total int
	if err := s.DB.QueryRow(`SELECT COUNT(*) FROM dl_items i WHERE ` + where).Scan(&total); err != nil {
		return nil, 0, err
	}
	rows, err := s.DB.Query(`SELECT `+dlCols+` FROM dl_items i LEFT JOIN users u ON u.id=i.user_id WHERE `+where+` ORDER BY `+order+` LIMIT ? OFFSET ?`, size, offset)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	out := []DLItem{}
	for rows.Next() {
		d, err := scanItem(rows)
		if err != nil {
			return nil, 0, err
		}
		out = append(out, d)
	}
	return out, total, rows.Err()
}

// DLTracks lists an item's songs in order.
func (s *Store) DLTracks(itemID int64) ([]DLTrack, error) {
	rows, err := s.DB.Query(`SELECT id,item_id,idx,yt_id,title,artist,duration,cover,state,error,song_id FROM dl_tracks WHERE item_id=? ORDER BY idx`, itemID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []DLTrack{}
	for rows.Next() {
		var t DLTrack
		if err := rows.Scan(&t.ID, &t.ItemID, &t.Idx, &t.YTID, &t.Title, &t.Artist, &t.Duration, &t.Cover, &t.State, &t.Error, &t.SongID); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}
