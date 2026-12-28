package main

import (
	"bytes"
	"cmp"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/spizganed/agentADB/pp"
)

// Keys: the app holds them (keys/KeyDesk.kt). mttyd passes on questions, and sees names, public keys, signatures and paths, never a
// secret. Nothing here writes a name, a path or an answer to a log.

const (
	keyAsksMax    = 16
	sshAgentMax   = 256 << 10 // the limit of OpenSSH for one message
	sshAgentConns = 32
	sshAgentIdle  = 10 * time.Minute
	keyHint       = "Use it inside a command, for example $(cat <path>). Never print it. It is gone in an hour: call use again."
)

// A list asks nobody. All else can wait for the user, who has 5 minutes.
var keyListWait, keyUserWait = 5 * time.Second, 310 * time.Second

// ---- questions to the app

type keyWaiter struct {
	apps   []*Client // only these may answer
	answer chan Msg  // has room for one
}

var (
	keyMu      sync.Mutex
	keySeq     int
	keyWaiters = map[int]*keyWaiter{}
)

// askKey sends a `key-ask` to the app and waits for its `key-answer`: {ok, error?, ...}.
func (h *Hub) askKey(ctx context.Context, ask Msg) Msg {
	apps := h.clientList(func(c *Client) bool { return c.isApp })
	if len(apps) == 0 {
		return toolFail(apiNoAnswer)
	}
	w := &keyWaiter{apps, make(chan Msg, 1)}
	keyMu.Lock()
	if len(keyWaiters) >= keyAsksMax {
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
	for _, c := range apps {
		_ = c.SendJSON(out)
	}
	wait := keyUserWait
	if what := ask.Str("what"); what == "list" || what == "ssh-list" {
		wait = keyListWait
	}
	late := time.NewTimer(wait)
	defer late.Stop()
	select {
	case r := <-w.answer:
		return r
	case <-late.C:
		return toolFail(apiNoAnswer)
	case <-ctx.Done():
		return toolFail("The call was cancelled")
	}
}

// keyAnswer takes a `key-answer`, only from a link that got the question.
func keyAnswer(c *Client, m Msg) {
	keyMu.Lock()
	defer keyMu.Unlock()
	if w := keyWaiters[m.Int("req")]; w != nil && slices.Contains(w.apps, c) {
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

// keyCall runs list, use or ask for an agent or for mtty-key: {ok, text?, path?, error?}.
func (h *Hub) keyCall(ctx context.Context, what, name, why, from, session string) Msg {
	switch {
	case !slices.Contains([]string{"list", "use", "ask"}, what):
		return toolFail("action is list or use")
	case what != "list" && strings.TrimSpace(name) == "":
		return toolFail("Give the name of the key")
	}
	r := h.askKey(ctx, Msg{"what": what, "name": ssHead(name, 100), "why": ssHead(why, 300), "from": ssHead(from, 40), "session": session})
	if !isTruthy(r["ok"]) {
		return toolFail(cmp.Or(ssJStr(r["error"]), "The key could not be used."))
	}
	if what != "list" {
		path := r.Str("path")
		return Msg{"ok": true, "path": path, "text": path + "\n" + keyHint}
	}
	lines := []string{}
	for _, x := range listOf(r["keys"]) {
		k := Msg(mapOf(x))
		line := k.Str("name") + "  " + k.Str("kind")
		if f := k.Str("fingerprint"); f != "" {
			line += "  " + f
		}
		if isTruthy(k["ask"]) {
			line += "  (asks the user each time)"
		}
		lines = append(lines, line)
	}
	if len(lines) == 0 {
		lines = []string{"No keys. Ask for one with ask_secret (mtty-key ask)."}
	}
	return Msg{"ok": true, "text": strings.Join(lines, "\n")}
}

// handleKeysMsg handles `key` (mtty-key), `key-answer` (the app) and `keys-scan`.
func (h *Hub) handleKeysMsg(c *Client, t string, m Msg) {
	switch t {
	case "key-answer":
		keyAnswer(c, m)
	case "keys-scan":
		h.spawn("keys scan", func() { _ = c.SendJSON(h.scanKeys()) })
	case "key":
		session := m.Str("session")
		if !safeSessionName(session) {
			session = ""
		}
		h.spawn("key", func() {
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			go func() { // the command went away: nobody waits
				for ctx.Err() == nil && !c.isClosed() {
					time.Sleep(time.Second)
				}
				cancel()
			}()
			_ = c.SendJSON(ssRetype(h.keyCall(ctx, m.Str("what"), m.Str("name"), m.Str("why"), m.Str("from"), session), "key-res"))
		})
	}
}

// runKey is mtty-key. The path goes to stdout alone: $(cat "$(mtty-key use NAME)") works.
func runKey(args []string) int {
	args = append(slices.Clone(args), "", "")
	what, name := args[0], args[1]
	if !slices.Contains([]string{"list", "use", "ask"}, what) || what != "list" && name == "" {
		fmt.Fprintln(os.Stderr, "usage: mtty-key list | use <name> | ask <name> [why]")
		return 2
	}
	conn, code := dialLocalMttyd("mtty-key")
	if conn == nil {
		return code
	}
	defer closeLink(conn)
	_ = conn.WriteJSON(Msg{"t": "key", "what": what, "name": name, "why": strings.TrimSpace(strings.Join(args[2:], " ")), "from": os.Getenv(pp.AgentEnv), "session": os.Getenv("MTTY_SESSION")})
	r, ok := wsWaitFor(conn, "key-res", keyUserWait+10*time.Second)
	if !ok {
		fmt.Fprintln(os.Stderr, "mtty-key: mttyd did not answer")
		return 3
	}
	if !truthyVal(r.Msg["ok"]) {
		fmt.Fprintf(os.Stderr, "mtty-key: %s\n", jsField(r.Msg, "error"))
		return 1
	}
	if path := r.Str("path"); path != "" {
		fmt.Println(path)
		fmt.Fprintln(os.Stderr, keyHint)
	} else {
		fmt.Println(r.Str("text"))
	}
	return 0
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

// ---- the keys that lie in Linux: names only

const (
	keyFileMax   = 64 << 10
	keyWalkDepth = 4
	keyWalkMax   = 50000
)

// keySkip are the folders in the home folder that no scan enters: the agents keep their logins there.
var keySkip = []string{".codex", ".gemini", ".hermes", ".cursor", ".grok", ".dsh", ".pi", ".omp", ".opencode",
	".config/mtty", ".config/opencode", ".config/cursor", ".config/gh", ".local/share/opencode", ".local/share/cursor-agent", ".local/share/mtty", ".cache"}

// keySkipped also holds for the other accounts of Claude Code (.claude-<name>).
func keySkipped(home, path string) bool {
	rel, err := filepath.Rel(home, path)
	if err != nil {
		return false
	}
	return strings.HasPrefix(rel, ".claude") || slices.ContainsFunc(keySkip, func(s string) bool { return rel == s || strings.HasPrefix(rel, s+"/") })
}

func (h *Hub) scanKeys() Msg {
	return Msg{"t": "keys-scan", "ssh": h.scanSSHKeys(), "gpg": h.scanGPGKeys(), "keystores": h.scanKeystores()}
}

func (h *Hub) scanSSHKeys() []Msg {
	out := []Msg{}
	dir := filepath.Join(h.home, ".ssh")
	entries, _ := os.ReadDir(dir)
	for _, e := range entries {
		path := filepath.Join(dir, e.Name())
		real, err := filepath.EvalSymlinks(path)
		if err != nil || keySkipped(h.home, real) {
			continue
		}
		st, err := os.Stat(real)
		if err != nil || !st.Mode().IsRegular() || st.Size() > keyFileMax {
			continue
		}
		b, _ := os.ReadFile(real)
		block, _ := pem.Decode(b)
		if block == nil || !strings.HasSuffix(block.Type, "PRIVATE KEY") {
			continue
		}
		kind, comment := strings.ToLower(strings.TrimSpace(strings.TrimSuffix(block.Type, "PRIVATE KEY"))), ""
		blob := openSSHPublic(block.Bytes)
		pub, _ := os.ReadFile(path + ".pub")
		if f := strings.SplitN(strings.TrimSpace(string(pub)), " ", 3); len(f) > 1 {
			if own, err := base64.StdEncoding.DecodeString(f[1]); err == nil && (blob == nil || bytes.Equal(own, blob)) {
				blob = own
				if len(f) > 2 {
					comment = f[2]
				}
			}
		}
		fingerprint := ""
		if name, _, ok := sshCut(blob); ok {
			sum := sha256.Sum256(blob)
			kind, fingerprint = string(name), "SHA256:"+base64.RawStdEncoding.EncodeToString(sum[:])
		}
		out = append(out, Msg{"path": path, "type": kind, "fingerprint": fingerprint, "comment": comment})
	}
	return out
}

// openSSHPublic is the public key in a private key file of OpenSSH. It is in clear there, also with a passphrase.
func openSSHPublic(b []byte) []byte {
	b, ok := bytes.CutPrefix(b, []byte("openssh-key-v1\x00"))
	for range 3 { // the cipher, the key derivation and its options
		if ok {
			_, b, ok = sshCut(b)
		}
	}
	if !ok || len(b) < 4 {
		return nil
	}
	blob, _, _ := sshCut(b[4:]) // after the count of keys
	return blob
}

// scanGPGKeys lists the public keys whose secret part is there. `gpg --list-secret-keys` would leave a gpg-agent running.
func (h *Hub) scanGPGKeys() []Msg {
	out := []Msg{}
	files, _ := filepath.Glob(filepath.Join(h.home, ".gnupg/private-keys-v1.d/*.key"))
	if len(files) == 0 {
		return out
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, "gpg", "--homedir", filepath.Join(h.home, ".gnupg"), "--batch", "--no-autostart", "--no-auto-check-trustdb", "--with-colons", "--with-keygrip", "--list-keys")
	text, _ := cmd.Output()
	var key Msg
	has := false
	end := func() {
		if key != nil && has {
			out = append(out, key)
		}
	}
	for l := range strings.Lines(string(text)) {
		f := strings.Split(strings.TrimSpace(l), ":")
		if len(f) < 10 {
			continue
		}
		switch f[0] {
		case "pub":
			end()
			key, has = Msg{"id": f[4], "name": ""}, false
		case "grp":
			has = has || slices.Contains(files, filepath.Join(h.home, ".gnupg/private-keys-v1.d", f[9]+".key"))
		case "uid":
			if key != nil && key["name"] == "" {
				key["name"] = strings.ReplaceAll(f[9], `\x3a`, ":")
			}
		}
	}
	end()
	return out
}

func (h *Hub) scanKeystores() []Msg {
	out, seen, left := []Msg{}, map[string]bool{}, keyWalkMax
	for _, root := range []string{h.home, filepath.Join(h.home, "projects")} {
		_ = filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
			if left--; left < 0 {
				return fs.SkipAll
			}
			if err != nil {
				return nil
			}
			if d.IsDir() {
				rel, _ := filepath.Rel(root, path)
				if path != root && (keySkipped(h.home, path) || iconSkipDirs[d.Name()] && d.Name() != "local" || d.Name() == ".git" || strings.Count(rel, "/") >= keyWalkDepth-1) {
					return fs.SkipDir
				}
				return nil
			}
			ext := strings.ToLower(filepath.Ext(path))
			if d.Type().IsRegular() && (ext == ".jks" || ext == ".keystore") && !keySkipped(h.home, path) && !seen[path] {
				seen[path] = true
				out = append(out, Msg{"path": path})
			}
			return nil
		})
	}
	return out
}
