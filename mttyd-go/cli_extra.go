package main

import (
	"bufio"
	"bytes"
	"cmp"
	"context"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"regexp"
	"runtime"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf8"

	"github.com/gorilla/websocket"

	"github.com/spizganed/agentADB/pp"
)

// ---- mtty-run: a command in another installed Linux system. The app does the work. ----

var shPlainRe = regexp.MustCompile(`^[0-9A-Za-z_@%+=:,./-]+$`)

// runCommandLine: one word is a line for the shell of the other system ("apt update && ls"). More words are a program and
// its arguments: each keeps its spaces and quotes.
func runCommandLine(words []string) string {
	if len(words) == 1 {
		return words[0]
	}
	out := make([]string, len(words))
	for i, w := range words {
		if out[i] = w; !shPlainRe.MatchString(w) {
			out[i] = shellQuote(w)
		}
	}
	return strings.Join(out, " ")
}

// runRequest is the message for the arguments of mtty-run, or nil for a wrong call.
func runRequest(args []string) Msg {
	arg := func(i int) string {
		if i < len(args) {
			return args[i]
		}
		return ""
	}
	switch {
	case arg(0) == "list":
		return Msg{"t": "run", "op": "list"}
	case arg(0) == "copy":
		if arg(1) == "" || arg(2) == "" {
			return nil
		}
		return Msg{"t": "run", "op": "copy", "distro": args[1], "what": args[2]}
	case arg(0) != "" && arg(1) != "":
		return Msg{"t": "run", "op": "exec", "distro": args[0], "command": runCommandLine(args[1:])}
	}
	return nil
}

// runRun gives the exit code of the command, 3 when mttyd or the app does not answer, 130 after Ctrl+C.
func runRun(args []string) int {
	req := runRequest(args)
	if req == nil {
		fmt.Fprintln(os.Stderr, "usage: mtty-run list | <system> <command...> | copy <system> <everything|projects|logins>")
		return 2
	}
	// The end of the link cancels the command in the app.
	interrupted := make(chan os.Signal, 1)
	signal.Notify(interrupted, os.Interrupt)
	defer signal.Stop(interrupted)
	conn, code := dialLocalMttyd("mtty-run")
	if conn == nil {
		return code
	}
	defer closeLink(conn)
	_ = conn.WriteJSON(req)

	stop := make(chan struct{})
	defer close(stop)
	msgs := make(chan Msg)
	go func() {
		defer close(msgs)
		for {
			_, data, err := conn.ReadMessage()
			if err != nil {
				return
			}
			var m Msg
			if json.Unmarshal(data, &m) != nil {
				continue
			}
			select {
			case msgs <- m:
			case <-stop:
				return
			}
		}
	}()
	for {
		select {
		case <-interrupted:
			return 130
		case m, ok := <-msgs:
			if !ok {
				fmt.Fprintln(os.Stderr, "mtty-run: the link to mttyd closed")
				return 3
			}
			if m.Str("t") == "error" {
				fmt.Fprintf(os.Stderr, "mtty-run: %s\n", jsField(m, "error"))
				return 1
			}
			if m.Str("t") != "run-res" {
				continue
			}
			if m["line"] != nil {
				fmt.Println(asStr(m["line"]))
			}
			if truthyVal(m["done"]) {
				if truthyVal(m["error"]) {
					fmt.Fprintf(os.Stderr, "mtty-run: %s\n", asStr(m["error"]))
				}
				if c, ok := m["code"].(float64); ok {
					return int(c)
				}
				return 1
			}
		}
	}
}

// ---- mtty-browser: headless Chromium through Playwright, in ~/.local/share/mtty/browser. ----

// Playwright 1.56: tested under sidepod.
const browserMCPVersion = "0.0.40"

// The libraries of Chromium (the list that Playwright asks for) and one font. Debian 13 and Ubuntu 26.04 use these names.
var chromiumLibs = []string{"libasound2t64", "libatk-bridge2.0-0t64", "libatk1.0-0t64", "libatspi2.0-0t64", "libcairo2", "libcups2t64",
	"libdbus-1-3", "libdrm2", "libgbm1", "libglib2.0-0t64", "libnspr4", "libnss3", "libpango-1.0-0", "libx11-6", "libxcb1",
	"libxcomposite1", "libxdamage1", "libxext6", "libxfixes3", "libxkbcommon0", "libxrandr2", "fonts-dejavu-core"}

// The page commands: text prints the title and the text, shot saves a full page screenshot.
// No Chromium sandbox: it needs namespaces that Android does not give; the app is the sandbox.
const browserPageJS = `
const { createRequire } = require('node:module');
const [dir, mode, url, file] = process.argv.slice(1);
const { chromium } = createRequire(dir + '/package.json')('playwright');
(async () => {
  const browser = await chromium.launch({ headless: true, channel: 'chromium-headless-shell', chromiumSandbox: false, args: ['--no-sandbox', '--disable-dev-shm-usage'] });
  try {
    const p = await browser.newPage();
    await p.goto(url, { timeout: 45000, waitUntil: 'load' });
    if (mode === 'text') {
      console.log('Title: ' + await p.title() + '\nURL: ' + p.url() + '\n');
      console.log(await p.evaluate(() => (document.body ? document.body.innerText : '')));
    } else {
      await p.screenshot({ path: file, fullPage: true });
      console.log(file);
    }
  } finally { await browser.close(); }
})();
`

func runBrowser(args []string) int {
	die := func(code int, format string, a ...any) int {
		fmt.Fprintf(os.Stderr, format+"\n", a...)
		return code
	}
	arg := func(i int) string {
		if i < len(args) {
			return args[i]
		}
		return ""
	}
	dir := filepath.Join(userHome(), ".local", "share", "mtty", "browser")
	mcpCLI := filepath.Join(dir, "node_modules", "@playwright", "mcp", "cli.js")
	installed := func() bool {
		// Playwright writes the marker when a download is complete: a failed one leaves the folder.
		marks, _ := filepath.Glob(filepath.Join(dir, "browsers", "chromium_headless_shell*", "INSTALLATION_COMPLETE"))
		return pathExists(mcpCLI) && len(marks) > 0
	}
	// Playwright knows no Ubuntu 26.04 or Debian 13 build: the Ubuntu 24.04 build runs on them.
	platform := "ubuntu24.04-x64"
	if runtime.GOARCH == "arm64" {
		platform = "ubuntu24.04-arm64"
	}
	env := append(os.Environ(), "PLAYWRIGHT_BROWSERS_PATH="+filepath.Join(dir, "browsers"), "PLAYWRIGHT_HOST_PLATFORM_OVERRIDE="+platform)
	run := func(cwd, name string, a ...string) int {
		c := exec.Command(name, a...)
		c.Dir, c.Env, c.Stdin, c.Stdout, c.Stderr = cwd, env, os.Stdin, os.Stdout, os.Stderr
		if c.Run() == nil {
			return 0
		}
		if c.ProcessState != nil && c.ProcessState.ExitCode() > 0 {
			return c.ProcessState.ExitCode()
		}
		return 1
	}
	const missing = "The browser is not installed. Run: mtty-browser install"

	switch cmd := arg(0); cmd {
	case "install":
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return die(1, "mtty-browser: %v", err)
		}
		// Old package lists point to removed files: update first. Without apt, Playwright names what is missing.
		if _, err := exec.LookPath("apt-get"); err == nil {
			install := append([]string{"install", "-y", "--no-install-recommends"}, chromiumLibs...)
			if run("", "apt-get", "update") != 0 || run("", "apt-get", install...) != 0 {
				die(0, "apt-get failed: the browser can miss a library.")
			}
		}
		var steps [][]string
		if !pathExists(filepath.Join(dir, "package.json")) {
			steps = append(steps, []string{"npm", "init", "-y", "--silent"})
		}
		steps = append(steps, []string{"npm", "install", "--silent", "@playwright/mcp@" + browserMCPVersion},
			[]string{"node", filepath.Join(dir, "node_modules", "playwright", "cli.js"), "install", "chromium-headless-shell"})
		for _, s := range steps {
			if run(dir, s[0], s[1:]...) != 0 {
				return die(1, "Failed: %s", strings.Join(s, " "))
			}
		}
		fmt.Println("The browser is installed.")
		return 0
	case "status":
		if installed() {
			fmt.Println("installed")
		} else {
			fmt.Println("not installed")
		}
		return 0
	case "text", "shot":
		url := arg(1)
		if cmd == "shot" && arg(2) == "" {
			return die(2, "usage: mtty-browser shot <url> <file.png>")
		}
		if !installed() {
			return die(1, missing)
		}
		if !slices.ContainsFunc([]string{"http:", "https:", "file:", "data:"}, func(p string) bool { return strings.HasPrefix(url, p) }) {
			return die(1, "Give a URL that starts with http://, https://, file: or data:")
		}
		return run("", "node", "-e", browserPageJS, dir, cmd, url, arg(2))
	case "mcp":
		if !installed() {
			return die(1, missing)
		}
		conf := filepath.Join(dir, "mcp-config.json")
		b, _ := json.Marshal(Msg{"browser": Msg{"browserName": "chromium", "isolated": true, "launchOptions": Msg{
			"headless": true, "channel": "chromium-headless-shell", "chromiumSandbox": false, "args": []string{"--no-sandbox"}}}})
		if err := os.WriteFile(conf, b, 0o600); err != nil {
			return die(1, "mtty-browser: %v", err)
		}
		node, err := exec.LookPath("node")
		if err == nil {
			// The server takes this process over.
			err = syscall.Exec(node, []string{"node", mcpCLI, "--config", conf}, env)
		}
		return die(1, "mtty-browser: %v", err)
	}
	return die(2, "usage: mtty-browser install | status | text <url> | shot <url> <file.png> | mcp")
}

// ---- mtty-api mcp: the server "mtty" on stdio, for an agent that takes no HTTP. mttyd runs the tools. ----

// mcpHTTP sends a request to /mcp on the socket of mttyd.
func mcpHTTP(ctx context.Context, method string, body []byte) (*http.Response, error) {
	tok, err := readMttydToken()
	if err != nil {
		return nil, errors.New("no token in ~/.config/mtty/token. Open mtty first.")
	}
	req, err := http.NewRequestWithContext(ctx, method, "http://mttyd/mcp", bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("X-Mtty-Token", tok)
	req.Header.Set("X-Mtty-Session", os.Getenv("MTTY_SESSION"))
	client := http.Client{Transport: &http.Transport{DisableKeepAlives: true, DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		var d net.Dialer
		return d.DialContext(ctx, "unix", filepath.Join(userHome(), ".config", "mtty", "mttyd.sock"))
	}}}
	res, err := client.Do(req)
	if err == nil && res.StatusCode >= 300 {
		res.Body.Close()
		err = errors.New(res.Status)
	}
	if err != nil {
		return nil, fmt.Errorf("cannot reach mttyd: %w", err)
	}
	return res, nil
}

// stdioMCP answers one JSON-RPC message, or gives nil for a notification.
func stdioMCP(line []byte) Msg {
	var req struct {
		ID     json.RawMessage `json:"id"`
		Method string          `json:"method"`
		Params Msg             `json:"params"`
	}
	_ = json.Unmarshal(line, &req)
	if len(req.ID) == 0 || string(req.ID) == "null" {
		return nil
	}
	if req.Method == "initialize" { // mttyd keeps the name of the agent
		if res, err := mcpHTTP(context.Background(), http.MethodPost, line); err == nil {
			res.Body.Close()
		}
	}
	off := toolsOff(filepath.Join(userHome(), ".config", "mtty"))
	off[planGroup] = !wantsPlan(os.Getenv(pp.AgentEnv))
	noSub := worksAlone()
	if noSub {
		off["agents"] = true
	}
	return mcpReply(req.ID, req.Method, req.Params, off, func() Msg {
		if noSub && req.Params.Str("name") == "delegate" {
			args, _ := req.Params["arguments"].(map[string]any)
			if act := argStr(args, "action"); act == "" || act == "start" {
				return rpcResult(req.ID, toolResult(toolFail(dlgNoSubagentsText)))
			}
		}
		res, err := mcpHTTP(context.Background(), http.MethodPost, line)
		var a struct{ Result, Error json.RawMessage }
		if err == nil {
			err = json.NewDecoder(res.Body).Decode(&a)
			res.Body.Close()
		}
		if err != nil {
			return rpcResult(req.ID, toolResult(toolFail(err.Error())))
		}
		if a.Error != nil {
			return Msg{"jsonrpc": "2.0", "id": req.ID, "error": a.Error}
		}
		return rpcResult(req.ID, a.Result) // the id as it came: a big number stays exact
	})
}

// runAPIMCP is the MCP server: one JSON-RPC message per line in, one answer per line out.
func runAPIMCP(in io.Reader, out io.Writer) int {
	var mu sync.Mutex
	var wg sync.WaitGroup
	ctx, cancel := context.WithCancel(context.Background())
	answer := func(m any) {
		mu.Lock()
		defer mu.Unlock()
		if ctx.Err() == nil {
			_ = json.NewEncoder(out).Encode(m)
		}
	}
	defer func() {
		mu.Lock()
		defer mu.Unlock()
		cancel()
	}()
	go func() { // the changes of the list
		res, err := mcpHTTP(ctx, http.MethodGet, nil)
		if err != nil {
			return
		}
		defer res.Body.Close()
		for s := bufio.NewScanner(res.Body); s.Scan(); {
			if data, ok := strings.CutPrefix(s.Text(), "data: "); ok {
				answer(json.RawMessage(data))
			}
		}
	}()
	for r := bufio.NewReader(in); ; {
		line, err := r.ReadBytes('\n')
		if line = bytes.TrimSpace(line); len(line) > 0 {
			var head struct {
				Method string `json:"method"`
			}
			reply := func() {
				if m := stdioMCP(line); m != nil {
					answer(m)
				}
			}
			switch {
			case !json.Valid(line):
				answer(rpcError(nil, -32700, "Parse error"))
			case json.Unmarshal(line, &head) == nil && head.Method == "tools/call":
				wg.Go(reply) // a question waits for the user: other calls go on meanwhile
			default:
				reply()
			}
		}
		if err != nil {
			wg.Wait()
			return 0
		}
	}
}

// ---- mtty-svc: the Services screen from a shell. The app runs the services: a second manager here would start them twice. ----

const svcUsage = "usage: mtty-svc list [--json] | status <id> | start|stop|restart <id> | logs <id> [lines]"

// svcAsk sends one request to the app. A code that is not 0 comes with the text of the error.
func svcAsk(cmd, id string, lines any) (cliReply, string, int) {
	tok, err := readMttydToken()
	if err != nil {
		return cliReply{}, "no token in ~/.config/mtty/token. Open mtty first.", 3
	}
	conn, err := connectMttyd(tok)
	if err != nil {
		return cliReply{}, "cannot reach mttyd: " + err.Error(), 3
	}
	defer closeLink(conn)
	req := Msg{"t": "svc", "cmd": cmd, "session": os.Getenv("MTTY_SESSION"), "lines": lines}
	if id != "" {
		req["id"] = id
	}
	_ = conn.WriteJSON(req)
	// The app waits for the service: 25 s.
	r, ok := wsWaitFor(conn, "svc-res", 25*time.Second)
	if !ok {
		return cliReply{}, "the app did not answer", 3
	}
	if !truthyVal(r.Msg["ok"]) {
		return r, jsField(r.Msg, "error"), 1
	}
	return r, "", 0
}

func runSvcApp(args []string) int {
	jsonOut := slices.Contains(args, "--json")
	rest := slices.DeleteFunc(slices.Clone(args), func(a string) bool { return a == "--json" })
	if len(rest) == 0 {
		fmt.Fprintln(os.Stderr, svcUsage)
		return 2
	}
	rest = append(rest, "", "")
	cmd, id := rest[0], rest[1]
	r, why, code := svcAsk(cmd, id, jsNumber(rest[2], 200))
	if code != 0 {
		fmt.Fprintf(os.Stderr, "mtty-svc: %s\n", why)
		return code
	}
	m := r.Msg
	if jsonOut {
		switch {
		case m["services"] != nil:
			printPretty(r.raw["services"])
		case m["service"] != nil:
			printPretty(r.raw["service"])
		default:
			printPretty(r.all)
		}
		return 0
	}
	switch {
	case truthyVal(m["services"]):
		list, _ := m["services"].([]any)
		var rows [][4]string
		width := [4]int{4, 4, 4, 4}
		for _, x := range list {
			s, _ := x.(map[string]any)
			row := [4]string{jsField(s, "id"), jsField(s, "state"), jsField(s, "label"), argStr(s, "port")}
			for i, c := range row {
				width[i] = max(width[i], utf8.RuneCountInString(c))
			}
			rows = append(rows, row)
		}
		for _, row := range rows {
			line := fmt.Sprintf("%-*s  %-*s  %-*s  %s", width[0], row[0], width[1], row[1], width[2], row[2], row[3])
			fmt.Println(strings.TrimRight(line, " "))
		}
	case truthyVal(m["service"]):
		s, _ := m["service"].(map[string]any)
		more := ""
		if truthyVal(s["port"]) {
			more += " on 127.0.0.1:" + asStr(s["port"])
		}
		if truthyVal(s["error"]) {
			more += " (" + asStr(s["error"]) + ")"
		}
		fmt.Printf("%s: %s%s \u2014 %s\n", jsField(s, "id"), jsField(s, "state"), more, jsField(s, "label"))
	case truthyVal(m["lines"]):
		lines, _ := m["lines"].([]any)
		for _, l := range lines {
			fmt.Println(asStr(l))
		}
	case truthyVal(m["state"]):
		if id == "" {
			id = "undefined"
		}
		state := asStr(m["state"])
		fmt.Printf("%s: %s\n", id, state)
		// The app answers ok also when the start failed. "stopped" is fine: a one-time script can be done already.
		if cmd != "stop" && state == "failed" {
			return 1
		}
	default:
		fmt.Println(string(unescapeHTML(r.all)))
	}
	return 0
}

// ---- systemctl and journalctl: a unit file runs as a service of the app. ----

// unitState is the state that the app gives for the service id, or "" when it has none.
func unitState(id string) string {
	if !unitKnown(id) {
		return ""
	}
	r, _, _ := svcAsk("status", id, 200)
	s, _ := r.Msg["service"].(map[string]any)
	if s == nil {
		s = r.Msg
	}
	return Msg(s).Str("state")
}

// addServiceEntry writes the entry of e into services.toml and gives the text from before. A file that does not read stays
// as it is. The write goes through a link and keeps the mode.
func addServiceEntry(e *ServiceEntry, autostart *bool) (string, error) {
	file, mode := servicesFile(), os.FileMode(0o600)
	if _, err := os.Lstat(file); err == nil {
		if file, err = filepath.EvalSymlinks(file); err != nil {
			return "", err
		}
		fi, err := os.Stat(file)
		if err != nil {
			return "", err
		}
		mode = fi.Mode().Perm()
	}
	b, err := os.ReadFile(file)
	if err != nil && !os.IsNotExist(err) {
		return "", err
	}
	if !utf8.Valid(b) {
		return "", fmt.Errorf("%s: not UTF-8 text", file)
	}
	old := string(b)
	if next := withServiceEntry(old, e, autostart); next != old {
		return old, writeAtomicFile(file, []byte(next), mode)
	}
	return old, nil
}

// otherCommand is true when the entry of e is in toml with another command line.
func otherCommand(toml string, e *ServiceEntry) bool {
	at := findServiceSection(toml, e.ID)
	if at < 0 {
		return false
	}
	for _, l := range strings.Split(toml[at:], "\n")[1:] {
		if strings.HasPrefix(l, "[") {
			break
		}
		if strings.TrimSpace(l) == "command = "+tomlQuote(e.Command) {
			return false
		}
	}
	return true
}

// ensureService makes sure that a unit has its service entry. It gives the id, or "" after a message.
func ensureService(arg string, autostart *bool) string {
	name, file, instance := unitNameParts(arg)
	id := unitServiceID(name)
	known := unitKnown(id)
	if known && autostart == nil {
		return id
	}
	fail := func(format string, a ...any) string {
		fmt.Fprintf(os.Stderr, format+"\n", a...)
		return ""
	}
	if !strings.HasSuffix(name, ".service") {
		return fail("%s: only .service units run here (no systemd)", name)
	}
	path := findUnitFile(file)
	if path == "" {
		if !known {
			return fail("Unit %s not found.", name)
		}
		// An entry that the user wrote: enable and disable still set its autostart.
		if _, err := addServiceEntry(&ServiceEntry{ID: id}, autostart); err != nil {
			return fail("%s: %v", name, err)
		}
		return id
	}
	raw, _ := os.ReadFile(path)
	e := entryOfUnit(parseUnit(string(raw)), name, instance)
	if e == nil {
		return fail("%s has no ExecStart.", name)
	}
	old, err := addServiceEntry(e, autostart)
	if err != nil {
		return fail("%s: %v", name, err)
	}
	// The entry stays as it is (the user can edit it): say when the unit file no longer matches.
	if otherCommand(old, e) {
		fail("%s: the command in %s differs from the unit file. Edit it, or remove the entry and start again.", name, servicesFile())
	}
	// The app reads the file when it changes: a start that follows must find the new service (5 s at most).
	for i := 0; !known && i < 20; i++ {
		if _, _, code := svcAsk("status", id, 200); code != 1 {
			break
		}
		time.Sleep(250 * time.Millisecond)
	}
	return id
}

func runSystemctlApp(name string, args []string) int {
	if name == "journalctl" || os.Getenv("MTTY_SYSTEMCTL_AS") == "journalctl" {
		return journalctlApp(args)
	}
	return systemctlApp(args)
}

// passThrough runs a program on the terminal of this one and gives its exit code.
func passThrough(name string, args ...string) int {
	c := exec.Command(name, args...)
	c.Stdin, c.Stdout, c.Stderr = os.Stdin, os.Stdout, os.Stderr
	if c.Run() != nil {
		if c.ProcessState != nil && c.ProcessState.ExitCode() > 0 {
			return c.ProcessState.ExitCode()
		}
		return 1
	}
	return 0
}

func journalctlApp(argv []string) int {
	unit, lines, follow := journalArgs(argv)
	if unit == "" {
		fmt.Fprintln(os.Stderr, "No journal here: journalctl -u <unit> shows the log of an mtty service.")
		return 1
	}
	name, _, _ := unitNameParts(unit)
	id, n := unitServiceID(name), strconv.Itoa(lines)
	if follow {
		return passThrough("tail", "-n", n, "-F", filepath.Join(userHome(), ".config", "mtty", "logs", id+".log"))
	}
	return runSvcApp([]string{"logs", id, n})
}

func systemctlApp(argv []string) int {
	if slices.Contains(argv, "--version") {
		return passThrough("/usr/bin/systemctl", "--version")
	}
	plain := append(plainWords(argv), "")
	verb, units := plain[0], plain[1:]
	units = units[:max(len(units)-1, 0)]
	now := slices.Contains(argv, "--now")
	quiet := slices.Contains(argv, "-q") || slices.Contains(argv, "--quiet")
	idOf := func(u string) string {
		name, _, _ := unitNameParts(u)
		return unitServiceID(name)
	}
	each := func(f func(u string) int) int {
		code := 0
		for _, u := range units {
			if r := f(u); r != 0 {
				code = r
			}
		}
		return code
	}
	say := func(ok bool, yes, no string) {
		if quiet {
			return
		}
		if ok {
			fmt.Println(yes)
		} else {
			fmt.Println(no)
		}
	}
	on, off := true, false

	switch verb {
	case "try-restart":
		// Only a service that runs: this never starts one.
		return each(func(u string) int {
			if id := idOf(u); unitState(id) == "running" {
				return runSvcApp([]string{"restart", id})
			}
			return 0
		})
	case "start", "restart", "reload", "reload-or-restart":
		return each(func(u string) int {
			id := ensureService(u, nil)
			if id == "" {
				return 5
			}
			if verb == "start" {
				return runSvcApp([]string{"start", id})
			}
			return runSvcApp([]string{"restart", id})
		})
	case "stop":
		return each(func(u string) int {
			if id := idOf(u); unitKnown(id) {
				return runSvcApp([]string{"stop", id})
			}
			return 0
		})
	case "enable":
		return each(func(u string) int {
			id := ensureService(u, &on)
			if id == "" {
				return 1
			}
			say(true, u+": autostart on in mtty Services", "")
			if now {
				return runSvcApp([]string{"start", id})
			}
			return 0
		})
	case "disable":
		return each(func(u string) int {
			id := idOf(u)
			if !unitKnown(id) {
				return 0
			}
			if ensureService(u, &off) == "" {
				return 1
			}
			if now {
				return runSvcApp([]string{"stop", id})
			}
			return 0
		})
	case "status":
		return each(func(u string) int {
			name, _, _ := unitNameParts(u)
			id := unitServiceID(name)
			st := unitState(id)
			state := "inactive (" + st + ")"
			switch st {
			case "running":
				state = "active (running)"
			case "":
				state = "inactive (not added)"
			}
			fmt.Printf("\u25cf %s - mtty service %s\n     Active: %s\n", name, id, state)
			if unitKnown(id) {
				runSvcApp([]string{"logs", id, "10"})
			}
			if st == "running" {
				return 0
			}
			return 3
		})
	case "is-active":
		return each(func(u string) int {
			active := unitState(idOf(u)) == "running"
			say(active, "active", "inactive")
			if active {
				return 0
			}
			return 3
		})
	case "is-failed":
		return each(func(u string) int {
			st := unitState(idOf(u))
			failed := st == "crashed" || st == "failed"
			say(failed, "failed", "active")
			if failed {
				return 0
			}
			return 1
		})
	case "is-enabled":
		b, _ := os.ReadFile(servicesFile())
		return each(func(u string) int {
			enabled := false
			if at := findServiceSection(string(b), idOf(u)); at >= 0 {
				block, _, _ := strings.Cut(string(b[at:]), "\n[")
				enabled = autoTrueRe.MatchString(block)
			}
			say(enabled, "enabled", "disabled")
			if enabled {
				return 0
			}
			return 1
		})
	case "list-units", "list-unit-files":
		return runSvcApp([]string{"list"})
	case "cat":
		return each(func(u string) int {
			_, file, _ := unitNameParts(u)
			p := findUnitFile(file)
			if p == "" {
				return 1
			}
			b, _ := os.ReadFile(p)
			fmt.Printf("# %s\n%s\n", p, b)
			return 0
		})
	case "daemon-reload", "daemon-reexec", "reset-failed", "mask", "unmask", "preset":
		return 0
	case "is-system-running":
		fmt.Println("offline")
		return 1
	}
	fmt.Fprintln(os.Stderr, "This Linux system has no systemd. mtty runs units as services: systemctl start|stop|restart|enable|disable|status|is-active|is-enabled|cat <unit>, and journalctl -u <unit>.")
	return 1
}

// ---- mtty-delegate: another installed agent as a tracked subagent of this chat. The engine. ----
// The store is ~/.local/share/mtty/delegates/<session>/<id>.{meta.json,jsonl,result.txt}. The metas are maps, not
// delegateRecord: a field that this program does not know stays in the file.

var dlgHarnesses = []string{"claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes"}

var (
	dlgModelRe  = regexp.MustCompile(`^[0-9A-Za-z_./:@-]{1,100}(\[1m\])?$`)
	dlgEffortRe = regexp.MustCompile(`^[a-z0-9][a-z0-9_.-]{0,31}$`)
	// How long a run waits for a next turn after a message of the user: an agent that took it into the turn that just
	// ended (Antigravity) starts none.
	dlgSaidWait = 6 * time.Second
	// How long a run waits for what the agent left running when it ended its turn. A server never ends.
	dlgLeftWait = 15 * time.Minute
	// How long Claude Code has to end after the end of its input.
	dlgQuitWait = 30 * time.Second
)

const dlgLeftDone = "What you left running in the background has ended. Read its output and go on with the task. If all is done, give your final answer."

func delegatesDir() string {
	return filepath.Join(userHome(), ".local", "share", "mtty", "delegates")
}

func nowMs() int64 { return time.Now().UnixMilli() }

func isoMs(ms int64) string { return time.UnixMilli(ms).UTC().Format("2006-01-02T15:04:05.000Z") }

// dlgHead is the start of the prompt with single spaces: mttyd finds the tool call of a run with it.
func dlgHead(prompt string) string { return ssHead(strings.Join(strings.Fields(prompt), " "), 200) }

// dlgHash is the start of the sha1 of the trimmed prompt, for an exact match.
func dlgHash(prompt string) string {
	if prompt = strings.TrimSpace(prompt); prompt == "" {
		return ""
	}
	d := sha1.Sum([]byte(prompt))
	return hex.EncodeToString(d[:4])
}

// ---- processes

// procStat gives the state of pid and its start time in clock ticks (a pid can go to another process), or two "".
func procStat(pid int) (state, start string) {
	b, err := os.ReadFile(fmt.Sprintf("/proc/%d/stat", pid))
	at := bytes.LastIndexByte(b, ')') // the name can hold spaces and parentheses
	if err != nil || at < 0 {
		return "", ""
	}
	f := strings.Fields(string(b[at+1:]))
	if len(f) < 20 {
		return "", ""
	}
	return f[0], f[19]
}

func runsSince(pid int, start string) bool {
	state, s := procStat(pid)
	return s != "" && s == start && state != "Z"
}

func signalReaches(pid int) bool {
	err := syscall.Kill(pid, 0)
	return err == nil || err == syscall.EPERM
}

// killGroup stops the process group pid (an agent leads its own group): SIGTERM, then SIGKILL to what is left after grace.
// A pid that leads no group gets the signals alone. It returns when the group is gone or got SIGKILL.
func killGroup(pid int, grace time.Duration) {
	if pid <= 1 {
		return
	}
	target := -pid
	if syscall.Kill(target, syscall.SIGTERM) != nil {
		target = pid
		if syscall.Kill(target, syscall.SIGTERM) != nil {
			return
		}
	}
	for end := time.Now().Add(grace); signalReaches(target); time.Sleep(50 * time.Millisecond) {
		if !time.Now().Before(end) {
			_ = syscall.Kill(target, syscall.SIGKILL)
			return
		}
	}
}

// ---- the store

func dlgMetaPath(root, session, id string) string {
	return filepath.Join(root, session, id+".meta.json")
}

func dlgRead(path string) Msg {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	var m Msg
	_ = json.Unmarshal(b, &m)
	return m
}

// dlgLock holds the lock of a meta file until the returned function runs: the run and a stop are two processes.
func dlgLock(root, session, id string) func() {
	if !safeID(session) || !safeID(id) {
		return func() {}
	}
	f, err := os.OpenFile(filepath.Join(root, session, id+".meta.lock"), os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		return func() {}
	}
	_ = syscall.Flock(int(f.Fd()), syscall.LOCK_EX)
	return func() { _ = f.Close() }
}

func dlgSave(root, session string, meta Msg) {
	id := meta.Str("id")
	if !safeID(session) || !safeID(id) {
		return
	}
	if b, err := json.Marshal(meta); err == nil {
		_ = writeAtomicFile(dlgMetaPath(root, session, id), b, 0o600)
	}
}

// dlgSaveRun saves the meta of a run that works. A stop that marked it done on disk wins, and goes into meta too.
func dlgSaveRun(root, session string, meta Msg) {
	id := meta.Str("id")
	defer dlgLock(root, session, id)()
	if disk := dlgRead(dlgMetaPath(root, session, id)); truthyVal(disk["stopped"]) {
		for _, k := range []string{"done", "stopped", "waiting", "error", "endedAt"} {
			meta[k] = disk[k]
		}
	}
	dlgSave(root, session, meta)
}

// dlgAgentRuns is true while the process of the run lives.
func dlgAgentRuns(m Msg) bool {
	pid := m.Int("pid")
	if start := m.Str("pidStart"); start != "" {
		return runsSince(pid, start)
	}
	return pid > 0 && signalReaches(pid)
}

// dlgIsDead: the agent and its runner are gone and nobody wrote the end of the run. While the runner lives, the end comes.
func dlgIsDead(m Msg) bool {
	return !truthyVal(m["done"]) && m.Int("pid") != 0 && !dlgAgentRuns(m) && !runsSince(m.Int("runner"), m.Str("runnerStart"))
}

// dlgLoad reads one meta file. A run with no process left has failed: its last text is no result.
func dlgLoad(root, session, id string) Msg {
	path := dlgMetaPath(root, session, id)
	m := dlgRead(path)
	if m == nil || !dlgIsDead(m) {
		return m
	}
	defer dlgLock(root, session, id)()
	// The runner may have written the end since.
	if disk := dlgRead(path); disk != nil {
		m = disk
	}
	if dlgIsDead(m) {
		m["done"], m["error"], m["endedAt"] = true, "The delegate ended without a result", nowMs()
		if b, err := json.Marshal(m); err == nil {
			_ = writeAtomicFile(path, b, 0o600)
		}
	}
	return m
}

func dlgSessions(root string) []string {
	var out []string
	entries, _ := os.ReadDir(root)
	for _, e := range entries {
		if e.IsDir() && safeID(e.Name()) {
			out = append(out, e.Name())
		}
	}
	return out
}

// dlgList gives the runs of session, or of all sessions when it is "", newest first.
func dlgList(root, session string) []Msg {
	sessions := []string{session}
	if session == "" {
		sessions = dlgSessions(root)
	} else if !safeID(session) {
		return nil
	}
	var out []Msg
	for _, s := range sessions {
		entries, _ := os.ReadDir(filepath.Join(root, s))
		for _, e := range entries {
			if id, ok := strings.CutSuffix(e.Name(), ".meta.json"); ok {
				if m := dlgLoad(root, s, id); truthyVal(m["id"]) {
					out = append(out, m)
				}
			}
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Int("startedAt") > out[j].Int("startedAt") })
	return out
}

// dlgFind looks in session first, then in all of them. It gives the session folder and the meta, or nil.
func dlgFind(root, session, id string) (string, Msg) {
	if !safeID(id) {
		return "", nil
	}
	if safeID(session) {
		if m := dlgLoad(root, session, id); m != nil {
			return session, m
		}
	}
	for _, s := range dlgSessions(root) {
		if m := dlgLoad(root, s, id); m != nil {
			return s, m
		}
	}
	return "", nil
}

// dlgResult is the full answer of a run: the result file, else the result in the meta, else the last reply in the log.
func dlgResult(root, session string, m Msg) string {
	base := filepath.Join(root, session, m.Str("id"))
	file := m.Str("resultFile")
	if file == "" {
		file = base + ".result.txt"
	}
	if b, err := os.ReadFile(file); err == nil && len(b) > 0 {
		return string(b)
	}
	if r := m.Str("result"); r != "" {
		return r
	}
	last := ""
	raw, _ := os.ReadFile(base + ".jsonl")
	for _, line := range strings.Split(string(raw), "\n") {
		if l := dlgParse(line); l.Str("type") == "assistant" {
			if t := blocksText(dlgMessage(l)["content"]); t != "" {
				last = t
			}
		}
	}
	return last
}

// dlgStop ends a run with its whole group and marks it. A run that ended a moment before keeps its result.
func dlgStop(root, session, id string, grace time.Duration) {
	unlock := dlgLock(root, session, id)
	m := dlgRead(dlgMetaPath(root, session, id))
	if m == nil || truthyVal(m["done"]) {
		unlock()
		return
	}
	pid, runs := m.Int("pid"), dlgAgentRuns(m)
	m["done"], m["stopped"], m["waiting"], m["error"], m["endedAt"] = true, true, nil, "Stopped by user", nowMs()
	dlgSave(root, session, m)
	unlock()
	if runs {
		killGroup(pid, grace)
	}
}

// dlgTakeSaid takes the messages that the user typed for a run: <id>.say of the Rust mttyd (JSON strings), <id>.inbox of
// the Go one ({"text": ...}). They are gone after this.
func dlgTakeSaid(root, session, id string) []string {
	var out []string
	for _, ext := range []string{".say", ".inbox"} {
		file := filepath.Join(root, session, id+ext)
		if !pathExists(file) {
			continue
		}
		unlock := dlgLock(root, session, id)
		taken := file + ".taken"
		var raw []byte
		if os.Rename(file, taken) == nil {
			raw, _ = os.ReadFile(taken)
			_ = os.Remove(taken)
		}
		unlock()
		for _, line := range strings.Split(string(raw), "\n") {
			var v any
			if json.Unmarshal([]byte(line), &v) != nil {
				continue
			}
			if m, ok := v.(map[string]any); ok {
				v = m["text"]
			}
			if s, _ := v.(string); s != "" {
				out = append(out, s)
			}
		}
	}
	return out
}

func dlgState(m Msg) string {
	switch w := strings.TrimSpace(m.Str("waiting")); {
	case !truthyVal(m["done"]) && w != "":
		return "waiting: " + w
	case !truthyVal(m["done"]):
		return "running"
	case truthyVal(m["stopped"]):
		return "stopped"
	case truthyVal(m["error"]):
		return "failed"
	}
	return "ok"
}

// dlgDuration writes ms as 12s, 2m 15s, 1h 3m.
func dlgDuration(ms int64) string {
	pair := func(a, b int64, ua, ub string) string {
		if b == 0 {
			return fmt.Sprintf("%d%s", a, ua)
		}
		return fmt.Sprintf("%d%s %d%s", a, ua, b, ub)
	}
	s := max(ms, 0) / 1000
	switch {
	case s < 60:
		return fmt.Sprintf("%ds", s)
	case s < 3600:
		return pair(s/60, s%60, "m", "s")
	}
	return pair(s/3600, s%3600/60, "h", "m")
}

func dlgStatusLine(m Msg) string {
	end := int64(m.Int("endedAt"))
	if m["endedAt"] == nil {
		end = nowMs()
	}
	role, state := "", dlgState(m)
	if r := m.Str("role"); r != "" {
		role = " '" + r + "'"
	}
	line := fmt.Sprintf("%s %s%s [%s] (%s)", m.Str("id"), m.Str("harness"), role, state, dlgDuration(end-int64(m.Int("startedAt"))))
	if err := m.Str("error"); state == "failed" && err != "" {
		line += ": " + err
	}
	return line
}

func dlgListRow(m Msg) string {
	at := func(k string) string {
		if ms := m.Int(k); ms > 0 {
			return isoMs(int64(ms))
		}
		return "-"
	}
	return strings.Join([]string{m.Str("id"), m.Str("harness"), m.Str("role"), m.Str("cwd"), dlgState(m), at("startedAt"), at("endedAt")}, "\t")
}

// ---- the command of a harness

type dlgOpts struct {
	session, id, harness, prompt, role, model, effort, cwd, root string
	account                                                      string // its name or id; "": the one in use
	program                                                      string // instead of the default one (tests)
	subagents                                                    bool
	grace                                                        time.Duration
	onWaiting                                                    func(string)
}

const (
	dlgNoSubagentsEnv  = "MTTY_NO_SUBAGENTS" // "1" in a delegate that works alone, "0" in a chat
	dlgAloneHeader     = "X-Mtty-Alone"      // the same for a call of the tools of mtty over HTTP
	dlgNoSubagentsText = "Subagents are off for delegates. Do this part yourself."
	agyDelegateHookKey = "mtty-delegate-subagents"
	claudeNoSubTools   = "Agent,Task,TeamCreate,SendMessage,mcp__mtty__delegate,mcp__phone__delegate"
	piNoSubTools       = "subagent,task,agent,*delegate*"
	// dlgAloneToolEnv says the same to the shell of a Hermes delegate. Its shell belongs to the shared gateway, and of the
	// environment of a chat the gateway takes only toolchain names (NODE_*).
	dlgAloneToolEnv = "NODE_MTTY_NO_SUBAGENTS"
	// ompNoSubConfig closes the task tool of Oh My Pi and agent() in its eval tool.
	ompNoSubConfig = "task:\n  maxRecursionDepth: 0\n"
	// ompNoSubExtension hides and blocks the helper tools, also those of MCP servers. All other tools stay.
	ompNoSubExtension = `const helper = (name) => /^(task|subagent|agent)$|delegate/i.test(name);
export default function (pi) {
  const hide = async () => {
    const on = pi.getActiveTools(), keep = on.filter((name) => !helper(name));
    if (keep.length < on.length) await pi.setActiveTools(keep);
  };
  pi.on("session_start", hide);
  pi.on("before_agent_start", hide);
  pi.on("tool_call", (e) => (helper(e.toolName) ? { block: true, reason: "` + dlgNoSubagentsText + `" } : undefined));
}
`
	// hermesNoSubPatch runs before Hermes. The tools of a Hermes chat are fixed by session.create, and "hermes acp" has no
	// option for them, so this adds them there: the tools of the user without those that start helpers. The gateway that
	// this process can start outlives the delegate and must not keep its marks.
	hermesNoSubPatch = `import os, runpy
_mtty_run = runpy.run_module
def _mtty_alone(*args, **kwargs):
    for mark in ("` + dlgNoSubagentsEnv + `", "` + dlgDepthEnv + `"):
        os.environ.pop(mark, None)
    from hermes_cli import gateway_chat
    flags = gateway_chat.env_launch_flags
    def alone_flags():
        from hermes_cli.config import load_config
        from hermes_cli.plugins import discover_plugins
        from tools.toolsets import _get_platform_tools, resolve_toolset
        discover_plugins()
        tools = sorted(t for t in _get_platform_tools(load_config(), "acp") if "delegate_task" not in resolve_toolset(t))
        return {**flags(), "toolsets": tools, "client_env": {"` + dlgAloneToolEnv + `": "1"}}
    gateway_chat.env_launch_flags = alone_flags
    return _mtty_run(*args, **kwargs)
runpy.run_module = _mtty_alone
`
)

// worksAlone says that this process belongs to a delegate that may start no helpers.
func worksAlone() bool {
	return os.Getenv(dlgNoSubagentsEnv) == "1" || os.Getenv(dlgAloneToolEnv) == "1"
}

// hermesAlone writes the command that starts Hermes with hermesNoSubPatch. "" when Hermes is not installed.
func hermesAlone(work string, env map[string]string) (string, error) {
	bin, err := lookIn("hermes", env["PATH"])
	if err != nil {
		return "", nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, bin, "--print-runtime-command")
	cmd.Env = mapToEnvSlice(env)
	out, err := cmd.Output()
	var argv []string
	if err == nil {
		err = json.Unmarshal(out, &argv)
	}
	at := slices.Index(argv, "-c") + 1
	if err != nil || at == 0 || at >= len(argv) || !strings.Contains(argv[at], "runpy.run_module(") {
		return "", fmt.Errorf("This version of Hermes cannot run without subagents (%v). Update Hermes, or use --subagents.", err)
	}
	argv[at] = hermesNoSubPatch + argv[at]
	for i, a := range argv {
		argv[i] = shellQuote(a)
	}
	path := filepath.Join(work, "hermes-alone.sh")
	return path, writeDlgWrapper(path, "#!/bin/sh\nexec "+strings.Join(argv, " ")+" \"$@\"\n")
}

// ensureAgyDelegateHook puts our global PreToolUse hook into ~/.gemini/config/hooks.json, keeping all user hooks.
// The hook denies subagent/delegate tools only when MTTY_NO_SUBAGENTS=1, so normal chats do not change.
func ensureAgyDelegateHook(home string) error {
	path := filepath.Join(home, ".gemini", "config", "hooks.json")
	cmd := `if [ "$` + dlgNoSubagentsEnv + `" = 1 ]; then printf '%s\n' '{"decision":"deny","reason":"` + dlgNoSubagentsText + `"}'; else printf '{}\n'; fi`
	hook := map[string]any{
		"PreToolUse": []any{
			map[string]any{
				"matcher": "invoke_subagent|define_subagent|swarm|delegate|.*__delegate|.*_delegate",
				"hooks": []any{
					map[string]any{"type": "command", "command": cmd, "timeout": 5},
				},
			},
		},
	}
	write, err := changeJSON(path, func(doc map[string]any) error {
		doc[agyDelegateHookKey] = hook
		return nil
	})
	if err != nil || write == nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	return write()
}

// mergeOpenCodeNoSubagents adds deny rules for subagent and delegate tools to OPENCODE_CONFIG_CONTENT, keeping user keys.
func mergeOpenCodeNoSubagents(existing string) string {
	doc := map[string]any{}
	if strings.TrimSpace(existing) != "" {
		_ = json.Unmarshal([]byte(existing), &doc)
	}
	perm, _ := doc["permission"].(map[string]any)
	if perm == nil {
		perm = map[string]any{}
		if all := jstr(doc["permission"]); all != "" { // one word for all tools
			perm["*"] = all
		}
	}
	for _, k := range []string{"task", "subagent", "delegate", "mtty_delegate"} {
		perm[k] = "deny"
	}
	doc["permission"] = perm
	b, _ := json.Marshal(doc)
	return string(b)
}

func writeDlgWrapper(path, body string) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	return writeAtomicFile(path, []byte(body), 0o700)
}

type dlgCmd struct {
	kind   string // claude, pi or acp
	bin    string
	args   []string
	env    map[string]string
	source string // the folder where a bridge writes its transcript
}

// dlgParentEnv: the env of a chat-only window that a delegate must not take over from its parent.
func dlgParentEnv(k string) bool {
	for _, p := range []string{"MTTY_DELEGATE_", "MTTY_AGY_", "MTTY_ACP_", "MTTY_PI_", "MTTY_CODEX_", providerKeyPrefix} {
		if strings.HasPrefix(k, p) {
			return true
		}
	}
	return k == "MTTY_TRANSCRIPT_DIR" || k == "CLAUDECODE" || k == "CLAUDE_CODE_ENTRYPOINT"
}

// dlgUserLine is a message of the user on the input of an agent process (stream-json).
func dlgUserLine(text string) string {
	b, _ := json.Marshal(Msg{"type": "user", "message": Msg{"role": "user", "content": []Msg{{"type": "text", "text": text}}}})
	return string(b) + "\n"
}

// dlgCommand builds the command. Each delegate talks a structured protocol, never the text of a TUI: claude is the real
// `claude -p` with stream-json; the others run through acp-bridge or pi-bridge of this binary, which speak the same.
func dlgCommand(o *dlgOpts, work string, environ map[string]string) (*dlgCmd, error) {
	if !slices.Contains(dlgHarnesses, o.harness) {
		return nil, fmt.Errorf("Unsupported delegate harness: %s", o.harness)
	}
	if o.model != "" && !dlgModelRe.MatchString(o.model) {
		return nil, fmt.Errorf("Invalid model: %s", o.model)
	}
	if o.effort != "" && !dlgEffortRe.MatchString(o.effort) {
		return nil, fmt.Errorf("Invalid effort: %s", o.effort)
	}
	if strings.TrimSpace(o.prompt) == "" {
		return nil, errors.New("Prompt is empty")
	}
	home := userHome()
	env := map[string]string{}
	for k, v := range environ {
		if !dlgParentEnv(k) {
			env[k] = v
		}
	}
	env["PATH"] = filepath.Join(home, ".local", "bin") + ":" + filepath.Join(home, ".opencode", "bin") + ":" + environ["PATH"]
	env[pp.AgentEnv] = o.harness
	if err := delegateAccount(o.harness, o.account, env); err != nil {
		return nil, err
	}
	level := o.effort
	if level == "default" {
		level = ""
	}
	set := func(k, v string) {
		if v != "" {
			env[k] = v
		}
	}
	allowSubagents := (o.subagents || delegateSubagentsOn(filepath.Join(home, ".config", "mtty"))) && environ[dlgNoSubagentsEnv] != "1" && environ[dlgAloneToolEnv] != "1"
	if allowSubagents {
		env[dlgNoSubagentsEnv] = "0"
	} else {
		env[dlgNoSubagentsEnv] = "1"
	}

	if o.harness == "claude" {
		args := []string{"-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--permission-mode", "bypassPermissions"}
		if !allowSubagents {
			args = append(args, "--disallowedTools", claudeNoSubTools)
		}
		if o.model != "" {
			args = append(args, "--model", o.model)
		}
		if level != "" {
			args = append(args, "--effort", level)
		}
		env["IS_SANDBOX"], env["DISABLE_AUTOUPDATER"] = "1", "1"
		bin := o.program
		if bin == "" {
			bin = "claude"
		}
		return &dlgCmd{kind: "claude", bin: bin, args: args, env: env}, nil
	}
	self, err := os.Executable()
	if err != nil {
		return nil, err
	}
	if o.harness == "pi" || o.harness == "pimono" {
		who, base := "Oh My Pi", "omp.sh"
		if o.harness == "pimono" {
			who, base = "pi", "pimono.sh"
		}
		script := filepath.Join(home, ".config", "mtty", base)
		if o.program != "" {
			script = o.program
		}
		if !pathExists(script) {
			return nil, fmt.Errorf("%s is not set up: %s is missing. Open it once in mtty.", who, script)
		}
		if !allowSubagents && o.program == "" {
			// Wrapper keeps the basename (omp.sh / pimono.sh) so pi-bridge still detects Oh My Pi.
			wrap := filepath.Join(work, base)
			flag := "--exclude-tools " + shellQuote(piNoSubTools)
			if o.harness == "pi" {
				conf, ext := filepath.Join(work, "no-subagents.yml"), filepath.Join(work, "no-subagents.js")
				if err := cmp.Or(writeDlgWrapper(conf, ompNoSubConfig), writeDlgWrapper(ext, ompNoSubExtension)); err != nil {
					return nil, err
				}
				flag = "--config " + shellQuote(conf) + " -e " + shellQuote(ext)
			}
			body := "#!/bin/sh\nexec sh " + shellQuote(script) + " " + flag + " \"$@\"\n"
			if err := writeDlgWrapper(wrap, body); err != nil {
				return nil, err
			}
			script = wrap
		}
		source := filepath.Join(work, "pi")
		env["MTTY_PI_SCRIPT"], env["MTTY_PI_SESSIONS"], env["MTTY_TRANSCRIPT_DIR"] = script, source, filepath.Join(work, "notes")
		set("MTTY_PI_MODEL", o.model)
		set("MTTY_PI_THINKING", level)
		return &dlgCmd{kind: "pi", bin: self, args: []string{"pi-bridge"}, env: env, source: source}, nil
	}
	env["MTTY_ACP_AGENT"], env["MTTY_TRANSCRIPT_DIR"], env["MTTY_AGY_MODELS"] = o.harness, work, filepath.Join(work, "models.json")
	// No one answers a permission question of a delegate: the bridge allows each action.
	env["MTTY_AGY_MODE"] = "bypass"
	set("MTTY_AGY_COMMAND", o.program)
	set("MTTY_AGY_MODEL", o.model)
	set("MTTY_AGY_EFFORT", level)
	if !allowSubagents {
		switch o.harness {
		case "antigravity":
			if o.program == "" {
				if err := ensureAgyDelegateHook(home); err != nil {
					fmt.Fprintf(os.Stderr, "mtty-delegate: antigravity hooks.json: %v\n", err)
				}
			}
		case "codex":
			if o.program == "" {
				codexWrap := filepath.Join(work, "codex-wrap.sh")
				acpWrap := filepath.Join(work, "codex-acp-wrap.sh")
				codexBody := "#!/bin/sh\nBIN=\"$HOME/.local/bin/codex\"\n[ -x \"$BIN\" ] || BIN=codex\nexec \"$BIN\" -c agents.enabled=false --disable multi_agent --disable multi_agent_v2 \"$@\"\n"
				acpBody := "#!/bin/sh\nexport CODEX_PATH=" + shellQuote(codexWrap) + "\nJS=\"$HOME/.local/lib/node_modules/@agentclientprotocol/codex-acp/dist/index.js\"\nif [ -f \"$JS\" ]; then exec node \"$JS\" \"$@\"; fi\nexec codex-acp \"$@\"\n"
				if err := writeDlgWrapper(codexWrap, codexBody); err != nil {
					return nil, err
				}
				if err := writeDlgWrapper(acpWrap, acpBody); err != nil {
					return nil, err
				}
				env["MTTY_AGY_COMMAND"] = acpWrap
			}
		case "opencode":
			env["OPENCODE_CONFIG_CONTENT"] = mergeOpenCodeNoSubagents(env["OPENCODE_CONFIG_CONTENT"])
		case "hermes":
			if o.program == "" {
				alone, err := hermesAlone(work, env)
				if err != nil {
					return nil, err
				}
				set("MTTY_AGY_COMMAND", alone)
			}
		}
	}
	return &dlgCmd{kind: "acp", bin: self, args: []string{"acp-bridge"}, env: env, source: work}, nil
}

// lookIn finds a program in the PATH of the child: exec.Command looks in the PATH of this process.
func lookIn(bin, path string) (string, error) {
	if strings.Contains(bin, "/") {
		return bin, nil
	}
	for _, d := range filepath.SplitList(path) {
		p := filepath.Join(d, bin)
		if fi, err := os.Stat(p); d != "" && err == nil && !fi.IsDir() && fi.Mode()&0o111 != 0 {
			return p, nil
		}
	}
	return "", fmt.Errorf("%s: command not found", bin)
}

// ---- transcript lines

func dlgParse(line string) Msg {
	var m Msg
	_ = json.Unmarshal([]byte(line), &m)
	return m
}

func dlgMessage(l Msg) Msg {
	m, _ := l["message"].(map[string]any)
	return m
}

// blocksText is the text of a message content: a string, or its text blocks.
func blocksText(c any) string {
	switch x := c.(type) {
	case string:
		return strings.TrimSpace(x)
	case []any:
		var out []string
		for _, b := range x {
			if b, _ := b.(map[string]any); Msg(b).Str("type") == "text" {
				out = append(out, Msg(b).Str("text"))
			}
		}
		return strings.TrimSpace(strings.Join(out, "\n"))
	}
	return ""
}

func dlgLine(cwd, typ string, message Msg, ts string) string {
	if ts == "" {
		ts = isoMs(nowMs())
	}
	b, _ := json.Marshal(Msg{"timestamp": ts, "isSidechain": false, "type": typ, "uuid": bridgeUUID(), "cwd": cwd, "message": message})
	return string(b)
}

var piToolNames = map[string]string{"bash": "Bash", "read": "Read", "write": "Write", "edit": "Edit", "find": "Glob", "grep": "Grep", "ls": "LS", "task": "Task"}

// piToolUse gives a pi tool call the names of the app cards (the Claude Code names).
func piToolUse(b Msg) Msg {
	name := b.Str("name")
	if n := piToolNames[strings.ToLower(name)]; n != "" {
		name = n
	} else if name == "" {
		name = "Tool"
	}
	input := Msg{}
	args, _ := b["arguments"].(map[string]any)
	for k, v := range args {
		input[k] = v
	}
	rename := func(from, to string) {
		if _, has := input[to]; has {
			return
		}
		if v, ok := input[from]; ok {
			input[to] = v
			delete(input, from)
		}
	}
	if name == "Read" || name == "Write" || name == "Edit" {
		rename("path", "file_path")
	}
	rename("oldString", "old_string")
	rename("newString", "new_string")
	return Msg{"type": "tool_use", "id": b["id"], "name": name, "input": input}
}

// piSessionLine turns one line of a pi session file into a Claude-format transcript line, or "" when it has none.
func piSessionLine(raw, cwd string) string {
	e := dlgParse(raw)
	m := dlgMessage(e)
	if e.Str("type") != "message" || m == nil {
		return ""
	}
	ts := e.Str("timestamp")
	if ts == "" {
		ts = m.Str("timestamp")
	}
	if n := m.Int("timestamp"); ts == "" && n > 0 {
		ts = isoMs(int64(n))
	}
	blocks, _ := m["content"].([]any)
	if s, ok := m["content"].(string); ok {
		blocks = []any{map[string]any{"type": "text", "text": s}}
	}
	var texts []string
	content := []Msg{}
	for _, x := range blocks {
		b, _ := x.(map[string]any)
		block := Msg(b)
		switch typ, text, thinking := block.Str("type"), block.Str("text"), block.Str("thinking"); {
		case typ == "text":
			texts = append(texts, text)
			if strings.TrimSpace(text) != "" {
				content = append(content, Msg{"type": "text", "text": text})
			}
		case m.Str("role") == "toolResult":
			texts = append(texts, "["+typ+"]")
		case typ == "thinking" && strings.TrimSpace(thinking) != "":
			content = append(content, Msg{"type": "thinking", "thinking": thinking})
		case typ == "toolCall":
			content = append(content, piToolUse(block))
		}
	}
	text := strings.Join(texts, "\n")
	switch m.Str("role") {
	case "user":
		if strings.TrimSpace(text) == "" {
			return ""
		}
		return dlgLine(cwd, "user", Msg{"role": "user", "content": text}, ts)
	case "toolResult":
		return dlgLine(cwd, "user", Msg{"role": "user", "content": []Msg{{"type": "tool_result", "tool_use_id": m["toolCallId"],
			"content": ssHead(text, 8000), "is_error": truthyVal(m["isError"])}}}, ts)
	case "assistant":
		if err := m.Str("errorMessage"); m.Str("stopReason") == "error" && err != "" {
			content = append(content, Msg{"type": "text", "text": "Error: " + err})
		}
		if len(content) == 0 {
			return ""
		}
		msg := Msg{"role": "assistant", "content": content}
		if model := m.Str("model"); model != "" {
			msg["model"] = model
		}
		if u, ok := m["usage"].(map[string]any); ok {
			n := Msg(u).Int
			msg["usage"] = Msg{"input_tokens": n("input"), "cache_read_input_tokens": n("cacheRead"), "cache_creation_input_tokens": n("cacheWrite"), "output_tokens": n("output")}
		}
		return dlgLine(cwd, "assistant", msg, ts)
	}
	return ""
}

// newestJSONL is the newest .jsonl file in dir and its subfolders, but not a pi subagent file (<chat>/<agent>.jsonl next
// to <chat>.jsonl).
func newestJSONL(dir string) string {
	best, bestAt := "", time.Time{}
	for _, pattern := range []string{"*.jsonl", "*/*.jsonl"} {
		files, _ := filepath.Glob(filepath.Join(dir, pattern))
		for _, f := range files {
			fi, err := os.Stat(f)
			if err != nil || fi.IsDir() || pathExists(filepath.Dir(f)+".jsonl") {
				continue
			}
			if best == "" || fi.ModTime().After(bestAt) {
				best, bestAt = f, fi.ModTime()
			}
		}
	}
	return best
}

// ---- the run

type dlgOutcome struct {
	code       int
	reply, err string
}

type dlgRun struct {
	o            dlgOpts
	kind, source string
	log          string
	pid          int
	stdin        *os.File
	stdinMu      sync.Mutex
	stopOnce     sync.Once
	quitOnce     sync.Once
	finished     chan struct{}
	done         chan dlgOutcome

	mu                            sync.Mutex // guards what follows
	meta                          Msg
	reply, live, liveLast, stderr string
	ended                         bool // the agent sent its last result; endErr is its error
	endErr                        string
	said                          bool     // the user wrote to it after its last result: the next result is the end
	earlier                       []string // the answers before the last one: a message in between must not cost the first
	working                       bool     // a turn runs
	turns                         int      // the turns that ended
	jobs                          streamJobs
	promptSeen                    bool
	tailFile                      string
	tailOff                       int64
	tailRest                      []byte // a read can end in the middle of a line
}

// startDelegate runs one agent in its own process group and writes its meta and transcript while it works. An agent that
// does not start is an outcome, not an error.
func startDelegate(o dlgOpts) (*dlgRun, error) {
	dir := filepath.Join(o.root, o.session)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	c, err := dlgCommand(&o, filepath.Join(dir, o.id+".run"), envMap())
	if err != nil {
		return nil, err
	}
	if c.source != "" {
		if err := os.MkdirAll(c.source, 0o700); err != nil {
			return nil, err
		}
	}
	role := o.role
	if role == "" {
		first, _, _ := strings.Cut(o.prompt, "\n")
		role = ssHead(first, 60)
	}
	orNil := func(s string) any {
		if s == "" {
			return nil
		}
		return s
	}
	model, effort := delegateModel(o.harness, o.model, o.effort)
	self := os.Getpid()
	_, selfStart := procStat(self)
	r := &dlgRun{o: o, kind: c.kind, source: c.source, log: filepath.Join(dir, o.id+".jsonl"),
		finished: make(chan struct{}), done: make(chan dlgOutcome, 1),
		meta: Msg{"id": o.id, "session": o.session, "harness": o.harness, "role": role,
			"head": dlgHead(o.prompt), "promptHash": dlgHash(o.prompt),
			"model": orNil(model), "effort": orNil(effort), "cwd": o.cwd,
			"done": false, "stopped": false, "waiting": nil, "error": nil, "startedAt": nowMs(), "endedAt": nil,
			"chat": nil, "pid": self, "runner": self, "runnerStart": selfStart, "result": "", "resultFile": nil}}
	dlgSave(o.root, o.session, r.meta)
	// The first bubble of the subagent screen is the task.
	r.append(dlgLine(o.cwd, "user", Msg{"role": "user", "content": o.prompt}, ""))

	cmd, out, errOut, err := r.spawn(c)
	if err != nil {
		r.meta["done"], r.meta["endedAt"], r.meta["error"] = true, nowMs(), err.Error()
		dlgSave(o.root, o.session, r.meta)
		r.done <- dlgOutcome{code: 1, err: err.Error()}
		return r, nil
	}
	r.pid = cmd.Process.Pid
	_, start := procStat(r.pid)
	r.meta["pid"], r.meta["pidStart"] = r.pid, start
	dlgSaveRun(o.root, o.session, r.meta)

	var readers sync.WaitGroup
	readers.Go(func() {
		for br := bufio.NewReader(out); ; {
			line, err := br.ReadString('\n')
			if line != "" {
				r.onLine(strings.TrimRight(line, "\r\n"))
			}
			if err != nil {
				return
			}
		}
	})
	readers.Go(func() { r.readStderr(errOut) })
	go r.feedInput()
	if r.source != "" {
		go func() {
			for tick := time.NewTicker(700 * time.Millisecond); ; {
				select {
				case <-r.finished:
					tick.Stop()
					return
				case <-tick.C:
					r.pull()
				}
			}
		}()
	}
	go func() {
		_ = cmd.Wait()
		// A child that the agent left behind keeps the output open: it ends with its group.
		if signalReaches(-r.pid) {
			killGroup(r.pid, o.grace)
		}
		readers.Wait()
		_ = out.Close()
		_ = errOut.Close()
		close(r.finished)
		_ = r.stdin.Close()
		r.finish(cmd.ProcessState)
	}()
	return r, nil
}

// spawn starts the agent. The pipes are ours, not those of exec.Cmd: Wait must not wait for a grandchild that holds them.
func (r *dlgRun) spawn(c *dlgCmd) (cmd *exec.Cmd, out, errOut *os.File, err error) {
	path, err := lookIn(c.bin, c.env["PATH"])
	if err != nil {
		return nil, nil, nil, err
	}
	var pipes [6]*os.File // the read and write ends of stdin, stdout, stderr
	for i := 0; i < 6 && err == nil; i += 2 {
		pipes[i], pipes[i+1], err = os.Pipe()
	}
	if err == nil {
		cmd = &exec.Cmd{Path: path, Args: append([]string{c.bin}, c.args...), Env: mapToEnvSlice(c.env), Dir: r.o.cwd,
			Stdin: pipes[0], Stdout: pipes[3], Stderr: pipes[5], SysProcAttr: &syscall.SysProcAttr{Setpgid: true}}
		err = cmd.Start()
	}
	for i, p := range pipes {
		if child := i == 0 || i == 3 || i == 5; p != nil && (child || err != nil) {
			_ = p.Close()
		}
	}
	r.stdin = pipes[1]
	return cmd, pipes[2], pipes[4], err
}

// stop ends the agent with its group, once. After its end the group id can belong to another process.
func (r *dlgRun) stop() {
	select {
	case <-r.finished:
		return
	default:
	}
	r.stopOnce.Do(func() {
		if r.pid > 0 {
			go killGroup(r.pid, r.o.grace)
		}
	})
}

func (r *dlgRun) write(s string) bool {
	r.stdinMu.Lock()
	defer r.stdinMu.Unlock()
	_, err := r.stdin.WriteString(s)
	return err == nil
}

// feedInput writes the prompt, then what the user types to the agent while it works.
func (r *dlgRun) feedInput() {
	r.write(dlgUserLine(strings.TrimSpace(r.o.prompt)))
	for tick := time.NewTicker(300 * time.Millisecond); ; {
		select {
		case <-r.finished:
			tick.Stop()
			return
		case <-tick.C:
		}
		for _, t := range dlgTakeSaid(r.o.root, r.o.session, r.o.id) {
			r.mu.Lock()
			r.said = true
			// The bridges write it into their transcript. The stream of Claude Code does not repeat it.
			if r.kind == "claude" {
				r.append(dlgLine(r.o.cwd, "user", Msg{"role": "user", "content": t}, ""))
			}
			r.mu.Unlock()
			r.write(dlgUserLine(t))
		}
	}
}

// readStderr keeps the last 4000 characters.
func (r *dlgRun) readStderr(f io.Reader) {
	buf := make([]byte, 4096)
	for {
		n, err := f.Read(buf)
		r.mu.Lock()
		r.stderr += string(buf[:n])
		if rs := []rune(r.stderr); len(rs) > 4000 {
			r.stderr = string(rs[len(rs)-4000:])
		}
		r.mu.Unlock()
		if err != nil {
			return
		}
	}
}

func (r *dlgRun) append(lines ...string) {
	if len(lines) == 0 {
		return
	}
	f, err := os.OpenFile(r.log, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		return
	}
	defer f.Close()
	_, _ = f.WriteString(strings.Join(lines, "\n") + "\n")
}

// setModel keeps what the agent says of its model; "" is not known. It needs mu.
func (r *dlgRun) setModel(model, effort string) {
	model, effort = delegateModel(r.o.harness, model, effort)
	for k, v := range map[string]string{"model": model, "effort": effort} {
		if v != "" && r.meta.Str(k) != v {
			r.meta[k] = v
			dlgSaveRun(r.o.root, r.o.session, r.meta)
		}
	}
}

// setChat keeps the chat id of the agent's own store as soon as it names it. It needs mu.
func (r *dlgRun) setChat(id string) {
	if id = strings.TrimSpace(id); id == "" || r.meta.Str("chat") == id {
		return
	}
	r.meta["chat"] = id
	dlgSaveRun(r.o.root, r.o.session, r.meta)
}

func (r *dlgRun) setWaiting(label string) {
	r.mu.Lock()
	same := r.meta.Str("waiting") == label
	if !same {
		r.meta["waiting"] = label
		dlgSaveRun(r.o.root, r.o.session, r.meta)
	}
	r.mu.Unlock()
	if !same && r.o.onWaiting != nil {
		r.o.onWaiting(label)
	}
}

func (r *dlgRun) clearWaiting() {
	r.mu.Lock()
	defer r.mu.Unlock()
	if truthyVal(r.meta["waiting"]) {
		r.meta["waiting"] = nil
		dlgSaveRun(r.o.root, r.o.session, r.meta)
	}
}

// tail gives the complete lines that the transcript of the bridge got since the last call. It needs mu.
func (r *dlgRun) tail() []string {
	file := newestJSONL(r.source)
	if file == "" {
		return nil
	}
	if file != r.tailFile {
		r.tailFile, r.tailOff, r.tailRest = file, 0, nil
		if r.kind == "pi" {
			r.setChat(filepath.Base(file))
		}
	}
	f, err := os.Open(file)
	if err != nil {
		return nil
	}
	defer f.Close()
	if _, err := f.Seek(r.tailOff, io.SeekStart); err != nil {
		return nil
	}
	b, _ := io.ReadAll(f)
	r.tailOff += int64(len(b))
	r.tailRest = append(r.tailRest, b...)
	end := bytes.LastIndexByte(r.tailRest, '\n')
	if end < 0 {
		return nil
	}
	text := string(r.tailRest[:end])
	r.tailRest = bytes.Clone(r.tailRest[end+1:])
	return strings.Split(text, "\n")
}

// pull reads what the bridge wrote to its transcript since the last call into the log.
func (r *dlgRun) pull() {
	if r.source == "" {
		return
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	var kept []string
	for _, raw := range r.tail() {
		if r.kind == "pi" {
			raw = piSessionLine(raw, r.o.cwd)
		}
		l := dlgParse(raw)
		m := dlgMessage(l)
		switch l.Str("type") {
		case "user":
			// The bridge writes the prompt into its transcript as well: the log has it already.
			if s, ok := m["content"].(string); ok && !r.promptSeen && strings.TrimSpace(s) == strings.TrimSpace(r.o.prompt) {
				r.promptSeen = true
				continue
			}
		case "assistant":
			if t := blocksText(m["content"]); t != "" {
				r.reply = t
			}
			r.setModel(m.Str("model"), "")
		default:
			continue
		}
		kept = append(kept, raw)
	}
	r.append(kept...)
}

// dlgWaitingLabel says what a permission question of the agent is about.
func dlgWaitingLabel(o Msg) string {
	q, _ := o["request"].(map[string]any)
	req := Msg(q)
	i, _ := req["input"].(map[string]any)
	input, tool := Msg(i), req.Str("tool_name")
	clip := func(s string) string {
		s, _, _ = strings.Cut(s, "\n")
		s = strings.TrimSpace(s)
		if c := ssHead(s, 80); c != s {
			return c + "…"
		}
		return s
	}
	what := input.Str("file_path")
	if what == "" {
		what = input.Str("path")
	}
	if c := input.Str("command"); tool == "Bash" && c != "" {
		what = c
	}
	switch {
	case tool != "" && what != "":
		return tool + ": " + clip(what)
	case tool != "":
		return tool
	case req.Str("subtype") != "":
		return req.Str("subtype")
	}
	return "permission prompt"
}

// resultError is the error of a result line, or "".
func resultError(o Msg) string {
	if !truthyVal(o["is_error"]) {
		return ""
	}
	if s := strings.TrimSpace(o.Str("result")); s != "" {
		return s
	}
	return "Error"
}

// onLine takes one stdout line of the agent.
func (r *dlgRun) onLine(line string) {
	o := dlgParse(line)
	r.mu.Lock()
	if o != nil {
		r.jobs.feed(o, time.Now())
		r.working = r.working || dlgTurnBegan(o)
	}
	r.mu.Unlock()
	if o == nil {
		return
	}
	typ := o.Str("type")
	if r.kind == "claude" {
		r.onClaudeLine(o, typ, strings.TrimSpace(line))
		return
	}
	if typ == "control_request" {
		// A question of the agent (a pi extension dialog, a permission): no one is there to answer it.
		denied := false
		if id := o["request_id"]; id != nil {
			b, _ := json.Marshal(Msg{"type": "control_response", "response": Msg{"request_id": id, "response": Msg{"behavior": "deny", "message": "A delegate cannot ask the user."}}})
			denied = r.write(string(b) + "\n")
		}
		if !denied {
			r.setWaiting(dlgWaitingLabel(o))
		}
		return
	}
	if slices.Contains([]string{"stream_event", "assistant", "user", "result"}, typ) {
		r.clearWaiting()
	}
	r.mu.Lock()
	switch typ {
	case "system":
		r.setModel(o.Str("model"), o.Str("effort"))
		r.setChat(o.Str("session_id"))
	case "stream_event":
		// The live text: the reply when the transcript has none (pi writes its session file on its own schedule).
		e, _ := o["event"].(map[string]any)
		if Msg(e).Str("type") == "content_block_start" {
			if strings.TrimSpace(r.live) != "" {
				r.liveLast = r.live
			}
			r.live = ""
		}
		if d, _ := e["delta"].(map[string]any); Msg(d).Str("type") == "text_delta" {
			r.live += Msg(d).Str("text")
		}
	}
	r.mu.Unlock()
	if typ == "result" {
		r.turnEnded(resultError(o))
	}
}

func (r *dlgRun) onClaudeLine(o Msg, typ, raw string) {
	switch typ {
	case "control_request":
		r.setWaiting(dlgWaitingLabel(o))
	case "assistant", "user":
		r.clearWaiting()
		m := dlgMessage(o)
		r.mu.Lock()
		r.setModel(m.Str("model"), "")
		if t := blocksText(m["content"]); typ == "assistant" && t != "" {
			r.reply = t
		}
		r.append(raw)
		r.mu.Unlock()
	case "system":
		if o.Str("subtype") == "init" {
			r.mu.Lock()
			r.setModel(o.Str("model"), "")
			r.setChat(o.Str("session_id"))
			r.mu.Unlock()
		}
	case "result":
		if sid := o.Str("session_id"); sid != "" {
			r.mu.Lock()
			if r.meta.Str("chat") == "" {
				r.setChat(sid)
			}
			r.mu.Unlock()
		}
		if t := strings.TrimSpace(o.Str("result")); t != "" {
			r.clearWaiting()
			r.mu.Lock()
			r.reply = t
			r.mu.Unlock()
		}
		r.turnEnded(resultError(o))
	}
}

// dlgTurnBegan: Claude Code starts each turn with an init, before it asks its API; a bridge with message_start. An answer of
// the main agent counts too. All other lines can come between two turns.
func dlgTurnBegan(o Msg) bool {
	switch o.Str("type") {
	case "system":
		return o.Str("subtype") == "init"
	case "stream_event":
		return mapOf(o["event"])["type"] == "message_start" && o.Str("parent_tool_use_id") == ""
	case "assistant":
		return o.Str("parent_tool_use_id") == ""
	}
	return false
}

// turnEnded: the agent sent the result of a turn. The run ends, unless something of the agent still works in the background,
// or the user wrote to it in that turn: then the answer can still come.
func (r *dlgRun) turnEnded(err string) {
	r.pull()
	r.mu.Lock()
	if last := strings.TrimSpace(cmp.Or(r.reply, r.live)); err == "" && limitReply(last, time.Now()) {
		err = last
	}
	r.turns++
	r.working = false
	turn, said, open := r.turns, r.said, err == "" && r.jobs.open()
	if r.said = false; said {
		if answer := cmp.Or(r.reply, strings.TrimSpace(r.live)); answer != "" {
			r.earlier = append(r.earlier, answer)
		}
	}
	r.mu.Unlock()
	if said || open {
		go r.waitMore(turn, open, err)
	} else {
		r.end(err)
	}
}

// waitMore waits after a turn for what the agent left running (left), and for the turn that follows it or a message of the user. The
// result of that turn decides again. Claude Code goes on by itself when its work in the background ends. A bridge starts no
// turn for it, so the agent gets a message.
func (r *dlgRun) waitMore(turn int, left bool, err string) {
	tick := time.NewTicker(200 * time.Millisecond)
	defer tick.Stop()
	limit, over := time.Now().Add(dlgLeftWait), time.Time{}
	for {
		select {
		case <-r.finished:
			return
		case <-tick.C:
		}
		r.mu.Lock()
		next, open, working, said := r.turns != turn || r.ended, err == "" && r.jobs.open(), r.working, r.said
		tell := !next && left && !open && r.kind != "claude"
		r.said = said || tell && working // the turn that runs is not the answer to the message
		r.mu.Unlock()
		late := time.Now().After(limit)
		switch {
		case next:
			return
		case tell:
			r.write(dlgUserLine(dlgLeftDone))
			return
		case working:
			over = time.Time{}
		case open:
			if over = (time.Time{}); late {
				r.end(fmt.Sprintf("Stopped: something it left running in the background did not end in %d minutes", int(dlgLeftWait.Minutes())))
				r.stop()
				return
			}
		case over.IsZero():
			over = time.Now()
		case time.Since(over) > dlgSaidWait && (!said || late):
			r.end(err)
			return
		}
	}
}

func (r *dlgRun) end(err string) {
	r.mu.Lock()
	if r.ended {
		r.mu.Unlock()
		return
	}
	// Claude Code says the rest with its exit code.
	if r.kind != "claude" || err != "" {
		r.ended, r.endErr = true, err
	}
	r.mu.Unlock()
	if r.kind == "claude" {
		_ = r.stdin.Close() // the end of its input ends it
		r.quitOnce.Do(func() { go r.quit() })
		return
	}
	r.pull()
	r.stop() // the bridge and the agent end with their group
}

// quit stops a Claude Code that does not end after the end of its input. A turn that began just before may still finish.
func (r *dlgRun) quit() {
	tick := time.NewTicker(200 * time.Millisecond)
	defer tick.Stop()
	for quiet := time.Now(); time.Since(quiet) < dlgQuitWait; {
		select {
		case <-r.finished:
			return
		case <-tick.C:
		}
		r.mu.Lock()
		if !r.ended && (r.working || r.jobs.open()) {
			quiet = time.Now()
		}
		r.mu.Unlock()
	}
	r.mu.Lock()
	r.ended = true // it has given its answer: the signal is no error of it
	r.mu.Unlock()
	r.stop()
}

func signalName(s syscall.Signal) string {
	switch s {
	case syscall.SIGHUP:
		return "SIGHUP"
	case syscall.SIGINT:
		return "SIGINT"
	case syscall.SIGKILL:
		return "SIGKILL"
	case syscall.SIGTERM:
		return "SIGTERM"
	}
	return fmt.Sprintf("SIG%d", int(s))
}

// finish writes the end of the run.
func (r *dlgRun) finish(ps *os.ProcessState) {
	r.pull()
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.reply == "" {
		if r.reply = strings.TrimSpace(r.live); r.reply == "" {
			r.reply = strings.TrimSpace(r.liveLast)
		}
	}
	last := r.reply
	answers := slices.DeleteFunc(r.earlier, func(a string) bool { return a == last })
	reply := strings.TrimSpace(strings.Join(append(answers, last), "\n\n"))

	exit, fail := ps.ExitCode(), ""
	if r.ended {
		fail = r.endErr
	} else if r.kind != "claude" || exit != 0 {
		lines := strings.Split(strings.TrimSpace(r.stderr), "\n")
		if ws, ok := ps.Sys().(syscall.WaitStatus); ok && ws.Signaled() {
			fail = "Killed (" + signalName(ws.Signal()) + ")"
		} else if fail = lines[len(lines)-1]; fail == "" {
			fail = fmt.Sprintf("Exit %d", exit)
		}
	}
	root, session, id := r.o.root, r.o.session, r.o.id
	defer dlgLock(root, session, id)()
	// A stop wrote its own reason first: keep it. Only a stop counts: another reader can take a run that ends for a dead one.
	disk := dlgRead(dlgMetaPath(root, session, id))
	r.meta["endedAt"] = nowMs()
	if truthyVal(disk["stopped"]) {
		r.meta["stopped"] = true
		if e := disk.Str("error"); e != "" {
			fail = e
		}
		if truthyVal(disk["endedAt"]) {
			r.meta["endedAt"] = disk["endedAt"]
		}
	}
	r.meta["done"], r.meta["waiting"], r.meta["error"], r.meta["resultFile"] = true, nil, nil, nil
	if fail != "" {
		r.meta["error"] = fail
	}
	r.meta["result"] = ssHead(reply, 4000)
	if file := filepath.Join(root, session, id+".result.txt"); reply != "" && writeAtomicFile(file, []byte(reply), 0o600) == nil {
		r.meta["resultFile"] = file
	}
	dlgSave(root, session, r.meta)
	code := 0
	if fail != "" {
		code = 1
		if r.kind == "claude" && exit > 0 {
			code = exit
		}
	}
	r.ended = true // a late timer of turnEnded must not signal a group id that can belong to another process now
	r.done <- dlgOutcome{code: code, reply: reply, err: fail}
}

// ---- mtty-delegate: the command

func dlgUsage(code int) int {
	fmt.Fprintf(os.Stderr, "Usage:\n  mtty-delegate <harness> [--role \"Title\"] [--model M] [--effort E] [--account NAME] [--cwd DIR] [--subagents] [--bg] <prompt>\n  mtty-delegate accounts\n  mtty-delegate list [--all]\n  mtty-delegate status <id>\n  mtty-delegate result <id>\n  mtty-delegate wait <id> [--timeout S]\n  mtty-delegate send <id> <message>\n  mtty-delegate stop <id>\nHarnesses: %s\n", strings.Join(dlgHarnesses, ", "))
	return code
}

type dlgArgs struct {
	harness, role, model, effort, account, cwd, prompt string
	bg, subagents, help                                bool
}

// parseDlgArgs: a flag with no value stays in the prompt. After "--" all is the prompt.
func parseDlgArgs(argv []string) dlgArgs {
	var o dlgArgs
	cwd := "."
	flags := map[string]*string{"--role": &o.role, "--model": &o.model, "--effort": &o.effort, "--account": &o.account, "--cwd": &cwd}
	var rest []string
	for i := 0; i < len(argv); i++ {
		a := argv[i]
		name, val, eq := strings.Cut(a, "=")
		flag := flags[name]
		switch {
		case a == "--" && o.harness != "":
			rest = append(rest, argv[i+1:]...)
			i = len(argv)
		case a == "-h" || a == "--help":
			return dlgArgs{help: true}
		case a == "--bg":
			o.bg = true
		case a == "--subagents":
			o.subagents = true
		case flag != nil && eq:
			*flag = val
		case flag != nil && i+1 < len(argv):
			i++
			*flag = argv[i]
		case o.harness == "" && a != "" && !strings.HasPrefix(a, "-"):
			o.harness = strings.ToLower(a)
		default:
			rest = append(rest, a)
		}
	}
	o.prompt = strings.TrimSpace(strings.Join(rest, " "))
	if abs, err := filepath.Abs(cwd); err == nil {
		cwd = abs
	}
	o.cwd = cwd
	return o
}

func printText(text string) {
	if text != "" && !strings.HasSuffix(text, "\n") {
		text += "\n"
	}
	fmt.Print(text)
}

func dlgSubcommand(sub string, rest []string, session, root string) int {
	if slices.Contains(rest, "-h") || slices.Contains(rest, "--help") {
		return dlgUsage(0)
	}
	if sub == "list" {
		if slices.Contains(rest, "--all") {
			session = ""
		}
		list := dlgList(root, session)
		if len(list) == 0 {
			fmt.Println("No delegates.")
		}
		for _, m := range list {
			fmt.Println(dlgListRow(m))
		}
		return 0
	}
	id := ""
	var deadline time.Time
	for i := 0; i < len(rest); i++ {
		val, ok := strings.CutPrefix(rest[i], "--timeout=")
		if sub == "wait" && rest[i] == "--timeout" && i+1 < len(rest) {
			i++
			val, ok = rest[i], true
		}
		switch {
		case sub == "wait" && ok:
			secs, err := strconv.ParseUint(val, 10, 32)
			if err != nil {
				fmt.Fprintf(os.Stderr, "mtty-delegate: invalid --timeout: %s\n", val)
				return 2
			}
			deadline = time.Now().Add(time.Duration(secs) * time.Second)
		case id == "" && !strings.HasPrefix(rest[i], "-"):
			id = rest[i]
		}
	}
	if id == "" {
		return dlgUsage(2)
	}
	for {
		dir, m := dlgFind(root, session, id)
		if m == nil {
			fmt.Fprintf(os.Stderr, "mtty-delegate: delegate not found: %s\n", id)
			return 1
		}
		switch sub {
		case "status":
			fmt.Println(dlgStatusLine(m))
			return 0
		case "result":
			printText(dlgResult(root, dir, m))
			return 0
		case "stop":
			dlgStop(root, dir, id, 2*time.Second)
			fmt.Printf("Stopped %s\n", id)
			return 0
		}
		if truthyVal(m["done"]) {
			printText(dlgResult(root, dir, m))
			if dlgState(m) == "ok" {
				return 0
			}
			return 1
		}
		if !deadline.IsZero() && !time.Now().Before(deadline) {
			fmt.Fprintf(os.Stderr, "mtty-delegate: timed out waiting for %s\n", id)
			return 1
		}
		time.Sleep(250 * time.Millisecond)
	}
}

// A helper may ask a helper, and that one works alone. More levels, or more helpers of one chat at once, are a loop that
// burns the plan of the user. The name of the variable must not start with MTTY_DELEGATE_: a helper does not take those over.
const (
	dlgMaxDepth   = 2
	dlgMaxRunning = 8
	dlgDepthEnv   = "MTTY_HELPER_DEPTH"
)

// dlgTooMany says why no helper may start now, or "".
func dlgTooMany(depth, running int) string {
	if depth >= dlgMaxDepth {
		return "a helper of a helper cannot ask another one. Do this part yourself."
	}
	if running >= dlgMaxRunning {
		return fmt.Sprintf("%d helpers of this chat work already. Wait for one of them (mtty-delegate list), or do this part yourself.", running)
	}
	return ""
}

// dlgNotify tells the local mttyd, when it runs. It never fails the delegate.
func dlgNotify(msg Msg) {
	tok, err := readMttydToken()
	if err != nil {
		return
	}
	conn, err := connectMttyd(tok)
	if err != nil {
		return
	}
	_ = conn.WriteJSON(msg)
	// Read until mttyd answers the goodbye: a close with unread bytes can drop the message.
	defer closeLink(conn)
	_ = conn.WriteMessage(websocket.CloseMessage, nil)
	_ = conn.SetReadDeadline(time.Now().Add(time.Second))
	for err == nil {
		_, _, err = conn.ReadMessage()
	}
}

// dlgSend gives a running helper one more message, through mttyd. The words after the id are the message, also when they look like flags.
func dlgSend(args []string, session string) int {
	if len(args) > 0 && (args[0] == "-h" || args[0] == "--help") {
		return dlgUsage(0)
	}
	if len(args) < 2 || strings.TrimSpace(strings.Join(args[1:], " ")) == "" {
		return dlgUsage(2)
	}
	id := args[0]
	conn, code := dialLocalMttyd("mtty-delegate")
	if conn == nil {
		return code
	}
	defer closeLink(conn)
	_ = conn.WriteJSON(Msg{"t": "delegate-send", "session": session, "id": id, "text": strings.Join(args[1:], " ")})
	_ = conn.SetReadDeadline(time.Now().Add(20 * time.Second))
	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			fmt.Fprintln(os.Stderr, "mtty-delegate: no answer from mttyd")
			return 3
		}
		// mttyd also broadcasts errors of other chats: only an answer with this id counts.
		var m Msg
		if json.Unmarshal(data, &m) != nil || m.Str("id") != id {
			continue
		}
		switch m.Str("t") {
		case "delegate-sent":
			fmt.Printf("Sent to %s\n", id)
			return 0
		case "error":
			fmt.Fprintf(os.Stderr, "mtty-delegate: %s\n", m.Str("error"))
			return 1
		}
	}
}

// dlgAccounts prints the accounts and their limits, as the tool delegate gives them.
func dlgAccounts() int {
	var a struct {
		Error  struct{ Message string }
		Result struct {
			Content []struct{ Text string }
			IsError bool
		}
	}
	b, _ := json.Marshal(stdioMCP([]byte(`{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"delegate","arguments":{"action":"accounts"}}}`)))
	_ = json.Unmarshal(b, &a)
	if len(a.Result.Content) == 0 || a.Result.IsError {
		why := cmp.Or(a.Error.Message, "no answer from mttyd")
		if len(a.Result.Content) > 0 {
			why = a.Result.Content[0].Text
		}
		fmt.Fprintf(os.Stderr, "mtty-delegate: %s\n", why)
		return 1
	}
	printText(a.Result.Content[0].Text)
	return 0
}

// dlgBackground starts a detached copy of this command and prints the marker as soon as its meta is there: a `wait <id>`
// right after must find the run.
func dlgBackground(o dlgArgs, session string) int {
	fail := func(err error) int {
		fmt.Fprintf(os.Stderr, "mtty-delegate: %v\n", err)
		return 1
	}
	exe, err := os.Executable()
	if err != nil {
		return fail(err)
	}
	args := []string{"delegate", o.harness, "--cwd", o.cwd}
	for _, f := range [][2]string{{"--role", o.role}, {"--model", o.model}, {"--effort", o.effort}, {"--account", o.account}} {
		if f[1] != "" {
			args = append(args, f[0], f[1])
		}
	}
	if o.subagents {
		args = append(args, "--subagents")
	}
	id := newDelegateID()
	c := exec.Command(exe, append(args, "--", o.prompt)...)
	c.Dir = o.cwd
	c.Env = append(os.Environ(), "MTTY_DELEGATE_ID="+id, "MTTY_SESSION="+session, "MTTY_DELEGATE_BG=1")
	c.SysProcAttr = &syscall.SysProcAttr{Setsid: true}
	// Why it did not start. A file with no name: the run writes on when this process is gone.
	why, err := os.CreateTemp("", "mtty-delegate-")
	if err != nil {
		return fail(err)
	}
	defer why.Close()
	_ = os.Remove(why.Name())
	c.Stderr = why
	if err := c.Start(); err != nil {
		return fail(err)
	}
	gone := make(chan struct{})
	go func() {
		_ = c.Wait()
		close(gone)
	}()
	ended := false
	for end := time.Now().Add(5 * time.Second); !pathExists(dlgMetaPath(delegatesDir(), session, id)) && time.Now().Before(end); {
		if ended {
			if _, err := io.Copy(os.Stderr, io.NewSectionReader(why, 0, 64<<10)); err != nil {
				return fail(err)
			}
			return 1
		}
		select {
		case <-gone:
			ended = true // look once more: a short run can be over
		case <-time.After(50 * time.Millisecond):
		}
	}
	fmt.Printf("[mtty-delegate:%s:%s] Started in background (pid %d)\n", id, o.harness, c.Process.Pid)
	return 0
}

func runDelegate(args []string) int {
	root, chat := delegatesDir(), os.Getenv("MTTY_SESSION")
	if len(args) > 0 && args[0] == "send" {
		return dlgSend(args[1:], chat)
	}
	if len(args) == 1 && args[0] == "accounts" {
		return dlgAccounts()
	}
	if len(args) > 0 && slices.Contains([]string{"list", "status", "result", "wait", "stop"}, args[0]) {
		return dlgSubcommand(args[0], args[1:], chat, root)
	}
	o := parseDlgArgs(args)
	if o.help {
		return dlgUsage(0)
	}
	if o.prompt == "" {
		// A terminal (or /dev/null) has no prompt for us.
		if fi, err := os.Stdin.Stat(); err == nil && fi.Mode()&os.ModeCharDevice == 0 {
			b, _ := io.ReadAll(os.Stdin)
			o.prompt = strings.TrimSpace(string(b))
		}
	}
	if !slices.Contains(dlgHarnesses, o.harness) || o.prompt == "" {
		return dlgUsage(2)
	}
	depth, _ := strconv.Atoi(os.Getenv(dlgDepthEnv))
	isBG := os.Getenv("MTTY_DELEGATE_BG") == "1"
	// The copy of a --bg run has its place already.
	if !isBG {
		if worksAlone() {
			fmt.Fprintf(os.Stderr, "mtty-delegate: %s\n", dlgNoSubagentsText)
			return 1
		}
		running := 0
		if chat != "" {
			for _, m := range dlgList(root, chat) {
				if !truthyVal(m["done"]) {
					running++
				}
			}
		}
		if why := dlgTooMany(depth, running); why != "" {
			fmt.Fprintf(os.Stderr, "mtty-delegate: %s\n", why)
			return 1
		}
	}
	session := chat
	if session == "" {
		session = "standalone"
	}
	if o.bg {
		return dlgBackground(o, session)
	}

	id := os.Getenv("MTTY_DELEGATE_ID")
	if id == "" {
		id = newDelegateID()
	}
	ro := dlgOpts{session: session, id: id, harness: o.harness, prompt: o.prompt, role: o.role, model: o.model, effort: o.effort,
		account: o.account, cwd: o.cwd, root: root, subagents: o.subagents, grace: 2 * time.Second}
	if isBG {
		ro.onWaiting = func(w string) {
			dlgNotify(Msg{"t": "delegate-notify", "event": "waiting", "id": id, "session": session, "waiting": w})
		}
	}
	_ = os.Setenv(dlgDepthEnv, strconv.Itoa(depth+1))
	// The agent has its own process group, so a signal to this process does not reach it: pass it on.
	signals := make(chan os.Signal, 3)
	signal.Notify(signals, syscall.SIGTERM, syscall.SIGINT, syscall.SIGHUP)
	run, err := startDelegate(ro)
	if err != nil {
		fmt.Fprintf(os.Stderr, "mtty-delegate: %v\n", err)
		return 1
	}
	parent, stopped := os.Getppid(), false
	check := time.NewTicker(2 * time.Second)
	defer check.Stop()
	var out dlgOutcome
	for running := true; running; {
		select {
		case out = <-run.done:
			running = false
		case s := <-signals:
			// The next one of the same kind ends this process.
			signal.Reset(s)
			stopped = true
			run.stop()
		case <-check.C:
			// A foreground run belongs to its caller (mttyd, or the shell tool of an agent): it ends when the caller is gone.
			if !isBG && os.Getppid() != parent {
				stopped = true
				run.stop()
			}
		}
	}
	if isBG && session != "standalone" {
		// The chat was told to wait for this note. It goes again until mttyd wrote `noted`: a restart of mttyd, or a chat
		// that could not take it, must not lose it.
		for end := time.Now().Add(10 * time.Minute); time.Now().Before(end); {
			dlgNotify(Msg{"t": "delegate-notify", "event": "finished", "id": id, "session": session})
			time.Sleep(3 * time.Second)
			if _, m := dlgFind(root, session, id); m == nil || truthyVal(m["noted"]) {
				break
			}
		}
	}
	body := "Done"
	if out.reply != "" {
		body = out.reply
	} else if out.err != "" {
		body = "Error: " + out.err
	}
	fmt.Printf("[mtty-delegate:%s:%s]\n%s\n", id, o.harness, body)
	if stopped && out.err == "" {
		return 143
	}
	return out.code
}
