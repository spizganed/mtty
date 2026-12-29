package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestWebPairCodeLifecycle(t *testing.T) {
	w := NewWebServer(chatHub(t))
	w.conf.On = true

	postPair := func(code string) (int, string, string) {
		r := httptest.NewRequest(http.MethodPost, "http://mtty/pair", strings.NewReader(`{"code":"`+code+`","name":"Browser"}`))
		r.RemoteAddr = "127.0.0.1:5000"
		r.Header.Set("Origin", "http://mtty")
		rec := httptest.NewRecorder()
		w.serve(rec, r)
		return rec.Code, strings.TrimSpace(rec.Body.String()), rec.Header().Get("Set-Cookie")
	}

	// Code works once: second use with the same code is rejected.
	code := w.newCode()
	c1, _, ck := postPair(code)
	same(t, "first use", []any{c1, strings.Contains(ck, "mtty_pc_")}, []any{http.StatusNoContent, true})
	c2, body2, _ := postPair(code)
	same(t, "second use", []any{c2, body2}, []any{http.StatusForbidden, "Get a new code on your phone."})

	// New code replaces the old code.
	oldCode := w.newCode()
	freshCode := w.newCode()
	if oldCode != freshCode {
		cOld, _, _ := postPair(oldCode)
		same(t, "replaced code", cOld, http.StatusForbidden)
	}
	cFresh, _, _ := postPair(freshCode)
	same(t, "fresh code", cFresh, http.StatusNoContent)

	// Expired code is rejected.
	expired := w.newCode()
	w.mu.Lock()
	w.code.until = time.Now().Add(-time.Second)
	w.mu.Unlock()
	cExp, bodyExp, _ := postPair(expired)
	same(t, "expired code", []any{cExp, bodyExp}, []any{http.StatusForbidden, "Get a new code on your phone."})

	// Same limit of wrong tries invalidates the code.
	limited := w.newCode()
	wrong := "000000"
	if limited == wrong {
		wrong = "111111"
	}
	for range webCodeTries - 1 {
		c, b, _ := postPair(wrong)
		same(t, "wrong try", []any{c, b}, []any{http.StatusForbidden, "Wrong code."})
	}
	cLast, bLast, _ := postPair(wrong)
	same(t, "limit reached", []any{cLast, bLast}, []any{http.StatusForbidden, "Get a new code on your phone."})
	cAfter, _, _ := postPair(limited)
	same(t, "after limit", cAfter, http.StatusForbidden)

	// Security headers on the served page keep fragments private and uncached.
	r := httptest.NewRequest(http.MethodGet, "http://mtty/", nil)
	r.RemoteAddr = "127.0.0.1:5000"
	rec := httptest.NewRecorder()
	w.serve(rec, r)
	same(t, "referrer policy", rec.Header().Get("Referrer-Policy"), "no-referrer")
	same(t, "nosniff", rec.Header().Get("X-Content-Type-Options"), "nosniff")
}

func TestShortTailscaleNameGoesToTheWholeOne(t *testing.T) {
	w := NewWebServer(chatHub(t))
	w.conf.On, w.tailURL = true, "http://phone.tail1.ts.net"
	for host, want := range map[string]string{"phone": "http://phone.tail1.ts.net/", "phone.tail1.ts.net": "", "127.0.0.1": ""} {
		r := httptest.NewRequest(http.MethodGet, "http://"+host+"/", nil)
		r.RemoteAddr = "127.0.0.1:5000"
		rec := httptest.NewRecorder()
		w.serve(rec, r)
		same(t, host, rec.Header().Get("Location"), want)
	}
}

// The page follows the look of the app. A PC sets only what the app has, and a pick made while the app is away waits for it.
func TestLookIsShared(t *testing.T) {
	h := chatHub(t)
	get := func() any { return ceReadJSONMap(filepath.Join(h.configDir, "look.json"))["look"] }
	app, pc := &Client{}, &Client{isPC: true}
	h.Dispatch(app, Msg{"t": "look", "hello": true, "set": map[string]any{"theme.mode": "Oled", "theme.outlines": true}})
	h.Dispatch(pc, Msg{"t": "look", "set": map[string]any{"theme.mode": "Light", "theme.outlines": "no", "other": "x"}})
	want := map[string]any{"theme.mode": "Light", "theme.outlines": true}
	same(t, "the pick of a PC", get(), want)
	h.Dispatch(app, Msg{"t": "look", "hello": true, "set": map[string]any{"theme.mode": "Oled", "theme.outlines": true}})
	same(t, "the app comes back", get(), want)
	h.Dispatch(app, Msg{"t": "look", "set": map[string]any{"theme.mode": "Dark"}})
	h.Dispatch(app, Msg{"t": "look", "hello": true, "set": map[string]any{"theme.mode": "Dark"}})
	same(t, "a pick counts once", get(), map[string]any{"theme.mode": "Dark", "theme.outlines": true})
}

func TestWebPCMayReviewChanges(t *testing.T) {
	for _, allowed := range []string{"turn-diff", "turn-hunks", "turn-hunk"} {
		if !pcMay[allowed] {
			t.Errorf("pcMay[%q] = false, want true", allowed)
		}
	}
	for _, denied := range []string{"open", "files", "keys", "accounts", "web", "chat-prefs"} {
		if pcMay[denied] {
			t.Errorf("pcMay[%q] = true, want false", denied)
		}
	}
}

// A paired PC names the file: only one that the turn of this chat changed is read or written.
func TestWebPCReviewStaysInTheProject(t *testing.T) {
	before, after := "a\n", "b\n"
	h, dir, id := hunkTurn(t, map[string]*string{"f": &before}, map[string]*string{"f": &after})
	outside := filepath.Join(filepath.Dir(dir), "outside")
	if err := os.WriteFile(outside, []byte(after), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, path := range []string{"../outside", outside, ".git/config"} {
		m := Msg{"session": "s", "id": id, "path": path, "ns": []any{0.0}, "undo": true}
		for _, ask := range []string{"turn-hunks", "turn-hunk"} {
			if r := h.turnHunksReply(ask, m); r["error"] == nil {
				t.Errorf("%s %q: no error", ask, path)
			}
		}
		if _, err := h.turnDiff("s", id, path); err == nil {
			t.Errorf("turn-diff %q: no error", path)
		}
	}
	b, err := os.ReadFile(outside)
	if err != nil {
		t.Fatal(err)
	}
	same(t, "outside", string(b), after)
}

func TestWebPairByQRCode(t *testing.T) {
	h := chatHub(t)
	w := NewWebServer(h)
	h.web = w
	w.conf.On = true
	post := func(path, origin string, m Msg) (int, Msg, string) {
		b, _ := json.Marshal(m)
		r := httptest.NewRequest(http.MethodPost, "http://mtty"+path, strings.NewReader(string(b)))
		r.RemoteAddr = "127.0.0.1:5000"
		r.Header.Set("Origin", origin)
		r.Header.Set("X-Forwarded-For", "100.64.0.7")
		rec := httptest.NewRecorder()
		w.serve(rec, r)
		var out Msg
		_ = json.Unmarshal(rec.Body.Bytes(), &out)
		return rec.Code, out, rec.Header().Get("Set-Cookie")
	}
	status := func(ask Msg) int { c, _, _ := post("/pair-wait", "http://mtty", ask); return c }

	c, _, _ := post("/pair-ask", "http://evil.example", Msg{"name": "X"})
	same(t, "another site", c, http.StatusForbidden)
	_, ask, _ := post("/pair-ask", "http://mtty", Msg{"name": "Firefox on Linux"})
	same(t, "waits", status(ask), http.StatusAccepted)
	// The scan alone lets nobody in, and who knows only the QR code gets nothing.
	seen := w.scanned(ask.Str("id"), false)
	same(t, "who asks", []any{seen.name, seen.from}, []any{"Firefox on Linux", "100.64.0.7"})
	same(t, "still waits", status(ask), http.StatusAccepted)
	w.scanned(ask.Str("id"), true)
	same(t, "without the secret", status(Msg{"id": ask["id"], "secret": "x"}), http.StatusForbidden)
	c, _, cookie := post("/pair-wait", "http://mtty", ask)
	same(t, "paired", []any{c, strings.Contains(cookie, "mtty_pc_"), len(w.conf.PCs)}, []any{http.StatusNoContent, true, 1})
	same(t, "once", status(ask), http.StatusForbidden)

	_, old, _ := post("/pair-ask", "http://mtty", Msg{"name": "X"})
	w.asks[old.Str("id")].until = time.Now()
	same(t, "over", []any{w.scanned(old.Str("id"), true) == nil, status(old)}, []any{true, http.StatusForbidden})
	for range webAsksMax + 5 {
		c, _, _ = post("/pair-ask", "http://mtty", Msg{"name": "X"})
	}
	same(t, "one device has a few places", []any{c, len(w.asks)}, []any{http.StatusOK, webAsksEach})
	for i := range webAsksMax {
		w.asks[strconv.Itoa(i)] = &webAsk{from: strconv.Itoa(i), until: time.Now().Add(webCodeLife)}
	}
	c, _, _ = post("/pair-ask", "http://mtty", Msg{"name": "X"})
	same(t, "not without end", c, http.StatusTooManyRequests)
	same(t, "a PC cannot let another in", pcMay["web-scan"], false)
}
