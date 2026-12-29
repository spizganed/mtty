package main

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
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
