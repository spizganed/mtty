package main

import (
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// ServiceEntry represents a [service.<id>] section in ~/.config/mtty/services.toml.
type ServiceEntry struct {
	ID        string            `json:"id"`
	Label     string            `json:"label"`
	Command   string            `json:"command"`
	CWD       string            `json:"cwd"`
	Port      int               `json:"port,omitempty"`
	Autostart bool              `json:"autostart"`
	Restart   string            `json:"restart"`
	Env       map[string]string `json:"env,omitempty"`
}

func userHome() string {
	if h := os.Getenv("HOME"); h != "" {
		return h
	}
	h, _ := os.UserHomeDir()
	return h
}

func servicesFile() string {
	return filepath.Join(userHome(), ".config", "mtty", "services.toml")
}

func svcCacheDir() string {
	return filepath.Join(userHome(), ".cache", "mtty", "svc")
}

func svcPIDPath(id string) string {
	return filepath.Join(svcCacheDir(), id+".pid")
}

func svcLogPath(id string) string {
	return filepath.Join(svcCacheDir(), id+".log")
}

// parseServicesTOML parses [service.<id>] sections (and optional [service.<id>.env]) from services.toml.
func parseServicesTOML(text string) []*ServiceEntry {
	var order []*ServiceEntry
	byID := make(map[string]*ServiceEntry)
	var cur *ServiceEntry
	inEnv := false

	getOrCreate := func(id string) *ServiceEntry {
		if e, ok := byID[id]; ok {
			return e
		}
		e := &ServiceEntry{
			ID:      id,
			Restart: "false",
			Env:     make(map[string]string),
		}
		byID[id] = e
		order = append(order, e)
		return e
	}

	for _, raw := range strings.Split(text, "\n") {
		line := strings.TrimSpace(raw)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		if strings.HasPrefix(line, "[") && strings.HasSuffix(line, "]") {
			sec := strings.TrimSpace(line[1 : len(line)-1])
			cur = nil
			inEnv = false
			if rest, ok := strings.CutPrefix(sec, "service."); ok {
				if id, ok := strings.CutSuffix(rest, ".env"); ok && id != "" {
					cur = getOrCreate(id)
					inEnv = true
				} else if rest != "" && !strings.Contains(rest, ".") {
					cur = getOrCreate(rest)
				}
			}
			continue
		}
		if cur == nil {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		k = strings.TrimSpace(k)
		v = stripTOMLComment(strings.TrimSpace(v))
		if inEnv {
			cur.Env[k] = parseTOMLString(v)
			continue
		}
		switch k {
		case "label":
			cur.Label = parseTOMLString(v)
		case "command":
			cur.Command = parseTOMLString(v)
		case "cwd":
			cur.CWD = parseTOMLString(v)
		case "port":
			if n, err := strconv.Atoi(strings.TrimSpace(v)); err == nil {
				cur.Port = n
			}
		case "autostart":
			cur.Autostart = strings.TrimSpace(v) == "true"
		case "restart":
			cur.Restart = parseTOMLString(v)
		case "env":
			for ek, ev := range parseTOMLInlineTable(v) {
				cur.Env[ek] = ev
			}
		}
	}
	return order
}

func stripTOMLComment(v string) string {
	inDouble := false
	inSingle := false
	escaped := false
	for i := 0; i < len(v); i++ {
		c := v[i]
		if inDouble {
			if escaped {
				escaped = false
			} else if c == '\\' {
				escaped = true
			} else if c == '"' {
				inDouble = false
			}
		} else if inSingle {
			if c == '\'' {
				inSingle = false
			}
		} else {
			switch c {
			case '"':
				inDouble = true
			case '\'':
				inSingle = true
			case '#':
				return strings.TrimSpace(v[:i])
			}
		}
	}
	return v
}

func parseTOMLString(v string) string {
	v = strings.TrimSpace(v)
	if len(v) >= 2 && v[0] == '"' && v[len(v)-1] == '"' {
		var b strings.Builder
		for i := 1; i < len(v)-1; i++ {
			if v[i] == '\\' && i+1 < len(v)-1 {
				i++
				switch v[i] {
				case 'n':
					b.WriteByte('\n')
				case 'r':
					b.WriteByte('\r')
				case 't':
					b.WriteByte('\t')
				case '\\':
					b.WriteByte('\\')
				case '"':
					b.WriteByte('"')
				default:
					b.WriteByte(v[i])
				}
				continue
			}
			b.WriteByte(v[i])
		}
		return b.String()
	}
	if len(v) >= 2 && v[0] == '\'' && v[len(v)-1] == '\'' {
		return v[1 : len(v)-1]
	}
	return v
}

func parseTOMLInlineTable(v string) map[string]string {
	out := make(map[string]string)
	v = strings.TrimSpace(v)
	if !strings.HasPrefix(v, "{") || !strings.HasSuffix(v, "}") {
		return out
	}
	inner := v[1 : len(v)-1]
	var parts []string
	var cur strings.Builder
	inDouble, inSingle, escaped := false, false, false
	for i := 0; i < len(inner); i++ {
		c := inner[i]
		if inDouble {
			if escaped {
				escaped = false
			} else if c == '\\' {
				escaped = true
			} else if c == '"' {
				inDouble = false
			}
			cur.WriteByte(c)
		} else if inSingle {
			if c == '\'' {
				inSingle = false
			}
			cur.WriteByte(c)
		} else {
			switch c {
			case '"':
				inDouble = true
				cur.WriteByte(c)
			case '\'':
				inSingle = true
				cur.WriteByte(c)
			case ',':
				parts = append(parts, cur.String())
				cur.Reset()
			default:
				cur.WriteByte(c)
			}
		}
	}
	if cur.Len() > 0 {
		parts = append(parts, cur.String())
	}
	for _, p := range parts {
		k, val, ok := strings.Cut(p, "=")
		if !ok {
			continue
		}
		out[strings.TrimSpace(k)] = parseTOMLString(val)
	}
	return out
}

func readServicePID(id string) int {
	b, err := os.ReadFile(svcPIDPath(id))
	if err != nil {
		return 0
	}
	f := strings.Fields(string(b))
	if len(f) != 2 {
		return 0
	}
	pid, err := strconv.Atoi(f[0])
	if err != nil || pid <= 0 || !runsSince(pid, f[1]) {
		return 0
	}
	return pid
}

func serviceState(id string) string {
	if safeID(id) && readServicePID(id) > 0 {
		return "running"
	}
	return "stopped"
}

func startService(e *ServiceEntry) error {
	if !safeID(e.ID) { // it is a part of file names
		return fmt.Errorf("bad service id %q", e.ID)
	}
	if serviceState(e.ID) == "running" {
		return nil
	}
	if strings.TrimSpace(e.Command) == "" {
		return fmt.Errorf("service %s has no command", e.ID)
	}
	if err := os.MkdirAll(svcCacheDir(), 0o700); err != nil {
		return err
	}
	logF, err := os.OpenFile(svcLogPath(e.ID), os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		return err
	}
	cmd := exec.Command("sh", "-c", e.Command)
	if e.CWD != "" {
		cmd.Dir = e.CWD
	}
	if len(e.Env) > 0 {
		env := os.Environ()
		for k, v := range e.Env {
			env = append(env, k+"="+v)
		}
		cmd.Env = env
	}
	cmd.Stdin = nil
	cmd.Stdout = logF
	cmd.Stderr = logF
	cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
	if err := cmd.Start(); err != nil {
		_ = logF.Close()
		return err
	}
	_ = logF.Close()
	pid := cmd.Process.Pid
	go func() { _ = cmd.Wait() }() // no zombie while this process lives
	// With its start time: after a restart of the phone the pid is of another program.
	_, start := procStat(pid)
	return writeAtomicFile(svcPIDPath(e.ID), []byte(strconv.Itoa(pid)+" "+start+"\n"), 0o600)
}

func stopService(id string) error {
	if !safeID(id) {
		return fmt.Errorf("bad service id %q", id)
	}
	killGroup(readServicePID(id), 3*time.Second)
	_ = os.Remove(svcPIDPath(id))
	return nil
}

const svcLogTail = 1 << 20

// readServiceLogs gives the last n lines. It reads the end of the file only: a log can be large.
func readServiceLogs(id string, n int) ([]string, error) {
	if !safeID(id) {
		return nil, fmt.Errorf("bad service id %q", id)
	}
	if n <= 0 {
		n = 200
	}
	f, err := os.Open(svcLogPath(id))
	if err != nil {
		if os.IsNotExist(err) {
			return nil, nil
		}
		return nil, err
	}
	defer f.Close()
	if st, err := f.Stat(); err == nil && st.Size() > svcLogTail {
		if _, err := f.Seek(-svcLogTail, io.SeekEnd); err != nil {
			return nil, err
		}
	}
	b, err := io.ReadAll(f)
	if err != nil {
		return nil, err
	}
	text := strings.TrimRight(string(b), "\n")
	if text == "" {
		return nil, nil
	}
	lines := strings.Split(text, "\n")
	return lines[max(0, len(lines)-n):], nil
}

// --- systemctl / journalctl ---

type systemdUnit map[string]map[string][]string

var (
	unitSecRe    = regexp.MustCompile(`^\[(.+)\]$`)
	unitKVRe     = regexp.MustCompile(`^([0-9A-Za-z_-]+)\s*=\s*(.*)$`)
	envWordRe    = regexp.MustCompile(`"([^"]*)"|'([^']*)'|(\S+)`)
	unitSuffixRe = regexp.MustCompile(`\.(service|socket|timer|target|mount|path)$`)
	unitTmplRe   = regexp.MustCompile(`^([^@]+)@([^.]*)\.([0-9A-Za-z_]+)$`)
	nonIDRe      = regexp.MustCompile(`[^A-Za-z0-9_-]+`)
	envNameRe    = regexp.MustCompile(`^[A-Za-z_][0-9A-Za-z_]*=`)
	autoTrueRe   = regexp.MustCompile(`(?m)^autostart\s*=\s*true`)
	autoLineRe   = regexp.MustCompile(`(?m)^autostart\s*=.*$`)
)

func parseUnit(text string) systemdUnit {
	out := make(systemdUnit)
	sec := ""
	joined := strings.ReplaceAll(text, "\\\n", " ")
	for _, raw := range strings.Split(joined, "\n") {
		line := strings.TrimSpace(raw)
		if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, ";") {
			continue
		}
		if m := unitSecRe.FindStringSubmatch(line); m != nil {
			sec = m[1]
			if out[sec] == nil {
				out[sec] = make(map[string][]string)
			}
			continue
		}
		if sec != "" {
			if m := unitKVRe.FindStringSubmatch(line); m != nil {
				out[sec][m[1]] = append(out[sec][m[1]], m[2])
			}
		}
	}
	return out
}

func shellQuote(s string) string {
	return "'" + strings.ReplaceAll(s, "'", "'\\''") + "'"
}

func unitNameParts(arg string) (name, file, instance string) {
	name = arg
	if !unitSuffixRe.MatchString(arg) {
		name = arg + ".service"
	}
	if m := unitTmplRe.FindStringSubmatch(name); m != nil {
		return name, m[1] + "@." + m[3], m[2]
	}
	return name, name, ""
}

func unitServiceID(name string) string {
	n := strings.TrimSuffix(name, ".service")
	n = nonIDRe.ReplaceAllString(n, "-")
	n = strings.Trim(n, "-")
	if len(n) > 40 {
		n = strings.TrimRight(n[:40], "-")
	}
	return n
}

func lastVal(sec map[string][]string, k string) (string, bool) {
	v := sec[k]
	if len(v) == 0 {
		return "", false
	}
	return v[len(v)-1], true
}

func entryOfUnit(unit systemdUnit, name, instance string) *ServiceEntry {
	svc := unit["Service"]
	home := userHome()
	p := strings.TrimSuffix(strings.SplitN(name, "@", 2)[0], ".service")
	spec := func(s string) string {
		r := strings.NewReplacer(
			"%%", "\x00",
			"%i", instance,
			"%I", instance,
			"%n", name,
			"%N", strings.TrimSuffix(name, ".service"),
			"%p", p,
			"%h", home,
			"%t", "/run",
		)
		return strings.ReplaceAll(r.Replace(s), "\x00", "%")
	}
	cleanExec := func(v string) string {
		return strings.TrimLeft(spec(v), "-@:+!")
	}
	var start []string
	for _, s := range svc["ExecStart"] {
		if s != "" {
			start = append(start, s)
		}
	}
	if len(start) == 0 {
		return nil
	}
	typ, ok := lastVal(svc, "Type")
	if !ok {
		typ = "simple"
	}
	var parts []string
	if len(svc["EnvironmentFile"]) > 0 {
		parts = append(parts, "set -a")
	}
	for _, f := range svc["EnvironmentFile"] {
		opt := strings.HasPrefix(f, "-")
		path := spec(strings.TrimPrefix(f, "-"))
		q := shellQuote(path)
		if opt {
			parts = append(parts, fmt.Sprintf("[ -f %s ] && . %s", q, q))
		} else {
			parts = append(parts, ". "+q)
		}
	}
	var envItems []string
	for _, v := range svc["Environment"] {
		for _, m := range envWordRe.FindAllStringSubmatch(spec(v), -1) {
			w := m[1]
			if w == "" {
				w = m[2]
			}
			if w == "" {
				w = m[3]
			}
			if envNameRe.MatchString(w) {
				if idx := strings.IndexByte(w, '='); idx >= 0 {
					envItems = append(envItems, w[:idx]+"="+shellQuote(w[idx+1:]))
				}
			}
		}
	}
	if len(envItems) > 0 {
		parts = append(parts, "export "+strings.Join(envItems, " "))
	}
	for _, pre := range svc["ExecStartPre"] {
		if strings.HasPrefix(pre, "-") {
			parts = append(parts, cleanExec(pre)+" || true")
		} else {
			parts = append(parts, cleanExec(pre))
		}
	}
	pidFile, hasPID := lastVal(svc, "PIDFile")
	if typ == "forking" && hasPID {
		pf := shellQuote(spec(pidFile))
		parts = append(parts, fmt.Sprintf(
			"rm -f %s && %s && i=0 && while [ ! -s %s ] && [ \"$i\" -lt 100 ]; do sleep 0.1; i=$((i+1)); done && exec tail --pid=\"$(cat %s)\" -f /dev/null",
			pf, cleanExec(start[len(start)-1]), pf, pf,
		))
	} else if typ == "oneshot" {
		for _, s := range start {
			parts = append(parts, cleanExec(s))
		}
	} else {
		parts = append(parts, "exec "+cleanExec(start[len(start)-1]))
	}
	command := strings.Join(parts, "; ")
	user, _ := lastVal(svc, "User")
	if user != "" && user != "root" && user != "0" {
		command = fmt.Sprintf("su -s /bin/sh -c %s %s", shellQuote(command), shellQuote(user))
	}
	var dirs []string
	for _, d := range svc["RuntimeDirectory"] {
		for _, x := range strings.Fields(d) {
			dirs = append(dirs, shellQuote("/run/"+x))
		}
	}
	if len(dirs) > 0 {
		dj := strings.Join(dirs, " ")
		own := ""
		if user != "" && user != "root" && user != "0" {
			own = fmt.Sprintf("chown %s %s; ", shellQuote(user), dj)
		}
		command = fmt.Sprintf("mkdir -p %s; %s%s", dj, own, command)
	}
	restart := "on-failure"
	r, _ := lastVal(svc, "Restart")
	if typ == "oneshot" || r == "" || r == "no" {
		restart = "false"
	} else if r == "always" {
		restart = "true"
	}
	desc, _ := lastVal(unit["Unit"], "Description")
	if desc == "" {
		desc = name
	}
	desc = spec(desc)
	if len([]rune(desc)) > 80 {
		desc = string([]rune(desc)[:80])
	}
	cwd, _ := lastVal(svc, "WorkingDirectory")
	cwd = strings.TrimPrefix(cwd, "-")
	if cwd == "" {
		cwd = "/"
	}
	return &ServiceEntry{
		ID:      unitServiceID(name),
		Label:   desc,
		Command: "sh -c " + shellQuote(command),
		CWD:     spec(cwd),
		Restart: restart,
	}
}

func tomlQuote(s string) string {
	s = strings.ReplaceAll(s, "\\", "\\\\")
	s = strings.ReplaceAll(s, "\"", "\\\"")
	return "\"" + s + "\""
}

func findServiceSection(toml, id string) int {
	header := "[service." + id + "]"
	offset := 0
	for _, line := range strings.SplitAfter(toml, "\n") {
		if strings.TrimSpace(line) == header {
			return offset
		}
		offset += len(line)
	}
	return -1
}

func withServiceEntry(toml string, e *ServiceEntry, autostart *bool) string {
	head := "[service." + e.ID + "]"
	if at := findServiceSection(toml, e.ID); at >= 0 {
		if autostart == nil {
			return toml
		}
		end := len(toml)
		if idx := strings.Index(toml[at+1:], "\n["); idx >= 0 {
			end = at + 1 + idx
		}
		block := toml[at:end]
		line := fmt.Sprintf("autostart = %t", *autostart)
		var nb string
		if autoLineRe.MatchString(block) {
			nb = autoLineRe.ReplaceAllString(block, line)
		} else {
			nb = strings.Replace(block, head, head+"\n"+line, 1)
		}
		return toml[:at] + nb + toml[end:]
	}
	auto := false
	if autostart != nil {
		auto = *autostart
	}
	restart := e.Restart
	if restart != "true" && restart != "false" {
		restart = tomlQuote(restart)
	}
	lines := []string{
		head,
		"label = " + tomlQuote(e.Label),
		"command = " + tomlQuote(e.Command),
		"cwd = " + tomlQuote(e.CWD),
		fmt.Sprintf("autostart = %t", auto),
		"restart = " + restart,
	}
	base := strings.TrimRight(toml, "\n")
	sep := "\n\n"
	if strings.TrimSpace(toml) == "" {
		sep = ""
	}
	return base + sep + strings.Join(lines, "\n") + "\n"
}

var unitDirs = []string{
	"/etc/systemd/system",
	"/run/systemd/system",
	"/usr/local/lib/systemd/system",
	"/lib/systemd/system",
	"/usr/lib/systemd/system",
}

func findUnitFile(file string) string {
	dirs := append([]string(nil), unitDirs...)
	dirs = append(dirs,
		filepath.Join(userHome(), ".config", "systemd", "user"),
		"/etc/systemd/user",
		"/usr/lib/systemd/user",
	)
	for _, d := range dirs {
		p := filepath.Join(d, file)
		if _, err := os.Stat(p); err == nil {
			return p
		}
	}
	return ""
}

func unitKnown(id string) bool {
	b, err := os.ReadFile(servicesFile())
	if err != nil {
		return false
	}
	return findServiceSection(string(b), id) >= 0
}

func plainWords(argv []string) []string {
	withVal := map[string]bool{
		"-n": true, "--lines": true, "-o": true, "--output": true,
		"-t": true, "--type": true, "-p": true, "--property": true,
		"-H": true, "--host": true, "-M": true, "--machine": true,
		"-s": true, "--signal": true, "--state": true, "--job-mode": true,
		"--kill-mode": true, "--kill-whom": true, "--root": true,
	}
	var out []string
	skip := false
	for _, a := range argv {
		if skip {
			skip = false
			continue
		}
		if withVal[a] {
			skip = true
			continue
		}
		if strings.HasPrefix(a, "-") {
			continue
		}
		out = append(out, a)
	}
	return out
}

func journalArgs(argv []string) (unit string, lines int, follow bool) {
	lines = 200
	parseNum := func(s string) int {
		if n, err := strconv.Atoi(strings.TrimSpace(s)); err == nil && n != 0 {
			return n
		}
		return 200
	}
	for i := 0; i < len(argv); i++ {
		a := argv[i]
		if strings.HasPrefix(a, "--") {
			name, val, hasEq := strings.Cut(a[2:], "=")
			switch name {
			case "unit":
				if hasEq {
					unit = val
				} else if i+1 < len(argv) {
					i++
					unit = argv[i]
				}
			case "lines":
				if hasEq {
					lines = parseNum(val)
				} else if i+1 < len(argv) {
					i++
					lines = parseNum(argv[i])
				}
			case "follow":
				follow = true
			}
		} else if strings.HasPrefix(a, "-") && len(a) > 1 {
			short := a[1:]
			for j := 0; j < len(short); j++ {
				c := short[j]
				rest := short[j+1:]
				switch c {
				case 'f':
					follow = true
				case 'u':
					if rest != "" {
						unit = rest
					} else if i+1 < len(argv) {
						i++
						unit = argv[i]
					}
					j = len(short)
				case 'n':
					if rest != "" {
						lines = parseNum(rest)
					} else if i+1 < len(argv) {
						i++
						lines = parseNum(argv[i])
					}
					j = len(short)
				case 'o', 'p', 't', 'S', 'U', 'g', 'D', 'M':
					j = len(short)
				}
			}
		}
	}
	return unit, lines, follow
}
