package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"maps"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

const (
	ssDayMs    = 86_400_000.0
	ssNoAnswer = "The app did not answer. Open mtty and try again."
	ssAppBack  = 3 * time.Second
	ssRunIdle  = 15 * time.Minute
	ssToolTTL  = 600_000
	ssNodeDir  = "$HOME/.local/share/mtty/lfm3"
	ssPiPkg    = "@earendil-works/pi-coding-agent"
)

type ssSchedule struct {
	ID      string  `json:"id"`
	Name    string  `json:"name"`
	Cwd     string  `json:"cwd"`
	Harness string  `json:"harness"`
	Model   *string `json:"model"`
	Effort  *string `json:"effort,omitempty"`
	Source  *string `json:"source,omitempty"` // the agent whose list has the model: Claude Code also runs those of "openrouter"
	Prompt  string  `json:"prompt"`
	Repeat  string  `json:"repeat"`
	At      string  `json:"at"`
	Every   *int64  `json:"every"`
	On      bool    `json:"on"`
	Last    int64   `json:"last"`
	Since   int64   `json:"since"`
}

type ssDUEntry struct {
	At    int64  `json:"at"`
	Bytes uint64 `json:"bytes"`
}

type ssToolMemoEntry struct {
	At   int64
	Info Msg
}

type ssRelayWaiter struct {
	client *Client
	timer  *time.Timer
}

type ssRunWaiter struct {
	client *Client
	last   time.Time
}

type ssScanCounters struct {
	caches atomic.Uint64
	safe   atomic.Uint64
	listed map[string][]string // the paths that this link saw in the groups of listedClean
}

type ssSafeDef struct {
	ID     string
	Label  string
	Detail string
}

type ssGlobalCache struct {
	Rel   string
	Label string
}

var (
	ssScheduleMu  sync.Mutex
	ssScheduleErr string

	ssDUMu     sync.Mutex
	ssDULoaded bool
	ssDUMap    map[string]ssDUEntry
	ssDUSaving atomic.Bool

	ssScanMu sync.Mutex
	ssScans  = map[*Client]*ssScanCounters{}

	ssToolMu   sync.Mutex
	ssToolMemo = map[string]ssToolMemoEntry{}

	ssSvcSeq     atomic.Uint64
	ssSvcMu      sync.Mutex
	ssSvcWaiters = map[uint64]*ssRelayWaiter{}

	ssRunSeq     atomic.Uint64
	ssRunMu      sync.Mutex
	ssRunWaiters = map[uint64]*ssRunWaiter{}

	ssGlobalCaches = []ssGlobalCache{
		{".gradle/caches", "Gradle cache"},
		{".gradle/wrapper/dists", "Gradle versions"},
		{".m2/repository", "Maven repository"},
		{".cache/yarn", "Yarn cache"},
		{".bun/install/cache", "Bun cache"},
		{".local/share/pnpm/store", "pnpm store"},
		{".cache/pip", "pip cache"},
		{".cache/uv", "uv cache"},
		{".cache/go-build", "Go build cache"},
		{"go/pkg/mod", "Go modules"},
		{".cargo/registry", "Cargo registry"},
		{".cargo/git", "Cargo git sources"},
		{".ccache", "ccache"},
		{".cache/ccache", "ccache"},
		{".android/cache", "Android cache"},
		{".konan", "Kotlin/Native"},
		{".cache/node-gyp", "node-gyp headers"},
		{".cache/ms-playwright", "Playwright browsers"},
		{".cache/puppeteer", "Puppeteer browsers"},
		{".cache/Cypress", "Cypress app"},
		{".cache/electron", "Electron downloads"},
		{".cache/electron-builder", "Electron build tools"},
		{".cache/node/corepack", "Corepack (yarn and pnpm versions)"},
		{".cache/pnpm", "pnpm package lists"},
		{".yarn/berry/cache", "Yarn packages"},
		// Not all of ~/.cache/deno: it also holds the local storage of programs.
		{".cache/deno/npm", "Deno npm packages"},
		{".cache/deno/remote", "Deno modules"},
		{".cache/deno/gen", "Deno compiled code"},
		// Not all of ~/.cache/pypoetry: it also holds the environments of projects.
		{".cache/pypoetry/cache", "Poetry packages (Python)"},
		{".cache/pypoetry/artifacts", "Poetry downloads (Python)"},
		{".cache/pipenv", "Pipenv cache (Python)"},
		{".cache/pre-commit", "pre-commit hooks"},
		{".cache/composer", "Composer packages (PHP)"},
		{".composer/cache", "Composer packages (PHP)"},
		{".bundle/cache", "Bundler cache (Ruby)"},
		{".nuget/packages", "NuGet packages (.NET)"},
		{".ivy2/cache", "Ivy packages (Java, Scala)"},
		{".cache/coursier", "Coursier packages (Scala)"},
		{".cache/golangci-lint", "golangci-lint cache (Go)"},
		{".cache/zig", "Zig build cache"},
		{".cache/sccache", "sccache compiler cache"},
		{".rustup/downloads", "Rust downloads"},
		{".android/build-cache", "Android build cache"},
		{".cache/mesa_shader_cache", "Graphics shader cache"},
		{".cache/thumbnails", "Thumbnails of pictures"},
	}

	ssProjectCacheNames = []string{
		"node_modules", "target", "build", ".gradle", ".kotlin", "__pycache__", ".next", ".dart_tool", ".cxx",
	}

	ssSafeCleans = []ssSafeDef{
		{"pip", "pip cache", "Downloaded Python packages. pip downloads them again when needed."},
		{"gradle-logs", "Gradle daemon logs", "Logs of Gradle daemons, older than 1 day."},
		{"claude-versions", "Old Claude Code versions", "Installed versions of Claude Code, except the one the claude command runs."},
		{"claude-cli-cache", "Claude Code cache", "The cache of the Claude Code CLI (~/.cache/claude-cli-nodejs). It fills again."},
		{"npm", "npm cache", "Downloaded npm packages and logs (~/.npm/_cacache, ~/.npm/_logs). npm downloads them again when needed."},
		{"gradle-caches", "Gradle caches", "Downloaded dependencies of Gradle (~/.gradle/caches). The next build downloads them again."},
		{"status-streams", "Old session streams", "Chat stream files in ~/.cache/mtty/status that no file touched for 1 day."},
		{"claude-tmp", "Old Claude Code temp folders", "Session folders in /tmp/claude-0 that no file touched for 1 day."},
		{"empty", "Empty folders and files", "Folders with nothing in them and files of 0 bytes, older than 7 days. Not in projects, settings or tools."},
		{"temp", "Old temp files", "Files in /tmp, /var/tmp and the temp folder of Gradle that nothing touched for 3 days (/var/tmp: 30) and no program has open."},
	}
)

func (h *Hub) handleSchedulesStorageExtraMsg(c *Client, t string, m Msg) bool {
	switch t {
	case "schedules":
		_ = c.SendJSON(Msg{"t": "schedules", "list": h.ssScheduleView()})
		return true
	case "schedule-save":
		s, ok := ssCleanSchedule(m["schedule"])
		if !ok || !h.ssChoiceOK(s) {
			h.sendErrorID(c, m["id"], "This schedule cannot run: check the prompt, the folder, the model and the time.")
			return true
		}
		h.ssChangeSchedules(c, m, func(list *[]ssSchedule) { ssSaveSchedule(list, *s, time.Now().UnixMilli()) })
		return true
	case "schedule-remove":
		id := m.Str("id")
		h.ssChangeSchedules(c, m, func(list *[]ssSchedule) {
			*list = slices.DeleteFunc(*list, func(s ssSchedule) bool { return s.ID == id })
		})
		return true
	case "schedule-wake":
		h.ssSpawnDue(time.Now().UnixMilli())
		return true
	case "schedule-run":
		h.ssHandleScheduleRun(c, m)
		return true
	case "storage-caches":
		h.ssHandleStorageScan(c, m, 0)
		return true
	case "storage-safe":
		h.ssHandleStorageScan(c, m, 1)
		return true
	case "storage-clean":
		h.ssHandleStorageClean(c, m)
		return true
	case "storage-delete":
		h.ssHandleStorageDelete(c, m)
		return true
	case "tools-info":
		h.ssHandleToolsInfo(c, m)
		return true
	case "delegate-notify":
		h.ssHandleDelegateNotify(m)
		return true
	case "svc":
		h.ssHandleSvcRelay(c, m)
		return true
	case "run":
		h.ssHandleRunRelay(c, m)
		return true
	default:
		return false
	}
}

// ---- Schedules ----

func ssIsWord(r rune) bool {
	return (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '_'
}

func ssWordID(s string, max int) bool {
	n := 0
	for _, r := range s {
		if !ssIsWord(r) && r != '-' {
			return false
		}
		n++
	}
	return n >= 1 && n <= max
}

func ssHead(s string, max int) string {
	rs := []rune(s)
	if len(rs) > max {
		return string(rs[:max])
	}
	return s
}

func ssJStr(v any) string {
	switch x := v.(type) {
	case nil:
		return ""
	case string:
		return x
	case float64:
		return strconv.FormatFloat(x, 'f', -1, 64)
	case int:
		return strconv.Itoa(x)
	case int64:
		return strconv.FormatInt(x, 10)
	case bool:
		if x {
			return "true"
		}
		return "false"
	default:
		return fmt.Sprint(x)
	}
}

func ssNumFloat(v any) (float64, bool) {
	switch x := v.(type) {
	case float64:
		return x, true
	case int:
		return float64(x), true
	case int64:
		return float64(x), true
	case string:
		f, err := strconv.ParseFloat(strings.TrimSpace(x), 64)
		return f, err == nil
	default:
		return 0, false
	}
}

func ssHHMM(at string) (int, int, bool) {
	if len(at) != 5 || at[2] != ':' {
		return 0, 0, false
	}
	for i := 0; i < 5; i++ {
		if i == 2 {
			continue
		}
		if at[i] < '0' || at[i] > '9' {
			return 0, 0, false
		}
	}
	h, err1 := strconv.Atoi(at[:2])
	mi, err2 := strconv.Atoi(at[3:])
	if err1 != nil || err2 != nil || h >= 24 || mi >= 60 {
		return 0, 0, false
	}
	return h, mi, true
}

func ssDaysSinceEpoch(y, mo, d int) int64 {
	yy := int64(y)
	if mo <= 2 {
		yy--
	}
	era := yy / 400
	if yy < 0 && yy%400 != 0 {
		era--
	}
	yoe := yy - era*400
	mp := (int64(mo) + 9) % 12
	doy := (153*mp+2)/5 + int64(d) - 1
	doe := yoe*365 + yoe/4 - yoe/100 + doy
	return era*146097 + doe - 719468
}

// ssZoneFile is the time zone of the system. The app points it to another zone when the phone travels.
var ssZoneFile = "/etc/localtime"

// ssZone is the zone of now: time.Local stays what it was at the start. TZ wins, as everywhere.
func ssZone() *time.Location {
	if _, set := os.LookupEnv("TZ"); !set {
		if b, err := os.ReadFile(ssZoneFile); err == nil {
			if loc, err := time.LoadLocationFromTZData("Local", b); err == nil {
				return loc
			}
		}
	}
	return time.Local
}

func ssLocalMs(y, mo, d, h, mi, sec int) (int64, bool) {
	if mo < 1 || mo > 12 {
		return 0, false
	}
	t := time.Date(y, time.Month(mo), d, h, mi, sec, 0, ssZone())
	ms := t.UnixMilli()
	if ms < 0 {
		return 0, false
	}
	return ms, true
}

func ssParseDate(s string) (int64, bool) {
	s = strings.TrimSpace(s)
	if len(s) < 10 || s[4] != '-' || s[7] != '-' {
		return 0, false
	}
	num := func(a, b int) (int, bool) {
		if b > len(s) {
			return 0, false
		}
		for i := a; i < b; i++ {
			if s[i] < '0' || s[i] > '9' {
				return 0, false
			}
		}
		n, err := strconv.Atoi(s[a:b])
		return n, err == nil
	}
	y, ok1 := num(0, 4)
	mo, ok2 := num(5, 7)
	d, ok3 := num(8, 10)
	if !ok1 || !ok2 || !ok3 || mo < 1 || mo > 12 || d < 1 || d > 31 {
		return 0, false
	}
	if len(s) == 10 {
		return ssDaysSinceEpoch(y, mo, d) * 86_400_000, true
	}
	if (s[10] != 'T' && s[10] != 't' && s[10] != ' ') || len(s) < 16 || s[13] != ':' {
		return 0, false
	}
	h, ok4 := num(11, 13)
	mi, ok5 := num(14, 16)
	if !ok4 || !ok5 || h > 24 || mi > 59 {
		return 0, false
	}
	rest := s[16:]
	sec, ms := 0, int64(0)
	if strings.HasPrefix(rest, ":") {
		if len(rest) < 3 || rest[1] < '0' || rest[1] > '9' || rest[2] < '0' || rest[2] > '9' {
			return 0, false
		}
		sec, _ = strconv.Atoi(rest[1:3])
		rest = rest[3:]
		if strings.HasPrefix(rest, ".") {
			r := rest[1:]
			i := 0
			for i < len(r) && r[i] >= '0' && r[i] <= '9' {
				i++
			}
			if i == 0 {
				return 0, false
			}
			digits := r[:i]
			if len(digits) > 3 {
				digits = digits[:3]
			}
			for len(digits) < 3 {
				digits += "0"
			}
			msVal, _ := strconv.Atoi(digits)
			ms = int64(msVal)
			rest = r[i:]
		}
	}
	if sec > 59 {
		return 0, false
	}
	if rest == "" {
		base, ok := ssLocalMs(y, mo, d, h, mi, sec)
		if !ok {
			return 0, false
		}
		return base + ms, true
	}
	var offMin int64
	if rest == "Z" || rest == "z" {
		offMin = 0
	} else if (strings.HasPrefix(rest, "+") || strings.HasPrefix(rest, "-")) && len(rest) == 6 && rest[3] == ':' {
		oh, err1 := strconv.Atoi(rest[1:3])
		om, err2 := strconv.Atoi(rest[4:6])
		if err1 != nil || err2 != nil {
			return 0, false
		}
		offMin = int64(oh*60 + om)
		if strings.HasPrefix(rest, "-") {
			offMin = -offMin
		}
	} else {
		return 0, false
	}
	return (ssDaysSinceEpoch(y, mo, d)*86_400+int64(h)*3600+int64(mi)*60+int64(sec)-offMin*60)*1000 + ms, true
}

func ssCleanSchedule(raw any) (*ssSchedule, bool) {
	o, ok := raw.(map[string]any)
	if !ok {
		return nil, false
	}
	repeat, ok := o["repeat"].(string)
	if !ok || (repeat != "once" && repeat != "daily" && repeat != "weekdays" && repeat != "hours") {
		return nil, false
	}
	prompt := strings.TrimSpace(ssJStr(o["prompt"]))
	cwd := strings.TrimSpace(ssJStr(o["cwd"]))
	harness := strings.TrimSpace(ssJStr(o["harness"]))
	if prompt == "" || !strings.HasPrefix(cwd, "/") || !ssWordID(harness, 40) {
		return nil, false
	}
	at := ssJStr(o["at"])
	if repeat == "once" {
		if _, ok := ssParseDate(at); !ok {
			return nil, false
		}
	} else if repeat != "hours" {
		if _, _, ok := ssHHMM(at); !ok {
			return nil, false
		}
	}
	var everyVal int64
	if f, ok := ssNumFloat(o["every"]); ok {
		everyVal = int64(f + 0.5)
	}
	if repeat == "hours" && (everyVal < 1 || everyVal > 168) {
		return nil, false
	}
	msField := func(k string) int64 {
		if f, ok := ssNumFloat(o[k]); ok {
			return int64(f)
		}
		return 0
	}
	id, _ := o["id"].(string)
	if !ssWordID(id, 40) {
		id = "s" + strconv.FormatInt(time.Now().UnixMilli(), 36)
	}
	name := strings.TrimSpace(ssJStr(o["name"]))
	if name == "" {
		name = prompt
	}
	name = ssHead(name, 80)
	choice := func(k string) *string {
		if v := ssJStr(o[k]); v != "" {
			return &v
		}
		return nil
	}
	var every *int64
	if repeat == "hours" {
		ev := everyVal
		every = &ev
	}
	on := true
	if b, ok := o["on"].(bool); ok && !b {
		on = false
	}
	return &ssSchedule{
		ID:      id,
		Name:    name,
		Cwd:     cwd,
		Harness: harness,
		Model:   choice("model"),
		Effort:  choice("effort"),
		Source:  choice("source"),
		Prompt:  ssHead(prompt, 20_000),
		Repeat:  repeat,
		At:      at,
		Every:   every,
		On:      on,
		Last:    msField("last"),
		Since:   msField("since"),
	}, true
}

// ssChoiceOK checks the model, the effort and the source of a client as the start of a chat does. An entry of the file is not
// checked here: a bad one stays in the list, and its run says what is wrong.
func (h *Hub) ssChoiceOK(s *ssSchedule) bool {
	return (s.Model == nil || modelRe.MatchString(*s.Model)) && (s.Effort == nil || effortRe.MatchString(*s.Effort)) &&
		(s.Source == nil || nameOK(*s.Source) && slices.Contains(h.harnessNames(), *s.Source))
}

func ssNextRun(s ssSchedule, now int64) (int64, bool) {
	if !s.On {
		return 0, false
	}
	from := s.Last
	if s.Since > from {
		from = s.Since
	}
	if from == 0 {
		from = now
	}
	switch s.Repeat {
	case "once":
		t, ok := ssParseDate(s.At)
		if !ok || s.Last != 0 || t < s.Since {
			return 0, false
		}
		return t, true
	case "hours":
		var every int64
		if s.Every != nil {
			every = *s.Every
		}
		return from + every*3_600_000, true
	default:
		h, mi, ok := ssHHMM(s.At)
		if !ok {
			return 0, false
		}
		zone := ssZone()
		ft := time.UnixMilli(from).In(zone)
		day := time.Date(ft.Year(), ft.Month(), ft.Day(), 0, 0, 0, 0, zone)
		for i := 0; i < 400; i++ {
			cand := time.Date(day.Year(), day.Month(), day.Day(), h, mi, 0, 0, zone)
			ms := cand.UnixMilli()
			if ms >= 0 && ms > from {
				wd := day.Weekday()
				if !(s.Repeat == "weekdays" && (wd == time.Saturday || wd == time.Sunday)) {
					return ms, true
				}
			}
			day = day.AddDate(0, 0, 1)
		}
		return 0, false
	}
}

func ssIsDue(s ssSchedule, now int64) bool {
	next, ok := ssNextRun(s, now)
	return ok && next <= now
}

// ssSaveSchedule puts a schedule of a client into the list. A new time, a new schedule and a switch to on count from now: a
// time that passed before is not a missed run.
func ssSaveSchedule(list *[]ssSchedule, s ssSchedule, now int64) {
	i := slices.IndexFunc(*list, func(x ssSchedule) bool { return x.ID == s.ID })
	if i < 0 {
		s.Last, s.Since = 0, now
		*list = append(*list, s)
		return
	}
	old := (*list)[i]
	every := func(s ssSchedule) int64 {
		if s.Every == nil {
			return 0
		}
		return *s.Every
	}
	moved := old.Repeat != s.Repeat || old.At != s.At || every(old) != every(s)
	s.Last, s.Since = old.Last, old.Since
	if moved || s.On && !old.On {
		s.Since = now
	}
	if moved && s.Repeat == "once" { // it runs once more
		s.Last = 0
	}
	(*list)[i] = s
}

// ssChangeSchedules changes the list for a client and tells every link: the app sets its alarm from it.
func (h *Hub) ssChangeSchedules(c *Client, m Msg, fn func(*[]ssSchedule)) {
	if err := h.ssEditSchedules(fn); err != nil {
		h.sendErrorID(c, m["id"], err.Error())
		return
	}
	h.ssBroadcastSchedules()
}

// ssRunTicker starts the schedules that are due, every 30 s. A run that was missed runs once when mttyd is back.
func (h *Hub) ssRunTicker(ctx context.Context) {
	tick := time.NewTicker(30 * time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
			h.ssSpawnDue(time.Now().UnixMilli())
		}
	}
}

func (h *Hub) ssReadSchedules() []ssSchedule {
	data, err := os.ReadFile(h.schedulesPath())
	if err != nil {
		return nil
	}
	var rawList []any
	var obj map[string]any
	if err := json.Unmarshal(data, &obj); err == nil {
		if arr, ok := obj["list"].([]any); ok {
			rawList = arr
		}
	} else {
		_ = json.Unmarshal(data, &rawList)
	}
	out := make([]ssSchedule, 0, len(rawList))
	for _, item := range rawList {
		if s, ok := ssCleanSchedule(item); ok {
			out = append(out, *s)
		}
	}
	return out
}

func (h *Hub) ssEditSchedules(fn func(list *[]ssSchedule)) error {
	ssScheduleMu.Lock()
	defer ssScheduleMu.Unlock()

	p := h.schedulesPath()
	doc := map[string]any{}
	var raw []any
	data, err := os.ReadFile(p)
	if err != nil {
		if !errors.Is(err, os.ErrNotExist) {
			return err
		}
	} else {
		trimmed := strings.TrimSpace(string(data))
		if trimmed != "" {
			if strings.HasPrefix(trimmed, "[") {
				if err := json.Unmarshal(data, &raw); err != nil {
					return err
				}
			} else {
				if err := json.Unmarshal(data, &doc); err != nil {
					return err
				}
				if doc == nil { // the file holds `null`
					doc = map[string]any{}
				}
				if v := doc["list"]; v != nil {
					arr, ok := v.([]any)
					if !ok {
						return fmt.Errorf("%s: \"list\" is not a list", p)
					}
					raw = arr
				}
			}
		}
	}

	var list []ssSchedule
	var kept []any
	for _, item := range raw {
		if s, ok := ssCleanSchedule(item); ok {
			list = append(list, *s)
		} else {
			kept = append(kept, item)
		}
	}

	before := slices.Clone(list)
	fn(&list)
	if reflect.DeepEqual(before, list) {
		return nil
	}

	next := make([]any, 0, len(list)+len(kept))
	for _, s := range list {
		next = append(next, s)
	}
	next = append(next, kept...)

	doc["list"] = next
	out, err := json.MarshalIndent(doc, "", " ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
		return err
	}
	return writeUserFile(p, out)
}

func (h *Hub) ssScheduleView() []Msg {
	now := time.Now().UnixMilli()
	list := h.ssReadSchedules()
	out := make([]Msg, 0, len(list))
	for _, s := range list {
		var next any
		if n, ok := ssNextRun(s, now); ok {
			next = n
		}
		var every any
		if s.Every != nil {
			every = *s.Every
		}
		out = append(out, Msg{
			"id":      s.ID,
			"name":    s.Name,
			"cwd":     s.Cwd,
			"harness": s.Harness,
			"model":   s.Model,
			"effort":  s.Effort,
			"source":  s.Source,
			"prompt":  s.Prompt,
			"repeat":  s.Repeat,
			"at":      s.At,
			"every":   every,
			"on":      s.On,
			"last":    s.Last,
			"since":   s.Since,
			"next":    next,
		})
	}
	return out
}

func (h *Hub) ssBroadcastSchedules() {
	h.Broadcast(Msg{"t": "schedules", "list": h.ssScheduleView()})
}

func (h *Hub) ssClaimDue(now int64) []ssSchedule {
	var due []ssSchedule
	err := h.ssEditSchedules(func(list *[]ssSchedule) {
		s := *list
		for i := range s {
			if ssIsDue(s[i], now) {
				due = append(due, s[i])
				s[i].Last = now
			} else if s[i].Last == 0 && s[i].Since == 0 {
				s[i].Since = now
			}
		}
		*list = s
	})
	if err != nil {
		ssScheduleMu.Lock()
		news := err.Error() != ssScheduleErr
		ssScheduleErr = err.Error()
		ssScheduleMu.Unlock()
		if news { // the tick would log it every 30 s
			h.logError("schedules", err.Error())
		}
		return nil // not saved: do not start them, or the next tick starts them again
	}
	return due
}

// ssStartSchedule starts the chat of a schedule that is marked as run: chat only when the agent can.
func (h *Hub) ssStartSchedule(s ssSchedule) error {
	// Before the chat: its start can fail, and the app needs the next time for its alarm.
	h.ssBroadcastSchedules()
	args := h.ssStartArgs(s)
	_, err := h.newSession(args)
	h.BroadcastSessions()
	return err
}

// ssStartArgs is the `new` of a schedule. A model that its agent no longer lists gives way to the default, and the phone says so.
func (h *Hub) ssStartArgs(s ssSchedule) Msg {
	str := func(p *string) string {
		if p == nil {
			return ""
		}
		return *p
	}
	harness, model, effort := s.Harness, str(s.Model), str(s.Effort)
	if src := str(s.Source); src != "" && src != "claude" { // the harness names the account of Claude Code
		harness = src
	}
	if model != "" && h.ssModelGone(harness, model) {
		text := fmt.Sprintf("Scheduled chat\n%s: the model %s is gone. The chat runs with the default model.", strings.ReplaceAll(s.Name, "\n", " "), model)
		h.spawn("schedule note", func() { h.phoneAPI(context.Background(), "notify", text, "mtty", "") })
		harness, model, effort = s.Harness, "", ""
	}
	effort = h.keptEffort(harness, model, effort)
	kind := harness
	if h.isClaude(kind) {
		kind = "claude"
	} else if kind == "pimono" {
		kind = "pi"
	}
	args := Msg{"cwd": s.Cwd, "harness": harness, "headless": apCapsFor(kind)["chat"] == true, "text": s.Prompt}
	if harness == "opencode" { // nobody is there to answer: it runs as it did before the chats of OpenCode asked
		args["mode"], args["bypass"] = "bypassPermissions", true
	}
	if model != "" {
		args["model"] = model
	}
	if effort != "" {
		args["effort"] = effort
	}
	return args
}

// ssModelGone looks a model up in the list of its agent. With no real list the model stays.
func (h *Hub) ssModelGone(harness, model string) bool {
	resp := h.modelsForHarness(harness)
	list, _ := resp["list"].([]Msg)
	if len(list) == 0 || resp["ready"] != true || findModel(list, model) != nil {
		return false
	}
	if h.isClaude(harness) && harness != "openrouter" {
		// "opus" is a name of Claude Code itself. With no saved catalog the list is a guess.
		saved, _ := filepath.Glob(filepath.Join(h.claudeDir(harness), "cache/model-catalog/*-cc.json"))
		return strings.HasPrefix(model, "claude-") && len(saved) > 0
	}
	return true
}

func (h *Hub) ssSpawnDue(now int64) {
	for _, s := range h.ssClaimDue(now) {
		h.spawn("schedule", func() {
			if err := h.ssStartSchedule(s); err != nil {
				// No user waits for this run: say that it failed.
				h.logError("schedule "+s.ID, err.Error())
				text := "Scheduled chat failed\n" + strings.ReplaceAll(s.Name, "\n", " ") + ": " + err.Error()
				h.phoneAPI(context.Background(), "notify", text, "mtty", "")
			}
		})
	}
}

func (h *Hub) ssHandleScheduleRun(c *Client, m Msg) {
	rid := m.Str("id")
	var found *ssSchedule
	for _, s := range h.ssReadSchedules() {
		if s.ID == rid {
			sc := s
			found = &sc
			break
		}
	}
	if found == nil {
		_ = c.SendJSON(Msg{"t": "error", "id": m["id"], "error": "No such schedule"})
		return
	}
	sc := *found
	go func() {
		now := time.Now().UnixMilli()
		err := h.ssEditSchedules(func(list *[]ssSchedule) {
			s := *list
			for i := range s {
				if s[i].ID == sc.ID && s[i].Repeat != "once" {
					s[i].Last = now
				}
			}
			*list = s
		})
		if err != nil {
			_ = c.SendJSON(Msg{"t": "error", "id": m["id"], "error": err.Error()})
			return
		}
		if err := h.ssStartSchedule(sc); err != nil {
			h.sendErrorID(c, m["id"], err.Error())
		}
	}()
}

// ---- Storage ----

func (h *Hub) ssDUFile() string {
	return filepath.Join(h.home, ".cache", "mtty", "du.json")
}

func (h *Hub) ssEnsureDU() {
	ssDUMu.Lock()
	defer ssDUMu.Unlock()
	if ssDULoaded {
		return
	}
	ssDULoaded = true
	ssDUMap = map[string]ssDUEntry{}
	data, err := os.ReadFile(h.ssDUFile())
	if err != nil {
		return
	}
	var raw map[string]ssDUEntry
	if json.Unmarshal(data, &raw) == nil && raw != nil {
		ssDUMap = raw
	}
}

func (h *Hub) ssSaveDU() {
	if !ssDUSaving.CompareAndSwap(false, true) {
		return
	}
	time.AfterFunc(2*time.Second, h.ssFlushDU)
}

// ssFlushDU writes the sizes when a save is due.
func (h *Hub) ssFlushDU() {
	if !ssDUSaving.CompareAndSwap(true, false) {
		return
	}
	ssDUMu.Lock()
	defer ssDUMu.Unlock()
	if b, err := json.Marshal(ssDUMap); err == nil {
		_ = writeAtomicFile(h.ssDUFile(), b, 0o600)
	}
}

func (h *Hub) ssForgetDU(match func(string) bool) {
	h.ssEnsureDU()
	ssDUMu.Lock()
	for k := range ssDUMap {
		if match(k) {
			delete(ssDUMap, k)
		}
	}
	ssDUMu.Unlock()
	h.ssSaveDU()
}

func (h *Hub) ssDUBytes(p string, fresh bool) uint64 {
	h.ssEnsureDU()
	ssDUMu.Lock()
	hit, ok := ssDUMap[p]
	ssDUMu.Unlock()
	if ok && !fresh {
		return hit.Bytes
	}
	bytes, walked := ssDUWalk(p)
	if !walked {
		if ok {
			return hit.Bytes
		}
		return 0
	}
	ssDUMu.Lock()
	ssDUMap[p] = ssDUEntry{At: time.Now().UnixMilli(), Bytes: bytes}
	ssDUMu.Unlock()
	h.ssSaveDU()
	return bytes
}

func (h *Hub) ssOldestAt(paths []string) int64 {
	h.ssEnsureDU()
	now := time.Now().UnixMilli()
	minAt := now
	ssDUMu.Lock()
	for _, p := range paths {
		if e, ok := ssDUMap[p]; ok && e.At > 0 && e.At < minAt {
			minAt = e.At
		}
	}
	ssDUMu.Unlock()
	return minAt
}

type ssDevIno struct {
	dev uint64
	ino uint64
}

func ssEntryBytes(fi fs.FileInfo) uint64 {
	if st, ok := fi.Sys().(*syscall.Stat_t); ok {
		b := uint64(st.Blocks) * 512
		if b > 0 {
			return b
		}
	}
	if fi.Size() > 0 {
		return uint64(fi.Size())
	}
	return 0
}

func ssDUWalk(root string) (uint64, bool) {
	rootFI, err := os.Lstat(root)
	if err != nil {
		return 0, false
	}
	var rootDev uint64
	if st, ok := rootFI.Sys().(*syscall.Stat_t); ok {
		rootDev = uint64(st.Dev)
	}
	total := ssEntryBytes(rootFI)
	if !rootFI.IsDir() {
		return total, true
	}
	seen := map[ssDevIno]bool{}
	stack := []string{root}
	for len(stack) > 0 {
		dir := stack[len(stack)-1]
		stack = stack[:len(stack)-1]
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		for _, e := range entries {
			p := filepath.Join(dir, e.Name())
			fi, err := os.Lstat(p)
			if err != nil {
				continue
			}
			if st, ok := fi.Sys().(*syscall.Stat_t); ok {
				if uint64(st.Dev) != rootDev {
					continue
				}
				if st.Nlink > 1 && !fi.IsDir() {
					key := ssDevIno{dev: uint64(st.Dev), ino: uint64(st.Ino)}
					if seen[key] {
						continue
					}
					seen[key] = true
				}
			}
			total += ssEntryBytes(fi)
			if fi.IsDir() {
				stack = append(stack, p)
			}
		}
	}
	return total, true
}

func ssFileExists(p string) bool {
	_, err := os.Stat(p)
	return err == nil
}

func ssProjectCacheLabel(name, parent string) string {
	switch name {
	case "node_modules":
		return "node_modules"
	case "target":
		if ssFileExists(filepath.Join(parent, "Cargo.toml")) {
			return "Rust build (target)"
		}
		if ssFileExists(filepath.Join(parent, "pom.xml")) {
			return "Maven build (target)"
		}
		return ""
	case "build":
		for _, f := range []string{"build.gradle", "build.gradle.kts", "CMakeLists.txt", "settings.gradle", "settings.gradle.kts"} {
			if ssFileExists(filepath.Join(parent, f)) {
				return "Build output"
			}
		}
		return ""
	case ".gradle":
		return "Gradle project cache"
	case ".kotlin":
		return "Kotlin compiler cache"
	case "__pycache__":
		return "Python bytecode"
	case ".next":
		return "Next.js build"
	case ".dart_tool":
		return "Dart tool cache"
	case ".cxx":
		return "Android NDK build"
	default:
		return ""
	}
}

func ssScanCounter(c *Client, kind int) (*atomic.Uint64, uint64) {
	ssScanMu.Lock()
	sc := ssScans[c]
	if sc == nil {
		sc = &ssScanCounters{}
		ssScans[c] = sc
	}
	ssScanMu.Unlock()
	if kind == 0 {
		return &sc.caches, sc.caches.Add(1)
	}
	return &sc.safe, sc.safe.Add(1)
}

// ssDropScans ends the scans of a link that closed.
func ssDropScans(c *Client) {
	ssScanMu.Lock()
	defer ssScanMu.Unlock()
	if sc := ssScans[c]; sc != nil {
		sc.caches.Add(1)
		sc.safe.Add(1)
		delete(ssScans, c)
	}
}

func (h *Hub) ssHandleStorageScan(c *Client, m Msg, kind int) {
	counter, gen := ssScanCounter(c, kind)
	live := func() bool { return counter.Load() == gen }
	fresh := isTruthy(m["fresh"])
	go func() {
		if kind == 0 {
			h.ssStorageCaches(c, live, fresh)
		} else {
			h.ssStorageSafe(c, live)
		}
	}()
}

func (h *Hub) ssStorageCaches(c *Client, live func() bool, fresh bool) {
	var mu sync.Mutex
	var items []Msg
	push := func(done bool) {
		mu.Lock()
		cp := make([]Msg, len(items))
		copy(cp, items)
		mu.Unlock()
		sort.Slice(cp, func(i, j int) bool {
			bi, _ := cp[i]["bytes"].(uint64)
			bj, _ := cp[j]["bytes"].(uint64)
			return bi > bj
		})
		paths := make([]string, 0, len(cp))
		for _, it := range cp {
			paths = append(paths, it.Str("path"))
		}
		_ = c.SendJSON(Msg{
			"t":     "storage-caches",
			"items": cp,
			"done":  done,
			"at":    h.ssOldestAt(paths),
		})
	}

	var found []Msg
	used := h.usedInHome()
	for _, g := range ssGlobalCaches {
		p := filepath.Join(h.home, g.Rel)
		if ssFileExists(p) && !usedBy(p, used) {
			found = append(found, Msg{"path": p, "label": g.Label})
		}
	}
	if ssFileExists("/var/cache/apt/archives") {
		found = append(found, Msg{"path": "/var/cache/apt/archives", "label": "apt downloads"})
	}
	projects := filepath.Join(h.home, "projects")
	args := []string{projects, "-maxdepth", "6", "-type", "d", "("}
	for i, n := range ssProjectCacheNames {
		if i > 0 {
			args = append(args, "-o")
		}
		args = append(args, "-name", n)
	}
	args = append(args, ")", "-prune", "-print")
	ctx, cancel := context.WithTimeout(context.Background(), 120*time.Second)
	out, err := exec.CommandContext(ctx, "find", args...).Output()
	cancel()
	if err == nil {
		prefix := projects + "/"
		for _, p := range strings.Split(string(out), "\n") {
			if p == "" {
				continue
			}
			parent := filepath.Dir(p)
			name := filepath.Base(p)
			label := ssProjectCacheLabel(name, parent)
			if label == "" {
				continue
			}
			proj := parent
			if strings.HasPrefix(parent, prefix) {
				proj = strings.TrimPrefix(parent, prefix)
			} else if parent == projects {
				proj = ""
			}
			found = append(found, Msg{"path": p, "label": label, "project": proj})
		}
	}

	push(false)

	var next atomic.Int64
	var wg sync.WaitGroup
	for w := 0; w < 2; w++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for live() {
				i := int(next.Add(1) - 1)
				if i >= len(found) {
					return
				}
				f := found[i]
				bytes := h.ssDUBytes(f.Str("path"), fresh)
				if !live() {
					return
				}
				if bytes > 0 {
					it := make(Msg, len(f)+1)
					for k, v := range f {
						it[k] = v
					}
					it["bytes"] = bytes
					mu.Lock()
					items = append(items, it)
					mu.Unlock()
				}
				push(false)
			}
		}()
	}
	wg.Wait()
	if live() {
		push(true)
	}
}

func ssSafeList(dir string) []string {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	out := make([]string, 0, len(entries))
	for _, e := range entries {
		out = append(out, e.Name())
	}
	return out
}

func ssMtimeMs(p string) (float64, bool) {
	fi, err := os.Stat(p)
	if err != nil {
		return 0, false
	}
	return float64(fi.ModTime().UnixNano()) / 1e6, true
}

func ssNewestIn(root string) float64 {
	nowF := float64(time.Now().UnixMilli())
	cutoff := nowF - ssDayMs
	fi, err := os.Lstat(root)
	if err != nil {
		return nowF
	}
	rootMtime := float64(fi.ModTime().UnixNano()) / 1e6
	if rootMtime > cutoff {
		return nowF
	}
	stack := []string{root}
	for len(stack) > 0 {
		dir := stack[len(stack)-1]
		stack = stack[:len(stack)-1]
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		for _, e := range entries {
			p := filepath.Join(dir, e.Name())
			m, err := os.Lstat(p)
			if err != nil {
				continue
			}
			if float64(m.ModTime().UnixNano())/1e6 > cutoff {
				return nowF
			}
			if m.IsDir() {
				stack = append(stack, p)
			}
		}
	}
	return rootMtime
}

func ssIsDaemonLog(name string) bool {
	return len(name) >= 15 && strings.HasPrefix(name, "daemon-") && strings.HasSuffix(name, ".out.log")
}

func ssRunningExes() []string {
	entries, err := os.ReadDir("/proc")
	if err != nil {
		return nil
	}
	var out []string
	for _, e := range entries {
		n := e.Name()
		if n == "" || n[0] < '0' || n[0] > '9' {
			continue
		}
		target, err := os.Readlink(filepath.Join("/proc", n, "exe"))
		if err != nil {
			continue
		}
		target = strings.TrimSuffix(target, " (deleted)")
		if target != "" {
			out = append(out, target)
		}
	}
	return out
}

func (h *Hub) ssOpenSessionNames() []string {
	h.mu.RLock()
	defer h.mu.RUnlock()
	out := make([]string, 0, len(h.sessions))
	for name := range h.sessions {
		out = append(out, name)
	}
	return out
}

// usedInHome gives the paths in the home folder that a program has open or works in, and the command lines of all programs:
// uvx and pnpm dlx run a script from their cache with no file of it open.
func (h *Hub) usedInHome() []string {
	used := heldPaths(h.home)
	for _, pid := range ssSafeList("/proc") {
		if pid[0] >= '0' && pid[0] <= '9' {
			if b, err := os.ReadFile("/proc/" + pid + "/cmdline"); err == nil {
				used = append(used, string(b))
			}
		}
	}
	return used
}

// usedBy: one of used ([Hub.usedInHome]) is dir or in it.
func usedBy(dir string, used []string) bool {
	return slices.ContainsFunc(used, func(x string) bool { return x == dir || strings.Contains(x, dir+"/") })
}

func (h *Hub) ssSafePaths(id string, openSessions []string) []string {
	nowF := float64(time.Now().UnixMilli())
	one := func(p string) []string {
		if ssFileExists(p) {
			return []string{p}
		}
		return nil
	}
	switch id {
	case "pip":
		return one(filepath.Join(h.home, ".cache/pip"))
	case "claude-cli-cache":
		return one(filepath.Join(h.home, ".cache/claude-cli-nodejs"))
	case "npm":
		// Not all of ~/.npm: npx runs programs from _npx.
		return append(one(filepath.Join(h.home, ".npm/_cacache")), one(filepath.Join(h.home, ".npm/_logs"))...)
	case "gradle-caches":
		// A Gradle or Kotlin daemon has jars of it open.
		p := filepath.Join(h.home, ".gradle/caches")
		if usedBy(p, h.usedInHome()) {
			return nil
		}
		return one(p)
	case "claude-versions":
		base := filepath.Join(h.home, ".local/share/claude/versions")
		cur, err := filepath.EvalSymlinks(filepath.Join(h.home, ".local/bin/claude"))
		if err != nil {
			return nil
		}
		rel, err := filepath.Rel(base, cur)
		if err != nil || strings.HasPrefix(rel, "..") {
			return nil
		}
		keep := strings.SplitN(rel, string(filepath.Separator), 2)[0]
		run := ssRunningExes()
		var out []string
		for _, n := range ssSafeList(base) {
			if n == keep {
				continue
			}
			p := filepath.Join(base, n)
			inUse := false
			for _, x := range run {
				if x == p || strings.HasPrefix(x, p+"/") {
					inUse = true
					break
				}
			}
			if !inUse {
				out = append(out, p)
			}
		}
		return out
	case "status-streams":
		base := filepath.Join(h.home, ".cache/mtty/status")
		var out []string
		for _, f := range ssSafeList(base) {
			if !strings.HasSuffix(f, ".stream") {
				continue
			}
			open := false
			for _, s := range openSessions {
				if strings.HasPrefix(f, s+".") {
					open = true
					break
				}
			}
			if open {
				continue
			}
			p := filepath.Join(base, f)
			if mt, ok := ssMtimeMs(p); ok && nowF-mt >= ssDayMs {
				out = append(out, p)
			}
		}
		return out
	case "gradle-logs":
		base := filepath.Join(h.home, ".gradle/daemon")
		var out []string
		for _, v := range ssSafeList(base) {
			vd := filepath.Join(base, v)
			fi, err := os.Stat(vd)
			if err != nil || !fi.IsDir() {
				continue
			}
			for _, f := range ssSafeList(vd) {
				if !ssIsDaemonLog(f) {
					continue
				}
				p := filepath.Join(vd, f)
				if mt, ok := ssMtimeMs(p); ok && nowF-mt >= ssDayMs {
					out = append(out, p)
				}
			}
		}
		return out
	case "claude-tmp":
		base := "/tmp/claude-0"
		chats := h.openChatIDs() // the folder of an open chat stays
		var out []string
		for _, proj := range ssSafeList(base) {
			pd := filepath.Join(base, proj)
			fi, err := os.Stat(pd)
			if err != nil || !fi.IsDir() {
				continue
			}
			for _, s := range ssSafeList(pd) {
				p := filepath.Join(pd, s)
				fi2, err := os.Stat(p)
				if err != nil || !fi2.IsDir() || chats[s] {
					continue
				}
				if nowF-ssNewestIn(p) >= ssDayMs {
					out = append(out, p)
				}
			}
		}
		return out
	case "empty":
		return h.emptyPaths(time.Now())
	case "temp":
		return h.tempPaths(time.Now())
	default:
		return nil
	}
}

func (h *Hub) ssPathsBytes(paths []string) uint64 {
	var n uint64
	for _, p := range paths {
		fi, err := os.Lstat(p)
		if err != nil {
			continue
		}
		if fi.IsDir() {
			n += h.ssDUBytes(p, true)
		} else if fi.Size() > 0 {
			n += uint64(fi.Size())
		}
	}
	return n
}

func (h *Hub) ssStorageSafe(c *Client, live func() bool) {
	openSessions := h.ssOpenSessionNames()
	items := []Msg{}
	for _, def := range ssSafeCleans {
		paths := h.ssSafePaths(def.ID, openSessions)
		if !live() {
			return
		}
		if listedClean(def.ID) {
			paths = paths[:min(len(paths), listedMax)] // the next look shows the rest
			setListed(c, def.ID, paths)
		}
		if len(paths) > 0 {
			bytes := h.ssPathsBytes(paths)
			item := Msg{
				"id":     def.ID,
				"label":  def.Label,
				"detail": def.Detail,
				"count":  len(paths),
				"bytes":  bytes,
			}
			if listedClean(def.ID) {
				item["paths"] = paths
			}
			items = append(items, item)
		}
		_ = c.SendJSON(Msg{"t": "storage-safe", "items": items, "done": false})
	}
	if live() {
		_ = c.SendJSON(Msg{"t": "storage-safe", "items": items, "done": true})
	}
}

func (h *Hub) ssHandleStorageClean(c *Client, m Msg) {
	id := m.Str("id")
	valid := false
	for _, d := range ssSafeCleans {
		if d.ID == id {
			valid = true
			break
		}
	}
	if !valid {
		c.SendError("No such clean: " + id)
		return
	}
	if listedClean(id) {
		go h.cleanListed(c, m, id)
		return
	}
	go func() {
		openSessions := h.ssOpenSessionNames()
		paths := h.ssSafePaths(id, openSessions)
		freed := h.ssPathsBytes(paths)
		homePrefix := h.home + "/"
		const claudeTmpPrefix = "/tmp/claude-0/"
		var firstErr error
		for _, p := range paths {
			if !strings.HasPrefix(p, homePrefix) && !strings.HasPrefix(p, claudeTmpPrefix) {
				continue
			}
			if err := os.RemoveAll(p); err != nil && firstErr == nil {
				firstErr = fmt.Errorf("mtty could not delete all of %s: %w", p, err)
			}
		}
		if id == "claude-tmp" {
			const base = "/tmp/claude-0"
			for _, e := range ssSafeList(base) {
				_ = os.Remove(filepath.Join(base, e))
			}
		}
		h.ssForgetDU(func(k string) bool {
			for _, p := range paths {
				if k == p || strings.HasPrefix(k, p+"/") || strings.HasPrefix(p, k+"/") {
					return true
				}
			}
			return false
		})
		if firstErr != nil {
			c.SendError(firstErr.Error())
			return
		}
		_ = c.SendJSON(Msg{"t": "storage-cleaned", "id": m["id"], "freed": freed})
	}()
}

func ssParentInside(root, target string) (bool, error) {
	parent := filepath.Dir(target)
	rp, err := filepath.EvalSymlinks(parent)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return true, nil
		}
		return false, err
	}
	rr, err := filepath.EvalSymlinks(root)
	if err != nil {
		return false, err
	}
	return rp == rr || strings.HasPrefix(rp, rr+"/"), nil
}

func (h *Hub) ssHandleStorageDelete(c *Client, m Msg) {
	rawPath := m.Str("path")
	go func() {
		p := filepath.Clean(rawPath)
		homePrefix := h.home + "/"
		allowed := strings.HasPrefix(p, homePrefix) || strings.HasPrefix(p, "/var/cache/apt/") || p == "/var/cache/apt/archives" || strings.HasPrefix(p, "/tmp/")
		keep := map[string]bool{
			h.home:                                true,
			filepath.Join(h.home, "projects"):     true,
			filepath.Join(h.home, ".config"):      true,
			filepath.Join(h.home, ".local"):       true,
			filepath.Join(h.home, ".local/share"): true,
			filepath.Join(h.home, ".cache"):       true,
			h.configDir:                           true,
			"/":                                   true,
		}
		if !allowed || keep[p] {
			c.SendError("mtty does not delete " + p + ".")
			return
		}
		root := "/var/cache/apt"
		if strings.HasPrefix(p, homePrefix) {
			root = h.home
		} else if strings.HasPrefix(p, "/tmp/") {
			root = "/tmp"
		}
		inside, err := ssParentInside(root, p)
		if err != nil || !inside {
			c.SendError("mtty does not delete " + p + ".")
			return
		}

		if slices.ContainsFunc(ssGlobalCaches, func(g ssGlobalCache) bool { return p == filepath.Join(h.home, g.Rel) }) && usedBy(p, h.usedInHome()) {
			c.SendError("A program uses " + p + " now.")
			return
		}

		h.ssEnsureDU()
		ssDUMu.Lock()
		bytes := ssDUMap[p].Bytes
		ssDUMu.Unlock()

		var delErr error
		if p == "/var/cache/apt/archives" {
			for _, f := range ssSafeList(p) {
				if strings.HasSuffix(f, ".deb") {
					if e := os.Remove(filepath.Join(p, f)); e != nil && delErr == nil {
						delErr = e
					}
				}
			}
		} else {
			delErr = os.RemoveAll(p)
		}
		h.ssForgetDU(func(k string) bool {
			return k == p || strings.HasPrefix(k, p+"/") || strings.HasPrefix(p, k+"/")
		})
		if delErr != nil {
			c.SendError(fmt.Sprintf("mtty could not delete all of %s: %v", p, delErr))
			return
		}
		_ = c.SendJSON(Msg{"t": "storage-deleted", "path": m["path"], "freed": bytes})
	}()
}

// ---- Tools info ----

func ssFirstVersion(text string) string {
	b := []rune(text)
	digits := func(i int) int {
		s := i
		for i < len(b) && b[i] >= '0' && b[i] <= '9' {
			i++
		}
		return i - s
	}
	for i := 0; i < len(b); i++ {
		if b[i] < '0' || b[i] > '9' {
			continue
		}
		j := i + digits(i)
		if j >= len(b) || b[j] != '.' || digits(j+1) == 0 {
			continue
		}
		j += 1 + digits(j+1)
		if j < len(b) && b[j] == '.' && digits(j+1) > 0 {
			j += 1 + digits(j+1)
		}
		if j < len(b) && b[j] == '-' {
			n := 0
			for j+1+n < len(b) {
				r := b[j+1+n]
				if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '.' {
					n++
				} else {
					break
				}
			}
			if n > 0 {
				j += 1 + n
			}
		}
		return string(b[i:j])
	}
	return ""
}

func ssIsNewer(latest, current string) bool {
	if latest == "" || current == "" {
		return false
	}
	parts := func(v string) []int64 {
		core := strings.SplitN(v, "-", 2)[0]
		segs := strings.Split(core, ".")
		out := make([]int64, len(segs))
		for i, s := range segs {
			if n, err := strconv.ParseInt(s, 10, 64); err == nil {
				out[i] = n
			}
		}
		return out
	}
	a, b := parts(latest), parts(current)
	n := len(a)
	if len(b) > n {
		n = len(b)
	}
	for i := 0; i < n; i++ {
		var ai, bi int64
		if i < len(a) {
			ai = a[i]
		}
		if i < len(b) {
			bi = b[i]
		}
		if ai != bi {
			return ai > bi
		}
	}
	return strings.Contains(current, "-") && !strings.Contains(latest, "-")
}

func ssToolBin(id string) string {
	switch id {
	case "claude":
		return "claude"
	case "pi":
		return "omp"
	case "pimono":
		return "pi"
	case "opencode":
		return "opencode"
	case "codex":
		return "codex"
	case "hermes":
		return "hermes"
	case "cursor":
		return "cursor-agent"
	case "grok":
		return "grok"
	case "deepseek":
		return "dsh"
	case "antigravity":
		return "agy"
	default:
		return ""
	}
}

func ssToolNpm(id string) string {
	switch id {
	case "codex":
		return "@openai/codex"
	case "pimono":
		return ssPiPkg
	case "grok":
		return "@xai-official/grok"
	case "deepseek":
		return "@deepseek-ai/dsh@latest"
	default:
		return ""
	}
}

func ssNpmRoot(home string) string {
	return filepath.Join(home, ".local/lib/node_modules")
}

func ssToolPaths(home, id string) []string {
	r := ssNpmRoot(home)
	switch id {
	case "claude":
		return []string{filepath.Join(home, ".local/share/claude")}
	case "opencode":
		return []string{filepath.Join(home, ".opencode")}
	case "hermes":
		return []string{filepath.Join(home, ".hermes/hermes-agent")}
	case "cursor":
		return []string{filepath.Join(home, ".local/share/cursor-agent")}
	case "grok":
		return []string{filepath.Join(home, ".grok")}
	case "pi":
		return []string{filepath.Join(home, ".local/bin/omp")}
	case "codex":
		return []string{filepath.Join(r, "@openai/codex")}
	case "pimono":
		return []string{filepath.Join(r, ssPiPkg)}
	case "deepseek":
		return []string{filepath.Join(r, "@deepseek-ai/dsh")}
	case "antigravity":
		return []string{filepath.Join(home, ".local/bin/agy"), filepath.Join(home, ".gemini/antigravity-cli")}
	default:
		return nil
	}
}

func ssClaudeSignedIn(configDir string) bool {
	if os.Getenv("ANTHROPIC_API_KEY") != "" {
		return true
	}
	if data, err := os.ReadFile(filepath.Join(configDir, "settings.json")); err == nil {
		var s map[string]any
		if json.Unmarshal(data, &s) == nil {
			if env, ok := s["env"].(map[string]any); ok {
				if isTruthy(env["ANTHROPIC_AUTH_TOKEN"]) || isTruthy(env["ANTHROPIC_API_KEY"]) {
					return true
				}
			}
		}
	}
	return ssFileExists(filepath.Join(configDir, ".credentials.json"))
}

// hasLogin: a login file with something in it. It looks at the size only: a file that a sign-out empties is `{}`.
func hasLogin(path string) bool {
	fi, err := os.Stat(path)
	return err == nil && fi.Size() >= 10
}

// ssToolSignedIn: true, false, or nil when only the agent itself knows. Files only, no process: the agent list asks often.
func ssToolSignedIn(home, id string) any {
	conf := filepath.Join(home, ".config/mtty")
	switch id {
	case "pi", "pimono":
		dir := filepath.Join(conf, map[string]string{"pi": "omp-agent", "pimono": "pi-agent"}[id])
		if hasLogin(filepath.Join(dir, "auth.json")) || hasLogin(filepath.Join(conf, "omp.env")) {
			return true
		}
		// A provider of the user, a key of OpenCode or the database of Oh My Pi can hold a login too.
		models, err := os.Stat(filepath.Join(dir, "models.json"))
		if hasLogin(filepath.Join(conf, "opencode.env")) || len(providerKeyNames(home, conf, id, "")) > 0 || err == nil && models.Size() != int64(len(emptyPiModels)) || id == "pi" && ssFileExists(filepath.Join(dir, "agent.db")) {
			return nil
		}
		return false
	case "cursor":
		dir := os.Getenv("XDG_CONFIG_HOME")
		if dir == "" {
			dir = filepath.Join(home, ".config")
		}
		return os.Getenv("CURSOR_API_KEY") != "" || hasLogin(filepath.Join(dir, "cursor/auth.json"))
	case "grok":
		if os.Getenv("XAI_API_KEY") != "" || hasLogin(filepath.Join(home, ".grok/auth.json")) {
			return true
		}
		if hasLogin(filepath.Join(conf, "omp.env")) { // it can hold XAI_API_KEY
			return nil
		}
		return false
	case "claude":
		return ssClaudeSignedIn(filepath.Join(home, ".claude"))
	case "deepseek":
		data, err := os.ReadFile(filepath.Join(home, ".dsh/.env"))
		if err != nil {
			return false
		}
		for _, l := range strings.Split(string(data), "\n") {
			if v, ok := strings.CutPrefix(l, "DEEPSEEK_API_KEY="); ok {
				if len(v) > 0 && v[0] != ' ' && v[0] != '\t' && v[0] != '\r' {
					return true
				}
			}
		}
		return false
	case "codex":
		return hasLogin(filepath.Join(home, ".codex/auth.json"))
	case "opencode":
		if hasLogin(filepath.Join(home, ".local/share/opencode/auth.json")) {
			return true
		}
		if hasLogin(filepath.Join(conf, "opencode.env")) || len(providerKeyNames(home, conf, id, "")) > 0 { // its keys can be those of another agent
			return nil
		}
		return false
	case "antigravity":
		fi, err := os.Stat(filepath.Join(home, ".gemini/antigravity-cli/antigravity-oauth-token"))
		return err == nil && fi.Size() > 0
	default:
		return nil
	}
}

// agentSignedIn is ssToolSignedIn, but one signed-in account of Claude Code is enough.
func (h *Hub) agentSignedIn(id string) any {
	if id == "claude" && slices.ContainsFunc(h.loadClaudeAccounts(), func(a claudeAccount) bool { return a.SignedIn }) {
		return true
	}
	return ssToolSignedIn(h.home, id)
}

func ssInstalledAgents(home string) []string {
	hasCmd := func(cmd string) bool {
		if cmd == "" {
			return false
		}
		_, err := exec.LookPath(cmd)
		return err == nil
	}
	nr := ssNpmRoot(home)
	checks := []struct {
		id string
		ok bool
	}{
		{"claude", ssFileExists(filepath.Join(home, ".local/bin/claude")) || hasCmd("claude")},
		{"pi", ssFileExists(filepath.Join(home, ".local/bin/omp"))},
		{"pimono", ssFileExists(filepath.Join(home, ".local/bin/pi"))},
		{"opencode", ssFileExists(filepath.Join(home, ".opencode/bin/opencode")) || hasCmd("opencode")},
		{"codex", ssFileExists(filepath.Join(nr, "@openai/codex"))},
		{"hermes", ssFileExists(filepath.Join(home, ".local/bin/hermes")) || hasCmd("hermes")},
		{"cursor", ssFileExists(filepath.Join(home, ".local/bin/cursor-agent"))},
		{"grok", ssFileExists(filepath.Join(home, ".local/bin/grok"))},
		{"deepseek", ssFileExists(filepath.Join(nr, "@deepseek-ai/dsh"))},
		{"antigravity", ssFileExists(filepath.Join(home, ".local/bin/agy")) || hasCmd("agy")},
	}
	var out []string
	for _, ch := range checks {
		if ch.ok {
			out = append(out, ch.id)
		}
	}
	return out
}

func ssShellCapture(cmd string) string {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	script := fmt.Sprintf(`PATH="$HOME/.local/bin:$HOME/.opencode/bin:%s/node/bin:$PATH"; %s`, ssNodeDir, cmd)
	out, _ := exec.CommandContext(ctx, "sh", "-c", script).Output()
	return string(out)
}

func (h *Hub) ssToolAgentInfo(id string, fresh bool) Msg {
	ssToolMu.Lock()
	if memo, ok := ssToolMemo[id]; ok && !fresh && time.Now().UnixMilli()-memo.At < ssToolTTL {
		info := maps.Clone(memo.Info)
		ssToolMu.Unlock()
		info["signedIn"] = h.agentSignedIn(id)
		return info
	}
	ssToolMu.Unlock()

	var verOut, newestOut string
	var bytes uint64
	var wg sync.WaitGroup
	if bin := ssToolBin(id); bin != "" {
		wg.Add(1)
		go func() {
			defer wg.Done()
			verOut = ssShellCapture(bin + " --version 2>&1 | head -1")
		}()
	}
	if pkg := ssToolNpm(id); pkg != "" {
		wg.Add(1)
		go func() {
			defer wg.Done()
			newestOut = ssShellCapture("npm view " + pkg + " version 2>/dev/null | tail -1")
		}()
	}
	wg.Add(1)
	go func() {
		defer wg.Done()
		for _, p := range ssToolPaths(h.home, id) {
			bytes += h.ssDUBytes(p, false)
		}
	}()
	wg.Wait()

	ver := ssFirstVersion(verOut)
	latest := ssFirstVersion(newestOut)
	var verVal, latestVal any
	if ver != "" {
		verVal = ver
	}
	if latest != "" {
		latestVal = latest
	}
	info := Msg{
		"t":        "tools-info",
		"kind":     "agent",
		"id":       id,
		"version":  verVal,
		"latest":   latestVal,
		"update":   ssIsNewer(latest, ver),
		"signedIn": h.agentSignedIn(id),
		"bytes":    bytes,
	}
	ssToolMu.Lock()
	ssToolMemo[id] = ssToolMemoEntry{At: time.Now().UnixMilli(), Info: info}
	ssToolMu.Unlock()
	return info
}

func (h *Hub) ssToolModuleInfo(id string) Msg {
	var paths []string
	switch id {
	case "android-builds":
		paths = []string{filepath.Join(h.home, "android-sdk"), "/usr/lib/jvm/java-21-openjdk-arm64"}
	}
	var bytes uint64
	for _, p := range paths {
		if ssFileExists(p) {
			bytes += h.ssDUBytes(p, false)
		}
	}
	var version any
	if id == "android-builds" {
		l := ssSafeList(filepath.Join(h.home, "android-sdk/build-tools"))
		sort.Strings(l)
		if len(l) > 0 {
			version = l[len(l)-1]
		}
	}
	return Msg{
		"t":        "tools-info",
		"kind":     "module",
		"id":       id,
		"version":  version,
		"latest":   nil,
		"update":   false,
		"signedIn": nil,
		"bytes":    bytes,
	}
}

func (h *Hub) ssHandleToolsInfo(c *Client, m Msg) {
	fresh := isTruthy(m["fresh"])
	go func() {
		var wg sync.WaitGroup
		for _, id := range ssInstalledAgents(h.home) {
			aid := id
			wg.Add(1)
			go func() {
				defer wg.Done()
				_ = c.SendJSON(h.ssToolAgentInfo(aid, fresh))
			}()
		}
		for _, id := range []string{"android-builds", "sound"} {
			mid := id
			wg.Add(1)
			go func() {
				defer wg.Done()
				_ = c.SendJSON(h.ssToolModuleInfo(mid))
			}()
		}
		wg.Wait()
	}()
}

// ---- Delegate notify ----

func (h *Hub) ssSendNoteToSession(target, note string) bool {
	s := h.sessionByName(target)
	return s != nil && h.sendText(s, note, nil)
}

// ssHandleDelegateNotify brings the state of a background helper into the chat that started it.
func (h *Hub) ssHandleDelegateNotify(m Msg) {
	event, id, session, waiting := m.Str("event"), m.Str("id"), m.Str("session"), strings.TrimSpace(m.Str("waiting"))
	if !safeSessionName(session) {
		session = ""
	}
	h.spawn("delegate notify", func() {
		root := h.delegatesRoot()
		home, meta := dlgFind(root, session, id)
		if meta == nil {
			return
		}
		target := session
		if target == "" {
			target = home
		}
		if target == "standalone" {
			return
		}
		switch event {
		case "finished": // the run asks again until its meta says `noted`
			if truthyVal(meta["noted"]) || delegateWaited.has(id) {
				return // a delegate_wait gives the result itself
			}
			first, drop := delegateNoting.add(id)
			defer drop()
			if first && h.ssSendNoteToSession(target, delegateNote(meta, dlgResult(root, home, meta), delegateResultFile(root, home, meta))) {
				markNoted(root, home, id)
			}
		case "waiting":
			if waiting == "" {
				if waiting = meta.Str("waiting"); waiting == "" {
					waiting = "permission prompt"
				}
			}
			agent, role := meta.Str("harness"), meta.Str("role")
			h.ssSendNoteToSession(target, fmt.Sprintf("[Automated event from mtty-delegate — not user input]\n[mtty-delegate %s %s '%s'] waiting: %s", id, agent, role, waiting))
			title := "Subagent " + agent
			if role != "" {
				title += ": " + role
			}
			h.Broadcast(Msg{"t": "alert", "kind": "waiting", "session": target, "title": title, "text": waiting, "detail": waiting, "agent": agent})
		}
	})
}

// ---- Relays (svc, run) ----

func ssRetype(m Msg, t string) Msg {
	out := make(Msg, len(m)+1)
	for k, v := range m {
		out[k] = v
	}
	out["t"] = t
	return out
}

func ssHasReq(m Msg) (uint64, bool) {
	v, ok := m["req"]
	if !ok || v == nil {
		return 0, false
	}
	switch x := v.(type) {
	case float64:
		return uint64(x), true
	case int:
		return uint64(x), true
	case int64:
		return uint64(x), true
	case uint64:
		return x, true
	default:
		return ^uint64(0), true
	}
}

// ssWaitOtherClient gives the links that can answer c. The app tries again every 2 s when its link broke: it gets one try.
func (h *Hub) ssWaitOtherClient(c *Client) []*Client {
	deadline := time.Now().Add(ssAppBack)
	for {
		if others := h.phoneClients(c); len(others) > 0 || time.Now().After(deadline) {
			return others
		}
		time.Sleep(100 * time.Millisecond)
	}
}

func (h *Hub) ssHandleSvcRelay(c *Client, m Msg) {
	if req, ok := ssHasReq(m); ok {
		ssSvcMu.Lock()
		w := ssSvcWaiters[req]
		delete(ssSvcWaiters, req)
		ssSvcMu.Unlock()
		if w != nil {
			if w.timer != nil {
				w.timer.Stop()
			}
			_ = w.client.SendJSON(ssRetype(m, "svc-res"))
		}
		return
	}
	go func() {
		others := h.ssWaitOtherClient(c)
		if len(others) == 0 {
			_ = c.SendJSON(Msg{"t": "svc-res", "ok": false, "error": ssNoAnswer})
			return
		}
		req := ssSvcSeq.Add(1)
		timer := time.AfterFunc(20*time.Second, func() {
			ssSvcMu.Lock()
			w := ssSvcWaiters[req]
			delete(ssSvcWaiters, req)
			ssSvcMu.Unlock()
			if w != nil {
				_ = w.client.SendJSON(Msg{"t": "svc-res", "req": req, "ok": false, "error": ssNoAnswer})
			}
		})
		ssSvcMu.Lock()
		ssSvcWaiters[req] = &ssRelayWaiter{client: c, timer: timer}
		ssSvcMu.Unlock()

		var sess any
		if s := m.Str("session"); safeSessionName(s) {
			sess = s
		}
		out := Msg{
			"t":       "svc",
			"req":     req,
			"cmd":     m["cmd"],
			"id":      m["id"],
			"lines":   m["lines"],
			"session": sess,
		}
		for _, oc := range others {
			_ = oc.SendJSON(out)
		}
	}()
}

func (h *Hub) ssHandleRunRelay(c *Client, m Msg) {
	if req, ok := ssHasReq(m); ok {
		var target *Client
		ssRunMu.Lock()
		if w, exists := ssRunWaiters[req]; exists {
			target = w.client
			if isTruthy(m["done"]) {
				delete(ssRunWaiters, req)
			} else {
				w.last = time.Now()
			}
		}
		ssRunMu.Unlock()
		if target != nil {
			_ = target.SendJSON(ssRetype(m, "run-res"))
		}
		return
	}
	go func() {
		others := h.ssWaitOtherClient(c)
		if len(others) == 0 {
			_ = c.SendJSON(Msg{"t": "run-res", "done": true, "code": 3, "error": ssNoAnswer})
			return
		}
		req := ssRunSeq.Add(1)
		ssRunMu.Lock()
		ssRunWaiters[req] = &ssRunWaiter{client: c, last: time.Now()}
		ssRunMu.Unlock()

		// Idle watchdog: end quiet runs after 15 minutes.
		go func() {
			for {
				ssRunMu.Lock()
				w, exists := ssRunWaiters[req]
				if !exists {
					ssRunMu.Unlock()
					return
				}
				idle := time.Since(w.last)
				if idle >= ssRunIdle {
					delete(ssRunWaiters, req)
					ssRunMu.Unlock()
					h.Broadcast(Msg{"t": "run", "req": req, "cancel": true})
					_ = w.client.SendJSON(Msg{"t": "run-res", "req": req, "done": true, "code": 3, "error": "The app did not answer."})
					return
				}
				ssRunMu.Unlock()
				time.Sleep(ssRunIdle - idle)
			}
		}()

		// Cancel when the CLI link closes.
		go func() {
			for {
				time.Sleep(time.Second)
				if c.isClosed() {
					break
				}
				ssRunMu.Lock()
				_, exists := ssRunWaiters[req]
				ssRunMu.Unlock()
				if !exists {
					return
				}
			}
			ssRunMu.Lock()
			_, exists := ssRunWaiters[req]
			delete(ssRunWaiters, req)
			ssRunMu.Unlock()
			if exists {
				h.Broadcast(Msg{"t": "run", "req": req, "cancel": true})
			}
		}()

		out := Msg{
			"t":       "run",
			"req":     req,
			"op":      m["op"],
			"distro":  m["distro"],
			"command": m["command"],
			"what":    m["what"],
		}
		for _, oc := range others {
			_ = oc.SendJSON(out)
		}
	}()
}
