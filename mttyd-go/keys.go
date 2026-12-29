package main

import (
	"bufio"
	"cmp"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/spizganed/agentADB/pp"
)

// Keys: the app holds them (keys/KeyDesk.kt). mttyd passes on questions, and sees names, public keys, signatures and paths, never a
// secret, except the keys of own providers (providerkeys.go) and what the page of a PC sends or may see (keyspc.go). Nothing here writes a name, a path or an answer to a log.

const (
	keyAsksMax    = 16
	sshAgentMax   = 256 << 10 // the limit of OpenSSH for one message
	sshAgentConns = 32
	sshAgentIdle  = 10 * time.Minute
	keyWordsMax   = 12
	keyRunHint    = "Keys are used without reading them: mtty-key run <name> -- <command>. The command gets the variables of the key."
)

// A list asks nobody. All else can wait for the user, who has 5 minutes.
var keyListWait, keyUserWait = 5 * time.Second, 310 * time.Second

// ---- questions to the app

type keyWaiter struct {
	apps   []*Client // only these may answer
	answer chan Msg  // has room for the answer, and before it for the word of a PC that the user must confirm
	tag    string    // of a question of a PC (keyspc.go): random, and the answer repeats it
}

var (
	keyMu      sync.Mutex
	keySeq     int
	keyWaiters = map[int]*keyWaiter{}
)

// askKey sends a `key-ask` to the app and waits for its `key-answer`: {ok, error?, ...}.
func (h *Hub) askKey(ctx context.Context, ask Msg) Msg {
	wait := keyUserWait
	if what := ask.Str("what"); what == "list" || what == "ssh-list" {
		wait = keyListWait
	}
	return h.askKeyApp(ctx, ask, wait, nil)
}

// askKeyApp is askKey with its time. confirm: the question is of a PC, and confirm runs when the app waits for the user.
func (h *Hub) askKeyApp(ctx context.Context, ask Msg, wait time.Duration, confirm func()) Msg {
	apps := h.clientList(func(c *Client) bool { return c.isApp })
	if len(apps) == 0 {
		return toolFail(apiNoAnswer)
	}
	w := &keyWaiter{apps: apps, answer: make(chan Msg, 2)}
	if confirm != nil {
		w.tag = webRandHex(16)
	}
	keyMu.Lock()
	ofPCs := 0
	for _, o := range keyWaiters {
		if o.tag != "" {
			ofPCs++
		}
	}
	if len(keyWaiters) >= keyAsksMax || confirm != nil && ofPCs >= keyPCAsksMax {
		keyMu.Unlock()
		return toolFail("Too many requests for keys wait.")
	}
	keySeq++
	req := keySeq
	keyWaiters[req] = w
	keyMu.Unlock()
	defer func() {
		keyMu.Lock()
		delete(keyWaiters, req)
		keyMu.Unlock()
	}()

	out := Msg{"t": "key-ask", "req": req}
	for k, v := range ask {
		out[k] = v
	}
	if confirm != nil {
		out["tag"] = w.tag
	}
	for _, c := range apps {
		_ = c.SendJSON(out)
	}
	late := time.NewTimer(wait)
	defer late.Stop()
	why := apiNoAnswer
	for open := true; open; {
		select {
		case r := <-w.answer:
			if confirm != nil && isTruthy(r["wait"]) {
				confirm()
				continue
			}
			return r
		case <-late.C:
		case <-ctx.Done():
			why = "The call was cancelled"
		}
		open = false
	}
	if confirm != nil { // its card on the phone goes
		for _, c := range apps {
			_ = c.SendJSON(Msg{"t": "key-ask", "what": "pc-gone", "gone": req, "tag": w.tag})
		}
	}
	return toolFail(why)
}

// keyAnswer takes a `key-answer`, only from a link that got the question.
func keyAnswer(c *Client, m Msg) {
	keyMu.Lock()
	defer keyMu.Unlock()
	if w := keyWaiters[m.Int("req")]; w != nil && slices.Contains(w.apps, c) && w.tag == m.Str("tag") {
		select {
		case w.answer <- m:
		default:
		}
	}
}

// dropKeyAsks ends the questions that only this link could answer.
func dropKeyAsks(c *Client) {
	keyMu.Lock()
	defer keyMu.Unlock()
	for _, w := range keyWaiters {
		if w.apps = slices.DeleteFunc(slices.Clone(w.apps), func(o *Client) bool { return o == c }); len(w.apps) == 0 {
			select {
			case w.answer <- toolFail(apiNoAnswer):
			default:
			}
		}
	}
}

// keyCall runs list, ask, run or git: {ok, text?, path?, error?}. ask has what, name, names, command, why, fields, host, from and
// session. path (run, git) is the file with the values: only mtty-key and the helper of git get it, never a tool of an agent.
func (h *Hub) keyCall(ctx context.Context, ask Msg) Msg {
	what, name := ask.Str("what"), strings.TrimSpace(ask.Str("name"))
	out := Msg{"what": what, "from": ssHead(ask.Str("from"), 40), "session": ask.Str("session")}
	switch what {
	case "list":
	case "ask":
		if name == "" {
			return toolFail("Give a name for the key")
		}
		out["name"], out["why"], out["fields"] = ssHead(name, 100), ssHead(ask.Str("why"), 300), keyWords(ask["fields"], 60)
	case "run":
		names := keyWords(ask["names"], 100)
		if len(names) == 0 {
			return toolFail("Give the name of a key")
		}
		out["names"], out["command"] = names, keyCommand(ask.Str("command"))
		if isTruthy(ask["direct"]) {
			out["direct"] = true
		}
	case "git":
		if !keyHostRe.MatchString(ask.Str("host")) {
			return toolFail("Not the name of a host")
		}
		out["host"] = strings.ToLower(ask.Str("host"))
	default:
		return toolFail(keyRunHint)
	}
	r := h.askKey(ctx, out)
	switch {
	case !isTruthy(r["ok"]):
		return toolFail(cmp.Or(ssJStr(r["error"]), "The key could not be used."))
	case what == "list":
		return Msg{"ok": true, "text": keyLines(listOf(r["keys"]))}
	case what == "ask":
		saved := cmp.Or(r.Str("name"), name)
		word := saved
		if !shPlainRe.MatchString(word) {
			word = shellQuote(word)
		}
		return Msg{"ok": true, "text": "Saved as " + saved + ". Use it: mtty-key run " + word + " -- <command>"}
	}
	return Msg{"ok": true, "path": r.Str("path")}
}

// keyWords cleans a list of names or labels.
func keyWords(v any, most int) []string {
	out := []string{}
	for _, w := range strList(v) {
		if w = strings.TrimSpace(w); w != "" && len(out) < keyWordsMax {
			out = append(out, ssHead(w, most))
		}
	}
	return out
}

// keyCommand cuts a command for the card, and shows the cut.
func keyCommand(s string) string {
	if r := []rune(s); len(r) > 500 {
		return string(r[:499]) + "…"
	}
	return s
}

// keyLines is the list for an agent: names, services and fields.
func keyLines(keys []any) string {
	lines := []string{}
	for _, x := range keys {
		k := Msg(mapOf(x))
		parts := []string{k.Str("name")}
		if s := k.Str("service"); s != "" {
			parts = append(parts, s)
		}
		if isTruthy(k["ssh"]) {
			parts = append(parts, "SSH key: ssh and git use it by themselves")
		}
		fields := []string{}
		for _, y := range listOf(k["fields"]) {
			f := Msg(mapOf(y))
			text := f.Str("label")
			if v := f.Str("var"); v != "" && v != text {
				text = strings.TrimSpace(text + " (" + v + ")")
			}
			if isTruthy(f["file"]) {
				text += " [file]"
			}
			fields = append(fields, text)
		}
		if len(fields) > 0 {
			parts = append(parts, strings.Join(fields, ", "))
		}
		if isTruthy(k["ask"]) {
			parts = append(parts, "asks the user each time")
		}
		lines = append(lines, strings.Join(parts, " - "))
	}
	if len(lines) == 0 {
		return "No keys. Ask for one with ask_secret (mtty-key ask <name> <why>)."
	}
	return strings.Join(append(lines, keyRunHint), "\n")
}

// linkContext ends when the link closes: nobody waits then.
func linkContext(c *Client) (context.Context, context.CancelFunc) {
	ctx, cancel := context.WithCancel(context.Background())
	go func() {
		for ctx.Err() == nil && !c.isClosed() {
			time.Sleep(time.Second)
		}
		cancel()
	}()
	return ctx, cancel
}

// handleKeysMsg handles `key` (mtty-key, or a PC), `key-answer` (the app) and `keys-scan`.
func (h *Hub) handleKeysMsg(c *Client, t string, m Msg) {
	switch t {
	case "key-answer":
		if keys, ok := m["providers"].(map[string]any); ok && c.isApp {
			h.takeProviderKeys(keys)
			return
		}
		if c.isApp && isTruthy(m["news"]) {
			h.tellKeyNews()
			return
		}
		keyAnswer(c, m)
	case "keys-scan":
		h.spawn("keys scan", func() { _ = c.SendJSON(h.scanKeys()) })
	case "key":
		if c.isPC { // never a command of mtty-key: its answer has the path of a value
			h.spawn("key of a PC", func() { h.pcKey(c, m) })
			return
		}
		session := m.Str("session")
		if !safeSessionName(session) {
			session = ""
		}
		m["session"] = session
		h.spawn("key", func() {
			ctx, cancel := linkContext(c)
			defer cancel()
			_ = c.SendJSON(ssRetype(h.keyCall(ctx, m), "key-res"))
		})
	}
}

// askDaemon sends a `key` of a command to mttyd. The code is 0 for a good answer; why has the text of an error.
func askDaemon(tool string, m Msg) (r Msg, why string, code int) {
	conn, code := dialLocalMttyd(tool)
	if conn == nil {
		return nil, "", code // it said why
	}
	defer closeLink(conn)
	m["t"], m["from"], m["session"] = "key", os.Getenv(pp.AgentEnv), os.Getenv("MTTY_SESSION")
	_ = conn.WriteJSON(m)
	a, ok := wsWaitFor(conn, "key-res", keyUserWait+10*time.Second)
	switch {
	case !ok:
		return nil, "mttyd did not answer", 3
	case !truthyVal(a.Msg["ok"]):
		return nil, jsField(a.Msg, "error"), 1
	}
	return a.Msg, "", 0
}

const keyUsage = "usage: mtty-key list | run [--direct] <name>... -- <command> [args] | ask <name> [why] [--field <label>]..."

// runKey is mtty-key. It prints no value and no path of one.
func runKey(args []string) int {
	what := ""
	if len(args) > 0 {
		what, args = args[0], args[1:]
	}
	ask := Msg{"what": what}
	switch what {
	case "list":
	case "run":
		direct := false
		if len(args) > 0 && args[0] == "--direct" {
			direct, args = true, args[1:]
		}
		at := slices.Index(args, "--")
		if at < 1 || at == len(args)-1 {
			fmt.Fprintln(os.Stderr, keyUsage)
			return 2
		}
		return keyRun(args[:at], args[at+1:], direct)
	case "ask":
		var words, fields []string
		for i := 0; i < len(args); i++ {
			if f, ok := strings.CutPrefix(args[i], "--field="); ok {
				fields = append(fields, f)
			} else if args[i] == "--field" && i+1 < len(args) {
				i++
				fields = append(fields, args[i])
			} else {
				words = append(words, args[i])
			}
		}
		if len(words) == 0 {
			fmt.Fprintln(os.Stderr, keyUsage)
			return 2
		}
		ask["name"], ask["why"], ask["fields"] = words[0], strings.Join(words[1:], " "), fields
	case "use":
		fmt.Fprintln(os.Stderr, "mtty-key: "+keyRunHint)
		return 2
	default:
		fmt.Fprintln(os.Stderr, keyUsage)
		return 2
	}
	r, why, code := askDaemon("mtty-key", ask)
	if code != 0 {
		if why != "" {
			fmt.Fprintln(os.Stderr, "mtty-key: "+why)
		}
		return code
	}
	fmt.Println(r.Str("text"))
	return 0
}

// ---- git over https: git-credential-mtty

const gitHelper = "mtty" // git runs git-credential-mtty

var keyHostRe = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9.-]{0,252}(:[0-9]{1,5})?$`)

// keyEnv is what the programs of a chat or a terminal get: the SSH agent, and the helper for git after all helpers in the files of
// the user. have is the environment before it: a GIT_CONFIG_COUNT of the user stays, ours comes behind it.
func keyEnv(configDir string, have []string) []string {
	env := []string{"SSH_AUTH_SOCK=" + sshAgentSocket(configDir)}
	vars := map[string]string{}
	for _, kv := range have {
		if k, v, ok := strings.Cut(kv, "="); ok && strings.HasPrefix(k, "GIT_CONFIG_") {
			vars[k] = v
		}
	}
	n, err := strconv.Atoi(cmp.Or(vars["GIT_CONFIG_COUNT"], "0"))
	if err != nil || n < 0 {
		return env // git stops on it anyway: it is not ours to repair
	}
	if last := strconv.Itoa(n - 1); n > 0 && vars["GIT_CONFIG_KEY_"+last] == "credential.helper" && vars["GIT_CONFIG_VALUE_"+last] == gitHelper {
		return env
	}
	at := strconv.Itoa(n)
	return append(env, "GIT_CONFIG_COUNT="+strconv.Itoa(n+1), "GIT_CONFIG_KEY_"+at+"=credential.helper", "GIT_CONFIG_VALUE_"+at+"="+gitHelper)
}

// dropKeyEnv takes keyEnv out of mttyd itself, which has it when a shell of mtty started it: git in the background never asks the
// user for a key.
func dropKeyEnv() {
	_ = os.Unsetenv("SSH_AUTH_SOCK")
	n, _ := strconv.Atoi(os.Getenv("GIT_CONFIG_COUNT"))
	last := strconv.Itoa(n - 1)
	if n > 0 && os.Getenv("GIT_CONFIG_KEY_"+last) == "credential.helper" && os.Getenv("GIT_CONFIG_VALUE_"+last) == gitHelper {
		_ = os.Setenv("GIT_CONFIG_COUNT", last)
	}
}

// runGitCredential answers `get` for https. It says on stderr why there is no answer, and git goes on.
func runGitCredential(args []string) int {
	if len(args) == 0 || args[0] != "get" {
		return 0 // store and erase: the app keeps the keys
	}
	if commandOff("git-credential", args) {
		return toolOffCode
	}
	want := map[string]string{}
	in := bufio.NewScanner(io.LimitReader(os.Stdin, 64<<10))
	for in.Scan() && in.Text() != "" {
		k, v, _ := strings.Cut(in.Text(), "=")
		want[k] = v
	}
	if want["protocol"] != "https" || !keyHostRe.MatchString(want["host"]) {
		return 0
	}
	if !gitAsksForNetwork(os.Getppid()) || !gitRedacts() {
		fmt.Fprintln(os.Stderr, "mtty: the login goes only to git itself, in a fetch, a push or a clone")
		return 1
	}
	r, why, code := askDaemon("git-credential-mtty", Msg{"what": "git", "host": want["host"]})
	if code != 0 {
		if why != "" {
			fmt.Fprintln(os.Stderr, "mtty: "+why)
		}
		return code
	}
	var login struct{ User, Password string }
	if takeKeyFile(r.Str("path"), &login) != nil || login.Password == "" || strings.ContainsAny(login.User+login.Password, "\r\n\x00") {
		fmt.Fprintln(os.Stderr, "mtty: the login could not be read")
		return 1
	}
	if login.User != "" && want["username"] == "" {
		fmt.Println("username=" + login.User)
	}
	fmt.Println("password=" + login.Password)
	return 0
}

// gitRedacts is false when a trace of git could show the password. Git also takes "", "00" and "0x0" for no: only a clear yes counts.
func gitRedacts() bool {
	v, set := os.LookupEnv("GIT_TRACE_REDACT")
	return !set || slices.Contains([]string{"1", "true", "yes", "on"}, strings.ToLower(v))
}

// gitAsksForNetwork is true when the program that asks is the transport of git over https (fetch, push, clone, pull, ls-remote,
// submodule), or Git LFS. `git credential fill`, or a call by hand, would print the password.
func gitAsksForNetwork(pid int) bool {
	for range 8 {
		dir := "/proc/" + strconv.Itoa(pid)
		exe, err := os.Readlink(dir + "/exe")
		if err != nil {
			return false
		}
		line, _ := os.ReadFile(dir + "/cmdline")
		words := strings.Split(string(line), "\x00")
		switch base := filepath.Base(exe); {
		case base == "git-remote-http" || base == "git-remote-https" || base == "git-lfs":
			return true
		case base == "git" && slices.Contains(words, "credential-mtty"): // git runs the helper as a command of its own
		case base == "git" && slices.Contains(words, "credential") && slices.Contains(words, "fill"): // right only for Git LFS
		case strings.Contains(string(line), "credential-mtty"): // the shell between them
		default:
			return false
		}
		st, _ := os.ReadFile(dir + "/stat")
		_, rest, _ := strings.Cut(string(st), ") ") // the name can hold a space
		f := strings.Fields(rest)
		if len(f) < 2 {
			return false
		}
		pid, _ = strconv.Atoi(f[1])
	}
	return false
}

func keyFilesDir() string { return filepath.Join(userHome(), ".cache", "mtty", "keys") }

// takeKeyFile reads a file of the app once, and deletes it. It touches only the folder of the key files. The error names nothing.
func takeKeyFile(path string, v any) error {
	bad := errors.New("The key could not be read.")
	base := keyFilesDir()
	// Only a file directly in it: a folder below could be a link to anywhere.
	if path != filepath.Join(base, filepath.Base(path)) {
		return bad
	}
	f, err := os.OpenFile(path, os.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_NONBLOCK, 0)
	if err != nil {
		return bad
	}
	defer f.Close()
	b, err := io.ReadAll(io.LimitReader(f, 32<<20))
	_ = os.Remove(path)
	if err != nil || json.Unmarshal(b, v) != nil {
		return bad
	}
	return nil
}

// ---- the SSH agent: list and sign, by the app

func sshAgentSocket(configDir string) string { return filepath.Join(configDir, "ssh-agent.sock") }

const (
	sshAgentFailure = 5
	sshAgentList    = 11
	sshAgentKeys    = 12
	sshAgentSign    = 13
	sshAgentSigned  = 14
)

func (h *Hub) serveSSHAgent(ctx context.Context) {
	ln, err := listenSocket(sshAgentSocket(h.configDir))
	if err != nil {
		h.logError("ssh agent", err.Error())
	}
	if ln == nil {
		return
	}
	stop := context.AfterFunc(ctx, func() { _ = ln.Close() })
	defer stop()
	slots := make(chan struct{}, sshAgentConns)
	for {
		conn, err := ln.Accept()
		if err != nil {
			if ctx.Err() == nil && !errors.Is(err, net.ErrClosed) {
				time.Sleep(100 * time.Millisecond) // no file handles left, for example
				continue
			}
			return
		}
		select {
		case slots <- struct{}{}:
			h.spawn("ssh agent", func() {
				defer func() { <-slots }()
				h.sshAgentConn(ctx, conn)
			})
		default:
			_ = conn.Close()
		}
	}
}

func (h *Hub) sshAgentConn(ctx context.Context, conn net.Conn) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	defer conn.Close()
	who, refused := h.sshAgentPeer(conn)
	frames := make(chan []byte)
	go func() { // reads on while the user decides: the end of ssh ends the question
		defer cancel()
		defer close(frames)
		for {
			_ = conn.SetReadDeadline(time.Now().Add(sshAgentIdle))
			var size [4]byte
			if _, err := io.ReadFull(conn, size[:]); err != nil {
				return
			}
			n := binary.BigEndian.Uint32(size[:])
			if n == 0 || n > sshAgentMax {
				_, _ = conn.Write(sshFrame([]byte{sshAgentFailure}))
				return
			}
			b := make([]byte, n)
			if _, err := io.ReadFull(conn, b); err != nil {
				return
			}
			select {
			case frames <- b:
			case <-ctx.Done():
				return
			}
		}
	}()
	for b := range frames {
		out := []byte{sshAgentFailure}
		if !refused {
			if r := h.sshAgentReply(ctx, b, who); r != nil && len(r) <= sshAgentMax {
				out = r
			}
		}
		if _, err := conn.Write(sshFrame(out)); err != nil {
			return
		}
	}
}

// sshAgentPeer names the program at the other end for the question to the user. refused: an agent, and its keys are off.
func (h *Hub) sshAgentPeer(conn net.Conn) (who Msg, refused bool) {
	who = Msg{"from": "", "session": "", "why": ""}
	u, ok := conn.(*net.UnixConn)
	if !ok {
		return who, false
	}
	raw, err := u.SyscallConn()
	if err != nil {
		return who, false
	}
	var cred *syscall.Ucred
	_ = raw.Control(func(fd uintptr) { cred, _ = syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED) })
	if cred == nil || cred.Pid <= 0 {
		return who, false
	}
	dir := "/proc/" + strconv.Itoa(int(cred.Pid))
	env, _ := os.ReadFile(dir + "/environ")
	agent := ""
	for _, kv := range strings.Split(string(env), "\x00") {
		if v, ok := strings.CutPrefix(kv, "MTTY_SESSION="); ok && safeSessionName(v) {
			who["session"] = v
		} else if v, ok := strings.CutPrefix(kv, pp.AgentEnv+"="); ok {
			agent = v
		}
	}
	line, _ := os.ReadFile(dir + "/cmdline")
	who["why"] = ssHead(strings.TrimSpace(strings.ReplaceAll(string(line), "\x00", " ")), 200)
	who["from"] = ssHead(agent, 40)
	return who, agent != "" && toolsOff(h.configDir)["keys"]
}

// sshAgentReply is the answer to one message, nil for a failure.
func (h *Hub) sshAgentReply(ctx context.Context, b []byte, who Msg) []byte {
	ask := func(what string, more Msg) Msg {
		for k, v := range who {
			more[k] = v
		}
		more["what"] = what
		if r := h.askKey(ctx, more); isTruthy(r["ok"]) {
			return r
		}
		return nil
	}
	switch b[0] {
	case sshAgentList:
		r := ask("ssh-list", Msg{})
		if r == nil {
			return nil
		}
		n, list := uint32(0), []byte{}
		for _, x := range listOf(r["blobs"]) {
			k := Msg(mapOf(x))
			blob, err := base64.StdEncoding.DecodeString(k.Str("blob"))
			if err != nil || len(blob) == 0 {
				continue
			}
			n++
			list = sshString(sshString(list, blob), []byte(k.Str("comment")))
		}
		return append(binary.BigEndian.AppendUint32([]byte{sshAgentKeys}, n), list...)
	case sshAgentSign:
		blob, rest, ok1 := sshCut(b[1:])
		data, rest, ok2 := sshCut(rest)
		if !ok1 || !ok2 || len(rest) != 4 {
			return nil
		}
		r := ask("ssh-sign", Msg{"blob": base64.StdEncoding.EncodeToString(blob), "data": base64.StdEncoding.EncodeToString(data), "flags": binary.BigEndian.Uint32(rest)})
		sig, err := base64.StdEncoding.DecodeString(r.Str("signature"))
		if err != nil || len(sig) == 0 {
			return nil
		}
		return sshString([]byte{sshAgentSigned}, sig)
	}
	return nil
}

func sshFrame(b []byte) []byte { return sshString(nil, b) }

func sshString(to, s []byte) []byte {
	return append(binary.BigEndian.AppendUint32(to, uint32(len(s))), s...)
}

// sshCut takes one string of the SSH wire format off b.
func sshCut(b []byte) (s, rest []byte, ok bool) {
	if len(b) < 4 {
		return nil, nil, false
	}
	n := binary.BigEndian.Uint32(b)
	if uint64(n) > uint64(len(b)-4) {
		return nil, nil, false
	}
	return b[4 : 4+n], b[4+n:], true
}
