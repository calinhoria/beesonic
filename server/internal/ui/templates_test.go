package ui

import (
	"io/fs"
	"regexp"
	"testing"

	"beesonic/web"
)

// html/template reads an attribute whose name ends in src, url or href as an address and escapes it as one, even with
// "data-" in front: a name put there reaches the page as "Harbor%20Lights".
func TestNoTextInAddressAttributes(t *testing.T) {
	bad := regexp.MustCompile(`data-[a-z-]*(src|uri|url|href)[a-z-]*="[^"]*\{\{`)
	files, err := fs.Glob(web.FS, "templates/*.html")
	if err != nil || len(files) == 0 {
		t.Fatalf("no templates: %v", err)
	}
	for _, f := range files {
		b, err := fs.ReadFile(web.FS, f)
		if err != nil {
			t.Fatal(err)
		}
		if m := bad.Find(b); m != nil {
			t.Errorf("%s: %s", f, m)
		}
	}
}
