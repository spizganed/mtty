package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

const (
	testProvKey  = "sk-provider-value-abcd1234"
	testProvName = "MTTY_KEY_MY_SERVER"
)

// provHub is keyHub with the socket of the provider keys, as a mttyd that just started, and an own provider in all three agents.
func provHub(t *testing.T, wait time.Duration) *Hub {
	t.Helper()
	h := keyHub(t)
	fresh := func() {
		provKeysMu.Lock()
		defer provKeysMu.Unlock()
		provKeys, provKeysIn = nil, make(chan struct{})
	}
	fresh()
	was := providerKeyWait
	providerKeyWait = wait
	t.Cleanup(func() { fresh(); providerKeyWait = was })
	go h.serveProviderKeys(t.Context())
	coreWait(t, "the socket", func() bool { return pathExists(providerKeySocket(h.configDir)) })
	writeText(t, filepath.Join(h.apPiDir(), "models.json"), emptyPiModels)
	writeText(t, filepath.Join(h.apOmpDir(), "models.json"), emptyPiModels)
	return h
}

func saveProv(t *testing.T, h *Hub, more Msg) Msg {
	t.Helper()
	m := Msg{"name": "My Server", "baseUrl": "https://example.com/v1", "models": []any{"m1"}}
	for k, v := range more {
		m[k] = v
	}
	r := h.apProviderRequest("provider-save", m)
	if r["error"] != nil {
		t.Fatal(r["error"])
	}
	return r
}

// The app has the key in its keyring: only then the line goes. All else in the file stays, also when the app gives it twice.
func TestProviderKeyLines(t *testing.T) {
	h := provHub(t, time.Second)
	file := h.apEnvFile()
	text := "# mine\nOPENCODE_API_KEY='go'\n\nMTTY_KEY_A='aaaa'\nMTTY_KEY_B='new'\nexport X=1\n"
	writeText(t, file, text)
	if err := os.Chmod(file, 0o640); err != nil {
		t.Fatal(err)
	}
	give := func(keys map[string]any) { h.handleKeysMsg(&Client{isApp: true}, "key-answer", Msg{"providers": keys}) }

	h.handleKeysMsg(&Client{}, "key-answer", Msg{"providers": map[string]any{"MTTY_KEY_A": "aaaa"}})
	same(t, "only the app gives keys", []any{readText(t, file), providerKeysCame()}, []any{text, false})
	give(map[string]any{}) // the keyring is locked or broken
	same(t, "not in the keyring", []any{readText(t, file), h.apEnvKey("MTTY_KEY_A")}, []any{text, "aaaa"})
	for range 2 {
		give(map[string]any{"MTTY_KEY_A": "aaaa", "MTTY_KEY_B": "old", "OPENCODE_API_KEY": "go", "MTTY_KEY_BAD": "a'b"})
		same(t, "one line goes", readText(t, file), "# mine\nOPENCODE_API_KEY='go'\n\nMTTY_KEY_B='new'\nexport X=1\n")
	}
	st, _ := os.Stat(file)
	same(t, "mode", st.Mode().Perm(), os.FileMode(0o640))
	same(t, "keys", []any{h.apEnvKey("MTTY_KEY_A"), h.apEnvKey("MTTY_KEY_B"), h.apEnvKey("MTTY_KEY_BAD")}, []any{"aaaa", "new", ""})
	if left, _ := filepath.Glob(filepath.Join(h.configDir, ".tmp-*")); len(left) > 0 {
		t.Error("left over:", left)
	}
	// A folder that takes no new file: the line stays.
	if os.Getuid() != 0 {
		_ = os.Chmod(h.configDir, 0o500)
		give(map[string]any{"MTTY_KEY_B": "new"})
		_ = os.Chmod(h.configDir, 0o700)
		same(t, "no write", h.apEnvKey("MTTY_KEY_B"), "new")
	}
}

// Save, hand over, change with no new key, remove: no answer and no log has the key.
func TestProviderKeyIsNowhere(t *testing.T) {
	h := provHub(t, time.Second)
	out := []Msg{saveProv(t, h, Msg{"key": testProvKey})}
	same(t, "on the disk until the app has it", strings.Contains(readText(t, h.apEnvFile()), testProvKey), true)
	h.takeProviderKeys(map[string]any{testProvName: testProvKey})
	out = append(out, saveProv(t, h, Msg{"id": "my-server", "models": []any{"m1", "m2"}}))
	row := out[1]["list"].([]Msg)[0]
	same(t, "row", []any{row["keySet"], row["last4"]}, []any{true, "1234"})
	out = append(out, h.keyCall(t.Context(), Msg{"what": "providers"}), h.apProviderRequest("provider-test", Msg{"id": "my-server", "baseUrl": "https://other.example.com"}))
	for _, m := range out {
		if b, _ := json.Marshal(m); bytes.Contains(b, []byte(testProvKey)) {
			t.Errorf("an answer has the key: %v", m["t"])
		}
	}
	_ = filepath.WalkDir(h.home, func(p string, d os.DirEntry, _ error) error {
		if d != nil && d.Type().IsRegular() && strings.Contains(readText(t, p), testProvKey) {
			t.Error("a file has the key:", p)
		}
		return nil
	})
	if err := h.apProviderRemove("my-server"); err != nil || h.apEnvKey(testProvName) != "" {
		t.Error("not removed", err)
	}
}

// A save before the app gave its keys must not take the key out of the configs.
func TestProviderSaveBeforeTheKeys(t *testing.T) {
	h := provHub(t, time.Second)
	saveProv(t, h, Msg{"key": testProvKey})
	h.takeProviderKeys(map[string]any{testProvName: testProvKey})
	provKeysMu.Lock()
	provKeys, provKeysIn = nil, make(chan struct{}) // a new mttyd
	provKeysMu.Unlock()
	if _, err := h.apProviderSave(Msg{"id": "my-server", "name": "x", "baseUrl": "https://example.com/v1", "models": []any{"m1"}}); err == nil {
		t.Error("saved with no key")
	}
	same(t, "the config names it", providerKeyNames(h.home, h.configDir, "opencode", ""), []string{testProvName})
	for _, id := range []string{"pi", "pimono", "opencode"} {
		same(t, "sign-in of "+id, ssToolSignedIn(h.home, id), nil)
	}
}

func TestProviderKeysWait(t *testing.T) {
	h := provHub(t, 1500*time.Millisecond)
	ask := func(agent string) (map[string]string, string, time.Duration) {
		env, began := map[string]string{testProvName: "stale"}, time.Now()
		why := addProviderKeys(agent, h.home, env)
		return env, why, time.Since(began)
	}
	if _, why, took := ask("opencode"); why != "" || took > 500*time.Millisecond {
		t.Error("no own provider waits:", why, took)
	}
	saveProv(t, h, Msg{"key": testProvKey})
	h.takeProviderKeys(map[string]any{testProvName: testProvKey})
	provKeysMu.Lock()
	provKeys, provKeysIn = nil, make(chan struct{}) // a new mttyd, the app is not there yet
	provKeysMu.Unlock()
	if _, why, took := ask("codex"); why != "" || took > 500*time.Millisecond {
		t.Error("codex waits:", why, took)
	}
	env, why, took := ask("pi")
	if !strings.Contains(why, testProvName) || env[testProvName] != "" || took < time.Second || took > 4*time.Second {
		t.Error("the end of the wait:", why, env, took)
	}
	providerKeyWait = 10 * time.Second
	// The app connects while the agents wait: mttyd gets the keys, and it asks an app that is there already.
	time.AfterFunc(300*time.Millisecond, func() { h.takeProviderKeys(map[string]any{testProvName: testProvKey, "MTTY_KEY_OTHER": "x"}) })
	for _, agent := range []string{"pi", "pimono", "opencode"} {
		env, why, _ = ask(agent)
		same(t, agent, []any{why, env}, []any{"", map[string]string{testProvName: testProvKey}})
	}
	provKeysMu.Lock()
	provKeys, provKeysIn = nil, make(chan struct{})
	provKeysMu.Unlock()
	keyApp(t, h, "okhttp/5.0", func(m Msg) Msg {
		if m.Str("what") != "providers" {
			return nil
		}
		return Msg{"ok": true, "providers": Msg{testProvName: testProvKey}}
	})
	env, why, _ = ask("pi")
	same(t, "asked", []any{why, env[testProvName]}, []any{"", testProvKey})
	// Removed in Settings, Keys: at once, with no wait.
	h.takeProviderKeys(map[string]any{})
	env, why, took = ask("pi")
	if why != "" || env[testProvName] != "" || took > 500*time.Millisecond {
		t.Error("removed:", why, env, took)
	}
	// A line that did not move wins.
	writeText(t, h.apEnvFile(), testProvName+"='fromfile'\n")
	env, _, _ = ask("pi")
	same(t, "file", env[testProvName], "fromfile")
}

// A signal ends a bridge that waits, and the chat of a bridge says when the key did not come.
func TestProviderKeysInBridge(t *testing.T) {
	h := provHub(t, time.Second)
	saveProv(t, h, Msg{"key": testProvKey})
	if err := os.Remove(h.apEnvFile()); err != nil {
		t.Fatal(err)
	}
	r, dir := piTestBridge(t, map[string]string{"HOME": h.home})
	r.user("first")
	r.user("second")
	same(t, "the turn runs", r.result()["is_error"], false)
	notes := filepath.Join(dir, "chat.jsonl.jsonl")
	waitUntil(5000, func() bool { return pathExists(notes) }) // the note can come just after the first result
	if got := chatTexts(transcriptItems(t, notes)); !strings.Contains(got, "did not give the key") {
		t.Errorf("notes: %q", got)
	}
	providerKeyWait = 20 * time.Second
	sig, began := make(chan os.Signal, 1), time.Now()
	sig <- syscall.SIGTERM
	_, end := waitProviderKeys("pimono", h.home, map[string]string{}, sig)
	same(t, "signal", []any{end, time.Since(began) < 2*time.Second}, []any{syscall.SIGTERM, true})
}

// The start scripts, with a mttyd that is this test: the agent has the key, and no command line does.
func TestProviderKeysInScripts(t *testing.T) {
	h := provHub(t, 5*time.Second)
	saveProv(t, h, Msg{"key": testProvKey})
	h.takeProviderKeys(map[string]any{testProvName: testProvKey})
	h.writeAgentScripts(true)
	bin := filepath.Join(t.TempDir(), "mttyd")
	writeText(t, bin, fmt.Sprintf("#!/bin/sh\nshift\nPROV_RUN=1 exec %s -test.run='^TestProviderRunHelper$' -- \"$@\"\n", shellQuote(testBinary(t))))
	_ = os.Chmod(bin, 0o755)
	for script, prog := range map[string]string{"omp.sh": "omp", "pimono.sh": "pi", "opencode.sh": "opencode"} {
		path := filepath.Join(h.configDir, script)
		text := strings.ReplaceAll(readText(t, path), shellQuote(testBinary(t)), shellQuote(bin))
		if strings.Contains(text, "@MTTYD@") {
			t.Fatal(script, "has a template mark")
		}
		writeText(t, path, text)
		file := filepath.Join(h.home, ".local/bin", prog)
		writeText(t, file, "#!/bin/sh\n[ \"$1\" = --version ] && exit 0\necho \"$"+testProvName+"|$*\"\n")
		_ = os.Chmod(file, 0o755)
		cmd := exec.Command("sh", path, "--model", "a b")
		cmd.Env = append(os.Environ(), "PATH="+filepath.Join(h.home, ".local/bin")+":"+os.Getenv("PATH"))
		out, err := cmd.CombinedOutput()
		if err != nil {
			t.Error(script, err)
		}
		same(t, script, string(out), testProvKey+"|--model a b\n")
	}
	if code := runWithProviderKeys([]string{"pi", "env"}); code != 2 {
		t.Error("another program got the keys")
	}
}

// TestProviderRunHelper is no test: it is `mttyd pi-bridge run` of the test above.
func TestProviderRunHelper(t *testing.T) {
	if os.Getenv("PROV_RUN") == "" {
		t.Skip("only as a program")
	}
	for i, a := range os.Args {
		if a == "--" {
			os.Exit(runPiBridge(os.Args[i+1:]))
		}
	}
}
