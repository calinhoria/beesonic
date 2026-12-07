package store

import (
	"os"
	"path/filepath"
	"testing"
)

func TestOpenKeepsLibraryFromBeforeRename(t *testing.T) {
	dir := t.TempDir()
	s, err := Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.SetSetting("kept", "yes"); err != nil {
		t.Fatal(err)
	}
	s.DB.Close()
	if err := os.Rename(filepath.Join(dir, "beesonic.db"), filepath.Join(dir, "castbox.db")); err != nil {
		t.Fatal(err)
	}
	if s, err = Open(dir); err != nil {
		t.Fatal(err)
	}
	defer s.DB.Close()
	if got := s.Setting("kept"); got != "yes" {
		t.Errorf("setting after the rename: %q", got)
	}
}
