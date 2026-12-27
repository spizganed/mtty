package pp

import (
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"math/rand"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

func fixture(t *testing.T, name string) string {
	t.Helper()
	b, err := os.ReadFile("testdata/" + name)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

// saved is an expected output, kept in testdata/want.json.
func saved(t *testing.T, key string) string {
	t.Helper()
	var all map[string]string
	if err := json.Unmarshal([]byte(fixture(t, "want.json")), &all); err != nil {
		t.Fatal(err)
	}
	want, ok := all[key]
	if !ok {
		t.Fatalf("no %q in want.json", key)
	}
	return want
}

var screens = map[string]string{"list.xml": "com.example.app", "settings.xml": "com.spizganed.mtty.dev"}

func TestTexts(t *testing.T) {
	for file, pkg := range screens {
		xml := fixture(t, file)
		for _, filter := range []string{"", "in", "SAVE|install", `^\w+$`} {
			py := saved(t, "texts "+file+" "+filter)
			count := map[string]int{}
			var want []string
			for l := range strings.Lines(py) {
				l = cut(strings.TrimSuffix(l, "\n"), 80)
				if count[l]++; count[l] == 1 {
					want = append(want, l)
				}
			}
			for i, l := range want {
				if count[l] > 1 {
					want[i] = fmt.Sprintf(`"%s" (x%d)`, l, count[l])
				}
			}
			if got := textLines(xml, pkg, pattern(filter), false, 0); !slices.Equal(got, want) {
				t.Errorf("%s %q:\n%q\nwant\n%q", file, filter, got, want)
			}
		}
	}
}

func TestTextsCapAndOtherApps(t *testing.T) {
	var b strings.Builder
	for i := range 60 {
		fmt.Fprintf(&b, `<node text="row %d" package="a.b"></node>`, i)
	}
	b.WriteString(`<node text="Allow" package="com.other"></node>`)
	got := textLines(b.String(), "a.b", nil, false, 50)
	if len(got) != 51 || got[50] != "+10 more: pp texts <pattern>" {
		t.Errorf("cap: %q", got[len(got)-1])
	}
	got = textLines(b.String(), "a.b", nil, true, 0)
	if len(got) != 61 || got[60] != "[other: com.other] Allow" {
		t.Errorf("all: %q", got[len(got)-1])
	}
}

func TestNear(t *testing.T) {
	for file, pkg := range screens {
		xml := fixture(t, file)
		for _, label := range []string{"Setings", "Instal", "save", "menu", "Voise", "Terminals", "a", "zzzzzz", "Open the menu", "chat"} {
			py := saved(t, "near "+file+" "+label)
			want, _, _ := strings.Cut(py, "the screen shows:")
			want = oneLine(strings.TrimSpace(strings.TrimPrefix(want, "close: ")))
			if got := strings.Join(near(xml, pkg, label), ", "); got != want {
				t.Errorf("%s %q: %s, want %s", file, label, got, want)
			}
		}
	}
}

func TestAudit(t *testing.T) {
	for file := range screens {
		for _, dpi := range []string{"420", "480", "320"} {
			want := saved(t, "audit "+file+" "+dpi)
			if got := strings.Join(audit(fixture(t, file), number(dpi, 0)), "\n") + "\n"; got != want {
				t.Errorf("%s %s:\n%swant\n%s", file, dpi, got, want)
			}
		}
	}
}

func TestCompare(t *testing.T) {
	dir := t.TempDir()
	save := func(name string, m image.Image) string {
		f, _ := os.Create(filepath.Join(dir, name))
		defer f.Close()
		png.Encode(f, m)
		return f.Name()
	}
	r := rand.New(rand.NewSource(1))
	a := image.NewRGBA(image.Rect(0, 0, 200, 301))
	for i := range a.Pix {
		a.Pix[i] = uint8(r.Intn(256)) | uint8(i%4/3*255)
	}
	for n := range 6 {
		b := image.NewRGBA(a.Rect)
		copy(b.Pix, a.Pix)
		for range n * 3 {
			i := r.Intn(200*301) * 4
			b.Pix[i+r.Intn(3)] += uint8(r.Intn(120))
		}
		fa, fb := save("a.png", a), save("b.png", b)
		want := saved(t, fmt.Sprint("compare ", n))
		if got := compare(loadPNG(fa), loadPNG(fb)) + "\n"; got != want {
			t.Errorf("%d: %swant %s", n, got, want)
		}
	}
}

func TestShrink(t *testing.T) {
	m := image.NewRGBA(image.Rect(0, 0, 1080, 2400))
	for i := range m.Pix {
		m.Pix[i] = 200
	}
	s := shrink(m, 720)
	if s.Rect.Dx() != 720 || s.Rect.Dy() != 1600 || s.RGBAAt(719, 1599) != (color.RGBA{200, 200, 200, 255}) {
		t.Error(s.Rect, s.RGBAAt(719, 1599))
	}
}

func TestChange(t *testing.T) {
	var many []string
	for i := range 15 {
		many = append(many, fmt.Sprint(i))
	}
	for _, c := range []struct {
		before, after []string
		want          string
	}{
		{[]string{"A", "B"}, []string{"B", "A"}, "no change"},
		{[]string{"A", "B", "B"}, []string{"B", "Voice", "Theme"}, `+ "Voice", "Theme" (-2)`},
		{[]string{"A"}, nil, "(-1)"},
		{nil, many, `+ "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11" +3 more`},
		{nil, []string{strings.Repeat("ż", 70)}, `+ "` + strings.Repeat("ż", 60) + `…"`},
	} {
		if got := change(c.before, c.after); got != c.want {
			t.Errorf("%s, want %s", got, c.want)
		}
	}
}

func TestControls(t *testing.T) {
	var got []string
	for _, c := range controls(fixture(t, "list.xml"), "com.example.app", 1080, 2400, 160) {
		got = append(got, c.show)
	}
	want := []string{`"Install" 200x100`, `"Install" 200x100`, `field "Zażółć / gęślą" 960x200`, `icon (no label) 60x60`,
		`"Open menu, a chat is done" on 200x200`, `icon (no label) 120x100`, `"SAVE" disabled 200x200`, `"Save draft" 200x200`}
	if !slices.Equal(got, want) {
		t.Errorf("%q", got)
	}
}

// The matcher and the front check run on the phone (server/Match.java). Here they run on the PC.
func java(t *testing.T, stdin string, args ...string) []string {
	t.Helper()
	if _, err := exec.LookPath("javac"); err != nil {
		t.Skip("no javac")
	}
	dir := t.TempDir()
	if out, err := exec.Command("javac", "-d", dir, "../server/Match.java", "testdata/MatchMain.java").CombinedOutput(); err != nil {
		t.Fatalf("%s", out)
	}
	c := exec.Command("java", append([]string{"-Dstdout.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8", "-cp", dir, "MatchMain"}, args...)...)
	c.Env = append(os.Environ(), "LC_ALL=C.UTF-8")
	c.Stdin = strings.NewReader(stdin)
	out, err := c.Output()
	if err != nil {
		t.Fatal(err)
	}
	return strings.Split(strings.TrimSuffix(string(out), "\n"), "\n")
}

func TestTopActivity(t *testing.T) {
	got := java(t, "", "top", "testdata/activities.txt", "0", "2", "26", "261", "300", "9")
	if want := []string{"com.example.chat", "", "com.example.app.debug", "com.example.app", "", ""}; !slices.Equal(got, want) {
		t.Errorf("%q, want %q", got, want)
	}
	if got := java(t, "", "top", "testdata/activities9.txt", "0", "1"); !slices.Equal(got, []string{"com.example.app", ""}) {
		t.Errorf("Android 9: %q", got)
	}
}

func TestMatch(t *testing.T) {
	// want.json has a line for each label, without and with the match of a part: the centres of all hits, "x y;x y".
	for file := range screens {
		xml := fixture(t, file)
		var in strings.Builder
		var nodes []*node
		for _, n := range parse(xml) {
			if n.ok {
				nodes = append(nodes, n)
				in.WriteString(n.attr["text"] + "\x00" + n.attr["content-desc"] + "\x00")
			}
		}
		labels := []string{"Install", "install", "Save", "SAVE", "save dr", "Open menu", "open MENU", "Voice", "voice", "Look", "Sett", "Te", "se", "zażółć\ngęślą", "ZAŻÓŁĆ", "note", "nothing"}
		args := []string{"hits"}
		for _, l := range labels {
			args = append(args, "no", l, "part", l)
		}
		lines := java(t, in.String(), args...)
		py := saved(t, "tap "+file)
		wants := strings.Split(py, "\n")
		for i, l := range labels {
			for part := range 2 {
				want := strings.FieldsFunc(wants[i*2+part], func(r rune) bool { return r == ';' })
				hits, _, _ := strings.Cut(lines[i*2+part], "|")
				var got []string
				for _, h := range strings.FieldsFunc(hits, func(r rune) bool { return strings.ContainsRune("[], ", r) }) {
					b := nodes[number(h, 0)].box
					got = append(got, fmt.Sprint((b[0]+b[2])/2, " ", (b[1]+b[3])/2))
				}
				if !slices.Equal(got, want) {
					t.Errorf("%s %q part %d: %q, want %q", file, l, part, got, want)
				}
			}
		}
	}
}

func TestMatchTakesTheStateOfAControl(t *testing.T) {
	in := "\x00Search, Tab 2 of 4\x00Search history\x00\x00\x00Home, Tab 1\x00\x00Home, away\x00Install, sign in\x00\x00"
	lines := java(t, in, "hits", "no", "search", "no", "Home", "no", "Sear", "no", "Install")
	for i, want := range []string{"0", "", "", ""} { // one with a state, two of them, only a part, a text
		hits, _, _ := strings.Cut(lines[i], "|")
		if got := strings.Trim(hits, "[] "); got != want {
			t.Errorf("label %d: %q, want %q", i, got, want)
		}
	}
}
