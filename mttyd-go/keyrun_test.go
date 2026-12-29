package main

import (
	"bufio"
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	cryptorand "crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"io"
	"math/big"
	"math/rand"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"
)

func TestKeyMask(t *testing.T) {
	value := `s"k/` + `läng <&> 'x+y' ~end`
	mask := &keyMask{}
	mask.secret(value, "K")
	run := func(cut int, text string) string {
		var out bytes.Buffer
		m := newMaskWriter(&out, mask)
		for b := []byte(text); len(b) > 0; {
			n := min(cut, len(b))
			_, _ = m.Write(b[:n])
			b = b[n:]
		}
		m.flush(true)
		return out.String()
	}
	js, _ := json.Marshal(value)
	js2, _ := encodeJSON(value)
	forms := map[string]string{"clear": value, "json": strings.Trim(string(js), `"`), "json, no html": string(js2[1 : len(js2)-1]), "query": url.QueryEscape(value), "path": url.PathEscape(value), "small hex": hexEscapeRe.ReplaceAllStringFunc(url.QueryEscape(value), strings.ToLower)}
	for name, form := range forms {
		for cut := 1; cut <= len(form)+4; cut++ {
			same(t, name, run(cut, "a "+form+" b "+form), "a [key K] b [key K]")
		}
	}
	for _, enc := range []*base64.Encoding{base64.StdEncoding, base64.URLEncoding} {
		alone := enc.EncodeToString([]byte(value))
		if out := run(3, alone); !strings.HasPrefix(out, "[key K]") || len(out) > len("[key K]")+3 {
			t.Errorf("base64 alone: %s", out)
		}
		for _, before := range []string{"", "u", "us", "user:"} {
			for _, after := range []string{"", "x", "yz", "more"} {
				text := enc.EncodeToString([]byte(before + value + after))
				for _, s := range []string{text, text[:20] + "\n" + text[20:]} { // base64 breaks its lines
					out := run(5, s)
					if _, rest, ok := strings.Cut(out, "[key K]"); !ok || len(out)-len(rest) > len(before)*4/3+3+len("[key K]") || len(rest) > len(after)*4/3+4 {
						t.Errorf("base64 of %q+value+%q: %s", before, after, out)
					}
				}
			}
		}
	}
	short := &keyMask{}
	short.secret("abc12", "S")
	same(t, "a short value stays", len(short['a']), 0)

	// Any other bytes pass as they are.
	random := make([]byte, 300000)
	rand.New(rand.NewSource(1)).Read(random)
	same(t, "binary", run(4096, string(random)) == string(random), true)

	// Two values, one the start of the other.
	two := &keyMask{}
	two.secret("abcdefgh", "A")
	two.secret("abcdefghijkl", "B")
	var out bytes.Buffer
	m := newMaskWriter(&out, two)
	_, _ = m.Write([]byte("abcdefgh"))
	_, _ = m.Write([]byte("ijkl abcdefgh."))
	m.flush(true)
	same(t, "the longer one", out.String(), "[key B] [key A].")

	// A file: also its lines, and its private key out of the JSON.
	file := &keyMask{}
	line := "MIIEvQIBADANBgkqhkiG9w0BAQEFAASC"
	file.file([]byte(`{"private_key": "-----BEGIN X-----\n`+line+`\nshort\n"}`), "F")
	out.Reset()
	m = newMaskWriter(&out, file)
	_, _ = m.Write([]byte("-----BEGIN X-----\n" + line + "\n"))
	m.flush(true)
	same(t, "a line of a file", out.String(), "-----BEGIN X-----\n[key F]\n")
}

func TestKeyRun(t *testing.T) {
	h := keyHub(t)
	value := "val" + "ue-that-nobody-sees"
	keyApp(t, h, "okhttp/5.0", func(m Msg) Msg {
		return Msg{"ok": true, "path": putKeyFile(t, Msg{"keys": []Msg{
			{"name": "App", "fields": []Msg{{"var": "K", "value": value, "secret": true}, {"var": "WHO", "value": "clear-name", "secret": false},
				{"var": "STORE", "file": "../re lease.jks", "data": base64.StdEncoding.EncodeToString([]byte("\x00\xffdata")), "secret": true}}}}})}
	})
	link := mttyLink(t, "mtty-key")
	work := t.TempDir()
	start := func(script string) *exec.Cmd {
		cmd := exec.Command(link, "run", "App", "--", "sh", "-c", script)
		cmd.Dir = work
		return cmd
	}
	run := func(stdin, script string) (string, string, int) {
		cmd := start(script)
		var out, errOut bytes.Buffer
		cmd.Stdin, cmd.Stdout, cmd.Stderr = strings.NewReader(stdin), &out, &errOut
		_ = cmd.Run()
		return out.String(), errOut.String(), cmd.ProcessState.ExitCode()
	}
	all := func(stdin, script, wantOut, wantErr string, wantCode int) {
		t.Helper()
		out, errOut, code := run(stdin, script)
		same(t, script, []any{out, errOut, code}, []any{wantOut, wantErr, wantCode})
	}
	all("", `echo "$K $WHO"; env | grep ^K=`, "[key App] clear-name\nK=[key App]\n", "", 0)
	all("", `printf %s "${K%sees}"; sleep 0.3; echo sees; echo "$K" >&2`, "[key App]\n", "[key App]\n", 0)
	all("in\n", `cat; pwd; exit 7`, "in\n"+work+"\n", "", 7)
	all("", `kill -TERM $$`, "", "", 143)
	all("", `printf 'no line end: v'`, "no line end: v", "", 0)
	all("", `cat "$STORE"; stat -c %a "$STORE"; basename "$STORE"`, "\x00\xffdata600\nre_lease.jks\n", "", 0)
	all("", `(sleep 5; echo late) & echo now`, "now\n", "", 0) // what stays behind does not hold us
	big := filepath.Join(work, "big")
	random := make([]byte, 3<<20)
	rand.New(rand.NewSource(2)).Read(random)
	writeFile(t, big, string(random), 0o600)
	if out, _, _ := run("", "cat big"); out != string(random) {
		t.Error("a big binary stream changed")
	}
	cmd := start(`echo "$K"; echo b >&2; echo c`)
	b, _ := cmd.CombinedOutput()
	same(t, "one stream keeps its order", string(b), "[key App]\nb\nc\n")
	b, _ = exec.Command("sh", "-c", link+` run App -- yes "$HOME" | head -n 1`).CombinedOutput()
	same(t, "a reader that ends", string(b), os.Getenv("HOME")+"\n")

	// A command that never ends: its output comes live, and a signal ends it.
	cmd = start(`trap 'echo bye; exit 5' TERM; echo "$K"; while :; do sleep 0.05; done`)
	pipe, _ := cmd.StdoutPipe()
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 100)
	n, _ := pipe.Read(buf)
	same(t, "live", string(buf[:n]), "[key App]\n")
	_ = cmd.Process.Signal(syscall.SIGTERM)
	n, _ = pipe.Read(buf)
	same(t, "the trap", string(buf[:n]), "bye\n")
	_ = cmd.Wait()
	same(t, "its code", cmd.ProcessState.ExitCode(), 5)

	// With a terminal the command has one too, with the input and the size.
	master, slave, err := openPTY()
	if err != nil {
		t.Fatal(err)
	}
	defer master.Close()
	_ = setWinsize(master, 77, 11)
	cmd = start(`test -t 0 && test -t 1 && test -t 2 && stty size; echo "$K"; printf 'name? v'; read x; echo "got $x $K"`)
	cmd.Stdin, cmd.Stdout, cmd.Stderr = slave, slave, slave
	cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true, Setctty: true}
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	_ = slave.Close()
	text := ""
	until := func(s string) {
		t.Helper()
		_ = master.SetReadDeadline(time.Now().Add(5 * time.Second))
		for !strings.Contains(text, s) {
			n, err := master.Read(buf)
			if text += string(buf[:n]); err != nil {
				t.Fatalf("no %q in %q", s, text)
			}
		}
	}
	until("name? v")
	_, _ = master.Write([]byte("bob\r"))
	until("got bob [key App]")
	_ = cmd.Wait()
	has(t, "the terminal", text, "11 77\r\n[key App]\r\n")
	if strings.Contains(text, value) {
		t.Errorf("the terminal shows it: %q", text)
	}

	left, _ := os.ReadDir(keyFilesDir())
	same(t, "no file stays", len(left), 0)
	dead := exec.Command("true")
	_ = dead.Run()
	old := filepath.Join(keyFilesDir(), "run-"+strconv.Itoa(dead.Process.Pid)+"-x")
	_ = os.Mkdir(old, 0o700)
	sweepKeyRuns()
	same(t, "a run that was killed", pathExists(old), false)
}

func makeTestCAAndLeaf(t *testing.T, host string) (caPEM string, leaf tls.Certificate) {
	t.Helper()
	caKey, err := ecdsa.GenerateKey(elliptic.P256(), cryptorand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	caTmpl := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "mtty test CA"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(time.Hour),
		KeyUsage:              x509.KeyUsageCertSign | x509.KeyUsageCRLSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	caDER, err := x509.CreateCertificate(cryptorand.Reader, caTmpl, caTmpl, &caKey.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	caCert, err := x509.ParseCertificate(caDER)
	if err != nil {
		t.Fatal(err)
	}
	leafKey, err := ecdsa.GenerateKey(elliptic.P256(), cryptorand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	leafTmpl := &x509.Certificate{
		SerialNumber: big.NewInt(2),
		Subject:      pkix.Name{CommonName: host},
		DNSNames:     []string{host},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().Add(time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	leafDER, err := x509.CreateCertificate(cryptorand.Reader, leafTmpl, caCert, &leafKey.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	caPEM = string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: caDER}))
	leaf = tls.Certificate{Certificate: [][]byte{leafDER}, PrivateKey: leafKey}
	return caPEM, leaf
}

func startFakeKeyProxy(t *testing.T, host, pass string, leaf tls.Certificate) (proxyURL string, waitHold func() (opened, closed bool)) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = ln.Close() })
	wantAuth := "Basic " + base64.StdEncoding.EncodeToString([]byte("run:"+pass))
	var mu sync.Mutex
	var holdOpened, holdClosed bool
	closedCh := make(chan struct{}, 16)
	const fakeOID = "0123456789abcdef0123456789abcdef01234567"

	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				br := bufio.NewReader(conn)
				line, err := br.ReadString('\n')
				if err != nil {
					return
				}
				if strings.HasPrefix(line, "MTTY-RUN ") {
					if strings.TrimSuffix(line, "\n") != "MTTY-RUN "+pass {
						_, _ = io.WriteString(conn, "no\n")
						return
					}
					_, _ = io.WriteString(conn, "ok\n")
					mu.Lock()
					holdOpened = true
					mu.Unlock()
					_, _ = io.Copy(io.Discard, br)
					mu.Lock()
					holdClosed = true
					mu.Unlock()
					select {
					case closedCh <- struct{}{}:
					default:
					}
					return
				}
				if !strings.HasPrefix(line, "CONNECT "+host+":443 ") {
					_, _ = io.WriteString(conn, "HTTP/1.1 403 Forbidden\r\n\r\n")
					return
				}
				auth := ""
				for {
					h, err := br.ReadString('\n')
					if err != nil {
						return
					}
					if h == "\r\n" || h == "\n" {
						break
					}
					if k, v, ok := strings.Cut(h, ":"); ok && strings.EqualFold(strings.TrimSpace(k), "Proxy-Authorization") {
						auth = strings.TrimSpace(v)
					}
				}
				if auth != wantAuth {
					_, _ = io.WriteString(conn, "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"mtty\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
					return
				}
				_, _ = io.WriteString(conn, "HTTP/1.1 200 Connection Established\r\n\r\n")
				tlsConn := tls.Server(conn, &tls.Config{
					Certificates: []tls.Certificate{leaf},
					NextProtos:   []string{"http/1.1"},
				})
				if err := tlsConn.Handshake(); err != nil {
					return
				}
				tbr := bufio.NewReader(tlsConn)
				req, err := http.ReadRequest(tbr)
				if err != nil {
					return
				}
				gotAuth := req.Header.Get("Authorization")
				if req.URL.Path == "/repo.git/info/refs" && req.URL.RawQuery == "service=git-upload-pack" {
					if gotAuth == "" {
						_, _ = io.WriteString(tlsConn, "HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
						return
					}
					p1 := "# service=git-upload-pack\n"
					p2 := fakeOID + " refs/heads/main\x00\n"
					body := fmt.Sprintf("%04x%s0000%04x%s0000", len(p1)+4, p1, len(p2)+4, p2)
					_, _ = fmt.Fprintf(tlsConn, "HTTP/1.1 200 OK\r\nContent-Type: application/x-git-upload-pack-advertisement\r\nContent-Length: %d\r\nConnection: close\r\n\r\n%s", len(body), body)
					return
				}
				body := "got=" + gotAuth + "\n"
				_, _ = fmt.Fprintf(tlsConn, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: %d\r\nConnection: close\r\n\r\n%s", len(body), body)
			}(c)
		}
	}()

	proxyURL = "http://run:" + pass + "@" + ln.Addr().String()
	waitHold = func() (bool, bool) {
		select {
		case <-closedCh:
		case <-time.After(2 * time.Second):
		}
		mu.Lock()
		defer mu.Unlock()
		return holdOpened, holdClosed
	}
	return proxyURL, waitHold
}

func TestKeyRunProxy(t *testing.T) {
	h := keyHub(t)
	const host = "api.example.test"
	caPEM, leaf := makeTestCAAndLeaf(t, host)
	pass := "proxy-" + "pass-0123456789"
	placeholder := "mtty_key_" + strings.Repeat("ab", 16)
	realSecret := "sec" + "ret-not-placeholder"
	proxyURL, waitHold := startFakeKeyProxy(t, host, pass, leaf)

	var mu sync.Mutex
	var asks []Msg
	keyApp(t, h, "okhttp/5.0", func(m Msg) Msg {
		mu.Lock()
		asks = append(asks, m)
		mu.Unlock()
		if isTruthy(m["direct"]) {
			return Msg{"ok": true, "path": putKeyFile(t, Msg{
				"keys": []Msg{{"name": "App", "fields": []Msg{{"var": "TOK", "value": realSecret, "secret": true}}}},
			})}
		}
		return Msg{"ok": true, "path": putKeyFile(t, Msg{
			"keys": []Msg{{"name": "App", "fields": []Msg{
				{"var": "TOK", "value": placeholder, "secret": true, "placeholder": true},
				{"var": "OTHER", "value": realSecret, "secret": true},
			}}},
			"proxy": Msg{"url": proxyURL, "ca": caPEM},
		})}
	})
	link := mttyLink(t, "mtty-key")
	runCmd := func(extraEnv []string, args ...string) (string, string, int) {
		t.Helper()
		cmd := exec.Command(link, args...)
		cmd.Env = append(os.Environ(), extraEnv...)
		var out, errOut bytes.Buffer
		cmd.Stdout, cmd.Stderr = &out, &errOut
		_ = cmd.Run()
		return out.String(), errOut.String(), cmd.ProcessState.ExitCode()
	}

	// Placeholder is not masked; real secret is masked; proxy env + CA bundle are set.
	out, errOut, code := runCmd(
		[]string{"NO_PROXY=corp.local,localhost"},
		"run", "App", "--", "sh", "-c",
		`printf '%s\n%s\n%s\n%s\n%s\n' "$TOK" "$OTHER" "$NO_PROXY" "$NODE_USE_ENV_PROXY" "$SSL_CERT_FILE"; `+
			`test "$HTTPS_PROXY" = "$https_proxy" && test "$NO_PROXY" = "$no_proxy"; `+
			`for v in CURL_CA_BUNDLE REQUESTS_CA_BUNDLE GIT_SSL_CAINFO NODE_EXTRA_CA_CERTS AWS_CA_BUNDLE PIP_CERT CARGO_HTTP_CAINFO DENO_CERT; do `+
			`eval "val=\$$v"; test "$val" = "$SSL_CERT_FILE" || exit 9; done; `+
			`grep -q "BEGIN CERTIFICATE" "$SSL_CERT_FILE"`,
	)
	same(t, "proxy env exit", []any{code, errOut}, []any{0, ""})
	lines := strings.Split(strings.TrimSpace(out), "\n")
	same(t, "placeholder unmasked", lines[0], placeholder)
	same(t, "other secret masked", lines[1], "[key App]")
	same(t, "no_proxy joined", lines[2], "localhost,127.0.0.1,::1,corp.local")
	same(t, "node proxy flag", lines[3], "1")
	opened, closed := waitHold()
	same(t, "hold link lifecycle", []any{opened, closed}, []any{true, true})

	// curl through the fake proxy
	out, errOut, code = runCmd(nil, "run", "App", "--", "sh", "-c",
		`curl -fsS -H "Authorization: Bearer $TOK" https://`+host+`/echo`)
	same(t, "curl via proxy", []any{code, out, errOut}, []any{0, "got=Bearer " + placeholder + "\n", ""})

	// python3 urllib through the fake proxy
	out, errOut, code = runCmd(nil, "run", "App", "--", "python3", "-c",
		`import os, urllib.request; req = urllib.request.Request("https://`+host+`/echo", headers={"Authorization": "Bearer " + os.environ["TOK"]}); print(urllib.request.urlopen(req).read().decode(), end="")`)
	same(t, "python3 via proxy", []any{code, out, errOut}, []any{0, "got=Bearer " + placeholder + "\n", ""})

	// git ls-remote through the fake proxy
	out, errOut, code = runCmd(nil, "run", "App", "--", "sh", "-c",
		`git -c http.extraHeader="Authorization: Bearer $TOK" ls-remote https://`+host+`/repo.git`)
	same(t, "git via proxy", []any{code, errOut}, []any{0, ""})
	has(t, "git ref", out, "0123456789abcdef0123456789abcdef01234567\trefs/heads/main")

	// --direct flag sends direct: true
	out, errOut, code = runCmd(nil, "run", "--direct", "App", "--", "sh", "-c", `echo "$TOK"; echo "P=$HTTPS_PROXY"`)
	same(t, "direct flag", []any{code, out, errOut}, []any{0, "[key App]\nP=\n", ""})

	// Existing HTTPS_PROXY triggers direct: true and prints a note on stderr
	out, errOut, code = runCmd([]string{"HTTPS_PROXY=http://127.0.0.1:9999"}, "run", "App", "--", "sh", "-c", `echo "$TOK"`)
	same(t, "existing proxy direct", []any{code, out}, []any{0, "[key App]\n"})
	has(t, "existing proxy stderr", errOut, "direct")

	// --direct with no key name is usage error
	_, _, code = runCmd(nil, "run", "--direct", "--", "true")
	same(t, "direct missing name", code, 2)

	mu.Lock()
	defer mu.Unlock()
	same(t, "normal ask has no direct", isTruthy(asks[0]["direct"]), false)
	same(t, "direct flag ask", isTruthy(asks[len(asks)-2]["direct"]), true)
	same(t, "env proxy ask", isTruthy(asks[len(asks)-1]["direct"]), true)

	left, _ := os.ReadDir(keyFilesDir())
	same(t, "no file stays after proxy runs", len(left), 0)
}
