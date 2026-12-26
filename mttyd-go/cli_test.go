package main

import (
	"bytes"
	"encoding/json"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

// The test binary is the mttyd command when this is set: a delegate starts itself again for --bg and for the bridges.
func init() {
	if os.Getenv("MTTY_CLI_TEST") == "1" {
		_, code := runCLI(os.Args)
		os.Exit(code)
	}
}

// cliHome gives the test a home of its own and none of the MTTY_* variables of the session that runs the tests.
func cliHome(t *testing.T) string {
	t.Helper()
	home, err := os.MkdirTemp("", "mtty-cli-")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.RemoveAll(home) })
	for _, kv := range os.Environ() {
		if k, _, _ := strings.Cut(kv, "="); strings.HasPrefix(k, "MTTY") {
			t.Setenv(k, "") // puts the old value back after the test
			_ = os.Unsetenv(k)
		}
	}
	t.Setenv("HOME", home)
	return home
}

func writeFile(t *testing.T, path, text string, mode os.FileMode) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(text), mode); err != nil {
		t.Fatal(err)
	}
	_ = os.Chmod(path, mode) // the umask can take bits away
}

// capture runs f with stdin from in, and gives its exit code, stdout and stderr.
func capture(t *testing.T, in string, f func() int) (int, string, string) {
	t.Helper()
	dir := t.TempDir()
	writeFile(t, filepath.Join(dir, "in"), in, 0o600)
	stdin, _ := os.Open(filepath.Join(dir, "in"))
	stdout, _ := os.Create(filepath.Join(dir, "out"))
	stderr, _ := os.Create(filepath.Join(dir, "err"))
	oldIn, oldOut, oldErr := os.Stdin, os.Stdout, os.Stderr
	os.Stdin, os.Stdout, os.Stderr = stdin, stdout, stderr
	defer func() { os.Stdin, os.Stdout, os.Stderr = oldIn, oldOut, oldErr }()
	code := f()
	for _, f := range []*os.File{stdin, stdout, stderr} {
		_ = f.Close()
	}
	out, _ := os.ReadFile(stdout.Name())
	errOut, _ := os.ReadFile(stderr.Name())
	return code, string(out), string(errOut)
}

func cli(t *testing.T, args ...string) (int, string, string) {
	t.Helper()
	return capture(t, "", func() int {
		_, code := runCLI(append([]string{"mttyd"}, args...))
		return code
	})
}

// fakeMttyd listens on the socket of mttyd in home and answers each message with the lines that answer gives.
func fakeMttyd(t *testing.T, home string, answer func(m Msg) []string) func() []Msg {
	t.Helper()
	writeFile(t, filepath.Join(home, ".config/mtty/token"), "a&b\n", 0o600)
	ln, err := net.Listen("unix", filepath.Join(home, ".config/mtty/mttyd.sock"))
	if err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	var got []Msg
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("token") != "a&b" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		up := websocket.Upgrader{}
		conn, err := up.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()
		for {
			var m Msg
			if conn.ReadJSON(&m) != nil {
				return
			}
			mu.Lock()
			got = append(got, m)
			mu.Unlock()
			for _, line := range answer(m) {
				_ = conn.WriteMessage(websocket.TextMessage, []byte(line))
			}
		}
	})}
	go func() { _ = srv.Serve(ln) }()
	t.Cleanup(func() { _ = srv.Close() })
	return func() []Msg {
		mu.Lock()
		defer mu.Unlock()
		return slices.Clone(got)
	}
}

func eq[T comparable](t *testing.T, what string, got, want T) {
	t.Helper()
	if got != want {
		t.Errorf("%s:\n got %#v\nwant %#v", what, got, want)
	}
}

func has(t *testing.T, what, text, part string) {
	t.Helper()
	if !strings.Contains(text, part) {
		t.Errorf("%s: no %q in %q", what, part, text)
	}
}

func waitUntil(ms int, f func() bool) bool {
	for end := time.Now().Add(time.Duration(ms) * time.Millisecond); time.Now().Before(end); time.Sleep(30 * time.Millisecond) {
		if f() {
			return true
		}
	}
	return f()
}

// processLives: a zombie still answers a signal.
func processLives(pid int) bool {
	state, _ := procStat(pid)
	return state != "" && state != "Z"
}

// ---- the dispatch

func TestCLIDispatch(t *testing.T) {
	cliHome(t)
	if handled, _ := runCLI([]string{"/opt/mtty/mttyd/mttyd"}); handled {
		t.Error("a start with no argument is the daemon")
	}
	for _, a := range []string{"nonsense", "--help", "-v", "--port=1", "--", ""} {
		code, _, errOut := cli(t, a)
		eq(t, a, code, 2)
		has(t, a, errOut, "mttyd: unknown")
	}
	code, out, _ := cli(t, "--version")
	eq(t, "version", code, 0)
	eq(t, "version", out, mttydVersion+"\n")
	code, _, errOut := capture(t, "", func() int {
		_, code := runCLI([]string{"/usr/local/bin/mtty-run"})
		return code
	})
	eq(t, "link name", code, 2)
	has(t, "link name", errOut, "usage: mtty-run")
	code, _, _ = capture(t, "", func() int {
		_, code := runCLI([]string{"/usr/local/bin/systemctl", "daemon-reload"})
		return code
	})
	eq(t, "systemctl link", code, 0)
}

// ---- helper-guard

func TestCLIHelperGuard(t *testing.T) {
	for cmd, want := range map[string]string{
		"agy --model x -p 'hi'": "antigravity",
		"cd /tmp && timeout 170 agy --model m -p \"$(cat a)\" > o": "antigravity",
		"FOO=1 nohup ~/.local/bin/claude --print hi &":             "claude",
		"codex exec 'fix it'":                                      "codex",
		"opencode run hi":                                          "opencode",
		"pi -p x":                                                  "pimono",
		"omp --prompt=x":                                           "pi",
		"hermes chat -q hi":                                        "hermes",
		"mtty-delegate antigravity \"use agy -p\"":                 "",
		"agy models":                                               "",
		"claude --version":                                         "",
		"codex --help":                                             "",
		"rg 'claude -p' src":                                       "",
		"git commit -m 'drop claude -p'":                           "",
		"mkdir -p codex":                                           "",
		"pip install x":                                            "",
		"MTTY_HEADLESS=1 claude -p hi":                             "",
	} {
		eq(t, cmd, headlessAgent(cmd), want)
	}
	for in, want := range map[string]int{
		`{"tool_input":{"command":"claude -p hi"}}`: 2,
		`{"tool_input":{"command":"ls"}}`:           0,
		`{"tool_input":{"command":5}}`:              0,
		`not json`:                                  0,
		``:                                          0,
	} {
		code, _, errOut := capture(t, in, runHelperGuard)
		eq(t, in, code, want)
		if want == 2 {
			has(t, in, errOut, `mtty-delegate claude --bg --role "Short title"`)
		}
	}
}

// ---- api

func TestCLIAPI(t *testing.T) {
	home := cliHome(t)
	for args, want := range map[string]int{"": 2, "nope": 2, "toast": 2, "notify": 2, "dialog": 2, "dialog --choice a,b,c,d Which?": 2, "dialog --choice , Which?": 2, "battery": 3} {
		code, _, _ := cli(t, append([]string{"api"}, strings.Fields(args)...)...)
		eq(t, args, code, want)
	}
	t.Setenv("MTTY_SESSION", "s1")
	got := fakeMttyd(t, home, func(m Msg) []string {
		switch m.Str("cmd") {
		case "battery":
			return []string{`{"t":"sessions"}`, `{"t":"api-res","ok":true,"data":{"percent":80,"a":"<&>\u003c\\u003c","big":12345678901234567890}}`}
		case "toast":
			return []string{`{"t":"api-res","ok":false,"error":"no access"}`}
		case "open":
			return []string{`{"t":"api-res","ok":false}`}
		}
		text, _ := json.Marshal(m["text"])
		return []string{`{"t":"api-res","ok":true,"text":` + string(text) + `}`}
	})
	code, out, _ := cli(t, "api", "battery")
	eq(t, "battery", code, 0)
	eq(t, "the order and the numbers of the app stay", out, "{\n  \"percent\": 80,\n  \"a\": \"<&><\\\\u003c\",\n  \"big\": 12345678901234567890\n}\n")
	eq(t, "session", got()[0].Str("session"), "s1")
	code, _, errOut := cli(t, "api", "toast", "hi")
	eq(t, "refused", code, 1)
	eq(t, "refused", errOut, "mtty-api: no access\n")
	_, _, errOut = cli(t, "api", "open", "x")
	eq(t, "no reason", errOut, "mtty-api: undefined\n")
	_, out, _ = cli(t, "api", "notify", "Title", "more", "text")
	eq(t, "notify", out, "Title\nmore text\n")
	_, out, _ = capture(t, "from stdin\n", func() int { return runAPI([]string{"clipboard-set"}) })
	eq(t, "stdin", out, "from stdin\n")
	_, out, _ = cli(t, "api", "share", "/a/../b")
	eq(t, "share", out, "/b\n")
	_, out, _ = cli(t, "api", "dialog", "--choice", "a, b", "Which", "one?")
	var d Msg
	_ = json.Unmarshal([]byte(out), &d)
	eq(t, "dialog", d.Str("kind")+"|"+d.Str("question")+"|"+asStr(d["options"]), "choice|Which one?|a,b")
}

func TestCLILinkErrors(t *testing.T) {
	home := cliHome(t)
	_, _, errOut := cli(t, "run", "list")
	eq(t, "no token", errOut, "mtty-run: no token in ~/.config/mtty/token. Open mtty first.\n")

	// Another program can hold the port of mttyd: it must not get the token.
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	hits := make(chan bool, 9)
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			hits <- true
			_ = c.Close()
		}
	}()
	_, port, _ := net.SplitHostPort(ln.Addr().String())
	t.Setenv("MTTY_PORT", port)
	token := filepath.Join(home, ".config/mtty/token")
	writeFile(t, token, "secret", 0o600)
	code, _, errOut := cli(t, "svc", "list")
	eq(t, "down", code, 3)
	eq(t, "down", errOut, "mtty-svc: cannot reach mttyd: it does not run\n")
	eq(t, "the port got nothing", len(hits), 0)

	fakeMttyd(t, home, func(Msg) []string { return nil })
	writeFile(t, token, "wrong", 0o600)
	_, _, errOut = cli(t, "svc", "list")
	eq(t, "refused", errOut, "mtty-svc: cannot reach mttyd: Unexpected server response: 401\n")
}

func TestCLIPhoneMCP(t *testing.T) {
	cliHome(t)
	in := strings.Join([]string{
		`{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo":{"name":"claude-code"}}}`,
		`{"jsonrpc":"2.0","method":"notifications/initialized"}`, ``, `nope`,
		`{"jsonrpc":"2.0","id":9007199254740993,"method":"tools/list"}`,
		`{"jsonrpc":"2.0","id":3,"method":"x"}`,
		`{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"battery"}}`,
	}, "\n")
	var out bytes.Buffer
	eq(t, "mcp", runAPIMCP(strings.NewReader(in), &out), 0)
	lines := strings.Split(strings.TrimSpace(out.String()), "\n")
	if len(lines) != 5 {
		t.Fatalf("5 answers, got %d: %s", len(lines), out.String())
	}
	eq(t, "the name of the agent", mcpAgent(""), "Claude Code")
	has(t, "initialize", lines[0], `"protocolVersion":"2025-06-18"`)
	has(t, "parse error", lines[1], "-32700")
	has(t, "a big id stays exact", lines[2], `"id":9007199254740993`)
	eq(t, "tools", strings.Count(lines[2], `"inputSchema"`), 15)
	has(t, "unknown method", lines[3], "Unknown method: x")
	has(t, "no mttyd is an error of the tool", lines[4], `"isError":true`)

	call := func(name, args string) string {
		res := phoneMCP([]byte(`{"id":1,"method":"tools/call","params":{"name":"`+name+`","arguments":`+args+`}}`), "Codex", func(cmd, text, from string) (cliReply, int) {
			return cliReply{Msg: Msg{"ok": true, "text": cmd + "|" + text + "|" + from}}, 0
		})
		if e, ok := res["error"].(Msg); ok {
			return asStr(e["message"])
		}
		return res["result"].(Msg)["content"].([]Msg)[0].Str("text")
	}
	eq(t, "notify", call("notify", `{"title":"a\nb","text":"t"}`), "notify|a b\nt|Codex")
	eq(t, "clipboard", call("clipboard_get", `{}`), "clipboard-get||Codex")
	eq(t, "share", call("share", `{"path":"/a"}`), "share|/a|Codex")
	eq(t, "share text", call("share", `{"text":"t"}`), "share-text|t|Codex")
	eq(t, "ask_user", call("ask_user", `{"question":"ok?","options":["a","b","c","d"]}`), `dialog|{"kind":"confirm","options":["a","b","c"],"question":"ok?"}|Codex`)
	eq(t, "delegate", call("delegate", `{"harness":"claude","prompt":"p","role":"R"}`), `delegate|{"harness":"claude","prompt":"p","role":"R"}|Codex`)
	eq(t, "status", call("delegate_status", `{}`), "delegate_status|{}|Codex")
	eq(t, "wait", call("delegate_wait", `{"id":"del-1","timeout":30}`), `delegate_wait|{"id":"del-1","timeout":30}|Codex`)
	eq(t, "unknown", call("nope", `{}`), "Unknown tool: nope")
}

// ---- screen and help

func TestCLIScreen(t *testing.T) {
	home := cliHome(t)
	code, _, errOut := cli(t, "screen")
	eq(t, "no session", code, 1)
	has(t, "no session", errOut, "name a session")
	code, _, _ = cli(t, "screen", "-h")
	eq(t, "help", code, 0)
	got := fakeMttyd(t, home, func(m Msg) []string {
		switch m.Str("t") {
		case "list":
			return []string{`{"t":"sessions","list":[{"name":"a","window":"w"}]}`}
		case "screen":
			switch m.Str("session") {
			case "gone":
				return []string{`{"t":"error","error":"no such session: gone"}`}
			case "text":
				return []string{`{"t":"screen","text":"x\ny\n"}`}
			}
			return []string{`{"t":"screen","lines":[{"text":"one"},{"text":"two"}]}`}
		}
		return []string{`{"t":"shell-commands","list":[{"cmd":"false","exit":300,"seconds":2,"output":"no"},{"cmd":"me","running":true}]}`}
	})
	_, out, _ := cli(t, "screen", "list")
	eq(t, "list", out, "a\tw\tundefined\n")
	_, out, _ = cli(t, "screen", "list", "--json")
	eq(t, "list --json", out, "[\n  {\n    \"name\": \"a\",\n    \"window\": \"w\"\n  }\n]\n")
	_, out, _ = cli(t, "screen", "s1", "--history", "40")
	eq(t, "show", out, "one\ntwo\n")
	eq(t, "history", got()[2].Int("history"), 40)
	_, out, _ = cli(t, "screen", "text")
	eq(t, "the text of the Go mttyd", out, "x\ny\n")
	code, _, errOut = cli(t, "screen", "show", "gone")
	eq(t, "error", code, 1)
	eq(t, "error", errOut, "mtty-screen: no such session: gone\n")
	_, out, _ = cli(t, "screen", "commands", "s1", "-n", "abc")
	eq(t, "commands", out, "exit 300\t2s\tfalse\nrunning\ts\tme\n")
	eq(t, "a count that is no number", got()[5]["count"], nil)
	code, out, errOut = cli(t, "screen", "last", "s1")
	eq(t, "last", code, 125)
	eq(t, "last", out+errOut, "no\n[exit 300] false\n")
}

func TestCLIHelp(t *testing.T) {
	home := cliHome(t)
	t.Setenv("MTTYD_DIR", home)
	code, _, _ := cli(t, "help")
	eq(t, "no folder", code, 1)
	writeFile(t, filepath.Join(home, "help/phone.md"), "# phone: the phone\nBody", 0o600)
	writeFile(t, filepath.Join(home, "help/app.md"), "# app: the app\n", 0o600)
	_, out, _ := cli(t, "help")
	eq(t, "topics", out, "mtty-help <topic> prints a guide. Topics:\n  app: the app\n  phone: the phone\n")
	_, out, _ = cli(t, "help", "PHONE")
	eq(t, "topic", out, "# phone: the phone\nBody")
	code, _, errOut := cli(t, "help", "../x")
	eq(t, "bad topic", code, 1)
	eq(t, "bad topic", errOut, "mtty-help: no topic \"../x\". Topics: app, phone\n")
}

// ---- svc and systemctl

func TestCLISvc(t *testing.T) {
	home := cliHome(t)
	code, _, _ := cli(t, "svc", "--json")
	eq(t, "usage", code, 2)
	got := fakeMttyd(t, home, func(m Msg) []string {
		switch m.Str("cmd") + " " + m.Str("id") {
		case "list ":
			return []string{`{"t":"svc-res","ok":true,"services":[{"id":"web","state":"running","label":"Café","port":80},{"id":"db-long","state":"off","label":"D"}]}`}
		case "status web":
			return []string{`{"t":"svc-res","ok":true,"service":{"id":"web","state":"running","label":"Web","port":80,"error":"e"}}`}
		case "logs web":
			return []string{`{"t":"svc-res","ok":true,"lines":["a","b"]}`}
		case "start bad", "stop bad":
			return []string{`{"t":"svc-res","ok":true,"state":"failed"}`}
		}
		return []string{`{"t":"svc-res","ok":false,"error":"No service"}`}
	})
	_, out, _ := cli(t, "svc", "list")
	eq(t, "list", out, "web      running  Café  80\ndb-long  off      D\n")
	eq(t, "default lines", got()[0].Int("lines"), 200)
	_, out, _ = cli(t, "svc", "status", "web")
	eq(t, "status", out, "web: running on 127.0.0.1:80 (e) — Web\n")
	_, out, _ = cli(t, "svc", "logs", "web", "7", "--json")
	has(t, "json", out, "\"lines\": [\n    \"a\",")
	eq(t, "lines", got()[2].Int("lines"), 7)
	code, out, _ = cli(t, "svc", "start", "bad")
	eq(t, "a failed start", code, 1)
	eq(t, "a failed start", out, "bad: failed\n")
	code, _, _ = cli(t, "svc", "stop", "bad")
	eq(t, "a stop", code, 0)
	code, _, errOut := cli(t, "svc", "status", "x")
	eq(t, "refused", code, 1)
	eq(t, "refused", errOut, "mtty-svc: No service\n")
}

func TestCLISvcTOML(t *testing.T) {
	list := parseServicesTOML("# c\n[service.web]\nlabel = \"W # \\\"x\\\"\" # note\ncommand = 'run it'\nport = 80\nautostart = true\nenv = { A = \"1,2\", B = 'x' }\n[other]\nlabel = \"no\"\n[service.web-2.env]\nK = \"v\"\n")
	if len(list) != 2 {
		t.Fatalf("2 services, got %d", len(list))
	}
	w := list[0]
	eq(t, "label", w.Label, `W # "x"`)
	eq(t, "command", w.Command, "run it")
	eq(t, "env", w.Env["A"]+w.Env["B"], "1,2x")
	eq(t, "port and autostart", w.Port == 80 && w.Autostart, true)
	eq(t, "env section", list[1].Env["K"], "v")

	e := &ServiceEntry{ID: "redis", Label: `Redis "x"`, Command: "sh -c 'exec r'", CWD: "/", Restart: "on-failure"}
	on := true
	a := withServiceEntry("[service.redis-2]\ncommand = \"w\"\n", e, nil)
	has(t, "added", a, "\n\n[service.redis]\nlabel = \"Redis \\\"x\\\"\"\n")
	eq(t, "once", withServiceEntry(a, e, nil), a)
	b := withServiceEntry(a, e, &on)
	eq(t, "autostart", parseServicesTOML(b)[1].Autostart, true)
	eq(t, "the same command", otherCommand(b, e), false)
	e.Command = "changed"
	eq(t, "another command", otherCommand(b, e), true)
}

func TestCLIServicesFileIsSafe(t *testing.T) {
	home := cliHome(t)
	e := &ServiceEntry{ID: "r", Command: "a", CWD: "/", Restart: "false"}
	real, link := filepath.Join(home, "dot/services.toml"), servicesFile()
	writeFile(t, real, "# \xff\n", 0o640)
	_ = os.MkdirAll(filepath.Dir(link), 0o755)
	if err := os.Symlink(real, link); err != nil {
		t.Fatal(err)
	}
	if _, err := addServiceEntry(e, nil); err == nil {
		t.Error("a file that is no text must be an error")
	}
	b, _ := os.ReadFile(real)
	eq(t, "it stays", string(b), "# \xff\n")
	writeFile(t, real, "# mine\n", 0o640)
	if _, err := addServiceEntry(e, nil); err != nil {
		t.Fatal(err)
	}
	b, _ = os.ReadFile(real)
	has(t, "written through the link", string(b), "# mine\n\n[service.r]")
	fi, _ := os.Stat(real)
	eq(t, "mode", fi.Mode().Perm(), 0o640)
}

// The process handling of svc.go: a service runs in its own session, and a stop ends all of it.
func TestCLISvcLifecycle(t *testing.T) {
	home := cliHome(t)
	pidFile := filepath.Join(home, "child")
	e := &ServiceEntry{ID: "web", Command: "echo $V; sleep 60 & echo $! > " + pidFile + "; wait", CWD: home, Env: map[string]string{"V": "hello"}}
	if err := startService(e); err != nil {
		t.Fatal(err)
	}
	child := 0
	waitUntil(4000, func() bool {
		b, _ := os.ReadFile(pidFile)
		child, _ = strconv.Atoi(strings.TrimSpace(string(b)))
		return child > 0
	})
	eq(t, "state", serviceState("web"), "running")
	lines, _ := readServiceLogs("web", 5)
	eq(t, "log", strings.Join(lines, "|"), "hello")
	if err := stopService("web"); err != nil {
		t.Fatal(err)
	}
	eq(t, "stopped", serviceState("web"), "stopped")
	eq(t, "the child is gone", waitUntil(4000, func() bool { return child > 0 && !processLives(child) }), true)
}

func TestCLISystemctl(t *testing.T) {
	home := cliHome(t)
	state := "stopped"
	var mu sync.Mutex
	got := fakeMttyd(t, home, func(m Msg) []string {
		mu.Lock()
		defer mu.Unlock()
		switch m.Str("cmd") {
		case "start", "restart":
			state = "running"
		case "stop":
			state = "stopped"
		case "logs":
			return []string{`{"t":"svc-res","ok":true,"lines":["log line"]}`}
		case "status":
			return []string{`{"t":"svc-res","ok":true,"service":{"id":"x","state":"` + state + `"}}`}
		}
		return []string{`{"t":"svc-res","ok":true,"state":"` + state + `"}`}
	})
	writeFile(t, filepath.Join(home, ".config/systemd/user/demo.service"), "[Unit]\nDescription=Demo\n[Service]\nExecStart=/bin/demo --x\n", 0o600)

	code, _, errOut := cli(t, "systemctl", "start", "nope")
	eq(t, "no unit", code, 5)
	eq(t, "no unit", errOut, "Unit nope.service not found.\n")
	code, _, _ = cli(t, "systemctl", "is-active", "demo")
	eq(t, "not added", code, 3)
	code, out, _ := cli(t, "systemctl", "enable", "--now", "demo")
	eq(t, "enable", code, 0)
	eq(t, "enable", out, "demo: autostart on in mtty Services\ndemo: running\n")
	toml, _ := os.ReadFile(servicesFile())
	has(t, "entry", string(toml), "[service.demo]\nlabel = \"Demo\"\ncommand = \"sh -c 'exec /bin/demo --x'\"\ncwd = \"/\"\nautostart = true\nrestart = false\n")
	code, out, _ = cli(t, "systemctl", "is-enabled", "demo")
	eq(t, "is-enabled", strconv.Itoa(code)+out, "0enabled\n")
	code, out, _ = cli(t, "systemctl", "-n", "20", "status", "demo.service", "--no-pager")
	eq(t, "status", code, 0)
	eq(t, "status", out, "● demo.service - mtty service demo\n     Active: active (running)\nlog line\n")
	code, _, _ = cli(t, "systemctl", "disable", "--now", "demo")
	eq(t, "disable", code, 0)
	n := len(got())
	code, _, _ = cli(t, "systemctl", "try-restart", "demo")
	eq(t, "try-restart", code, 0)
	eq(t, "try-restart starts nothing", len(got())-n, 1)
	code, _, _ = cli(t, "systemctl", "is-enabled", "-q", "demo")
	eq(t, "disabled", code, 1)
	code, _, _ = cli(t, "systemctl", "frob")
	eq(t, "unknown verb", code, 1)
	_, out, _ = cli(t, "journalctl", "-xeu", "demo", "-n7")
	eq(t, "journal", out, "log line\n")
	last := got()[len(got())-1]
	eq(t, "journal", last.Str("id")+asStr(last["lines"]), "demo7")
	code, _, _ = cli(t, "journalctl")
	eq(t, "journal of nothing", code, 1)
}

// ---- run

func TestCLIRun(t *testing.T) {
	home := cliHome(t)
	for _, a := range []string{"", "copy", "copy debian", "debian"} {
		code, _, _ := cli(t, append([]string{"run"}, strings.Fields(a)...)...)
		eq(t, a, code, 2)
	}
	eq(t, "one word is a shell line", runCommandLine([]string{"apt update && ls"}), "apt update && ls")
	out, _ := exec.Command("sh", "-c", runCommandLine([]string{"printf", "%s|", "a b", "it's", "$HOME", ""})).Output()
	eq(t, "arguments keep their quotes", string(out), "a b|it's|$HOME||")
	eq(t, "copy", runRequest([]string{"copy", "debian", "projects"}).Str("what"), "projects")

	fakeMttyd(t, home, func(m Msg) []string {
		switch m.Str("distro") {
		case "slow":
			_ = syscall.Kill(os.Getpid(), syscall.SIGINT)
			return nil
		case "bad":
			return []string{`{"t":"run-res","done":true,"error":"No such system"}`}
		}
		return []string{`{"t":"run-res","line":"one"}`, `{"t":"other"}`, `{"t":"run-res","line":""}`, `{"t":"run-res","done":true,"code":7}`}
	})
	code, text, _ := cli(t, "run", "debian", "make")
	eq(t, "exit code", code, 7)
	eq(t, "output", text, "one\n\n")
	code, _, errOut := cli(t, "run", "bad", "x")
	eq(t, "no code", code, 1)
	eq(t, "no code", errOut, "mtty-run: No such system\n")
	code, _, _ = cli(t, "run", "slow", "x")
	eq(t, "Ctrl+C", code, 130)
}

// ---- browser

func TestCLIBrowser(t *testing.T) {
	home := cliHome(t)
	for _, c := range []struct {
		args string
		code int
		err  string
	}{
		{"", 2, "usage: mtty-browser install"},
		{"shot http://x", 2, "usage: mtty-browser shot"},
		{"text http://x", 1, "not installed"},
		{"mcp", 1, "not installed"},
	} {
		code, _, errOut := cli(t, append([]string{"browser"}, strings.Fields(c.args)...)...)
		eq(t, c.args, code, c.code)
		has(t, c.args, errOut, c.err)
	}
	dir, bin := filepath.Join(home, ".local/share/mtty/browser"), filepath.Join(home, "bin")
	// Fakes: npm and node leave what the real ones install.
	t.Setenv("PATH", bin+":/usr/bin:/bin")
	writeFile(t, filepath.Join(bin, "apt-get"), "#!/bin/sh\nexit 1\n", 0o755)
	writeFile(t, filepath.Join(bin, "npm"), "#!/bin/sh\necho npm $*\nmkdir -p node_modules/@playwright/mcp\necho > node_modules/@playwright/mcp/cli.js\n", 0o755)
	writeFile(t, filepath.Join(bin, "node"), `#!/bin/sh
case "$2" in install) mkdir -p "$PLAYWRIGHT_BROWSERS_PATH/chromium_headless_shell-1"; echo > "$PLAYWRIGHT_BROWSERS_PATH/chromium_headless_shell-1/INSTALLATION_COMPLETE"; exit;; esac
[ "$1" = -e ] || { echo "$2 $3 $PLAYWRIGHT_HOST_PLATFORM_OVERRIDE"; exit; }
shift 2; echo "$*"; exit 4
`, 0o755)
	_, out, _ := cli(t, "browser", "status")
	eq(t, "status", out, "not installed\n")
	code, out, errOut := cli(t, "browser", "install")
	eq(t, "install", code, 0)
	has(t, "install goes on without apt", errOut, "apt-get failed")
	eq(t, "install", out, "npm init -y --silent\nnpm install --silent @playwright/mcp@0.0.40\nThe browser is installed.\n")
	_, out, _ = cli(t, "browser", "status")
	eq(t, "status", out, "installed\n")
	code, _, _ = cli(t, "browser", "text", "ftp://x")
	eq(t, "bad url", code, 1)
	code, out, _ = cli(t, "browser", "shot", "https://x", "a.png")
	eq(t, "the exit code of the page script", code, 4)
	eq(t, "shot", out, dir+" shot https://x a.png\n")

	// mcp takes the process over: run it in a child.
	c := exec.Command(os.Args[0], "browser", "mcp")
	c.Env = append(os.Environ(), "MTTY_CLI_TEST=1")
	b, err := c.CombinedOutput()
	if err != nil {
		t.Fatalf("mcp: %v: %s", err, b)
	}
	has(t, "mcp", string(b), "--config "+dir+"/mcp-config.json ubuntu24.04-")
}

// ---- delegate

func TestCLIDelegateArgs(t *testing.T) {
	o := parseDlgArgs([]string{"Claude", "--role", "Fix", "--model=m1", "--effort", "low", "--cwd", "/a/../b", "do", "it"})
	eq(t, "all", o, dlgArgs{harness: "claude", role: "Fix", model: "m1", effort: "low", cwd: "/b", prompt: "do it"})
	o = parseDlgArgs([]string{"codex", "--bg", "x", "--role"})
	eq(t, "bg", o.bg, true)
	eq(t, "a flag with no value stays in the prompt", o.prompt, "x --role")
	eq(t, "help", parseDlgArgs([]string{"claude", "-h"}).help, true)

	cliHome(t)
	for args, want := range map[string]int{"-h": 0, "": 2, "claude": 2, "nobody hi": 2, "status": 2, "wait": 2, "wait x --timeout abc": 2, "wait --timeout=-1 x": 2, "stop del-x": 1, "list": 0, "claude --model a;b hi": 1} {
		code, _, _ := cli(t, append([]string{"delegate"}, strings.Fields(args)...)...)
		eq(t, args, code, want)
	}
	t.Setenv("MTTY_HELPER_DEPTH", "2")
	code, _, errOut := cli(t, "delegate", "claude", "hi")
	eq(t, "too deep", code, 1)
	has(t, "too deep", errOut, "a helper of a helper")
	eq(t, "7 run", dlgTooMany(1, 7), "")
	has(t, "8 run", dlgTooMany(0, 8), "8 helpers")
}

func TestCLIDelegateStore(t *testing.T) {
	cliHome(t)
	root := delegatesDir()
	self := os.Getpid()
	_, start := procStat(self)
	dlgSave(root, "s1", Msg{"id": "del-1", "session": "s1", "harness": "codex", "role": "Test", "cwd": "/tmp", "done": true,
		"startedAt": 1700000000000, "endedAt": 1700000135000, "result": "all good", "keep": "me"})
	dlgSave(root, "s2", Msg{"id": "del-2", "harness": "pi", "done": false, "pid": 999999999, "startedAt": 1700000000001})
	dlgSave(root, "s2", Msg{"id": "del-3", "harness": "pi", "done": false, "pid": 999999999, "runner": self, "runnerStart": start, "startedAt": 5})
	t.Setenv("MTTY_SESSION", "s1")

	_, out, _ := cli(t, "delegate", "list")
	eq(t, "list", out, "del-1\tcodex\tTest\t/tmp\tok\t2023-11-14T22:13:20.000Z\t2023-11-14T22:15:35.000Z\n")
	_, out, _ = cli(t, "delegate", "list", "--all")
	eq(t, "all, newest first", strings.Index(out, "del-2") < strings.Index(out, "del-1") && strings.Contains(out, "del-3"), true)
	_, out, _ = cli(t, "delegate", "status", "del-1")
	eq(t, "status", out, "del-1 codex 'Test' [ok] (2m 15s)\n")
	_, out, _ = cli(t, "delegate", "status", "del-2")
	has(t, "a dead run has failed", out, "[failed]")
	has(t, "a dead run has failed", out, ": The delegate ended without a result")
	_, out, _ = cli(t, "delegate", "status", "del-3")
	has(t, "its runner still writes the end", out, "[running]")
	code, out, _ := cli(t, "delegate", "wait", "del-1", "--timeout", "1")
	eq(t, "wait", strconv.Itoa(code)+out, "0all good\n")
	code, _, _ = cli(t, "delegate", "wait", "del-2")
	eq(t, "wait for a failed one", code, 1)
	code, _, errOut := cli(t, "delegate", "wait", "del-3", "--timeout=0")
	eq(t, "timeout", strconv.Itoa(code)+errOut, "1mtty-delegate: timed out waiting for del-3\n")
	code, out, _ = cli(t, "delegate", "stop", "del-1")
	eq(t, "stop", strconv.Itoa(code)+out, "0Stopped del-1\n")
	m := dlgRead(dlgMetaPath(root, "s1", "del-1"))
	eq(t, "a stop after the end keeps the result", dlgState(m)+m.Str("keep"), "okme")
	eq(t, "duration", dlgDuration(3780000), "1h 3m")
	eq(t, "head and hash", dlgHead("a  b\n c")+dlgHash("  hello \n"), "a b caaf4c61d")
}

func TestCLIDelegateCommand(t *testing.T) {
	home := cliHome(t)
	env := map[string]string{"PATH": "/usr/bin", "MTTY_AGY_RESUME": "old", "MTTY_DELEGATE_ID": "p", "CLAUDECODE": "1", "MTTY_HELPER_DEPTH": "1", "KEEP": "1"}
	c, err := dlgCommand(&dlgOpts{harness: "claude", prompt: "x", model: "claude-opus-5-6[1m]", effort: "default"}, "/w", env)
	if err != nil {
		t.Fatal(err)
	}
	eq(t, "args", strings.Join(c.args, " "), "-p --input-format stream-json --output-format stream-json --verbose --permission-mode bypassPermissions --model claude-opus-5-6[1m]")
	eq(t, "path", c.env["PATH"], home+"/.local/bin:"+home+"/.opencode/bin:/usr/bin")
	eq(t, "env", c.env["KEEP"]+c.env["MTTY_HELPER_DEPTH"]+c.env["MTTY_AGY_RESUME"]+c.env["MTTY_DELEGATE_ID"]+c.env["CLAUDECODE"], "11")
	c, err = dlgCommand(&dlgOpts{harness: "codex", prompt: "x", effort: "low"}, "/w", env)
	if err != nil {
		t.Fatal(err)
	}
	eq(t, "acp", c.args[0]+c.source+c.env["MTTY_ACP_AGENT"]+c.env["MTTY_AGY_MODE"]+c.env["MTTY_AGY_EFFORT"], "acp-bridge/wcodexbypasslow")
	for _, o := range []dlgOpts{{harness: "bad", prompt: "x"}, {harness: "claude"}, {harness: "claude", prompt: "x", model: "a b"}, {harness: "claude", prompt: "x", effort: "Hi"}, {harness: "pi", prompt: "x"}} {
		if _, err := dlgCommand(&o, "/w", env); err == nil {
			t.Errorf("no error for %+v", o)
		}
	}
	l := dlgParse(piSessionLine(`{"type":"message","timestamp":"T","message":{"role":"assistant","model":"m1","content":[{"type":"text","text":"ok"},{"type":"toolCall","id":"c1","name":"read","arguments":{"path":"/a"}}],"usage":{"input":10}}}`, "/cwd"))
	b, _ := json.Marshal(dlgMessage(l))
	eq(t, "pi line", string(b), `{"content":[{"text":"ok","type":"text"},{"id":"c1","input":{"file_path":"/a"},"name":"Read","type":"tool_use"}],"model":"m1","role":"assistant","usage":{"cache_creation_input_tokens":0,"cache_read_input_tokens":0,"input_tokens":10,"output_tokens":0}}`)
	eq(t, "label", dlgWaitingLabel(dlgParse(`{"request":{"tool_name":"Bash","input":{"command":"ls\nx"}}}`)), "Bash: ls")
}

// fakeClaude installs a `claude` where a delegate looks first.
func fakeClaude(t *testing.T, home, body string) {
	writeFile(t, filepath.Join(home, ".local/bin/claude"), "#!/bin/sh\n"+body+"\n", 0o755)
}

const sayDone = `echo '{"type":"system","subtype":"init","model":"m-init"}'
echo '{"type":"assistant","message":{"role":"assistant","model":"m-a","content":[{"type":"text","text":"All done."}]}}'
echo '{"type":"result","result":"All done."}'
`

func TestCLIDelegateRun(t *testing.T) {
	home := cliHome(t)
	fakeClaude(t, home, "read -r x; echo \"$x\" > $HOME/got\n"+sayDone+"cat > /dev/null; exit 0")
	code, out, errOut := cli(t, "delegate", "claude", "--cwd", home, "--role", "R", "do", "it")
	eq(t, "code "+errOut, code, 0)
	if !strings.HasPrefix(out, "[mtty-delegate:del-") || !strings.HasSuffix(out, ":claude]\nAll done.\n") {
		t.Errorf("output %q", out)
	}
	in, _ := os.ReadFile(filepath.Join(home, "got"))
	has(t, "prompt", string(in), `"text":"do it"`)
	m := dlgList(delegatesDir(), "standalone")[0]
	eq(t, "meta", dlgState(m)+m.Str("model")+m.Str("result")+m.Str("role"), "okm-aAll done.R")
	b, _ := os.ReadFile(m.Str("resultFile"))
	eq(t, "result file", string(b), "All done.")
	log, _ := os.ReadFile(filepath.Join(delegatesDir(), "standalone", m.Str("id")+".jsonl"))
	eq(t, "log: the task and the answer", strings.Count(string(log), "\n"), 2)
	// The daemon reads the same file with its own type.
	if rec, err := readDelegateMeta(dlgMetaPath(delegatesDir(), "standalone", m.Str("id"))); err != nil || !rec.Done || rec.Harness != "claude" {
		t.Errorf("the daemon reads %+v, %v", rec, err)
	}

	fakeClaude(t, home, "read -r x; echo first >&2; echo 'boom happened' >&2; exit 3")
	code, out, _ = cli(t, "delegate", "claude", "x")
	eq(t, "the exit code of claude", code, 3)
	has(t, "the last line of stderr", out, ":claude]\nError: boom happened\n")

	eq(t, "each run is one level deeper for its agent", os.Getenv("MTTY_HELPER_DEPTH"), "2")
	_ = os.Unsetenv("MTTY_HELPER_DEPTH")
	code, out, _ = cli(t, "delegate", "claude", "--cwd", home+"/none", "x")
	eq(t, "no folder", code, 1)
	has(t, "no folder", out, "\nError: ")
}

func TestCLIDelegateMessageWhileItWorks(t *testing.T) {
	home := cliHome(t)
	fakeClaude(t, home, `read -r x
sleep 1
echo '{"type":"result","result":"first"}'
read -r y || exit 0
echo "$y" > $HOME/got
echo '{"type":"result","result":"second"}'
cat > /dev/null`)
	root := delegatesDir()
	r, err := startDelegate(dlgOpts{session: "s1", id: "del-say", harness: "claude", prompt: "do it", cwd: home, root: root, grace: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	h := &Hub{home: home}
	if err := h.sendToDelegate("s1", "del-say", "also this"); err != nil {
		t.Fatal(err)
	}
	eq(t, "the first answer stays", (<-r.done).reply, "first\n\nsecond")
	got, _ := os.ReadFile(filepath.Join(home, "got"))
	has(t, "message", string(got), "also this")
}

func TestCLIDelegateSend(t *testing.T) {
	home := cliHome(t)
	for args, want := range map[string]int{"send": 2, "send del-1": 2, "send -h": 0} {
		code, _, errOut := cli(t, append([]string{"delegate"}, strings.Fields(args)...)...)
		eq(t, args, code, want)
		has(t, args, errOut, "mtty-delegate send <id> <message>")
	}
	code, _, _ := cli(t, "delegate", "send", "del-1", "hi")
	eq(t, "mttyd does not run", code, 3)

	t.Setenv("MTTY_SESSION", "s1")
	got := fakeMttyd(t, home, func(m Msg) []string {
		// The error of another chat comes first: it is not the answer.
		other := `{"t":"error","session":"s2","error":"other"}`
		if m.Str("id") == "del-old" {
			return []string{other, `{"t":"error","id":"del-old","error":"This helper has ended"}`}
		}
		return []string{other, `{"t":"delegate-sent","session":"s1","id":"del-1"}`}
	})
	code, out, _ := cli(t, "delegate", "send", "del-1", "also", "--help", "the tests")
	eq(t, "send", code, 0)
	eq(t, "send", out, "Sent to del-1\n")
	m := got()[0]
	eq(t, "message", m.Str("t")+"|"+m.Str("session")+"|"+m.Str("id")+"|"+m.Str("text"), "delegate-send|s1|del-1|also --help the tests")
	code, _, errOut := cli(t, "delegate", "send", "del-old", "hi")
	eq(t, "ended", code, 1)
	has(t, "ended", errOut, "This helper has ended")
}

func TestCLIDelegateStopEndsTheGroup(t *testing.T) {
	home := cliHome(t)
	fakeClaude(t, home, `trap "" TERM; sleep 60 & echo $! > $HOME/child.tmp; mv $HOME/child.tmp $HOME/child; wait; wait`)
	c := exec.Command(os.Args[0], "delegate", "claude", "--cwd", home, "long")
	c.Env = append(os.Environ(), "MTTY_CLI_TEST=1", "MTTY_DELEGATE_ID=del-stop")
	var out bytes.Buffer
	c.Stdout = &out
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	child := func() int {
		b, _ := os.ReadFile(filepath.Join(home, "child"))
		_ = os.Remove(filepath.Join(home, "child"))
		n, _ := strconv.Atoi(strings.TrimSpace(string(b)))
		return n
	}
	pid := 0
	if !waitUntil(8000, func() bool { pid = child(); return pid > 0 }) {
		t.Fatal("the agent did not start")
	}
	code, _, _ := cli(t, "delegate", "stop", "del-stop")
	eq(t, "stop", code, 0)
	_ = c.Wait()
	eq(t, "the run failed", c.ProcessState.ExitCode(), 1)
	has(t, "its reason", out.String(), "Error: Stopped by user")
	eq(t, "the grandchild is gone", waitUntil(4000, func() bool { return !processLives(pid) }), true)

	// A signal to the command ends the agent too.
	c = exec.Command(os.Args[0], "delegate", "claude", "--cwd", home, "long")
	c.Env = append(os.Environ(), "MTTY_CLI_TEST=1")
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	if !waitUntil(8000, func() bool { pid = child(); return pid > 0 }) {
		t.Fatal("the agent did not start")
	}
	_ = c.Process.Signal(syscall.SIGTERM)
	_ = c.Wait()
	eq(t, "killed", c.ProcessState.ExitCode(), 1)
	eq(t, "the grandchild is gone", waitUntil(4000, func() bool { return !processLives(pid) }), true)
}

func TestCLIDelegateBackground(t *testing.T) {
	home := cliHome(t)
	fakeClaude(t, home, "read -r x\nsleep 0.5\n"+sayDone+"cat > /dev/null; exit 0")
	t.Setenv("MTTY_CLI_TEST", "1")
	t.Setenv("MTTY_SESSION", "s1")
	finished := make(chan string, 9)
	fakeMttyd(t, home, func(m Msg) []string {
		id := m.Str("id")
		if m.Str("t") == "delegate-notify" && m.Str("event") == "finished" {
			meta := dlgRead(dlgMetaPath(delegatesDir(), "s1", id))
			meta["noted"] = true
			dlgSave(delegatesDir(), "s1", meta)
			finished <- id
		}
		return nil
	})
	code, out, _ := cli(t, "delegate", "claude", "--bg", "--cwd", home, "go")
	eq(t, "bg", code, 0)
	id := strings.TrimSuffix(strings.TrimPrefix(strings.Fields(out + " x")[0], "[mtty-delegate:"), ":claude]")
	has(t, "marker", out, ":claude] Started in background (pid ")
	code, out, _ = cli(t, "delegate", "wait", id, "--timeout", "20")
	eq(t, "wait", strconv.Itoa(code)+out, "0All done.\n")
	select {
	case got := <-finished:
		eq(t, "note", got, id)
	case <-time.After(10 * time.Second):
		t.Error("mttyd got no note")
	}
	runner := dlgRead(dlgMetaPath(delegatesDir(), "s1", id)).Int("runner")
	eq(t, "the runner ends after the note", waitUntil(8000, func() bool { return !processLives(runner) }), true)
}

// The whole path through a bridge: this binary, pi-bridge, and the fake pi of the Rust tests.
func TestCLIDelegatePi(t *testing.T) {
	fake, _ := filepath.Abs("../mttyd/fixtures/fake-pi.mjs")
	if _, err := exec.LookPath("node"); err != nil || !pathExists(fake) {
		t.Skip("no node or no fake pi")
	}
	home := cliHome(t)
	t.Setenv("MTTY_CLI_TEST", "1")
	run := func(id, harness, prompt string) dlgOutcome {
		r, err := startDelegate(dlgOpts{session: "s1", id: id, harness: harness, prompt: prompt, cwd: home, root: delegatesDir(), program: fake, grace: time.Second})
		if err != nil {
			t.Fatal(err)
		}
		return <-r.done
	}
	out := run("del-pi", "pi", "hello")
	eq(t, "error", out.err, "")
	has(t, "reply", out.reply, "echo hello")
	eq(t, "model", dlgRead(dlgMetaPath(delegatesDir(), "s1", "del-pi")).Str("model"), "prov/m1")
	out = run("del-pf", "pimono", "fail now")
	has(t, "a failed turn", out.err, "429")
	eq(t, "a failed turn", out.code, 1)
}
