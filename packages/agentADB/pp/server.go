package pp

import (
	"crypto/sha256"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// The phone parts: server/build.sh makes both from the Java files beside it.
//
//go:embed ppserve.jar
var serverJar []byte

//go:embed locked.dex
var lockedDex []byte

const phoneDir = "/data/local/tmp/"

func hash(data []byte) string { return fmt.Sprintf("%x", sha256.Sum256(data))[:12] }

// request is one step for the phone server (server/PpServe.java).
type request struct {
	V        string   `json:"v"`
	Op       string   `json:"op"`
	Pkg      string   `json:"pkg"`
	Display  int      `json:"display"`
	Home     bool     `json:"home,omitempty"`
	Overlays []string `json:"overlays,omitempty"`
	Label    string   `json:"label,omitempty"`
	At       *control `json:"at,omitempty"`  // the control of an @number
	Ref      string   `json:"ref,omitempty"` // that @number
	N        int      `json:"n,omitempty"`
	Wait     int      `json:"wait"` // ms
	Gone     bool     `json:"gone,omitempty"`
	All      bool     `json:"all,omitempty"`
	Need     bool     `json:"need,omitempty"`
	Wake     bool     `json:"wake,omitempty"`
	Change   bool     `json:"change,omitempty"` // answer with the labels before and after
	Restart  bool     `json:"restart,omitempty"`
	Key      string   `json:"key,omitempty"`
	Text     string   `json:"text,omitempty"`
	From     int      `json:"from,omitempty"` // percent of the height
	To       int      `json:"to,omitempty"`
	Ms       int      `json:"ms,omitempty"`
	Args     []any    `json:"args,omitempty"`
}

type answer struct {
	Version       string
	Code          int
	Err           string
	Notes         []string
	XML           string
	W, H, Dpi     int
	Box           []int
	Before, After []string
}

var errNoServer = errors.New("no server")

// ask sends one request over the socket with this name. errNoServer: it did not reach a server that takes it.
func (a *app) ask(name string, q request) (*answer, error) {
	if name == "" {
		return nil, errNoServer
	}
	c, err := a.openService("localabstract:" + name)
	if err != nil {
		if _, refused := err.(adbError); refused {
			return nil, errNoServer
		}
		return nil, err
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(time.Duration(q.Wait)*time.Millisecond + 60*time.Second))
	line, _ := json.Marshal(q)
	if _, err := c.Write(append(line, '\n')); err != nil {
		return nil, err
	}
	data, err := io.ReadAll(c)
	r := &answer{}
	if err != nil || json.Unmarshal(data, r) != nil {
		return nil, errors.New("pp: the phone server gave no answer. The step may be done: look with pp texts.")
	}
	if r.Version != "" { // another version, or it is ending: it did nothing
		return nil, errNoServer
	}
	return r, nil
}

// do sends a step of the app, and starts the server when none answers. It ends the step on an exit code of the phone.
func (a *app) do(q request) *answer {
	q.V, q.Pkg = hash(serverJar), a.pkg
	q.Display = a.displayID()
	a.checkScreen(q)
	q.Home = os.Getenv("PP_HOME") == "1"
	if os.Getenv("PP_OVERLAYS") != "0" {
		q.Overlays = strings.Fields(envOr("PP_OVERLAY_PKGS", "com.sec.android.desktopmode.uiservice com.samsung.android.desktopsystemui com.sec.android.app.desktoplauncher com.samsung.android.app.dexonboarding com.samsung.android.dex"))
	}
	file := filepath.Join(a.out, "serve2")
	if a.sock == "" {
		b, _ := os.ReadFile(file)
		a.sock = strings.TrimSpace(string(b))
	}
	r, err := a.ask(a.sock, q)
	if err == errNoServer {
		a.sock = a.startServer(a.sock, q.V)
		os.WriteFile(file, []byte(a.sock), 0o600)
		if r, err = a.ask(a.sock, q); err == errNoServer {
			err = errors.New("pp: the phone server does not answer")
		}
	}
	if err != nil {
		panic(fail{1, err.Error()})
	}
	for _, n := range r.Notes {
		fmt.Fprintln(a.err, n)
	}
	if r.Code != 0 && r.Err != "" {
		fmt.Fprintln(a.err, r.Err)
		a.showScreen(r.XML, q)
		panic(fail{r.Code, ""})
	}
	return r
}

// startServer gives the name of the socket of a server of this version. Another session can have started it.
func (a *app) startServer(tried, version string) string {
	const file = phoneDir + "ppserve.name"
	old := a.sh("cat " + file + " 2>/dev/null")
	if old != "" {
		if old != tried {
			if _, err := a.ask(old, request{V: version, Op: "ping"}); err == nil {
				return old
			}
		}
		a.ask(old, request{V: version, Op: "quit"})
	}
	jar := a.install(serverJar, "ppserve", ".jar")
	// setsid and </dev/null: the server must hold no stream of this shell. It writes a new name when it is ready.
	start := "umask 077; export ANDROID_DATA=" + phoneDir + "; CLASSPATH=" + jar + " setsid nohup app_process / PpServe " + version + " 600 > " + phoneDir + "ppserve.log 2>&1 < /dev/null &\n" +
		"i=0; while [ $i -lt 150 ]; do n=$(cat " + file + " 2>/dev/null); [ -n \"$n\" ] && [ \"$n\" != " + quote(old) + " ] && echo \"$n\" && exit 0; grep -q 'another server' " + phoneDir + "ppserve.log && break; i=$((i+1)); sleep 0.1; done; cat " + phoneDir + "ppserve.log; exit 1"
	out, _, code, err := a.shell(start)
	if err == nil && code != 0 {
		// One that hangs answers nothing and still holds the lock: end it, and try once more.
		a.sh("pkill -9 -f '^app_process / [P]pServe '; rm -f " + file)
		out, _, code, err = a.shell(start)
	}
	if err != nil {
		panic(fail{1, err.Error()})
	}
	if code != 0 {
		panic(fail{1, "pp: the phone server did not start: " + strings.TrimSpace(out)})
	}
	return strings.TrimSpace(out)
}

// install puts a file of this build on the phone, under a name with its hash. A running process keeps its own file.
func (a *app) install(data []byte, name, ext string) string {
	path := phoneDir + name + "-" + hash(data) + ext
	if a.sh("[ -s "+path+" ] && echo yes") == "yes" {
		return path
	}
	part := fmt.Sprintf("%s.%d", path, os.Getpid())
	if err := a.push(data, part); err != nil {
		panic(fail{1, "pp: could not copy a file to the phone: " + err.Error()})
	}
	a.sh("rm -f " + phoneDir + name + "-*" + ext + "; chmod 400 " + part + "; mv " + part + " " + path)
	return path
}
