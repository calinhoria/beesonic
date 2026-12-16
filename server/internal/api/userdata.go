package api

import (
	"net/http"
	"strconv"
	"strings"
	"time"

	"beesonic/internal/store"
)

func (s *Server) baseURL(r *http.Request) string {
	scheme := "http"
	if r.TLS != nil || r.Header.Get("X-Forwarded-Proto") == "https" {
		scheme = "https"
	}
	return scheme + "://" + r.Host
}

func (s *Server) userOut(u *store.User) User {
	return User{Username: u.Name, Email: u.Email, FirstName: u.FirstName, LastName: u.LastName, ScrobblingEnabled: true, AdminRole: u.Admin, SettingsRole: true,
		DownloadRole: true, PlaylistRole: true, CoverArtRole: u.Admin, CommentRole: true, StreamRole: true,
		ShareRole: true, UploadRole: false}
}

func (s *Server) playlistOut(p *store.Playlist, withSongs []*store.Song) Playlist {
	x := Playlist{ID: mk("pl", p.ID), Name: p.Name, Comment: p.Comment, Owner: p.Owner, Public: p.Public,
		SongCount: p.SongCount, Duration: p.Duration, Created: ts(p.Created), Changed: ts(p.Changed)}
	if p.SongCount > 0 {
		x.CoverArt = mk("pl", p.ID)
	}
	if withSongs != nil {
		x.Entry = s.children(withSongs)
	}
	return x
}

func (s *Server) shareOut(r *http.Request, sh *store.Share, uid int64) Share {
	x := Share{ID: sh.ID, URL: s.baseURL(r) + "/share/" + sh.ID, Description: sh.Description, Username: sh.Username,
		Created: ts(sh.Created), Expires: ts(sh.Expires), VisitCount: sh.Visits, LastVisited: ts(sh.LastVisit)}
	if songs, err := s.St.SongsByIDs(uid, sh.IDs); err == nil {
		x.Entry = s.children(songs)
	}
	return x
}

func (s *Server) starTargets(c *Ctx) (map[string][]int64, error) {
	out := map[string][]int64{}
	add := func(v string) error {
		k, id, ok := parseID(v)
		if !ok {
			return notFound("Item")
		}
		switch k {
		case "tr", "":
			out["song"] = append(out["song"], id)
		case "al":
			out["album"] = append(out["album"], id)
		case "ar":
			out["artist"] = append(out["artist"], id)
		case "pl":
			out["playlist"] = append(out["playlist"], id)
		}
		return nil
	}
	for _, p := range []string{"id", "albumId", "artistId"} {
		for _, v := range c.List(p) {
			if err := add(v); err != nil {
				return nil, err
			}
		}
	}
	if len(out) == 0 {
		return nil, missing("id")
	}
	return out, nil
}

func (s *Server) registerUserData() {
	star := func(on bool) handler {
		return func(c *Ctx, r *Response) error {
			t, err := s.starTargets(c)
			if err != nil {
				return err
			}
			for kind, ids := range t {
				for _, id := range ids {
					if err := s.St.SetStar(c.User.ID, kind, id, on); err != nil {
						return err
					}
				}
			}
			return nil
		}
	}
	s.reg("star", star(true))
	s.reg("unstar", star(false))
	s.reg("setRating", func(c *Ctx, r *Response) error {
		rating := c.Int("rating", -1)
		if rating < 0 || rating > 5 {
			return generic("rating must be 0-5")
		}
		t, err := s.starTargets(c)
		if err != nil {
			return err
		}
		for kind, ids := range t {
			for _, id := range ids {
				if err := s.St.SetRating(c.User.ID, kind, id, rating); err != nil {
					return err
				}
			}
		}
		return nil
	})
	s.reg("scrobble", func(c *Ctx, r *Response) error {
		ids := c.IDs("id", "tr")
		if len(ids) == 0 {
			return missing("id")
		}
		submit := !c.Has("submission") || c.Bool("submission")
		times := c.List("time")
		for i, id := range ids {
			if !submit {
				s.Hub.SetNow(c.User.ID, id, "rest")
				continue
			}
			t := time.Now().Unix()
			if i < len(times) {
				if ms, err := strconv.ParseInt(times[i], 10, 64); err == nil && ms > 0 {
					t = ms / 1000
				}
			}
			if err := s.St.RecordPlay(c.User.ID, id, t); err != nil {
				return notFound("Song")
			}
		}
		return nil
	})

	// ---- playlists ----
	s.reg("getPlaylists", func(c *Ctx, r *Response) error {
		list, err := s.St.Playlists(c.User.ID)
		if err != nil {
			return err
		}
		out := &Playlists{}
		for _, p := range list {
			out.Playlist = append(out.Playlist, s.playlistOut(p, nil))
		}
		r.Playlists = out
		return nil
	})
	s.reg("getPlaylist", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("id", "pl")
		if err != nil {
			return err
		}
		p, err := s.St.Playlist(c.User.ID, id)
		if err != nil {
			return notFound("Playlist")
		}
		songs, err := s.St.PlaylistSongs(c.User.ID, id)
		if err != nil {
			return err
		}
		x := s.playlistOut(p, append([]*store.Song{}, songs...))
		if marks, err := s.St.PlaylistMarks(c.User.ID); err == nil && marks[id].Starred > 0 {
			x.Starred = ts(marks[id].Starred)
		}
		r.Playlist = &x
		return nil
	})
	s.reg("createPlaylist", func(c *Ctx, r *Response) error {
		songs := c.IDs("songId", "tr")
		var id int64
		if pv := c.S1("playlistId"); pv != "" {
			pid, err := idOf(pv, "pl")
			if err != nil {
				return err
			}
			owner, err := s.St.PlaylistOwner(pid)
			if err != nil {
				return notFound("Playlist")
			}
			if owner != c.User.ID && !c.User.Admin {
				return forbidden()
			}
			if err := s.St.ReplacePlaylistSongs(pid, songs); err != nil {
				return err
			}
			if n := c.S1("name"); n != "" {
				_ = s.St.UpdatePlaylist(pid, store.PlaylistEdit{Name: &n})
			}
			id = pid
		} else {
			name, err := c.Need("name")
			if err != nil {
				return err
			}
			if id, err = s.St.CreatePlaylist(c.User.ID, name, songs); err != nil {
				return err
			}
		}
		p, err := s.St.Playlist(c.User.ID, id)
		if err != nil {
			return err
		}
		all, _ := s.St.PlaylistSongs(c.User.ID, id)
		x := s.playlistOut(p, append([]*store.Song{}, all...))
		r.Playlist = &x
		return nil
	})
	s.reg("updatePlaylist", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("playlistId", "pl")
		if err != nil {
			return err
		}
		owner, err := s.St.PlaylistOwner(id)
		if err != nil {
			return notFound("Playlist")
		}
		if owner != c.User.ID && !c.User.Admin {
			return forbidden()
		}
		e := store.PlaylistEdit{Add: c.IDs("songIdToAdd", "tr")}
		if c.Has("name") {
			v := c.S1("name")
			e.Name = &v
		}
		if c.Has("comment") {
			v := c.S1("comment")
			e.Comment = &v
		}
		if c.Has("public") {
			v := c.Bool("public")
			e.Public = &v
		}
		for _, v := range c.List("songIndexToRemove") {
			if n, err := strconv.Atoi(v); err == nil {
				e.RemoveIdx = append(e.RemoveIdx, n)
			}
		}
		return s.St.UpdatePlaylist(id, e)
	})
	s.reg("deletePlaylist", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("id", "pl")
		if err != nil {
			return err
		}
		owner, err := s.St.PlaylistOwner(id)
		if err != nil {
			return notFound("Playlist")
		}
		if owner != c.User.ID && !c.User.Admin {
			return forbidden()
		}
		return s.St.DeletePlaylist(id)
	})

	// ---- play queue (shared with the WebSocket sync hub) ----
	queue := func(c *Ctx, byIndex bool) (*PlayQueue, error) {
		st := s.Hub.Session(c.User.ID, c.R.FormValue("device"))
		songs, err := s.St.SongsByIDs(c.User.ID, st.Queue)
		if err != nil {
			return nil, err
		}
		q := &PlayQueue{Username: c.User.Name, Position: st.PosMs, Changed: ts(time.Now().Unix()), ChangedBy: st.By,
			Entry: s.children(songs)}
		if len(st.Queue) > 0 && st.Index < len(st.Queue) {
			q.Current = mk("tr", st.Queue[st.Index])
			if byIndex {
				i := st.Index
				q.CurrentIndex = &i
			}
		}
		return q, nil
	}
	s.reg("getPlayQueue", func(c *Ctx, r *Response) error {
		q, err := queue(c, false)
		if err != nil {
			return err
		}
		r.PlayQueue = q
		return nil
	})
	s.reg("getPlayQueueByIndex", func(c *Ctx, r *Response) error {
		q, err := queue(c, true)
		if err != nil {
			return err
		}
		r.PlayQueueIdx = q
		return nil
	})
	s.reg("savePlayQueue", func(c *Ctx, r *Response) error {
		ids := c.IDs("id", "tr")
		cur := int64(0)
		if v := c.S1("current"); v != "" {
			cur, _ = idOf(v, "tr")
		}
		s.Hub.SetQueueREST(c.User.ID, ids, cur, c.I64("position"), c.S1("c"))
		return nil
	})
	s.reg("savePlayQueueByIndex", func(c *Ctx, r *Response) error {
		ids := c.IDs("id", "tr")
		cur := int64(0)
		if i := c.Int("currentIndex", -1); i >= 0 && i < len(ids) {
			cur = ids[i]
		}
		s.Hub.SetQueueREST(c.User.ID, ids, cur, c.I64("position"), c.S1("c"))
		return nil
	})

	// ---- bookmarks ----
	s.reg("getBookmarks", func(c *Ctx, r *Response) error {
		list, err := s.St.Bookmarks(c.User.ID)
		if err != nil {
			return err
		}
		out := &Bookmarks{}
		for _, b := range list {
			sg, err := s.St.Song(c.User.ID, b.SongID)
			if err != nil {
				continue
			}
			out.Bookmark = append(out.Bookmark, Bookmark{Position: b.Position, Username: c.User.Name, Comment: b.Comment,
				Created: ts(b.Created), Changed: ts(b.Changed), Entry: s.child(sg)})
		}
		r.Bookmarks = out
		return nil
	})
	s.reg("createBookmark", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("id", "tr")
		if err != nil {
			return err
		}
		return s.St.SaveBookmark(c.User.ID, id, c.I64("position"), c.S1("comment"))
	})
	s.reg("deleteBookmark", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("id", "tr")
		if err != nil {
			return err
		}
		return s.St.DeleteBookmark(c.User.ID, id)
	})

	// ---- shares ----
	s.reg("getShares", func(c *Ctx, r *Response) error {
		list, err := s.St.Shares(c.User.ID, c.User.Admin)
		if err != nil {
			return err
		}
		out := &Shares{}
		for _, sh := range list {
			out.Share = append(out.Share, s.shareOut(c.R, sh, c.User.ID))
		}
		r.Shares = out
		return nil
	})
	s.reg("createShare", func(c *Ctx, r *Response) error {
		var ids []int64
		for _, v := range c.List("id") {
			k, id, ok := parseID(v)
			if !ok {
				continue
			}
			switch k {
			case "al":
				songs, _ := s.St.SongsByAlbum(c.User.ID, id)
				for _, sg := range songs {
					ids = append(ids, sg.ID)
				}
			case "pl":
				songs, _ := s.St.PlaylistSongs(c.User.ID, id)
				for _, sg := range songs {
					ids = append(ids, sg.ID)
				}
			default:
				ids = append(ids, id)
			}
		}
		if len(ids) == 0 {
			return missing("id")
		}
		exp := c.I64("expires")
		if exp > 1e12 {
			exp /= 1000
		}
		id, err := s.St.CreateShare(c.User.ID, c.S1("description"), exp, ids)
		if err != nil {
			return err
		}
		sh, err := s.St.Share(id)
		if err != nil {
			return err
		}
		x := s.shareOut(c.R, sh, c.User.ID)
		r.Shares = &Shares{Share: []Share{x}}
		return nil
	})
	own := func(c *Ctx) (*store.Share, error) {
		id, err := c.Need("id")
		if err != nil {
			return nil, err
		}
		sh, err := s.St.Share(id)
		if err != nil {
			return nil, notFound("Share")
		}
		if sh.UserID != c.User.ID && !c.User.Admin {
			return nil, forbidden()
		}
		return sh, nil
	}
	s.reg("updateShare", func(c *Ctx, r *Response) error {
		sh, err := own(c)
		if err != nil {
			return err
		}
		desc, exp := sh.Description, sh.Expires
		if c.Has("description") {
			desc = c.S1("description")
		}
		if c.Has("expires") {
			exp = c.I64("expires")
			if exp > 1e12 {
				exp /= 1000
			}
		}
		return s.St.UpdateShare(sh.ID, desc, exp)
	})
	s.reg("deleteShare", func(c *Ctx, r *Response) error {
		sh, err := own(c)
		if err != nil {
			return err
		}
		return s.St.DeleteShare(sh.ID)
	})

	// ---- internet radio ----
	s.reg("getInternetRadioStations", func(c *Ctx, r *Response) error {
		list, err := s.St.Radios()
		if err != nil {
			return err
		}
		out := &Radios{}
		for _, x := range list {
			out.Station = append(out.Station, Radio{ID: strconv.FormatInt(x.ID, 10), Name: x.Name, StreamURL: x.URL, HomePageURL: x.HomePage})
		}
		r.Radios = out
		return nil
	})
	s.reg("createInternetRadioStation", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		u, err := c.Need("streamUrl")
		if err != nil {
			return err
		}
		n, err := c.Need("name")
		if err != nil {
			return err
		}
		_, err = s.saveRadio(0, n, u, c.S1("homepageUrl"), c.S1("coverUrl"))
		return err
	})
	s.reg("updateInternetRadioStation", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		id, err := strconv.ParseInt(c.S1("id"), 10, 64)
		if err != nil {
			return missing("id")
		}
		u, err := c.Need("streamUrl")
		if err != nil {
			return err
		}
		n, err := c.Need("name")
		if err != nil {
			return err
		}
		old, _ := s.St.Radio(id)
		cover := c.S1("coverUrl")
		if cover == "" {
			cover = old.Cover
		}
		_, err = s.saveRadio(id, n, u, c.S1("homepageUrl"), cover)
		return err
	})
	s.reg("deleteInternetRadioStation", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		id, err := strconv.ParseInt(c.S1("id"), 10, 64)
		if err != nil {
			return missing("id")
		}
		return s.St.DeleteRadio(id)
	})

	// ---- chat ----
	s.reg("getChatMessages", func(c *Ctx, r *Response) error {
		list, err := s.St.Chat(c.I64("since"))
		if err != nil {
			return err
		}
		out := &ChatMessages{}
		for _, m := range list {
			out.Message = append(out.Message, ChatMessage{Username: m.User, Time: m.TS, Message: m.Msg})
		}
		r.ChatMessages = out
		return nil
	})
	s.reg("addChatMessage", func(c *Ctx, r *Response) error {
		m, err := c.Need("message")
		if err != nil {
			return err
		}
		if len(m) > 500 {
			m = m[:500]
		}
		return s.St.AddChat(c.User.Name, m)
	})

	// ---- users ----
	s.reg("getUser", func(c *Ctx, r *Response) error {
		name := c.S1("username")
		if name == "" || strings.EqualFold(name, c.User.Name) {
			u := s.userOut(c.User)
			r.User = &u
			return nil
		}
		if err := c.admin(); err != nil {
			return err
		}
		t, err := s.St.UserByName(name)
		if err != nil {
			return notFound("User")
		}
		u := s.userOut(t)
		r.User = &u
		return nil
	})
	s.reg("getUsers", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		list, err := s.St.Users()
		if err != nil {
			return err
		}
		out := &Users{}
		for _, u := range list {
			out.User = append(out.User, s.userOut(u))
		}
		r.Users = out
		return nil
	})
	s.reg("createUser", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		n, err := c.Need("username")
		if err != nil {
			return err
		}
		p, err := c.Need("password")
		if err != nil {
			return err
		}
		if strings.HasPrefix(p, "enc:") {
			p = decodeEnc(p)
		}
		_, err = s.St.CreateUser(n, p, c.S1("email"), c.Bool("adminRole"))
		return err
	})
	s.reg("updateUser", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		n, err := c.Need("username")
		if err != nil {
			return err
		}
		u, err := s.St.UserByName(n)
		if err != nil {
			return notFound("User")
		}
		var pw, em *string
		var ad *bool
		if c.Has("password") {
			v := decodeEnc(c.S1("password"))
			pw = &v
		}
		if c.Has("email") {
			v := c.S1("email")
			em = &v
		}
		if c.Has("adminRole") {
			v := c.Bool("adminRole")
			ad = &v
		}
		return s.St.UpdateUser(u.ID, pw, em, ad)
	})
	s.reg("deleteUser", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		n, err := c.Need("username")
		if err != nil {
			return err
		}
		u, err := s.St.UserByName(n)
		if err != nil {
			return notFound("User")
		}
		if u.ID == c.User.ID {
			return generic("cannot delete yourself")
		}
		if err := s.St.DeleteUser(u.ID); err != nil {
			return err
		}
		s.Hub.Forget(u.ID)
		return nil
	})
	s.reg("changePassword", func(c *Ctx, r *Response) error {
		n, err := c.Need("username")
		if err != nil {
			return err
		}
		p, err := c.Need("password")
		if err != nil {
			return err
		}
		if !strings.EqualFold(n, c.User.Name) {
			if err := c.admin(); err != nil {
				return err
			}
		}
		u, err := s.St.UserByName(n)
		if err != nil {
			return notFound("User")
		}
		p = decodeEnc(p)
		return s.St.UpdateUser(u.ID, &p, nil, nil)
	})

	// ---- unsupported-but-answered endpoints ----
	s.reg("getPodcasts", func(c *Ctx, r *Response) error { r.Podcasts = &Empty{}; return nil })
	s.reg("getNewestPodcasts", func(c *Ctx, r *Response) error { r.NewestPodcasts = &Empty{}; return nil })
	s.reg("refreshPodcasts,createPodcastChannel,deletePodcastChannel,deletePodcastEpisode,downloadPodcastEpisode",
		func(c *Ctx, r *Response) error { return generic("Podcasts are not supported") })
	s.reg("jukeboxControl", func(c *Ctx, r *Response) error { return generic("Jukebox is not supported") })
}

func decodeEnc(p string) string {
	if strings.HasPrefix(p, "enc:") {
		b := make([]byte, 0, len(p)/2)
		h := p[4:]
		for i := 0; i+1 < len(h); i += 2 {
			v, err := strconv.ParseUint(h[i:i+2], 16, 8)
			if err != nil {
				return p
			}
			b = append(b, byte(v))
		}
		return string(b)
	}
	return p
}
