package main

import (
	"context"
	"crypto/ed25519"
	"encoding/base64"
	"encoding/binary"
	"io"
	"net"
	"net/http"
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

func TestKeyCalls(t *testing.T) {
	h := keyHub(t)
	const secretPath = "/root/.cache/mtty/keys/f00d"
	closeApp := keyApp(t, h, "okhttp/5.0", func(m Msg) Msg {
		switch m.Str("what") + " " + m.Str("name") {
		case "list ":
			return Msg{"ok": true, "keys": []Msg{{"name": "OPENAI", "kind": "api", "ask": true}, {"name": "git", "kind": "ssh", "fingerprint": "SHA256:x"}}}
		case "use OPENAI", "ask NEW":
			return Msg{"ok": true, "path": secretPath}
		case "use slow":
			return nil
		}
		return Msg{"ok": false, "error": "There is no key with this name."}
	})
	call := func(name string, a Msg) string {
		r := h.callTool(context.Background(), name, "s1", a)
		return ssJStr(r["text"]) + ssJStr(r["error"])
	}
	same(t, "list", call("key", Msg{"action": "list"}), "OPENAI  api  (asks the user each time)\ngit  ssh  SHA256:x")
	same(t, "use", call("key", Msg{"action": "use", "name": "OPENAI"}), secretPath+"\n"+keyHint)
	same(t, "ask", call("ask_secret", Msg{"name": "NEW", "why": "to test"}), secretPath+"\n"+keyHint)
	same(t, "none", call("key", Msg{"action": "use", "name": "x"}), "There is no key with this name.")
	same(t, "no name", call("key", Msg{"action": "use"}), "Give the name of the key")

	code, out, errOut := cli(t, "key", "use", "OPENAI")
	same(t, "mtty-key use", []any{code, out, errOut}, []any{0, secretPath + "\n", keyHint + "\n"})
	code, _, errOut = cli(t, "key", "use", "x")
	same(t, "mtty-key none", []any{code, errOut}, []any{1, "mtty-key: There is no key with this name.\n"})
	code, _, _ = cli(t, "key", "use")
	same(t, "usage", code, 2)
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
	same(t, "slow", h.keyCall(t.Context(), "use", "slow", "", "", "")["error"], apiNoAnswer)
	keyUserWait = time.Minute
	results := make(chan any, keyAsksMax)
	for range keyAsksMax {
		go func() { results <- h.keyCall(context.Background(), "use", "slow", "", "", "")["error"] }()
	}
	waiting := func() int { keyMu.Lock(); defer keyMu.Unlock(); return len(keyWaiters) }
	coreWait(t, "the requests", func() bool { return waiting() == keyAsksMax })
	same(t, "too many", h.keyCall(t.Context(), "list", "", "", "", "")["error"], "Too many requests for keys wait.")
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
	if strings.Contains(string(b), secretPath) || strings.Contains(string(b), "OPENAI") {
		t.Errorf("the log has a key: %s", b)
	}
}

func TestKeysScan(t *testing.T) {
	h := chatHub(t)
	gen := func(path string, more ...string) {
		_ = os.MkdirAll(filepath.Dir(path), 0o700)
		if b, err := exec.Command("ssh-keygen", append([]string{"-q", "-f", path}, more...)...).CombinedOutput(); err != nil {
			t.Fatal(string(b))
		}
	}
	ssh := filepath.Join(h.home, ".ssh")
	gen(filepath.Join(ssh, "id_a"), "-t", "ed25519", "-N", "", "-C", "me@pc")
	gen(filepath.Join(ssh, "locked"), "-t", "ecdsa", "-N", "secret", "-C", "x")
	_ = os.Remove(filepath.Join(ssh, "locked.pub"))
	writeFile(t, filepath.Join(ssh, "known_hosts"), "x", 0o600)
	for _, f := range []string{"projects/app/a.jks", "projects/a/b/c/d/deep.jks", ".android/debug.keystore", "projects/app/node_modules/n.jks"} {
		writeFile(t, filepath.Join(h.home, f), "x", 0o600)
	}
	// The login folders of the agents: nothing of them comes, also not through a link.
	for _, d := range append([]string{".claude", ".claude-work"}, keySkip...) {
		writeFile(t, filepath.Join(h.home, d, "x.jks"), "x", 0o600)
	}
	gen(filepath.Join(h.home, ".codex/key"), "-t", "ed25519", "-N", "")
	_ = os.Symlink(filepath.Join(h.home, ".codex/key"), filepath.Join(ssh, "linked"))

	r := h.scanKeys()
	list := r["ssh"].([]Msg)
	if len(list) != 2 {
		t.Fatalf("%v", list)
	}
	out, _ := exec.Command("ssh-keygen", "-lf", filepath.Join(ssh, "id_a.pub")).Output()
	same(t, "ssh", list[0], Msg{"path": filepath.Join(ssh, "id_a"), "type": "ssh-ed25519", "fingerprint": strings.Fields(string(out))[1], "comment": "me@pc"})
	same(t, "with a passphrase and no .pub", []any{list[1]["type"], strings.HasPrefix(list[1].Str("fingerprint"), "SHA256:")}, []any{"ecdsa-sha2-nistp256", true})
	got := []string{}
	for _, k := range r["keystores"].([]Msg) {
		rel, _ := filepath.Rel(h.home, k.Str("path"))
		got = append(got, rel)
	}
	same(t, "keystores", got, []string{".android/debug.keystore", "projects/app/a.jks"})
	same(t, "no gpg", r["gpg"], []Msg{})
	if b, _ := encodeJSON(r); strings.Contains(string(b), "PRIVATE") {
		t.Error("a secret goes out")
	}
}

func TestKeysScanGPG(t *testing.T) {
	h := chatHub(t)
	short, err := os.MkdirTemp("/tmp", "g") // the socket of gpg-agent
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(short)
	if b, err := exec.Command("gpg", "--homedir", short, "--batch", "--passphrase", "", "--quick-gen-key", "Me: X <me@x>", "ed25519", "sign").CombinedOutput(); err != nil {
		t.Skipf("gpg does not run here: %s", b)
	}
	_ = exec.Command("gpgconf", "--homedir", short, "--kill", "all").Run()
	if b, err := exec.Command("cp", "-r", short, filepath.Join(h.home, ".gnupg")).CombinedOutput(); err != nil {
		t.Log(string(b))
	}
	list := h.scanGPGKeys()
	if len(list) != 1 || list[0]["name"] != "Me: X <me@x>" || len(list[0].Str("id")) != 16 {
		t.Errorf("%v", list)
	}
}

func TestAgentEnvIsSet(t *testing.T) {
	h := chatHub(t)
	has(t, "a session", strings.Join(h.sessionEnv("s", "/f"), "\n"), "SSH_AUTH_SOCK="+sshAgentSocket(h.configDir))
	has(t, "a helper", strings.Join(h.chatEnv(""), "\n"), "SSH_AUTH_SOCK=")
	c, err := dlgCommand(&dlgOpts{harness: "claude", prompt: "x"}, t.TempDir(), map[string]string{"SSH_AUTH_SOCK": "/s"})
	if err != nil {
		t.Fatal(err)
	}
	same(t, "the agent of a helper", []any{c.env["MTTY_AGENT"], c.env["SSH_AUTH_SOCK"]}, []any{"claude", "/s"})
	cmd, _ := h.harnessCommand("claude", newOpts{})
	has(t, "the shell after an agent is the one of the user", cmd, "; unset MTTY_AGENT; ")
}
