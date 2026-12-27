package pp

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestLimits(t *testing.T) {
	home, out := t.TempDir(), t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("XDG_CONFIG_HOME", "")
	put := func(path, text string) {
		path = filepath.Join(home, path)
		os.MkdirAll(filepath.Dir(path), 0o755)
		if err := os.WriteFile(path, []byte(text), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	put("p/.git/HEAD", "")
	put("p/app/build.gradle.kts", "applicationId = \"com.my.app\"\napplicationIdSuffix = \".dev\"")
	put("p/mobile/app.json", `{"expo":{"android":{"package":"org.expo.one"}}}`)
	put("p/node_modules/x/build.gradle", `applicationId "com.bad.lib"`)
	put("p/deep/src/x.txt", "")
	t.Chdir(filepath.Join(home, "p/deep/src"))
	var said bytes.Buffer
	use := func(pkg string) int {
		a := &app{out: out, err: &said}
		return a.try(func() { a.checkApp(pkg) })
	}
	screen := func(display int, op string) int {
		a := &app{out: out, err: &said}
		return a.try(func() { a.checkScreen(request{Op: op, Display: display}) })
	}
	want := func(name string, got, want int) {
		t.Helper()
		if got != want {
			t.Errorf("%s: exit %d, want %d", name, got, want)
		}
	}
	want("no file, a program of its own", use("com.bank"), 0)
	want("no file, the phone screen", screen(0, "tap"), 0)
	Strict = true
	defer func() { Strict = false }()
	for _, p := range []string{"com.my.app", "com.my.app.dev", "org.expo.one"} {
		want(p, use(p), 0)
	}
	for _, p := range []string{"com.bank", "com.my.apple", "com.bad.lib", "com.my"} {
		want(p, use(p), notAllowed)
	}
	if !strings.Contains(said.String(), "com.my.app, org.expo.one") {
		t.Error("the apps of the project are not named: " + said.String())
	}
	if b, _ := os.ReadFile(filepath.Join(home, ".config/agentADB/asked")); string(b) != "com.bank\ncom.my.apple\ncom.bad.lib\ncom.my\n" {
		t.Errorf("asked: %q", b)
	}
	want("phone screen", screen(0, "tap"), notAllowed)
	want("a look which app is on top", screen(0, "front"), 0)
	want("hidden display", screen(7, "tap"), 0)
	put(".config/agentADB/limits.json", `{"screen":"any","apps":"project","allow":["com.bank"]}`)
	want("allowed by the user", use("com.bank"), 0)
	want("not allowed", use("com.my"), notAllowed)
	want("phone screen allowed", screen(0, "tap"), 0)
	put(".config/agentADB/limits.json", `{"apps":`)
	want("a broken file", use("com.my"), notAllowed)
	t.Chdir(home)
	want("the home folder is no project", use("com.my.app"), notAllowed)
}

func TestTagOfOthers(t *testing.T) {
	m := lockedRe.FindStringSubmatch("app_process / LockedDisplay 12 1080 2400 420 15449 pp-tag-lenny")
	if m == nil || m[1] != "lenny" {
		t.Error(m)
	}
}
