package pp

import (
	"os/exec"
	"syscall"
)

// detach lets the program go on after pp and its console end (DETACHED_PROCESS).
func detach(c *exec.Cmd) { c.SysProcAttr = &syscall.SysProcAttr{CreationFlags: 0x8} }
