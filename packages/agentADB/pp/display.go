package pp

import (
	"crypto/sha256"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

var sizeRe = regexp.MustCompile(`^(\d+)x(\d+)/(\d+)$`)

// alive is true when the display in use exists.
func (a *app) alive(id int) bool {
	return strings.Contains(a.sh("cmd display get-displays"), fmt.Sprintf("Display id %d:", id))
}

func (a *app) display(what string, args []string) {
	switch what {
	case "hidden", "locked":
		size, open := "1080x2400/420", false
		for _, s := range args {
			switch {
			case s == "--open":
				open = true
			case sizeRe.MatchString(s):
				size = s
			default:
				usage("display " + what + " [--open] [1080x2400/420]")
			}
		}
		if open {
			a.needPkg()
		}
		if id := envOr("PP_DISPLAY", a.state("display")); id != "" && id != "0" && a.alive(number(id, 0)) {
			fmt.Fprintf(a.stdout, "display %s (already on)\n", id)
		} else {
			a.startDisplay(what, size)
		}
		a.noteOthers()
		if open {
			a.open(nil)
		}
	case "off":
		a.displayOff()
		fmt.Fprintln(a.stdout, "display off. The app goes on without a screen; adb shell am force-stop <app id> ends it.")
	case "sleep", "wake":
		id := a.displayID()
		if id == 0 {
			usage("no display is on")
		}
		if !a.alive(id) {
			panic(fail{12, fmt.Sprintf("pp: display %d is gone: nothing done (it would sleep the phone)", id)})
		}
		if what == "sleep" {
			a.sh(fmt.Sprintf("cmd power sleep --display-id %d >/dev/null 2>&1; : > %spp-asleep-%d", id, phoneDir, id))
		} else {
			a.sh(fmt.Sprintf("date +%%s > %spp-last-%d; rm -f %spp-asleep-%d; input -d %d keyevent KEYCODE_WAKEUP", phoneDir, id, phoneDir, id, id))
		}
	case "":
		if id := a.state("display"); id != "" {
			fmt.Fprintln(a.stdout, "display "+id+" is yours")
		} else {
			fmt.Fprintln(a.stdout, "no display of yours is on")
		}
		a.noteOthers()
	default:
		usage("display [hidden|locked|off|sleep|wake]")
	}
}

func (a *app) startDisplay(what, size string) {
	a.forget("display", "display.sf", "view")
	if sdk, _ := strconv.Atoi(a.sh("getprop ro.build.version.sdk")); what == "locked" || sdk >= 34 {
		code := a.try(func() { a.startLocked(size) })
		if code == 0 {
			return
		}
		if what == "locked" {
			panic(fail{code, ""})
		}
		fmt.Fprintln(a.err, "pp: the locked display failed; trying scrcpy-server")
	}
	a.startScrcpy(size)
}

// surface is the id that screencap wants for the display of this session.
func (a *app) surface() string {
	name := a.state("display.sf")
	if !strings.HasPrefix(name, "mtty-vd-") {
		return name // scrcpy: the id itself
	}
	for l := range strings.Lines(a.sh("dumpsys SurfaceFlinger --display-id")) {
		if m := sfIDRe.FindStringSubmatch(l); m != nil && m[2] == name {
			return m[1]
		}
	}
	return ""
}

// displayReady keeps the id of the display, and its name or its id in SurfaceFlinger.
func (a *app) displayReady(id, sf string) {
	a.save("display.sf", sf)
	a.save("display", id)
	a.save("display.want", "")
	fmt.Fprintln(a.stdout, "display "+id)
}

func (a *app) tagArg() string {
	if a.tag == "" {
		return "pp-tag-main"
	}
	return "pp-tag-" + a.tag
}

var (
	assocRe = regexp.MustCompile(`mId=(\d+)`)
	sfIDRe  = regexp.MustCompile(`^Display (\d+) .*displayName="([^"]+)"`)
	viewRe  = regexp.MustCompile(`(?m)^view (ppview-[0-9a-f]+)$`)
)

// startLocked makes the display of a virtual device (server/LockedDisplay.java). It has its own display group and power
// group, so it goes on while the phone is locked. The virtual device needs a companion association of the shell.
func (a *app) startLocked(size string) {
	const mac = "02:00:00:70:70:6c"
	assoc := func() string {
		for l := range strings.Lines(a.sh("cmd companiondevice list 0")) {
			if low := strings.ToLower(l); strings.Contains(low, "com.android.shell") && strings.Contains(low, mac) {
				if m := assocRe.FindStringSubmatch(l); m != nil {
					return m[1]
				}
			}
		}
		return ""
	}
	id := assoc()
	if id == "" {
		a.sh("cmd companiondevice associate 0 com.android.shell " + mac + " android.app.role.COMPANION_DEVICE_APP_STREAMING")
		if id = assoc(); id == "" {
			panic(fail{4, "pp: could not make the companion association"})
		}
	}
	dex := a.install(lockedDex, "pp-locked", ".dex")
	// A name of its own: SurfaceFlinger, which takes the pictures, gives the display another id each time the live view opens or ends.
	name := "mtty-vd-" + strconv.FormatInt(time.Now().UnixNano(), 36)
	log := phoneDir + "pp-locked-" + strconv.FormatInt(time.Now().UnixNano(), 36) + ".log"
	m := sizeRe.FindStringSubmatch(size)
	// Flags in hexadecimal: public, own content only, touch, trusted, always unlocked, own focus, never takes the top focus.
	a.sh(fmt.Sprintf("umask 077; CLASSPATH=%s setsid nohup app_process / LockedDisplay %s %s %s %s 15449 %s %s > %s 2>&1 < /dev/null &", dex, id, m[1], m[2], m[3], name, quote(a.tagArg()), log))
	said := ""
	for end := time.Now().Add(30 * time.Second); time.Now().Before(end); time.Sleep(200 * time.Millisecond) {
		said = a.sh("cat " + log)
		m := regexp.MustCompile(`(?m)^display (\d+)`).FindStringSubmatch(said)
		if m == nil {
			if strings.Contains(said, "Exception") {
				break
			}
			continue
		}
		a.sh("rm -f " + log)
		if v := viewRe.FindStringSubmatch(said); v != nil {
			a.save("size", size)
			a.save("view", v[1])
			a.tellChat()
		}
		a.watchIdle(m[1])
		a.displayReady(m[1], name)
		return
	}
	a.killLocked()
	a.sh("rm -f " + log)
	panic(fail{4, "pp: the locked display did not start: " + cut(oneLine(said), 300)})
}

// watchIdle starts the watchdog on the phone: it sleeps the display after PP_IDLE seconds with no pp command, so the phone can
// doze. It ends when the display is gone: a sleep command for an id that is gone puts the whole phone to sleep.
func (a *app) watchIdle(id string) {
	idle := number(os.Getenv("PP_IDLE"), 60)
	if idle == 0 {
		return
	}
	loop := strings.NewReplacer("DIR/", phoneDir, "ID", id, "IDLE", strconv.Itoa(idle)).Replace(
		`echo $$ > DIR/pp-idle-ID.pid; while sleep 10; do cmd display get-displays | grep -q "Display id ID:" || exit 0; ` +
			`last=$(cat DIR/pp-last-ID 2>/dev/null || echo 0); now=$(date +%s); if [ $((now - last)) -gt IDLE ] && [ ! -e DIR/pp-asleep-ID ]; then ` +
			`cmd power sleep --display-id ID >/dev/null 2>&1; : > DIR/pp-asleep-ID; fi; done`)
	a.sh(fmt.Sprintf("umask 077; kill $(cat %[1]spp-idle-%[2]s.pid 2>/dev/null) 2>/dev/null; rm -f %[1]spp-asleep-%[2]s; date +%%s > %[1]spp-last-%[2]s; nohup sh -c %[3]s >/dev/null 2>&1 </dev/null &", phoneDir, id, quote(loop)))
}

// killLocked ends the display of this session only: other agents keep theirs, also one with a longer name.
func (a *app) killLocked() {
	a.sh("pkill -f " + quote("[L]ockedDisplay.*"+regexp.QuoteMeta(a.tagArg())+"$"))
}

func (a *app) displayOff() {
	for _, f := range []string{"hidden.pid", "locked.pid"} {
		if pid, _ := strconv.Atoi(a.state(f)); pid > 1 {
			if p, err := os.FindProcess(pid); err == nil {
				p.Kill()
			}
		}
	}
	a.killLocked()
	if id, _ := strconv.Atoi(a.state("display")); id > 0 {
		a.sh(fmt.Sprintf("kill $(cat %[1]spp-idle-%[2]d.pid 2>/dev/null) 2>/dev/null; rm -f %[1]spp-idle-%[2]d.pid %[1]spp-asleep-%[2]d %[1]spp-last-%[2]d", phoneDir, id))
	}
	a.forget("display", "display.sf", "display.want", "hidden.pid", "locked.pid", "ui.json", "view", "size")
}

// The hidden display of Android 13 and older: scrcpy-server holds it while its video and control sockets stay open.

func scrcpyJar() (string, string) {
	version := envOr("PP_SCRCPY_VERSION", "5.0.1")
	sum := os.Getenv("PP_SCRCPY_SHA256")
	if version == "5.0.1" {
		sum = "764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536"
	}
	if sum == "" {
		panic(fail{4, "pp: set PP_SCRCPY_SHA256 for scrcpy-server " + version + " (from SHA256SUMS.txt of its release)"})
	}
	home, _ := os.UserHomeDir()
	path := filepath.Join(envOr("XDG_CACHE_HOME", filepath.Join(home, ".cache")), "agentADB", "scrcpy-server-"+version+".jar")
	// It runs as the shell user: a file of another content does not run.
	good := func() bool {
		data, err := os.ReadFile(path)
		return err == nil && fmt.Sprintf("%x", sha256.Sum256(data)) == sum
	}
	if good() {
		return path, version
	}
	os.MkdirAll(filepath.Dir(path), 0o700)
	url := "https://github.com/Genymobile/scrcpy/releases/download/v" + version + "/scrcpy-server-v" + version
	if err := exec.Command("curl", "-fsSL", "-o", path, url).Run(); err != nil {
		os.Remove(path)
		panic(fail{4, "pp: could not download scrcpy-server (curl): " + err.Error()})
	}
	if !good() {
		os.Remove(path)
		panic(fail{4, "pp: scrcpy-server does not match its SHA-256"})
	}
	return path, version
}

func (a *app) startScrcpy(size string) {
	scrcpyJar()
	self, err := os.Executable()
	if err != nil {
		panic(fail{4, "pp: " + err.Error()})
	}
	log, err := os.Create(filepath.Join(a.out, "hidden.log"))
	if err != nil {
		panic(fail{4, "pp: " + err.Error()})
	}
	defer log.Close()
	c := exec.Command(self, "__hold", size)
	c.Args[0] = "pp" // mttyd answers to this name
	c.Env = append(os.Environ(), "PP_OUT="+a.out)
	c.Stdout, c.Stderr = log, log
	detach(c)
	if err := c.Start(); err != nil {
		panic(fail{4, "pp: " + err.Error()})
	}
	a.save("hidden.pid", strconv.Itoa(c.Process.Pid))
	ended := make(chan error, 1)
	go func() { ended <- c.Wait() }()
	timeout := time.After(40 * time.Second)
	for a.state("held") == "" {
		select {
		case <-ended:
			panic(fail{4, "pp: the hidden display did not start (see " + log.Name() + ")"})
		case <-timeout:
			c.Process.Kill()
			panic(fail{4, "pp: the hidden display did not start (see " + log.Name() + ")"})
		case <-time.After(200 * time.Millisecond):
		}
	}
	id, sf, _ := strings.Cut(a.state("held"), " ")
	a.forget("held")
	a.displayReady(id, sf)
}

// holdScrcpy is the process that pp display off ends: it runs scrcpy-server and reads its sockets.
func (a *app) holdScrcpy(size, _ string) {
	if !sizeRe.MatchString(size) {
		usage("__hold SIZE")
	}
	a.forget("held")
	path, version := scrcpyJar()
	data, err := os.ReadFile(path)
	if err != nil {
		usage(err.Error())
	}
	jar := a.install(data, "pp-scrcpy", ".jar")
	names := func() (map[string]bool, map[string]bool) {
		find := func(re, cmd string) map[string]bool {
			ids := map[string]bool{}
			for _, m := range regexp.MustCompile(re).FindAllStringSubmatch(a.sh(cmd), -1) {
				ids[m[1]] = true
			}
			return ids
		}
		return find(`Display id (\d+): DisplayInfo\{"scrcpy"`, "cmd display get-displays"),
			find(`(?m)^Display (\d+) \(Virtual display\): displayName="scrcpy"`, "dumpsys SurfaceFlinger --display-id")
	}
	oldIDs, oldSFs := names()
	// scid: two sessions never share a socket.
	scid := fmt.Sprintf("%08x", uint32(time.Now().UnixNano())&0x7fffffff)
	server, err := a.openService(fmt.Sprintf("exec:CLASSPATH=%s app_process / com.genymobile.scrcpy.Server %s scid=%s tunnel_forward=true audio=false max_fps=2 video_bit_rate=200000 new_display=%s 2>&1", jar, version, scid, size))
	if err != nil {
		usage(err.Error())
	}
	server.SetDeadline(time.Time{})
	go func() {
		for n := range 2 { // the video socket, then the control socket
			for {
				c, err := a.openService("localabstract:scrcpy_" + scid)
				if err != nil {
					time.Sleep(300 * time.Millisecond)
					continue
				}
				c.SetDeadline(time.Time{})
				if n == 0 {
					if _, err := c.Read(make([]byte, 1)); err != nil { // adb takes a connection before the server listens
						c.Close()
						time.Sleep(300 * time.Millisecond)
						continue
					}
				}
				go io.Copy(io.Discard, c)
				break
			}
		}
	}()
	go func() {
		fresh := func(now, old map[string]bool) string {
			for id := range now {
				if !old[id] {
					return id
				}
			}
			return ""
		}
		a.try(func() {
			for {
				ids, sfs := names()
				if id, sf := fresh(ids, oldIDs), fresh(sfs, oldSFs); id != "" && sf != "" {
					a.save("held", id+" "+sf)
					return
				}
				time.Sleep(500 * time.Millisecond)
			}
		})
	}()
	io.Copy(a.stdout, server)
}
