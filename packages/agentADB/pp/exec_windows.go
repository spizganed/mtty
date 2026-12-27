package pp

import "errors"

// The guard is for mtty, which runs on Android.
func execve(string, []string) error { return errors.New("not on Windows") }
