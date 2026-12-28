package main

import (
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestWebHostOK(t *testing.T) {
	for host, want := range map[string]bool{"mtty.local:7777": true, "localhost:1": true, "192.168.1.5:7777": true, "100.100.1.2": true, "[::1]:7777": true, "phone": true, "phone.tail1.ts.net": true, "phone.fritz.box": true, "phone.lan": true,
		"evil.example:7777": false, "8.8.8.8": false, "": false, "mtty.local.evil.example": false, "ts.net.evil": false} {
		same(t, host, webHostOK(host), want)
	}
}

func TestWebTLS(t *testing.T) {
	h := chatHub(t)
	w := NewWebServer(h)
	h.web = w
	w.conf.On = true
	free, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	h.port = free.Addr().(*net.TCPAddr).Port - 1
	_ = free.Close()
	w.startListener()
	t.Cleanup(w.stopListener)
	same(t, "it listens", w.lastErr, "")
	print := w.print
	again, err := webCert(w.certPath())
	if err != nil || webPrint(again) != print || len(print) != 23 {
		t.Errorf("the certificate changed: %v %q", err, print)
	}

	addr := strings.Replace(w.ln.Addr().String(), "0.0.0.0", "127.0.0.1", 1)
	client := &http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{TLSClientConfig: &tls.Config{InsecureSkipVerify: true}, DisableKeepAlives: true}}
	idle, err := net.Dial("tcp", addr) // says nothing, and holds up nobody
	if err != nil {
		t.Fatal(err)
	}
	defer idle.Close()
	call := func(scheme, method, path, body, cookie string) *http.Response {
		t.Helper()
		r, _ := http.NewRequest(method, scheme+"://"+addr+path, strings.NewReader(body))
		r.Header.Set("Origin", scheme+"://"+addr)
		if cookie != "" {
			r.Header.Set("Cookie", cookie)
		}
		res, err := client.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		_, _ = io.Copy(io.Discard, res.Body)
		_ = res.Body.Close()
		return res
	}
	pair := func(scheme string) string {
		t.Helper()
		res := call(scheme, "POST", "/pair", `{"code":"`+w.newCode()+`","name":"PC"}`, "")
		same(t, "pair over "+scheme, res.StatusCode, 204)
		return res.Header.Get("Set-Cookie")
	}
	secure := pair("https")
	if !strings.HasPrefix(secure, "__Host-mtty_pc_") || !strings.Contains(secure, "; Secure") {
		t.Errorf("the cookie of https: %s", strings.Split(secure, "=")[0])
	}
	cookie, _, _ := strings.Cut(secure, ";")
	res := call("https", "GET", "/me", "", cookie)
	same(t, "me", []any{res.StatusCode, res.Header.Get("Set-Cookie")}, []any{204, ""})
	same(t, "that cookie over http", call("http", "GET", "/me", "", cookie).StatusCode, 401)

	// A key of plain http changes on the first visit over https. An answer that got lost comes again with the same key.
	old, _, _ := strings.Cut(pair("http"), ";")
	fresh := ""
	for range 2 {
		res = call("https", "GET", "/me", "", old)
		got, _, _ := strings.Cut(res.Header.Get("Set-Cookie"), ";")
		same(t, "a new key", []any{res.StatusCode, strings.HasPrefix(got, "__Host-"), fresh == "" || got == fresh}, []any{204, true, true})
		fresh = got
	}
	res = call("https", "GET", "/me", "", fresh)
	same(t, "the new key", []any{res.StatusCode, res.Header.Get("Set-Cookie")}, []any{204, ""})
	same(t, "the old key is over for https", call("https", "GET", "/me", "", old).StatusCode, 401)
	same(t, "and stays for tailscale serve", call("http", "GET", "/me", "", old).StatusCode, 204)

	// Another device: never plain http.
	from := func(host, path string) *httptest.ResponseRecorder {
		r := httptest.NewRequest("GET", "http://"+host+path, nil)
		r.RemoteAddr = "192.168.1.9:5000"
		rec := httptest.NewRecorder()
		w.serve(rec, r)
		return rec
	}
	rec := from("mtty.local:7777", "/x?a=1")
	same(t, "to https", []any{rec.Code, rec.Header().Get("Location")}, []any{308, "https://mtty.local:7777/x?a=1"})
	same(t, "a name of the internet", from("evil.example:7777", "/").Code, 403)
}

// The token of the agents opens their tools, and no link.
func TestMCPToken(t *testing.T) {
	h := chatHub(t)
	h.token, h.mcpToken = strings.Repeat("a", 48), strings.Repeat("b", 48)
	srv := httptest.NewServer(h.routes())
	t.Cleanup(srv.Close)
	code := func(method, path, token string) int {
		r, _ := http.NewRequest(method, srv.URL+path, strings.NewReader(`{}`))
		r.Header.Set("X-Mtty-Token", token)
		if path != "/mcp" && path != "/upload" {
			r.Header.Set("Connection", "Upgrade")
			r.Header.Set("Upgrade", "websocket")
			r.URL.RawQuery = "token=" + token
		}
		res, err := http.DefaultClient.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		_ = res.Body.Close()
		return res.StatusCode
	}
	same(t, "tools", code("DELETE", "/mcp", h.mcpToken), 200)
	same(t, "no token", code("DELETE", "/mcp", ""), 403)
	same(t, "a link", code("GET", "/", h.mcpToken), 401)
	same(t, "a file", code("POST", "/upload", h.mcpToken), 401)
}

// A message that was read before its link broke still goes to the agent. A PC that was removed gets nothing more.
func TestWorkOfAClosedLink(t *testing.T) {
	for _, paired := range []bool{true, false} {
		c := newClient(nil, true, "x")
		c.mayRun = func() bool { return paired }
		hold, ran := make(chan struct{}), make(chan bool, 1)
		c.runModule("chat", false, func() { <-hold })
		c.runModule("chat", false, func() { ran <- true })
		c.Close()
		close(hold)
		got := false
		select {
		case got = <-ran:
		case <-time.After(300 * time.Millisecond):
		}
		same(t, "ran", got, paired)
	}
}
