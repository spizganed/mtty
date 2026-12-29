package main

import (
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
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

// userHome is the home of a command. Without an absolute HOME it is a place where nothing can be, not even for root: never
// the current folder, and never the real home, which a test with a wrong HOME must not touch.
func userHome() string {
	if h := os.Getenv("HOME"); filepath.IsAbs(h) {
		return h
	}
	return os.DevNull
}

func servicesFile() string {
	return filepath.Join(userHome(), ".config", "mtty", "services.toml")
}

// --- systemctl / journalctl ---

type systemdUnit map[string]map[string][]string

var (
	unitSecRe    = regexp.MustCompile(`^\[(.+)\]$`)
	unitKVRe     = regexp.MustCompile(`^([0-9A-Za-z_-]+)\s*=\s*(.*)$`)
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

// unitWords splits a value as systemd does: quotes hold a word together, and a backslash keeps the next character.
func unitWords(s string) (words []string) {
	var w strings.Builder
	in, quote := false, rune(0)
	esc := false
	for i, c := range s {
		switch {
		case esc:
			esc = false
			switch c {
			case 'n':
				c = '\n'
			case 't':
				c = '\t'
			case 's':
				c = ' '
			case '\\', '"', '\'', ' ':
			default:
				w.WriteByte('\\')
			}
			w.WriteRune(c)
		case c == '\\':
			in, esc = true, true
		case c == quote:
			quote = 0
		case quote == 0 && (c == '"' || c == '\'') && strings.ContainsRune(s[i+1:], c): // alone it is a letter
			in, quote = true, c
		case quote == 0 && (c == ' ' || c == '\t'):
			if in {
				words = append(words, w.String())
			}
			w.Reset()
			in = false
		default:
			in = true
			w.WriteRune(c)
		}
	}
	if in {
		words = append(words, w.String())
	}
	return words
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
		for _, w := range unitWords(spec(v)) {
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
