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

func (h *Hub) sameToken(given string) bool { return sameSecret(h.token, given) }

func sameSecret(want, given string) bool {
	return want != "" && subtle.ConstantTimeCompare([]byte(given), []byte(want)) == 1
}

// mcpTokenFile has the token that the agents send to the loopback port. Another app of the phone can sit on that port while
// mttyd is down, and gets it then: it opens no link.
const mcpTokenFile = "token-mcp"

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
	if r.Header.Get("Origin") != "" || !h.sameToken(r.Header.Get("x-mtty-token")) && !sameSecret(h.mcpToken, r.Header.Get("x-mtty-token")) {
		http.Error(w, "forbidden", http.StatusForbidden)
		return
	}
	if r.Method == http.MethodDelete {
		w.WriteHeader(http.StatusOK)
		return
	}
	if r.Method == http.MethodGet {
		streamMCP(w, r)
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
	alone := r.Header.Get(dlgAloneHeader) == "1"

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
			if resp := h.handleMCPRPC(r.Context(), Msg(obj), session, alone); resp != nil {
				out = append(out, resp)
			}
		}
		if len(out) == 0 {
			w.WriteHeader(http.StatusAccepted)
			return
		}
		writeJSONResp(w, http.StatusOK, out)
	case map[string]any:
		resp := h.handleMCPRPC(r.Context(), Msg(v), session, alone)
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

// handleMCPRPC answers one call. alone: it comes from a delegate that starts no other agent.
func (h *Hub) handleMCPRPC(ctx context.Context, req Msg, session string, alone bool) Msg {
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

	params, _ := req["params"].(map[string]any)
	if method == "initialize" {
		info, _ := params["clientInfo"].(map[string]any)
		noteMCPAgent(session, Msg(info).Str("name"))
	}
	off := toolsOff(h.configDir)
	off["agents"] = off["agents"] || alone
	s := h.sessionByName(session)
	off[planGroup] = s == nil || !wantsPlan(s.Window)
	return mcpReply(id, method, params, off, func() Msg {
		name, _ := params["name"].(string)
		args, _ := params["arguments"].(map[string]any)
		if tool, a := currentCall(name, args); alone && tool == "delegate" && (argStr(a, "action") == "" || argStr(a, "action") == "start") {
			return rpcResult(id, toolResult(toolFail(dlgNoSubagentsText)))
		}
		r := h.callTool(ctx, name, session, args)
		if r == nil {
			return rpcError(id, -32602, "Unknown tool: "+name)
		}
		return rpcResult(id, toolResult(r))
	})
}

// toolResult is the answer of tools/call for {ok, text?, data?, error?}.
func toolResult(r Msg) Msg {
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
