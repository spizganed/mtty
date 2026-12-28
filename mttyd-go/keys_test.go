package main

import (
	"context"
	"crypto/ed25519"
	"encoding/base64"
	"encoding/binary"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

// keyHub is a mttyd with both sockets, in a short folder: the path of a socket has 107 bytes at most.
func keyHub(t *testing.T) *Hub {
	t.Helper()
	t.Setenv("HOME", cliHome(t))
	t.Setenv("MTTYD_DIR", t.TempDir())
	h, err := NewHub()
	if err != nil {
		t.Fatal(err)
	}
	ln, err := net.Listen("unix", filepath.Join(h.configDir, "mttyd.sock"))
	if err != nil {
		t.Fatal(err)
	}
	srv := &http.Server{Handler: h.routes()}
	go func() { _ = srv.Serve(ln) }()
	ctx, cancel := context.WithCancel(context.Background())
	go h.serveSSHAgent(ctx)
	t.Cleanup(func() { cancel(); _ = srv.Close(); h.pty.Shutdown(time.Second) })
	coreWait(t, "the agent", func() bool { return pathExists(sshAgentSocket(h.configDir)) })
	t.Setenv("SSH_AUTH_SOCK", sshAgentSocket(h.configDir))
	return h
}

// keyApp is a link with the name of okhttp, as the app has. answer nil: it stays silent.
func keyApp(t *testing.T, h *Hub, agent string, answer func(m Msg) Msg) (closeApp func()) {
	t.Helper()
	d := websocket.Dialer{NetDialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		return net.Dial("unix", filepath.Join(h.configDir, "mttyd.sock"))
	}}
	links := func() int { return len(h.clientList(func(*Client) bool { return true })) }
	n := links()
	conn, _, err := d.Dial("ws://mttyd/?token="+h.token, http.Header{"User-Agent": {agent}})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	coreWait(t, "the link", func() bool { return links() > n })
	go func() {
		var mu sync.Mutex
		for {
			var m Msg
			if conn.ReadJSON(&m) != nil {
				return
			}
			if m["t"] != "key-ask" {
				continue
			}
			go func() {
				if r := answer(m); r != nil {
					r["t"], r["req"] = "key-answer", m["req"]
					mu.Lock()
					defer mu.Unlock()
					_ = conn.WriteJSON(r)
				}
			}()
		}
	}()
	return func() { _ = conn.Close() }
}

func sshWire(parts ...[]byte) []byte {
	var b []byte
	for _, p := range parts {
		b = sshString(b, p)
	}
	return b
}

func TestSSHAgentRelay(t *testing.T) {
	h := keyHub(t)
	st, _ := os.Stat(sshAgentSocket(h.configDir))
	same(t, "mode", st.Mode().Perm(), os.FileMode(0o600))
	run := func(args ...string) (string, error) {
		b, err := exec.Command(args[0], args[1:]...).CombinedOutput()
		return string(b), err
	}

	// No app: at once.
	began := time.Now()
	if out, err := run("ssh-add", "-l"); err == nil || time.Since(began) > 2*time.Second {
		t.Errorf("no app: %s %v", out, time.Since(began))
	}

	pub, priv, _ := ed25519.GenerateKey(nil)
	kind := []byte("ssh-ed25519")
	blob := sshWire(kind, pub)
	b64 := base64.StdEncoding.EncodeToString
	var mu sync.Mutex
	var asks []Msg
	keyApp(t, h, "other", func(Msg) Msg { t.Error("a link that is not the app got key-ask"); return nil })
	closeApp := keyApp(t, h, "okhttp/5.0", func(m Msg) Msg {
		mu.Lock()
		asks = append(asks, m)
		mu.Unlock()
		switch m.Str("what") {
		case "ssh-list":
			return Msg{"ok": true, "blobs": []Msg{{"blob": b64(blob), "comment": "work"}}}
		case "ssh-sign":
			data, _ := base64.StdEncoding.DecodeString(m.Str("data"))
			time.Sleep(50 * time.Millisecond) // two at once
			return Msg{"ok": true, "signature": b64(sshWire(kind, ed25519.Sign(priv, data)))}
		}
		return Msg{"ok": false}
	})
	t.Setenv("MTTY_SESSION", "s7")
	out, err := run("ssh-add", "-l")
	if err != nil || !strings.Contains(out, "work (ED25519)") {
		t.Fatalf("list: %s %v", out, err)
	}
	mu.Lock()
	same(t, "who asks", []any{asks[0]["session"], asks[0]["why"]}, []any{"s7", "ssh-add -l"})
	mu.Unlock()
	dir := t.TempDir()
	key := filepath.Join(dir, "k.pub")
	writeFile(t, key, "ssh-ed25519 "+b64(blob)+" work\n", 0o600)
	var wg sync.WaitGroup
	for _, name := range []string{"a", "b"} {
		file := filepath.Join(dir, name)
		writeFile(t, file, "text of "+name, 0o600)
		wg.Go(func() {
			if out, err := run("ssh-keygen", "-Y", "sign", "-n", "file", "-f", key, file); err != nil {
				t.Errorf("sign: %s", out)
				return
			}
			if out, err := run("sh", "-c", "ssh-keygen -Y check-novalidate -n file -s "+file+".sig < "+file); err != nil {
				t.Errorf("verify: %s", out)
			}
		})
	}
	wg.Wait()

	// Raw messages: what is not list or sign fails, and the link goes on. A size over the limit ends it.
	conn, err := net.Dial("unix", sshAgentSocket(h.configDir))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	talk := func(frame []byte) string {
		_ = conn.SetDeadline(time.Now().Add(5 * time.Second))
		_, _ = conn.Write(frame)
		var n [4]byte
		if _, err := io.ReadFull(conn, n[:]); err != nil {
			return "closed"
		}
		b := make([]byte, binary.BigEndian.Uint32(n[:]))
		_, _ = io.ReadFull(conn, b)
		return string(b[:1])
	}
	fail := string(rune(sshAgentFailure))
	for _, b := range [][]byte{{17, 0}, {19}, {27, 0, 0, 0, 1, 'x'}, {13}, {13, 255, 255, 255, 255, 1}, append([]byte{13}, sshWire(blob, []byte("x"))...)} {
		same(t, "refused", talk(sshFrame(b)), fail)
	}
	same(t, "still there", talk(sshFrame([]byte{sshAgentList})), string(rune(sshAgentKeys)))
	same(t, "too long", talk([]byte{0, 255, 255, 255}), fail)
	same(t, "too long ends it", talk(sshFrame([]byte{sshAgentList})), "closed")

	// An agent whose keys are off gets nothing; the user still does.
	if err := h.setAgentTool("keys", false); err != nil {
		t.Fatal(err)
	}
	if out, err := run("ssh-add", "-l"); err != nil {
		t.Error("the user: " + out)
	}
	t.Setenv("MTTY_AGENT", "claude")
	if out, err := run("ssh-add", "-l"); err == nil {
		t.Error("the agent: " + out)
	}
	t.Setenv("MTTY_AGENT", "")

	closeApp()
	coreWait(t, "the end of the app", func() bool { return len(h.clientList(func(c *Client) bool { return c.isApp })) == 0 })
	if _, err := run("ssh-add", "-l"); err == nil {
		t.Error("the app is gone")
	}
}

// putKeyFile writes what the app writes for a run or for git, and gives its path.
func putKeyFile(t *testing.T, v any) string {
	b, _ := encodeJSON(v)
	path := filepath.Join(keyFilesDir(), newUUID())
	writeFile(t, path, string(b), 0o600)
	return path
}

// mttyLink is this binary under the name of a command of mtty, with its folder first in PATH.
func mttyLink(t *testing.T, name string) string {
	t.Helper()
	dir := t.TempDir()
	exe, _ := os.Executable()
	if err := os.Symlink(exe, filepath.Join(dir, name)); err != nil {
		t.Fatal(err)
	}
	t.Setenv("PATH", dir+":"+os.Getenv("PATH"))
	t.Setenv("MTTY_CLI_TEST", "1")
	return filepath.Join(dir, name)
}

func TestKeyCalls(t *testing.T) {
	h := keyHub(t)
	const value = "a-value-of-a-key"
	var mu sync.Mutex
	var asked Msg
	closeApp := keyApp(t, h, "okhttp/5.0", func(m Msg) Msg {
		mu.Lock()
		asked = m
		mu.Unlock()
		switch m.Str("what") {
		case "list":
			return Msg{"ok": true, "keys": []Msg{
				{"name": "OPENAI", "service": "openai", "ask": true, "fields": []Msg{{"label": "Key", "var": "OPENAI_API_KEY", "secret": true}}},
				{"name": "App", "fields": []Msg{{"label": "Keystore", "var": "STORE", "file": true}, {"label": "PASS", "var": "PASS"}}}, {"name": "git", "ssh": true}}}
		case "ask":
			return Msg{"ok": true, "name": "My key"}
		case "run":
			if names := strList(m["names"]); names[0] == "slow" {
				return nil
			} else if names[0] != "OPENAI" {
				return Msg{"ok": false, "error": "There is no key with this name."}
			}
			return Msg{"ok": true, "path": putKeyFile(t, Msg{"keys": []Msg{{"name": "OPENAI", "fields": []Msg{{"var": "K", "value": value, "secret": true}}}}})}
		}
		return Msg{"ok": false, "error": "?"}
	})
	call := func(name string, a Msg) string {
		r := h.callTool(context.Background(), name, "s1", a)
		return ssJStr(r["text"]) + ssJStr(r["error"])
	}
	list := "OPENAI - openai - Key (OPENAI_API_KEY) - asks the user each time\nApp - Keystore (STORE) [file], PASS\ngit - SSH key: ssh and git use it by themselves\n" + keyRunHint
	same(t, "list", call("key", Msg{}), list)
	same(t, "the older use", call("key", Msg{"action": "use", "name": "OPENAI"}), keyRunHint)
	same(t, "no way to a path", call("key", Msg{"action": "run", "names": []any{"OPENAI"}}), keyRunHint)
	same(t, "ask", call("ask_secret", Msg{"name": "NEW", "why": "to test", "fields": []any{"User", " Password "}}), "Saved as My key. Use it: mtty-key run 'My key' -- <command>")
	mu.Lock()
	same(t, "the question", []any{asked["name"], asked["why"], asked["fields"]}, []any{"NEW", "to test", []any{"User", "Password"}})
	mu.Unlock()
	_ = call("ask_secret", Msg{"name": "NEW", "fields": "AWS"})
	mu.Lock()
	same(t, "a service as a text", asked["fields"], []any{"AWS"})
	mu.Unlock()

	code, out, _ := cli(t, "key", "list")
	same(t, "mtty-key list", []any{code, out}, []any{0, list + "\n"})
	code, out, errOut := cli(t, "key", "run", "OPENAI", "--", "sh", "-c", `echo "$K"; echo "$K" >&2; exit 3`)
	same(t, "mtty-key run", []any{code, out, errOut}, []any{3, "[key OPENAI]\n", "[key OPENAI]\n"})
	mu.Lock()
	same(t, "the command for the card", asked["command"], `sh -c 'echo "$K"; echo "$K" >&2; exit 3'`)
	mu.Unlock()
	code, _, errOut = cli(t, "key", "run", "x", "--", "true")
	same(t, "none", []any{code, errOut}, []any{1, "mtty-key: There is no key with this name.\n"})
	code, _, errOut = cli(t, "key", "run", "OPENAI", "--", "no-such-program")
	same(t, "no program", []any{code, errOut}, []any{127, "mtty-key: no-such-program: not found\n"})
	for _, args := range [][]string{{"run", "OPENAI"}, {"run", "OPENAI", "--"}, {"run", "--", "true"}, {"ask"}, {}} {
		code, _, _ = cli(t, append([]string{"key"}, args...)...)
		same(t, strings.Join(args, " "), code, 2)
	}
	code, out, errOut = cli(t, "key", "use", "OPENAI")
	same(t, "use", []any{code, out, errOut}, []any{2, "", "mtty-key: " + keyRunHint + "\n"})
	code, out, _ = cli(t, "key", "ask", "NEW", "to", "test", "--field", "User", "--field=Password")
	same(t, "mtty-key ask", []any{code, out}, []any{0, "Saved as My key. Use it: mtty-key run 'My key' -- <command>\n"})
	left, _ := os.ReadDir(keyFilesDir())
	same(t, "no file stays", len(left), 0)

	if err := h.setAgentTool("keys", false); err != nil {
		t.Fatal(err)
	}
	same(t, "off", call("ask_secret", Msg{"name": "NEW"}), toolOffText)
	code, _, _ = cli(t, "key", "list")
	same(t, "the user", code, 0)
	t.Setenv("MTTY_AGENT", "codex")
	code, _, _ = cli(t, "key", "list")
	same(t, "the agent", code, toolOffCode)
	t.Setenv("MTTY_AGENT", "")

	// A slow app, too many requests, and an answer from a link that got no question.
	old := keyUserWait
	keyUserWait = 300 * time.Millisecond
	defer func() { keyUserWait = old }()
	same(t, "slow", h.keyCall(t.Context(), Msg{"what": "run", "names": []any{"slow"}})["error"], apiNoAnswer)
	keyUserWait = time.Minute
	results := make(chan any, keyAsksMax)
	for range keyAsksMax {
		go func() {
			results <- h.keyCall(context.Background(), Msg{"what": "run", "names": []any{"slow"}})["error"]
		}()
	}
	waiting := func() int { keyMu.Lock(); defer keyMu.Unlock(); return len(keyWaiters) }
	coreWait(t, "the requests", func() bool { return waiting() == keyAsksMax })
	same(t, "too many", h.keyCall(t.Context(), Msg{"what": "list", "name": ""})["error"], "Too many requests for keys wait.")
	keyMu.Lock()
	last := keySeq
	keyMu.Unlock()
	keyAnswer(&Client{}, Msg{"req": last, "ok": true, "path": "/evil"})
	same(t, "a stranger answers nothing", waiting(), keyAsksMax)
	closeApp() // the end of the link ends them all
	for range keyAsksMax {
		same(t, "gone", <-results, apiNoAnswer)
	}
	b, _ := os.ReadFile(filepath.Join(h.configDir, "errors.log"))
	if strings.Contains(string(b), value) || strings.Contains(string(b), "OPENAI") || strings.Contains(string(b), ".cache/mtty/keys") {
		t.Errorf("the log has a key: %s", b)
	}
}

func TestAgentEnvIsSet(t *testing.T) {
	h := chatHub(t)
	has(t, "a session", strings.Join(h.sessionEnv("s", "/f"), "\n"), "SSH_AUTH_SOCK="+sshAgentSocket(h.configDir))
	has(t, "a helper", strings.Join(h.chatEnv(""), "\n"), "GIT_CONFIG_VALUE_0=mtty")
	c, err := dlgCommand(&dlgOpts{harness: "claude", prompt: "x"}, t.TempDir(), map[string]string{"SSH_AUTH_SOCK": "/s"})
	if err != nil {
		t.Fatal(err)
	}
	same(t, "the agent of a helper", []any{c.env["MTTY_AGENT"], c.env["SSH_AUTH_SOCK"]}, []any{"claude", "/s"})
	cmd, _ := h.harnessCommand("claude", newOpts{})
	has(t, "the shell after an agent is the one of the user", cmd, "; unset MTTY_AGENT; ")
}

func TestGitConfigEnv(t *testing.T) {
	same(t, "the user has one", keyEnv("/c", []string{"GIT_CONFIG_COUNT=1", "GIT_CONFIG_KEY_0=a.b", "GIT_CONFIG_VALUE_0=x"})[1:], []string{"GIT_CONFIG_COUNT=2", "GIT_CONFIG_KEY_1=credential.helper", "GIT_CONFIG_VALUE_1=mtty"})
	same(t, "ours is there", len(keyEnv("/c", keyEnv("/c", nil))), 1)
	same(t, "a broken count stays", len(keyEnv("/c", []string{"GIT_CONFIG_COUNT=x"})), 1)
	t.Setenv("SSH_AUTH_SOCK", "/x")
	for k, v := range map[string]string{"GIT_CONFIG_COUNT": "2", "GIT_CONFIG_KEY_0": "a.b", "GIT_CONFIG_VALUE_0": "x", "GIT_CONFIG_KEY_1": "credential.helper", "GIT_CONFIG_VALUE_1": "mtty"} {
		t.Setenv(k, v)
	}
	dropKeyEnv()
	same(t, "mttyd itself", []string{os.Getenv("GIT_CONFIG_COUNT"), os.Getenv("SSH_AUTH_SOCK")}, []string{"1", ""})
}

func TestGitCredential(t *testing.T) {
	h := keyHub(t)
	home := os.Getenv("HOME")
	password := "pass" + "word-of-the-entry"
	var mu sync.Mutex
	logins, asked := []string{}, []string{}
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		user, pass, ok := r.BasicAuth()
		if !ok {
			w.Header().Set("WWW-Authenticate", `Basic realm="x"`)
			w.WriteHeader(401)
			return
		}
		mu.Lock()
		logins = append(logins, user+":"+pass)
		mu.Unlock()
		w.WriteHeader(404)
	}))
	srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	srv.StartTLS()
	defer srv.Close()
	mine := filepath.Join(home, "mine")
	writeFile(t, mine, `{"user":"a","password":"b"}`, 0o600)
	mode := "found"
	closeApp := keyApp(t, h, "okhttp/5.0", func(m Msg) Msg {
		mu.Lock()
		defer mu.Unlock()
		asked = append(asked, m.Str("what")+" "+m.Str("host"))
		switch mode {
		case "slow":
			time.Sleep(500 * time.Millisecond) // the user reads the card
		case "none":
			return Msg{"ok": false, "error": "There is no login for this host."}
		case "refused":
			return Msg{"ok": false, "error": "The user said no."}
		case "elsewhere":
			return Msg{"ok": true, "path": mine}
		}
		return Msg{"ok": true, "path": putKeyFile(t, Msg{"user": "bob", "password": password})}
	})
	mttyLink(t, "git-credential-mtty")
	git := func(stdin string, more []string, args ...string) string {
		cmd := exec.Command("git", args...)
		cmd.Dir = home
		for _, kv := range h.sessionEnv("s1", "/f") {
			if !strings.HasPrefix(kv, "GIT_ASKPASS=") && !strings.HasPrefix(kv, "SSH_ASKPASS=") {
				cmd.Env = append(cmd.Env, kv)
			}
		}
		cmd.Env = append(append(cmd.Env, "GIT_TERMINAL_PROMPT=0", "GIT_CONFIG_NOSYSTEM=1", "GIT_SSL_NO_VERIFY=1"), more...)
		cmd.Stdin = strings.NewReader(stdin)
		b, _ := cmd.CombinedOutput()
		return string(b)
	}
	// try runs git against the server: its output, the logins that the server got, and the questions for the app.
	try := func(want string, more ...string) (string, []string, []string) {
		mu.Lock()
		mode, logins, asked = want, nil, nil
		mu.Unlock()
		out := git("", more, "ls-remote", srv.URL+"/x")
		mu.Lock()
		defer mu.Unlock()
		if strings.Contains(out, password) {
			t.Errorf("git shows the password: %s", out)
		}
		return out, logins, asked
	}
	host := strings.TrimPrefix(srv.URL, "https://")
	_, got, ask := try("found")
	if len(got) == 0 || got[0] != "bob:"+password || ask[0] != "git "+host {
		t.Fatalf("found: %v %v", got, ask)
	}
	left, _ := os.ReadDir(keyFilesDir())
	same(t, "no file stays", len(left), 0)
	if _, got, _ = try("slow"); len(got) == 0 {
		t.Error("slow")
	}
	for want, text := range map[string]string{"none": "mtty: There is no login for this host.", "refused": "mtty: The user said no.", "elsewhere": "mtty: the login could not be read"} {
		out, got, _ := try(want)
		has(t, want, out, text)
		same(t, want, len(got), 0)
	}
	same(t, "a file of elsewhere stays", pathExists(mine), true)
	for _, off := range []string{"0", "", "00"} {
		if out, got, _ := try("found", "GIT_TRACE_REDACT="+off, "GIT_TRACE_CURL=1"); len(got) != 0 {
			t.Errorf("a trace with the login: %s", out)
		}
	}

	// Not to one who asks to see it.
	mu.Lock()
	mode, asked = "found", nil
	mu.Unlock()
	in := "protocol=https\nhost=" + host + "\n\n"
	for _, args := range [][]string{{"credential", "fill"}, {"credential-mtty", "get"}, {"-c", "alias.x=!git credential fill", "x"}} {
		if out := git(in, nil, args...); strings.Contains(out, "password=") || !strings.Contains(out, "only to git itself") {
			t.Errorf("%v: %s", args, out)
		}
	}
	mu.Lock()
	same(t, "no question", len(asked), 0)
	mu.Unlock()

	// The helper of the user goes first, and ours is not asked then.
	writeFile(t, filepath.Join(home, ".gitconfig"), "[credential]\n\thelper = \"!f() { test $1 = get && echo username=own && echo password=mine; }; f\"\n", 0o600)
	_, got, ask = try("found")
	if len(got) == 0 || got[0] != "own:mine" || len(ask) != 0 {
		t.Errorf("the own helper: %v %v", got, ask)
	}
	_ = os.Remove(filepath.Join(home, ".gitconfig"))

	if err := h.setAgentTool("keys", false); err != nil {
		t.Fatal(err)
	}
	out, got, _ := try("found", "MTTY_AGENT=claude")
	has(t, "off for an agent", out, toolOffText)
	same(t, "off for an agent", len(got), 0)
	if _, got, _ = try("found"); len(got) == 0 {
		t.Error("the user")
	}
	closeApp()
	coreWait(t, "the end of the app", func() bool { return len(h.clientList(func(c *Client) bool { return c.isApp })) == 0 })
	out, _, _ = try("found")
	has(t, "no app", out, "mtty: "+apiNoAnswer)
	b, _ := os.ReadFile(filepath.Join(h.configDir, "errors.log"))
	if strings.Contains(string(b), password) || strings.Contains(string(b), host) {
		t.Errorf("the log: %s", b)
	}
	code, text, _ := capture(t, in, func() int { _, c := runCLI([]string{"git-credential-mtty", "store"}); return c })
	same(t, "store", []any{code, text}, []any{0, ""})
}

func TestTakeKeyFileOnlyInItsFolder(t *testing.T) {
	t.Setenv("HOME", t.TempDir())
	out := filepath.Join(t.TempDir(), "other")
	writeFile(t, out, `{}`, 0o600)
	_ = os.MkdirAll(keyFilesDir(), 0o700)
	if err := os.Symlink(filepath.Dir(out), filepath.Join(keyFilesDir(), "sub")); err != nil {
		t.Fatal(err)
	}
	var v map[string]any
	for _, path := range []string{keyFilesDir() + "/sub/other", keyFilesDir() + "/sub/../x", keyFilesDir() + "/..", keyFilesDir(), out} {
		if takeKeyFile(path, &v) == nil {
			t.Errorf("%s is read", path)
		}
	}
	if !pathExists(out) {
		t.Error("a file outside the folder is gone")
	}
	if err := takeKeyFile(putKeyFile(t, Msg{}), &v); err != nil {
		t.Error(err)
	}
}
