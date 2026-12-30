package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log"
	"maps"
	"math/big"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/gorilla/websocket"
)

const (
	webCodeLife  = 180 * time.Second
	webCodeTries = 5
	webAsksMax   = 20
	webAsksEach  = 5 // of one address
	webCookieAge = 400 * 86400
)

// pcMay is what a paired PC may ask for. All else (accounts, installs, files, pairing) stays on the phone. A PC has the
// terminal, where mtty-svc runs, so the services are no new right. `key` of a PC goes only to pcKey (keyspc.go).
var pcMay = func() map[string]bool {
	m := make(map[string]bool)
	for _, t := range []string{
		"list", "visible", "new", "follow", "kill", "send", "unqueue", "stop", "answer", "mode", "model", "effort", "commands", "image", "upload", "history",
		"history-search", "history-peek", "history-delete", "chat-size", "projects", "project-files", "models", "agents", "subagent", "subagent-stop", "subagent-say", "skip-step", "rewind-look", "rewind", "rewind-chat", "turn-diff", "turn-hunks", "turn-hunk", "usage-refresh",
		"usage-all", "usage-history", "svc", "key",
		"chat-pins",                // the pinned chats of the list: names only
		"chat-names",               // the names that the user gave to chats
		"look",                     // how the app looks: a PC follows it and may pick too, only what the app has
		"settings", "settings-set", // only the keys of pcsettings.go
		"attach", "resize", "scroll-end",
	} {
		m[t] = true
	}
	return m
}()

type webPC struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Hash    string `json:"hash"`
	Added   int64  `json:"added"`
	Seen    int64  `json:"seen"`
	TLSHash string `json:"tlsHash,omitempty"` // of the key for https. Hash is the one for http, which only `tailscale serve` takes
	TLS     bool   `json:"tls,omitempty"`     // the PC has that key
}

type webConf struct {
	On  bool    `json:"on"`
	PCs []webPC `json:"pcs"`
	// Tail is the port that mtty gave to `tailscale serve`, 0: none. Only that config is ours.
	Tail int `json:"tail,omitempty"`
}

type webCode struct {
	text  string
	until time.Time
	tries int
}

// webAsk is a PC that shows a QR code and waits for the phone. The code holds only the id: the secret never leaves the page, so who
// sees the code cannot take the pairing.
type webAsk struct {
	secret, name, from string // secret: its hash. from: the address of the PC
	until              time.Time
	ok                 bool // the user said yes on the phone
}

type WebServer struct {
	h *Hub

	mu       sync.Mutex
	conf     webConf
	code     *webCode
	asks     map[string]*webAsk
	lastErr  string
	bound    int               // the port that ln has
	print    string            // of the certificate
	fresh    map[string]string // id -> a key for https that the PC did not show yet
	srv      *http.Server
	ln       net.Listener
	tailURL  string        // the address through Tailscale, "": none
	tailSafe string        // the same with https, for the microphone of the PC. "": none
	tailAsk  chan struct{} // look at Tailscale now
	saveMu   sync.Mutex
	upgrader websocket.Upgrader
}

func NewWebServer(h *Hub) *WebServer {
	w := &WebServer{
		h:       h,
		asks:    map[string]*webAsk{},
		tailAsk: make(chan struct{}, 1),
		upgrader: websocket.Upgrader{
			ReadBufferSize:  4096,
			WriteBufferSize: 4096,
			CheckOrigin:     webOwnOrigin,
		},
	}
	if b, err := os.ReadFile(w.confPath()); err == nil {
		var c webConf
		if err := json.Unmarshal(b, &c); err != nil {
			h.logError("web.json", err.Error())
		} else {
			w.conf = c
		}
	} else if !errors.Is(err, fs.ErrNotExist) {
		h.logError("web.json", err.Error())
	}
	return w
}

// Start opens the listener when the switch is on. It tries a taken port again every 5 s.
func (w *WebServer) Start(ctx context.Context) {
	w.h.spawn("web", func() {
		tick := time.NewTicker(5 * time.Second)
		defer tick.Stop()
		for ctx.Err() == nil {
			if w.startListener() {
				w.tellPhone()
				w.askTail()
			}
			select {
			case <-ctx.Done():
			case <-tick.C:
			}
		}
	})
	w.h.spawn("web tailscale", func() { w.watchTail(ctx) })
}

func (w *WebServer) confPath() string {
	return filepath.Join(w.h.configDir, "web.json")
}

// webPorts: a port that is easy to type, for the release app and the Dev app.
var webPorts = map[int]int{8767: 7777, 18767: 17777}

// ports are the ports to try, the wanted one first.
func (w *WebServer) ports() []int {
	next := (w.h.port + 1) & 0xffff
	if p := webPorts[w.h.port]; p != 0 {
		return []int{p, next}
	}
	return []int{next}
}

// cookieName keeps the number of the port after h.port, whatever port the page has: a paired PC stays paired.
func (w *WebServer) cookieName() string {
	return fmt.Sprintf("mtty_pc_%d", (w.h.port+1)&0xffff)
}

// tlsCookieName is the one over https. With this start a browser takes it only from https and for no other host.
func (w *WebServer) tlsCookieName() string { return "__Host-" + w.cookieName() }

func (w *WebServer) setCookie(rw http.ResponseWriter, r *http.Request, id, key string) {
	name, more := w.cookieName(), ""
	if r.TLS != nil {
		name, more = w.tlsCookieName(), "; Secure"
	}
	rw.Header().Set("Set-Cookie", fmt.Sprintf("%s=%s.%s; Path=/; HttpOnly; SameSite=Strict; Max-Age=%d%s", name, id, key, webCookieAge, more))
}

// freshKey gives a PC that paired over plain http a key for https: the other one was on the air. The answer can get lost, so the same
// key goes out again until the PC shows it (pcOf).
func (w *WebServer) freshKey(rw http.ResponseWriter, r *http.Request, id string) {
	if r.TLS == nil {
		return
	}
	w.mu.Lock()
	need := slices.ContainsFunc(w.conf.PCs, func(p webPC) bool { return p.ID == id && !p.TLS })
	key := w.fresh[id]
	if need && key == "" {
		if w.fresh == nil {
			w.fresh = map[string]string{}
		}
		key = webRandHex(32)
		w.fresh[id] = key
	}
	w.mu.Unlock()
	if !need {
		return
	}
	err := w.save(func(cfg *webConf) {
		for i := range cfg.PCs {
			if pc := &cfg.PCs[i]; pc.ID == id && !pc.TLS {
				pc.TLSHash = webHash(key)
			}
		}
	})
	if err != nil {
		w.h.logError("web.json", err.Error())
		return
	}
	w.setCookie(rw, r, id, key)
}

func webHash(key string) string {
	sum := sha256.Sum256([]byte(key))
	return hex.EncodeToString(sum[:])
}

func webSame(a, b string) bool {
	return len(a) == len(b) && subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1
}

func webRandHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func webNear(addrStr string) bool {
	ap, err := netip.ParseAddrPort(addrStr)
	if err != nil {
		ip := net.ParseIP(addrStr)
		if ip == nil {
			return false
		}
		addr, ok := netip.AddrFromSlice(ip)
		if !ok {
			return false
		}
		ap = netip.AddrPortFrom(addr, 0)
	}
	addr := ap.Addr().Unmap()
	if addr.Is4() {
		a := addr.As4()
		return addr.IsLoopback() || addr.IsPrivate() || addr.IsLinkLocalUnicast() || (a[0] == 100 && a[1] >= 64 && a[1] < 128)
	}
	return addr.IsLoopback() || addr.IsPrivate() || addr.IsLinkLocalUnicast()
}

// webProxyNear looks behind a proxy on this phone: `tailscale serve` and a tunnel come from the loopback address and name the
// real peer in a header. Nothing from the internet gets in, also not when the user opens a tunnel or a Funnel to this port.
func webProxyNear(r *http.Request) bool {
	if len(r.Header.Values("Tailscale-Funnel-Request")) > 0 {
		return false
	}
	for _, v := range r.Header.Values("X-Forwarded-For") {
		for ip := range strings.SplitSeq(v, ",") {
			if !webNear(strings.TrimSpace(ip)) {
				return false
			}
		}
	}
	return true
}

func webOwnOrigin(r *http.Request) bool {
	origin := r.Header.Get("Origin")
	host := r.Host
	if origin == "" || host == "" {
		return false
	}
	_, rest, ok := strings.Cut(origin, "://")
	return ok && rest == host
}

func (w *WebServer) save(fn func(c *webConf)) error {
	w.saveMu.Lock()
	defer w.saveMu.Unlock()

	w.mu.Lock()
	fn(&w.conf)
	data, err := json.MarshalIndent(w.conf, "", "  ")
	w.mu.Unlock()
	if err != nil {
		return err
	}
	return writeAtomicFile(w.confPath(), data, 0o600)
}

func (w *WebServer) newCode() string {
	n, err := rand.Int(rand.Reader, big.NewInt(1_000_000))
	if err != nil {
		w.h.logError("web code", err.Error())
		return ""
	}
	text := fmt.Sprintf("%06d", n)
	w.mu.Lock()
	w.code = &webCode{text: text, until: time.Now().Add(webCodeLife), tries: 0}
	w.mu.Unlock()
	return text
}

func (w *WebServer) takeCode(given string) string {
	const msgNone = "Get a new code on your phone."
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.code == nil || !time.Now().Before(w.code.until) {
		w.code = nil
		return msgNone
	}
	if webSame(w.code.text, given) {
		w.code = nil
		return ""
	}
	w.code.tries++
	if w.code.tries >= webCodeTries {
		w.code = nil
		return msgNone
	}
	return "Wrong code."
}

func (w *WebServer) pcOf(r *http.Request) string {
	w.mu.Lock()
	defer w.mu.Unlock()
	if !w.conf.On {
		return ""
	}
	find := func(name string, ok func(pc *webPC, hash string) bool) string {
		for _, ck := range r.CookiesNamed(name) {
			id, key, _ := strings.Cut(ck.Value, ".")
			for i := range w.conf.PCs {
				if pc := &w.conf.PCs[i]; pc.ID == id && ok(pc, webHash(key)) {
					return id
				}
			}
		}
		return ""
	}
	if r.TLS == nil {
		return find(w.cookieName(), func(pc *webPC, hash string) bool { return webSame(pc.Hash, hash) })
	}
	id := find(w.tlsCookieName(), func(pc *webPC, hash string) bool {
		if !webSame(pc.TLSHash, hash) {
			return false
		}
		if !pc.TLS { // on disk with the next link
			pc.TLS = true
			delete(w.fresh, pc.ID)
		}
		return true
	})
	if id == "" { // its first visits over https
		id = find(w.cookieName(), func(pc *webPC, hash string) bool { return !pc.TLS && webSame(pc.Hash, hash) })
	}
	return id
}

func (w *WebServer) stillPaired(id string) bool {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.conf.On && slices.ContainsFunc(w.conf.PCs, func(p webPC) bool { return p.ID == id })
}

func (w *WebServer) openPCIDs() map[string]bool {
	open := make(map[string]bool)
	if w == nil || w.h == nil {
		return open
	}
	w.h.mu.RLock()
	for c := range w.h.clients {
		if c.isPC && c.pcID != "" {
			open[c.pcID] = true
		}
	}
	w.h.mu.RUnlock()
	return open
}

func (w *WebServer) view() Msg {
	open := w.openPCIDs()
	w.mu.Lock()
	defer w.mu.Unlock()

	pcs := make([]Msg, 0, len(w.conf.PCs))
	for _, p := range w.conf.PCs {
		pcs = append(pcs, Msg{
			"id":    p.ID,
			"name":  p.Name,
			"added": p.Added,
			"seen":  p.Seen,
			"open":  open[p.ID],
		})
	}
	var errVal any
	if w.lastErr != "" {
		errVal = w.lastErr
	}
	var tail any
	if w.tailURL != "" && w.conf.On {
		tail = w.tailURL
	}
	port := w.ports()[0]
	if w.ln != nil {
		port = w.bound
	}
	out := Msg{
		"t":       "web",
		"on":      w.conf.On,
		"port":    port,
		"error":   errVal,
		"pcs":     pcs,
		"tailUrl": tail,
		"print":   w.print,

		"code": nil, "seconds": nil,
	}
	if w.code != nil {
		if left := time.Until(w.code.until); left > 0 {
			out["code"] = w.code.text
			out["seconds"] = int64(left / time.Second)
		}
	}
	return out
}

func (w *WebServer) tellPhone() {
	msg := w.view()
	for _, c := range w.h.phoneClients(nil) {
		_ = c.SendJSON(msg)
	}
}

// closePCClients ends the links of a PC, or of every PC with "".
func (w *WebServer) closePCClients(pcID string) {
	for _, c := range w.h.clientList(func(c *Client) bool { return c.isPC && (pcID == "" || c.pcID == pcID) }) {
		c.Close()
	}
}

// startListener listens when the switch is on and nothing listens yet. True: the state that the phone shows changed.
func (w *WebServer) startListener() bool {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.ln != nil || !w.conf.On {
		return false
	}
	old := w.lastErr
	var ln net.Listener
	var err error
	for _, p := range w.ports() {
		if ln, err = net.Listen("tcp4", fmt.Sprintf("0.0.0.0:%d", p)); err == nil {
			w.bound = p
			break
		}
	}
	if err != nil {
		w.lastErr = err.Error()
		return w.lastErr != old
	}
	cert, err := webCert(w.certPath())
	if err != nil {
		_ = ln.Close()
		w.lastErr = err.Error()
		return w.lastErr != old
	}
	w.print = webPrint(cert)
	ln = newWebSplit(ln, cert)
	srv := newHTTPServer(http.HandlerFunc(w.serve))
	srv.ErrorLog = log.New(io.Discard, "", 0) // a browser that does not know the certificate yet ends its first link
	w.ln, w.srv, w.lastErr = ln, srv, ""
	go func() { _ = srv.Serve(ln) }()
	return old != "" || w.bound != w.ports()[0]
}

func (w *WebServer) stopListener() {
	w.mu.Lock()
	srv := w.srv
	ln := w.ln
	w.srv = nil
	w.ln = nil
	w.mu.Unlock()
	if srv != nil {
		_ = srv.Close()
	} else if ln != nil {
		_ = ln.Close()
	}
}

// ---- the address with no port, through `tailscale serve`

const (
	tailEvery = 5 * time.Minute // each look starts a program; a dial of its socket is free
	tailTime  = 15 * time.Second
)

func (w *WebServer) askTail() {
	select {
	case w.tailAsk <- struct{}{}:
	default:
	}
}

// watchTail keeps `tailscale serve` as the switch says. It runs also while the switch is off: a config of ours can wait for
// Tailscale to come back.
func (w *WebServer) watchTail(ctx context.Context) {
	tick := time.NewTicker(5 * time.Second)
	defer tick.Stop()
	var last time.Time
	was := false
	for {
		asked := false
		select {
		case <-ctx.Done():
			return
		case <-w.tailAsk:
			asked = true
		case <-tick.C:
		}
		w.mu.Lock()
		need := w.conf.On || w.conf.Tail != 0
		w.mu.Unlock()
		up := need && w.tailUp()
		if asked || up != was || up && time.Since(last) > tailEvery {
			w.syncTail(ctx, up)
			last = time.Now()
		}
		was = up
	}
}

func (w *WebServer) tailSocket() string {
	return filepath.Join(w.h.home, ".local/share/tailscale/tailscaled.sock")
}

func (w *WebServer) tailUp() bool {
	c, err := net.DialTimeout("unix", w.tailSocket(), time.Second)
	if err != nil {
		return false
	}
	_ = c.Close()
	return true
}

func (w *WebServer) syncTail(ctx context.Context, up bool) {
	url := ""
	if up {
		url = w.serveTail(ctx)
	}
	w.mu.Lock()
	news := w.tailURL != url
	w.tailURL = url
	w.mu.Unlock()
	if news {
		w.tellPhone()
	}
}

func (w *WebServer) tailscale(ctx context.Context, args ...string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, tailTime)
	defer cancel()
	cmd := exec.CommandContext(ctx, "tailscale", append([]string{"--socket=" + w.tailSocket()}, args...)...)
	cmd.WaitDelay = time.Second
	return cmd.Output()
}

// serveConfig is what `tailscale serve status --json` says. Known: it answered.
func (w *WebServer) serveConfig(ctx context.Context) (conf map[string]any, known bool) {
	out, err := w.tailscale(ctx, "serve", "status", "--json")
	return conf, err == nil && json.Unmarshal(out, &conf) == nil
}

func emptyServe(conf map[string]any) bool {
	for _, v := range conf {
		if m, ok := v.(map[string]any); v != nil && (!ok || len(m) > 0) {
			return false
		}
	}
	return true
}

// ownServe gives the host of the config that mtty made for port. "": there is none, or someone changed it.
func ownServe(conf map[string]any, port int) string {
	if !reflect.DeepEqual(mapOf(conf["TCP"])["80"], map[string]any{"HTTP": true}) {
		return ""
	}
	host := ""
	for at, v := range mapOf(conf["Web"]) {
		name, ok := strings.CutSuffix(at, ":80")
		if !ok {
			continue
		}
		page := mapOf(mapOf(mapOf(v)["Handlers"])["/"])
		if host != "" || len(mapOf(mapOf(v)["Handlers"])) != 1 || len(page) != 1 || isTruthy(mapOf(conf["AllowFunnel"])[at]) ||
			page["Proxy"] != fmt.Sprintf("http://127.0.0.1:%d", port) {
			return ""
		}
		host = name
	}
	return host
}

// ownForward: port 443 goes to the TLS of mtty Remote on port, as mtty set it up.
func ownForward(conf map[string]any, port int) bool {
	return reflect.DeepEqual(mapOf(conf["TCP"])["443"], map[string]any{"TCPForward": fmt.Sprintf("127.0.0.1:%d", port)})
}

// serveSafe gives port 443 of the tailnet to the https of mtty Remote, when nothing has that port: a browser gives the microphone only
// to https. The bytes go on as they are, so a peer has no name here: never with a Funnel.
func (w *WebServer) serveSafe(ctx context.Context, conf map[string]any, name string, port int) {
	safe := ""
	if mapOf(conf["TCP"])["443"] == nil {
		if _, err := w.tailscale(ctx, "serve", "--bg", "--tcp=443", fmt.Sprintf("tcp://127.0.0.1:%d", port)); err != nil {
			w.h.logError("tailscale serve https", err.Error())
		}
		conf, _ = w.serveConfig(ctx)
	}
	if ownForward(conf, port) {
		safe = "https://" + name
	}
	w.mu.Lock()
	w.tailSafe = safe
	w.mu.Unlock()
}

// serveTail brings `tailscale serve` to the state of the switch and gives the address, or "". It adds its port 80 only to an
// empty config, and removes only what ownServe knows. The port is on disk before the change: a crash leaves nothing unknown.
func (w *WebServer) serveTail(ctx context.Context) string {
	w.mu.Lock()
	w.tailSafe = ""
	on, port, ours := w.conf.On, 0, w.conf.Tail
	if w.ln != nil {
		port = w.bound
	}
	w.mu.Unlock()
	keep := func(port int) bool {
		err := w.save(func(c *webConf) { c.Tail = port })
		if err != nil {
			w.h.logError("web.json", err.Error())
		}
		return err == nil
	}
	out, err := w.tailscale(ctx, "status", "--json", "--peers=false")
	var st struct {
		BackendState   string
		Self           struct{ DNSName string }
		CurrentTailnet struct{ MagicDNSEnabled *bool }
	}
	if err != nil || json.Unmarshal(out, &st) != nil || st.BackendState != "Running" {
		return ""
	}
	name := strings.TrimSuffix(st.Self.DNSName, ".")
	conf, known := w.serveConfig(ctx)
	if !known || name == "" {
		return ""
	}
	if ours != 0 {
		host := ownServe(conf, ours)
		if ownForward(conf, ours) && (!on || port != 0 && port != ours || host != name || isTruthy(mapOf(conf["AllowFunnel"])[name+":443"])) {
			if _, err := w.tailscale(ctx, "serve", "--tcp=443", "off"); err != nil {
				w.h.logError("tailscale serve https", err.Error())
				return ""
			}
			if conf, known = w.serveConfig(ctx); !known {
				return ""
			}
		}
		if host != "" && (!on || port != 0 && port != ours || host != name) {
			off := []string{"serve", "--http=80", "off"}
			rest := maps.Clone(conf)
			delete(rest, "TCP")
			delete(rest, "Web")
			if host != name && len(mapOf(conf["TCP"])) == 1 && len(mapOf(conf["Web"])) == 1 && emptyServe(rest) { // the phone has a new name: `off` looks for that one
				off = []string{"serve", "reset"}
			}
			if _, err := w.tailscale(ctx, off...); err != nil {
				w.h.logError("tailscale serve", err.Error())
				return ""
			}
			if conf, known = w.serveConfig(ctx); !known {
				return ""
			}
			host = ownServe(conf, ours)
			if host != "" {
				return "" // still there: the next look tries again
			}
		}
		if host == "" { // it is off, or the user has a config of their own now
			if !keep(0) {
				return ""
			}
			ours = 0
		}
	}
	if !on || port == 0 {
		return ""
	}
	if ours == 0 {
		if !emptyServe(conf) || !keep(port) {
			return ""
		}
		_, err := w.tailscale(ctx, "serve", "--bg", "--http=80", fmt.Sprintf("http://127.0.0.1:%d", port))
		if err != nil {
			w.h.logError("tailscale serve", err.Error())
		}
		if conf, known = w.serveConfig(ctx); !known {
			return ""
		}
		if ownServe(conf, port) == "" {
			keep(0)
			return ""
		}
	}
	if !isTruthy(mapOf(conf["AllowFunnel"])[name+":443"]) {
		w.serveSafe(ctx, conf, name, port)
	}
	if dns := st.CurrentTailnet.MagicDNSEnabled; dns != nil && !*dns {
		return "" // the tailnet has no names
	}
	// The whole name: a browser searches the web for a word without a dot.
	return "http://" + name
}

func (h *Hub) handleWebMsg(c *Client, t string, m Msg) bool {
	switch t {
	case "web", "web-code", "web-remove", "web-scan":
		if h.web == nil {
			c.SendError("web server unavailable")
			return true
		}
	default:
		return false
	}
	w := h.web
	switch t {
	case "web":
		if on, ok := m.Bool("on"); ok {
			if err := w.save(func(cfg *webConf) { cfg.On = on }); err != nil {
				h.sendErrorID(c, m["id"], err.Error())
			}
			w.mu.Lock()
			w.code = nil
			w.lastErr = ""
			w.mu.Unlock()
			if on {
				w.startListener()
			} else {
				w.stopListener()
				w.closePCClients("")
			}
		}
		w.askTail() // the page opened, or the switch changed
	case "web-code":
		w.newCode()
	case "web-scan": // what the camera read: first who asks, then with yes the answer of the user
		ask := w.scanned(m.Str("ask"), isTruthy(m["yes"]))
		if ask == nil {
			h.sendErrorID(c, m["id"], "This code is over, or it is not from this phone. Scan the one on the page now.")
			return true
		}
		_ = c.SendJSON(Msg{"t": "web-scan", "ask": m.Str("ask"), "name": ask.name, "from": ask.from, "yes": ask.ok})
		return true
	case "web-remove":
		id := m.Str("id")
		err := w.save(func(cfg *webConf) {
			cfg.PCs = slices.DeleteFunc(cfg.PCs, func(p webPC) bool { return p.ID == id })
		})
		if err != nil { // gone now, but back after a restart: the user must know
			h.sendErrorID(c, m["id"], err.Error())
		}
		w.closePCClients(id)
	default:
		return false
	}
	w.tellPhone()
	return true
}

func (w *WebServer) serve(rw http.ResponseWriter, r *http.Request) {
	w.mu.Lock()
	on, tail, safe := w.conf.On, w.tailURL, w.tailSafe
	w.mu.Unlock()
	if !on || !webNear(r.RemoteAddr) || !webProxyNear(r) || !webHostOK(r.Host) {
		rw.WriteHeader(http.StatusForbidden)
		return
	}
	// Plain http stays on this phone: `tailscale serve` hands on what came through its own encryption.
	if r.TLS == nil && !webLoopback(r.RemoteAddr) {
		rw.Header().Set("Cache-Control", "no-store")
		http.Redirect(rw, r, "https://"+r.Host+r.URL.RequestURI(), http.StatusPermanentRedirect)
		return
	}
	// The pairing is a cookie of one address: the short name of Tailscale goes on to the whole one.
	if whole, ok := strings.CutPrefix(tail, "http://"); ok && r.Method == http.MethodGet && r.URL.Path == "/" {
		if short, _, _ := strings.Cut(whole, "."); strings.EqualFold(r.Host, short) && short != whole {
			rw.Header().Set("Cache-Control", "no-store")
			http.Redirect(rw, r, tail+"/", http.StatusTemporaryRedirect)
			return
		}
	}
	hdr := rw.Header()
	hdr.Set("Content-Security-Policy", "default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; connect-src 'self' blob: https://huggingface.co https://*.hf.co; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
	hdr.Set("X-Content-Type-Options", "nosniff")
	hdr.Set("Referrer-Policy", "no-referrer")

	path := r.URL.Path
	isRead := r.Method == http.MethodGet || r.Method == http.MethodHead

	switch {
	case path == "/ws":
		pcID := w.pcOf(r)
		if pcID == "" || !webOwnOrigin(r) {
			rw.WriteHeader(http.StatusUnauthorized)
			return
		}
		conn, err := w.upgrader.Upgrade(rw, r, nil)
		if err != nil {
			return
		}
		conn.SetReadLimit(16 << 20)
		c := newClient(conn, true, pcID)
		c.mayRun = func() bool { return w.stillPaired(pcID) }
		w.h.registerClient(c)
		// A removal between the look at the cookie and now did not see this link.
		if !w.stillPaired(pcID) {
			w.h.unregisterClient(c)
			return
		}
		now := time.Now().UnixMilli()
		_ = w.save(func(cfg *webConf) {
			for i := range cfg.PCs {
				if cfg.PCs[i].ID == pcID {
					cfg.PCs[i].Seen = now
					break
				}
			}
		})
		w.tellPhone()
		defer func() {
			w.h.unregisterClient(c)
			w.tellPhone()
		}()
		w.h.readLoop(c)

	case path == "/me" && isRead:
		id := w.pcOf(r)
		if id == "" {
			rw.WriteHeader(http.StatusUnauthorized)
			return
		}
		w.freshKey(rw, r, id)
		if r.TLS == nil && safe != "" && strings.EqualFold("https://"+r.Host, safe) {
			hdr.Set("Mtty-Https", safe)
		}
		rw.WriteHeader(http.StatusNoContent)

	case (path == "/pair" || path == "/pair-ask" || path == "/pair-wait") && r.Method == http.MethodPost:
		if !webOwnOrigin(r) {
			rw.WriteHeader(http.StatusForbidden)
			return
		}
		_ = http.NewResponseController(rw).SetReadDeadline(time.Now().Add(10 * time.Second))
		body, err := io.ReadAll(io.LimitReader(r.Body, 4097))
		if err != nil || len(body) > 4096 {
			rw.WriteHeader(http.StatusRequestEntityTooLarge)
			return
		}
		var m Msg
		_ = json.Unmarshal(body, &m)
		switch path {
		case "/pair-ask":
			w.handleAsk(rw, r, m)
		case "/pair-wait":
			w.handleWait(rw, r, m)
		default:
			w.handlePair(rw, r, m)
		}

	case path == "/upload" && r.Method == http.MethodPost:
		if !webOwnOrigin(r) || w.pcOf(r) == "" {
			rw.WriteHeader(http.StatusUnauthorized)
			return
		}
		w.h.receiveUpload(rw, r)

	case isRead:
		w.servePage(rw, r)

	default:
		rw.WriteHeader(http.StatusMethodNotAllowed)
	}
}

func (w *WebServer) handlePair(rw http.ResponseWriter, r *http.Request, m Msg) {
	if msg := w.takeCode(strings.TrimSpace(m.Str("code"))); msg != "" {
		w.tellPhone()
		rw.WriteHeader(http.StatusForbidden)
		_, _ = io.WriteString(rw, msg)
		return
	}
	w.addPC(rw, r, webSanitizeName(m.Str("name")))
}

// addPC pairs the browser of r: 204 with its cookie.
func (w *WebServer) addPC(rw http.ResponseWriter, r *http.Request, name string) {
	id := webRandHex(8)
	key := webRandHex(32)
	now := time.Now().UnixMilli()
	pc := webPC{ID: id, Name: name, Hash: webHash(key), Added: now, Seen: now}
	if r.TLS != nil {
		pc.Hash, pc.TLSHash, pc.TLS = "", pc.Hash, true
	}
	if err := w.save(func(cfg *webConf) {
		cfg.PCs = append(cfg.PCs, pc)
	}); err != nil {
		rw.WriteHeader(http.StatusInternalServerError)
		_, _ = fmt.Fprintf(rw, "The phone could not save this PC: %v", err)
		return
	}
	w.tellPhone()
	w.setCookie(rw, r, id, key)
	rw.WriteHeader(http.StatusNoContent)
}

func (w *WebServer) handleAsk(rw http.ResponseWriter, r *http.Request, m Msg) {
	from, _, _ := net.SplitHostPort(r.RemoteAddr)
	if f := r.Header.Get("X-Forwarded-For"); f != "" && webLoopback(r.RemoteAddr) { // through Tailscale
		first, _, _ := strings.Cut(f, ",")
		from = webSanitizeName(first)
	}
	id, secret := webRandHex(8), webRandHex(32)
	w.mu.Lock()
	maps.DeleteFunc(w.asks, func(_ string, a *webAsk) bool { return !time.Now().Before(a.until) })
	// A page that opens again asks again: the oldest question of its address goes, so one device never takes all places.
	mine := slices.SortedFunc(maps.Keys(w.asks), func(a, b string) int { return w.asks[a].until.Compare(w.asks[b].until) })
	mine = slices.DeleteFunc(mine, func(id string) bool { return w.asks[id].from != from })
	if len(mine) >= webAsksEach {
		delete(w.asks, mine[0])
	}
	full := len(w.asks) >= webAsksMax
	if !full {
		w.asks[id] = &webAsk{secret: webHash(secret), name: webSanitizeName(m.Str("name")), from: from, until: time.Now().Add(webCodeLife)}
	}
	w.mu.Unlock()
	if full {
		rw.WriteHeader(http.StatusTooManyRequests)
		return
	}
	rw.Header().Set("Content-Type", "application/json")
	rw.Header().Set("Cache-Control", "no-store")
	_ = json.NewEncoder(rw).Encode(Msg{"id": id, "secret": secret})
}

// handleWait: 202 while the phone has not answered, 204 with the cookie after a yes, 403 when the question is over.
func (w *WebServer) handleWait(rw http.ResponseWriter, r *http.Request, m Msg) {
	id := m.Str("id")
	w.mu.Lock()
	a := w.asks[id]
	if a != nil && (!time.Now().Before(a.until) || !webSame(a.secret, webHash(m.Str("secret")))) {
		a = nil
	}
	yes := a != nil && a.ok
	if yes {
		delete(w.asks, id)
	}
	w.mu.Unlock()
	switch {
	case a == nil:
		rw.WriteHeader(http.StatusForbidden)
	case yes:
		w.addPC(rw, r, a.name)
	default:
		rw.WriteHeader(http.StatusAccepted)
	}
}

// scanned gives the PC whose code the phone read, or nil. yes: the user lets it in.
func (w *WebServer) scanned(id string, yes bool) *webAsk {
	w.mu.Lock()
	defer w.mu.Unlock()
	a := w.asks[id]
	if a == nil || !time.Now().Before(a.until) {
		return nil
	}
	a.ok = a.ok || yes
	out := *a
	return &out
}

func webSanitizeName(s string) string {
	var b strings.Builder
	count := 0
	for _, r := range s {
		if unicode.IsControl(r) {
			continue
		}
		if count >= 40 {
			break
		}
		b.WriteRune(r)
		count++
	}
	out := strings.TrimSpace(b.String())
	if out == "" {
		return "PC"
	}
	if !utf8.ValidString(out) {
		return "PC"
	}
	return out
}

func webMime(name string) string {
	i := strings.LastIndexByte(name, '.')
	if i < 0 {
		return "application/octet-stream"
	}
	switch name[i+1:] {
	case "html":
		return "text/html; charset=utf-8"
	case "js":
		return "text/javascript"
	case "css":
		return "text/css"
	case "svg":
		return "image/svg+xml"
	case "png":
		return "image/png"
	case "woff2":
		return "font/woff2"
	case "wasm":
		return "application/wasm"
	case "json", "webmanifest":
		return "application/json"
	default:
		return "application/octet-stream"
	}
}

func (w *WebServer) servePage(rw http.ResponseWriter, r *http.Request) {
	path := r.URL.Path
	rawPath := r.URL.EscapedPath()
	var name, cache string
	switch {
	case path == "/":
		name = "index.html"
		cache = "no-store"
	case strings.HasPrefix(rawPath, "/assets/"):
		asset := strings.TrimPrefix(rawPath, "/assets/")
		if !webValidAsset(asset) {
			rw.WriteHeader(http.StatusNotFound)
			return
		}
		name = filepath.Join("assets", asset)
		cache = "public, max-age=31536000, immutable"
	default:
		rw.WriteHeader(http.StatusNotFound)
		return
	}
	data, err := os.ReadFile(filepath.Join(w.h.mttydDir, "web", name))
	if err != nil {
		rw.WriteHeader(http.StatusNotFound)
		return
	}
	rw.Header().Set("Content-Type", webMime(name))
	rw.Header().Set("Cache-Control", cache)
	rw.Header().Set("Vary", "Accept-Encoding")
	if ext := filepath.Ext(name); ext != ".png" && ext != ".woff2" && strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		var b bytes.Buffer
		z := gzip.NewWriter(&b)
		_, _ = z.Write(data)
		_ = z.Close()
		data = b.Bytes()
		rw.Header().Set("Content-Encoding", "gzip")
	}
	rw.WriteHeader(http.StatusOK)
	if r.Method == http.MethodGet {
		_, _ = rw.Write(data)
	}
}

func webValidAsset(n string) bool {
	if n == "" || strings.HasPrefix(n, ".") || strings.Contains(n, "..") {
		return false
	}
	for i := 0; i < len(n); i++ {
		c := n[i]
		if (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' {
			continue
		}
		return false
	}
	return true
}

func (h *Hub) anyBusy() bool {
	h.mu.RLock()
	defer h.mu.RUnlock()
	for _, s := range h.sessions {
		if s.Busy {
			return true
		}
	}
	return false
}
