package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"maps"
	"net"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
)

// The keys of own providers. The keyring of the app keeps them (keys/KeyDesk.kt). The app hands all of them over when it
// connects and after each change; mttyd holds them in memory only. The configs of OpenCode, pi and Oh My Pi name a variable
// (MTTY_KEY_<ID>), and a program of mttyd that starts one of these agents gets the value over a socket of its own: never over
// the links, a command line or a file. A line of opencode.env that did not move to the keyring still wins.

const providerKeyPrefix = "MTTY_KEY_"

var (
	providerKeyRe = regexp.MustCompile(`\b` + providerKeyPrefix + `[A-Z0-9_]+`)
	// How long the start of an agent waits for the app, when the agent has an own provider.
	providerKeyWait = 20 * time.Second

	provKeysMu sync.Mutex
	provKeys   map[string]string
	provKeysIn = make(chan struct{}) // closed when the app gave them the first time
)

func providerKeysCame() bool {
	select {
	case <-provKeysIn:
		return true
	default:
		return false
	}
}

// takeProviderKeys takes all keys from the app. A line of opencode.env goes only when the app read the same value back from its
// keyring: that is what it sends.
func (h *Hub) takeProviderKeys(given map[string]any) {
	keys := map[string]string{}
	for name, v := range given {
		if s, _ := v.(string); s != "" && providerKeyRe.FindString(name) == name && apCheckKey(s) == nil {
			keys[name] = s
		}
	}
	apProvMu.Lock()
	defer apProvMu.Unlock()
	provKeysMu.Lock()
	changed := !maps.Equal(provKeys, keys)
	provKeys = keys
	if !providerKeysCame() {
		close(provKeysIn)
	}
	provKeysMu.Unlock()
	if err := dropEnvLines(h.apEnvFile(), keys); err != nil {
		h.logError("provider keys", err.Error())
	}
	if changed {
		clearModelCache()
	}
}

func envLineKey(line string) (name, value string) {
	name, value, _ = strings.Cut(line, "=")
	return name, strings.Trim(value, "'")
}

// dropEnvLines takes the lines with these names and values out of the file. The rest and the mode stay as they are.
func dropEnvLines(path string, keys map[string]string) error {
	if real, err := filepath.EvalSymlinks(path); err == nil {
		path = real
	}
	b, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	} else if err != nil {
		return err
	}
	lines := strings.Split(string(b), "\n")
	left := slices.DeleteFunc(slices.Clone(lines), func(l string) bool {
		name, value := envLineKey(l)
		return value != "" && keys[name] == value
	})
	if len(left) == len(lines) {
		return nil
	}
	st, err := os.Stat(path)
	if err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(path), ".tmp-*")
	if err != nil {
		return err
	}
	_, err = tmp.WriteString(strings.Join(left, "\n"))
	// On the disk before the rename: a power loss must not take the other keys of the file.
	err = errors.Join(err, tmp.Chmod(st.Mode().Perm()), tmp.Sync(), tmp.Close())
	if err == nil {
		err = os.Rename(tmp.Name(), path)
	}
	if err != nil {
		_ = os.Remove(tmp.Name())
	}
	return err
}

// providerKeyNames gives the variables that the config of an agent names. Only these three agents have own providers.
// piDir: the folder of another account of pi or Oh My Pi, or "".
func providerKeyNames(home, conf, agent, piDir string) []string {
	dir, files := filepath.Join(home, ".config", "opencode"), []string{"opencode.json", "opencode.jsonc"}
	switch agent {
	case "opencode":
	case "pi":
		dir, files = filepath.Join(conf, "omp-agent"), []string{"models.yml", "models.yaml", "models.json"}
	case "pimono":
		dir, files = filepath.Join(conf, "pi-agent"), []string{"models.json"}
	default:
		return nil
	}
	if agent != "opencode" && piDir != "" {
		dir = piDir
	}
	var names []string
	for _, f := range files {
		b, _ := os.ReadFile(filepath.Join(dir, f))
		names = append(names, providerKeyRe.FindAllString(string(b), -1)...)
	}
	slices.Sort(names)
	return slices.Compact(names)
}

// ---- the socket

func providerKeySocket(conf string) string { return filepath.Join(conf, "provider-keys.sock") }

type providerKeyAnswer struct {
	Came bool              `json:"came"` // the app gave its keys
	Keys map[string]string `json:"keys"`
}

func (h *Hub) serveProviderKeys(ctx context.Context) {
	ln, err := listenSocket(providerKeySocket(h.configDir))
	if err != nil {
		h.logError("provider keys", err.Error())
	}
	if ln == nil {
		return
	}
	stop := context.AfterFunc(ctx, func() { _ = ln.Close() })
	defer stop()
	for {
		conn, err := ln.Accept()
		if err != nil {
			if ctx.Err() == nil && !errors.Is(err, net.ErrClosed) {
				time.Sleep(100 * time.Millisecond)
				continue
			}
			return
		}
		h.spawn("provider keys", func() {
			defer conn.Close()
			_ = conn.SetDeadline(time.Now().Add(providerKeyWait + 5*time.Second))
			var names []string
			if json.NewDecoder(bufio.NewReader(conn)).Decode(&names) == nil {
				_ = json.NewEncoder(conn).Encode(h.giveProviderKeys(ctx, names))
			}
		})
	}
}

// giveProviderKeys waits for the app when it did not give its keys yet.
func (h *Hub) giveProviderKeys(ctx context.Context, names []string) providerKeyAnswer {
	if !providerKeysCame() {
		for _, c := range h.clientList(func(c *Client) bool { return c.isApp }) {
			_ = c.SendJSON(Msg{"t": "key-ask", "req": 0, "what": "providers"})
		}
		select {
		case <-provKeysIn:
		case <-time.After(providerKeyWait):
		case <-ctx.Done():
		}
	}
	provKeysMu.Lock()
	defer provKeysMu.Unlock()
	a := providerKeyAnswer{providerKeysCame(), map[string]string{}}
	for _, n := range names {
		if v := provKeys[n]; v != "" {
			a.Keys[n] = v
		}
	}
	return a
}

// ---- the programs that start an agent

// addProviderKeys puts the keys that the config of the agent names into env. An agent with no own provider does not wait. why is
// a text for the user when a key did not come in time: the agent starts without it.
func addProviderKeys(agent, home string, env map[string]string) (why string) {
	conf := filepath.Join(home, ".config", "mtty")
	names := providerKeyNames(home, conf, agent, env["MTTY_PI_AGENT_DIR"])
	if len(names) == 0 {
		return ""
	}
	file, _ := os.ReadFile(filepath.Join(conf, "opencode.env"))
	for line := range strings.SplitSeq(string(file), "\n") {
		if name, value := envLineKey(line); value != "" && slices.Contains(names, name) {
			env[name] = value
			names = slices.DeleteFunc(names, func(n string) bool { return n == name })
		}
	}
	if len(names) == 0 {
		return ""
	}
	a := askProviderKeys(conf, names)
	for _, n := range names {
		if delete(env, n); a.Keys[n] != "" {
			env[n] = a.Keys[n]
		}
	}
	if a.Came {
		return ""
	}
	return fmt.Sprintf("The mtty app did not give the key of an own provider (%s). Open mtty, then close this chat and open it again.", strings.Join(names, ", "))
}

// askProviderKeys asks mttyd, also one that starts just now. It ends after providerKeyWait.
func askProviderKeys(conf string, names []string) (a providerKeyAnswer) {
	end := time.Now().Add(providerKeyWait)
	for ; time.Now().Before(end); time.Sleep(200 * time.Millisecond) {
		conn, err := net.DialTimeout("unix", providerKeySocket(conf), time.Second)
		if err != nil {
			continue
		}
		_ = conn.SetDeadline(end.Add(time.Second)) // the answer of mttyd after its own wait
		err = json.NewEncoder(conn).Encode(names)
		if err == nil {
			err = json.NewDecoder(conn).Decode(&a)
		}
		_ = conn.Close()
		if err == nil {
			return a
		}
	}
	return providerKeyAnswer{}
}

// waitProviderKeys is addProviderKeys for a bridge: a signal ends the wait.
func waitProviderKeys(agent, home string, env map[string]string, sig <-chan os.Signal) (why string, end os.Signal) {
	with, done := maps.Clone(env), make(chan string, 1)
	go func() { done <- addProviderKeys(agent, home, with) }()
	select {
	case why = <-done:
		maps.DeleteFunc(env, func(k, _ string) bool { _, ok := with[k]; return !ok })
		maps.Copy(env, with)
		return why, nil
	case s := <-sig:
		return "", s
	}
}

// providerKeysDone tells the start script of pi that its bridge asked already.
const providerKeysDone = "MTTY_PI_KEYS"

// runWithProviderKeys is `mttyd pi-bridge run <agent> <program> [args]`, for the start scripts: this process becomes the program
// and has the keys in its environment. It prints no key, and runs only the program of the agent.
func runWithProviderKeys(args []string) int {
	if len(args) < 2 || filepath.Base(args[1]) != map[string]string{"opencode": "opencode", "pi": "omp", "pimono": "pi"}[args[0]] {
		fmt.Fprintln(os.Stderr, "usage: mttyd pi-bridge run opencode|pi|pimono <program> [args]")
		return 2
	}
	env := envMap()
	if env[providerKeysDone] != "" {
		delete(env, providerKeysDone)
	} else if why := addProviderKeys(args[0], userHome(), env); why != "" {
		fmt.Fprintln(os.Stderr, "mtty: "+why)
	}
	err := syscall.Exec(lookPath(env, args[1]), args[1:], mapToEnvSlice(env))
	fmt.Fprintf(os.Stderr, "mtty: %s: %v\n", args[1], err)
	return 127
}
