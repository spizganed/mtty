// Package pp drives one Android app over adb, on a phone that a person also uses. It reads the screen as text and sends input
// only while the app is on top. The phone side (server/PpServe.java) makes that check in the same request as the input.
package pp

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"image"
	"image/draw"
	"image/png"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Version is the version that pp version prints. The program that holds pp sets it.
var Version = "dev"

// fail ends a command: the exit code and the message.
type fail struct {
	code int
	text string
}

type app struct {
	pkg, out, tag string
	in            io.Reader
	stdout, err   io.Writer
	sock          string // the socket of the phone server
	recovered     bool   // one try to get the device back
	acted         bool   // a command ran that can change something: look at the rotation at the end
	quiet         bool   // a step of a run that is not the last one: no change line
	soft          bool   // a try step: no screen when it fails
}

const commands = "open tap hold type key wait find scroll fling swipe tapxy texts ui shot run front use display locked audit xy compare log perf init version"

const help = `pp drives one Android app. It acts only while that app is on top. Steps print what changed on the screen.
  pp use <app id>             the app under test (or set PP_PKG)
  pp display hidden --open    start the app on its own hidden display. End with: pp display off (the app goes on)
  pp tap "label" [n] | @3     tap by text or description; @3 is a number of pp ui
  pp type "text"              into the field with the focus
  pp key back|enter|del       scroll down|up, find "label" and hold "label" work the same way
  pp texts [pattern]          the texts on the screen
  pp ui [pattern]             numbered controls, also those with no label
  pp shot [--crop "label"]    a picture, only when text is not enough
Send known steps in one call. It stops at the first failure and shows the screen:
  pp run <<'EOF'
  tap "Settings"
  try tap "Not now"
  wait "Theme" 10
  EOF
tap and open wait: never write sleep.
Exit codes: 0 ok, 1 error, 2 no such label, 3 timeout, 4 no display, 10 the app is not in front, 11 the phone is locked, 12 the display is gone, 13 the user does not allow it: ask them, do not work around it.
pp help <command> says more. All commands: ` + commands

// moved names what replaces a command of the bash pp or a name that agents guess.
var moved = map[string]string{
	"settle": "tap waits until the label stands still", "states": "use pp shot", "motion": "use pp perf",
	"current": "use pp front", "wake": "use pp display wake", "sleep": "use pp wait, or sleep inside pp run", "expect": "use pp wait \"text\" 0",
}

func envOr(name, other string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return other
}

// Main runs one pp command and gives its exit code.
func Main(args []string) int {
	a := &app{in: os.Stdin, stdout: os.Stdout, err: os.Stderr, tag: envOr("PP_SESSION", os.Getenv("MTTY_SESSION"))}
	// One state folder for each session: two agents never share a display or its files.
	folder := "pp"
	if a.tag != "" {
		folder += "-" + a.tag
	}
	a.out = envOr("PP_OUT", filepath.Join(os.TempDir(), folder))
	if len(args) == 0 {
		fmt.Fprintln(a.stdout, help)
		return 1
	}
	if err := os.MkdirAll(a.out, 0o700); err != nil {
		fmt.Fprintln(a.err, "pp:", err)
		return 1
	}
	code := a.step(args)
	if a.acted {
		code = max(code, a.try(func() { a.guardRotation(args[0]) }))
	}
	return code
}

// try runs f and gives the exit code of its failure.
func (a *app) try(f func()) (code int) {
	defer func() {
		if r := recover(); r != nil {
			stop, ours := r.(fail)
			if !ours {
				panic(r)
			}
			if stop.text != "" {
				fmt.Fprintln(a.err, stop.text)
			}
			code = stop.code
		}
	}()
	f()
	return 0
}

func (a *app) step(args []string) int { return a.try(func() { a.command(args[0], args[1:]) }) }

func usage(text string) { panic(fail{1, "pp: " + text}) }

func at(args []string, i int) string {
	if i < len(args) {
		return args[i]
	}
	return ""
}

func number(s string, other int) int {
	if s == "" {
		return other
	}
	n, err := strconv.Atoi(s)
	if err != nil || n < 0 {
		usage("not a number: " + s)
	}
	return n
}

// millis reads a time in seconds.
func millis(s string, other float64) int {
	if s != "" {
		v, err := strconv.ParseFloat(s, 64)
		if err != nil || !(v >= 0 && v < 86400) {
			usage("not a time in seconds: " + s)
		}
		other = v
	}
	return int(other * 1000)
}

func pattern(s string) *regexp.Regexp {
	re, err := regexp.Compile("(?i)" + s)
	if err != nil {
		usage("not a pattern: " + s)
	}
	return re
}

var pkgRe = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$`)

// needPkg sets the app under test: PP_PKG, else the one of pp use.
func (a *app) needPkg() {
	if a.pkg = os.Getenv("PP_PKG"); a.pkg == "" {
		b, _ := os.ReadFile(filepath.Join(a.out, "pkg"))
		a.pkg = strings.TrimSpace(string(b))
	}
	if a.pkg == "" {
		usage("no app is set. Run pp use <app id>, for example pp use com.example.app")
	}
	if !pkgRe.MatchString(a.pkg) {
		usage("not an app id: " + a.pkg)
	}
	a.checkApp(a.pkg)
}

func (a *app) state(name string) string {
	b, _ := os.ReadFile(filepath.Join(a.out, name))
	return strings.TrimSpace(string(b))
}

func (a *app) save(name, text string) {
	if err := os.WriteFile(filepath.Join(a.out, name), []byte(text+"\n"), 0o600); err != nil {
		usage(err.Error())
	}
}

func (a *app) forget(names ...string) {
	for _, n := range names {
		os.Remove(filepath.Join(a.out, n))
	}
}

// displayID is the display in use, 0 for the phone screen. A display that this session asked for and that is gone never
// means the phone screen: the phone server checks the id, and a missing id stops here.
func (a *app) displayID() int {
	id := envOr("PP_DISPLAY", a.state("display"))
	if id == "" {
		if _, err := os.Stat(filepath.Join(a.out, "display.want")); err == nil {
			panic(fail{12, "pp: the second display of this session is gone. Run pp display hidden again (or pp display off for the phone screen)."})
		}
		return 0
	}
	n, err := strconv.Atoi(id)
	if err != nil || n < 0 {
		panic(fail{12, "pp: not a display id: " + id})
	}
	return n
}

// showScreen prints what the screen shows after a step failed.
func (a *app) showScreen(xml string, q request) {
	if xml == "" || a.soft {
		return
	}
	if c := near(xml, a.pkg, q.Label); c != nil {
		fmt.Fprintln(a.err, "close: "+strings.Join(c, ", "))
	}
	fmt.Fprintln(a.err, "the screen shows:")
	for _, l := range textLines(xml, a.pkg, nil, false, 25) {
		fmt.Fprintln(a.err, l)
	}
}

// act sends a step that can change something, and prints what it changed.
func (a *app) act(q request, name string) {
	if a.state("rotation") == "" {
		if v := a.sh("settings get system accelerometer_rotation"); v == "0" || v == "1" {
			a.save("rotation", v)
		}
	}
	a.acted = true
	q.Change = !a.quiet
	r := a.do(q)
	if !a.quiet {
		fmt.Fprintf(a.stdout, "ok %s: %s\n", name, change(r.Before, r.After))
	}
}

// guardRotation puts auto-rotate back as it was at the first command: some phones turn it on during a test session.
func (a *app) guardRotation(command string) {
	want := a.state("rotation")
	now := a.sh("settings get system accelerometer_rotation")
	if want != "0" && want != "1" || now == want {
		return
	}
	a.sh("settings put system accelerometer_rotation " + want)
	if f, err := os.OpenFile(filepath.Join(a.out, "rotation.log"), os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600); err == nil {
		fmt.Fprintf(f, "%s after 'pp %s': auto-rotate %s -> %s (restored)\n", time.Now().Format("2006-01-02 15:04:05"), command, now, want)
		f.Close()
	}
}

// insideApp is true when this shell runs inside the app itself: its environment names the data folder of the app.
func insideApp(env []string, pkg string) bool {
	re := regexp.MustCompile(`/data/(data|user/[0-9]+)/` + regexp.QuoteMeta(pkg) + `(/|:|$)`)
	for _, e := range env {
		if re.MatchString(e) {
			return true
		}
	}
	return false
}

// checkOpen refuses what would end the session of the agent that asks, or start something else or somewhere else.
func checkOpen(env []string, pkg string, restart bool, args []string) string {
	for i, arg := range args {
		switch arg {
		case "-S":
			restart = true
		case "--display":
			return "open uses the display of this session: no --display"
		case "-n":
			if !strings.HasPrefix(at(args, i+1), pkg+"/") {
				return "open starts only " + pkg
			}
		}
	}
	if restart && insideApp(env, pkg) {
		return "this shell runs inside " + pkg + ": no restart"
	}
	return ""
}

type savedUI struct {
	Display  int
	Pkg      string
	Controls []control
}

var refRe = regexp.MustCompile(`^@\d+$`)

// target is the request for a label (the n-th), or for a number of pp ui.
func (a *app) target(op string, args []string) (request, string) {
	label := at(args, 0)
	if label == "" {
		usage(op + ` "label" [n], or ` + op + " @number")
	}
	if !refRe.MatchString(label) {
		q := request{Op: op, Label: label, N: number(at(args, 1), 1), Wait: millis(os.Getenv("PP_WAIT"), 5)}
		return q, op + ` "` + cut(oneLine(label), 60) + `"`
	}
	var s savedUI
	json.Unmarshal([]byte(a.state("ui.json")), &s)
	i, _ := strconv.Atoi(label[1:])
	if i < 1 || i > len(s.Controls) || s.Display != a.displayID() || s.Pkg != a.pkg {
		panic(fail{2, "pp: no " + label + " here. Run pp ui again."})
	}
	c := s.Controls[i-1]
	name := `"` + cut(oneLine(c.Label), 60) + `"`
	if c.Label == "" {
		name = "(no label)"
	}
	return request{Op: op, At: &c, Ref: label}, op + " " + label + " " + name
}

func (a *app) command(cmd string, args []string) {
	switch cmd {
	case "launch":
		cmd = "open"
	case "back":
		cmd, args = "key", []string{"back"}
	case "nodes", "dump":
		cmd = "texts"
	}
	// Help of one command never runs it. The text of type can be anything.
	if h := at(args, 0); len(args) == 1 && cmd != "type" && (h == "--help" || h == "-h") {
		cmd, args = "help", []string{cmd}
	}
	switch cmd {
	case "help", "-h", "--help":
		if more := helps[at(args, 0)]; more != "" {
			fmt.Fprintln(a.stdout, "pp "+more)
		} else {
			fmt.Fprintln(a.stdout, help)
		}
		return
	case "version":
		fmt.Fprintf(a.stdout, "pp %s (phone server %s)\n", Version, hash(serverJar))
		return
	case "use":
		if !pkgRe.MatchString(at(args, 0)) {
			usage("use <app id>, for example pp use com.example.app")
		}
		a.checkApp(args[0])
		a.save("pkg", args[0])
		return
	case "init":
		if Strict {
			fmt.Fprintln(a.stdout, "mtty tells its agents about pp by itself: nothing written")
			return
		}
		initDocs(a.stdout)
		return
	case "compare":
		if len(args) != 2 {
			usage("compare A.png B.png")
		}
		fmt.Fprintln(a.stdout, compare(loadPNG(args[0]), loadPNG(args[1])))
		return
	case "locked":
		if r := a.do(request{Op: "locked"}); r.Code != 0 {
			panic(fail{r.Code, ""})
		}
		return
	case "__hold":
		a.holdScrcpy(at(args, 0), at(args, 1))
		return
	}
	if instead, ok := moved[cmd]; ok {
		usage("no command " + cmd + ": " + instead)
	}
	if !strings.Contains(" "+commands+" go ", " "+cmd+" ") {
		usage("no command " + cmd + ". Commands: " + commands)
	}
	if cmd == "display" {
		a.display(at(args, 0), args[min(1, len(args)):])
		return
	}
	a.needPkg()
	switch cmd {
	case "run":
		a.run(at(args, 0))
	case "front":
		if r := a.do(request{Op: "front"}); r.Code != 0 {
			panic(fail{r.Code, ""})
		}
	case "open":
		a.open(args)
	case "tap", "hold":
		q, name := a.target(cmd, args)
		a.act(q, name)
	case "xy":
		q, _ := a.target(cmd, args)
		b := a.do(q).Box
		fmt.Fprintln(a.stdout, (b[0]+b[2])/2, (b[1]+b[3])/2)
	case "tapxy":
		if len(args) != 2 {
			usage("tapxy X Y")
		}
		x, y := number(args[0], 0), number(args[1], 0)
		a.act(request{Op: "swipe", Args: []any{x, y, x, y, 0}}, "tapxy "+args[0]+" "+args[1])
	case "swipe":
		if len(args) != 4 && len(args) != 5 {
			usage("swipe x1 y1 x2 y2 [ms]")
		}
		q := request{Op: "swipe"}
		for _, s := range args[:4] {
			q.Args = append(q.Args, number(s, 0))
		}
		ms := number(at(args, 4), 300)
		q.Args, q.Wait = append(q.Args, ms), ms
		a.act(q, "swipe "+strings.Join(args, " "))
	case "scroll", "fling":
		q := request{Op: "scroll", From: 70, To: 30, Ms: 300}
		if cmd == "fling" {
			q.From, q.To, q.Ms, q.N = 80, 25, 40, max(1, number(at(args, 1), 3))
		}
		switch at(args, 0) {
		case "down", "":
		case "up":
			q.From, q.To = q.To, q.From
		default:
			usage(cmd + " down|up")
		}
		q.Wait = q.N * 1000
		a.act(q, strings.TrimSpace(cmd+" "+at(args, 0)))
	case "find":
		label, n := at(args, 0), number(at(args, 1), 8)
		if label == "" {
			usage(`find "label" [screens]`)
		}
		a.act(request{Op: "find", Label: label, N: n, Wait: n * 2000}, `find "`+cut(oneLine(label), 60)+`"`)
	case "key":
		names := map[string]string{"enter": "66", "back": "4", "del": "67", "paste": "279"}
		k := at(args, 0)
		if k == "" {
			usage("key enter|back|del|paste, or an Android key name or number")
		}
		code := names[k]
		if code == "" {
			code = strings.ToUpper(k)
		}
		a.act(request{Op: "key", Key: code}, "key "+k)
	case "type":
		if at(args, 0) == "" {
			usage(`type "text"`)
		}
		a.act(request{Op: "type", Text: args[0]}, "type")
	case "wait":
		q := request{Op: "wait"}
		if at(args, 0) == "--gone" {
			q.Gone, args = true, args[1:]
		}
		if q.Label = at(args, 0); q.Label == "" {
			usage(`wait [--gone] "text" [seconds]`)
		}
		q.Wait = millis(at(args, 1), 20)
		a.do(q)
	case "go":
		if len(args) < 2 {
			usage(`go "label" "text" [seconds]`)
		}
		quiet := a.quiet
		a.quiet = true
		a.command("tap", args[:1])
		a.quiet = quiet
		a.command("wait", args[1:])
		if !quiet {
			fmt.Fprintf(a.stdout, "ok go: \"%s\" shows\n", cut(oneLine(args[1]), 60))
		}
	case "texts":
		q, most := request{Op: "dump"}, 50
		if at(args, 0) == "--all" {
			q.All, most, args = true, 0, args[1:]
		}
		re := pattern(at(args, 0))
		for _, l := range textLines(a.do(q).XML, a.pkg, re, q.All, most) {
			fmt.Fprintln(a.stdout, l)
		}
	case "ui":
		a.ui(pattern(at(args, 0)))
	case "audit":
		r := a.do(request{Op: "dump", Need: true})
		fmt.Fprintln(a.stdout, strings.Join(audit(r.XML, r.Dpi), "\n"))
	case "shot":
		a.shot(args)
	case "perf":
		a.perf(at(args, 0))
	case "log":
		a.log(at(args, 0), at(args, 1))
	}
}

func (a *app) open(args []string) {
	q := request{Op: "open", Wait: 25000}
	a.save("app", a.pkg) // mtty names it beside the live view
	name := "open"
	if at(args, 0) == "--restart" {
		q.Restart, args, name = true, args[1:], "open --restart"
	}
	if no := checkOpen(os.Environ(), a.pkg, q.Restart, args); no != "" {
		usage(no)
	}
	for _, s := range args {
		q.Args = append(q.Args, s)
	}
	a.act(q, name)
}

// ui prints numbered controls and keeps them for tap @number.
func (a *app) ui(re *regexp.Regexp) {
	r := a.do(request{Op: "dump"})
	list := controls(r.XML, a.pkg, r.W, r.H, r.Dpi)
	data, _ := json.Marshal(savedUI{a.displayID(), a.pkg, list})
	a.save("ui.json", string(data))
	shown, rest := 0, 0
	for i, c := range list {
		if !re.MatchString(c.show) {
			continue
		}
		if shown++; shown > 50 {
			rest++
			continue
		}
		fmt.Fprintf(a.stdout, "@%d %s\n", i+1, c.show)
	}
	if rest > 0 {
		fmt.Fprintf(a.stdout, "+%d more: pp ui <pattern>\n", rest)
	}
}

func (a *app) shot(args []string) {
	full, crop, path := false, "", ""
	for ; len(args) > 0; args = args[1:] {
		switch {
		case args[0] == "--full":
			full = true
		case args[0] == "--crop" && len(args) > 1:
			crop, args = args[1], args[1:]
		case strings.HasPrefix(args[0], "--") || path != "":
			usage(`shot [--full] [--crop "label"|x1,y1,x2,y2] [file]`)
		default:
			path = args[0]
		}
	}
	if path == "" {
		path = filepath.Join(a.out, "shot.png")
	}
	r := a.do(request{Op: "front", Need: true, Wake: true})
	area := image.Rect(0, 0, r.W, r.H)
	if crop != "" {
		var b [4]int
		if n, _ := fmt.Sscanf(crop, "%d,%d,%d,%d", &b[0], &b[1], &b[2], &b[3]); n != 4 {
			q, _ := a.target("xy", []string{crop})
			copy(b[:], a.do(q).Box)
		}
		if area = area.Intersect(image.Rect(b[0], b[1], b[2], b[3])); area.Empty() {
			usage("nothing to crop at " + crop)
		}
	}
	cmd := "screencap -p"
	if id := a.displayID(); id != 0 {
		sf := a.surface()
		if sf == "" || a.state("display") != strconv.Itoa(id) {
			usage("no picture of display " + strconv.Itoa(id) + ": this session did not start it")
		}
		cmd = "screencap -d " + quote(sf) + " -p"
	}
	data, err := a.execOut(cmd)
	if err != nil {
		usage(err.Error())
	}
	m, err := png.Decode(strings.NewReader(string(data)))
	if err != nil {
		usage("the phone gave no picture: " + cut(oneLine(string(data)), 200))
	}
	picture := image.NewRGBA(image.Rect(0, 0, area.Dx(), area.Dy()))
	draw.Draw(picture, picture.Rect, m, area.Min, draw.Src)
	if !full {
		picture = shrink(picture, 720)
	}
	f, err := os.Create(path)
	if err == nil {
		enc := png.Encoder{CompressionLevel: png.BestSpeed}
		if err = enc.Encode(f, picture); err == nil {
			err = f.Close()
		}
	}
	if err != nil {
		usage(err.Error())
	}
	sum := fmt.Sprintf("%v %x", picture.Rect, sha256.Sum256(picture.Pix))
	if a.state("shot.sum") == sum {
		fmt.Fprintln(a.stdout, "unchanged: "+path)
		return
	}
	a.save("shot.sum", sum)
	fmt.Fprintln(a.stdout, path)
	if scale := float64(area.Dx()) / float64(picture.Rect.Dx()); scale != 1 || area.Min != (image.Point{}) {
		fmt.Fprintf(a.err, "for tapxy: x = %d + %.3g * px, y = %d + %.3g * py\n", area.Min.X, scale, area.Min.Y, scale)
	}
}

var frameRe = regexp.MustCompile(`^(Total frames rendered|Janky frames|[0-9]+th percentile|Number (Slow|Missed|High|Frame deadline))`)

func (a *app) perf(what string) {
	switch what {
	case "start":
		// A small log buffer holds only seconds: 8 MB until the next phone start.
		a.save("perf.since", a.sh("dumpsys gfxinfo "+a.pkg+" reset >/dev/null; logcat -b main -G 8M >/dev/null 2>&1; date '+%m-%d %H:%M:%S.000'"))
		fmt.Fprintln(a.stdout, "pp: frame stats reset")
	case "", "show":
		n := 0
		for l := range strings.Lines(a.sh("dumpsys gfxinfo " + a.pkg)) {
			if frameRe.MatchString(l) && n < 14 {
				fmt.Fprintln(a.stdout, strings.TrimSpace(l))
				n++
			}
		}
		if pid := a.sh("pidof " + a.pkg); pid != "" {
			a.logLines("-v brief "+since(a.state("perf.since"))+"--pid="+quote(pid)+" -s 'Perf:*'", nil, 40)
		}
	default:
		usage("perf start|show")
	}
}

func since(t string) string {
	if t == "" {
		return ""
	}
	return "-T " + quote(t) + " "
}

// log shows the log lines of the app since start, a crash too.
func (a *app) log(what, filter string) {
	switch what {
	case "start":
		a.save("log.since", a.sh("logcat -b main,crash -G 8M >/dev/null 2>&1; date '+%m-%d %H:%M:%S.000'"))
		fmt.Fprintln(a.stdout, "pp: log from now")
	case "show":
		re := pattern(filter)
		m := regexp.MustCompile(`(?m)^package:` + regexp.QuoteMeta(a.pkg) + ` uid:(\d+)`).FindStringSubmatch(a.sh("cmd package list packages -U " + a.pkg))
		if m == nil {
			usage("no app " + a.pkg + " on the phone")
		}
		// All processes of the app, also one that crashed. Android 11 and older cannot filter by uid: the process that runs now.
		who := "--uid=" + m[1]
		if v, _ := strconv.Atoi(a.sh("getprop ro.build.version.sdk")); v < 31 {
			who = "--pid=" + quote(a.sh("pidof "+a.pkg))
		}
		a.logLines("-b main,crash -v time "+since(a.state("log.since"))+who, re, 60)
	default:
		usage("log start|show [pattern]")
	}
}

func (a *app) logLines(args string, re *regexp.Regexp, most int) {
	out, bad, code, err := a.shell("logcat -d " + args)
	if err != nil || code != 0 {
		usage("logcat failed: " + strings.TrimSpace(bad))
	}
	var lines []string
	for l := range strings.Lines(out) {
		if l = strings.TrimSpace(l); l != "" && !strings.HasPrefix(l, "-----") && (re == nil || re.MatchString(l)) {
			lines = append(lines, cut(l, 300))
		}
	}
	if n := len(lines) - most; n > 0 {
		fmt.Fprintf(a.stdout, "+%d earlier lines\n", n)
		lines = lines[n:]
	}
	for _, l := range lines {
		fmt.Fprintln(a.stdout, l)
	}
}
