package speaker

import (
	"beesonic/internal/api"
	"beesonic/internal/store"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"strings"
	"time"
)

// savedKey is what a physical key of the speaker plays: a song or playlist of the account that saved it.
type savedKey struct {
	Source string
	ID     int64
	Path   string
	User   int64
}

// presetBank is the speaker's keys. They are the speaker's, one set for the whole home: each plays the library of
// whoever saved it, in their room.
type presetBank struct {
	link    *linkPlay
	streams *api.OutputStreams
	keys    map[int]savedKey
	remove  map[int]func()
	trigger chan savedKey
}

func (b *presetBank) setting(n int) string {
	return fmt.Sprintf("speakerKey:%s:%d", b.link.id, n)
}

// newBank reads the keys. legacy is the account the speakers belonged to when keys were saved per account: such a
// key is that account's.
func newBank(l *linkPlay, s *api.OutputStreams, legacy int64) *presetBank {
	b := &presetBank{l, s, map[int]savedKey{}, map[int]func(){}, make(chan savedKey, 4)}
	for n := 1; n <= 10; n++ {
		var key savedKey
		raw := s.Server.St.Setting(b.setting(n))
		if raw == "" {
			raw = s.Server.St.Setting(fmt.Sprintf("speakerKey:%d:%s:%d", legacy, l.id, n))
		}
		if json.Unmarshal([]byte(raw), &key) == nil && strings.HasPrefix(key.Path, "/speaker/key/") {
			if key.User == 0 {
				key.User = legacy
			}
			b.attach(n, key)
		}
	}
	return b
}
func (b *presetBank) close() {
	for _, remove := range b.remove {
		remove()
	}
}
func (b *presetBank) attach(n int, key savedKey) {
	if remove := b.remove[n]; remove != nil {
		remove()
	}
	b.keys[n] = key
	b.remove[n] = b.streams.RegisterKey(key.Path, func() string {
		b.link.mu.RLock()
		defer b.link.mu.RUnlock()
		return b.link.addr
	}, func() {
		select {
		case b.trigger <- key:
		default:
		}
	})
}
func (b *presetBank) resolve(key savedKey) ([]int64, string, error) {
	st := b.streams.Server.St
	if key.Source == "track" {
		t, err := st.Song(key.User, key.ID)
		if err == nil {
			return []int64{t.ID}, t.Title, nil
		}
	}
	if key.Source == "playlist" {
		p, err := st.Playlist(key.User, key.ID)
		if err == nil {
			tracks, err := st.PlaylistSongs(key.User, key.ID)
			if err == nil && len(tracks) > 0 && len(tracks) <= 2000 {
				ids := make([]int64, len(tracks))
				for i, t := range tracks {
					ids[i] = t.ID
				}
				return ids, p.Name, nil
			}
		}
	}
	return nil, "", errors.New("Track or playlist unavailable. Choose a playlist with 1–2000 tracks.")
}

func escaped(s string) string {
	// LinkPlay parses the nested DIDL attributes literally.
	return strings.NewReplacer("&", "&amp;", "<", "&lt;", ">", "&gt;").Replace(s)
}
func mapping(b []byte) string {
	var e struct {
		Context string `xml:"Body>GetKeyMappingResponse>QueueContext"`
	}
	if xml.Unmarshal(b, &e) != nil {
		return ""
	}
	return e.Context
}
func slot(raw string, n int) (prefix, content, suffix string, ok bool) {
	tag := fmt.Sprintf("Key%d", n)
	before, rest, found := strings.Cut(raw, "<"+tag+">")
	if !found {
		return
	}
	body, after, found := strings.Cut(rest, "</"+tag+">")
	return before + "<" + tag + ">", body, "</" + tag + ">" + after, found
}
func keyBody(name, url string) string {
	metadata := strings.ReplaceAll(`<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:song="www.wiimu.com/song/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"><item id="0"><song:canPlay>1</song:canPlay><song:isLive>1</song:isLive><res protocolInfo="http-get:*:audio/mpeg:*">{url}</res><dc:title>BeeSonic</dc:title><upnp:class>object.item.audioItem.audioBroadcast</upnp:class></item></DIDL-Lite>`, "{url}", escaped(url))
	metadata = strings.Replace(metadata, ">BeeSonic<", ">"+escaped(name)+"<", 1)
	return "<Name>" + escaped(name) + "_#~" + time.Now().Format("2006-01-02 15:04:05") + "</Name><Url>" + escaped(url) + "</Url><Metadata>" + escaped(metadata) + "</Metadata><Source>newTuneIn</Source><PicUrl></PicUrl>"
}
func (b *presetBank) save(cmd api.SpeakerCommand) error {
	n := cmd.Value
	if cmd.User == nil {
		return errors.New("Sign in to save a key")
	}
	key := savedKey{cmd.Source, cmd.SourceID, "/speaker/key/" + store.RandHex(24) + ".mp3", cmd.User.ID}
	_, name, err := b.resolve(key)
	if err != nil {
		return err
	}
	state, _ := b.link.settings(api.SpeakerCommand{Action: "read"})
	if n < 1 || n > len(state.Presets) {
		return errors.New("Preset unavailable")
	}
	data, err := b.link.soap("GetKeyMapping", 0)
	if err != nil {
		return errors.New("Cannot read speaker presets")
	}
	raw := mapping(data)
	prefix, old, suffix, ok := slot(raw, n)
	names := presetNames(data, len(state.Presets))
	if !ok || len(names) < n || names[n-1] != cmd.Expected || (strings.TrimSpace(old) != "" && (!cmd.Replace || cmd.Expected == "")) {
		return errors.New("Preset changed. Refresh and confirm before replacing it.")
	}
	url := b.streams.Base + key.Path
	changed := prefix + keyBody(name, url) + suffix
	if _, err = b.link.soapRequest("SetKeyMapping", 0, changed); err != nil {
		return errors.New("Speaker rejected preset")
	}
	time.Sleep(250 * time.Millisecond)
	data, err = b.link.soap("GetKeyMapping", 0)
	if err != nil {
		return errors.New("Cannot verify preset")
	}
	a, body, z, ok := slot(mapping(data), n)
	if !ok || a != prefix || z != suffix || !strings.Contains(body, key.Path) {
		return errors.New("Speaker did not confirm the requested mapping")
	}
	encoded, _ := json.Marshal(key)
	if err = b.streams.Server.St.SetSetting(b.setting(n), string(encoded)); err != nil {
		_, _ = b.link.soapRequest("SetKeyMapping", 0, raw)
		return errors.New("Cannot persist preset")
	}
	b.attach(n, key)
	return nil
}

func (b *presetBank) current(key savedKey) bool {
	for _, v := range b.keys {
		if key == v {
			return true
		}
	}
	return false
}
