package api

import (
	"context"
	"log"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"beesonic/internal/store"
)

// Each user can name a YouTube channel in Settings; its public playlists are a section of their Home.

var handleRe = regexp.MustCompile(`^@[\p{L}\p{N}_.\-]+$`)
var channelIDRe = regexp.MustCompile(`^UC[A-Za-z0-9_\-]{22}$`)

func channelKey(uid int64) string     { return "yt_channel:" + strconv.FormatInt(uid, 10) }
func channelSection(uid int64) string { return "user:" + strconv.FormatInt(uid, 10) }

// channelURL accepts a handle (with or without @), a channel id or a channel address, and returns the channel's
// playlists page. Only YouTube is ever fetched.
func channelURL(in string) (string, bool) {
	path := strings.TrimSpace(in)
	if strings.Contains(path, "/") {
		if !strings.Contains(path, "://") {
			path = "https://" + path
		}
		u, err := url.Parse(path)
		if err != nil {
			return "", false
		}
		switch strings.ToLower(u.Hostname()) {
		case "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com":
		default:
			return "", false
		}
		p := strings.Split(strings.Trim(u.Path, "/"), "/")
		switch {
		case handleRe.MatchString(p[0]):
			path = p[0]
		case len(p) > 1 && p[0] == "channel" && channelIDRe.MatchString(p[1]):
			path = p[1]
		case len(p) > 1 && (p[0] == "c" || p[0] == "user") && handleRe.MatchString("@"+p[1]):
			return "https://www.youtube.com/" + p[0] + "/" + url.PathEscape(p[1]) + "/playlists", true
		default:
			return "", false
		}
	}
	if channelIDRe.MatchString(path) {
		return "https://www.youtube.com/channel/" + path + "/playlists", true
	}
	if !strings.HasPrefix(path, "@") {
		path = "@" + path
	}
	if !handleRe.MatchString(path) {
		return "", false
	}
	return "https://www.youtube.com/@" + url.PathEscape(path[1:]) + "/playlists", true
}

// YTChannel is what the user typed in Settings.
func (s *Server) YTChannel(uid int64) string { return s.St.Setting(channelKey(uid)) }

// SetYTChannel stores the user's channel and imports its public playlists; empty removes them. It returns how many
// playlists were found.
func (s *Server) SetYTChannel(ctx context.Context, uid int64, in string) (int, error) {
	if s.YT == nil {
		return 0, &apiErr{0, "YouTube support is not available on this server"}
	}
	in = strings.TrimSpace(in)
	if in == "" {
		if err := s.St.SetSetting(channelKey(uid), ""); err != nil {
			return 0, err
		}
		return 0, s.St.ReplaceYTSection(channelSection(uid), nil)
	}
	u, ok := channelURL(in)
	if !ok {
		return 0, &apiErr{10, "Enter a YouTube handle (@name) or a channel address."}
	}
	cards, err := s.fetchChannel(ctx, uid, u)
	if err != nil {
		log.Printf("yt: channel %s: %v", u, err)
		return 0, &apiErr{70, "Could not read that channel. Check the handle."}
	}
	if err := s.St.SetSetting(channelKey(uid), in); err != nil {
		return 0, err
	}
	return len(cards), s.St.ReplaceYTSection(channelSection(uid), cards)
}

func (s *Server) fetchChannel(ctx context.Context, uid int64, u string) ([]*store.YTCard, error) {
	cs, err := s.YT.ChannelPlaylists(ctx, u)
	if err != nil {
		return nil, err
	}
	sec := channelSection(uid)
	var out []*store.YTCard
	for _, c := range cs {
		out = append(out, &store.YTCard{ID: sec + ":" + c.ID, Section: sec, Title: c.Title, Subtitle: c.Subtitle, YTID: c.ID, Cover: c.Cover})
	}
	return out, nil
}

// refreshChannels re-reads the playlists of every user's channel once they are older than the card TTL.
func (s *Server) refreshChannels(ctx context.Context) {
	users, err := s.St.Users()
	if err != nil {
		return
	}
	for _, usr := range users {
		u, ok := channelURL(s.YTChannel(usr.ID))
		if !ok {
			continue
		}
		sec := channelSection(usr.ID)
		if n, oldest := s.St.YTCardsAge(sec); n > 0 && time.Since(time.Unix(oldest, 0)) <= cardTTL {
			continue
		}
		cards, err := s.fetchChannel(ctx, usr.ID, u)
		if err != nil {
			log.Printf("yt: channel %s: %v", u, err)
			continue
		}
		if err := s.St.ReplaceYTSection(sec, cards); err != nil {
			log.Printf("yt: channel %s: %v", u, err)
		}
	}
}
