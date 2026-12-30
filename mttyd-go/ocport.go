package main

import (
	"cmp"
	"encoding/json"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
)

// OpenCode 2 runs a background server on a fixed port. Two Linux systems on one phone (mtty and mtty dev) share the
// network, so the second one cannot start its server. Then that system gets a free port in the config of OpenCode.

const openCodeDefaultPort = 49374

var openCodePortMu sync.Mutex

// openCodePort runs before a start of OpenCode. It writes only when another process holds the port.
func openCodePort(home string) {
	openCodePortMu.Lock()
	defer openCodePortMu.Unlock()
	path := filepath.Join(home, ".config", "opencode", "service.json")
	conf := map[string]any{}
	if raw, err := os.ReadFile(path); err == nil && json.Unmarshal(raw, &conf) != nil {
		return // not ours to overwrite
	}
	set, _ := conf["port"].(float64)
	port := cmp.Or(int(set), openCodeDefaultPort)
	if ln, err := net.Listen("tcp4", "127.0.0.1:"+strconv.Itoa(port)); err == nil {
		ln.Close()
		return
	}
	if openCodeServes(home, port) {
		return
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return
	}
	conf["port"] = ln.Addr().(*net.TCPAddr).Port
	ln.Close()
	if raw, err := json.MarshalIndent(conf, "", "  "); err == nil {
		_ = writeAtomicFile(path, raw, 0o600)
	}
}

// openCodeServes says if the server of this system holds the port: its state file names the port and its process lives.
func openCodeServes(home string, port int) bool {
	var state struct {
		URL string `json:"url"`
		PID int    `json:"pid"`
	}
	raw, err := os.ReadFile(filepath.Join(home, ".local", "state", "opencode", "service.json"))
	if err != nil || json.Unmarshal(raw, &state) != nil {
		return false
	}
	u, err := url.Parse(state.URL)
	if err != nil || u.Port() != strconv.Itoa(port) {
		return false
	}
	line, _ := os.ReadFile("/proc/" + strconv.Itoa(state.PID) + "/cmdline")
	return strings.Contains(string(line), "--service")
}
