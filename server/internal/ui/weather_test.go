package ui

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

func TestWeather(t *testing.T) {
	asked := []string{}
	far := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked = append(asked, r.URL.Path+" "+r.URL.Query().Get("name")+r.URL.Query().Get("latitude"))
		switch {
		case r.URL.Path == "/here":
			_, _ = w.Write([]byte(`{"success":true,"latitude":0,"longitude":10.5}`))
		case r.URL.Path == "/place" && r.URL.Query().Get("name") == "Cluj & co":
			_, _ = w.Write([]byte(`{"results":[{"latitude":46.77,"longitude":23.6}]}`))
		case r.URL.Path == "/place":
			_, _ = w.Write([]byte(`{}`))
		case r.URL.Query().Get("latitude") == "46.77":
			_, _ = w.Write([]byte(`{"current_weather":{"temperature":-2.6}}`))
		default:
			_, _ = w.Write([]byte(`{"current_weather":{"temperature":0.2}}`))
		}
	}))
	defer far.Close()
	now, place, here := weatherNow, weatherPlace, weatherHere
	defer func() { weatherNow, weatherPlace, weatherHere = now, place, here }()
	weatherNow, weatherPlace, weatherHere = far.URL+"/now", far.URL+"/place", far.URL+"/here"
	s := &Server{}
	get := func(city string) string {
		w := httptest.NewRecorder()
		s.weatherNow(w, httptest.NewRequest("GET", "http://x/?city="+url.QueryEscape(city), nil), nil)
		return strings.TrimSpace(w.Body.String())
	}
	for _, c := range []struct{ city, want string }{
		{"", `{"celsius":0}`}, {" Cluj & co ", `{"celsius":-3}`}, {"cluj & CO", `{"celsius":-3}`}, {"nowhere", "no temperature"}, {"nowhere", "no temperature"},
	} {
		if got := get(c.city); got != c.want {
			t.Fatalf("%q: %s, want %s", c.city, got, c.want)
		}
	}
	if len(asked) != 5 { // two for each place that was found, one for the other, and nothing twice
		t.Fatalf("asked %q", asked)
	}
}
