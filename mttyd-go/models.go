package main

// The model lists of the agents as the app shows them (`models`): the port of agents/modellist.rs.

import (
	"cmp"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"maps"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

var (
	claudeEfforts = []string{"low", "medium", "high", "xhigh", "max"}
	codexEfforts  = []string{"low", "medium", "high", "xhigh"}
	ocEfforts     = []string{"low", "medium", "high"}
	ocVariants    = []string{"default", "none", "low", "medium", "high", "xhigh", "max"}
	piEfforts     = []string{"off", "minimal", "low", "medium", "high", "xhigh"}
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

// modelCache keeps the lists that cost a process or a download.
type modelCache struct {
	at   time.Time
	list []Msg
}

// modelLoad is one load that runs. All who ask meanwhile wait for it.
type modelLoad struct {
	done chan struct{}
	list []Msg
}

var (
	modelsMu    sync.Mutex // never held during a load
	modelCaches = map[string]modelCache{}
	modelLoads  = map[string]*modelLoad{}
)

// clearModelCache: a new key can add models. A load that runs now has the old keys: its list is not kept.
func clearModelCache() {
	modelsMu.Lock()
	defer modelsMu.Unlock()
	clear(modelCaches)
	clear(modelLoads)
}

func cachedModels(key string, ttl time.Duration, load func() []Msg) []Msg {
	modelsMu.Lock()
	c := modelCaches[key]
	if len(c.list) > 0 && time.Since(c.at) < ttl {
		modelsMu.Unlock()
		return c.list
	}
	if l := modelLoads[key]; l != nil {
		modelsMu.Unlock()
		<-l.done
		return l.list
	}
	l := &modelLoad{done: make(chan struct{}), list: c.list} // a failed read keeps the old list
	modelLoads[key] = l
	modelsMu.Unlock()
	defer func() { // also after a panic: the others wait
		modelsMu.Lock()
		if modelLoads[key] == l {
			delete(modelLoads, key)
		}
		modelsMu.Unlock()
		close(l.done)
	}()
	if list := load(); len(list) > 0 {
		l.list = list
		modelsMu.Lock()
		if modelLoads[key] == l {
			modelCaches[key] = modelCache{time.Now(), list}
		}
		modelsMu.Unlock()
	}
	return l.list
}

func (h *Hub) modelsForHarness(harness string) Msg {
	return h.withDefaultEffort(harness, h.modelList(harness))
}

var codexEffortRe = regexp.MustCompile(`^\s*(model_reasoning_effort|profile)\s*=\s*["']([^"']*)["']`)

// withDefaultEffort adds the level that a chat runs at when it names none: `defaultEffort` of the answer from the settings of
// the agent, that of a row from its model. Only what the files say; Oh My Pi mixes its setting with its models, so it has none.
func (h *Hub) withDefaultEffort(harness string, m Msg) Msg {
	perModel := map[string]string{}
	own, known := "", true
	switch {
	case h.isClaude(harness):
		var set struct {
			EffortLevel, MaxEffortLevel string
			Env                         map[string]any
			ModelSettings               map[string]struct{ MaxEffortLevel string }
		}
		ceReadJSON(filepath.Join(h.claudeDir(harness), "settings.json"), &set)
		env, _ := set.Env["CLAUDE_CODE_EFFORT_LEVEL"].(string)
		own = cmp.Or(env, os.Getenv("CLAUDE_CODE_EFFORT_LEVEL"), set.EffortLevel)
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
			if f := codexEffortRe.FindStringSubmatch(line); f != nil && f[1] == "profile" {
				known = false // a profile can have a level of its own
			} else if f != nil {
				own = f[2]
			}
		}
	case harness == "pimono":
		var set struct {
			DefaultThinkingLevel string
			ModelThinkingLevels  map[string]string
		}
		ceReadJSON(filepath.Join(h.apPiDir(), "settings.json"), &set)
		own, perModel = set.DefaultThinkingLevel, set.ModelThinkingLevels
	case harness == "opencode":
		// "provider/model#variant" is the model of a new chat with its variant.
		model, _ := apReadJSONSilent(h.apOpenCodeFile())["model"].(string)
		if id, variant, ok := strings.Cut(model, "#"); ok {
			perModel[id] = variant
		}
	default:
		return m
	}
	list, _ := m["list"].([]Msg)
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
	list, efforts, ready, info := []Msg{}, []string{}, true, ""
	preset := slices.IndexFunc(acpPresets, func(p acpPreset) bool { return p.Key == harness })
	switch {
	case harness == "openrouter":
		efforts, info = claudeEfforts, "Free OpenRouter models that can call tools. Set the OpenRouter key in Settings."
		var set struct{ Env map[string]any }
		ceReadJSON(filepath.Join(h.claudeDir(harness), "settings.json"), &set)
		key, _ := set.Env["ANTHROPIC_AUTH_TOKEN"].(string)
		if ready = key != ""; ready {
			list = cachedModels(h.home+"/or", time.Hour, openRouterModels)
		}
	case h.isClaude(harness):
		list, efforts, ready = claudeModels(h.claudeDir(harness)), claudeEfforts, ssClaudeSignedIn(h.claudeDir(harness))
	case harness == "pi" || harness == "pimono":
		efforts, info = piEfforts, "Set a key for a provider in Settings, section Pi providers."
		bin, script := "omp", "omp.sh"
		if harness == "pimono" {
			bin, script, info = "pi", "pimono.sh", "pi uses the keys of Settings, section Pi providers."
		}
		if pathExists(filepath.Join(h.home, ".local/bin", bin)) {
			list = h.withPiEfforts(cachedModels(h.home+"/"+harness, 10*time.Minute, func() []Msg {
				h.spawn("model catalog", func() { h.goModels() }) // the picker does not wait for it
				return piModels(harness, filepath.Join(h.configDir, script))
			}))
		}
		ready = len(list) > 0
	case harness == "codex":
		list, efforts, info = codexModels(h.home), codexEfforts, acpModelInfo[harness]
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
		for _, m := range rows {
			name := m.Str("name")
			if name == "" {
				name = m.Str("id")
			}
			row := acpModelLabel(name, p.Name)
			row["id"], row["usable"] = m["id"], true
			// The bridge writes the thinking levels of each model; an empty array means a fixed effort.
			if e, ok := m["efforts"].([]any); ok {
				row["efforts"] = e
				if len(efforts) == 0 {
					for _, v := range e {
						if s, ok := v.(string); ok {
							efforts = append(efforts, s)
						}
					}
				}
			}
			list = append(list, row)
		}
	}
	resp := Msg{"harness": harness, "list": list, "efforts": efforts, "ready": ready}
	if info != "" {
		resp["info"] = info
	}
	return resp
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
		for _, m := range [][2]string{{"claude-opus-5-5", "Opus 5.5"}, {"claude-sonnet-5-5", "Sonnet 5.5"}, {"claude-haiku-5-5", "Haiku 5.5"}, {"claude-fable-5-2", "Fable 5.2"}} {
			out = append(out, Msg{"id": m[0], "name": m[1]})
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
		levels := m.Runtime.Levels
		if levels == nil {
			levels = []string{}
		}
		row := Msg{"id": m.ID, "name": m.Name, "group": group, "note": strings.Join(note, " · "), "efforts": levels}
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
			if validEffort[l.Effort] {
				efforts = append(efforts, l.Effort)
			}
		}
		name := m.DisplayName
		if name == "" {
			name = m.Slug
		}
		row := Msg{"id": m.Slug, "name": name, "group": "Codex", "note": "", "usable": true, "efforts": efforts}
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

// setOpenCodeEfforts gives a row the variants of its model. "default" goes back to no variant.
func setOpenCodeEfforts(row Msg, levels []string) {
	switch {
	case levels == nil: // not known: the app takes the list of the harness
	case len(levels) == 0 || levels[0] == effortFixed:
		row["efforts"] = []string{}
	case levels[0] == effortBudget:
		row["efforts"] = []string{"default", "high", "max"}
	default:
		row["efforts"] = append([]string{"default"}, levels...)
	}
}

func (m devModel) free() bool {
	return m.Cost.Input != nil && m.Cost.Output != nil && *m.Cost.Input == 0 && *m.Cost.Output == 0
}

func contextNote(n float64) string {
	if n <= 0 {
		return ""
	}
	return fmt.Sprintf("%.0fK context", n/1000)
}

type goModelFile struct {
	At      int64               `json:"at"`
	List    []Msg               `json:"list"`
	Efforts map[string][]string `json:"efforts"`
}

func (h *Hub) keptGoModels() (saved goModelFile) {
	ceReadJSON(filepath.Join(h.cacheDir, "go-models.json"), &saved)
	return saved
}

// goModels is the live catalog of models.dev, the source OpenCode itself uses, kept 1 h and on disk. "Go plan": the
// models of the Go subscription. "Free": models with no price. A route of "anthropic" or "chat" is usable by Claude Code.
// The second result has the levels of the models of all providers, by provider/id; nil in a file of an older mttyd,
// which counts as old.
func (h *Hub) goModels() ([]Msg, map[string][]string) {
	saved := h.keptGoModels()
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

// openCodeModels: `opencode models` lists the models of the connected accounts. It takes seconds, so it is kept 2 minutes.
func (h *Hub) openCodeModels() Msg {
	ids := cachedModels(h.home+"/opencode", 2*time.Minute, func() []Msg {
		out, _, _ := apRunOut(45*time.Second, "sh", "-c", `export PATH="$HOME/.opencode/bin:$PATH"; opencode models 2>/dev/null`)
		list := []Msg{}
		for line := range strings.Lines(out) {
			if id := strings.TrimSpace(line); ocIDRe.MatchString(id) {
				list = append(list, Msg{"id": id})
			}
		}
		return list
	})
	// Only the rows of the catalog have a provider; the fallback rows do not.
	rows, efforts := h.goModels()
	catalog := slices.DeleteFunc(slices.Clone(rows), func(m Msg) bool { return m.Str("provider") == "" })
	list := []Msg{}
	if len(ids) == 0 {
		for _, m := range catalog {
			r := Msg{}
			for k, v := range m {
				r[k] = v
			}
			id := m.Str("provider") + "/" + m.Str("id")
			r["id"], r["usable"] = id, true
			setOpenCodeEfforts(r, efforts[id])
			list = append(list, r)
		}
		return Msg{"harness": "opencode", "list": list, "efforts": ocEfforts, "ready": h.apEnvKey("OPENCODE_API_KEY") != "",
			"info": "OpenCode installs on the first start. Free models need no account. Connect an account in Settings, OpenCode accounts, to use more models."}
	}
	known := map[string]Msg{}
	for _, m := range catalog {
		known[m.Str("provider")+"/"+m.Str("id")] = m
	}
	for _, row := range ids {
		id := row.Str("id")
		m := known[id]
		prov, name, _ := strings.Cut(id, "/")
		group := ocGroupName[prov]
		if group == "" {
			group = prov
		}
		if m.Str("group") == "Free" {
			group = "Free"
		}
		if n := m.Str("name"); n != "" {
			name = n
		}
		r := Msg{"id": id, "name": name, "group": group, "note": m.Str("note"), "usable": true, "provider": prov}
		setOpenCodeEfforts(r, efforts[id])
		list = append(list, r)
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
	return Msg{"harness": "opencode", "list": list, "efforts": ocVariants, "ready": true, "info": acpModelInfo["opencode"]}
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

// piModels asks Oh My Pi (`omp models --json`) or pi (`pi --list-models`, a table) for the models of the providers with a key.
func piModels(harness, script string) []Msg {
	list := []Msg{}
	if harness == "pimono" {
		out, _, ok := apRunOut(60*time.Second, "sh", script, "--offline", "--list-models")
		if !ok {
			return list
		}
		header := false
		for line := range strings.Lines(out) {
			r := strings.Fields(line)
			switch {
			case len(r) < 3:
			case !header:
				header = r[0] == "provider" && r[1] == "model"
			default:
				list = append(list, Msg{"id": r[0] + "/" + r[1], "name": r[1], "group": piGroup(r[0]), "note": r[2] + " context"})
			}
		}
		return list
	}
	out, _, ok := apRunOut(60*time.Second, "sh", script, "models", "--json")
	var data struct {
		Models []struct {
			Kind, Provider, ID, Selector, Name string
			ContextWindow                      float64
			Reasoning                          *bool
			Thinking                           []string // the levels, without "off"
		}
	}
	if !ok || json.Unmarshal([]byte(out), &data) != nil {
		return list
	}
	for _, m := range data.Models {
		if m.Kind != "chat" {
			continue
		}
		id, name := m.Selector, m.Name
		if id == "" {
			id = m.Provider + "/" + m.ID
		}
		if name == "" {
			name = m.ID
		}
		row := Msg{"id": id, "name": name, "group": piGroup(m.Provider), "note": contextNote(m.ContextWindow)}
		if m.Reasoning != nil {
			row["efforts"] = piLevelList(*m.Reasoning && len(m.Thinking) > 0, func(l string) bool { return l == "off" || slices.Contains(m.Thinking, l) })
		}
		list = append(list, row)
	}
	return list
}

func piLevelList(reasoning bool, has func(string) bool) []string {
	out := []string{}
	for _, l := range append(slices.Clone(piEfforts), "max") {
		if reasoning && has(l) {
			out = append(out, l)
		}
	}
	return out
}

// withPiEfforts gives the rows of pi their levels: from the catalog that pi keeps, else from models.dev. A row that Oh My Pi
// gave its levels keeps them, and a model that neither names has none: the app takes the list of the harness.
func (h *Hub) withPiEfforts(list []Msg) []Msg {
	if !slices.ContainsFunc(list, func(m Msg) bool { return m["efforts"] == nil }) {
		return list
	}
	known := map[string][]string{}
	for id, levels := range h.keptGoModels().Efforts {
		// pi turns its levels into a budget itself: such a model takes them all.
		if len(levels) == 0 || levels[0] != effortBudget && levels[0] != effortFixed {
			known[id] = piLevelList(len(levels) > 0, func(l string) bool {
				return slices.Contains(levels, l) || l == "off" && slices.Contains(levels, "none")
			})
		}
	}
	for _, dir := range []string{h.apOmpDir(), h.apPiDir()} {
		var store map[string]struct {
			Models []struct {
				ID        string
				Reasoning bool
				Map       map[string]any `json:"thinkingLevelMap"`
			}
		}
		ceReadJSON(filepath.Join(dir, "models-store.json"), &store)
		for provider, p := range store {
			for _, m := range p.Models {
				// The rule of pi (getSupportedThinkingLevels): null is not supported, a missing key is, but for the top two.
				known[provider+"/"+m.ID] = piLevelList(m.Reasoning, func(l string) bool {
					v, named := m.Map[l]
					return v != nil || !named && l != "xhigh" && l != "max"
				})
			}
		}
	}
	out := slices.Clone(list)
	for i, m := range out {
		if levels, ok := known[m.Str("id")]; ok && m["efforts"] == nil {
			out[i] = maps.Clone(m) // the kept list is shared
			out[i]["efforts"] = levels
		}
	}
	return out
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
