package api

import (
	"net/http/httptest"
	"testing"
)

// A link from another site carries the Lax cookie on a GET; only the server's own page's POST may change an account.
func TestSameOriginPost(t *testing.T) {
	for _, c := range []struct {
		method, site, origin string
		ok                   bool
	}{
		{"GET", "", "", false},
		{"GET", "same-origin", "", false},
		{"POST", "cross-site", "https://music.example", false},
		{"POST", "same-origin", "", true},
		{"POST", "", "https://music.example", true},
		{"POST", "", "https://evil.example", false},
		{"POST", "", "", false},
	} {
		r := httptest.NewRequest(c.method, "https://music.example/rest/deleteAvatar", nil)
		if c.site != "" {
			r.Header.Set("Sec-Fetch-Site", c.site)
		}
		if c.origin != "" {
			r.Header.Set("Origin", c.origin)
		}
		if sameOriginPost(r) != c.ok {
			t.Errorf("%+v", c)
		}
	}
}
