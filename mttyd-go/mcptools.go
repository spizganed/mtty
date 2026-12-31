package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/spizganed/agentADB/pp"
)

// The MCP server "mtty": its tools, and the switches of the user for them (Settings, Agent tools).

// toolGroups are the switches. An id is in agent-tools.json and in the message `agent-tools`.
var toolGroups = []string{"alerts", "clipboard", "device", "location", "share", "agents", "apps", "servers", "browser", "keys"}

const (
	toolOffText    = "The user turned this off in Settings, Agent tools."
	toolOffCode    = 13 // as pp: the user does not allow it
	appToolLimit   = 5 * time.Minute
	svcToolLimit   = 40 * time.Second
	mcpStreamAlive = 4 * time.Minute // Bun ends a stream that is silent for 5 minutes
)

type agentTool struct {
	name, about string
	schema      Msg
}

func oneOf(words ...string) Msg { return Msg{"type": "string", "enum": words} }

var agentTools = []agentTool{
	{"help", "Guides to mtty and this phone. No topic: the list.", toolSchema(nil, Msg{"topic": prop("string", "")})},
	{"notify", "Post a notification: a long job ended, or you need the user.",
		toolSchema([]string{"title"}, Msg{"title": prop("string", "One short line"), "text": prop("string", "")})},
	{"ask_user", "Ask the user in a notification and wait up to 5 minutes. An error means no answer.",
		toolSchema([]string{"question"}, Msg{
			"question": prop("string", ""),
			"kind":     Msg{"type": "string", "enum": []string{"confirm", "choice", "text"}, "description": "Default confirm: yes or no"},
			"options":  Msg{"type": "array", "items": prop("string", ""), "maxItems": 3, "description": "For choice"},
		})},
	{"clipboard", "Put text on the phone's clipboard. No text: read it. Reading works only while mtty is in front.",
		toolSchema(nil, Msg{"text": prop("string", "")})},
	{"device", "Read the phone as JSON. The user sees that you read the location.",
		toolSchema([]string{"what"}, Msg{"what": oneOf("battery", "network", "location")})},
	{"open", "Open a link in its app, or the share sheet for a file or a text.",
		toolSchema(nil, Msg{"url": prop("string", "http or https"), "path": prop("string", "Absolute path of a file to share"), "text": prop("string", "Text to share")})},
	{"speak", "Read text aloud on the phone, only when the user asks to hear it. Empty text: stop.",
		toolSchema([]string{"text"}, Msg{"text": prop("string", "")})},
	{"delegate", "Give a task to another coding agent; the user sees it live. Use it when a message names one with @ (@Codex check this). start waits for the answer; a long one comes later as a message. accounts: the accounts of each agent and how much of their limits is used.",
		toolSchema([]string{"action"}, Msg{
			"action":    oneOf("start", "status", "result", "wait", "accounts"),
			"agent":     Msg{"type": "string", "enum": dlgHarnesses, "description": "For start"},
			"prompt":    prop("string", "For start: the whole task"),
			"role":      prop("string", "Title, 2-5 words"),
			"model":     prop("string", ""),
			"effort":    prop("string", "low, medium, high, xhigh"),
			"account":   prop("string", "One of accounts, for this run only. Default: the one in use"),
			"cwd":       prop("string", "Default: the folder of this chat"),
			"subagents": prop("boolean", "Allow subagents for this run; only when the user asked for it"),
			"id":        prop("string", "For result and wait; status without it lists all"),
			"timeout":   prop("integer", "For wait: seconds, default 600"),
		})},
	{"plan", "Show the user a live checklist for work of 3 or more steps. Call it again when a step starts or ends, each time with all steps.",
		toolSchema([]string{"steps"}, Msg{"steps": Msg{"type": "array", "items": toolSchema([]string{"content", "status"},
			Msg{"content": prop("string", "Short"), "status": oneOf("pending", "in_progress", "completed")})}})},
	{"app", "Drive an Android app with pp (agentADB). Stops at the first step that fails and shows the screen. Guide: help android.",
		toolSchema([]string{"steps"}, Msg{"steps": prop("string", "One per line: use <app id>, display hidden --open, texts, ui, tap \"label\", type \"text\", wait \"text\", key back, shot; at the end display off")})},
	{"key", "List the keys that the user keeps in mtty: names and variables. You use a key without reading it: `mtty-key run NAME -- <command>` in the shell sets its variables and hides them in the output. [key NAME] in a message is such a key. ssh and git find theirs by themselves.",
		toolSchema(nil, nil)},
	{"ask_secret", "Ask the user for a key, a password or a login, never in the chat. You get its name, for mtty-key run.",
		toolSchema([]string{"name", "why"}, Msg{"name": prop("string", "Short, like OPENAI_API_KEY"), "why": prop("string", ""),
			"fields": Msg{"type": "array", "items": prop("string", ""), "description": "Labels when it has several parts, or one service, like AWS"}})},
	{"service", "Control the servers and scripts that mtty keeps running. To add one: help services.",
		toolSchema([]string{"action"}, Msg{"action": oneOf("list", "status", "start", "stop", "restart", "logs"), "id": prop("string", "All but list")})},
}

// apiGroups is the switch of each command of mtty-api.
var apiGroups = map[string]string{
	"notify": "alerts", "dialog": "alerts", "toast": "alerts", "vibrate": "alerts", "clipboard-get": "clipboard", "clipboard-set": "clipboard",
	"battery": "device", "network": "device", "location": "location", "open": "share", "share": "share", "share-text": "share", "speak": "share",
}

var toolGroupOf = map[string]string{
	"notify": "alerts", "ask_user": "alerts", "toast": "alerts", "clipboard": "clipboard", "device": "device", "open": "share", "speak": "share",
	"delegate": "agents", "app": "apps", "service": "servers", "key": "keys", "ask_secret": "keys", "plan": planGroup,
}

// planGroup is no switch: it is off for each agent that has a checklist of its own.
const planGroup = "plan"

func wantsPlan(agent string) bool {
	return strings.HasPrefix(agent, "claude") || agent == "openrouter" || agent == "pi" || agent == "pimono"
}

// ---- the switches

var agentToolsMu sync.Mutex

func agentToolsFile(configDir string) string { return filepath.Join(configDir, "agent-tools.json") }

const delegateSubagentsGroup = "delegate-subagents"

type agentToolsDoc struct {
	Off               []string `json:"off"`
	DelegateSubagents bool     `json:"delegateSubagents,omitempty"`
}

func readAgentToolsDoc(configDir string) (agentToolsDoc, bool) {
	b, err := os.ReadFile(agentToolsFile(configDir))
	if errors.Is(err, os.ErrNotExist) {
		return agentToolsDoc{}, true
	}
	var v agentToolsDoc
	if err != nil || json.Unmarshal(b, &v) != nil {
		return agentToolsDoc{Off: toolGroups}, false
	}
	return v, true
}

// delegateSubagentsOn is true only when the user turned "Subagents in Delegates" on. Default off; a broken file is off.
func delegateSubagentsOn(configDir string) bool {
	v, ok := readAgentToolsDoc(configDir)
	return ok && v.DelegateSubagents
}

// toolsOff reads the groups that are off. No file: none. A broken file: all of them.
func toolsOff(configDir string) map[string]bool {
	off := map[string]bool{}
	v, _ := readAgentToolsDoc(configDir)
	for _, g := range v.Off {
		off[g] = true
	}
	return off
}

func writeToolsOff(configDir string, off map[string]bool) error {
	return writeAgentToolsDoc(configDir, off, delegateSubagentsOn(configDir))
}

func writeAgentToolsDoc(configDir string, off map[string]bool, subagents bool) error {
	list := []string{}
	for _, g := range toolGroups {
		if off[g] {
			list = append(list, g)
		}
	}
	doc := Msg{"off": list}
	if subagents {
		doc["delegateSubagents"] = true
	}
	b, _ := encodeJSON(doc)
	return writeAtomicFile(agentToolsFile(configDir), b, 0o600)
}

// firstAgentTools turns the location off for a new user: mtty never wrote its notes here. An older install keeps it.
func (h *Hub) firstAgentTools() {
	if linkOrFile(filepath.Join(h.apPiDir(), "AGENTS.md")) || linkOrFile(agentToolsFile(h.configDir)) {
		return
	}
	if err := writeToolsOff(h.configDir, map[string]bool{"location": true}); err != nil {
		h.logError("agent tools", err.Error())
	}
}

func (h *Hub) agentToolsState() Msg {
	off, subOn, groups := toolsOff(h.configDir), delegateSubagentsOn(h.configDir), []Msg{}
	for _, g := range toolGroups {
		groups = append(groups, Msg{"id": g, "on": !off[g]})
		if g == "agents" {
			groups = append(groups, Msg{"id": delegateSubagentsGroup, "on": subOn})
		}
	}
	prompt := envNotes(h.noteFacts(), "claude", viewChat)
	return Msg{"t": "agent-tools", "groups": groups, "prompt": prompt, "promptChars": utf8.RuneCountInString(prompt)}
}

// setAgentTool changes one switch. The notes and the running chats get it at once.
func (h *Hub) setAgentTool(id string, on bool) error {
	if id != delegateSubagentsGroup && !slices.Contains(toolGroups, id) {
		return errors.New("Unknown group: " + id)
	}
	agentToolsMu.Lock()
	off := toolsOff(h.configDir)
	subOn := delegateSubagentsOn(h.configDir)
	if id == delegateSubagentsGroup {
		subOn = on
	} else {
		off[id] = !on
	}
	err := writeAgentToolsDoc(h.configDir, off, subOn)
	agentToolsMu.Unlock()
	if err != nil {
		return err
	}
	h.writeAgentNotes()
	tellToolsChanged()
	return nil
}

// commandGroup is the switch of a command of the shell, "" for one that has none.
func commandGroup(name string, args []string) string {
	first := ""
	if len(args) > 0 {
		first = args[0]
	}
	switch name {
	case "api":
		return apiGroups[first]
	case "delegate":
		return "agents"
	case "svc":
		return "servers"
	case "key", "git-credential":
		return "keys"
	case "pp":
		return "apps"
	case "browser":
		if first == "text" || first == "shot" || first == "mcp" {
			return "browser"
		}
	}
	return ""
}

// commandOff tells an agent (it has MTTY_AGENT, a shell of the user has not) that the user turned this command off.
func commandOff(name string, args []string) bool {
	g := commandGroup(name, args)
	if g == "" || os.Getenv(pp.AgentEnv) == "" || !toolsOff(filepath.Join(userHome(), ".config", "mtty"))[g] {
		return false
	}
	fmt.Fprintln(os.Stderr, toolOffText)
	return true
}

// ---- the list and its changes

func toolList(off map[string]bool) []Msg {
	out := []Msg{}
	for _, t := range agentTools {
		schema := t.schema
		if t.name == "device" { // two switches
			what := slices.DeleteFunc([]string{"battery", "network", "location"}, func(w string) bool { return off[apiGroups[w]] })
			if len(what) == 0 {
				continue
			}
			schema = toolSchema([]string{"what"}, Msg{"what": oneOf(what...)})
		} else if off[toolGroupOf[t.name]] {
			continue
		}
		out = append(out, Msg{"name": t.name, "description": t.about, "inputSchema": schema})
	}
	return out
}

var (
	toolsChangedMu sync.Mutex
	toolsChanged   = make(chan struct{}) // closed at a change, then a new one
)

func toolsChange() <-chan struct{} {
	toolsChangedMu.Lock()
	defer toolsChangedMu.Unlock()
	return toolsChanged
}

func tellToolsChanged() {
	toolsChangedMu.Lock()
	defer toolsChangedMu.Unlock()
	close(toolsChanged)
	toolsChanged = make(chan struct{})
}

// streamMCP is the GET stream of an MCP client: it tells the client when the list of tools changed.
func streamMCP(w http.ResponseWriter, r *http.Request) {
	change := toolsChange()
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	out := http.NewResponseController(w)
	alive := time.NewTicker(mcpStreamAlive)
	defer alive.Stop()
	for line := ": mtty\n\n"; ; {
		if _, err := w.Write([]byte(line)); err != nil || out.Flush() != nil {
			return
		}
		select {
		case <-r.Context().Done():
			return
		case <-alive.C:
			line = ": mtty\n\n"
		case <-change:
			change = toolsChange()
			line = "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}\n\n"
		}
	}
}

// mcpReply answers a request of an MCP client. call runs a tool and gives the whole answer.
func mcpReply(id any, method string, params Msg, off map[string]bool, call func() Msg) Msg {
	switch method {
	case "initialize":
		return rpcResult(id, Msg{
			"protocolVersion": cmp.Or(params.Str("protocolVersion"), "2025-06-18"),
			"capabilities":    Msg{"tools": Msg{"listChanged": true}},
			"serverInfo":      Msg{"name": "mtty", "version": "2"},
			"instructions":    "The Android phone and the mtty app that this Linux system runs in.",
		})
	case "ping":
		return rpcResult(id, Msg{})
	case "tools/list":
		return rpcResult(id, Msg{"tools": toolList(off)})
	case "tools/call":
		return call()
	}
	return rpcError(id, -32601, "Method not found: "+method)
}

// ---- the calls

// currentCall turns a call of a tool of the older server "phone" into one of now. Old chats still know those names.
func currentCall(name string, a Msg) (string, Msg) {
	switch name {
	case "clipboard_get":
		return "clipboard", Msg{}
	case "clipboard_set":
		return "clipboard", a
	case "battery", "network", "location":
		return "device", Msg{"what": name}
	case "share":
		return "open", Msg{"path": a["path"], "text": a["text"]}
	case "delegate_status", "delegate_result", "delegate_wait":
		return "delegate", Msg{"action": strings.TrimPrefix(name, "delegate_"), "id": a["id"], "timeout": a["timeout"]}
	}
	return name, a
}

// callTool runs one tool: {ok, text?, data?, error?}. nil: no such tool.
func (h *Hub) callTool(ctx context.Context, name, session string, a Msg) Msg {
	name, a = currentCall(name, a)
	group := toolGroupOf[name]
	if name == "device" {
		if group = apiGroups[argStr(a, "what")]; group != "device" && group != "location" {
			return toolFail("what is battery, network or location")
		}
	}
	if group == "" && name != "help" {
		return nil
	}
	if toolsOff(h.configDir)[group] {
		return toolFail(toolOffText)
	}
	api := func(cmd, text string) Msg { return h.phoneAPI(ctx, cmd, text, mcpAgent(session), session) }
	text := argStr(a, "text")
	switch name {
	case "help":
		guide, err := helpText(argStr(a, "topic"))
		if err != nil {
			return toolFail(err.Error())
		}
		return Msg{"ok": true, "text": guide}
	case "notify":
		return api("notify", strings.ReplaceAll(argStr(a, "title"), "\n", " ")+"\n"+text)
	case "ask_user":
		options := strList(a["options"])
		b, _ := encodeJSON(Msg{"kind": cmp.Or(argStr(a, "kind"), "confirm"), "question": argStr(a, "question"), "options": options[:min(len(options), 3)]})
		return api("dialog", string(b))
	case "clipboard":
		if text == "" {
			return api("clipboard-get", "")
		}
		return api("clipboard-set", text)
	case "device":
		return api(argStr(a, "what"), "")
	case "open":
		url, path := argStr(a, "url"), argStr(a, "path")
		switch {
		case url != "":
			return api("open", url)
		case path != "" && !filepath.IsAbs(path):
			return toolFail("path must be absolute")
		case path != "":
			return api("share", path)
		case text != "":
			return api("share-text", text)
		}
		return toolFail("Give url, path or text")
	case "speak", "toast":
		return api(name, text)
	case "plan":
		if len(planTodos(a["steps"])) == 0 {
			return toolFail("Give steps: a list of {content, status}")
		}
		return Msg{"ok": true, "text": "Shown"}
	case "delegate":
		return h.delegateTool(ctx, session, a)
	case "key":
		if action := argStr(a, "action"); action != "" && action != "list" {
			return toolFail(keyRunHint) // `use` of an older chat
		}
		return h.keyCall(ctx, Msg{"what": "list", "from": mcpAgent(session), "session": session})
	case "ask_secret":
		fields := a["fields"]
		if s, ok := fields.(string); ok {
			fields = []any{s}
		}
		return h.keyCall(ctx, Msg{"what": "ask", "name": argStr(a, "name"), "why": argStr(a, "why"), "fields": fields, "from": mcpAgent(session), "session": session})
	case "app":
		return h.appTool(ctx, session, argStr(a, "steps"))
	}
	action, id := argStr(a, "action"), argStr(a, "id")
	switch {
	case !slices.Contains([]string{"list", "status", "start", "stop", "restart", "logs"}, action):
		return toolFail("action is list, status, start, stop, restart or logs")
	case action == "list":
		id = ""
	case !safeSessionName(id) || id[0] == '-':
		return toolFail("Give the id of a service (action list names them)")
	}
	ctx, cancel := context.WithTimeout(ctx, svcToolLimit)
	defer cancel()
	return toolText(h.runToolCommand(ctx, session, "", "mtty-svc", action, id))
}

func toolFail(why string) Msg { return Msg{"ok": false, "error": why} }

func toolText(out string, err error) Msg {
	if err != nil {
		return toolFail(strings.TrimSpace(out + "\n" + err.Error()))
	}
	return Msg{"ok": true, "text": out}
}

// delegateTool: the call runs as the older tools did, which also knew the agent as "harness".
func (h *Hub) delegateTool(ctx context.Context, session string, a Msg) Msg {
	switch action := argStr(a, "action"); action {
	case "", "start":
		args := Msg{"harness": strings.ToLower(cmp.Or(argStr(a, "agent"), argStr(a, "harness")))}
		if !slices.Contains(dlgHarnesses, args.Str("harness")) {
			return toolFail("agent is one of " + strings.Join(dlgHarnesses, ", "))
		}
		for _, k := range []string{"prompt", "role", "model", "effort", "account", "cwd"} {
			args[k] = argStr(a, k)
		}
		if truthyVal(a["subagents"]) {
			args["subagents"] = true
		}
		if strings.TrimSpace(args.Str("prompt")) == "" {
			return toolFail("Give the prompt")
		}
		return h.delegateCall(ctx, "delegate", session, args)
	case "status", "result", "wait":
		return h.delegateCall(ctx, "delegate_"+action, session, a)
	case "accounts":
		h.refreshPlans(false)
		return Msg{"ok": true, "text": accountLines(h.usageRows(), time.Now())}
	}
	return toolFail("action is start, status, result, wait or accounts")
}

// appTool runs steps of pp. use, display and help are commands beside `pp run`: they split the steps into parts.
func (h *Hub) appTool(ctx context.Context, session, steps string) Msg {
	type part struct {
		args  []string
		stdin string
	}
	var parts []part
	for l := range strings.Lines(steps) {
		w := strings.Fields(l)
		if len(w) > 0 && w[0] == "pp" {
			w = w[1:]
		}
		switch {
		case len(w) == 0:
		case w[0] == "use" || w[0] == "display" || w[0] == "help":
			parts = append(parts, part{args: w})
		case len(parts) > 0 && parts[len(parts)-1].args[0] == "run":
			parts[len(parts)-1].stdin += strings.TrimRight(l, "\r\n") + "\n"
		default:
			parts = append(parts, part{[]string{"run"}, strings.TrimRight(l, "\r\n") + "\n"})
		}
	}
	if parts == nil {
		return toolFail("Give the steps, one per line")
	}
	ctx, cancel := context.WithTimeout(ctx, appToolLimit)
	defer cancel()
	all := ""
	for _, p := range parts {
		out, err := h.runToolCommand(ctx, session, p.stdin, "pp", p.args...)
		if all += out; err != nil {
			return toolText(all, err)
		}
	}
	return toolText(all, nil)
}

// runToolCommand runs a command of mtty as the shell of the chat does: its folder, its environment and its guard. The text has
// stdout and stderr.
func (h *Hub) runToolCommand(ctx context.Context, session, stdin, name string, args ...string) (string, error) {
	exe, err := os.Executable()
	if err != nil {
		return "", err
	}
	cmd := exec.CommandContext(ctx, exe)
	cmd.Args = append([]string{name}, args...)
	cmd.Dir = h.sessionCwd(session, "")
	cmd.Env = append(h.sessionEnv(session, ""), h.chatEnv(session)...)
	cmd.Stdin = strings.NewReader(stdin)
	cmd.WaitDelay = 2 * time.Second // the holder of a hidden display may keep the pipes
	out, err := cmd.CombinedOutput()
	if errors.Is(err, exec.ErrWaitDelay) {
		err = nil
	}
	if errors.Is(ctx.Err(), context.DeadlineExceeded) {
		err = errors.New("Stopped: it took too long")
	}
	return string(out), err
}

// ---- the server in the files of the agents

// httpMCP is the server mtty over HTTP: no process for each chat. It holds the token.
func (h *Hub) httpMCP() Msg {
	return Msg{"type": "http", "url": fmt.Sprintf("http://127.0.0.1:%d/mcp", h.port), "headers": Msg{"X-Mtty-Token": h.mcpToken, "X-Mtty-Session": "${MTTY_SESSION}", dlgAloneHeader: "${" + dlgNoSubagentsEnv + "}"}}
}

// writePiMCP puts the server into the mcp.json of pi and of Oh My Pi. What the user has there stays, also a switch on our entry.
func (h *Hub) writePiMCP() {
	for _, dir := range []string{h.apPiDir(), h.apOmpDir()} {
		file := filepath.Join(dir, "mcp.json")
		_ = os.Chmod(file, 0o600) // before the token goes in
		err := h.editJSON(file, func(doc map[string]any) error {
			servers, ok := doc["mcpServers"].(map[string]any)
			if !ok && doc["mcpServers"] != nil {
				return errors.New(file + ": mcpServers is not an object")
			}
			entry, _ := servers["mtty"].(map[string]any)
			if entry["command"] != nil {
				return nil // a server of the user with this name
			}
			if entry == nil {
				entry = map[string]any{}
				if dir == h.apPiDir() { // seconds, and its default of 60 ends a question or a helper. Oh My Pi waits 600 s.
					entry["timeout"] = 620
					entry["description"] = "The Android phone and mtty: guides, notifications, clipboard, apps, servers, other agents"
				}
			}
			for k, v := range h.httpMCP() {
				entry[k] = v
			}
			if servers == nil {
				servers = map[string]any{}
			}
			servers["mtty"] = entry
			doc["mcpServers"] = servers
			return nil
		})
		if err != nil {
			h.logError("mcp.json", err.Error())
		}
	}
}
