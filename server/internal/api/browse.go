package api

import (
	"path/filepath"
	"sort"
	"strings"
	"unicode"

	"beesonic/internal/store"
)

const ignoredArticles = "The El La Los Las Le Les"

func (s *Server) registerSystem() {
	s.reg("ping", func(c *Ctx, r *Response) error { return nil })
	s.reg("getLicense", func(c *Ctx, r *Response) error {
		r.License = &License{Valid: true, Email: c.User.Email}
		return nil
	})
	s.reg("getOpenSubsonicExtensions", func(c *Ctx, r *Response) error {
		r.Extensions = []Extension{
			{"apiKeyAuthentication", []int{1}}, {"formPost", []int{1}}, {"songLyrics", []int{1}},
			{"indexBasedQueue", []int{1}},
		}
		return nil
	})
	s.reg("tokenInfo", func(c *Ctx, r *Response) error {
		r.TokenInfo = &TokenInfo{Username: c.User.Name}
		return nil
	})
	s.reg("getMusicFolders", func(c *Ctx, r *Response) error {
		mf := &MusicFolders{}
		for i, p := range s.Roots {
			mf.Folder = append(mf.Folder, MusicFolder{ID: int64(i + 1), Name: filepath.Base(p)})
		}
		r.MusicFolders = mf
		return nil
	})
	s.reg("getScanStatus", func(c *Ctx, r *Response) error {
		st := s.Scan.Status()
		r.ScanStatus = &ScanStatus{Scanning: st.Scanning, Count: st.Done}
		if !st.Scanning {
			r.ScanStatus.Count = int64(st.Songs)
		}
		return nil
	})
	s.reg("stopScan", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		s.Scan.Stop()
		r.ScanStatus = &ScanStatus{Scanning: s.Scan.Status().Scanning}
		return nil
	})
	s.reg("startScan", func(c *Ctx, r *Response) error {
		if err := c.admin(); err != nil {
			return err
		}
		s.Scan.StartManual(bgCtx, c.Bool("full"))
		st := s.Scan.Status()
		r.ScanStatus = &ScanStatus{Scanning: true, Count: st.Done}
		return nil
	})
}

func letterOf(name string) string {
	n := name
	for _, a := range strings.Fields(ignoredArticles) {
		if len(n) > len(a)+1 && strings.EqualFold(n[:len(a)+1], a+" ") {
			n = n[len(a)+1:]
			break
		}
	}
	for _, r := range n {
		if unicode.IsLetter(r) {
			return strings.ToUpper(string(r))
		}
		return "#"
	}
	return "#"
}

func (s *Server) registerBrowse() {
	s.reg("getIndexes", func(c *Ctx, r *Response) error {
		mf := c.I64("musicFolderId")
		idx := &Indexes{IgnoredArticles: ignoredArticles, LastModified: s.Scan.Status().Finished}
		groups := map[string][]IndexArtist{}
		for i := range s.Roots {
			id := int64(i + 1)
			if mf > 0 && mf != id {
				continue
			}
			root, err := s.St.RootFolder(id)
			if err != nil {
				continue
			}
			subs, _ := s.St.Subfolders(root.ID)
			for _, f := range subs {
				l := letterOf(f.Name)
				groups[l] = append(groups[l], IndexArtist{ID: mk("fo", f.ID), Name: f.Name})
			}
			songs, _ := s.St.SongsByFolder(c.User.ID, root.ID)
			idx.Child = append(idx.Child, s.children(songs)...)
		}
		keys := make([]string, 0, len(groups))
		for k := range groups {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			idx.Index = append(idx.Index, Index{Name: k, Artist: groups[k]})
		}
		r.Indexes = idx
		return nil
	})

	s.reg("getMusicDirectory", func(c *Ctx, r *Response) error {
		v, err := c.Need("id")
		if err != nil {
			return err
		}
		kind, id, ok := parseID(v)
		if !ok {
			return notFound("Directory")
		}
		switch kind {
		case "al":
			a, err := s.St.Album(c.User.ID, id)
			if err != nil {
				return notFound("Album")
			}
			songs, _ := s.St.SongsByAlbum(c.User.ID, id)
			r.Directory = &Directory{ID: v, Parent: mk("ar", a.ArtistID), Name: a.Name, Child: s.children(songs)}
		case "ar":
			a, err := s.St.Artist(c.User.ID, id)
			if err != nil {
				return notFound("Artist")
			}
			albums, _ := s.St.AlbumsByArtist(c.User.ID, id)
			d := &Directory{ID: v, Name: a.Name}
			for _, al := range albums {
				d.Child = append(d.Child, albumChild(al))
			}
			r.Directory = d
		default:
			f, err := s.St.Folder(id)
			if err != nil {
				return notFound("Directory")
			}
			d := &Directory{ID: v, Name: f.Name}
			if f.ParentID > 0 {
				d.Parent = mk("fo", f.ParentID)
			}
			subs, _ := s.St.Subfolders(id)
			for _, sf := range subs {
				d.Child = append(d.Child, Child{ID: mk("fo", sf.ID), Parent: v, IsDir: true, Title: sf.Name, CoverArt: mk("fo", sf.ID)})
			}
			songs, _ := s.St.SongsByFolder(c.User.ID, id)
			d.Child = append(d.Child, s.children(songs)...)
			r.Directory = d
		}
		return nil
	})

	s.reg("getGenres", func(c *Ctx, r *Response) error {
		gs, err := s.St.Genres()
		if err != nil {
			return err
		}
		out := &Genres{}
		for _, g := range gs {
			out.Genre = append(out.Genre, GenreEntry{Value: g.Name, SongCount: g.SongCount, AlbumCount: g.AlbumCount})
		}
		r.Genres = out
		return nil
	})

	s.reg("getArtists", func(c *Ctx, r *Response) error {
		list, err := s.St.ListArtists(c.User.ID, "", 1_000_000, 0)
		if err != nil {
			return err
		}
		groups := map[string][]ArtistID3{}
		for _, a := range list {
			l := letterOf(a.Name)
			groups[l] = append(groups[l], artistID3(a))
		}
		keys := make([]string, 0, len(groups))
		for k := range groups {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		out := &Artists{IgnoredArticles: ignoredArticles}
		for _, k := range keys {
			out.Index = append(out.Index, ArtistIdx{Name: k, Artist: groups[k]})
		}
		r.Artists = out
		return nil
	})

	s.reg("getArtist", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("id", "ar")
		if err != nil {
			return err
		}
		a, err := s.St.Artist(c.User.ID, id)
		if err != nil {
			return notFound("Artist")
		}
		albums, err := s.St.AlbumsByArtist(c.User.ID, id)
		if err != nil {
			return err
		}
		x := artistID3(a)
		x.Album = s.albumsID3(albums)
		r.Artist = &x
		return nil
	})

	s.reg("getAlbum", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("id", "al")
		if err != nil {
			return err
		}
		a, err := s.St.Album(c.User.ID, id)
		if err != nil {
			return notFound("Album")
		}
		songs, err := s.St.SongsByAlbum(c.User.ID, id)
		if err != nil {
			return err
		}
		x := albumID3(a)
		x.Song = s.children(songs)
		r.Album = &x
		return nil
	})

	s.reg("getSong", func(c *Ctx, r *Response) error {
		id, err := c.IDOf("id", "tr")
		if err != nil {
			return err
		}
		sg, err := s.St.Song(c.User.ID, id)
		if err != nil {
			return notFound("Song")
		}
		ch := s.child(sg)
		r.Song = &ch
		return nil
	})

	s.reg("getVideos", func(c *Ctx, r *Response) error { r.Videos = &Empty{}; return nil })

	for _, v2 := range []bool{false, true} {
		name := "getArtistInfo"
		if v2 {
			name += "2"
		}
		s.reg(name, func(c *Ctx, r *Response) error {
			if _, err := c.Need("id"); err != nil {
				return err
			}
			if v2 {
				r.ArtistInfo2 = &ArtistInfo{}
			} else {
				r.ArtistInfo = &ArtistInfo{}
			}
			return nil
		})
	}
	s.reg("getAlbumInfo,getAlbumInfo2", func(c *Ctx, r *Response) error {
		r.AlbumInfo = &AlbumInfo{}
		return nil
	})

	for _, v2 := range []bool{false, true} {
		name := "getSimilarSongs"
		if v2 {
			name += "2"
		}
		s.reg(name, func(c *Ctx, r *Response) error {
			f := store.SongFilter{Sort: "random"}
			if id, err := c.IDOf("id", "tr"); err == nil {
				if sg, err := s.St.Song(c.User.ID, id); err == nil {
					f.Genre = sg.Genre
				}
			}
			songs, err := s.St.FilterSongs(c.User.ID, f, clamp(c.Int("count", 50), 1, 500), 0)
			if err != nil {
				return err
			}
			l := &SongList{Song: s.children(songs)}
			if v2 {
				r.SimilarSongs2 = l
			} else {
				r.SimilarSongs = l
			}
			return nil
		})
	}

	s.reg("getTopSongs", func(c *Ctx, r *Response) error {
		name, err := c.Need("artist")
		if err != nil {
			return err
		}
		l := &SongList{}
		if a, err := s.St.ArtistByName(c.User.ID, name); err == nil {
			songs, err := s.St.SongsByArtist(c.User.ID, a.ID, clamp(c.Int("count", 50), 1, 500))
			if err != nil {
				return err
			}
			l.Song = s.children(songs)
		}
		r.TopSongs = l
		return nil
	})
}

func clamp(v, lo, hi int) int { return min(max(v, lo), hi) }
