package main

// The model lists of the agents as the app shows them (`models`): the port of agents/modellist.rs.

import (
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
			list = cachedModels(h.home+"/"+harness, 10*time.Minute, func() []Msg { return piModels(harness, filepath.Join(h.configDir, script)) })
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
						Levels []string `json:"effort_levels"`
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
		out = append(out, Msg{"id": m.ID, "name": m.Name, "group": group, "note": strings.Join(note, " · "), "efforts": levels})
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
		out = append(out, Msg{"id": m.Slug, "name": name, "group": "Codex", "note": "", "usable": true, "efforts": efforts})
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

// goModels is the live catalog of models.dev, the source OpenCode itself uses, kept 1 h and on disk. "Go plan": the
// models of the Go subscription. "Free": models with no price. A route of "anthropic" or "chat" is usable by Claude Code.
func (h *Hub) goModels() []Msg {
	file := filepath.Join(h.cacheDir, "go-models.json")
	var saved struct {
		At   int64
		List []Msg
	}
	ceReadJSON(file, &saved)
	if len(saved.List) > 0 && nowMs()-saved.At < 3_600_000 {
		return saved.List
	}
	type provider struct {
		Npm    string
		Models map[string]devModel
	}
	var api map[string]json.RawMessage
	var goPlan, zen provider
	list := []Msg{}
	if fetchModelJSON("https://models.dev/api.json", 8*time.Second, &api) {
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
		_ = ceWriteJSONAtomic(file, map[string]any{"at": nowMs(), "list": list})
		return list
	}
	if len(saved.List) > 0 {
		return saved.List
	}
	for _, m := range [][2]string{{"qwen3.8-max", "Qwen3.8 Max"}, {"qwen3.8-flash", "Qwen3.8 Flash"}, {"minimax-m3", "MiniMax-M3"}, {"claude-haiku-5-5", "Haiku 5.5"}} {
		list = append(list, Msg{"id": m[0], "name": m[1], "group": "Go plan", "note": "", "usable": true, "route": "anthropic"})
	}
	return list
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
	catalog := slices.DeleteFunc(slices.Clone(h.goModels()), func(m Msg) bool { return m.Str("provider") == "" })
	list := []Msg{}
	if len(ids) == 0 {
		for _, m := range catalog {
			r := Msg{}
			for k, v := range m {
				r[k] = v
			}
			r["id"], r["usable"] = m.Str("provider")+"/"+m.Str("id"), true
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
		list = append(list, Msg{"id": id, "name": name, "group": group, "note": m.Str("note"), "usable": true, "provider": prov})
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
		list = append(list, Msg{"id": id, "name": name, "group": piGroup(m.Provider), "note": contextNote(m.ContextWindow)})
	}
	return list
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
