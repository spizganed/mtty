//go:build !windows

package pp

import (
	"os/exec"
	"syscall"
)

// detach lets the program go on after pp and its terminal end.
func detach(c *exec.Cmd) { c.SysProcAttr = &syscall.SysProcAttr{Setsid: true} }
