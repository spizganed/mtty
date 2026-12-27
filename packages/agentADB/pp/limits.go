package pp

import (
	"encoding/json"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
)

// Strict: with no limits file, pp uses only a hidden display and only the apps of the project. mtty sets it; its settings write
// the file. The limits guide an agent that means well: one with adb can still run adb itself.
var Strict bool

type limits struct {
	Screen string   `json:"screen"` // "hidden", or "any": the phone screen too
	Apps   string   `json:"apps"`   // "project", or "any"
	Allow  []string `json:"allow"`  // apps that the user allowed one by one
	Adb    string   `json:"adb"`    // "guard", or "free": plain adb for agents (guard.go)
}

func limitsDir() string {
	home, _ := os.UserHomeDir()
	return filepath.Join(envOr("XDG_CONFIG_HOME", filepath.Join(home, ".config")), "agentADB")
}

func readLimits() limits {
	l := limits{Screen: "any", Apps: "any"}
	if Strict {
		l = limits{Screen: "hidden", Apps: "project"}
	}
	b, err := os.ReadFile(filepath.Join(limitsDir(), "limits.json"))
	if err == nil && json.Unmarshal(b, &l) != nil {
		l = limits{Screen: "hidden", Apps: "project"} // a broken file opens nothing
	}
	return l
}

const notAllowed = 13

// appAllowed is true when the user lets agents use this app here. root and ids: the project, and the apps it builds.
func appAllowed(pkg string) (ok bool, root string, ids []string) {
	l := readLimits()
	if l.Apps == "any" || slices.Contains(l.Allow, pkg) {
		return true, "", nil
	}
	dir, _ := os.Getwd()
	root = projectRoot(dir)
	ids = projectApps(root)
	return slices.ContainsFunc(ids, func(id string) bool { return pkg == id || strings.HasPrefix(pkg, id+".") }), root, ids
}

// checkApp stops when the user did not allow this app. The settings of mtty offer the apps in the file "asked".
func (a *app) checkApp(pkg string) {
	if l := readLimits(); l.Apps == "any" || slices.Contains(l.Allow, pkg) {
		return
	}
	// The search in the project takes time: a session does it once.
	dir, _ := os.Getwd()
	known := projectRoot(dir) + " " + pkg
	if a.state("allowed") == known {
		return
	}
	ok, root, ids := appAllowed(pkg)
	if ok {
		a.save("allowed", known)
		return
	}
	file := filepath.Join(limitsDir(), "asked")
	b, _ := os.ReadFile(file)
	if asked := strings.Fields(string(b)); !slices.Contains(asked, pkg) {
		asked = append(asked, pkg)
		os.MkdirAll(filepath.Dir(file), 0o755)
		os.WriteFile(file, []byte(strings.Join(asked[max(0, len(asked)-20):], "\n")+"\n"), 0o644)
	}
	has := "This project has no Android app."
	if len(ids) > 0 {
		has = "Its apps: " + strings.Join(ids, ", ") + "."
	}
	panic(fail{notAllowed, fmt.Sprintf("pp: %s is not an app of this project (%s). %s Do not work around it: ask the user. They can allow it in mtty, Settings, agentADB.", pkg, root, has)})
}

func (a *app) checkScreen(q request) {
	if q.Display == 0 && q.Op != "locked" && q.Op != "front" && readLimits().Screen != "any" {
		panic(fail{notAllowed, "pp: the user allows only a hidden display, not the phone screen. Run pp display hidden --open."})
	}
}

// projectRoot is the folder with the .git over dir, else dir.
func projectRoot(dir string) string {
	for d := dir; ; d = filepath.Dir(d) {
		if _, err := os.Stat(filepath.Join(d, ".git")); err == nil {
			return d
		}
		if d == filepath.Dir(d) {
			return dir
		}
	}
}

var (
	idFiles = map[string]*regexp.Regexp{
		"build.gradle":     regexp.MustCompile(`applicationId\s*[=(]?\s*["']([\w.]+)["']`),
		"build.gradle.kts": regexp.MustCompile(`applicationId\s*(?:=|\.set\()\s*"([\w.]+)"`),
		"app.json":         regexp.MustCompile(`"package"\s*:\s*"([\w.]+)"`),
		"tauri.conf.json":  regexp.MustCompile(`"identifier"\s*:\s*"([\w.]+)"`),
	}
	configRe = regexp.MustCompile(`^(?:app|capacitor)\.config\.(?:ts|js|json)$`)
	configID = regexp.MustCompile(`["']?(?:package|appId)["']?\s*:\s*["']([\w.]+)["']`)
	skipDirs = []string{"node_modules", "build", "target", "dist", "out", "vendor"}
)

// projectApps are the app ids that the build files of the project name. The home folder is no project.
func projectApps(root string) []string {
	home, _ := os.UserHomeDir()
	if root == home || root == "/" {
		return nil
	}
	var ids []string
	filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		if d.IsDir() {
			rel, _ := filepath.Rel(root, path)
			if path != root && (strings.HasPrefix(d.Name(), ".") || slices.Contains(skipDirs, d.Name()) || strings.Count(rel, "/") >= 5) {
				return filepath.SkipDir
			}
			return nil
		}
		re := idFiles[d.Name()]
		if re == nil && configRe.MatchString(d.Name()) {
			re = configID
		}
		if re == nil {
			return nil
		}
		b, _ := os.ReadFile(path)
		for _, m := range re.FindAllStringSubmatch(string(b), -1) {
			if pkgRe.MatchString(m[1]) && !slices.Contains(ids, m[1]) {
				ids = append(ids, m[1])
			}
		}
		return nil
	})
	return ids
}

var lockedRe = regexp.MustCompile(`LockedDisplay .* pp-tag-(\S+)$`)

// others are the sessions of other agents that have a hidden display now.
func (a *app) others() []string {
	var names []string
	for l := range strings.Lines(a.sh("ps -A -o ARGS 2>/dev/null")) {
		if m := lockedRe.FindStringSubmatch(strings.TrimSpace(l)); m != nil && "pp-tag-"+m[1] != a.tagArg() && !slices.Contains(names, m[1]) {
			names = append(names, m[1])
		}
	}
	return names
}

// noteOthers tells an agent whose displays the other ones are.
func (a *app) noteOthers() {
	if o := a.others(); len(o) > 0 {
		fmt.Fprintf(a.stdout, "note: other agents have a hidden display too (session %s). Leave them alone: pp display off ends only yours. Kill no display or app of theirs.\n", strings.Join(o, ", "))
	}
}
