package api

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

// Apps installed before the rename find the extensions under the old name; everybody else under the new one.
func TestOldClientsKeepTheirKey(t *testing.T) {
	for client, key := range map[string]string{"castbox-android": `"castbox"`, "castbox-tv": `"castbox"`, "beesonic-tv": `"beesonic"`, "symfonium": `"beesonic"`} {
		r := &http.Request{Form: url.Values{"f": {"json"}, "c": {client}}}
		w := httptest.NewRecorder()
		(&Server{}).write(w, r, &Response{Ext: map[string]any{"x": 1}})
		if body := w.Body.String(); !strings.Contains(body, key+`:{"x":1}`) {
			t.Errorf("%s: %s", client, body)
		}
	}
}
