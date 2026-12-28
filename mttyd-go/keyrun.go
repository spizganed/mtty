package main

import (
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// `mtty-key run`: a command gets the values of keys, and its output passes through the mask (keymask.go).

// keyDrain is how long an output may be quiet after the end of the command: a program that it left behind can hold it open.
const keyDrain = 500 * time.Millisecond

// keyValues is the private file of the app for a run.
type keyValues struct {
	Keys []struct {
		Name   string `json:"name"`
		Fields []struct {
			Var    string `json:"var"`
			Value  string `json:"value"`
			File   string `json:"file"`
			Data   string `json:"data"`
			Secret bool   `json:"secret"`
		} `json:"fields"`
	} `json:"keys"`
}

// setup gives the variables and the mask. The files of the keys go into dir.
func (v *keyValues) setup(dir string) (env []string, mask keyMask, err error) {
	mask = keyMask{}
	for i, k := range v.Keys {
		for j, f := range k.Fields {
			if !varNameOK(f.Var) {
				return nil, nil, errors.New("a variable of the key has a bad name")
			}
			value := f.Value
			if f.File != "" {
				data, err := base64.StdEncoding.DecodeString(f.Data)
				if err != nil {
					return nil, nil, errors.New("a file of the key could not be read")
				}
				sub := filepath.Join(dir, fmt.Sprintf("%d-%d", i, j)) // two keys can have a file with one name
				value = filepath.Join(sub, sanitizeUploadName(f.File))
				if os.Mkdir(sub, 0o700) != nil || os.WriteFile(value, data, 0o600) != nil {
					return nil, nil, errors.New("a file of the key could not be written")
				}
				if f.Secret {
					mask.file(data, k.Name)
				}
			} else if strings.ContainsRune(value, 0) {
				return nil, nil, errors.New("a value of the key has a zero byte")
			} else if f.Secret {
				mask.secret(value, k.Name)
				if t := strings.TrimSpace(value); t != value {
					mask.secret(t, k.Name)
				}
				mask.lines(value, k.Name)
			}
			env = append(env, f.Var+"="+value)
		}
	}
	return env, mask, nil
}

func varNameOK(s string) bool {
	for i, r := range s {
		if !(r == '_' || r >= 'A' && r <= 'Z' || r >= 'a' && r <= 'z' || i > 0 && r >= '0' && r <= '9') {
			return false
		}
	}
	return s != ""
}

// keyRunDir makes the folder of one run, and deletes those of runs that were killed: their process is gone.
func keyRunDir() (string, error) {
	sweepKeyRuns()
	base := keyFilesDir()
	if err := os.MkdirAll(base, 0o700); err != nil {
		return "", err
	}
	return os.MkdirTemp(base, "run-"+strconv.Itoa(os.Getpid())+"-")
}

func sweepKeyRuns() {
	dirs, _ := filepath.Glob(filepath.Join(keyFilesDir(), "run-*-*"))
	for _, d := range dirs {
		if pid, err := strconv.Atoi(strings.Split(filepath.Base(d), "-")[1]); err == nil && syscall.Kill(pid, 0) == syscall.ESRCH {
			_ = os.RemoveAll(d)
		}
	}
}

func keyRun(names, command []string) int {
	die := func(code int, text string) int {
		fmt.Fprintln(os.Stderr, "mtty-key: "+text)
		return code
	}
	path, err := exec.LookPath(command[0])
	if err != nil {
		if errors.Is(err, os.ErrPermission) {
			return die(126, command[0]+": permission denied")
		}
		return die(127, command[0]+": not found")
	}
	r, why, code := askDaemon("mtty-key", Msg{"what": "run", "names": names, "command": commandWords(command)})
	if code != 0 {
		if why != "" {
			return die(code, why)
		}
		return code
	}
	var v keyValues
	if err := takeKeyFile(r.Str("path"), &v); err != nil {
		return die(1, err.Error())
	}
	dir, err := keyRunDir()
	if err != nil {
		return die(1, "no folder for the files of the key")
	}
	defer os.RemoveAll(dir)
	env, mask, err := v.setup(dir)
	if err != nil {
		return die(1, err.Error())
	}
	cmd := exec.Command(path)
	cmd.Args = command
	cmd.Env = append(os.Environ(), env...)
	code, err = runMasked(cmd, mask)
	if err != nil {
		return die(126, command[0]+": did not start")
	}
	return code
}

// commandWords is the command for the card. One word stays quoted: it is a program here, not a line of a shell.
func commandWords(words []string) string {
	if len(words) == 1 && !shPlainRe.MatchString(words[0]) {
		return shellQuote(words[0])
	}
	return runCommandLine(words)
}

func isTerminal(f *os.File) bool {
	_, err := unix.IoctlGetTermios(int(f.Fd()), unix.TCGETS)
	return err == nil
}

// runMasked runs cmd with the stdin of this process and its masked outputs, and gives the exit code (128 + n for signal n). With a
// terminal on stdout the command gets a terminal too.
func runMasked(cmd *exec.Cmd, mask keyMask) (int, error) {
	stdin, stdout, stderr := os.Stdin, os.Stdout, os.Stderr
	var readers []*os.File
	var writers []*maskWriterFile
	cmd.Stdin = stdin
	open := func(to *os.File) (*os.File, error) {
		pr, pw, err := os.Pipe()
		if err != nil {
			return nil, err
		}
		readers = append(readers, pr)
		writers = append(writers, &maskWriterFile{pr, newMaskWriter(to, mask)})
		return pw, nil
	}
	var ends []*os.File // our copies of what the command holds
	defer func() {
		for _, f := range readers {
			_ = f.Close()
		}
	}()

	var master *os.File
	if isTerminal(stdout) {
		m, slave, err := openPTY()
		if err != nil {
			return 0, err
		}
		master = m
		readers, ends = append(readers, m), append(ends, slave)
		writers = append(writers, &maskWriterFile{m, newMaskWriter(stdout, mask)})
		size := func() {
			if ws, err := unix.IoctlGetWinsize(int(stdout.Fd()), unix.TIOCGWINSZ); err == nil {
				_ = setWinsize(m, int(ws.Col), int(ws.Row))
			}
		}
		size()
		winch := make(chan os.Signal, 1)
		signal.Notify(winch, syscall.SIGWINCH)
		defer signal.Stop(winch)
		go func() {
			for range winch {
				size()
			}
		}()
		cmd.Stdout = slave
		cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true, Setctty: true, Ctty: 1}
		if isTerminal(stdin) {
			cmd.Stdin = slave
			if old, err := unix.IoctlGetTermios(int(stdin.Fd()), unix.TCGETS); err == nil {
				raw := *old
				raw.Iflag &^= unix.IGNBRK | unix.BRKINT | unix.PARMRK | unix.ISTRIP | unix.INLCR | unix.IGNCR | unix.ICRNL | unix.IXON
				raw.Oflag &^= unix.OPOST
				raw.Lflag &^= unix.ECHO | unix.ECHONL | unix.ICANON | unix.ISIG | unix.IEXTEN
				raw.Cc[unix.VMIN], raw.Cc[unix.VTIME] = 1, 0
				_ = unix.IoctlSetTermios(int(stdin.Fd()), unix.TCSETS, &raw)
				defer unix.IoctlSetTermios(int(stdin.Fd()), unix.TCSETS, old)
			}
			go func() { _, _ = io.Copy(m, stdin) }()
		}
		if isTerminal(stderr) {
			cmd.Stderr = slave
		}
	} else {
		w, err := open(stdout)
		if err != nil {
			return 0, err
		}
		cmd.Stdout, ends = w, append(ends, w)
		a, err1 := stdout.Stat()
		b, err2 := stderr.Stat()
		if err1 == nil && err2 == nil && os.SameFile(a, b) {
			cmd.Stderr = w // 2>&1: one stream keeps its order
		}
	}
	if cmd.Stderr == nil {
		w, err := open(stderr)
		if err != nil {
			return 0, err
		}
		cmd.Stderr, ends = w, append(ends, w)
	}

	// A signal for this process goes on to the command. Ctrl+C on a terminal reaches both by itself.
	signals := make(chan os.Signal, 8)
	signal.Notify(signals, syscall.SIGINT, syscall.SIGQUIT, syscall.SIGTERM, syscall.SIGHUP, syscall.SIGUSR1, syscall.SIGUSR2)
	defer signal.Stop(signals)
	pipe := make(chan os.Signal, 1) // else the end of a reader (`| head`) ends this process before it cleans up
	signal.Notify(pipe, syscall.SIGPIPE)
	defer signal.Stop(pipe)
	err := cmd.Start()
	for _, f := range ends {
		_ = f.Close()
	}
	if err != nil {
		return 0, err
	}
	typed := isTerminal(stdin)
	go func() {
		for s := range signals {
			if master != nil || !typed || s != syscall.SIGINT && s != syscall.SIGQUIT {
				_ = cmd.Process.Signal(s)
			}
		}
	}()

	var wg sync.WaitGroup
	ended := make(chan struct{})
	for _, w := range writers {
		wg.Go(func() { w.copy(ended) })
	}
	_ = cmd.Wait()
	close(ended)
	for _, w := range writers {
		_ = w.from.SetReadDeadline(time.Now().Add(keyDrain)) // wakes a read that waits
	}
	wg.Wait()
	if st, ok := cmd.ProcessState.Sys().(syscall.WaitStatus); ok && st.Signaled() {
		return 128 + int(st.Signal()), nil
	}
	return cmd.ProcessState.ExitCode(), nil
}

type maskWriterFile struct {
	from *os.File
	to   *maskWriter
}

// copy ends with the stream, or when it is quiet after the end of the command.
func (c *maskWriterFile) copy(ended <-chan struct{}) {
	defer c.to.flush(true)
	b := make([]byte, 64<<10)
	for {
		select {
		case <-ended:
			_ = c.from.SetReadDeadline(time.Now().Add(keyDrain))
		default:
		}
		n, err := c.from.Read(b)
		if n > 0 {
			if _, werr := c.to.Write(b[:n]); werr != nil {
				_ = c.from.Close() // nobody reads us: the command gets its SIGPIPE
				return
			}
		}
		if err != nil {
			return
		}
	}
}
