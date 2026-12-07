package api

import "testing"

func TestChannelURL(t *testing.T) {
	const base = "https://www.youtube.com/"
	id := "UC_aEa8K-EOJ3D6gOs7HcyNg"
	for in, want := range map[string]string{
		"@Some.Name":                       base + "@Some.Name/playlists",
		" SomeName ":                       base + "@SomeName/playlists",
		id:                                 base + "channel/" + id + "/playlists",
		"https://youtube.com/@a/playlists": base + "@a/playlists",
		"music.youtube.com/channel/" + id:  base + "channel/" + id + "/playlists",
		"https://www.youtube.com/c/Old":    base + "c/Old/playlists",
		"https://evil.example/@a":          "",
		"https://youtube.com/watch?v=abc":  "",
		"two words":                        "",
		"":                                 "",
	} {
		if got, _ := channelURL(in); got != want {
			t.Errorf("channelURL(%q) = %q, want %q", in, got, want)
		}
	}
}
