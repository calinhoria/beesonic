package ui

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestVisualizerFiles(t *testing.T) {
	dir := t.TempDir()
	put := func(name, text string) {
		t.Helper()
		f := filepath.Join(dir, "visualizer", name)
		if err := os.MkdirAll(filepath.Dir(f), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(f, []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.WriteFile(filepath.Join(dir, "beesonic.db"), []byte("secret"), 0o644); err != nil {
		t.Fatal(err)
	}
	s := &Server{}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /visualizer/list", func(w http.ResponseWriter, r *http.Request) { s.visualizerList(w, r, nil) })
	mux.HandleFunc("GET /visualizer/{path...}", func(w http.ResponseWriter, r *http.Request) { s.visualizerFile(w, r, nil) })
	get := func(path string) (int, string) {
		w := httptest.NewRecorder()
		r := httptest.NewRequest("GET", "http://x/", nil)
		r.URL.Path, r.URL.RawQuery, _ = strings.Cut(path, "?")
		mux.ServeHTTP(w, r)
		return w.Code, w.Body.String()
	}
	if code, _ := get("/visualizer/list"); code != 404 {
		t.Fatalf("without a folder: %d", code)
	}
	s.UseVisualizer(filepath.Join(dir, "visualizer"))
	if code, _ := get("/visualizer/list"); code != 404 {
		t.Fatalf("before the files are there: %d", code)
	}
	put("themes/b.belviz", "name = \"A Bar\"\nfile = \"b/back.png\"\nfont = \"b/back.png\"\nother = \"../../beesonic.db.png\"\n")
	put("themes/b/back.png", "picture")
	_, body := get("/visualizer/list")
	if want := `[{"id":"b","title":"A Bar","files":["b/back.png"]}]`; body != want {
		t.Fatalf("list %s", body)
	}
	put("scenes/f.belviz", "name = \"F\"\n[scene]\nshader = \"f/f.wgsl\"\n[[scene.texture]]\nsource = \"f/sky.jpg\"\n")
	if _, body := get("/visualizer/list?pack=scenes"); body != `[{"id":"f","title":"F","files":["f/f.wgsl","f/sky.jpg"]}]` {
		t.Fatalf("scenes list %s", body)
	}
	put("panels/p.belviz", "name = \"P\"\ncover = \"p/cover.jpg\"\n")
	if _, body := get("/visualizer/list?pack=panels"); body != `[{"id":"p","title":"P","files":["p/cover.jpg"]}]` {
		t.Fatalf("panels list %s", body)
	}
	put("party/t.belviz", "name = \"T\"\nprogram = \"t/t.wgsl\"\n")
	if _, body := get("/visualizer/list?pack=party"); body != `[{"id":"t","title":"T","files":["t/t.wgsl"]}]` {
		t.Fatalf("party list %s", body)
	}
	put("milkdrop/Eo.S. - it's 50% #2.milk", "[preset00]")
	put("milkdrop/readme.txt", "no preset")
	if _, body := get("/visualizer/list?pack=milkdrop"); body != `[{"id":"Eo.S. - it's 50% #2","title":"Eo.S. - it's 50% #2","files":[]}]` {
		t.Fatalf("MilkDrop list %s", body)
	}
	if code, body := get("/visualizer/milkdrop/Eo.S. - it's 50% #2.milk"); code != 200 || body != "[preset00]" {
		t.Fatalf("MilkDrop file: %d %q", code, body)
	}
	for _, pack := range []string{"milkdrop-full", "..", "milkdrop/../themes"} {
		if code, _ := get("/visualizer/list?pack=" + pack); code != 404 {
			t.Fatalf("pack %s: %d", pack, code)
		}
	}
	if code, body := get("/visualizer/themes/b/back.png"); code != 200 || body != "picture" {
		t.Fatalf("file: %d %q", code, body)
	}
	for _, path := range []string{"/visualizer/../beesonic.db", "/visualizer/themes/../../beesonic.db", "/visualizer/themes", "/visualizer/none"} {
		if code, body := get(path); code == 200 || strings.Contains(body, "secret") {
			t.Fatalf("%s: %d %q", path, code, body)
		}
	}
}
