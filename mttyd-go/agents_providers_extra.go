package main

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"math"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

const (
	apOCPath          = `export PATH="$HOME/.opencode/bin:$PATH"`
	apNodeDir         = "$HOME/.local/share/mtty/lfm3"
	apPiPkg           = "@earendil-works/pi-coding-agent"
	apCodexACPInstall = "npm install -g --omit=optional @agentclientprotocol/codex-acp"
	apAgentLogLines   = 120
	apActivePollMs    = int64(60_000)
	apLauncherMax     = int64(4096)

	apListTimeout = 15 * time.Second
	apTestTimeout = 30 * time.Second

	apBadURL   = "Enter the base URL, for example https://api.example.com/v1."
	apNotHTTPS = "Use https. Plain http works only for this phone and for addresses of your own network."
	apKeyAgain = "Paste the key again: the address changed, and a saved key only goes to its own address."
	apNotAPI   = "The server answers, but not like an API of this format. Check the base URL and the format."
)

var (
	apReANSI     = regexp.MustCompile("\x1b\\[[0-9;]*m")
	apReBox      = regexp.MustCompile(`^[│◇◆└┌●○\s]+`)
	apReTargetOK = regexp.MustCompile(`^[0-9A-Za-z_ .+\-/:()]{1,80}$`)

	apReservedProviders = map[string]bool{
		"anthropic": true, "openai": true, "google": true, "openrouter": true,
		"deepseek": true, "opencode": true, "opencode-go": true, "github-copilot": true,
		"groq": true, "mistral": true, "xai": true, "cerebras": true,
		"zai": true, "amazon-bedrock": true,
	}

	apPlanners  = []string{"Gemini 4 Neon", "Gemini 4 Carbon", "Claude Opus 5.5"}
	apExecutors = []string{"Gemini 4 Hydrogen", "Gemini 4 Neon", "Claude Sonnet 5.5"}

	apJobsMu    sync.Mutex
	apJobs      = make(map[string]apJob)
	apJobErrors = make(map[string]string)
	apJobLogs   = make(map[string][]string)
	apPiInstall *string

	apAgyMu   sync.Mutex
	apAgyPoll apAgyState

	apProvMu sync.Mutex
)

type apJob struct {
	what string
	line string
}

type apAgyState struct {
	busy  bool
	raw   map[string]any
	data  map[string]any
	at    int64
	fresh bool
	next  int64
}

type apInstalledSpec struct {
	exe []string
	dir string
	cmd string
}

type apAgentDef struct {
	id        string
	name      string
	about     string
	installed apInstalledSpec
	install   string
	remove    string
}

// handleAgentsProvidersExtraMsg handles agent install/remove/login, Antigravity usage/orchestrator,
// OpenCode auth list, window check, and custom OpenAI-compatible provider management.
func (h *Hub) handleAgentsProvidersExtraMsg(c *Client, t string, m Msg) bool {
	switch t {
	case "agent-accounts", "agent-account-add", "agent-account-rename", "agent-account-remove", "agent-account-use":
		h.handleAgentAccountMsg(c, t, m)
		return true

	case "claude-account-rename":
		h.renameClaudeAccount(c, m)
		return true

	case "agent-install":
		if err := h.apAgentRun(strings.TrimSpace(m.Str("id")), "install"); err != nil {
			c.SendError(err.Error())
		}
		return true

	case "agent-remove":
		if err := h.apAgentRun(strings.TrimSpace(m.Str("id")), "remove"); err != nil {
			c.SendError(err.Error())
		}
		return true

	case "agent-login-start":
		id := m.Str("id")
		var target, action string
		if v, ok := m["target"].(string); ok && v != "" {
			target = v
		}
		if v, ok := m["action"].(string); ok && v != "" {
			action = v
		}
		sess, err := h.apAgentLoginStart(id, target, action)
		if err != nil {
			c.SendError(err.Error())
			return true
		}
		_ = c.SendJSON(Msg{"t": "created", "session": sess})
		_ = c.SendJSON(Msg{"t": "agent-login", "id": m["id"], "kind": "terminal", "session": sess})
		return true

	case "agy-usage":
		go func() {
			r := Msg{"t": "agy-usage"}
			for k, v := range h.apAgyUsage(true) {
				r[k] = v
			}
			_ = c.SendJSON(r)
		}()
		return true

	case "agy-orchestrator":
		r := h.apOrchestratorState()
		r["t"] = "agy-orchestrator"
		_ = c.SendJSON(r)
		return true

	case "agy-orchestrator-set":
		r, err := h.apOrchestratorSave(apOptStr(m, "planner"), apOptStr(m, "executor"))
		if err != nil {
			c.SendError(err.Error())
			return true
		}
		r["t"] = "agy-orchestrator"
		_ = c.SendJSON(r)
		return true

	case "oc-auth-list":
		go func() {
			openCodePort(h.home)
			out, _, _ := apRunOut(20*time.Second, "sh", "-c", apOCPath+"; opencode auth list 2>&1")
			rawLines := strings.Split(out, "\n")
			lines := make([]string, 0, 40)
			for _, l := range rawLines {
				clean := apReBox.ReplaceAllString(apReANSI.ReplaceAllString(l, ""), "")
				clean = strings.TrimSpace(clean)
				if clean == "" {
					continue
				}
				lines = append(lines, clean)
				if len(lines) >= 40 {
					break
				}
			}
			_ = c.SendJSON(Msg{"t": "ocauth-list", "lines": lines})
		}()
		return true

	case "window":
		sess := strings.TrimSpace(m.Str("session"))
		if sess == "" {
			c.mu.Lock()
			sess = c.attached
			c.mu.Unlock()
		}
		harness := m.Str("harness")
		info := h.sessionByName(sess)
		if info == nil {
			c.SendError("can't find session: " + sess)
			return true
		}
		if info.Window == harness {
			return true
		}
		c.SendError(fmt.Sprintf("This chat runs one program. Start a new chat for %s.", harness))
		return true

	case "provider-save", "provider-remove", "provider-models", "provider-test":
		msgCopy := make(Msg, len(m))
		for k, v := range m {
			msgCopy[k] = v
		}
		go func() {
			r := h.apProviderRequest(t, msgCopy)
			_ = c.SendJSON(r)
		}()
		return true
	}
	return false
}

// ---- shared helpers ----

func apOptStr(m Msg, k string) *string {
	v, ok := m[k].(string)
	if !ok || v == "" {
		return nil
	}
	return &v
}

func apRunOut(timeout time.Duration, prog string, args ...string) (string, string, bool) {
	return apRunOutEnv(timeout, nil, prog, args...)
}

func apRunOutEnv(timeout time.Duration, env []string, prog string, args ...string) (string, string, bool) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	cmd := exec.CommandContext(ctx, prog, args...)
	cmd.Env = env
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	// The time limit ends the children of a shell too, and a child that keeps the output open cannot hold up Run.
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.Cancel = func() error { return syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL) }
	err := apRunDone(cmd)
	return stdout.String(), stderr.String(), err == nil
}

// apWaitDelay: how long the output of a program may stay open after its end (a child in the background holds it).
const apWaitDelay = 2 * time.Second

func apRunDone(cmd *exec.Cmd) error {
	cmd.WaitDelay = apWaitDelay
	err := cmd.Run()
	if errors.Is(err, exec.ErrWaitDelay) {
		return nil // the program itself ended well
	}
	return err
}

// apChunks gives each chunk of output to a function.
type apChunks func([]byte)

func (f apChunks) Write(p []byte) (int, error) {
	f(p)
	return len(p), nil
}

func apWritePrivate(path string, data []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	tmp := fmt.Sprintf("%s.tmp.%d.%d", path, os.Getpid(), time.Now().UnixNano())
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	if err := os.Chmod(tmp, 0o600); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

func apWriteAtomic(path string, data []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	mode := os.FileMode(0o644)
	if st, err := os.Stat(path); err == nil {
		mode = st.Mode().Perm()
	}
	tmp := fmt.Sprintf("%s.tmp.%d.%d", path, os.Getpid(), time.Now().UnixNano())
	if err := os.WriteFile(tmp, data, mode); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

func apReadObject(path string) (map[string]any, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return map[string]any{}, nil
		}
		return nil, err
	}
	if len(bytes.TrimSpace(b)) == 0 {
		return map[string]any{}, nil
	}
	var obj map[string]any
	if err := json.Unmarshal(b, &obj); err != nil {
		return nil, err
	}
	if obj == nil {
		return map[string]any{}, nil
	}
	return obj, nil
}

func apReadJSONSilent(path string) map[string]any {
	obj, err := apReadObject(path)
	if err != nil {
		return map[string]any{}
	}
	return obj
}

func apWriteJSONObject(path string, obj map[string]any) error {
	b, err := json.MarshalIndent(obj, "", "  ")
	if err != nil {
		return err
	}
	return apWriteAtomic(path, append(b, '\n'))
}

func apTruncRunes(s string, max int) string {
	r := []rune(s)
	if len(r) <= max {
		return s
	}
	return string(r[:max])
}

// ---- agents: definitions, install, remove, login ----

func apFromURL(url, name, run, args string) string {
	extra := ""
	if args != "" {
		extra = " " + args
	}
	return fmt.Sprintf("curl -fsSL --connect-timeout 15 --speed-limit 1000 --speed-time 60 %s -o /tmp/mtty-%s-install.sh && %s /tmp/mtty-%s-install.sh%s </dev/null", url, name, run, name, extra)
}

func apOpenCodeInstall() string {
	return apFromURL("https://raw.githubusercontent.com/anomalyco/opencode/refs/heads/dev/install", "opencode", "bash", "")
}

// apNodeSetup puts a node with npm on PATH. Its own one (200 MB) comes only to a system that has none of version 22 or newer.
func apNodeSetup() string {
	return fmt.Sprintf(`if [ ! -x "%s/node/bin/npm" ] && ! { command -v npm >/dev/null && node -e 'process.exit(parseInt(process.versions.node) < 22 ? 1 : 0)'; } 2>/dev/null; then
  echo "Downloading Node.js."
  case "$(uname -m)" in x86_64|amd64) NA=x64 ;; *) NA=arm64 ;; esac
  NU=https://nodejs.org/dist/latest-v22.x
  NSUM=$(curl -fsSL --connect-timeout 15 --speed-limit 1000 --speed-time 60 "$NU/SHASUMS256.txt" | grep " node-v22[0-9.]*-linux-$NA.tar.gz$" | head -1)
  [ -n "$NSUM" ] || { echo "Node.js: no download for linux-$NA."; exit 1; }
  NODE=${NSUM##* }
  NT=$(mktemp -d)
  if curl -fsSL --connect-timeout 15 --speed-limit 1000 --speed-time 60 "$NU/$NODE" -o "$NT/$NODE" && (cd "$NT" && echo "$NSUM" | sha256sum -c - >/dev/null); then
    rm -rf "%s/node.new" && mkdir -p "%s/node.new" && tar -xzf "$NT/$NODE" -C "%s/node.new" --strip-components=1 &&
      rm -rf "%s/node" && mv "%s/node.new" "%s/node"; NR=$?
  else
    echo "Node.js: the download does not match its checksum."; NR=1
  fi
  rm -rf "$NT"
  [ "$NR" = 0 ] || exit 1
fi
export PATH="%s/node/bin:$PATH"`, apNodeDir, apNodeDir, apNodeDir, apNodeDir, apNodeDir, apNodeDir, apNodeDir, apNodeDir)
}

func apNpm() string {
	return fmt.Sprintf(`PATH="%s/node/bin:$PATH" npm`, apNodeDir)
}

func (h *Hub) apAgentDefs() []apAgentDef {
	npmRoot := filepath.Join(h.home, ".local", "lib", "node_modules")
	bin := func(n string) string { return filepath.Join(h.home, ".local", "bin", n) }
	ns := apNodeSetup()
	npm := apNpm()
	return []apAgentDef{
		{
			id:        "claude",
			name:      "Claude Code",
			about:     "Anthropic's coding agent. Needs a Claude plan or an API key.",
			installed: apInstalledSpec{exe: []string{bin("claude")}, cmd: "claude"},
			install:   apFromURL("https://claude.ai/install.sh", "claude", "bash", ""),
			remove:    `rm -rf "$HOME/.local/bin/claude" "$HOME/.local/share/claude"`,
		},
		{
			id:        "pi",
			name:      "Oh My Pi",
			about:     "Pi with tools built in: LSP, subagents, web search. It shares its keys with pi.",
			installed: apInstalledSpec{exe: []string{bin("omp")}},
			install:   "",
			remove:    `rm -f "$HOME/.local/bin/omp"`,
		},
		{
			id:        "pimono",
			name:      "pi",
			about:     "The small agent of Mario Zechner that Oh My Pi forks. It shares its keys with Oh My Pi.",
			installed: apInstalledSpec{exe: []string{bin("pi")}},
			install:   fmt.Sprintf("%s\nnpm install -g %s", ns, apPiPkg),
			remove:    fmt.Sprintf("%s uninstall -g %s", npm, apPiPkg),
		},
		{
			id:        "opencode",
			name:      "OpenCode",
			about:     "An open source agent. Free models need no account.",
			installed: apInstalledSpec{exe: []string{filepath.Join(h.home, ".opencode", "bin", "opencode")}, cmd: "opencode"},
			install:   fmt.Sprintf(`%s && mkdir -p "$HOME/.local/bin" && ln -sf "$HOME/.opencode/bin/opencode" "$HOME/.local/bin/opencode"`, apOpenCodeInstall()),
			remove:    `rm -rf "$HOME/.opencode" "$HOME/.local/bin/opencode"`,
		},
		{
			id:        "codex",
			name:      "Codex",
			about:     "OpenAI's coding agent. Needs a ChatGPT plan or an API key.",
			installed: apInstalledSpec{dir: filepath.Join(npmRoot, "@openai", "codex")},
			install:   fmt.Sprintf("%s\nnpm install -g @openai/codex\n%s", ns, apCodexACPInstall),
			remove:    fmt.Sprintf("%s uninstall -g @openai/codex @agentclientprotocol/codex-acp", npm),
		},
		{
			id:        "hermes",
			name:      "Hermes",
			about:     "The self-improving agent of Nous Research. Chat or terminal. Sign In sets its provider.",
			installed: apInstalledSpec{exe: []string{bin("hermes")}, cmd: "hermes"},
			install: fmt.Sprintf(
				"rm -rf \"$HOME\"/.hermes/installs/*/environments \"$HOME\"/.hermes/cache/pnpm/store \"$HOME\"/.hermes/cache/uv\n%s\n%s",
				// Its Node.js needs libatomic1, and its installer does not wait for the packages that mtty still installs after the setup.
				`if command -v apt-get >/dev/null && ! ldconfig -p | grep -q 'libatomic\.so\.1'; then apt-get -y -o DPkg::Lock::Timeout=1800 install --no-install-recommends libatomic1; fi`+"\n"+
					apFromURL("https://hermes-agent.nousresearch.com/install.sh", "hermes", "bash", "--non-interactive --skip-computer-use"),
				`test -x "$HOME/.local/bin/hermes" || { echo "The Hermes installer ended, but the hermes command is missing."; exit 1; }`,
			),
			remove: `rm -rf "$HOME/.hermes/hermes-agent" "$HOME/.local/bin/hermes"`,
		},
		{
			id:        "cursor",
			name:      "Cursor",
			about:     "Cursor's coding agent (cursor-agent). Chat or terminal. Needs a Cursor account: sign in on this page.",
			installed: apInstalledSpec{exe: []string{bin("cursor-agent")}},
			install:   apFromURL("https://cursor.com/install", "cursor", "bash", ""),
			remove:    `rm -rf "$HOME/.local/share/cursor-agent" "$HOME/.local/bin/cursor-agent" "$HOME/.local/bin/agent"`,
		},
		{
			id:        "grok",
			name:      "Grok",
			about:     "xAI's coding agent (Grok Build). Chat or terminal. Sign in on this page, or put XAI_API_KEY in ~/.config/mtty/omp.env.",
			installed: apInstalledSpec{exe: []string{bin("grok")}},
			install:   fmt.Sprintf("%s\nnpm install -g @xai-official/grok\nln -sf \"$HOME/.grok/bin/grok\" \"$HOME/.local/bin/grok\"\ntest -x \"$HOME/.local/bin/grok\"", ns),
			remove:    fmt.Sprintf("%s uninstall -g @xai-official/grok; rm -f \"$HOME/.local/bin/grok\"", npm),
		},
		{
			id:        "deepseek",
			name:      "DeepSeek",
			about:     "DeepSeek Harness (dsh), the agent of DeepSeek. Chat only. Put a DeepSeek key in ~/.dsh/.env (DEEPSEEK_API_KEY), or another provider in ~/.dsh/cordis.patch.yml.",
			installed: apInstalledSpec{dir: filepath.Join(npmRoot, "@deepseek-ai", "dsh")},
			install:   fmt.Sprintf("%s\nnpm install -g @deepseek-ai/dsh@latest", ns),
			remove:    fmt.Sprintf("%s uninstall -g @deepseek-ai/dsh", npm),
		},
		{
			id:        "antigravity",
			name:      "Antigravity",
			about:     "Google's terminal coding agent (agy). It replaced Gemini CLI. Chat or terminal. Sign in with a Google account in the terminal, or add a Google Gemini key in the Oh My Pi accounts.",
			installed: apInstalledSpec{exe: []string{bin("agy")}, cmd: "agy"},
			install:   apFromURL("https://antigravity.google/cli/install.sh", "antigravity", "bash", ""),
			remove:    `rm -f "$HOME/.local/bin/agy"`,
		},
	}
}

func apDeadLauncher(f string) bool {
	b, err := os.ReadFile(f)
	if err != nil {
		return false
	}
	text := string(b)
	if !strings.HasPrefix(text, "#!") {
		return false
	}
	for _, line := range strings.Split(text, "\n") {
		trim := strings.TrimSpace(line)
		if !strings.HasPrefix(trim, "exec ") {
			continue
		}
		fields := strings.Fields(strings.TrimPrefix(trim, "exec "))
		if len(fields) == 0 {
			continue
		}
		target := strings.Trim(fields[0], `"`)
		if strings.HasPrefix(target, "/") {
			if _, err := os.Stat(target); err != nil {
				return true
			}
		}
	}
	return false
}

func apIsExecutable(f string) bool {
	st, err := os.Stat(f)
	if err != nil || !st.Mode().IsRegular() || st.Mode().Perm()&0o111 == 0 {
		return false
	}
	if st.Size() <= apLauncherMax && apDeadLauncher(f) {
		return false
	}
	return true
}

func apAgentInstalled(spec apInstalledSpec, pathEnv string) bool {
	for _, f := range spec.exe {
		if apIsExecutable(f) {
			return true
		}
	}
	if spec.dir != "" {
		if st, err := os.Stat(spec.dir); err == nil && st.IsDir() {
			return true
		}
	}
	if spec.cmd != "" {
		for _, dir := range strings.Split(pathEnv, ":") {
			if dir != "" && apIsExecutable(filepath.Join(dir, spec.cmd)) {
				return true
			}
		}
	}
	return false
}

func apAgentKeyInfo(id string) (name, file string, ok bool) {
	if id == "deepseek" {
		return "DEEPSEEK_API_KEY", ".dsh/.env", true
	}
	return "", "", false
}

func (h *Hub) apAgentKeySet(id string) bool {
	name, file, ok := apAgentKeyInfo(id)
	if !ok {
		return false
	}
	b, err := os.ReadFile(filepath.Join(h.home, file))
	if err != nil {
		return false
	}
	prefix := name + "="
	for _, line := range strings.Split(string(b), "\n") {
		if strings.HasPrefix(line, prefix) {
			val := strings.TrimPrefix(line, prefix)
			if len(val) > 0 && val[0] != ' ' && val[0] != '\t' && val[0] != '\r' {
				return true
			}
		}
	}
	return false
}

func (h *Hub) apAgentLogin(id string) string {
	usage := filepath.Join(h.configDir, "agy-usage")
	switch id {
	case "codex":
		return "codex login --device-auth"
	case "grok":
		return "grok login --device-auth"
	case "cursor":
		return "cursor-agent login"
	case "antigravity":
		return fmt.Sprintf(`cd "%s" && sh "%s"`, usage, filepath.Join(h.configDir, "agy.sh"))
	case "hermes":
		return "hermes model"
	case "pi":
		return fmt.Sprintf(`cd "%s" && sh "%s"`, usage, filepath.Join(h.configDir, "omp.sh"))
	case "pimono":
		return fmt.Sprintf(`cd "%s" && sh "%s"`, usage, filepath.Join(h.configDir, "pimono.sh"))
	case "opencode":
		return "opencode auth"
	default:
		return ""
	}
}

func (h *Hub) apLoginCommand(id, target, action string) (string, error) {
	for _, a := range h.loadClaudeAccounts() {
		if a.Harness == id {
			if id == "claude" {
				return "claude auth login", nil
			}
			return fmt.Sprintf(`CLAUDE_CONFIG_DIR="%s" claude auth login`, a.Dir), nil
		}
	}
	if id == "opencode" {
		if action == "" {
			action = "login"
		}
		if action != "login" && action != "logout" {
			return "", errors.New("bad action")
		}
		if target != "" && !apReTargetOK.MatchString(target) {
			return "", errors.New("bad target")
		}
		openCodePort(h.home)
		cmd := apOCPath + "; opencode auth " + action
		if target != "" {
			cmd += fmt.Sprintf(` "%s"`, target)
		}
		return cmd, nil
	}
	cmd := h.apAgentLogin(id)
	if cmd == "" {
		return "", fmt.Errorf("no sign-in for %s", id)
	}
	// target: the account to sign in; none: the one in use.
	if _, ok := accountAgents[id]; ok {
		set := h.agentAccountSet(id)
		acc := cmp.Or(target, set.Active, "main")
		if !set.has(acc) {
			return "", errors.New("No such account")
		}
		if words, _ := h.accountEnv(id, acc); words != nil {
			if err := h.shareAccount(id, acc); err != nil {
				return "", err
			}
			cmd = "(export " + strings.Join(words, " ") + "; " + cmd + ")"
		}
	}
	return cmd, nil
}

func (h *Hub) apAgentLoginStart(id, target, action string) (string, error) {
	cmdStr, err := h.apLoginCommand(id, target, action)
	if err != nil {
		return "", err
	}
	_ = os.MkdirAll(filepath.Join(h.configDir, "agy-usage"), 0o700)
	openURL := filepath.Join(h.configDir, "open-url.sh")
	if err := os.WriteFile(openURL, []byte("#!/bin/sh\nexec mtty-api open \"$1\"\n"), 0o755); err != nil {
		return "", err
	}
	_ = os.Chmod(openURL, 0o755)

	suffix := id
	if strings.HasPrefix(id, "claude_") {
		suffix = "claude-" + strings.TrimPrefix(id, "claude_")
	}
	name := "sign-in-" + suffix
	loginScript := fmt.Sprintf(`export PATH="$HOME/.local/bin:$PATH" BROWSER="%s"; %s; exec "${SHELL:-bash}"`, openURL, cmdStr)
	cmd := exec.Command("sh", "-c", loginScript)
	cmd.Dir = h.home

	statusFile := filepath.Join(h.cacheDir, "status", fmt.Sprintf("%s.shell.json", name))
	_ = os.MkdirAll(filepath.Dir(statusFile), 0o700)
	cmd.Env = append(os.Environ(),
		"MTTY_STATUS="+statusFile,
		"MTTY_SESSION="+name,
		"TERM=xterm-256color",
		"COLORTERM=truecolor",
	)

	h.mu.Lock()
	h.sessGen[name]++
	gen := h.sessGen[name]
	info := &SessionInfo{
		Name:       name,
		Path:       h.home,
		Window:     "shell",
		Title:      name,
		Busy:       false,
		Headless:   false,
		Ready:      true,
		StatusFile: statusFile,
		Gen:        gen,
	}
	h.mu.Unlock()

	// Before the start: a program that ends at once finds its watchers there and ends them. StartPTY lists the session.
	old := h.sessionByName(name)
	h.chat.OnSessionCreated(info)
	h.chat.StartStatusWatcher(info)
	if err := h.pty.StartPTY(info, cmd, 0, 0, ""); err != nil {
		if old != nil {
			h.chat.OnSessionCreated(old)
		} else {
			h.chat.OnSessionKilled(name)
		}
		return "", err
	}
	h.BroadcastSessions()
	h.spawn("sign-in", func() { h.watchSignIn(id, name, gen) })
	if id == "pi" || id == "pimono" {
		h.spawn("sign-in command", func() { h.typeLogin(name, gen) })
	}
	return name, nil
}

const (
	loginTick  = 300 * time.Millisecond
	loginRest  = 1500 * time.Millisecond // the screen stands still this long
	loginLimit = time.Minute
)

var (
	apReInputLine = regexp.MustCompile(`[─━]{20}`) // the frame of the input box of pi and Oh My Pi
	apReDialog    = regexp.MustCompile(`(?i)\b(enter|return)\b.{0,12}(select|confirm|continue)|\(y/n\)|do you trust|project trust`)
	apReToolLoad  = regexp.MustCompile(`(?i)downloading`)
	apReToolDone  = regexp.MustCompile(`(?i)installed|failed to download`)
)

// loginReady: pi or Oh My Pi shows its input box, with no question, and the tools of its first start are there. pi refuses a
// command before that.
func loginReady(screen string) bool {
	return apReInputLine.MatchString(screen) && !apReDialog.MatchString(screen) &&
		len(apReToolLoad.FindAllString(screen, -1)) <= len(apReToolDone.FindAllString(screen, -1))
}

// waitLoginReady looks at the screen until it is ready and stands still. false: the session ended (look says so) or the time is up.
func waitLoginReady(look func() (screen string, alive bool), tick, rest, limit time.Duration) bool {
	last, since := "", time.Now()
	for end := time.Now().Add(limit); time.Now().Before(end); time.Sleep(tick) {
		screen, alive := look()
		if !alive {
			return false
		}
		if screen != last {
			last, since = screen, time.Now()
		} else if loginReady(screen) && time.Since(since) >= rest {
			return true
		}
	}
	return false
}

// typeLogin types /login once into the terminal of a sign-in: pi has no command for it.
func (h *Hub) typeLogin(session string, gen int) {
	alive := func() bool { s := h.sessionByName(session); return s != nil && s.Gen == gen }
	if !waitLoginReady(func() (string, bool) { text, _ := h.pty.ScreenText(session); return text, alive() }, loginTick, loginRest, loginLimit) {
		return
	}
	if h.pty.WriteSession(session, []byte("/login")) {
		time.Sleep(pasteRest) // a Return in the same read can count as pasted text
		if alive() {
			h.pty.WriteSession(session, []byte("\r"))
		}
	}
}

const signInWatch = time.Hour

// watchSignIn tells the apps when a sign-in worked. Its terminal stays open after the login command, so the login files tell.
func (h *Hub) watchSignIn(id, session string, gen int) {
	if h.isClaude(id) {
		id = "claude"
	}
	was := h.agentSignedIn(id)
	accounts := func() string {
		if _, ok := accountAgents[id]; !ok {
			return ""
		}
		list, _ := h.agentAccountList(id)
		return fmt.Sprint(list)
	}
	wasAccounts := accounts()
	for end := time.Now().Add(signInWatch); time.Now().Before(end); {
		time.Sleep(2 * time.Second)
		if now := h.agentSignedIn(id); now != was {
			was = now
			clearModelCache()
			h.apTellAgents()
		}
		if now := accounts(); now != wasAccounts {
			wasAccounts = now
			clearModelCache()
			h.tellAgentAccounts(id)
			h.apTellAgents()
		}
		if s := h.sessionByName(session); s == nil || s.Gen != gen {
			break
		}
	}
	clearModelCache()
	h.apTellAgents()
}

func apCapsFor(kind string) Msg {
	switch kind {
	case "claude":
		return Msg{"chat": true, "terminal": true, "attach": true, "model": true, "effort": true, "subagents": true, "history": true, "resume": true, "slash": true, "stop": true}
	case "codex":
		return Msg{"chat": true, "terminal": true, "attach": true, "model": true, "effort": true, "subagents": true, "history": true, "resume": true, "slash": true, "stop": true}
	case "opencode":
		return Msg{"chat": true, "terminal": true, "attach": true, "model": true, "effort": true, "subagents": true, "history": true, "resume": true, "slash": true, "stop": true}
	case "pi":
		return Msg{"chat": true, "terminal": true, "attach": true, "model": true, "effort": true, "subagents": true, "history": true, "resume": true, "slash": true, "stop": true}
	case "hermes":
		return Msg{"chat": true, "terminal": true, "attach": true, "model": true, "effort": true, "subagents": false, "history": true, "resume": true, "slash": true, "stop": true}
	case "antigravity":
		return Msg{"chat": true, "terminal": true, "attach": true, "model": true, "effort": true, "subagents": true, "history": true, "resume": true, "slash": true, "stop": true}
	case "cursor":
		return Msg{"chat": true, "terminal": true, "attach": true, "model": true, "effort": true, "subagents": false, "history": true, "resume": true, "slash": true, "stop": true}
	case "grok":
		return Msg{"chat": true, "terminal": true, "attach": true, "model": true, "effort": true, "subagents": true, "history": true, "resume": true, "slash": true, "stop": true}
	case "deepseek":
		return Msg{"chat": true, "terminal": false, "attach": true, "model": true, "effort": true, "subagents": false, "history": true, "resume": true, "slash": true, "stop": true}
	default:
		return Msg{"chat": false, "terminal": true, "attach": false, "model": false, "effort": false, "subagents": false, "history": false, "resume": false, "slash": false, "stop": false}
	}
}

func (h *Hub) apAgentList() []Msg {
	pathEnv := os.Getenv("PATH")
	defs := h.apAgentDefs()

	out := make([]Msg, 0, len(defs))
	for _, a := range defs {
		apJobsMu.Lock()
		var busy any
		line := ""
		if a.id == "pi" && apPiInstall != nil {
			busy = "install"
			line = *apPiInstall
		} else if j, ok := apJobs[a.id]; ok {
			busy = j.what
			line = j.line
		}
		var errVal any
		if e, ok := apJobErrors[a.id]; ok {
			errVal = e
		}
		logLines := []string{}
		if busy != nil || errVal != nil {
			if l := apJobLogs[a.id]; len(l) > 0 {
				logLines = append(logLines, l...)
			}
		}
		apJobsMu.Unlock() // the output of an installer waits for it: no file work under it
		kind := a.id
		if kind == "pimono" {
			kind = "pi"
		}
		row := Msg{
			"id":        a.id,
			"name":      a.name,
			"about":     a.about,
			"caps":      apCapsFor(kind),
			"modes":     orEmpty(h.agentModes(a.id)),
			"login":     h.apAgentLogin(a.id) != "" && a.id != "opencode",
			"installed": apAgentInstalled(a.installed, pathEnv),
			"signedIn":  h.agentSignedIn(a.id),
			"busy":      busy,
			"line":      line,
			"error":     errVal,
			"log":       logLines,
		}
		if state, ok := h.activeSignedIn(a.id); ok {
			row["signedIn"] = state
		}
		if keyName, _, ok := apAgentKeyInfo(a.id); ok {
			row["key"] = keyName
			row["hasKey"] = h.apAgentKeySet(a.id)
		}
		out = append(out, row)
	}
	return out
}

func (h *Hub) apTellAgents() {
	h.Broadcast(Msg{"t": "agents", "list": h.apAgentList()})
}

type apOutputLog struct {
	done []string
	cur  []byte
	cr   bool
	max  int
}

// push takes bytes, not runes: a chunk can end inside a character.
func (l *apOutputLog) push(chunk []byte) {
	for _, ch := range chunk {
		if l.cr {
			l.cr = false
			if ch == '\n' {
				l.finishLine()
				continue
			}
			l.cur = l.cur[:0]
		}
		switch ch {
		case '\r':
			l.cr = true
		case '\n':
			l.finishLine()
		default:
			l.cur = append(l.cur, ch)
		}
	}
}

func (l *apOutputLog) finishLine() {
	s := strings.ToValidUTF8(strings.TrimRight(string(l.cur), " \t"), "\uFFFD")
	l.cur = l.cur[:0]
	if strings.TrimSpace(s) == "" {
		return
	}
	l.done = append(l.done, s)
	if len(l.done) > l.max {
		l.done = l.done[len(l.done)-l.max:]
	}
}

func (l *apOutputLog) lines() []string {
	all := make([]string, len(l.done), len(l.done)+1)
	copy(all, l.done)
	if cur := strings.TrimRight(strings.ToValidUTF8(string(l.cur), ""), " \t"); strings.TrimSpace(cur) != "" {
		all = append(all, cur)
	}
	if len(all) > l.max {
		all = all[len(all)-l.max:]
	}
	out := make([]string, len(all))
	for i, s := range all {
		out[i] = apTruncRunes(s, 200)
	}
	return out
}

func lastOutput(lines []string) string {
	if len(lines) == 0 {
		return ""
	}
	return strings.TrimSpace(lines[len(lines)-1])
}

// apDropDeadLinks removes the commands that are links to nothing. A restored home has them (the program is not in a backup),
// and an installer can stop at one or write through it.
func apDropDeadLinks(files []string) {
	for _, f := range files {
		st, err := os.Lstat(f)
		if err != nil || st.Mode()&os.ModeSymlink == 0 {
			continue
		}
		if _, err := os.Stat(f); errors.Is(err, fs.ErrNotExist) {
			_ = os.Remove(f)
		}
	}
}

func (h *Hub) apAgentRun(id, what string) error {
	var def *apAgentDef
	for _, a := range h.apAgentDefs() {
		if a.id == id {
			c := a
			def = &c
			break
		}
	}
	if def == nil {
		return fmt.Errorf("unknown agent: %s", id)
	}
	apJobsMu.Lock()
	_, running := apJobs[id]
	if running || (id == "pi" && apPiInstall != nil) {
		apJobsMu.Unlock()
		return nil
	}
	delete(apJobErrors, id)
	if id == "pi" && what == "install" {
		apJobsMu.Unlock()
		h.apInstallPi()
		go func() {
			for {
				time.Sleep(2 * time.Second)
				h.apTellAgents()
				apJobsMu.Lock()
				done := apPiInstall == nil
				apJobsMu.Unlock()
				if done {
					break
				}
			}
		}()
		h.apTellAgents()
		return nil
	}
	apJobs[id] = apJob{what: what, line: "Starting"}
	apJobLogs[id] = []string{}
	apJobsMu.Unlock()

	if what == "install" {
		apDropDeadLinks(def.installed.exe)
	}
	body := def.install
	if what != "install" {
		body = def.remove
	}
	script := "set -e\nexport PATH=\"$HOME/.local/bin:$PATH\"\n" + body
	cmd := exec.Command("sh", "-c", script)
	cmd.Env = append(os.Environ(), "NO_COLOR=1")
	var (
		logMu    sync.Mutex
		outLog   = apOutputLog{max: apAgentLogLines}
		timerSet atomic.Bool
	)
	onChunk := func(d []byte) {
		logMu.Lock()
		outLog.push(d)
		lines := outLog.lines()
		logMu.Unlock()
		last := lastOutput(lines)

		apJobsMu.Lock()
		j, ok := apJobs[id]
		if !ok {
			apJobsMu.Unlock()
			return
		}
		apJobLogs[id] = lines
		if last != "" {
			j.line = apTruncRunes(last, 120)
			apJobs[id] = j
		}
		apJobsMu.Unlock()

		if last != "" && !timerSet.Swap(true) {
			go func() {
				time.Sleep(250 * time.Millisecond)
				timerSet.Store(false)
				h.apTellAgents()
			}()
		}
	}

	cmd.Stdout, cmd.Stderr = apChunks(onChunk), apChunks(onChunk)
	go func() {
		waitErr := apRunDone(cmd)

		logMu.Lock()
		last := lastOutput(outLog.lines())
		logMu.Unlock()

		apJobsMu.Lock()
		delete(apJobs, id)
		if waitErr != nil {
			if last == "" {
				last = what + " failed"
			}
			apJobErrors[id] = last
		}
		apJobsMu.Unlock()
		h.apTellAgents()
	}()

	h.apTellAgents()
	return nil
}

func (h *Hub) apInstallPi() {
	apJobsMu.Lock()
	if apPiInstall != nil || apIsExecutable(filepath.Join(h.home, ".local", "bin", "omp")) {
		apJobsMu.Unlock()
		return
	}
	s := "Starting"
	apPiInstall = &s
	apJobsMu.Unlock()

	script := filepath.Join(h.configDir, "pi-install.sh")
	go func() {
		var failed string
		cmd := exec.Command("sh", script)
		show := apChunks(func(b []byte) {
			parts := strings.FieldsFunc(string(b), func(c rune) bool { return c == '\r' || c == '\n' })
			for i := len(parts) - 1; i >= 0; i-- {
				if t := strings.TrimSpace(parts[i]); t != "" {
					line := apTruncRunes(strings.ToValidUTF8(t, ""), 160)
					apJobsMu.Lock()
					apPiInstall = &line
					apJobsMu.Unlock()
					break
				}
			}
		})
		cmd.Stdout, cmd.Stderr = show, show
		if err := apRunDone(cmd); err != nil {
			failed = fmt.Sprintf("pi install failed: %v", err)
			if exitErr, ok := err.(*exec.ExitError); ok {
				failed = fmt.Sprintf("pi install failed (exit %d)", exitErr.ExitCode())
			}
		}
		apJobsMu.Lock()
		if failed != "" {
			if apPiInstall != nil && *apPiInstall != "Starting" {
				apJobErrors["pi"] = fmt.Sprintf("%s: %s", failed, *apPiInstall)
			} else {
				apJobErrors["pi"] = failed
			}
		}
		apPiInstall = nil
		apJobsMu.Unlock()
	}()
}

// ---- Antigravity: usage & orchestrator ----

func (h *Hub) apAgyCacheFile() string {
	return filepath.Join(h.configDir, "agy-usage.json")
}

func (h *Hub) apAgySettingsPath() string {
	return filepath.Join(h.home, ".gemini", "antigravity-cli", "settings.json")
}

func apWithOK(raw map[string]any) map[string]any {
	return map[string]any{
		"ok":      true,
		"account": raw["account"],
		"groups":  raw["groups"],
	}
}

func apParseAgyUsageJSON(text string) map[string]any {
	raw := strings.TrimSpace(text)
	lines := strings.Split(raw, "\n")
	line := raw
	for i := len(lines) - 1; i >= 0; i-- {
		if strings.HasPrefix(strings.TrimSpace(lines[i]), "{") {
			line = lines[i]
			break
		}
	}
	var doc map[string]any
	if err := json.Unmarshal([]byte(line), &doc); err != nil {
		return map[string]any{"ok": false, "error": "Could not read agy usage JSON"}
	}
	if status, ok := doc["status"].(string); ok && status != "" && status != "SUCCESS" {
		msg := "agy usage failed"
		if e, ok := doc["error"].(string); ok && e != "" {
			msg = e
		} else if r, ok := doc["response"].(string); ok && r != "" {
			msg = r
		}
		return map[string]any{"ok": false, "error": msg}
	}
	var groups []any
	if cmdObj, ok := doc["command"].(map[string]any); ok {
		if dataObj, ok := cmdObj["data"].(map[string]any); ok {
			groups, _ = dataObj["groups"].([]any)
		}
	}
	if len(groups) == 0 {
		return map[string]any{"ok": false, "error": "No usage groups returned"}
	}

	nowMs := time.Now().UnixMilli()
	fmtReset := func(iso any) (int64, string) {
		s, _ := iso.(string)
		if s != "" {
			if ts, err := time.Parse(time.RFC3339Nano, s); err == nil {
				ms := ts.UnixMilli()
				if ms > 86_400_000 {
					diff := (ms - nowMs) / 60_000
					if diff < 0 {
						diff = 0
					}
					d, hr, m := diff/1440, (diff%1440)/60, diff%60
					var rel string
					if d > 0 {
						rel = fmt.Sprintf("%dd %dh", d, hr)
					} else if hr > 0 {
						rel = fmt.Sprintf("%dh %dm", hr, m)
					} else {
						rel = fmt.Sprintf("%dm", m)
					}
					return ts.Unix(), "Refreshes in " + rel
				}
			}
		}
		return 0, "No reset time"
	}

	var fiveHour any
	var sevenDay any
	windows := []any{}
	outGroups := make([]any, 0, len(groups))

	for _, gRaw := range groups {
		g, ok := gRaw.(map[string]any)
		if !ok {
			continue
		}
		gname, _ := g["name"].(string)
		if gname == "" {
			gname = "Models"
		}
		low := strings.ToLower(gname)
		isGemini := strings.Contains(low, "gemini")
		short := gname
		if isGemini {
			short = "Gemini"
		} else if strings.Contains(low, "claude") {
			short = "Claude/GPT"
		}
		buckets, _ := g["buckets"].([]any)
		limits := make([]any, 0, len(buckets))
		for _, bRaw := range buckets {
			b, ok := bRaw.(map[string]any)
			if !ok {
				continue
			}
			rem := 1.0
			if f, ok := b["remaining_fraction"].(float64); ok {
				rem = f
			}
			if rem < 0 {
				rem = 0
			} else if rem > 1 {
				rem = 1
			}
			pctLeft := math.Round(rem*1000) / 10
			usedPct := math.Round((1-rem)*1000) / 10
			resetsAt, note := fmtReset(b["reset_time"])
			if resetsAt == 0 && usedPct == 0 {
				note = "Not used yet"
			}
			win, _ := b["window"].(string)
			name, _ := b["name"].(string)
			if name == "" {
				name = "Limit"
			}
			var label string
			switch win {
			case "5h":
				label = "5 hours"
			case "weekly":
				label = "7 days"
			default:
				if strings.HasSuffix(name, "Remaining") {
					label = strings.TrimRight(strings.TrimSuffix(name, "Remaining"), " \t")
				} else {
					label = name
				}
			}
			lim := map[string]any{"used_percentage": usedPct, "resets_at": resetsAt}
			if isGemini && win == "5h" {
				fiveHour = lim
			} else if isGemini && win == "weekly" {
				sevenDay = lim
			} else {
				windows = append(windows, map[string]any{
					"label":           short + " " + label,
					"used_percentage": usedPct,
					"resets_at":       resetsAt,
				})
			}
			limits = append(limits, map[string]any{"label": label, "pct": pctLeft, "note": note})
		}
		outGroups = append(outGroups, map[string]any{"name": gname, "limits": limits})
	}
	// The 5-hour limit stands before the weekly one, as in the rows above them.
	slices.SortStableFunc(windows, func(a, b any) int {
		rank := func(w any) int {
			if strings.HasSuffix(jstr(mapOf(w)["label"]), " 5 hours") {
				return 0
			}
			return 1
		}
		return rank(a) - rank(b)
	})
	return map[string]any{
		"ok":       true,
		"account":  "",
		"groups":   outGroups,
		"fiveHour": fiveHour,
		"sevenDay": sevenDay,
		"windows":  windows,
	}
}

func (h *Hub) apAgyUsage(force bool) map[string]any {
	now := time.Now().UnixMilli()
	apAgyMu.Lock()
	if apAgyPoll.busy {
		if apAgyPoll.raw != nil {
			res := apWithOK(apAgyPoll.raw)
			apAgyMu.Unlock()
			return res
		}
		apAgyMu.Unlock()
		return map[string]any{"ok": false, "error": "A check is running"}
	}
	if !force && apAgyPoll.raw != nil && now < apAgyPoll.next {
		res := apWithOK(apAgyPoll.raw)
		apAgyMu.Unlock()
		return res
	}
	apAgyPoll.busy = true
	apAgyMu.Unlock()

	bin := filepath.Join(h.home, ".local", "bin", "agy")
	prog := "agy"
	if _, err := os.Stat(bin); err == nil {
		prog = bin
	}
	args := []string{"usage", "--json"}
	if acc := h.agentAccountSet("antigravity").Active; acc != "" && acc != "main" {
		args = append([]string{"--gemini_dir=" + h.accountFolder("antigravity", acc), "--no-server"}, args...)
	}
	out, _, _ := apRunOut(25*time.Second, prog, args...)
	parsed := apParseAgyUsageJSON(out)
	now = time.Now().UnixMilli()

	apAgyMu.Lock()
	defer apAgyMu.Unlock()
	apAgyPoll.busy = false
	apAgyPoll.next = now + apActivePollMs
	if at := nextReset(parsed, time.UnixMilli(now)); !at.IsZero() {
		apAgyPoll.next = min(apAgyPoll.next, at.Add(resetGrace).UnixMilli())
	}
	if ok, _ := parsed["ok"].(bool); ok {
		apAgyPoll.data = map[string]any{
			"fiveHour": parsed["fiveHour"],
			"sevenDay": parsed["sevenDay"],
			"windows":  parsed["windows"],
		}
		apAgyPoll.raw = map[string]any{
			"account": parsed["account"],
			"groups":  parsed["groups"],
		}
		apAgyPoll.at = now
		apAgyPoll.fresh = true
		if b, err := json.Marshal(map[string]any{
			"data": apAgyPoll.data,
			"raw":  apAgyPoll.raw,
			"at":   apAgyPoll.at,
		}); err == nil {
			_ = apWriteAtomic(h.apAgyCacheFile(), b)
		}
		return apWithOK(apAgyPoll.raw)
	}
	apAgyPoll.fresh = false
	errMsg, _ := parsed["error"].(string)
	if errMsg == "" {
		errMsg = "Could not read Antigravity usage"
	}
	return map[string]any{"ok": false, "error": errMsg}
}

// apAgySignedIn: the login file of agy is there, for the account in use. Nobody reads it.
func (h *Hub) apAgySignedIn() bool {
	dir := h.accountFolder("antigravity", h.agentAccountSet("antigravity").Active)
	fi, err := os.Stat(filepath.Join(dir, "antigravity-cli", "antigravity-oauth-token"))
	return err == nil && fi.Size() > 0
}

// apAgyForget drops the last usage answer: it was another account's.
func (h *Hub) apAgyForget() {
	apAgyMu.Lock()
	defer apAgyMu.Unlock()
	apAgyPoll.data, apAgyPoll.raw, apAgyPoll.at, apAgyPoll.next, apAgyPoll.fresh = nil, nil, 0, 0, false
	_ = os.Remove(h.apAgyCacheFile())
}

// apAgyPlan is the Antigravity row of the Usage page, from the last answer of agy. nil: no login and no answer.
func (h *Hub) apAgyPlan() Msg {
	signedIn := h.apAgySignedIn()
	apAgyMu.Lock()
	defer apAgyMu.Unlock()
	if apAgyPoll.data == nil {
		// The answer of an earlier run of mttyd.
		kept := apReadJSONSilent(h.apAgyCacheFile())
		data, _ := kept["data"].(map[string]any)
		if data == nil && !signedIn {
			return nil
		}
		apAgyPoll.data = data
		apAgyPoll.raw, _ = kept["raw"].(map[string]any)
		at, _ := kept["at"].(float64)
		apAgyPoll.at = int64(at)
	}
	windows, _ := apAgyPoll.data["windows"].([]any)
	if windows == nil {
		windows = []any{}
	}
	return Msg{
		"harness": "antigravity", "agent": "antigravity", "name": "Antigravity", "signedIn": signedIn, "stale": !apAgyPoll.fresh || apAgyPoll.data == nil,
		"fiveHour": apAgyPoll.data["fiveHour"], "sevenDay": apAgyPoll.data["sevenDay"], "windows": windows, "at": apAgyPoll.at,
	}
}

// apExpandOrch names each model once for each of its levels, as the settings of Antigravity do. The levels are those that
// Antigravity told in its last chat: before that there are none to pick.
func (h *Hub) apExpandOrch(names []string) []string {
	list, _ := h.modelsForHarness("antigravity")["list"].([]Msg)
	out := []string{}
	for _, n := range names {
		for _, e := range toldLevels(findModel(list, strings.NewReplacer(" ", "-", ".", "-").Replace(strings.ToLower(n)))["efforts"]) {
			label := cmp.Or(map[string]string{"low": "Low", "medium": "Medium", "high": "High", "xhigh": "XHigh"}[e], e)
			out = append(out, fmt.Sprintf("%s (%s)", n, label))
		}
	}
	return out
}

func (h *Hub) apOrchestratorState() Msg {
	doc := apReadJSONSilent(h.apAgySettingsPath())
	orch, _ := doc["orchestrator"].(map[string]any)
	pick := func(k, def string) string {
		if orch != nil {
			if s, ok := orch[k].(string); ok {
				return s
			}
		}
		return def
	}
	return Msg{
		"planner":   pick("planner", "Gemini 4 Neon (Medium)"),
		"executor":  pick("executor", "Gemini 4 Hydrogen (Medium)"),
		"planners":  h.apExpandOrch(apPlanners),
		"executors": h.apExpandOrch(apExecutors),
	}
}

func apValidOrchChoice(s *string) (string, bool) {
	if s == nil {
		return "", false
	}
	t := strings.TrimSpace(*s)
	n := len([]rune(t))
	if n < 3 || n > 80 {
		return "", false
	}
	for _, c := range t {
		if (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || strings.ContainsRune(" .()-", c) {
			continue
		}
		return "", false
	}
	return t, true
}

func (h *Hub) apOrchestratorSave(planner, executor *string) (Msg, error) {
	path := h.apAgySettingsPath()
	doc, err := apReadObject(path)
	if err != nil {
		return nil, err
	}
	next, _ := doc["orchestrator"].(map[string]any)
	if next == nil {
		next = map[string]any{}
	}
	if p, ok := apValidOrchChoice(planner); ok {
		next["planner"] = p
	}
	if e, ok := apValidOrchChoice(executor); ok {
		next["executor"] = e
	}
	doc["orchestrator"] = next
	if err := apWriteJSONObject(path, doc); err != nil {
		return nil, err
	}
	return h.apOrchestratorState(), nil
}

// ---- Own providers: servers with the OpenAI or the Anthropic API ----

func apBaseURL(raw string) (string, error) {
	url := strings.TrimRight(strings.TrimSpace(raw), "/")
	url = strings.TrimSuffix(url, "/chat/completions")
	url = strings.TrimSuffix(url, "/models")
	if len(url) > 300 {
		return "", errors.New(apBadURL)
	}
	for i := 0; i < len(url); i++ {
		b := url[i]
		if b < 0x21 || b > 0x7e || b == '\\' || b == '?' || b == '#' || b == '{' || b == '}' {
			return "", errors.New(apBadURL)
		}
	}
	var https bool
	var rest string
	if strings.HasPrefix(url, "https://") {
		https = true
		rest = strings.TrimPrefix(url, "https://")
	} else if strings.HasPrefix(url, "http://") {
		https = false
		rest = strings.TrimPrefix(url, "http://")
	} else {
		return "", errors.New(apBadURL)
	}
	authority := rest
	if idx := strings.IndexByte(rest, '/'); idx >= 0 {
		authority = rest[:idx]
	}
	if strings.ContainsRune(authority, '@') {
		return "", errors.New(apBadURL)
	}
	var host, port string
	if strings.HasPrefix(authority, "[") {
		end := strings.IndexByte(authority, ']')
		if end < 0 {
			return "", errors.New(apBadURL)
		}
		host = authority[1:end]
		after := authority[end+1:]
		if after != "" {
			if !strings.HasPrefix(after, ":") {
				return "", errors.New(apBadURL)
			}
			port = after[1:]
		}
	} else if idx := strings.IndexByte(authority, ':'); idx >= 0 {
		host = authority[:idx]
		port = authority[idx+1:]
	} else {
		host = authority
	}
	if host == "" {
		return "", errors.New(apBadURL)
	}
	if port != "" {
		p, err := strconv.Atoi(port)
		if err != nil || p < 0 || p > 65535 {
			return "", errors.New(apBadURL)
		}
	}
	if !https && !apIsPrivateHost(host) {
		return "", errors.New(apNotHTTPS)
	}
	return url, nil
}

// apFormatURL is apBaseURL for one format. An Anthropic address is kept without /v1: pi and Oh My Pi want it so, and mtty
// adds it for OpenCode and for its own calls.
func apFormatURL(raw string, anthropic bool) (string, error) {
	url, err := apBaseURL(raw)
	if err != nil || !anthropic {
		return url, err
	}
	return apBaseURL(strings.TrimSuffix(strings.TrimSuffix(url, "/messages"), "/v1"))
}

func apIsPrivateHost(host string) bool {
	if addr, err := netip.ParseAddr(host); err == nil {
		return addr.IsLoopback() || addr.IsPrivate() || addr.IsLinkLocalUnicast()
	}
	low := strings.ToLower(host)
	return low == "localhost" || strings.HasSuffix(low, ".localhost") || strings.HasSuffix(low, ".local")
}

func apCheckKey(key string) error {
	if len(key) > 300 {
		return errors.New("That does not look like a key")
	}
	for i := 0; i < len(key); i++ {
		b := key[i]
		if b < 0x21 || b > 0x7e || b == '\'' {
			return errors.New("That does not look like a key")
		}
	}
	return nil
}

func apModelOK(id string) bool {
	if len(id) == 0 || len(id) > 80 {
		return false
	}
	for i := 0; i < len(id); i++ {
		b := id[i]
		ok := (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9') ||
			b == '_' || b == '.' || b == '/' || b == ':' || b == '-'
		if !ok {
			return false
		}
	}
	return true
}

func (h *Hub) apRegistryFile() string {
	return filepath.Join(h.configDir, "providers.json")
}

func (h *Hub) apOpenCodeFile() string {
	return filepath.Join(h.home, ".config", "opencode", "opencode.json")
}

func (h *Hub) apPiDir() string {
	return filepath.Join(h.configDir, "pi-agent")
}

func (h *Hub) apOmpDir() string {
	return filepath.Join(h.configDir, "omp-agent")
}

func apEnvName(id string) string {
	return providerKeyPrefix + strings.ReplaceAll(strings.ToUpper(id), "-", "_")
}

func (h *Hub) apEnvFile() string {
	return filepath.Join(h.configDir, "opencode.env")
}

// apEnvKey is a line of opencode.env, else the key that the app gave (providerkeys.go).
func (h *Hub) apEnvKey(name string) string {
	b, _ := os.ReadFile(h.apEnvFile())
	for _, line := range strings.Split(string(b), "\n") {
		if n, v := envLineKey(line); n == name && v != "" {
			return v
		}
	}
	provKeysMu.Lock()
	defer provKeysMu.Unlock()
	return provKeys[name]
}

// apSetEnvKey writes a new key into opencode.env: a file, so that no crash loses it. The app moves it into its keyring at once.
// nil removes the key.
func (h *Hub) apSetEnvKey(name string, key *string) error {
	defer clearModelCache()
	if key == nil {
		provKeysMu.Lock()
		delete(provKeys, name)
		provKeysMu.Unlock()
	}
	path := h.apEnvFile()
	oldBytes, err := os.ReadFile(path)
	if err != nil {
		if !os.IsNotExist(err) {
			return err
		}
		if key == nil {
			return nil
		}
		oldBytes = nil
	}
	prefix := name + "="
	lines := []string{}
	for _, line := range strings.Split(string(oldBytes), "\n") {
		if line == "" || strings.HasPrefix(line, prefix) {
			continue
		}
		lines = append(lines, line)
	}
	if key != nil {
		lines = append(lines, fmt.Sprintf("%s='%s'", name, *key))
	}
	if real, err := filepath.EvalSymlinks(path); err == nil {
		path = real
	}
	var buf strings.Builder
	for _, l := range lines {
		buf.WriteString(l)
		buf.WriteByte('\n')
	}
	return apWritePrivate(path, []byte(buf.String()))
}

func (h *Hub) apOpenCodeObject() (map[string]any, error) {
	obj, err := apReadObject(h.apOpenCodeFile())
	if err != nil {
		return nil, errors.New("OpenCode's settings file (~/.config/opencode/opencode.json) has comments or a mistake, so mtty did not change it. Fix the file or add the provider there.")
	}
	return obj, nil
}

func apSetEntry(o map[string]any, parent, id string, v any) error {
	pRaw, ok := o[parent]
	if !ok || pRaw == nil {
		pRaw = map[string]any{}
		o[parent] = pRaw
	}
	p, ok := pRaw.(map[string]any)
	if !ok {
		return fmt.Errorf(`"%s" is not an object`, parent)
	}
	if v != nil {
		p[id] = v
	} else {
		delete(p, id)
	}
	return nil
}

func apEmptyModelsYML(text string) bool {
	for _, raw := range strings.Split(text, "\n") {
		l := strings.TrimSpace(raw)
		if l == "" || strings.HasPrefix(l, "#") {
			continue
		}
		if l == "providers: {}" || l == "providers:" || l == "{}" || strings.HasPrefix(l, "$schema:") {
			continue
		}
		return false
	}
	return true
}

func (h *Hub) apOmpObject() (string, map[string]any, bool) {
	dir := h.apOmpDir()
	yml := filepath.Join(dir, "models.yml")
	b, err := os.ReadFile(yml)
	if err == nil {
		text := string(b)
		var obj map[string]any
		if json.Unmarshal(b, &obj) == nil && obj != nil {
			return yml, obj, true
		}
		if apEmptyModelsYML(text) {
			return yml, map[string]any{}, true
		}
		return "", nil, false
	}
	if !os.IsNotExist(err) {
		return "", nil, false
	}
	if _, err := os.Stat(filepath.Join(dir, "models.yaml")); err == nil {
		return "", nil, false
	}
	obj, err := apReadObject(filepath.Join(dir, "models.json"))
	if err != nil {
		return "", nil, false
	}
	return yml, obj, true
}

func apPiEntry(id, url string, models []string, hasKey, omp, anthropic bool) map[string]any {
	apiKey := "none"
	if hasKey {
		if omp {
			apiKey = apEnvName(id)
		} else {
			apiKey = "$" + apEnvName(id)
		}
	}
	ms := make([]any, 0, len(models))
	for _, m := range models {
		ms = append(ms, map[string]any{"id": m})
	}
	e := map[string]any{
		"baseUrl": url,
		"api":     "openai-completions",
		"apiKey":  apiKey,
		"models":  ms,
	}
	if anthropic {
		e["api"] = "anthropic-messages"
		if omp {
			e["auth"] = "apiKey" // else Oh My Pi shapes its requests like a Claude sign-in
		}
	}
	return e
}

func (h *Hub) apWritePi(id string, url string, models []string, hasKey, anthropic, remove bool) []string {
	defer clearModelCache()
	done := []string{}
	piFile := filepath.Join(h.apPiDir(), "models.json")
	if obj, err := apReadObject(piFile); err == nil {
		var val any
		if !remove {
			val = apPiEntry(id, url, models, hasKey, false, anthropic)
		}
		if apSetEntry(obj, "providers", id, val) == nil && apWriteJSONObject(piFile, obj) == nil {
			done = append(done, "pimono")
		}
	}
	if ymlFile, obj, ok := h.apOmpObject(); ok {
		var val any
		if !remove {
			val = apPiEntry(id, url, models, hasKey, true, anthropic)
		}
		if apSetEntry(obj, "providers", id, val) == nil && apWriteJSONObject(ymlFile, obj) == nil {
			done = append(done, "pi")
		}
	}
	return done
}

func apFormat(anthropic bool) string {
	if anthropic {
		return "anthropic"
	}
	return "openai"
}

func (h *Hub) apProviderView(id string, v map[string]any) Msg {
	key := h.apEnvKey(apEnvName(id))
	var last4 any
	if len(key) >= 8 {
		last4 = key[len(key)-4:]
	}
	return Msg{
		"id":      id,
		"name":    v["name"],
		"baseUrl": v["baseUrl"],
		"models":  v["models"],
		"agents":  v["agents"],
		"format":  apFormat(v["format"] == "anthropic"),
		"keySet":  key != "",
		"last4":   last4,
	}
}

func (h *Hub) apProviderList() (Msg, error) {
	reg, err := apReadObject(h.apRegistryFile())
	if err != nil {
		return nil, errors.New("Could not read providers list (~/.config/mtty/providers.json).")
	}
	ids := make([]string, 0, len(reg))
	for id := range reg {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	list := make([]Msg, 0, len(ids))
	for _, id := range ids {
		v, _ := reg[id].(map[string]any)
		if v == nil {
			v = map[string]any{}
		}
		list = append(list, h.apProviderView(id, v))
	}
	return Msg{"list": list}, nil
}

func (h *Hub) apKeyFor(m Msg, url string) (*string, error) {
	pasted := strings.TrimSpace(m.Str("key"))
	if pasted != "" {
		if err := apCheckKey(pasted); err != nil {
			return nil, err
		}
		return &pasted, nil
	}
	id := m.Str("id")
	reg, err := apReadObject(h.apRegistryFile())
	if err != nil {
		return nil, err
	}
	oldRaw, ok := reg[id]
	if !ok {
		return nil, nil
	}
	old, _ := oldRaw.(map[string]any)
	key := h.apEnvKey(apEnvName(id))
	if key == "" {
		if !providerKeysCame() && slices.Contains(providerKeyNames(h.home, h.configDir, "opencode", ""), apEnvName(id)) {
			return nil, errors.New("The key did not come from the app yet. Try again.") // a save now would drop it from the configs
		}
		return nil, nil
	}
	if oldURL, _ := old["baseUrl"].(string); oldURL != url {
		return nil, errors.New(apKeyAgain)
	}
	return &key, nil
}

func apNewProviderID(name string, taken func(string) bool) string {
	var slug strings.Builder
	lastDash := false
	for _, r := range strings.ToLower(name) {
		if (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9') {
			slug.WriteRune(r)
			lastDash = false
		} else if slug.Len() > 0 && !lastDash {
			slug.WriteByte('-')
			lastDash = true
		}
		if slug.Len() >= 32 {
			break
		}
	}
	base := strings.TrimRight(slug.String(), "-")
	if len(base) > 32 {
		base = strings.TrimRight(base[:32], "-")
	}
	if base == "" {
		base = "provider"
	}
	if !taken(base) && !apReservedProviders[base] {
		return base
	}
	for n := 2; ; n++ {
		cand := fmt.Sprintf("%s-%d", base, n)
		if !taken(cand) {
			return cand
		}
	}
}

func (h *Hub) apProviderSave(m Msg) (string, error) {
	apProvMu.Lock()
	defer apProvMu.Unlock()

	name := apTruncRunes(strings.TrimSpace(m.Str("name")), 40)
	if name == "" {
		return "", errors.New("Enter a name.")
	}
	for _, r := range name {
		if r < 0x20 || r == 0x7f {
			return "", errors.New("Enter a name.")
		}
	}
	anthropic := m.Str("format") == "anthropic"
	url, err := apFormatURL(m.Str("baseUrl"), anthropic)
	if err != nil {
		return "", err
	}
	models := []string{}
	seen := map[string]bool{}
	if arr, ok := m["models"].([]any); ok {
		for _, item := range arr {
			x, _ := item.(string)
			x = strings.TrimSpace(x)
			if !apModelOK(x) {
				return "", errors.New("A model id has letters, digits and . _ - / : only, 80 at most.")
			}
			if !seen[x] {
				seen[x] = true
				models = append(models, x)
			}
		}
	}
	if len(models) == 0 || len(models) > 200 {
		return "", errors.New("Pick 1 to 200 models.")
	}

	reg, err := apReadObject(h.apRegistryFile())
	if err != nil {
		return "", errors.New("Could not read providers list (~/.config/mtty/providers.json).")
	}
	oc, err := h.apOpenCodeObject()
	if err != nil {
		return "", err
	}
	given := m.Str("id")
	var id string
	if given == "" {
		used, _ := oc["provider"].(map[string]any)
		id = apNewProviderID(name, func(s string) bool {
			if _, ok := reg[s]; ok {
				return true
			}
			if used != nil {
				if _, ok := used[s]; ok {
					return true
				}
			}
			return false
		})
	} else {
		if _, ok := reg[given]; !ok {
			return "", errors.New("This provider is gone.")
		}
		id = given
	}
	key, err := h.apKeyFor(m, url)
	if err != nil {
		return "", err
	}

	var old map[string]any
	if provs, ok := oc["provider"].(map[string]any); ok {
		old, _ = provs[id].(map[string]any)
	}
	entry := map[string]any{}
	for k, v := range old {
		entry[k] = v
	}
	entry["npm"] = "@ai-sdk/openai-compatible"
	if anthropic {
		entry["npm"] = "@ai-sdk/anthropic"
	}
	entry["name"] = name

	options := map[string]any{}
	if o, ok := entry["options"].(map[string]any); ok {
		for k, v := range o {
			options[k] = v
		}
	}
	options["baseURL"] = url
	if anthropic {
		options["baseURL"] = url + "/v1"
	}
	if key != nil {
		options["apiKey"] = fmt.Sprintf("{env:%s}", apEnvName(id))
	} else if anthropic {
		options["apiKey"] = "none" // else the SDK sends the ANTHROPIC_API_KEY of the user to this server, or refuses to start
	} else {
		delete(options, "apiKey")
	}
	entry["options"] = options

	wasModels, _ := old["models"].(map[string]any)
	ocModels := map[string]any{}
	for _, x := range models {
		if prev, ok := wasModels[x]; ok && prev != nil {
			ocModels[x] = prev
		} else {
			ocModels[x] = map[string]any{"name": x}
		}
	}
	entry["models"] = ocModels
	if err := apSetEntry(oc, "provider", id, entry); err != nil {
		return "", err
	}

	if strings.TrimSpace(m.Str("key")) != "" { // else it stays where it is
		if err := h.apSetEnvKey(apEnvName(id), key); err != nil {
			return "", err
		}
	}
	if err := apWriteJSONObject(h.apOpenCodeFile(), oc); err != nil {
		return "", err
	}
	agents := append([]string{"opencode"}, h.apWritePi(id, url, models, key != nil, anthropic, false)...)
	reg[id] = map[string]any{
		"name":    name,
		"baseUrl": url,
		"models":  models,
		"agents":  agents,
		"format":  apFormat(anthropic),
	}
	if err := apWriteJSONObject(h.apRegistryFile(), reg); err != nil {
		return "", err
	}
	return id, nil
}

func (h *Hub) apProviderRemove(id string) error {
	apProvMu.Lock()
	defer apProvMu.Unlock()

	reg, err := apReadObject(h.apRegistryFile())
	if err != nil {
		return err
	}
	if _, ok := reg[id]; !ok {
		return nil
	}
	oc, err := h.apOpenCodeObject()
	if err != nil {
		return err
	}
	if provs, ok := oc["provider"].(map[string]any); ok {
		if _, exists := provs[id]; exists {
			if err := apSetEntry(oc, "provider", id, nil); err != nil {
				return err
			}
			if err := apWriteJSONObject(h.apOpenCodeFile(), oc); err != nil {
				return err
			}
		}
	}
	h.apWritePi(id, "", nil, false, false, true)
	if err := h.apSetEnvKey(apEnvName(id), nil); err != nil {
		return err
	}
	delete(reg, id)
	return apWriteJSONObject(h.apRegistryFile(), reg)
}

func apHTTPCall(url string, key *string, anthropic bool, body any, timeout time.Duration) (int, string, error) {
	// One call, one connection: an idle one would keep its goroutines for good. A proxy would see the key of a plain http
	// request to the own network.
	tr := &http.Transport{DisableKeepAlives: true}
	if !strings.HasPrefix(url, "http://") {
		tr.Proxy = http.ProxyFromEnvironment
	}
	client := &http.Client{
		Timeout:   timeout,
		Transport: tr,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
	var reader io.Reader
	method := http.MethodGet
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return 0, "", err
		}
		reader = bytes.NewReader(b)
		method = http.MethodPost
	}
	req, err := http.NewRequest(method, url, reader)
	if err != nil {
		return 0, "", errors.New(apBadURL)
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if anthropic {
		req.Header.Set("anthropic-version", "2023-06-01")
	}
	if key != nil && *key != "" {
		if anthropic {
			req.Header.Set("x-api-key", *key) // as the agents send it
		} else {
			req.Header.Set("Authorization", "Bearer "+*key)
		}
	}
	resp, err := client.Do(req)
	if err != nil {
		var netErr net.Error
		if errors.Is(err, context.DeadlineExceeded) || (errors.As(err, &netErr) && netErr.Timeout()) {
			secs := int(timeout.Seconds())
			if secs < 1 {
				secs = 1
			}
			return 0, "", fmt.Errorf("No answer in %d s. Check that the server runs.", secs)
		}
		return 0, "", errors.New("No server answers at this address. Check the base URL and your network.")
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 4*1024*1024))
	if err != nil {
		var netErr net.Error
		if errors.Is(err, context.DeadlineExceeded) || (errors.As(err, &netErr) && netErr.Timeout()) {
			secs := int(timeout.Seconds())
			if secs < 1 {
				secs = 1
			}
			return 0, "", fmt.Errorf("No answer in %d s. Check that the server runs.", secs)
		}
		return 0, "", errors.New("The server closed the connection early.")
	}
	return resp.StatusCode, string(data), nil
}

func apRefusal(status int, anthropic bool) string {
	switch {
	case status == 401 || status == 403:
		return "The server refused the key. Check the key and paste it again."
	case status == 404 && anthropic:
		return "Nothing is at this address. Check the base URL and the format."
	case status == 404:
		return "Nothing is at this address. Check the base URL: it often ends with /v1."
	case status >= 300 && status <= 399:
		return "The server redirected to another address. Enter that address as the base URL."
	case status == 402 || status == 429:
		return "The server says: no credit left, or too many requests. Check your plan."
	case status >= 500:
		return fmt.Sprintf("The server has an error (code %d). Try again later.", status)
	default:
		return fmt.Sprintf("The server refused the request (code %d).", status)
	}
}

func apFetchModels(url string, key *string, anthropic bool, timeout time.Duration) ([]string, error) {
	list := url + "/models"
	if anthropic {
		list = url + "/v1/models?limit=1000" // it gives 20 without a limit
	}
	status, text, err := apHTTPCall(list, key, anthropic, nil, timeout)
	if err != nil {
		return nil, err
	}
	if status != 200 {
		return nil, errors.New(apRefusal(status, anthropic))
	}
	var v any
	if err := json.Unmarshal([]byte(text), &v); err != nil {
		return nil, errors.New(apNotAPI)
	}
	var rows []any
	switch x := v.(type) {
	case map[string]any:
		if d, ok := x["data"].([]any); ok {
			rows = d
		} else if m, ok := x["models"].([]any); ok {
			rows = m
		} else {
			return nil, errors.New(apNotAPI)
		}
	case []any:
		rows = x
	default:
		return nil, errors.New(apNotAPI)
	}
	seen := map[string]bool{}
	ids := []string{}
	for _, r := range rows {
		obj, ok := r.(map[string]any)
		if !ok {
			continue
		}
		id, _ := obj["id"].(string)
		if id == "" {
			id, _ = obj["name"].(string)
		}
		if apModelOK(id) && !seen[id] {
			seen[id] = true
			ids = append(ids, id)
		}
	}
	sort.Strings(ids)
	if len(ids) > 1000 {
		ids = ids[:1000]
	}
	if len(ids) == 0 {
		return nil, errors.New("The server returned no models. Enter a model id manually.")
	}
	return ids, nil
}

func apTestProvider(url string, key *string, anthropic bool, model string, timeout time.Duration) error {
	body := map[string]any{
		"model":      model,
		"messages":   []map[string]any{{"role": "user", "content": "Hi"}},
		"max_tokens": 1,
	}
	path, answer := "/chat/completions", "choices"
	if anthropic {
		path, answer = "/v1/messages", "content"
	}
	status, text, err := apHTTPCall(url+path, key, anthropic, body, timeout)
	if err != nil {
		return err
	}
	low := strings.ToLower(text)
	if status == 200 {
		var v map[string]any
		if json.Unmarshal([]byte(text), &v) == nil {
			if _, ok := v[answer]; ok {
				return nil
			}
		}
		return errors.New(apNotAPI)
	}
	if status == 400 && (strings.Contains(low, "max_tokens") || strings.Contains(low, "max_completion_tokens") || strings.Contains(low, "max_output_tokens")) {
		return nil
	}
	if (status == 400 || status == 404 || status == 422) && strings.Contains(low, "model") {
		return errors.New("The server has no model with this name.")
	}
	return errors.New(apRefusal(status, anthropic))
}

func (h *Hub) apProviderRequest(t string, m Msg) Msg {
	anthropic := m.Str("format") == "anthropic"
	urlKey := func() (string, *string, error) {
		url, err := apFormatURL(m.Str("baseUrl"), anthropic)
		if err != nil {
			return "", nil, err
		}
		key, err := h.apKeyFor(m, url)
		if err != nil {
			return "", nil, err
		}
		return url, key, nil
	}
	switch t {
	case "provider-models":
		u, k, err := urlKey()
		if err != nil {
			return Msg{"t": t, "error": err.Error()}
		}
		models, err := apFetchModels(u, k, anthropic, apListTimeout)
		if err != nil {
			return Msg{"t": t, "error": err.Error()}
		}
		return Msg{"t": t, "models": models}

	case "provider-test":
		u, k, err := urlKey()
		if err != nil {
			return Msg{"t": t, "ok": false, "text": err.Error()}
		}
		if err := apTestProvider(u, k, anthropic, m.Str("model"), apTestTimeout); err != nil {
			return Msg{"t": t, "ok": false, "text": err.Error()}
		}
		return Msg{"t": t, "ok": true, "text": "It works. The server answered."}

	default:
		var savedID string
		var opErr error
		switch t {
		case "provider-save":
			savedID, opErr = h.apProviderSave(m)
		case "provider-remove":
			opErr = h.apProviderRemove(m.Str("id"))
		}
		r, listErr := h.apProviderList()
		if listErr != nil {
			r = Msg{"list": []Msg{}, "error": listErr.Error()}
		}
		r["t"] = "providers"
		r["op"] = t
		if opErr != nil {
			r["error"] = opErr.Error()
		} else if savedID != "" {
			r["saved"] = savedID
		}
		return r
	}
}
