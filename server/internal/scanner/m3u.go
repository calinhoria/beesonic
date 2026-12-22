package scanner

import (
	"bufio"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"

	"log"
)

func isPlaylistFile(name string) bool {
	e := strings.ToLower(filepath.Ext(name))
	return e == ".m3u" || e == ".m3u8"
}

// importPlaylists turns every .m3u/.m3u8 found in the library into a (public) playlist.
// Entries are path-checked against the indexed songs, duplicates are dropped, unchanged files
// are skipped, and playlists whose file disappeared are removed, unless the scan was not complete.
func (s *Scanner) importPlaylists(files []string, complete bool) {
	owner, err := s.st.FirstAdmin()
	if err != nil {
		return
	}
	keep := map[string]bool{}
	for _, f := range files {
		keep[f] = true
		fi, err := os.Stat(f)
		if err != nil {
			continue
		}
		prev := s.st.ImportStateOf(f)
		if prev.Found && prev.Mtime == fi.ModTime().Unix() && prev.Size == fi.Size() && prev.Miss == 0 {
			continue // unchanged and fully resolved
		}
		ids, miss, total := s.resolveM3U(f)
		if len(ids) == 0 {
			if total > 0 {
				log.Printf("playlist %s: none of %d entries found in the library", f, total)
			}
			continue
		}
		if prev.Found && prev.Mtime == fi.ModTime().Unix() && prev.Size == fi.Size() && prev.Miss == int64(miss) {
			continue // still missing the same entries
		}
		name := strings.TrimSuffix(filepath.Base(f), filepath.Ext(f))
		created := fi.ModTime() // fall back to mtime where the filesystem has no creation time
		if bt, ok := birthTime(f); ok {
			created = bt
		}
		if err := s.st.SaveImport(owner.ID, f, name, created.Unix(), fi.ModTime().Unix(), fi.Size(), miss, ids); err != nil {
			log.Printf("playlist %s: %v", f, err)
			continue
		}
		log.Printf("playlist %q imported: %d songs, %d missing, %d duplicates dropped", name, len(ids), miss, total-miss-len(ids))
	}
	if !complete {
		return
	}
	if n := s.st.PruneImports(keep); n > 0 {
		log.Printf("removed %d imported playlists whose file is gone", n)
	}
}

// resolveM3U returns the unique, existing song ids in order, the number of unresolved entries and the entry total.
func (s *Scanner) resolveM3U(file string) (ids []int64, miss, total int) {
	f, err := os.Open(file)
	if err != nil {
		return
	}
	defer f.Close()
	dir := filepath.Dir(file)
	seen := map[int64]bool{}
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	first := true
	for sc.Scan() {
		line := sc.Text()
		if first {
			line = strings.TrimPrefix(line, "\ufeff")
			first = false
		}
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		if !utf8.ValidString(line) { // legacy Latin-1 .m3u
			r := make([]rune, 0, len(line))
			for i := 0; i < len(line); i++ {
				r = append(r, rune(line[i]))
			}
			line = string(r)
		}
		if strings.Contains(line, "://") {
			if !strings.HasPrefix(strings.ToLower(line), "file://") {
				continue // stream URLs are not library songs
			}
			if u, err := url.Parse(line); err == nil {
				line = u.Path
			}
		}
		total++
		id := s.lookup(dir, line)
		switch {
		case id == 0:
			miss++
		case !seen[id]:
			seen[id] = true
			ids = append(ids, id)
		}
	}
	return
}

func (s *Scanner) lookup(dir, entry string) int64 {
	entry = strings.ReplaceAll(entry, `\`, "/")
	var p string
	if filepath.IsAbs(entry) || (len(entry) > 1 && entry[1] == ':') {
		p = filepath.Clean(entry)
	} else {
		p = filepath.Join(dir, entry)
	}
	if id := s.st.SongIDByPath(p); id > 0 {
		return id
	}
	// Foreign or moved paths: match on the trailing components (artist/album/file, then album/file, then file).
	parts := strings.Split(strings.Trim(entry, "/"), "/")
	for n := min(3, len(parts)); n >= 1; n-- {
		if id := s.st.SongIDBySuffix(strings.Join(parts[len(parts)-n:], "/")); id > 0 {
			return id
		}
	}
	return 0
}
