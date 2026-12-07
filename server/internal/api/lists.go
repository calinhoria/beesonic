package api

import (
	"time"

	"beesonic/internal/store"
)

func (s *Server) registerLists() {
	for _, v2 := range []bool{false, true} {
		name := "getAlbumList"
		if v2 {
			name += "2"
		}
		s.reg(name, func(c *Ctx, r *Response) error {
			typ, err := c.Need("type")
			if err != nil {
				return err
			}
			f := store.AlbumFilter{Type: typ, Genre: c.S1("genre"), FromYear: c.Int("fromYear", 0),
				ToYear: c.Int("toYear", 9999), MF: c.I64("musicFolderId")}
			switch typ {
			case "random", "newest", "highest", "frequent", "recent", "starred", "alphabeticalByName",
				"alphabeticalByArtist", "byYear", "byGenre":
			default:
				return &apiErr{0, "Unknown list type: " + typ}
			}
			if typ == "byGenre" && f.Genre == "" {
				return missing("genre")
			}
			list, err := s.St.AlbumList(c.User.ID, f, clamp(c.Int("size", 10), 1, 500), max(c.Int("offset", 0), 0))
			if err != nil {
				return err
			}
			if v2 {
				r.AlbumList2 = &AlbumList2{Album: s.albumsID3(list)}
			} else {
				al := &AlbumList{}
				for _, a := range list {
					al.Album = append(al.Album, albumChild(a))
				}
				r.AlbumList = al
			}
			return nil
		})
	}

	s.reg("getRandomSongs", func(c *Ctx, r *Response) error {
		f := store.SongFilter{Genre: c.S1("genre"), FromYear: c.Int("fromYear", 0), ToYear: c.Int("toYear", 0),
			MF: c.I64("musicFolderId"), Sort: "random"}
		songs, err := s.St.FilterSongs(c.User.ID, f, clamp(c.Int("size", 10), 1, 500), 0)
		if err != nil {
			return err
		}
		r.RandomSongs = &SongList{Song: s.children(songs)}
		return nil
	})

	s.reg("getSongsByGenre", func(c *Ctx, r *Response) error {
		g, err := c.Need("genre")
		if err != nil {
			return err
		}
		songs, err := s.St.FilterSongs(c.User.ID, store.SongFilter{Genre: g, MF: c.I64("musicFolderId")},
			clamp(c.Int("count", 10), 1, 500), max(c.Int("offset", 0), 0))
		if err != nil {
			return err
		}
		r.SongsByGenre = &SongList{Song: s.children(songs)}
		return nil
	})

	s.reg("getNowPlaying", func(c *Ctx, r *Response) error {
		np := &NowPlaying{}
		for _, e := range s.Hub.NowPlaying() {
			sg, err := s.St.Song(c.User.ID, e.Song)
			if err != nil {
				continue
			}
			u, err := s.St.UserByID(e.UID)
			if err != nil {
				continue
			}
			np.Entry = append(np.Entry, NowPlayingEntry{Child: s.child(sg), Username: u.Name,
				MinutesAgo: int(time.Since(time.UnixMilli(e.TS)).Minutes()), PlayerName: e.Player})
		}
		r.NowPlaying = np
		return nil
	})

	s.reg("getStarred", func(c *Ctx, r *Response) error {
		ar, _ := s.St.StarredArtists(c.User.ID)
		al, _ := s.St.StarredAlbums(c.User.ID)
		so, err := s.St.StarredSongs(c.User.ID)
		if err != nil {
			return err
		}
		x := &Starred{Song: s.children(so)}
		for _, a := range ar {
			x.Artist = append(x.Artist, IndexArtist{ID: mk("ar", a.ID), Name: a.Name, Starred: ts(a.Starred)})
		}
		for _, a := range al {
			x.Album = append(x.Album, albumChild(a))
		}
		r.Starred = x
		return nil
	})
	s.reg("getStarred2", func(c *Ctx, r *Response) error {
		ar, _ := s.St.StarredArtists(c.User.ID)
		al, _ := s.St.StarredAlbums(c.User.ID)
		so, err := s.St.StarredSongs(c.User.ID)
		if err != nil {
			return err
		}
		x := &Starred2{Song: s.children(so), Album: s.albumsID3(al)}
		for _, a := range ar {
			x.Artist = append(x.Artist, artistID3(a))
		}
		r.Starred2 = x
		return nil
	})

	s.reg("search", func(c *Ctx, r *Response) error {
		q := c.S1("query")
		if q == "" {
			q = c.S1("any")
		}
		songs, err := s.St.FilterSongs(c.User.ID, store.SongFilter{Query: q}, clamp(c.Int("count", 20), 1, 500), max(c.Int("offset", 0), 0))
		if err != nil {
			return err
		}
		r.SearchResult = &SearchResult{Offset: c.Int("offset", 0), TotalHits: len(songs), Match: s.children(songs)}
		return nil
	})

	for _, v := range []string{"search2", "search3"} {
		s.reg(v, func(c *Ctx, r *Response) error {
			q := c.S1("query")
			mf := c.I64("musicFolderId")
			res := &SearchResult2{}
			if n := c.Int("artistCount", 20); n > 0 {
				list, err := s.St.ListArtists(c.User.ID, q, n, max(c.Int("artistOffset", 0), 0))
				if err != nil {
					return err
				}
				for _, a := range list {
					res.Artist = append(res.Artist, artistID3(a))
				}
			}
			if n := c.Int("albumCount", 20); n > 0 {
				list, err := s.St.AlbumList(c.User.ID, store.AlbumFilter{Query: q, MF: mf}, n, max(c.Int("albumOffset", 0), 0))
				if err != nil {
					return err
				}
				res.Album = s.albumsID3(list)
			}
			if n := c.Int("songCount", 20); n > 0 {
				f := store.SongFilter{Query: q, MF: mf}
				if after := c.I64("afterId"); after > 0 || c.S1("afterId") == "0" {
					// beesonic extension: songs added after a known id, oldest first (offline sync keeps a watermark).
					f.AfterID, f.Sort = after, "id"
					left := s.St.CountSongsAfter(after)
					res.SongsLeft = &left
				}
				list, err := s.St.FilterSongs(c.User.ID, f, n, max(c.Int("songOffset", 0), 0))
				if err != nil {
					return err
				}
				res.Song = s.children(list)
			}
			if v == "search2" {
				// search2 uses the legacy folder-style shapes; the ID3 shapes are accepted by clients too.
				r.SearchResult2 = res
			} else {
				r.SearchResult3 = res
			}
			return nil
		})
	}
}
