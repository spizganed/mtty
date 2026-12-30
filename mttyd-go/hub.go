package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"runtime"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/gorilla/websocket"
)

const (
	wsPingEvery = 30 * time.Second
	// A link that sent no frame (a pong too) for this long is dead.
	wsDeadAfter = 75 * time.Second
	wsWriteWait = 60 * time.Second
	wsReadLimit = 64 << 20
	// Terminal bytes that may wait for one link. Above it the link loses the stream and gets a fresh snapshot later.
	termQueueMax = 2 << 20
	// Text that may wait for one link. Text is never dropped: a link this far behind is closed.
	textQueueMax = 64 << 20
	// The writer joins terminal chunks up to this size into one frame.
	termFrameMax = 64 << 10
	errorLogMax  = 512 << 10
)

var errorLogMu sync.Mutex

type Msg map[string]any

func (m Msg) Str(k string) string {
	v, _ := m[k].(string)
	return v
}

func (m Msg) Int(k string) int {
	switch v := m[k].(type) {
	case float64:
		return int(v)
	case int:
		return v
	}
	return 0
}

func (m Msg) Bool(k string) (bool, bool) {
	v, ok := m[k].(bool)
	return v, ok
}

type outFrame struct {
	term bool
	data []byte
}

// Client is one WebSocket link. Senders never touch the socket: they add to the queue and one goroutine writes it,
// so a slow or frozen link holds up nobody else.
type Client struct {
	conn     *websocket.Conn
	isPC     bool
	lookApp  atomic.Bool // this link shares the look (look.go)
	isApp    bool        // the link of the app, not of a command: it gets `key-ask`
	pcID     string
	attached string
	followed map[string]bool
	mu       sync.Mutex
	mayRun   func() bool // of a PC: it is still paired
	usageAll atomic.Bool // it asked for usage-all: it gets a new one after a reset

	writeMu    sync.Mutex // guards the fields below; never held during a socket write
	closed     bool
	started    bool
	queue      []outFrame
	textBytes  int
	termBytes  int
	termLost   bool // terminal output was dropped: resync sends a snapshot
	resync     func(*Client)
	wake       chan struct{}
	done       chan struct{}
	session    string // the session of the last follow or attach: it gets `status`
	lastStatus string

	modMu sync.Mutex
	mods  map[string][]func()
}

func newClient(conn *websocket.Conn, isPC bool, pcID string) *Client {
	c := &Client{conn: conn, isPC: isPC, pcID: pcID, followed: make(map[string]bool)}
	c.writeMu.Lock()
	c.startWriter()
	c.writeMu.Unlock()
	return c
}

// startWriter runs under writeMu.
func (c *Client) startWriter() {
	if c.started || c.closed {
		return
	}
	c.started = true
	c.wake = make(chan struct{}, 1)
	c.done = make(chan struct{})
	if c.conn != nil {
		go c.writeLoop()
	}
}

func (c *Client) signal() {
	select {
	case c.wake <- struct{}{}:
	default:
	}
}

func encodeJSON(v any) ([]byte, error) {
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	if err := e.Encode(v); err != nil {
		return nil, err
	}
	return bytes.TrimSuffix(b.Bytes(), []byte("\n")), nil
}

func (c *Client) SendJSON(v any) error {
	b, err := encodeJSON(v)
	if err != nil {
		return err
	}
	return c.sendText(b)
}

// sendText queues one encoded message. b may be shared between links: nobody changes it.
func (c *Client) sendText(b []byte) error {
	c.writeMu.Lock()
	if c.closed {
		c.writeMu.Unlock()
		return net.ErrClosed
	}
	if c.textBytes+len(b) > textQueueMax {
		c.writeMu.Unlock()
		c.Close()
		return net.ErrClosed
	}
	c.startWriter()
	c.queue = append(c.queue, outFrame{data: b})
	c.textBytes += len(b)
	c.writeMu.Unlock()
	c.signal()
	return nil
}

// SendBinary queues terminal bytes. b may be shared between links: nobody changes it.
func (c *Client) SendBinary(b []byte) error {
	c.writeMu.Lock()
	if c.closed {
		c.writeMu.Unlock()
		return net.ErrClosed
	}
	c.startWriter()
	switch {
	case c.termLost: // the snapshot will hold it
	case c.termBytes > 0 && c.termBytes+len(b) > termQueueMax: // a snapshot alone can be larger
		c.dropTermLocked()
		c.termLost = true
	default:
		c.queue = append(c.queue, outFrame{term: true, data: b})
		c.termBytes += len(b)
	}
	c.writeMu.Unlock()
	c.signal()
	return nil
}

// loseTerm makes the writer get a new snapshot (resync) after the text that waits.
func (c *Client) loseTerm() {
	c.writeMu.Lock()
	if c.closed || !c.started {
		c.writeMu.Unlock()
		return
	}
	c.dropTermLocked()
	c.termLost = true
	c.writeMu.Unlock()
	c.signal()
}

func (c *Client) dropTermLocked() {
	keep := c.queue[:0]
	for _, f := range c.queue {
		if f.term {
			c.termBytes -= len(f.data)
		} else {
			keep = append(keep, f)
		}
	}
	clear(c.queue[len(keep):])
	c.queue = keep
}

// resetTerm forgets the terminal bytes that wait: they are of a session that this link left.
func (c *Client) resetTerm() {
	c.writeMu.Lock()
	c.dropTermLocked()
	c.termLost = false
	c.writeMu.Unlock()
}

func (c *Client) writeLoop() {
	ping := time.NewTicker(wsPingEvery)
	defer ping.Stop()
	var scratch []byte
	write := func(kind int, b []byte) bool {
		_ = c.conn.SetWriteDeadline(time.Now().Add(wsWriteWait))
		if err := c.conn.WriteMessage(kind, b); err != nil {
			c.Close()
			return false
		}
		return true
	}
	for {
		select {
		case <-ping.C:
			if c.conn.WriteControl(websocket.PingMessage, nil, time.Now().Add(wsWriteWait)) != nil {
				c.Close()
				return
			}
		default:
		}
		c.writeMu.Lock()
		if c.closed {
			c.writeMu.Unlock()
			return
		}
		batch := c.queue
		c.queue = nil
		lost, resync := c.termLost, c.resync
		c.writeMu.Unlock()

		if len(batch) == 0 {
			if lost && resync != nil {
				resync(c)
				continue
			}
			select {
			case <-c.wake:
			case <-c.done:
				return
			case <-ping.C:
				if c.conn.WriteControl(websocket.PingMessage, nil, time.Now().Add(wsWriteWait)) != nil {
					c.Close()
					return
				}
			}
			continue
		}
		for i := 0; i < len(batch); {
			f := batch[i]
			n := 1
			kind, data := websocket.TextMessage, f.data
			if f.term {
				kind = websocket.BinaryMessage
				size := len(f.data)
				for i+n < len(batch) && batch[i+n].term && size+len(batch[i+n].data) <= termFrameMax {
					size += len(batch[i+n].data)
					n++
				}
				if n > 1 {
					scratch = scratch[:0]
					for _, x := range batch[i : i+n] {
						scratch = append(scratch, x.data...)
					}
					data = scratch
				}
			}
			if !write(kind, data) {
				return
			}
			c.writeMu.Lock()
			if f.term {
				c.termBytes -= len(data)
			} else {
				c.textBytes -= len(data)
			}
			c.writeMu.Unlock()
			clear(batch[i : i+n]) // the bytes can go while the rest is written
			i += n
		}
	}
}

func (c *Client) isClosed() bool {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	return c.closed
}

func (c *Client) Close() {
	c.writeMu.Lock()
	if c.closed {
		c.writeMu.Unlock()
		return
	}
	c.closed = true
	c.queue = nil
	if c.done != nil {
		close(c.done)
	}
	c.writeMu.Unlock()
	if c.conn != nil {
		_ = c.conn.Close()
	}
}

func (c *Client) SendError(msg string) {
	_ = c.SendJSON(Msg{"t": "error", "error": msg})
}

// runModule runs fn after the earlier work of queue q of this link, beside the other queues. The goroutine of a queue
// ends when it is empty. latest: only the newest waiting fn counts.
func (c *Client) runModule(q string, latest bool, fn func()) {
	c.modMu.Lock()
	defer c.modMu.Unlock()
	if c.mods == nil {
		c.mods = make(map[string][]func())
	}
	waiting, running := c.mods[q]
	if latest {
		waiting = nil
	}
	c.mods[q] = append(waiting, fn)
	if running {
		return
	}
	go func() {
		for {
			c.modMu.Lock()
			l := c.mods[q]
			if len(l) == 0 {
				delete(c.mods, q)
				c.modMu.Unlock()
				return
			}
			next := l[0]
			c.mods[q] = l[1:]
			c.modMu.Unlock()
			if c.mayRun == nil || c.mayRun() { // a PC that was removed gets nothing more
				next()
			}
		}
	}()
}

// waits is true when queue q has work after the one that runs.
func (c *Client) waits(q string) bool {
	c.modMu.Lock()
	defer c.modMu.Unlock()
	return len(c.mods[q]) > 0
}

// SessionInfo is one session. A published one (in Hub.sessions) changes only through Hub.updateSession, which puts a new
// copy there: a reader may use the pointer after it let go of the lock.
type SessionInfo struct {
	Name       string `json:"name"`
	Path       string `json:"path"`
	Window     string `json:"window"`
	Title      string `json:"title"`
	Busy       bool   `json:"busy"`
	Headless   bool   `json:"headless"`
	Ready      bool   `json:"ready"`
	StatusFile string `json:"-"`
	JSONLFile  string `json:"-"`
	Gen        int    `json:"-"`
	Resume     string `json:"-"` // the chat that a terminal window resumed
	StartedAt  int64  `json:"-"` // ms: the user opened it then (startOf)
}

type Hub struct {
	home      string
	configDir string
	cacheDir  string
	mttydDir  string
	port      int
	token     string // of the links: full rights, only on the socket
	mcpToken  string // of the agents, on the loopback port: only their tools

	cids      sentCids
	queue     msgQueue
	titles    titleMaker
	slash     slashProbe
	missed    missedAlerts
	screens   screenViews
	open      openState
	dlgRows   sync.Map // session -> dlgSeen
	dlgScans  sync.Map // session -> *delegateScan
	dlgHist   dlgHistoryCache
	notesMu   sync.Mutex // one writer of the agent notes
	rewoundMu sync.Mutex
	rewound   map[string]string // session -> the checkpoint of the files that its agent knows (noteRewind)

	mu       sync.RWMutex
	clients  map[*Client]bool
	sessions map[string]*SessionInfo
	sessGen  map[string]int

	// tellMu is held from the look at the sessions to the last send, so an older list never comes after a newer one.
	tellMu    sync.Mutex
	lastBusy  bool
	lastCount int
	idle      chan struct{} // the last session closed

	// confMu is held over each read, change and write of a JSON file in the config folder.
	confMu sync.Mutex

	pty  *PTYManager
	chat *ChatManager
	web  *WebServer

	sound soundState
	plans planPolls
}

func hubDirs() (home, conf string, err error) {
	home = os.Getenv("HOME")
	if home == "" {
		if home, err = os.UserHomeDir(); err != nil || home == "" {
			return "", "", errors.New("HOME is not set")
		}
	}
	// It would write its token into the folder that it starts in: a project, maybe a public one.
	if !filepath.IsAbs(home) {
		return "", "", fmt.Errorf("HOME is not an absolute path: %q", home)
	}
	return home, filepath.Join(home, ".config", "mtty"), nil
}

// loadToken reads the token of the links, or makes one. A short file was cut by a full disk or a kill.
func loadToken(path string) (string, error) {
	b, err := os.ReadFile(path)
	if err == nil {
		if t := strings.TrimSpace(string(b)); len(t) >= 32 {
			return t, nil
		}
	} else if !errors.Is(err, fs.ErrNotExist) {
		return "", err
	}
	buf := make([]byte, 24)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	t := hex.EncodeToString(buf)
	return t, writeAtomicFile(path, []byte(t+"\n"), 0o600)
}

func NewHub() (*Hub, error) {
	home, cfgDir, err := hubDirs()
	if err != nil {
		return nil, err
	}
	port := 8767
	if p := os.Getenv("MTTY_PORT"); p != "" {
		if n, err := strconv.Atoi(p); err == nil && n > 0 && n < 65536 {
			port = n
		}
	}
	mttydDir := os.Getenv("MTTYD_DIR")
	if mttydDir == "" {
		mttydDir = "/opt/mtty/mttyd"
	}
	cacheDir := filepath.Join(home, ".cache", "mtty")
	if err := os.MkdirAll(cfgDir, 0o700); err != nil {
		return nil, err
	}
	if err := os.MkdirAll(filepath.Join(cacheDir, "status"), 0o700); err != nil {
		return nil, err
	}
	token, err := loadToken(filepath.Join(cfgDir, "token"))
	if err != nil {
		return nil, fmt.Errorf("token: %w", err)
	}
	mcpToken, err := loadToken(filepath.Join(cfgDir, mcpTokenFile))
	if err != nil {
		return nil, fmt.Errorf("token: %w", err)
	}

	h := &Hub{
		home:      home,
		configDir: cfgDir,
		cacheDir:  cacheDir,
		mttydDir:  mttydDir,
		port:      port,
		token:     token,
		mcpToken:  mcpToken,
		clients:   make(map[*Client]bool),
		sessions:  make(map[string]*SessionInfo),
		sessGen:   make(map[string]int),
		idle:      make(chan struct{}, 1),
	}
	h.cids.load(cfgDir)
	h.queue.load(h)
	h.pty = NewPTYManager(h)
	h.chat = NewChatManager(h)
	h.web = NewWebServer(h)
	h.pty.adoptHosted()
	h.BroadcastSessions() // the busy state for the first link
	return h, nil
}

// logError writes one line to ~/.config/mtty/errors.log (the Logs screen shows it) and to stderr.
func (h *Hub) logError(what, msg string) {
	msg, _, _ = strings.Cut(msg, "\n")
	line := what + ": " + ssHead(msg, 300)
	log.Print(line)
	path := filepath.Join(h.configDir, "errors.log")
	errorLogMu.Lock()
	defer errorLogMu.Unlock()
	if st, err := os.Stat(path); err == nil && st.Size() > errorLogMax {
		if rf, err := os.Open(path); err == nil {
			if _, err := rf.Seek(-errorLogMax/2, io.SeekEnd); err == nil {
				if b, err := io.ReadAll(rf); err == nil {
					if i := bytes.IndexByte(b, '\n'); i >= 0 {
						b = b[i+1:]
					}
					_ = writeAtomicFile(path, b, 0o600)
				}
			}
			_ = rf.Close()
		}
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return
	}
	defer f.Close()
	_, _ = fmt.Fprintf(f, "%s %s\n", time.Now().UTC().Format("2006-01-02T15:04:05.000Z"), line)
}

// guard keeps a panic of one task from ending the daemon with every session in it.
func (h *Hub) guard(what string) {
	if r := recover(); r != nil {
		h.logError("panic in "+what, fmt.Sprint(r))
		_, _ = os.Stderr.Write(debug.Stack())
	}
}

// spawn runs fn in the background under guard.
func (h *Hub) spawn(what string, fn func()) {
	go func() {
		defer h.guard(what)
		fn()
	}()
}

// pcGets names the messages for all links that a paired PC gets too. The rest is for the phone.
func pcGets(t string) bool {
	return t == "sessions" || t == "wake" || t == "projects" || t == "agents"
}

func (h *Hub) clientList(pick func(*Client) bool) []*Client {
	h.mu.RLock()
	defer h.mu.RUnlock()
	list := make([]*Client, 0, len(h.clients))
	for c := range h.clients {
		if pick(c) {
			list = append(list, c)
		}
	}
	return list
}

func (h *Hub) phoneClients(except *Client) []*Client {
	return h.clientList(func(c *Client) bool { return !c.isPC && c != except })
}

func (h *Hub) Broadcast(v any) {
	pc := false
	if m, ok := v.(Msg); ok {
		if m["t"] == "alert" {
			h.alert(m)
			return
		}
		pc = pcGets(m.Str("t"))
	}
	list := h.clientList(func(c *Client) bool { return pc || !c.isPC })
	if len(list) == 0 {
		return
	}
	b, err := encodeJSON(v)
	if err != nil {
		h.logError("broadcast", err.Error())
		return
	}
	for _, c := range list {
		_ = c.sendText(b)
	}
}

// BroadcastSessions tells every link the sessions, the `wake` mark when it changed, and each link the state of its session.
func (h *Hub) BroadcastSessions() {
	defer h.queue.kick() // a queued message can go in now
	h.tellMu.Lock()
	defer h.tellMu.Unlock()
	p := h.SessionsPayload()
	h.open.news.Store(true)
	h.Broadcast(p)
	if busy := h.anyBusy(); busy != h.lastBusy {
		h.lastBusy = busy
		h.Broadcast(Msg{"t": "wake", "busy": busy})
	}
	rows, _ := p["list"].([]Msg)
	if len(rows) == 0 && h.lastCount > 0 {
		select {
		case h.idle <- struct{}{}:
		default:
		}
	}
	h.lastCount = len(rows)
	for _, c := range h.clientList(func(*Client) bool { return true }) {
		h.sendStatus(c, rows)
	}
}

// sendStatus sends `status` when the session of the link changed.
func (h *Hub) sendStatus(c *Client, rows []Msg) {
	c.writeMu.Lock()
	name, last := c.session, c.lastStatus
	c.writeMu.Unlock()
	if name == "" {
		return
	}
	var one any
	for _, r := range rows {
		if r["name"] == name {
			one = r
			break
		}
	}
	b, err := encodeJSON(Msg{"t": "status", "session": one})
	if err != nil || string(b) == last {
		return
	}
	c.writeMu.Lock()
	same := c.session == name
	if same {
		c.lastStatus = string(b)
	}
	c.writeMu.Unlock()
	if same {
		_ = c.sendText(b)
	}
}

// setSession notes the session that a link shows now and sends its status.
func (h *Hub) setSession(c *Client, name string) {
	c.writeMu.Lock()
	c.session, c.lastStatus = name, ""
	c.writeMu.Unlock()
	h.tellMu.Lock()
	defer h.tellMu.Unlock()
	rows, _ := h.SessionsPayload()["list"].([]Msg)
	h.sendStatus(c, rows)
}

// updateSession changes the published session of this name and generation: fn gets a copy and returns true when it changed it.
func (h *Hub) updateSession(name string, gen int, fn func(*SessionInfo) bool) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	cur := h.sessions[name]
	if cur == nil || cur.Gen != gen {
		return false
	}
	cp := *cur
	if !fn(&cp) {
		return false
	}
	h.sessions[name] = &cp
	h.open.news.Store(true)
	return true
}

// dropSession takes a session off the list when it is still this generation.
func (h *Hub) dropSession(name string, gen int) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	if cur := h.sessions[name]; cur == nil || cur.Gen != gen {
		return false
	}
	delete(h.sessions, name)
	return true
}

// queueOf names the queue of a message, or "" for one that runs at once on the reader. A queue keeps its order and runs
// beside the others: keys, Send and Stop never wait for a search, a model list or a big delete.
func queueOf(t string) string {
	switch t {
	case "list", "visible", "new", "follow", "attach", "resize", "scroll-end", "scrollbar", "scroll-to", "screen", "capture", "kill",
		"svc", "api", "api-res", "run", "key", "key-answer", "keys-scan":
		return ""
	case "models", "oc-auth-list":
		return "models"
	case "history", "history-delete", "history-peek", "chat-size", "subagent":
		return "history"
	case "history-search":
		return "search"
	case "usage-all", "usage-history", "usage-refresh", "agy-usage":
		return "usage"
	case "projects", "project-new", "project-trash", "workspace-add", "workspace-remove", "branches", "branch-use", "workspaces", "project-icon":
		return "projects"
	case "repos", "project-clone":
		return "github"
	case "workspace-find":
		return "find"
	case "storage-clean", "storage-delete", "tmp-clean":
		return "storage"
	case "open", "open-path", "cat", "read-file", "save", "ls", "files", "project-files":
		return "files"
	case "sound", "sound-enable", "sound-set":
		return "sound"
	case "hub":
		return "hub"
	case "checkpoint", "checkpoint-snapshot", "checkpoint-list", "checkpoints", "rewind-look", "rewind", "rewind-chat", "turn-diff", "turn-hunks", "turn-hunk":
		return "rewind"
	}
	return "chat"
}

func (h *Hub) sendErrorID(c *Client, id any, text string) {
	m := Msg{"t": "error", "error": text}
	if id != nil {
		m["id"] = id
	}
	_ = c.SendJSON(m)
}

func (h *Hub) Dispatch(c *Client, m Msg) {
	t := m.Str("t")
	defer func() {
		if r := recover(); r != nil {
			h.logError("panic in "+t, fmt.Sprint(r))
			_, _ = os.Stderr.Write(debug.Stack())
			h.sendErrorID(c, m["id"], "mttyd failed on "+t)
		}
	}()
	if c.isPC {
		if !pcMay[t] {
			h.sendErrorID(c, m["id"], "That works only on the phone.")
			return
		}
		if t == "new" {
			// `login` is a command line, and the guard follows the setting of the phone.
			delete(m, "login")
			delete(m, "guard")
		}
		delete(m, "req") // with it a message is the answer of the phone to a request (svc, run, api)
	}
	for _, handle := range []func(*Client, string, Msg) bool{
		h.handleSessionMsg,
		h.handleChatHistoryMsg,
		h.handleWebMsg,
		h.handleDelegatesCheckpointsMsg,
		h.handleSettingsMsg,
		h.handleBridgesAgentsMsg,
		h.handleProjectsGitMsg,
		h.handleChatExtraMsg,
		h.handleAgentsProvidersExtraMsg,
		h.handleSchedulesStorageExtraMsg,
	} {
		if handle(c, t, m) {
			return
		}
	}
	h.sendErrorID(c, m["id"], "unknown message: "+t)
}

var upgrader = websocket.Upgrader{
	ReadBufferSize:  4096,
	WriteBufferSize: 4096,
	CheckOrigin:     func(r *http.Request) bool { return true }, // serveWS refuses each Origin before
}

func (h *Hub) serveWS(w http.ResponseWriter, r *http.Request) {
	if r.Header.Get("Origin") != "" {
		http.Error(w, "forbidden", http.StatusForbidden)
		return
	}
	if !h.sameToken(r.URL.Query().Get("token")) {
		http.Error(w, "unauthorized", http.StatusUnauthorized)
		return
	}
	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	conn.SetReadLimit(wsReadLimit)
	c := newClient(conn, false, "")
	// The app comes over the socket, which no other app can open. The commands send another name.
	at, _ := r.Context().Value(http.LocalAddrContextKey).(net.Addr)
	c.isApp = at != nil && at.Network() == "unix" && strings.HasPrefix(r.UserAgent(), "okhttp/")
	h.registerClient(c)
	defer h.unregisterClient(c)
	h.replayAlerts(c)
	h.readLoop(c)
}

// registerClient adds a link. Its first message is the busy state: `wake` goes out only on a change.
func (h *Hub) registerClient(c *Client) {
	c.writeMu.Lock()
	c.resync = h.pty.Resync
	c.writeMu.Unlock()
	h.tellMu.Lock()
	defer h.tellMu.Unlock()
	_ = c.SendJSON(Msg{"t": "wake", "busy": h.lastBusy})
	h.mu.Lock()
	h.clients[c] = true
	h.mu.Unlock()
}

func (h *Hub) unregisterClient(c *Client) {
	h.mu.Lock()
	delete(h.clients, c)
	h.mu.Unlock()
	h.pty.Detach(c)
	h.chat.UnfollowAll(c)
	visibleMu.Lock()
	delete(visibleClients, c)
	visibleMu.Unlock()
	ssDropScans(c)
	dropAPIWaiters(c)
	dropKeyAsks(c)
	c.Close()
	h.dropScreen(c)
}

func (h *Hub) readLoop(c *Client) {
	alive := func() { _ = c.conn.SetReadDeadline(time.Now().Add(wsDeadAfter)) }
	c.conn.SetPongHandler(func(string) error { alive(); return nil })
	ping := c.conn.PingHandler()
	c.conn.SetPingHandler(func(s string) error { alive(); return ping(s) })
	for {
		alive()
		mt, data, err := c.conn.ReadMessage()
		if err != nil {
			return
		}
		if mt == websocket.BinaryMessage {
			h.pty.WriteInput(c, data)
			continue
		}
		var m Msg
		if err := json.Unmarshal(data, &m); err != nil {
			c.SendError("bad json")
			continue
		}
		if m == nil {
			c.SendError("bad message")
			continue
		}
		t := m.Str("t")
		if q := queueOf(t); q != "" {
			// The app shows only the search for the text that is in the field now.
			c.runModule(q, q == "search", func() { h.Dispatch(c, m) })
			continue
		}
		h.Dispatch(c, m)
		// `beside`: a terminal next to the chat that the link shows. The chat stays the session of the link.
		beside, _ := m.Bool("beside")
		if s := m.Str("session"); t == "follow" || t == "attach" && !beside {
			h.setSession(c, s)
			if s != "" {
				h.queue.tell(s, c)
			}
		}
	}
}

// routes serves the socket and the loopback port. The token is the gate: any app of the phone reaches the port.
func (h *Hub) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/upload", h.handleUploadHTTP)
	mux.HandleFunc("/mcp", h.handleMCPHTTP)
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if websocket.IsWebSocketUpgrade(r) {
			h.serveWS(w, r)
			return
		}
		http.NotFound(w, r)
	})
	return mux
}

func newHTTPServer(handler http.Handler) *http.Server {
	return &http.Server{Handler: handler, ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 2 * time.Minute, MaxHeaderBytes: 64 << 10}
}

// listenSocket listens on the socket of the app. nil: another mttyd answers there. The file of a killed one goes.
func listenSocket(path string) (net.Listener, error) {
	if c, err := net.DialTimeout("unix", path, time.Second); err == nil {
		_ = c.Close()
		return nil, nil
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return nil, err
	}
	_ = os.Remove(path)
	ln, err := net.Listen("unix", path)
	if err != nil {
		return nil, err
	}
	if err := os.Chmod(path, 0o600); err != nil {
		_ = ln.Close()
		return nil, err
	}
	return ln, nil
}

// serveTCP serves the loopback port (the MCP servers of the agents, tests). A taken port must not stop the app.
func (h *Hub) serveTCP(ctx context.Context, srv *http.Server) {
	told := false
	for ctx.Err() == nil {
		ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", h.port))
		if err == nil {
			fmt.Printf("mttyd on ws://127.0.0.1:%d\n", h.port)
			_ = srv.Serve(ln)
			return
		}
		if !told {
			told = true
			h.logError(fmt.Sprintf("port %d", h.port), err.Error())
		}
		select {
		case <-ctx.Done():
		case <-time.After(time.Second):
		}
	}
}

// start runs the background work of the daemon until ctx ends.
func (h *Hub) start(ctx context.Context) {
	h.setupSystem(ctx)
	h.web.Start(ctx)
	h.spawn("helper asks", func() { h.watchHelperAsks(ctx) })
	h.spawn("helpers", func() { h.watchDelegates(ctx) })
	h.spawn("old checkpoints", func() { h.sweepCheckpoints(ctx) })
	h.spawn("processes", func() { h.watchProcs(ctx) })
	h.spawn("projects", func() { h.watchProjects(ctx) })
	h.spawn("open sessions", func() { h.runOpen(ctx) })
	h.spawn("queue", func() { h.queue.loop(ctx) })
	h.spawn("plan limits", func() { h.pollPlans(ctx) })
	h.spawn("schedules", func() { h.ssRunTicker(ctx) })
	h.spawn("tmp clean", func() { h.runTmpCleaner(ctx) })
}

// Shutdown ends the links, the programs that are not in the PTY host, and PulseAudio. It returns in about 3 s at most.
func (h *Hub) Shutdown() {
	h.web.stopListener()
	h.stopSound()
	h.pty.Shutdown(2 * time.Second)
	h.ssFlushDU()
	gone := websocket.FormatCloseMessage(websocket.CloseGoingAway, "")
	for _, c := range h.clientList(func(*Client) bool { return true }) {
		if c.conn != nil {
			_ = c.conn.WriteControl(websocket.CloseMessage, gone, time.Now().Add(100*time.Millisecond))
		}
		c.Close()
	}
}

// tuneRuntime trades a little CPU for memory: Android ends the app with the largest memory use first. GOGC, GOMEMLIMIT
// and GOMAXPROCS of the user win.
func tuneRuntime() {
	if os.Getenv("GOGC") == "" {
		debug.SetGCPercent(50)
	}
	if os.Getenv("GOMEMLIMIT") == "" {
		debug.SetMemoryLimit(128 << 20)
	}
	if os.Getenv("GOMAXPROCS") == "" && runtime.NumCPU() > 4 {
		runtime.GOMAXPROCS(4)
	}
}

func main() {
	if handled, code := runCLI(os.Args); handled {
		os.Exit(code)
	}
	tuneRuntime()
	_, conf, err := hubDirs()
	if err != nil {
		log.Fatalf("mttyd: %v", err)
	}
	// Before anything starts: a second copy must not touch the state of the first.
	sock, err := listenSocket(filepath.Join(conf, "mttyd.sock"))
	if err != nil {
		log.Fatalf("mttyd: socket: %v", err)
	}
	if sock == nil {
		log.Fatal("mttyd: another mttyd runs: this copy stops.")
	}
	h, err := NewHub()
	if err != nil {
		_ = sock.Close()
		log.Fatalf("mttyd init: %v", err)
	}
	if err := writeAtomicFile(filepath.Join(conf, "mttyd.port"), []byte(strconv.Itoa(h.port)), 0o600); err != nil {
		h.logError("mttyd.port", err.Error())
	}

	sig := make(chan os.Signal, 2)
	signal.Notify(sig, syscall.SIGTERM, syscall.SIGINT, syscall.SIGHUP)
	ctx, cancel := context.WithCancel(context.Background())
	srv := newHTTPServer(h.routes())
	h.start(ctx)
	go h.serveTCP(ctx, srv)
	failed := make(chan error, 1)
	go func() { failed <- srv.Serve(sock) }()

	code := 0
	select {
	case <-sig:
	case err := <-failed:
		h.logError("socket", err.Error())
		code = 1
	}
	// A second signal, or a step that hangs, ends the process at once.
	go func() {
		select {
		case <-sig:
		case <-time.After(5 * time.Second):
		}
		os.Exit(1)
	}()
	cancel()
	_ = srv.Close()
	h.Shutdown()
	os.Exit(code)
}
