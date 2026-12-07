package api

import "os"

// fileOwner: Windows files have no uid. A value no process has, so a file already there is left alone.
func fileOwner(os.FileInfo) int { return -2 }
