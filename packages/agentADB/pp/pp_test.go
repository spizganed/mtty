package pp

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
)

// phone is a fake adb server with a fake phone behind it.
type phone struct {
	sync.Mutex
	shells []string
	steps  []request
	files  []string
	answer func(q request) string // "" closes the connection with no answer
	socket string                 // the socket that a server listens on
}

func newPhone(t *testing.T, display string) *phone {
	t.Helper()
	p := &phone{socket: "ppserve-old", answer: func(request) string { return `{"code":0}` }}
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	_, port, _ := net.SplitHostPort(l.Addr().String())
	out := t.TempDir()
	os.WriteFile(filepath.Join(out, "serve2"), []byte(p.socket), 0o600)
	for k, v := range map[string]string{"ANDROID_ADB_SERVER_ADDRESS": "127.0.0.1", "ANDROID_ADB_SERVER_PORT": port, "ANDROID_SERIAL": "fake",
		"PP_OUT": out, "PP_PKG": "com.example.app", "PP_DISPLAY": "", "PP_HOME": "", "PP_WAIT": "", "PP_SESSION": "test", "PATH": ""} {
		t.Setenv(k, v)
	}
	if display != "" {
		for _, f := range []string{"display", "display.want"} {
			os.WriteFile(filepath.Join(out, f), []byte(display), 0o600)
		}
	}
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go p.serve(c)
		}
	}()
	return p
}

func (p *phone) serve(c net.Conn) {
	defer c.Close()
	ask := func() string { s, _ := adbText(c); return s }
	if to := ask(); to != "host:transport:fake" {
		fmt.Fprintf(c, "FAIL%04x%s", 2, "no")
		return
	}
	io.WriteString(c, "OKAY")
	service := ask()
	p.Lock()
	defer p.Unlock()
	kind, rest, _ := strings.Cut(service, ":")
	switch kind {
	case "localabstract":
		if rest != p.socket {
			io.WriteString(c, "FAIL0006closed")
			return
		}
		io.WriteString(c, "OKAY")
		line, _ := bufio.NewReader(c).ReadString('\n')
		var q request
		json.Unmarshal([]byte(line), &q)
		p.steps = append(p.steps, q)
		io.WriteString(c, p.answer(q))
	case "shell,v2,raw":
		io.WriteString(c, "OKAY")
		p.shells = append(p.shells, rest)
		out := ""
		switch {
		case strings.Contains(rest, "app_process / PpServe"):
			p.socket = "ppserve-new"
			out = p.socket
		case strings.HasPrefix(rest, "cat /data/local/tmp/ppserve.name"):
			out = p.socket
		case strings.HasPrefix(rest, "settings get"):
			out = "0"
		}
		c.Write(append(binary.LittleEndian.AppendUint32([]byte{1}, uint32(len(out))), out...))
		c.Write([]byte{3, 1, 0, 0, 0, 0})
	case "sync":
		io.WriteString(c, "OKAY")
		head := make([]byte, 8)
		size := 0
		for {
			io.ReadFull(c, head)
			n := int64(binary.LittleEndian.Uint32(head[4:]))
			if string(head[:4]) == "DONE" {
				break
			}
			b, _ := io.ReadAll(io.LimitReader(c, n))
			if string(head[:4]) == "SEND" {
				p.files = append(p.files, string(b))
			} else {
				size += len(b)
			}
		}
		p.files = append(p.files, fmt.Sprint(size))
		io.WriteString(c, "OKAY\x00\x00\x00\x00")
	}
}

func (p *phone) pp(args ...string) (int, string) {
	var out bytes.Buffer
	a := &app{in: strings.NewReader(""), stdout: &out, err: &out, out: os.Getenv("PP_OUT"), tag: "test"}
	return a.step(args), out.String()
}

func (p *phone) ops() (ops []string) {
	for _, q := range p.steps {
		ops = append(ops, q.Op)
	}
	return ops
}

// Every input names the app and the display, and the refusal of the phone is the exit code of pp.
func TestRefusals(t *testing.T) {
	for _, code := range []int{10, 11, 12} {
		p := newPhone(t, "77")
		p.answer = func(request) string { return fmt.Sprintf(`{"code":%d,"err":"pp: no"}`, code) }
		for _, args := range [][]string{{"tap", "A"}, {"hold", "A"}, {"tapxy", "1", "2"}, {"swipe", "1", "2", "3", "4"}, {"scroll", "down"},
			{"fling", "up"}, {"key", "back"}, {"type", "x"}, {"find", "A"}, {"open"}, {"shot"}, {"audit"}, {"xy", "A"}} {
			p.steps, p.shells = nil, nil
			got, out := p.pp(args...)
			if got != code || len(p.steps) != 1 || p.steps[0].Pkg != "com.example.app" || p.steps[0].Display != 77 {
				t.Errorf("%v: exit %d, steps %+v, %s", args, got, p.steps, out)
			}
			for _, s := range p.shells {
				if strings.Contains(s, "input ") || strings.Contains(s, "screencap") || strings.Contains(s, "am ") {
					t.Errorf("%v ran %s", args, s)
				}
			}
		}
	}
}

// A display of this session that is gone never means the phone screen.
func TestLostDisplay(t *testing.T) {
	p := newPhone(t, "77")
	os.Remove(filepath.Join(os.Getenv("PP_OUT"), "display"))
	for _, args := range [][]string{{"tap", "A"}, {"key", "back"}, {"texts"}, {"open"}, {"shot"}, {"front"}, {"display", "sleep"}} {
		if code, out := p.pp(args...); code != 12 || len(p.steps) != 0 {
			t.Errorf("%v: exit %d, %v, %s", args, code, p.ops(), out)
		}
	}
	// Sleep for an id that is gone would put the whole phone to sleep.
	t.Setenv("PP_DISPLAY", "78")
	if code, _ := p.pp("display", "sleep"); code != 12 || strings.Contains(strings.Join(p.shells, "\n"), "power sleep") {
		t.Errorf("sleep: exit %d, %q", code, p.shells)
	}
}

// An input that may have run is never sent again.
func TestNoSecondInput(t *testing.T) {
	p := newPhone(t, "77")
	p.answer = func(request) string { return "" }
	if code, out := p.pp("tap", "A"); code != 1 || !strings.Contains(out, "may be done") || !slices.Equal(p.ops(), []string{"tap"}) {
		t.Errorf("exit %d, %v, %s", code, p.ops(), out)
	}
}

// A server of another version does nothing: it ends, and this version starts.
func TestNewServer(t *testing.T) {
	p := newPhone(t, "77")
	p.answer = func(q request) string {
		if p.socket == "ppserve-old" {
			return `{"code":0,"version":"other"}`
		}
		return `{"code":0,"before":["A"],"after":["B"]}`
	}
	code, out := p.pp("tap", "A")
	if code != 0 || out != "ok tap \"A\": + \"B\" (-1)\n" || !slices.Equal(p.ops(), []string{"tap", "quit", "tap"}) {
		t.Errorf("exit %d, %v, %s", code, p.ops(), out)
	}
	if len(p.files) != 2 || p.files[1] != fmt.Sprint(len(serverJar)) {
		t.Errorf("pushed %v", p.files)
	}
	for _, s := range p.shells {
		if strings.Contains(s, "app_process") && strings.Contains(s, "ppserve-old ") {
			t.Errorf("the name of the socket is in the command line: %s", s)
		}
	}
}

func TestRun(t *testing.T) {
	p := newPhone(t, "77")
	p.answer = func(q request) string {
		if q.Label == "Gone" {
			return `{"code":2,"err":"pp: no node: Gone","xml":"<node text=\"Hello\" package=\"com.example.app\"></node>"}`
		}
		return `{"code":0,"before":[],"after":["B"]}`
	}
	run := func(text string) (int, string) {
		p.steps = nil
		f := filepath.Join(t.TempDir(), "steps")
		os.WriteFile(f, []byte(text), 0o600)
		return p.pp("run", f)
	}
	code, out := run("tap A\ntry tap Gone # not always there\n\n# all\npp key back\n")
	if code != 0 || out != "pp: no node: Gone\npp run: line 2 failed, going on: try tap Gone # not always there\nok key back: + \"B\"\npp run: 3 steps ok\n" ||
		!slices.Equal(p.ops(), []string{"tap", "tap", "key"}) {
		t.Errorf("exit %d, %v, %s", code, p.ops(), out)
	}
	code, out = run("tap A\ntap Gone\ntap B")
	if code != 2 || !strings.HasSuffix(out, "the screen shows:\nHello\npp run: stopped at line 2 (exit 2): tap Gone\n") || !slices.Equal(p.ops(), []string{"tap", "tap"}) {
		t.Errorf("exit %d, %v, %s", code, p.ops(), out)
	}
	if code, out = run("tap A\nsettle B"); code != 1 || len(p.steps) != 0 {
		t.Errorf("exit %d, %v, %s", code, p.ops(), out)
	}
	run(`expect "x"`)
	if len(p.steps) != 1 || p.steps[0].Op != "wait" || p.steps[0].Wait != 0 {
		t.Errorf("%+v", p.steps)
	}
}

func TestNumbers(t *testing.T) {
	p := newPhone(t, "77")
	xml, _ := json.Marshal(fixture(t, "list.xml"))
	p.answer = func(q request) string {
		if q.Op == "dump" {
			return fmt.Sprintf(`{"code":0,"w":1080,"h":2400,"dpi":160,"xml":%s}`, xml)
		}
		return `{"code":0}`
	}
	if code, out := p.pp("tap", "@4"); code != 2 {
		t.Errorf("before ui: %d %s", code, out)
	}
	if code, out := p.pp("ui", "icon"); code != 0 || out != "@4 icon (no label) 60x60\n@6 icon (no label) 120x100\n" {
		t.Errorf("ui: %d %s", code, out)
	}
	p.pp("tap", "@4")
	if q := p.steps[len(p.steps)-1]; q.At == nil || q.At.Box != [4]int{10, 900, 70, 960} || q.At.Class != "android.widget.ImageButton" || q.Label != "" {
		t.Errorf("%+v", q)
	}
	t.Setenv("PP_DISPLAY", "78")
	if code, _ := p.pp("tap", "@4"); code != 2 {
		t.Errorf("another display: %d", code)
	}
	if code, _ := p.pp("tap", "@99"); code != 2 {
		t.Errorf("no such number: %d", code)
	}
}

func TestOpenGuards(t *testing.T) {
	inside := []string{"HOME=/root", "TMPDIR=/data/user/0/com.example.app/files/tmp"}
	for _, c := range []struct {
		env     []string
		pkg     string
		restart bool
		args    []string
		ok      bool
	}{
		{inside, "com.example.app", true, nil, false},
		{inside, "com.example.app", false, []string{"-S"}, false},
		{inside, "com.example.app", false, nil, true},
		{inside, "com.example.app.dev", true, nil, true},
		{inside, "com.example", true, nil, true},
		{[]string{"PATH=/bin:/data/data/com.example.app:/x"}, "com.example.app", true, nil, false},
		{[]string{"X=/data/data/com.example.app"}, "com.example.app", true, nil, false},
		{[]string{"X=/data/data/comXexample.app/"}, "com.example.app", true, nil, true},
		{nil, "com.example.app", false, []string{"--display", "0"}, false},
		{nil, "com.example.app", false, []string{"-n", "com.other/.Main"}, false},
		{nil, "com.example.app", false, []string{"-n", "com.example.app/.Main", "--es", "k", "v"}, true},
	} {
		if got := checkOpen(c.env, c.pkg, c.restart, c.args); (got == "") != c.ok {
			t.Errorf("%+v: %q", c, got)
		}
	}
}

func TestSplit(t *testing.T) {
	text := `tap "Open menu"  2
type 'it is "x" \n' # comment
type "a \"b\" \\ \n $x" ''
pp wait --gone Zażółć\ gęślą
   # only a comment
try tap "A"'b'c
`
	steps, err := readSteps(text)
	if err != nil {
		t.Fatal(err)
	}
	var got strings.Builder
	for _, s := range steps {
		args := s.args
		if s.soft {
			args = append([]string{"try"}, args...)
		}
		for _, f := range append([]string{fmt.Sprint(s.line), fmt.Sprint(len(args)), s.text}, args...) {
			got.WriteString(f + "\x00")
		}
	}
	if want := saved(t, "steps"); got.String() != want {
		t.Errorf("%q\nwant\n%q", got.String(), want)
	}
	for _, bad := range []string{`tap "a`, `tap a\`, "launchx", "display off", ""} {
		if _, err := readSteps(bad); err == nil {
			t.Errorf("no error: %q", bad)
		}
	}
	// As in a shell: a # inside a word is part of it.
	if w, _ := split("open -d https://x.y/#top"); len(w) != 3 || w[2] != "https://x.y/#top" {
		t.Errorf("%q", w)
	}
}

func TestNames(t *testing.T) {
	newPhone(t, "")
	p := &phone{}
	for name, say := range map[string]string{"settle": "stands still", "states": "pp shot", "motion": "pp perf", "foo": "Commands: open"} {
		if code, out := p.pp(name); code != 1 || !strings.Contains(out, say) || strings.Count(out, "\n") != 1 {
			t.Errorf("%s: %d %s", name, code, out)
		}
	}
	if code, out := p.pp("display", "overlay"); code != 1 || !strings.Contains(out, "hidden|locked|off") {
		t.Error(code, out)
	}
	t.Setenv("PP_PKG", "")
	if code, out := p.pp("texts"); code != 1 || !strings.Contains(out, "pp use") {
		t.Error(code, out)
	}
	if code, _ := p.pp("use", "a.b; rm x"); code != 1 {
		t.Error("use took a bad id")
	}
	p.pp("use", "com.example.two")
	a := &app{out: os.Getenv("PP_OUT")}
	if a.needPkg(); a.pkg != "com.example.two" {
		t.Error(a.pkg)
	}
}

func TestInitDocs(t *testing.T) {
	if n := strings.Count(docBlock, "\n"); n > 5 {
		t.Errorf("%d lines", n)
	}
	once := docWith("# Rules\n")
	if once != "# Rules\n\n"+docBlock || docWith(once) != once || docWith("a\n"+docBlock+"b\n") != "a\n"+docBlock+"b\n" {
		t.Errorf("%q", once)
	}
}

func TestHelpOfACommandRunsNothing(t *testing.T) {
	t.Chdir(t.TempDir())
	for _, cmd := range []string{"init", "audit", "display", "tap", "run", "scroll"} {
		var out bytes.Buffer
		a := &app{in: strings.NewReader(""), stdout: &out, err: &out, out: t.TempDir()}
		if code := a.step([]string{cmd, "--help"}); code != 0 || !strings.HasPrefix(out.String(), "pp drives one Android app") {
			t.Errorf("%s --help: exit %d, %q", cmd, code, cut(out.String(), 80))
		}
	}
	if _, err := os.Stat("AGENTS.md"); err == nil {
		t.Error("init --help wrote a file")
	}
}
