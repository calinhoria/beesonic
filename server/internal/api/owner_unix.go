//go:build unix

package api

import (
	"os"
	"syscall"
)

// fileOwner is the uid owning a file (-1 if unknown).
func fileOwner(fi os.FileInfo) int {
	if st, ok := fi.Sys().(*syscall.Stat_t); ok {
		return int(st.Uid)
	}
	return -1
}
