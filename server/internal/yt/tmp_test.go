package yt

import (
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

func TestDownloadFolder(t *testing.T) {
	dir, work := t.TempDir(), t.TempDir()
	if got := downloadFolder("", work); got != work {
		t.Fatalf("not set: %s", got)
	}
	if got := downloadFolder(filepath.Join(dir, "file", "x"), work); got == work {
		t.Fatal("a folder that can be made was not used")
	}
	mine, old := filepath.Join(dir, "mine"), filepath.Join(dir, "beesonic-ytdl", "old")
	_ = os.WriteFile(mine, nil, 0o644)
	_ = os.MkdirAll(old, 0o755)
	if got := downloadFolder(dir, work); got != filepath.Join(dir, "beesonic-ytdl") {
		t.Fatalf("set: %s", got)
	}
	if _, err := os.Stat(old); err == nil {
		t.Fatal("what a restart left is still there")
	}
	if _, err := os.Stat(mine); err != nil {
		t.Fatal("somebody else's file is gone")
	}
	if got := downloadFolder(mine, work); got != work { // a file, not a folder
		t.Fatalf("cannot be used: %s", got)
	}
}

// From another disk the song is copied under a hidden name first, and nothing is left when that fails.
func TestSaveFromAnotherDisk(t *testing.T) {
	py, err := exec.LookPath("python3")
	if err != nil {
		t.Skip("no python3")
	}
	const code = `
import errno, os, sys
sys.path.insert(0, 'internal/yt' if os.path.isdir('internal/yt') else '.')
sys.dont_write_bytecode = True
import ytsave
d = sys.argv[1]; out, final = d + '/out.mp3', d + '/song.mp3'
real, seen = os.replace, []
def replace(a, b):
    seen.append(os.path.basename(a))
    if a == out: raise OSError(errno.EXDEV, 'another disk')
    real(a, b)
os.replace = replace
open(out, 'w').write('music'); ytsave.move(out, final)
assert open(final).read() == 'music' and seen == ['out.mp3', '.song.mp3.part'], seen
os.remove(final)
def full(a, b):
    open(b, 'w').write('mu'); raise OSError(errno.ENOSPC, 'full')
ytsave.shutil.copyfile = full
try: ytsave.move(out, final); raise SystemExit('no error')
except OSError: pass
assert sorted(os.listdir(d)) == ['out.mp3'], os.listdir(d)
`
	if out, err := exec.Command(py, "-c", code, t.TempDir()).CombinedOutput(); err != nil {
		t.Fatalf("%v: %s", err, out)
	}
}
