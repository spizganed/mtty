package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// fakeTailscale keeps the serve config in a file, as tailscaled does, and writes each change down.
const fakeTailscale = `#!/bin/sh
cd "$FAKE_TS"; shift
case "$*" in
"status --json --peers=false") cat status.json ;;
"serve status --json") cat serve.json ;;
"serve --bg --http=80 "*) echo "$*" >>calls
  [ -e refuse ] && exit 1
  host=$(sed 's/.*DNSName":"\([^"]*\)\.".*/\1/' status.json)
  printf '{"TCP":{"80":{"HTTP":true}},"Web":{"%s:80":{"Handlers":{"/":{"Proxy":"%s"}}}}}' "$host" "$4" >serve.json ;;
"serve --bg --tcp=443 "*) echo "$*" >>calls
  sed -i "s#\"TCP\":{#\"TCP\":{\"443\":{\"TCPForward\":\"${4#tcp://}\"},#" serve.json ;;
"serve --tcp=443 off") echo "$*" >>calls; sed -i 's/"443":{"TCPForward":"[^"]*"},//' serve.json ;;
"serve --http=80 off"|"serve reset") echo "$*" >>calls; echo '{}' >serve.json ;;
*) echo "bad: $*" >>calls; exit 2 ;;
esac
`

func TestWebThroughTailscale(t *testing.T) {
	h := chatHub(t)
	dir := t.TempDir()
	file := func(n string) string { return filepath.Join(dir, n) }
	writeText(t, file("tailscale"), fakeTailscale)
	if err := os.Chmod(file("tailscale"), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("FAKE_TS", dir)
	t.Setenv("PATH", dir+":"+os.Getenv("PATH"))
	running := `{"BackendState":"Running","Self":{"DNSName":"mtty.tail1.ts.net."},"CurrentTailnet":{"MagicDNSEnabled":true}}`
	writeText(t, file("status.json"), running)
	writeText(t, file("serve.json"), "{}")
	calls := func() string {
		b, _ := os.ReadFile(file("calls"))
		_ = os.Remove(file("calls"))
		return strings.TrimSpace(string(b))
	}
	w := NewWebServer(h)
	set := func(on bool, port int) {
		w.conf.On, w.bound, w.ln = on, port, nil
		if port != 0 {
			w.ln = httptest.NewUnstartedServer(nil).Listener
		}
	}
	look := func(what, url, did string) {
		t.Helper()
		w.syncTail(context.Background(), true)
		var want any
		if url != "" {
			want = url
		}
		same(t, what, []any{w.view()["tailUrl"], calls()}, []any{want, did})
	}
	const add, safe = "serve --bg --http=80 http://127.0.0.1:7777", "\nserve --bg --tcp=443 tcp://127.0.0.1:7777"
	const off, unsafe = "serve --http=80 off", "serve --tcp=443 off\n"

	look("the switch is off", "", "")
	set(true, 7777)
	look("on", "http://mtty.tail1.ts.net", add+safe)
	same(t, "with https", w.tailSafe, "https://mtty.tail1.ts.net")
	look("stays", "http://mtty.tail1.ts.net", "")
	same(t, "kept on disk", NewWebServer(h).conf.Tail, 7777)
	set(true, 8768)
	look("another port", "http://mtty.tail1.ts.net", unsafe+off+"\nserve --bg --http=80 http://127.0.0.1:8768\nserve --bg --tcp=443 tcp://127.0.0.1:8768")
	writeText(t, file("status.json"), strings.Replace(running, "mtty.", "phone.", 1))
	look("a new name", "http://phone.tail1.ts.net", unsafe+"serve reset\nserve --bg --http=80 http://127.0.0.1:8768\nserve --bg --tcp=443 tcp://127.0.0.1:8768")
	writeText(t, file("status.json"), strings.Replace(running, "Running", "Stopped", 1))
	set(false, 0)
	look("off while Tailscale is down", "", "")
	writeText(t, file("status.json"), strings.Replace(running, "mtty.", "phone.", 1))
	look("off when it is back", "", unsafe+off)
	look("off once", "", "")
	same(t, "nothing kept", w.conf.Tail, 0)

	// What the user made stays, also when it looks like ours.
	set(true, 7777)
	writeText(t, file("status.json"), running)
	mine := `{"TCP":{"80":{"HTTP":true}},"Web":{"mtty.tail1.ts.net:80":{"Handlers":{"/":{"Proxy":"http://127.0.0.1:7777"}}}}}`
	for _, conf := range []string{mine, strings.Replace(mine, "7777", "3000", 1), `{"TCP":{"443":{"HTTPS":true}},"Web":{"mtty.tail1.ts.net:443":{"Handlers":{"/":{"Text":"hi"}}}}}`, `{"TCP":{"80":{"TCPForward":"127.0.0.1:22"}}}`, "not json"} {
		writeText(t, file("serve.json"), conf)
		look("a config of the user", "", "")
		set(false, 0)
		look("and off", "", "")
		set(true, 7777)
	}
	// Ours, then the user changed it.
	writeText(t, file("serve.json"), "{}")
	look("ours again", "http://mtty.tail1.ts.net", add+safe)
	writeText(t, file("serve.json"), strings.Replace(mine, `"/":`, `"/x":{"Text":"hi"},"/":`, 1))
	look("changed by the user", "", "")
	set(false, 0)
	look("theirs stays", "", "")
	// The user added a port of their own: only port 80 goes.
	set(true, 7777)
	writeText(t, file("serve.json"), "{}")
	look("ours once more", "http://mtty.tail1.ts.net", add+safe)
	writeText(t, file("serve.json"), mine)
	look("a version before had no https", "http://mtty.tail1.ts.net", strings.TrimSpace(safe))
	funnel := strings.Replace(strings.Replace(mine, `"TCP":{`, `"TCP":{"443":{"TCPForward":"127.0.0.1:7777"},`, 1), `{"TCP"`, `{"AllowFunnel":{"mtty.tail1.ts.net:443":true},"TCP"`, 1)
	writeText(t, file("serve.json"), funnel)
	look("never open to the internet", "http://mtty.tail1.ts.net", strings.TrimSpace(unsafe))
	same(t, "no https then", w.tailSafe, "")
	writeText(t, file("serve.json"), strings.Replace(mine, `"TCP":{`, `"TCP":{"443":{"HTTPS":true},`, 1))
	look("with a port of the user", "http://mtty.tail1.ts.net", "")
	same(t, "the port of the user is not ours", w.tailSafe, "")
	set(false, 0)
	look("only ours goes", "", off)
	// A command that fails leaves no claim.
	set(true, 7777)
	writeText(t, file("serve.json"), "{}")
	writeText(t, file("refuse"), "")
	look("refused", "", add)
	same(t, "no claim", w.conf.Tail, 0)
}

func TestWebBehindAProxy(t *testing.T) {
	w := NewWebServer(chatHub(t))
	w.conf.On = true
	ask := func(method, path, body string, head ...string) (int, string) {
		r := httptest.NewRequest(method, "http://mtty.tail1.ts.net"+path, strings.NewReader(body))
		r.RemoteAddr = "127.0.0.1:5000"
		r.Header.Set("Origin", "http://mtty.tail1.ts.net")
		for i := 0; i < len(head); i += 2 {
			r.Header.Set(head[i], head[i+1])
		}
		out := httptest.NewRecorder()
		w.serve(out, r)
		return out.Code, out.Header().Get("Set-Cookie")
	}
	code := func(head ...string) int { c, _ := ask("GET", "/me", "", head...); return c }
	same(t, "peers", []int{
		code(), code("X-Forwarded-For", "100.101.102.103"), code("X-Forwarded-For", "fd7a:115c:a1e0::1"),
		code("X-Forwarded-For", "8.8.8.8"), code("X-Forwarded-For", "100.101.102.103, 8.8.8.8"), code("X-Forwarded-For", "junk"),
		code("Tailscale-Funnel-Request", "?1", "X-Forwarded-For", "100.101.102.103"), code("Tailscale-Funnel-Request", ""),
	}, []int{401, 401, 401, 403, 403, 403, 403, 403})

	peer := []string{"X-Forwarded-For", "100.101.102.103"}
	n := w.newCode()
	c, _ := ask("POST", "/pair", `{"code":"`+n+`"}`, append(peer, "Origin", "http://evil")...)
	same(t, "another page", c, http.StatusForbidden)
	c, cookie := ask("POST", "/pair", `{"code":"`+n+`","name":"PC"}`, peer...)
	same(t, "paired over http", []any{c, strings.Contains(cookie, "HttpOnly"), strings.Contains(cookie, "Secure")}, []any{204, true, false})
	same(t, "the cookie", code(append(peer, "Cookie", strings.Split(cookie, ";")[0])...), 204)

	// The limit is on the code, not on the address: all peers of the proxy share it.
	n = w.newCode()
	wrong := "000000"
	if n == wrong {
		wrong = "111111"
	}
	for i := range webCodeTries {
		ask("POST", "/pair", `{"code":"`+wrong+`"}`, "X-Forwarded-For", "100.101.102."+string(rune('1'+i)))
	}
	c, _ = ask("POST", "/pair", `{"code":"`+n+`"}`, peer...)
	same(t, "the code is dead", c, http.StatusForbidden)
}
