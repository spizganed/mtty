package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/gorilla/websocket"

	"github.com/spizganed/agentADB/pp"
)

// buildVersion is the text of the file VERSION at the root of the repo. go:embed cannot read above the module, so the build
// sets it: go build -ldflags "-X main.buildVersion=$(cat ../VERSION)".
var buildVersion string

var mttydVersion = "mttyd " + versionText(buildVersion, exeDir())

func exeDir() string {
	exe, err := os.Executable()
	if err != nil {
		return ""
	}
	return filepath.Dir(exe)
}

// versionText is the version of the build. A build without one reads VERSION beside the program, or one folder above it (a
// build inside the repo).
func versionText(built, dir string) string {
	if v := strings.TrimSpace(built); v != "" {
		return v
	}
	if dir != "" {
		for _, p := range []string{filepath.Join(dir, "VERSION"), filepath.Join(dir, "..", "VERSION")} {
			if b, err := os.ReadFile(p); err == nil && len(bytes.TrimSpace(b)) > 0 {
				return string(bytes.TrimSpace(b))
			}
		}
	}
	return "unknown"
}

// runCLI runs the command that args name: by the link name (mtty-svc ..., systemctl ...) or as the first argument
// (mttyd svc ...). It returns false only for a start with no argument at all: that is the daemon.
func runCLI(args []string) (bool, int) {
	if len(args) == 0 {
		return false, 0
	}
	base := filepath.Base(args[0])
	if name, ok := strings.CutPrefix(base, "mtty-"); ok {
		return true, runCommand(name, args[1:])
	}
	if base == "pp" { // agentADB: a process of its own, with nothing of the daemon
		if commandOff("pp", args[1:]) {
			return true, toolOffCode
		}
		pp.Version, pp.Strict = mttydVersion, true
		return true, pp.Main(args[1:])
	}
	if base == "adb" { // the guard of agentADB before the real adb
		pp.Strict = true
		return true, pp.Adb(args[1:])
	}
	if base == "adb-ready" {
		return true, pp.Ready()
	}
	if base == "git-credential-mtty" {
		return true, runGitCredential(args[1:])
	}
	if base == "systemctl" || base == "journalctl" {
		return true, runCommand(base, args[1:])
	}
	if len(args) < 2 {
		return false, 0
	}
	if args[1] == "--version" {
		fmt.Println(mttydVersion)
		return true, 0
	}
	// A mistyped option must not start a daemon on the real files.
	if strings.HasPrefix(args[1], "-") {
		fmt.Fprintf(os.Stderr, "mttyd: unknown option %s. With no option the daemon starts.\n", args[1])
		return true, 2
	}
	return true, runCommand(args[1], args[2:])
}

func runCommand(name string, args []string) int {
	if commandOff(name, args) {
		return toolOffCode
	}
	switch name {
	case "api":
		return runAPI(args)
	case "svc":
		return runSvcApp(args)
	case "screen":
		return runScreen(args)
	case "delegate":
		return runDelegate(args)
	case "help":
		return runHelp(args)
	case "key":
		return runKey(args)
	case "browser":
		return runBrowser(args)
	case "run":
		return runRun(args)
	case "helper-guard":
		return runHelperGuard()
	case "systemctl", "journalctl":
		return runSystemctlApp(name, args)
	case "acp-bridge":
		return runACPBridge(args)
	case "pi-bridge":
		return runPiBridge(args)
	}
	fmt.Fprintf(os.Stderr, "mttyd: unknown command %s. Commands: api, key, delegate, helper-guard, svc, screen, run, help, browser, systemctl, journalctl, acp-bridge, pi-bridge\n", name)
	return 2
}

func readMttydToken() (string, error) {
	b, err := os.ReadFile(filepath.Join(userHome(), ".config", "mtty", "token"))
	if err != nil {
		return "", err
	}
	tok := strings.TrimSpace(string(b))
	if tok == "" {
		return "", fmt.Errorf("empty token")
	}
	return tok, nil
}

// connectMttyd opens a link to the socket of mttyd, never to the port: another app can listen there and read the token.
func connectMttyd(token string) (*websocket.Conn, error) {
	dialer := websocket.Dialer{
		HandshakeTimeout: 10 * time.Second,
		NetDialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			var d net.Dialer
			return d.DialContext(ctx, "unix", filepath.Join(userHome(), ".config", "mtty", "mttyd.sock"))
		},
	}
	conn, resp, err := dialer.Dial("ws://mttyd/?token="+url.QueryEscape(token), nil)
	switch {
	case err == nil:
		return conn, nil
	case errors.Is(err, syscall.ECONNREFUSED), errors.Is(err, syscall.ENOENT):
		return nil, errors.New("it does not run")
	case resp != nil:
		return nil, fmt.Errorf("Unexpected server response: %d", resp.StatusCode)
	}
	return nil, err
}

func dialLocalMttyd(tool string) (*websocket.Conn, int) {
	tok, err := readMttydToken()
	if err != nil {
		fmt.Fprintf(os.Stderr, "%s: no token in ~/.config/mtty/token. Open mtty first.\n", tool)
		return nil, 3
	}
	conn, err := connectMttyd(tok)
	if err != nil {
		fmt.Fprintf(os.Stderr, "%s: cannot reach mttyd: %v\n", tool, err)
		return nil, 3
	}
	return conn, 0
}

// closeLink says goodbye and closes the link.
func closeLink(conn *websocket.Conn) {
	_ = conn.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.CloseNormalClosure, ""), time.Now().Add(time.Second))
	_ = conn.Close()
}

// cliReply is an answer of mttyd. raw keeps the fields as they came: the order and the numbers of the app stay in --json.
type cliReply struct {
	Msg
	raw map[string]json.RawMessage
	all []byte
}

// wsWaitFor waits for a message of type wantType, or for the error that mttyd answers to a request it refuses.
func wsWaitFor(conn *websocket.Conn, wantType string, timeout time.Duration) (cliReply, bool) {
	_ = conn.SetReadDeadline(time.Now().Add(timeout))
	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			return cliReply{}, false
		}
		var m Msg
		if json.Unmarshal(data, &m) != nil {
			continue
		}
		if t := m.Str("t"); t == wantType || t == "error" {
			r := cliReply{Msg: m, all: data}
			_ = json.Unmarshal(data, &r.raw)
			return r, true
		}
	}
}

var htmlEscapeRe = regexp.MustCompile(`\\\\|\\u003c|\\u003e|\\u0026`)

// unescapeHTML undoes the <, > and & escapes of encoding/json: a person or a script reads this text.
func unescapeHTML(b []byte) []byte {
	return htmlEscapeRe.ReplaceAllFunc(b, func(m []byte) []byte {
		switch string(m) {
		case `\u003c`:
			return []byte("<")
		case `\u003e`:
			return []byte(">")
		case `\u0026`:
			return []byte("&")
		}
		return m
	})
}

// printPretty prints v as JSON.stringify(v, null, 2). A missing value prints null.
func printPretty(v json.RawMessage) {
	if len(v) == 0 {
		v = json.RawMessage("null")
	}
	var b bytes.Buffer
	if json.Indent(&b, v, "", "  ") != nil {
		b.Write(v)
	}
	fmt.Println(string(unescapeHTML(b.Bytes())))
}

func truthyVal(v any) bool {
	if v == nil {
		return false
	}
	switch x := v.(type) {
	case bool:
		return x
	case string:
		return x != ""
	case float64:
		return x != 0
	case int:
		return x != 0
	}
	return true
}

// jsField is String(m[k]) of JavaScript: a missing field prints "undefined", as the commands always did.
func jsField(m map[string]any, k string) string {
	v, ok := m[k]
	if !ok {
		return "undefined"
	}
	return asStr(v)
}

// asStr is String(v) of JavaScript for a JSON value.
func asStr(v any) string {
	switch x := v.(type) {
	case nil:
		return "null"
	case string:
		return x
	case float64:
		if x == float64(int64(x)) {
			return strconv.FormatInt(int64(x), 10)
		}
		return strconv.FormatFloat(x, 'f', -1, 64)
	case int:
		return strconv.Itoa(x)
	case bool:
		return strconv.FormatBool(x)
	case []any:
		parts := make([]string, len(x))
		for i, e := range x {
			if e != nil {
				parts[i] = asStr(e)
			}
		}
		return strings.Join(parts, ",")
	default:
		return "[object Object]"
	}
}

// jsNumber is Number(s || def): text that is no number goes out as null.
func jsNumber(s string, def int) any {
	if s == "" {
		return def
	}
	f, err := strconv.ParseFloat(strings.TrimSpace(s), 64)
	if err != nil || math.IsNaN(f) || math.IsInf(f, 0) {
		return nil
	}
	return f
}

var apiCommandList = []string{
	"clipboard-get", "clipboard-set", "speak", "toast", "vibrate", "battery",
	"open", "notify", "share", "share-text", "network", "location", "dialog",
}

func runAPI(args []string) int {
	if len(args) > 0 && args[0] == "mcp" {
		return runAPIMCP(os.Stdin, os.Stdout)
	}
	if len(args) == 0 || !slices.Contains(apiCommandList, args[0]) {
		fmt.Fprintf(os.Stderr, "usage: mtty-api %s\n", strings.Join(apiCommandList, " | "))
		return 2
	}
	cmd := args[0]
	rest := args[1:]
	text := strings.Join(rest, " ")

	if (cmd == "clipboard-set" || cmd == "share-text") && len(rest) == 0 {
		b, _ := io.ReadAll(os.Stdin)
		text = strings.TrimSuffix(string(b), "\n")
	}
	if (cmd == "toast" || cmd == "open" || cmd == "notify" || cmd == "share" || cmd == "share-text") && text == "" {
		fmt.Fprintf(os.Stderr, "mtty-api: %s needs a text\n", cmd)
		return 2
	}
	if cmd == "notify" {
		text = rest[0] + "\n" + strings.Join(rest[1:], " ")
	}
	if cmd == "dialog" {
		a := append([]string(nil), rest...)
		kind := "confirm"
		options := []string{}
		if len(a) > 0 && a[0] == "--text" {
			kind = "text"
			a = a[1:]
		} else if len(a) > 0 && a[0] == "--choice" {
			kind = "choice"
			a = a[1:]
			list := ""
			if len(a) > 0 {
				list = a[0]
				a = a[1:]
			}
			for _, part := range strings.Split(list, ",") {
				if p := strings.TrimSpace(part); p != "" {
					options = append(options, p)
				}
			}
		}
		question := strings.Join(a, " ")
		if question == "" {
			fmt.Fprintln(os.Stderr, "mtty-api: dialog needs a question")
			return 2
		}
		if kind == "choice" && (len(options) == 0 || len(options) > 3) {
			fmt.Fprintln(os.Stderr, "mtty-api: --choice takes 1 to 3 options, split by commas")
			return 2
		}
		b, _ := json.Marshal(map[string]any{
			"kind":     kind,
			"question": question,
			"options":  options,
		})
		text = string(b)
	}
	if cmd == "share" {
		if abs, err := filepath.Abs(text); err == nil {
			text = abs
		}
	}

	r, code := callAPI(cmd, text, "")
	if !truthyVal(r.Msg["ok"]) {
		fmt.Fprintf(os.Stderr, "mtty-api: %s\n", jsField(r.Msg, "error"))
		return code
	}
	if t := r.Msg["text"]; t != nil {
		s := asStr(t)
		if !strings.HasSuffix(s, "\n") {
			s += "\n"
		}
		fmt.Print(s)
	} else if truthyVal(r.Msg["data"]) {
		printPretty(r.raw["data"])
	}
	return 0
}

// callAPI does one call through mttyd to the app: {ok, text?, data?, error?} and the exit code. from names the agent that
// asks; the app shows it when the call asks the user or reads the location.
func callAPI(cmd, text, from string) (cliReply, int) {
	fail := func(why string) (cliReply, int) {
		return cliReply{Msg: Msg{"ok": false, "error": why}}, 3
	}
	tok, err := readMttydToken()
	if err != nil {
		return fail("no token in ~/.config/mtty/token. Open mtty first.")
	}
	conn, err := connectMttyd(tok)
	if err != nil {
		return fail("cannot reach mttyd: " + err.Error())
	}
	defer closeLink(conn)
	// dialog waits up to 5 minutes for the user, location up to 8 s for a fix.
	timeout := 20 * time.Second
	if cmd == "dialog" {
		timeout = 320 * time.Second
	}
	_ = conn.WriteJSON(Msg{"t": "api", "cmd": cmd, "text": text, "from": from, "session": os.Getenv("MTTY_SESSION")})
	r, ok := wsWaitFor(conn, "api-res", timeout)
	if !ok {
		return fail("the app did not answer")
	}
	if !truthyVal(r.Msg["ok"]) {
		return r, 1
	}
	return r, 0
}

func runScreen(args []string) int {
	jsonOut := false
	for _, a := range args {
		if a == "-h" || a == "--help" {
			fmt.Fprintln(os.Stderr, "usage: mtty-screen list | [show] [session] [--history N] | last [session] | commands [session] [-n N]  (--json for data)")
			return 0
		}
		if a == "--json" {
			jsonOut = true
		}
	}
	optVal := func(flag string, def int) any {
		if i := slices.Index(args, flag); i >= 0 && i+1 < len(args) {
			return jsNumber(args[i+1], def)
		}
		return def
	}
	var words []string
	for i, a := range args {
		if strings.HasPrefix(a, "-") {
			continue
		}
		if i > 0 && (args[i-1] == "--history" || args[i-1] == "-n") {
			continue
		}
		words = append(words, a)
	}
	cmd := "show"
	session := ""
	if len(words) > 0 {
		switch words[0] {
		case "list", "show", "last", "commands":
			cmd = words[0]
			if len(words) > 1 {
				session = words[1]
			}
		default:
			session = words[0]
		}
	}
	if session == "" && cmd != "list" {
		session = os.Getenv("MTTY_SESSION")
		if session == "" {
			fmt.Fprintln(os.Stderr, "mtty-screen: name a session (mtty-screen list shows them)")
			return 1
		}
	}

	conn, code := dialLocalMttyd("mtty-screen")
	if conn == nil {
		return code
	}
	defer closeLink(conn)

	var req Msg
	var want string
	switch cmd {
	case "list":
		req = Msg{"t": "list"}
		want = "sessions"
	case "show":
		req = Msg{"t": "screen", "session": session, "history": optVal("--history", 0)}
		want = "screen"
	case "last":
		req = Msg{"t": "shell-commands", "session": session, "count": 2, "outputs": 2}
		want = "shell-commands"
	default:
		req = Msg{"t": "shell-commands", "session": session, "count": optVal("-n", 20), "outputs": 0}
		want = "shell-commands"
	}
	_ = conn.WriteJSON(req)
	m, ok := wsWaitFor(conn, want, 8*time.Second)
	if !ok {
		fmt.Fprintln(os.Stderr, "mtty-screen: mttyd did not answer")
		return 3
	}
	if truthyVal(m.Msg["error"]) {
		fmt.Fprintf(os.Stderr, "mtty-screen: %s\n", jsField(m.Msg, "error"))
		return 1
	}
	listAny, _ := m.Msg["list"].([]any)
	if jsonOut {
		if cmd == "show" {
			printPretty(m.all)
		} else {
			printPretty(m.raw["list"])
		}
		return 0
	}

	switch cmd {
	case "list":
		for _, item := range listAny {
			if s, ok := item.(map[string]any); ok {
				fmt.Printf("%s\t%s\t%s\n", jsField(s, "name"), jsField(s, "window"), jsField(s, "path"))
			}
		}
	case "show":
		lines, ok := m.Msg["lines"].([]any)
		for _, item := range lines {
			if l, ok := item.(map[string]any); ok {
				fmt.Println(jsField(l, "text"))
			}
		}
		// The Go mttyd sends the screen as one text.
		if text := m.Str("text"); !ok && text != "" {
			fmt.Println(strings.TrimSuffix(text, "\n"))
		}
	case "commands":
		for _, item := range listAny {
			c, ok := item.(map[string]any)
			if !ok {
				continue
			}
			state := "exit " + jsField(c, "exit")
			if truthyVal(c["running"]) {
				state = "running"
			}
			secs := ""
			if c["seconds"] != nil {
				secs = asStr(c["seconds"])
			}
			fmt.Printf("%s\t%ss\t%s\n", state, secs, jsField(c, "cmd"))
		}
	case "last":
		var chosen map[string]any
		for _, item := range listAny {
			if c, ok := item.(map[string]any); ok && !truthyVal(c["running"]) {
				chosen = c
			}
		}
		if chosen == nil && len(listAny) > 0 {
			if c, ok := listAny[len(listAny)-1].(map[string]any); ok {
				chosen = c
			}
		}
		if chosen == nil {
			fmt.Fprintln(os.Stderr, "mtty-screen: no command yet (only shell sessions of mtty log commands)")
			return 1
		}
		if truthyVal(chosen["output"]) {
			fmt.Println(asStr(chosen["output"]))
		}
		running := truthyVal(chosen["running"])
		status := "exit " + jsField(chosen, "exit")
		if running {
			status = "still running"
		}
		fmt.Fprintf(os.Stderr, "[%s] %s\n", status, jsField(chosen, "cmd"))
		if !running {
			if f, ok := chosen["exit"].(float64); ok && f == float64(int(f)) {
				return min(max(int(f), 0), 125)
			}
		}
	}
	return 0
}

// findHelpDir is the folder of the guides: help in the mttyd folder.
func findHelpDir() string {
	d := os.Getenv("MTTYD_DIR")
	if d == "" {
		d = "/opt/mtty/mttyd"
	}
	return filepath.Join(d, "help")
}

func runHelp(args []string) int {
	topic := ""
	if len(args) > 0 {
		topic = args[0]
	}
	text, err := helpText(topic)
	if err != nil {
		fmt.Fprintf(os.Stderr, "mtty-help: %v\n", err)
		return 1
	}
	fmt.Print(text)
	return 0
}

// helpText is a guide, or the list of them for no topic.
func helpText(topic string) (string, error) {
	dir := findHelpDir()
	entries, err := os.ReadDir(dir)
	if err != nil {
		return "", fmt.Errorf("cannot read %s: %v", dir, err)
	}
	var topics []string
	for _, e := range entries {
		if name, ok := strings.CutSuffix(e.Name(), ".md"); ok {
			topics = append(topics, name)
		}
	}
	sort.Strings(topics)
	if topic = strings.ToLower(topic); topic == "" {
		out := "mtty-help <topic> prints a guide. Topics:\n"
		for _, t := range topics {
			b, _ := os.ReadFile(filepath.Join(dir, t+".md"))
			first, _, _ := strings.Cut(string(b), "\n")
			out += "  " + strings.TrimLeft(strings.TrimPrefix(first, "#"), " \t") + "\n"
		}
		return out, nil
	}
	if slices.Contains(topics, topic) { // a name of the folder: no path
		b, err := os.ReadFile(filepath.Join(dir, topic+".md"))
		return string(b), err
	}
	return "", fmt.Errorf("no topic \"%s\". Topics: %s", topic, strings.Join(topics, ", "))
}

var (
	guardCallRe  = regexp.MustCompile(`(?m)(?:^|[;&|(` + "`" + `]|\bdo\b|\bthen\b)\s*(?:(?:[A-Za-z_0-9]+=\S*|nohup|setsid|env|time|exec|mtty-fast|timeout(?:\s+-\S+)*\s+\S+)\s+)*(?:[A-Za-z0-9_./~$-]*/)?(claude|agy|gemini|codex|opencode|pi|omp|hermes)[ \t]+([^;&|\n]*)`)
	guardPrintRe = regexp.MustCompile(`(?:^|\s)(?:-p|--print|--prompt)(?:[\s=]|$)`)
)

func headlessAgent(command string) string {
	if strings.Contains(command, "MTTY_HEADLESS=1") {
		return ""
	}
	for _, m := range guardCallRe.FindAllStringSubmatch(command, -1) {
		prog := m[1]
		rest := m[2]
		fields := strings.Fields(rest)
		first := ""
		if len(fields) > 0 {
			first = fields[0]
		}
		switch prog {
		case "claude":
			if guardPrintRe.MatchString(rest) {
				return "claude"
			}
		case "agy", "gemini":
			if guardPrintRe.MatchString(rest) {
				return "antigravity"
			}
		case "pi":
			if guardPrintRe.MatchString(rest) {
				return "pimono"
			}
		case "omp":
			if guardPrintRe.MatchString(rest) {
				return "pi"
			}
		case "codex":
			if first == "exec" || first == "e" {
				return "codex"
			}
		case "opencode":
			if first == "run" {
				return "opencode"
			}
		case "hermes":
			if first == "-z" || (first == "chat" && strings.Contains(rest, " -q")) {
				return "hermes"
			}
		}
	}
	return ""
}

func runHelperGuard() int {
	b, _ := io.ReadAll(os.Stdin)
	var v struct {
		ToolInput struct {
			Command string `json:"command"`
		} `json:"tool_input"`
	}
	if err := json.Unmarshal(b, &v); err != nil {
		return 0
	}
	agent := headlessAgent(v.ToolInput.Command)
	if agent == "" {
		return 0
	}
	if toolsOff(filepath.Join(userHome(), ".config", "mtty"))["agents"] {
		fmt.Fprintln(os.Stderr, "The user cannot see or stop an agent that runs this way, and turned handing work to other agents off in Settings, Agent tools. Do the work yourself, or ask the user.")
		return 2
	}
	fmt.Fprintf(os.Stderr, "The user cannot see or stop an agent that runs this way. Use: mtty-delegate %s --bg --role \"Short title\" \"<task>\". It shows live in the app, and its answer comes to this chat. Only if the user asked for a run with no screen, put MTTY_HEADLESS=1 before the command.\n", agent)
	return 2
}
