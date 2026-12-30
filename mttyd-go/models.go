package main

// The model lists of the agents as the app shows them (`models`): the port of agents/modellist.rs.

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"maps"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

var modelsDevURL = "https://models.dev/api.json"

var acpModelInfo = map[string]string{
	"opencode":    "The models of the accounts you connected, and the free models. Connect more in Settings, OpenCode accounts.",
	"codex":       "Codex models need your Codex sign-in.",
	"hermes":      "The models of your last Hermes chat. Hermes sets its provider in `hermes model`.",
	"antigravity": "The models of your last Antigravity chat. Orchestrator uses the Planner and Executor in Settings.",
	"deepseek":    "The models of your last DeepSeek chat. Set providers in ~/.dsh/cordis.patch.yml.",
	"cursor":      "The models of your last Cursor chat. Cursor needs a Cursor sign-in: Settings, Agents, Cursor, Sign In.",
	"grok":        "The models of your last Grok chat. Grok needs a sign-in: Settings, Agents, Grok, Sign In.",
}

// modelCache is the last good list of an agent that costs a process or a download. It is on disk too.
type modelCache struct {
	At    int64 `json:"at"` // ms: the start of its load
	List  []Msg `json:"list"`
	tried int64 // ms: the end of the last load, also of a failed one. 0: none since the start of mttyd
	path  string
}

// modelLoad is one load that runs. All who ask meanwhile wait for it, when there is no list yet.
type modelLoad struct {
	done chan struct{}
	list []Msg
}

const (
	modelsKeep = 10 * time.Minute // an older list still shows, and a new one loads behind it
	modelsNone = time.Minute      // after a load that found nothing
)

var (
	modelsMu      sync.Mutex // never held during a load
	modelCaches   = map[string]modelCache{}
	modelLoads    = map[string]*modelLoad{}
	modelsCleared int64 // ms: a list from before counts no more
)

// clearModelCache: a new key can add models. A load that runs now has the old keys: its list is not kept.
func clearModelCache() {
	modelsMu.Lock()
	defer modelsMu.Unlock()
	modelsCleared = nowMs()
	for _, c := range modelCaches {
		_ = os.Remove(c.path)
	}
	clear(modelCaches)
	clear(modelLoads)
}

// newestFile is the time of the last change of files (ms).
func newestFile(files []string) (at int64) {
	for _, f := range files {
		if st, err := os.Stat(f); err == nil {
			at = max(at, st.ModTime().UnixMilli())
		}
	}
	return at
}

// cachedModels gives the kept list of an agent at once. An old one loads again in the background, and the app gets the new
// list when it is another. A change in the config files drops the list; one in the logins (a token that renews) only makes it old.
func (h *Hub) cachedModels(harness string, config, logins []string, load func() []Msg) []Msg {
	key := h.home + "/" + harness
	modelsMu.Lock()
	c, ok := modelCaches[key]
	if !ok {
		c.path = filepath.Join(h.cacheDir, "list-"+harness+".json")
		ceReadJSON(c.path, &c)
	}
	if c.At < max(modelsCleared, newestFile(config)) {
		c = modelCache{path: c.path}
	}
	keep := modelsKeep
	if len(c.List) == 0 {
		keep = modelsNone
	}
	l := modelLoads[key]
	if l == nil && (c.tried < newestFile(logins) || nowMs()-c.tried >= keep.Milliseconds()) {
		l = &modelLoad{done: make(chan struct{})}
		modelLoads[key] = l
		h.spawn("model list", func() { h.loadModels(harness, key, c, l, load) })
	}
	modelsMu.Unlock()
	list := c.List
	if len(list) == 0 && l != nil {
		<-l.done
		list = l.list
	}
	return append([]Msg{}, list...)
}

func (h *Hub) loadModels(harness, key string, old modelCache, l *modelLoad, load func() []Msg) {
	start := nowMs()
	var list []Msg
	defer func() { // also after a panic: the others wait
		modelsMu.Lock()
		if l.list = list; len(list) == 0 {
			l.list = old.List // a failed read keeps the old list
		}
		now := modelLoads[key] == l
		if now {
			delete(modelLoads, key)
			modelCaches[key] = modelCache{start, l.list, nowMs(), old.path}
			if len(list) > 0 {
				_ = ceWriteJSONAtomic(old.path, modelCaches[key])
			}
		}
		modelsMu.Unlock()
		close(l.done)
		was, _ := json.Marshal(old.List)
		is, _ := json.Marshal(l.list)
		if now && len(old.List) > 0 && string(was) != string(is) {
			m := h.modelsForHarness(harness)
			m["t"] = "models"
			h.Broadcast(m)
		}
	}()
	list = load()
}

// levelNames are the levels of an agent, in its order. The app sends a level back, and it becomes a word of a command: one
// that effortRe refuses stays out.
func levelNames(names []string) []string {
	out := []string{}
	for _, n := range names {
		if effortRe.MatchString(n) && !slices.Contains(out, n) {
			out = append(out, n)
		}
	}
	return out
}

// toldLevels reads a list of levels. nil: there is none, so nobody knows them. Empty: the model has no levels.
func toldLevels(v any) []string {
	switch l := v.(type) {
	case []string:
		return levelNames(l)
	case []any:
		return levelNames(strList(l))
	}
	return nil
}

// findModel gives the row of a model id as a session names it: with a date or "[1m]", or without its provider. nil: none.
func findModel(list []Msg, id string) Msg {
	bare := datedRe.ReplaceAllString(wideRe.ReplaceAllString(id, ""), "")
	for _, fits := range []func(string) bool{
		func(m string) bool { return m == id },
		func(m string) bool {
			return m == bare || strings.HasPrefix(id, "claude-"+m+"-") || strings.HasSuffix(m, "/"+id)
		},
	} {
		if i := slices.IndexFunc(list, func(r Msg) bool { return id != "" && r.Str("id") != "" && fits(r.Str("id")) }); i >= 0 {
			return list[i]
		}
	}
	return nil
}

// effortsOf gives the levels that an agent offers for a model ("": the one of its settings). nil: it told none.
func (h *Hub) effortsOf(harness, model string) []string {
	m := h.modelsForHarness(harness)
	if model == "" {
		if l := toldLevels(m["efforts"]); len(l) > 0 {
			return l
		}
		return nil
	}
	list, _ := m["list"].([]Msg)
	return toldLevels(findModel(list, model)["efforts"])
}

// keptEffort gives the level of a chat for a new program of its agent, or "" when the model does not have it there.
func (h *Hub) keptEffort(harness, model, effort string) string {
	if !effortRe.MatchString(effort) {
		return ""
	}
	if l := h.effortsOf(harness, model); l != nil && !slices.Contains(l, effort) {
		return ""
	}
	return effort
}

func (h *Hub) modelsForHarness(harness string) Msg {
	return h.withDefaultEffort(harness, h.modelList(harness))
}

var codexEffortRe = regexp.MustCompile(`^\s*(model_reasoning_effort|profile|model)\s*=\s*["']([^"']*)["']`)

// withDefaultEffort adds the level that a chat runs at when it names none: `defaultEffort` of the answer from the settings of
// the agent, that of a row from its model. Only what the files say; Oh My Pi mixes its setting with its models, so it has none.
// `efforts` of the answer are the levels of the model that the settings name: what a chat with no model of its own takes.
func (h *Hub) withDefaultEffort(harness string, m Msg) Msg {
	perModel := map[string]string{}
	own, known, model := "", true, ""
	switch {
	case h.isClaude(harness):
		var set struct {
			EffortLevel, MaxEffortLevel, Model string
			Env                                map[string]any
			ModelSettings                      map[string]struct{ MaxEffortLevel string }
		}
		ceReadJSON(filepath.Join(h.claudeDir(harness), "settings.json"), &set)
		env, _ := set.Env["CLAUDE_CODE_EFFORT_LEVEL"].(string)
		own, model = cmp.Or(env, os.Getenv("CLAUDE_CODE_EFFORT_LEVEL"), set.EffortLevel), set.Model
		known = set.MaxEffortLevel == "" // a cap changes the level
		for _, s := range set.ModelSettings {
			known = known && s.MaxEffortLevel == ""
		}
	case harness == "codex":
		b, _ := os.ReadFile(filepath.Join(h.home, ".codex/config.toml"))
		for line := range strings.Lines(string(b)) {
			if strings.HasPrefix(strings.TrimSpace(line), "[") {
				break // the keys of a table
			}
			f := codexEffortRe.FindStringSubmatch(line)
			switch {
			case f == nil:
			case f[1] == "profile":
				known = false // a profile can have a level and a model of its own
			case f[1] == "model":
				model = f[2]
			default:
				own = f[2]
			}
		}
		if !known {
			model = ""
		}
	case harness == "pimono":
		var set struct {
			DefaultThinkingLevel, DefaultProvider, DefaultModel string
			ModelThinkingLevels                                 map[string]string
		}
		ceReadJSON(filepath.Join(h.apPiDir(), "settings.json"), &set)
		own, perModel = set.DefaultThinkingLevel, set.ModelThinkingLevels
		if set.DefaultModel != "" {
			model = set.DefaultProvider + "/" + set.DefaultModel
		}
	case harness == "opencode":
		// "provider/model#variant" is the model of a new chat with its variant.
		id, _ := apReadJSONSilent(h.apOpenCodeFile())["model"].(string)
		var variant string
		if model, variant, _ = strings.Cut(id, "#"); variant != "" {
			perModel[model] = variant
		}
	default:
		return m
	}
	list, _ := m["list"].([]Msg)
	if l := toldLevels(findModel(list, model)["efforts"]); l != nil {
		m["efforts"] = l
	}
	out := slices.Clone(list)
	for i, row := range out {
		level := perModel[row.Str("id")]
		if len(perModel) > 0 {
			level = cmp.Or(level, own) // the app puts the level of the answer first: here the rows have it
		}
		if level != "" || !known {
			out[i] = maps.Clone(row)
			delete(out[i], "defaultEffort")
			if known {
				out[i]["defaultEffort"] = level
			}
		}
	}
	m["list"] = out
	if own != "" && known && len(perModel) == 0 {
		m["defaultEffort"] = own
	}
	return m
}

func (h *Hub) modelList(harness string) Msg {
	list, ready, info := []Msg{}, true, ""
	preset := slices.IndexFunc(acpPresets, func(p acpPreset) bool { return p.Key == harness })
	switch {
	case harness == "openrouter":
		info = "Free OpenRouter models that can call tools. Set the OpenRouter key in Settings."
		var set struct{ Env map[string]any }
		ceReadJSON(filepath.Join(h.claudeDir(harness), "settings.json"), &set)
		key, _ := set.Env["ANTHROPIC_AUTH_TOKEN"].(string)
		if ready = key != ""; ready {
			list = h.cachedModels(harness, nil, nil, openRouterModels)
		}
	case h.isClaude(harness):
		list, ready = claudeModels(h.claudeDir(harness)), ssClaudeSignedIn(h.claudeDir(harness))
	case harness == "pi" || harness == "pimono":
		info = "Set a key for a provider in Settings, section Pi providers."
		bin, script, dir := "omp", "omp.sh", h.apOmpDir()
		if harness == "pimono" {
			bin, script, dir, info = "pi", "pimono.sh", h.apPiDir(), "pi uses the keys of Settings, section Pi providers."
		}
		if pathExists(filepath.Join(h.home, ".local/bin", bin)) {
			list = h.cachedModels(harness, []string{filepath.Join(dir, "models.json"), filepath.Join(dir, "models.yml"), filepath.Join(dir, "models.yaml"),
				filepath.Join(h.configDir, "opencode.env"), filepath.Join(h.configDir, "omp.env")}, []string{filepath.Join(dir, "auth.json")},
				func() []Msg { return piModels(harness, filepath.Join(h.configDir, script)) })
		}
		ready = len(list) > 0
	case harness == "codex":
		list, info = codexModels(h.home), acpModelInfo[harness]
	case harness == "opencode":
		return h.openCodeModels()
	case preset >= 0:
		p := acpPresets[preset]
		var rows []Msg
		ceReadJSON(filepath.Join(h.cacheDir, p.Slug+"-models.json"), &rows)
		if len(rows) == 0 {
			break
		}
		info = acpModelInfo[harness]
		efforts := learnedEfforts(rows)
		for _, m := range rows {
			name := m.Str("name")
			if name == "" {
				name = m.Str("id")
			}
			row := acpModelLabel(name, p.Name)
			row["id"], row["usable"] = m["id"], true
			if e, ok := efforts[m.Str("id")]; ok {
				row["efforts"] = e
			}
			list = append(list, row)
		}
	}
	resp := Msg{"harness": harness, "list": list, "efforts": []string{}, "ready": ready}
	if info != "" {
		resp["info"] = info
	}
	return resp
}

// learnedEfforts gives the levels of each model as the bridge learned them ("told"). An older bridge gave the levels of the
// model in use to all of them: a file with the same levels on each row tells nothing.
func learnedEfforts(rows []Msg) map[string][]string {
	out, old, seen := map[string][]string{}, map[string][]string{}, map[string]bool{}
	for _, r := range rows {
		l := toldLevels(r["efforts"])
		if l == nil {
			continue
		}
		if r["told"] == true {
			out[r.Str("id")] = l
		} else {
			old[r.Str("id")] = l
			seen[strings.Join(l, " ")] = true
		}
	}
	if len(seen) > 1 {
		maps.Copy(out, old)
	}
	return out
}

// ceReadJSON fills v from a file; false when there is no file or it is not that shape.
func ceReadJSON(path string, v any) bool {
	b, err := os.ReadFile(path)
	return err == nil && json.Unmarshal(b, v) == nil
}

// claudeModels reads the newest model catalog that Claude Code saved.
func claudeModels(dir string) []Msg {
	type catalog struct {
		FetchedAt float64
		Catalog   struct {
			Config struct {
				Models []struct {
					ID, Name, Section, Description string
					Badge                          struct{ Message string }
					Runtime                        struct {
						Levels  []string `json:"effort_levels"`
						Default string   `json:"default_effort"`
					}
				}
			}
		}
	}
	var best catalog
	files, _ := filepath.Glob(filepath.Join(dir, "cache/model-catalog/*-cc.json"))
	for _, f := range files {
		base := filepath.Base(f)
		var c catalog
		if strings.HasPrefix(base, "tok-") || strings.HasPrefix(base, "published") || !ceReadJSON(f, &c) {
			continue
		}
		if c.Catalog.Config.Models != nil && (best.Catalog.Config.Models == nil || c.FetchedAt > best.FetchedAt) {
			best = c
		}
	}
	out := []Msg{}
	if best.Catalog.Config.Models == nil {
		// Claude Code has not saved its catalog yet: the models of the last one that we saw, with their levels.
		for _, m := range [][3]string{{"claude-opus-5-6", "Opus 5.6"}, {"claude-sonnet-5-6", "Sonnet 5.6"}, {"claude-fable-5-2", "Fable 5.2"}, {"claude-haiku-5-5", "Haiku 5.5"},
			{"claude-opus-5-5", "Opus 5.5", "Older models"}, {"claude-sonnet-5-5", "Sonnet 5.5", "Older models"}} {
			out = append(out, Msg{"id": m[0], "name": m[1], "group": m[2], "note": "", "efforts": []string{"low", "medium", "high", "xhigh", "max"}, "defaultEffort": "medium"})
		}
		return out
	}
	for _, m := range best.Catalog.Config.Models {
		if m.ID == "" || m.Name == "" {
			continue
		}
		group := "Older models"
		if m.Section == "main" {
			group = ""
		}
		note := slices.DeleteFunc([]string{m.Badge.Message, m.Description}, func(s string) bool { return s == "" })
		row := Msg{"id": m.ID, "name": m.Name, "group": group, "note": strings.Join(note, " · "), "efforts": levelNames(m.Runtime.Levels)}
		if m.Runtime.Default != "" {
			row["defaultEffort"] = m.Runtime.Default
		}
		out = append(out, row)
	}
	return out
}

// codexModels: Codex keeps its own models in ~/.codex/models_cache.json (it fills it after a sign-in).
func codexModels(home string) []Msg {
	var cache struct {
		Models []struct {
			Slug, Visibility string
			DisplayName      string                    `json:"display_name"`
			Levels           []struct{ Effort string } `json:"supported_reasoning_levels"`
			Default          string                    `json:"default_reasoning_level"`
		}
	}
	ceReadJSON(filepath.Join(home, ".codex/models_cache.json"), &cache)
	out := []Msg{}
	for _, m := range cache.Models {
		if m.Visibility != "list" || m.Slug == "" {
			continue
		}
		efforts := []string{}
		for _, l := range m.Levels {
			efforts = append(efforts, l.Effort)
		}
		name := m.DisplayName
		if name == "" {
			name = m.Slug
		}
		row := Msg{"id": m.Slug, "name": name, "group": "Codex", "note": "", "usable": true, "efforts": levelNames(efforts)}
		if m.Default != "" {
			row["defaultEffort"] = m.Default
		}
		out = append(out, row)
	}
	return out
}

func fetchModelJSON(url string, timeout time.Duration, v any) bool {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return false
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		return false
	}
	defer res.Body.Close()
	return res.StatusCode == 200 && json.NewDecoder(io.LimitReader(res.Body, 32<<20)).Decode(v) == nil
}

type devModel struct {
	Name     *string
	Cost     struct{ Input, Output *float64 }
	Limit    struct{ Context float64 }
	Provider struct{ Npm string }

	Reasoning bool
	Options   []struct {
		Type   string
		Values []any
	} `json:"reasoning_options"`
}

// The kept levels of a model that reasons but names no levels.
const (
	effortBudget = "budget" // a token budget: OpenCode names two variants
	effortFixed  = "fixed"
)

// budgetPackages: for these OpenCode makes the variants "high" and "max" from a token budget (packages/core/src/variant.ts).
var budgetPackages = map[string]bool{
	"@ai-sdk/anthropic": true, "@ai-sdk/google": true, "@ai-sdk/google-vertex/anthropic": true, "@ai-sdk/amazon-bedrock": true,
	"@ai-sdk/gateway": true, "@ai-sdk/cohere": true, "@openrouter/ai-sdk-provider": true,
}

// levels gives the reasoning levels as models.dev names them. Empty: no reasoning. nil: it does not tell.
func (m devModel) levels(npm string) []string {
	if !m.Reasoning {
		return []string{}
	}
	if m.Options == nil {
		return nil
	}
	kind := effortFixed
	for _, o := range m.Options {
		var values []string
		for _, v := range o.Values {
			if s, _ := v.(string); s != "" && s != "default" {
				values = append(values, s)
			}
		}
		if o.Type == "effort" && len(values) > 0 {
			return values
		}
		if o.Type == "budget_tokens" && budgetPackages[cmp.Or(m.Provider.Npm, npm)] {
			kind = effortBudget
		}
	}
	return []string{kind}
}

// setOpenCodeEfforts gives a row the variants of its model by models.dev, for an OpenCode that does not tell them.
func setOpenCodeEfforts(row Msg, levels []string) {
	switch {
	case levels == nil: // not known
	case len(levels) == 0 || levels[0] == effortFixed:
		row["efforts"] = []string{}
	case levels[0] == effortBudget:
		row["efforts"] = []string{"default", "high", "max"}
	default:
		row["efforts"] = openCodeLevels(levels)
	}
}

// openCodeLevels are the variants of a model. "default" goes back to none of them.
func openCodeLevels(variants []string) []string {
	if len(variants) == 0 {
		return []string{}
	}
	return levelNames(append([]string{"default"}, variants...))
}

func (m devModel) free() bool {
	return m.Cost.Input != nil && m.Cost.Output != nil && *m.Cost.Input == 0 && *m.Cost.Output == 0
}

func contextNote(n float64) string {
	if n <= 0 {
		return ""
	}
	if n >= 1e6 {
		return strings.TrimSuffix(fmt.Sprintf("%.1f", n/1e6), ".0") + "M context"
	}
	return fmt.Sprintf("%.0fK context", n/1000)
}

type goModelFile struct {
	At      int64               `json:"at"`
	List    []Msg               `json:"list"`
	Efforts map[string][]string `json:"efforts"`
}

// goModels is the live catalog of models.dev, the source OpenCode itself uses, kept 1 h and on disk. "Go plan": the
// models of the Go subscription. "Free": models with no price. A route of "anthropic" or "chat" is usable by Claude Code.
// The second result has the levels of the models of all providers, by provider/id; nil in a file of an older mttyd,
// which counts as old.
func (h *Hub) goModels() ([]Msg, map[string][]string) {
	var saved goModelFile
	ceReadJSON(filepath.Join(h.cacheDir, "go-models.json"), &saved)
	if len(saved.List) > 0 && saved.Efforts != nil && nowMs()-saved.At < 3_600_000 {
		return saved.List, saved.Efforts
	}
	type provider struct {
		Npm    string
		Models map[string]devModel
	}
	var api map[string]json.RawMessage
	var goPlan, zen provider
	list, efforts := []Msg{}, map[string][]string{}
	if fetchModelJSON(modelsDevURL, 8*time.Second, &api) {
		for name, raw := range api {
			var p provider
			_ = json.Unmarshal(raw, &p)
			for id, m := range p.Models {
				if l := m.levels(p.Npm); l != nil {
					efforts[name+"/"+id] = l
				}
			}
		}
		_ = json.Unmarshal(api["opencode-go"], &goPlan)
		_ = json.Unmarshal(api["opencode"], &zen)
		row := func(id string, m devModel, group, prov string) Msg {
			var name, window any
			if m.Name != nil {
				name = *m.Name
			}
			if m.Limit.Context != 0 {
				window = m.Limit.Context
			}
			note := []string{}
			if m.free() {
				note = append(note, "free")
			} else if m.Cost.Input != nil && m.Cost.Output != nil {
				note = append(note, fmt.Sprintf("$%v in · $%v out", *m.Cost.Input, *m.Cost.Output))
			}
			if c := contextNote(m.Limit.Context); c != "" {
				note = append(note, c)
			}
			return Msg{"id": id, "name": name, "group": group, "note": strings.Join(note, " · "), "context": window, "provider": prov}
		}
		for _, id := range slices.Sorted(maps.Keys(goPlan.Models)) {
			m := goPlan.Models[id]
			npm := m.Provider.Npm
			if npm == "" {
				npm = goPlan.Npm
			}
			var route any
			switch npm {
			case "@ai-sdk/anthropic":
				route = "anthropic"
			case "@ai-sdk/openai-compatible", "":
				route = "chat"
			}
			group := "Go plan"
			if m.free() {
				group = "Free"
			}
			r := row(id, m, group, "opencode-go")
			r["route"], r["usable"] = route, route != nil
			list = append(list, r)
		}
		for _, id := range slices.Sorted(maps.Keys(zen.Models)) {
			if m := zen.Models[id]; m.free() && !slices.ContainsFunc(list, func(r Msg) bool { return r["id"] == id }) {
				r := row(id, m, "Free", "opencode")
				r["usable"] = false
				list = append(list, r)
			}
		}
	}
	if len(list) > 0 {
		// Go plan first, then the usable models.
		rank := func(r Msg) int {
			n := 0
			if r["group"] != "Go plan" {
				n = 2
			}
			if r["usable"] != true {
				n++
			}
			return n
		}
		slices.SortStableFunc(list, func(a, b Msg) int { return rank(a) - rank(b) })
		_ = ceWriteJSONAtomic(filepath.Join(h.cacheDir, "go-models.json"), goModelFile{nowMs(), list, efforts})
		return list, efforts
	}
	if len(saved.List) > 0 {
		return saved.List, saved.Efforts
	}
	for _, m := range [][2]string{{"qwen3.8-max", "Qwen3.8 Max"}, {"qwen3.8-flash", "Qwen3.8 Flash"}, {"minimax-m3", "MiniMax-M3"}, {"claude-haiku-5-5", "Haiku 5.5"}} {
		list = append(list, Msg{"id": m[0], "name": m[1], "group": "Go plan", "note": "", "usable": true, "route": "anthropic"})
	}
	return list, nil
}

var (
	ocIDRe      = regexp.MustCompile(`^[\p{L}\p{N}_.-]+/\S*$`)
	ocGroupName = map[string]string{"opencode-go": "Go plan", "opencode": "OpenCode Zen"}
)

// openCodeModels: the models of the connected accounts and the providers of the user, from OpenCode.
func (h *Hub) openCodeModels() Msg {
	dir := filepath.Dir(h.apOpenCodeFile())
	list := h.cachedModels("opencode", []string{h.apOpenCodeFile(), filepath.Join(dir, "opencode.jsonc"), filepath.Join(h.configDir, "opencode.env")},
		[]string{filepath.Join(h.home, ".local/share/opencode/auth.json")}, h.openCodeRows)
	if len(list) > 0 {
		return Msg{"harness": "opencode", "list": list, "efforts": []string{}, "ready": true, "info": acpModelInfo["opencode"]}
	}
	// No OpenCode yet: its catalog, with no levels. Only the rows of the catalog have a provider; the fallback rows do not.
	rows, _ := h.goModels()
	for _, m := range rows {
		if m.Str("provider") != "" {
			r := maps.Clone(m)
			r["id"], r["usable"] = m.Str("provider")+"/"+m.Str("id"), true
			list = append(list, r)
		}
	}
	return Msg{"harness": "opencode", "list": list, "efforts": []string{}, "ready": h.apEnvKey("OPENCODE_API_KEY") != "",
		"info": "OpenCode installs on the first start. Free models need no account. Connect an account in Settings, OpenCode accounts, to use more models."}
}

// openCodeRows asks OpenCode. Version 2 answers from its background server; `opencode models` goes first, because it waits
// until the plugins of a server that just started are ready. An older one has no `api`: models.dev tells more about its ids.
func (h *Hub) openCodeRows() []Msg {
	env := envMap()
	addProviderKeys("opencode", h.home, env)
	openCodePort(h.home)
	run := func(cmd string) string {
		// The server can start here and live on: it needs the keys of the providers.
		out, _, _ := apRunOutEnv(45*time.Second, mapToEnvSlice(env), "sh", "-c", `export PATH="$HOME/.opencode/bin:$PATH"
[ -f "$1" ] && { set -a; . "$1"; set +a; }
opencode `+cmd+` 2>/dev/null`, "sh", filepath.Join(h.configDir, "opencode.env"))
		return out
	}
	ids := []string{}
	for line := range strings.Lines(run("models")) {
		if id := strings.TrimSpace(line); ocIDRe.MatchString(id) {
			ids = append(ids, id)
		}
	}
	if len(ids) == 0 {
		return nil
	}
	list := openCodeAPIModels([]byte(run("api get /api/model")))
	if len(list) == 0 {
		rows, efforts := h.goModels()
		known := map[string]Msg{}
		for _, m := range rows {
			known[m.Str("provider")+"/"+m.Str("id")] = m
		}
		for _, id := range ids {
			m := known[id]
			prov, name, _ := strings.Cut(id, "/")
			r := Msg{"id": id, "name": cmp.Or(m.Str("name"), name), "group": openCodeGroup(prov, m.Str("group") == "Free"), "note": m.Str("note"), "usable": true, "provider": prov}
			setOpenCodeEfforts(r, efforts[id])
			list = append(list, r)
		}
	}
	slices.SortStableFunc(list, func(a, b Msg) int {
		x, y := a.Str("group"), b.Str("group")
		switch {
		case x == y:
			return 0
		case x == "Free":
			return -1
		case y == "Free":
			return 1
		}
		return strings.Compare(strings.ToLower(x), strings.ToLower(y))
	})
	return list
}

func openCodeGroup(provider string, free bool) string {
	if free {
		return "Free"
	}
	return cmp.Or(ocGroupName[provider], provider)
}

// openCodeAPIModels reads the answer of `opencode api get /api/model`. Its settings, headers and body can hold keys: only
// the fields here are read, and the answer goes nowhere else.
func openCodeAPIModels(answer []byte) []Msg {
	var api struct{ Data []json.RawMessage }
	_ = json.Unmarshal(answer, &api)
	list := []Msg{}
	for _, raw := range api.Data {
		var m struct {
			ID, ProviderID, Name string
			Enabled              *bool
			Variants, Cost       json.RawMessage
			Limit                struct{ Context float64 }
			Experimental         struct{ DefaultVariant string }
		}
		if json.Unmarshal(raw, &m) != nil || m.ID == "" || m.ProviderID == "" || (m.Enabled != nil && !*m.Enabled) {
			continue
		}
		type price struct {
			Tier          json.RawMessage
			Input, Output *float64
		}
		var prices []price
		if json.Unmarshal(m.Cost, &prices) != nil {
			var one price
			_ = json.Unmarshal(m.Cost, &one)
			prices = []price{one}
		}
		note, free := []string{}, false
		if i := slices.IndexFunc(prices, func(p price) bool { return p.Tier == nil && p.Input != nil && p.Output != nil }); i >= 0 {
			in, out := *prices[i].Input, *prices[i].Output
			// A provider of the user has no prices: 0 says nothing there.
			if free = in == 0 && out == 0 && ocGroupName[m.ProviderID] != ""; free {
				note = append(note, "free")
			} else if in != 0 || out != 0 {
				note = append(note, fmt.Sprintf("$%v in · $%v out", in, out))
			}
		}
		if c := contextNote(m.Limit.Context); c != "" {
			note = append(note, c)
		}
		row := Msg{"id": m.ProviderID + "/" + m.ID, "name": cmp.Or(m.Name, m.ID), "group": openCodeGroup(m.ProviderID, free), "note": strings.Join(note, " · "),
			"usable": true, "provider": m.ProviderID}
		if v := variantNames(m.Variants); v != nil {
			row["efforts"] = openCodeLevels(v)
		}
		if d := m.Experimental.DefaultVariant; d != "" {
			row["defaultEffort"] = d
		}
		list = append(list, row)
	}
	return list
}

// variantNames reads the variants of a model: a list of objects with an id (OpenCode 2), a list of names, or an object with
// a key for each (OpenCode 1). nil: the model tells nothing.
func variantNames(raw json.RawMessage) []string {
	type variant struct {
		ID, Name string
		Disabled bool
	}
	out := []string{}
	add := func(name string, body json.RawMessage) {
		var v variant
		_ = json.Unmarshal(body, &v)
		if name = cmp.Or(name, v.ID, v.Name); name != "" && !v.Disabled {
			out = append(out, name)
		}
	}
	var list []json.RawMessage
	if json.Unmarshal(raw, &list) == nil && list != nil {
		for _, x := range list {
			var name string
			_ = json.Unmarshal(x, &name)
			add(name, x)
		}
		return out
	}
	dec := json.NewDecoder(bytes.NewReader(raw)) // a map would lose the order
	if t, _ := dec.Token(); t != json.Delim('{') {
		return nil
	}
	for dec.More() {
		key, _ := dec.Token()
		var body json.RawMessage
		if dec.Decode(&body) != nil {
			break
		}
		add(jstr(key), body)
	}
	return out
}

var openRouterFirst = []string{"poolside/laguna-s-2.1:free", "cohere/north-mini-code:free", "poolside/laguna-xs-2.1:free", "liquid/lfm-2.5-2.6b:free", "google/gemma-4-31b-it:free"}

// openRouterModels: the free models that can call tools, without NVIDIA, plus the cheap Liquid 24B.
func openRouterModels() []Msg {
	type model struct {
		ID, Name string
		Params   []string `json:"supported_parameters"`
		Window   float64  `json:"context_length"`
		Pricing  struct{ Prompt, Completion any }
	}
	var api struct{ Data []model }
	if !fetchModelJSON("https://openrouter.ai/api/v1/models", 15*time.Second, &api) {
		return nil
	}
	price := func(v any) float64 {
		var f float64
		if _, err := fmt.Sscan(fmt.Sprint(v), &f); err != nil {
			return -1
		}
		return f
	}
	name := func(s string) string {
		t := strings.TrimRight(s, " ")
		for _, suffix := range []string{"(free)", "(Free)"} {
			if cut, ok := strings.CutSuffix(t, suffix); ok {
				return strings.TrimRight(cut, " ")
			}
		}
		return s
	}
	rank := func(id string) int {
		if i := slices.Index(openRouterFirst, id); i >= 0 {
			return i
		}
		return len(openRouterFirst)
	}
	var free []model
	cheap := []Msg{}
	for _, m := range api.Data {
		if !slices.Contains(m.Params, "tools") || strings.HasPrefix(m.ID, "nvidia/") {
			continue
		}
		if price(m.Pricing.Prompt) == 0 && price(m.Pricing.Completion) == 0 {
			free = append(free, m)
		} else if m.ID == "liquid/lfm-2.5-24b-a2b" {
			cheap = append(cheap, Msg{"id": m.ID, "name": name(m.Name) + " (paid)", "group": "Cheap", "usable": true,
				"note": fmt.Sprintf("$%.2f per million tokens in · %s", max(price(m.Pricing.Prompt), 0)*1e6, contextNote(m.Window))})
		}
	}
	slices.SortStableFunc(free, func(a, b model) int {
		if d := rank(a.ID) - rank(b.ID); d != 0 {
			return d
		}
		return int(b.Window - a.Window)
	})
	list := []Msg{}
	for _, m := range free[:min(len(free), 30)] {
		list = append(list, Msg{"id": m.ID, "name": name(m.Name), "group": "Free", "note": contextNote(m.Window), "usable": true})
	}
	return append(list, cheap...)
}

var piProviderNames = map[string]string{"deepseek": "DeepSeek", "openrouter": "OpenRouter", "anthropic": "Anthropic (API key)", "openai": "OpenAI", "google": "Google Gemini"}

func piGroup(provider string) string {
	if n := piProviderNames[provider]; n != "" {
		return n
	}
	return provider
}

// piModels asks Oh My Pi (`omp models --json`) or pi (its rpc mode) for the models of the providers with a key.
func piModels(harness, script string) []Msg {
	if harness == "pimono" {
		return piRPCModels(exec.Command("sh", script, "--mode", "rpc", "--no-session"), 60*time.Second)
	}
	list := []Msg{}
	out, _, ok := apRunOut(60*time.Second, "sh", script, "models", "--json")
	var data struct {
		Models []struct {
			Kind, Provider, ID, Selector, Name string
			ContextWindow                      float64
			Reasoning                          *bool
			Thinking                           []string // the levels. It does not say if the model can also stop thinking ("off")
		}
	}
	if !ok || json.Unmarshal([]byte(out), &data) != nil {
		return list
	}
	for _, m := range data.Models {
		if m.Kind != "chat" {
			continue
		}
		row := Msg{"id": cmp.Or(m.Selector, m.Provider+"/"+m.ID), "name": cmp.Or(m.Name, m.ID), "group": piGroup(m.Provider), "note": contextNote(m.ContextWindow)}
		if m.Reasoning != nil {
			row["efforts"] = levelNames(m.Thinking)
		}
		list = append(list, row)
	}
	return list
}

// piRPCModels starts pi, asks for its models and ends it. A model can hold headers with a key: only the fields here are read.
func piRPCModels(cmd *exec.Cmd, limit time.Duration) []Msg {
	type answer struct {
		ID   string
		Data struct {
			Models []struct {
				Provider, ID, Name string
				Reasoning          *bool
				ThinkingLevelMap   map[string]any
				ContextWindow      float64
			}
		}
	}
	got := make(chan answer, 1)
	p, err := startBridgeProc(cmd, io.Discard, func(line string) {
		var a answer
		if json.Unmarshal([]byte(line), &a) == nil && a.ID == "models" {
			select {
			case got <- a:
			default:
			}
		}
	}, func() {})
	if err != nil {
		return nil
	}
	defer p.kill()
	p.send(map[string]any{"id": "models", "type": "get_available_models"})
	var a answer
	select {
	case a = <-got:
	case <-p.exited:
	case <-time.After(limit):
	}
	list := []Msg{}
	for _, m := range a.Data.Models {
		row := Msg{"id": m.Provider + "/" + m.ID, "name": cmp.Or(m.Name, m.ID), "group": piGroup(m.Provider), "note": contextNote(m.ContextWindow)}
		if m.Reasoning != nil {
			row["efforts"] = piLevels(*m.Reasoning, m.ThinkingLevelMap)
		}
		list = append(list, row)
	}
	return list
}

// piLevels is the rule of pi (getSupportedThinkingLevels), which its model list leaves to the reader: of its own levels, null
// is not offered and a missing key is, but for the top two. A name that is not one of them counts when the model maps it.
func piLevels(reasoning bool, mapped map[string]any) []string {
	out := []string{}
	if !reasoning {
		return out
	}
	own := []string{"off", "minimal", "low", "medium", "high", "xhigh", "max"}
	for _, l := range own {
		if v, named := mapped[l]; v != nil || !named && l != "xhigh" && l != "max" {
			out = append(out, l)
		}
	}
	for _, l := range slices.Sorted(maps.Keys(mapped)) {
		if mapped[l] != nil && !slices.Contains(own, l) {
			out = append(out, l)
		}
	}
	return levelNames(out)
}

var (
	wideRe     = regexp.MustCompile(`(?i)\[1m\]$`)
	datedRe    = regexp.MustCompile(`-[0-9]{8}$`)
	claudeIDRe = regexp.MustCompile(`(?i)^(claude-)?(opus|sonnet|haiku|fable)\b`)
	ver2Re     = regexp.MustCompile(`-([0-9]+)[-.]([0-9]+)$`)
	ver1Re     = regexp.MustCompile(`-([0-9]+)$`)
)

// acpModelLabel: an ACP agent names a model "Provider · id" (Hermes). For the app: the id as people say it ("Fable 5.2"),
// the provider as the group, and "1M context" for a [1m] id. Other names stay as they are, in the group of the agent.
func acpModelLabel(name, agent string) Msg {
	group, raw := agent, name
	if g, r, ok := strings.Cut(name, " · "); ok {
		group = g
		raw, _, _ = strings.Cut(r, " · ")
	}
	note := ""
	if wideRe.MatchString(raw) {
		note = "1M context"
	}
	id := datedRe.ReplaceAllString(wideRe.ReplaceAllString(raw, ""), "")
	if claudeIDRe.MatchString(id) {
		id = ver1Re.ReplaceAllString(ver2Re.ReplaceAllString(strings.TrimPrefix(id, "claude-"), " $1.$2"), " $1")
		id = strings.ToUpper(id[:1]) + id[1:]
	}
	return Msg{"name": id, "group": group, "note": note}
}

// readModelFile reads a kept model list. The app needs an id and a name in each row: a row without an id is left out.
func readModelFile(path string) []Msg {
	out := []Msg{}
	var rows []Msg
	data, err := os.ReadFile(path)
	if err != nil || json.Unmarshal(data, &rows) != nil {
		return out
	}
	for _, r := range rows {
		id := r.Str("id")
		if id == "" {
			id = r.Str("modelId")
		}
		if id == "" {
			continue
		}
		r["id"] = id
		if r.Str("name") == "" {
			r["name"] = id
		}
		out = append(out, r)
	}
	return out
}
