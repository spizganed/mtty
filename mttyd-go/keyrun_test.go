package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"math/rand"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

func TestKeyMask(t *testing.T) {
	value := `s"k/` + `läng <&> 'x+y' ~end`
	mask := keyMask{}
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
	short := keyMask{}
	short.secret("abc12", "S")
	same(t, "a short value stays", len(short), 0)

	// Any other bytes pass as they are.
	random := make([]byte, 300000)
	rand.New(rand.NewSource(1)).Read(random)
	same(t, "binary", run(4096, string(random)) == string(random), true)

	// Two values, one the start of the other.
	two := keyMask{}
	two.secret("abcdefgh", "A")
	two.secret("abcdefghijkl", "B")
	var out bytes.Buffer
	m := newMaskWriter(&out, two)
	_, _ = m.Write([]byte("abcdefgh"))
	_, _ = m.Write([]byte("ijkl abcdefgh."))
	m.flush(true)
	same(t, "the longer one", out.String(), "[key B] [key A].")

	// A file: also its lines, and its private key out of the JSON.
	file := keyMask{}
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
