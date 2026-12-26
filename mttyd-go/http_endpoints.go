package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"
)

const (
	maxUploadBytes = 100 << 20 // 100 MB streaming cap
	maxMCPBody     = 1 << 20   // 1 MB JSON-RPC body cap
)

func toolSchema(required []string, props Msg) Msg {
	if props == nil {
		props = Msg{}
	}
	s := Msg{"type": "object", "properties": props}
	if required != nil {
		s["required"] = required
	}
	return s
}

func prop(kind, about string) Msg {
	m := Msg{"type": kind}
	if about != "" {
		m["description"] = about
	}
	return m
}

func argStr(a Msg, k string) string { return ssJStr(a[k]) }

// phoneTool is one MCP tool. call gives the command and the text of the `api` message that the app knows; a delegate
// tool has none and runs in mttyd.
type phoneTool struct {
	name, about string
	schema      Msg
	call        func(a Msg) (cmd, text string)
}

func sameCmd(cmd string) func(Msg) (string, string) {
	return func(Msg) (string, string) { return cmd, "" }
}

func argCmd(cmd, key string) func(Msg) (string, string) {
	return func(a Msg) (string, string) { return cmd, argStr(a, key) }
}

var phoneTools = []phoneTool{
	{"clipboard_get", "Read the text on the Android clipboard of the phone. Android allows it only while the mtty app is in front.", toolSchema(nil, nil), sameCmd("clipboard-get")},
	{"clipboard_set", "Put text on the Android clipboard of the phone, so the user can paste it into another app.",
		toolSchema([]string{"text"}, Msg{"text": prop("string", "The text to copy")}), argCmd("clipboard-set", "text")},
	{"notify", "Post a notification on the phone. Use it to tell the user that a long job ended or needs them.",
		toolSchema([]string{"title"}, Msg{"title": prop("string", "One short line"), "text": prop("string", "More detail (optional)")}),
		func(a Msg) (string, string) {
			return "notify", strings.ReplaceAll(argStr(a, "title"), "\n", " ") + "\n" + argStr(a, "text")
		}},
	{"toast", "Show a short message at the bottom of the phone screen for a few seconds.", toolSchema([]string{"text"}, Msg{"text": prop("string", "")}), argCmd("toast", "text")},
	{"speak", "Read a text aloud on the phone with the Android voice, after the texts that already wait. Use it only when the user asks to hear something. An empty text stops the speech.",
		toolSchema([]string{"text"}, Msg{"text": prop("string", "")}), argCmd("speak", "text")},
	{"ask_user", "Ask the user a question in a phone notification and wait up to 5 minutes for the answer. kind \"confirm\" gives yes or no, \"choice\" one of 1 to 3 options, \"text\" a typed answer. The notification shows your agent name and chat. An error means no answer.",
		toolSchema([]string{"question"}, Msg{
			"question": prop("string", ""),
			"kind":     Msg{"type": "string", "enum": []string{"confirm", "choice", "text"}, "description": "confirm by default"},
			"options":  Msg{"type": "array", "items": prop("string", ""), "maxItems": 3, "description": "The options for kind \"choice\""},
		}),
		func(a Msg) (string, string) {
			kind := argStr(a, "kind")
			if kind == "" {
				kind = "confirm"
			}
			options := []string{}
			if l, ok := a["options"].([]any); ok {
				for _, o := range l[:min(len(l), 3)] {
					options = append(options, ssJStr(o))
				}
			}
			b, _ := encodeJSON(Msg{"kind": kind, "question": argStr(a, "question"), "options": options})
			return "dialog", string(b)
		}},
	{"location", "Get the location of the phone as JSON: latitude, longitude, accuracy in m, altitude, provider, time. The user sees a notification that your agent read it. Needs the Location permission of mtty.", toolSchema(nil, nil), sameCmd("location")},
	{"battery", "Get the battery of the phone as JSON: percent, charging, temperature.", toolSchema(nil, nil), sameCmd("battery")},
	{"network", "Get the network of the phone as JSON: connected, transport (wifi, cellular, vpn), internet, metered.", toolSchema(nil, nil), sameCmd("network")},
	{"share", "Open the Android share sheet for a file of the Linux system (an absolute path) or for a text, so the user can send it to another app.",
		toolSchema(nil, Msg{"path": prop("string", "Absolute path of a file"), "text": prop("string", "Text to share, when there is no path")}),
		func(a Msg) (string, string) {
			if p := argStr(a, "path"); p != "" {
				return "share", p
			}
			return "share-text", argStr(a, "text")
		}},
	{"open", "Open an http: or https: link in the matching app of the phone.", toolSchema([]string{"url"}, Msg{"url": prop("string", "")}), argCmd("open", "url")},
	{"delegate", "Run another installed CLI coding agent (claude, codex, opencode, antigravity, pi, pimono, hermes) as a tracked subagent of this chat. The user sees it live in mtty with its icon, model, effort and steps. When a user message names one of these agents with an @ (for example @Codex check this), give that part to that agent with this tool.",
		toolSchema([]string{"harness", "prompt"}, Msg{
			"harness": Msg{"type": "string", "enum": []string{"claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes"}, "description": "Target CLI harness"},
			"prompt":  prop("string", "Clear task prompt for the delegated agent"),
			"role":    prop("string", "Short 2-5 word title shown in mtty"),
			"model":   prop("string", "Optional model id for the target harness"),
			"effort":  prop("string", "Optional effort/thinking level (low, medium, high, xhigh)"),
			"cwd":     prop("string", "Optional working directory (defaults to session folder)"),
		}), nil},
	{"delegate_status", "Check the status of a delegated subagent by id, or list all delegates of this chat when id is omitted.",
		toolSchema(nil, Msg{"id": prop("string", "Optional delegate id (omit to list all delegates)")}), nil},
	{"delegate_result", "Read the full saved answer (or latest streaming reply) of a delegated subagent by id.",
		toolSchema([]string{"id"}, Msg{"id": prop("string", "Delegate id")}), nil},
	{"delegate_wait", "Wait for a delegated subagent to finish and return its full answer, with an optional timeout in seconds.",
		toolSchema([]string{"id"}, Msg{"id": prop("string", "Delegate id"), "timeout": prop("integer", "Optional timeout in seconds (default 600)")}), nil},
}

func toolList() []Msg {
	out := make([]Msg, 0, len(phoneTools))
	for _, t := range phoneTools {
		out = append(out, Msg{"name": t.name, "description": t.about, "inputSchema": t.schema})
	}
	return out
}

// mcpAgents is the name of the agent of each chat, from its `initialize`: the app shows who asks.
var (
	mcpAgentMu sync.Mutex
	mcpAgents  = map[string]string{}
)

const mcpAgentsMax = 256

func noteMCPAgent(session, client string) {
	name := strings.TrimSpace(client)
	switch strings.ToLower(name) {
	case "claude-code":
		name = "Claude Code"
	case "codex-mcp-client", "codex":
		name = "Codex"
	case "opencode":
		name = "OpenCode"
	case "gemini-cli-mcp-client":
		name = "Gemini"
	case "hermes":
		name = "Hermes"
	}
	mcpAgentMu.Lock()
	defer mcpAgentMu.Unlock()
	if _, known := mcpAgents[session]; !known && len(mcpAgents) >= mcpAgentsMax {
		for k := range mcpAgents { // any one: the name is only a label
			delete(mcpAgents, k)
			break
		}
	}
	mcpAgents[session] = ssHead(name, 40)
}

func mcpAgent(session string) string {
	mcpAgentMu.Lock()
	defer mcpAgentMu.Unlock()
	return mcpAgents[session]
}

func (h *Hub) sameToken(given string) bool {
	if h.token == "" || len(given) != len(h.token) {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(given), []byte(h.token)) == 1
}

func extractUploadToken(r *http.Request) string {
	if t := r.Header.Get("x-mtty-token"); t != "" {
		return t
	}
	if auth := r.Header.Get("Authorization"); strings.HasPrefix(auth, "Bearer ") {
		return strings.TrimPrefix(auth, "Bearer ")
	}
	return r.URL.Query().Get("token")
}

func sanitizeUploadName(name string) string {
	name = strings.TrimSpace(name)
	if name == "" {
		name = "file"
	}
	// Strip any directory components (POSIX or Windows separators).
	if i := strings.LastIndexAny(name, `/\`); i >= 0 {
		name = name[i+1:]
	}
	var b strings.Builder
	b.Grow(len(name))
	for _, r := range name {
		switch {
		case r >= 'a' && r <= 'z',
			r >= 'A' && r <= 'Z',
			r >= '0' && r <= '9',
			r == '.', r == '_', r == '-':
			b.WriteRune(r)
		default:
			b.WriteByte('_')
		}
	}
	clean := strings.Trim(b.String(), ".")
	if clean == "" {
		clean = "file"
	}
	if len(clean) > 120 {
		clean = clean[len(clean)-120:]
	}
	return clean
}

func writeJSONResp(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func (h *Hub) handleUploadHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSONResp(w, http.StatusMethodNotAllowed, Msg{"error": "method not allowed"})
		return
	}
	if r.Header.Get("Origin") != "" {
		http.Error(w, "forbidden", http.StatusForbidden)
		return
	}
	if !h.sameToken(extractUploadToken(r)) {
		http.Error(w, "unauthorized", http.StatusUnauthorized)
		return
	}
	h.receiveUpload(w, r)
}

func attachDir() string { return filepath.Join(os.TempDir(), "mtty-attach") }

// sweepAttachments removes attachments older than a day. A file of a queued message stays.
func (h *Hub) sweepAttachments() {
	entries, err := os.ReadDir(attachDir())
	if err != nil {
		return
	}
	queue, _ := os.ReadFile(filepath.Join(h.configDir, "queue.json"))
	for _, e := range entries {
		if fi, err := e.Info(); err == nil && time.Since(fi.ModTime()) > 24*time.Hour && !bytes.Contains(queue, []byte(e.Name())) {
			_ = os.Remove(filepath.Join(attachDir(), e.Name()))
		}
	}
}

// receiveUpload writes the body to the attachment folder. The caller checked who sends it.
func (h *Hub) receiveUpload(w http.ResponseWriter, r *http.Request) {
	fail := func(code int, err string) { writeJSONResp(w, code, Msg{"error": err}) }
	if r.ContentLength > maxUploadBytes {
		fail(http.StatusRequestEntityTooLarge, "file too large")
		return
	}
	if err := os.MkdirAll(attachDir(), 0o700); err != nil {
		fail(http.StatusInternalServerError, err.Error())
		return
	}
	h.sweepAttachments()
	var id [4]byte
	_, _ = rand.Read(id[:])
	name := hex.EncodeToString(id[:]) + "-" + sanitizeUploadName(r.URL.Query().Get("name"))
	dest := filepath.Join(attachDir(), name)
	f, err := os.OpenFile(dest, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		fail(http.StatusInternalServerError, err.Error())
		return
	}
	n, err := io.Copy(f, io.LimitReader(r.Body, maxUploadBytes+1))
	cerr := f.Close()
	switch {
	case err != nil:
		_ = os.Remove(dest)
		fail(http.StatusBadRequest, err.Error())
	case cerr != nil:
		_ = os.Remove(dest)
		fail(http.StatusInternalServerError, cerr.Error())
	case n > maxUploadBytes:
		_ = os.Remove(dest)
		fail(http.StatusRequestEntityTooLarge, "file too large")
	default:
		writeJSONResp(w, http.StatusOK, Msg{"path": dest, "name": name, "bytes": n})
	}
}

func (h *Hub) handleMCPHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Header.Get("Origin") != "" || !h.sameToken(r.Header.Get("x-mtty-token")) {
		http.Error(w, "forbidden", http.StatusForbidden)
		return
	}
	if r.Method == http.MethodDelete {
		w.WriteHeader(http.StatusOK)
		return
	}
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	defer r.Body.Close()

	body, err := io.ReadAll(io.LimitReader(r.Body, maxMCPBody+1))
	if err != nil {
		writeJSONResp(w, http.StatusBadRequest, Msg{
			"jsonrpc": "2.0",
			"id":      nil,
			"error":   Msg{"code": -32700, "message": "Read error"},
		})
		return
	}
	if len(body) > maxMCPBody {
		http.Error(w, "payload too large", http.StatusRequestEntityTooLarge)
		return
	}

	session := r.Header.Get("x-mtty-session")
	if !safeSessionName(session) {
		session = ""
	}

	var raw any
	if err := json.Unmarshal(body, &raw); err != nil {
		writeJSONResp(w, http.StatusBadRequest, Msg{
			"jsonrpc": "2.0",
			"id":      nil,
			"error":   Msg{"code": -32700, "message": "Parse error"},
		})
		return
	}

	switch v := raw.(type) {
	case []any:
		var out []Msg
		for _, item := range v {
			obj, ok := item.(map[string]any)
			if !ok {
				out = append(out, rpcError(nil, -32600, "Invalid Request"))
				continue
			}
			if resp := h.handleMCPRPC(r.Context(), Msg(obj), session); resp != nil {
				out = append(out, resp)
			}
		}
		if len(out) == 0 {
			w.WriteHeader(http.StatusAccepted)
			return
		}
		writeJSONResp(w, http.StatusOK, out)
	case map[string]any:
		resp := h.handleMCPRPC(r.Context(), Msg(v), session)
		if resp == nil {
			w.WriteHeader(http.StatusAccepted)
			return
		}
		writeJSONResp(w, http.StatusOK, resp)
	default:
		writeJSONResp(w, http.StatusBadRequest, rpcError(nil, -32600, "Invalid Request"))
	}
}

func rpcResult(id any, result any) Msg {
	return Msg{"jsonrpc": "2.0", "id": id, "result": result}
}

func rpcError(id any, code int, message string) Msg {
	return Msg{"jsonrpc": "2.0", "id": id, "error": Msg{"code": code, "message": message}}
}

func (h *Hub) handleMCPRPC(ctx context.Context, req Msg, session string) Msg {
	id, hasID := req["id"]
	method := req.Str("method")
	if method == "" {
		if !hasID {
			return nil
		}
		return rpcError(id, -32600, "Invalid Request")
	}

	// Notifications have no id.
	if !hasID {
		return nil
	}

	switch method {
	case "initialize":
		proto := "2025-06-18"
		if params, ok := req["params"].(map[string]any); ok {
			if p, ok := params["protocolVersion"].(string); ok && p != "" {
				proto = p
			}
			if info, ok := params["clientInfo"].(map[string]any); ok {
				noteMCPAgent(session, Msg(info).Str("name"))
			}
		}
		return rpcResult(id, Msg{
			"protocolVersion": proto,
			"capabilities":    Msg{"tools": Msg{}},
			"serverInfo":      Msg{"name": "mtty-phone", "version": "1"},
			"instructions":    "Tools for the Android phone that runs this Linux system (the mtty app).",
		})
	case "ping":
		return rpcResult(id, Msg{})
	case "tools/list":
		return rpcResult(id, Msg{"tools": toolList()})
	case "tools/call":
		params, _ := req["params"].(map[string]any)
		name, _ := params["name"].(string)
		args, _ := params["arguments"].(map[string]any)
		i := slices.IndexFunc(phoneTools, func(t phoneTool) bool { return t.name == name })
		if i < 0 {
			return rpcError(id, -32602, "Unknown tool: "+name)
		}
		return rpcResult(id, h.callMCPTool(ctx, phoneTools[i], Msg(args), session))
	default:
		return rpcError(id, -32601, "Method not found: "+method)
	}
}

func (h *Hub) callMCPTool(ctx context.Context, tool phoneTool, args Msg, session string) Msg {
	if args == nil {
		args = Msg{}
	}
	var r Msg
	if tool.call == nil {
		r = h.delegateCall(ctx, tool.name, session, args)
	} else {
		cmd, text := tool.call(args)
		r = h.phoneAPI(ctx, cmd, text, mcpAgent(session), session)
	}
	out, failed := "", !isTruthy(r["ok"])
	switch {
	case failed:
		if out = ssJStr(r["error"]); out == "" {
			out = "The call failed"
		}
	case r["text"] != nil:
		out = ssJStr(r["text"])
	case r["data"] != nil:
		b, _ := encodeJSON(r["data"])
		out = string(b)
	default:
		out = "Done"
	}
	return Msg{"content": []Msg{{"type": "text", "text": out}}, "isError": failed}
}

// phoneAPI runs one call of the phone through the app, as mtty-api does: {ok, text?, data?, error?}.
func (h *Hub) phoneAPI(ctx context.Context, cmd, text, from, session string) Msg {
	ch := make(chan Msg, 1)
	req := addAPIWaiter(&apiWaiter{answer: ch}, apiTimeout(cmd))
	h.Broadcast(Msg{"t": "api", "req": req, "cmd": cmd, "text": text, "from": ssHead(from, 40), "session": session})
	select {
	case r := <-ch:
		return r
	case <-ctx.Done(): // the agent gave up
		takeAPIWaiter(req)
		return Msg{"ok": false, "error": "The call was cancelled"}
	}
}

func safeSessionName(s string) bool {
	if len(s) == 0 || len(s) > 80 {
		return false
	}
	for i := 0; i < len(s); i++ {
		b := s[i]
		if !((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9') || b == '_' || b == '.' || b == '-') {
			return false
		}
	}
	return true
}
