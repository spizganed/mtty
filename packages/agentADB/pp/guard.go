package pp

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
)

// The guard of plain adb. In mtty the command adb of an agent comes here first (AgentEnv): what pp does goes to pp, which checks
// each tap and keeps to the limits of the user. The rest (install, logcat, push, reads) goes on to the real adb. It guides an agent
// that takes the way it knows; it is no wall.

// AgentEnv names the agent of a session of mtty. A shell of the user has none, and gets the real adb.
const AgentEnv = "MTTY_AGENT"

const askUser = " When pp cannot do it, do not look for another way: tell the user what is missing. They can allow plain adb in mtty, Settings, agentADB."

// Adb runs adb for an agent, or says what to use in place of it. It comes back only when it did not run.
func Adb(args []string) int {
	if os.Getenv(AgentEnv) != "" && readLimits().Adb != "free" {
		if no := guardAdb(args, func(pkg string) bool { ok, _, _ := appAllowed(pkg); return ok }); no != "" {
			fmt.Fprintln(os.Stderr, "adb: "+no+askUser)
			return notAllowed
		}
	}
	path := realAdb()
	if path == "" {
		fmt.Fprintln(os.Stderr, "adb: not installed (apt install adb)")
		return 127
	}
	if err := execve(path, append([]string{"adb"}, args...)); err != nil {
		fmt.Fprintln(os.Stderr, "adb:", err)
	}
	return 126
}

// realAdb is the first adb of PATH that is not this program.
func realAdb() string {
	self, _ := os.Executable()
	self, _ = filepath.EvalSymlinks(self)
	for _, dir := range filepath.SplitList(os.Getenv("PATH")) {
		path := filepath.Join(dir, "adb")
		if to, err := filepath.EvalSymlinks(path); err == nil && to != self {
			if found, err := exec.LookPath(path); err == nil {
				return found
			}
		}
	}
	return ""
}

var (
	// A command at the start of the script, after a separator, or in quotes (sh -c '...').
	shellWord = `(?:^|[;&|\n("'` + "`" + `])\s*(?:\w+=\S*\s+)*(?:/system/bin/)?`
	insteads  = []struct {
		re   *regexp.Regexp
		text string
	}{
		{regexp.MustCompile(shellWord + `(?:cmd\s+)?input\s`), `input is for pp: pp tap "label", pp type "text", pp key back, pp scroll, pp swipe.`},
		{regexp.MustCompile(shellWord + `uiautomator\b`), "uiautomator is for pp: pp texts, or pp ui for numbered controls."},
		{regexp.MustCompile(shellWord + `(?:screencap|screenrecord)\b`), "pictures are for pp: pp shot, or pp shot --crop \"label\"."},
		{regexp.MustCompile(shellWord + `monkey\b`), "monkey is for pp: pp open."},
		{regexp.MustCompile(shellWord + `am\s+(?:start|start-activity)\b`), "starting an app is for pp: pp use <app id>, then pp display hidden --open. pp open takes the arguments of am start."},
		{regexp.MustCompile(shellWord + `(?:settings\s+(?:put|delete|reset)|wm\s+\w+\s+\S|svc\s|su\b|reboot\b|setprop\b)`), "this changes the phone of the user."},
	}
	appChange  = regexp.MustCompile(shellWord + `(?:(?:pm|cmd\s+package)\s+(?:uninstall|clear|grant|revoke|disable\S*|enable|hide|suspend)|am\s+(?:force-stop|kill|crash))\b([^;&|\n"'` + "`" + `]*)`)
	phoneWide  = []string{"root", "unroot", "remount", "reboot", "sideload", "disable-verity", "enable-verity", "emu", "kill-server"}
	withValue  = []string{"-s", "-t", "-H", "-P", "-L"}
	shellKinds = []string{"shell", "exec-out", "exec-in"}
)

// guardAdb says why an agent does not run this adb command, "" when it may.
func guardAdb(args []string, allowed func(pkg string) bool) string {
	for len(args) > 0 && strings.HasPrefix(args[0], "-") {
		args = args[min(len(args), 1+btoi(slices.Contains(withValue, args[0]))):]
	}
	if len(args) == 0 {
		return ""
	}
	switch cmd := args[0]; {
	case slices.Contains(phoneWide, cmd):
		return cmd + " changes the phone of the user, or stops the other agents."
	case cmd == "uninstall":
		return guardApp(strings.Join(args[1:], " "), "uninstall", allowed)
	case !slices.Contains(shellKinds, cmd):
		return ""
	}
	script := strings.Join(args[1:], " ")
	for strings.HasPrefix(script, "-") { // the options of adb shell
		_, script, _ = strings.Cut(script, " ")
	}
	if strings.TrimSpace(script) == "" {
		return "give the command: adb shell <command>. A shell with its commands on stdin is not for agents."
	}
	for _, i := range insteads {
		if i.re.MatchString(script) {
			return i.text
		}
	}
	for _, m := range appChange.FindAllStringSubmatch(script, -1) {
		if no := guardApp(m[1], "this", allowed); no != "" {
			return no
		}
	}
	return ""
}

func guardApp(args, what string, allowed func(string) bool) string {
	for _, w := range strings.Fields(args) {
		if pkgRe.MatchString(w) && !strings.HasPrefix(w, "android.permission.") {
			if allowed(w) {
				return ""
			}
			return what + " changes " + w + ", which is not an app of this project."
		}
	}
	return ""
}

func btoi(b bool) int {
	if b {
		return 1
	}
	return 0
}
