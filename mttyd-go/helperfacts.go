package main

import (
	"cmp"
	"maps"
	"os"
	"path/filepath"
	"strings"
)

// helperFacts is what the subagents of one Claude Code chat really run on. The call that starts one names only an alias
// ("opus") or nothing; <chat>/subagents/agent-<id>.jsonl has the model id and the effort of each reply.
type helperFacts struct {
	agents map[string]string    // tool call -> agent-<id>, from the meta files
	known  map[string][2]string // tool call -> model, effort
}

// apply puts the facts on the cards of the subagents in items. It gives the cards that changed, as new maps: the old ones
// can be on their way to a link.
func (f *helperFacts) apply(dir string, items []Msg) (changed []Msg) {
	scanned := false
	resumed := map[string]string{} // a SendMessage that woke a subagent: only its result names the agent
	for _, it := range items {
		if it["kind"] == "result" && it["subagent"] == true {
			if m := ceResumedRe.FindStringSubmatch(jstr(it["text"])); m != nil {
				resumed[jstr(it["tool"])] = "agent-" + m[1]
			}
		}
	}
	for i, it := range items {
		id := jstr(it["id"])
		if it["kind"] != "tool" || (it["subagent"] != true && resumed[id] == "") || it["harness"] != nil { // harness: a delegate
			continue
		}
		w, ok := f.known[id]
		if !ok {
			name := resumed[id]
			if name == "" {
				if f.agents[id] == "" && !scanned {
					f.scan(dir)
					scanned = true
				}
				name = f.agents[id]
			}
			if w, ok = readHelperFacts(dir, name); !ok {
				continue
			}
			if f.known == nil {
				f.known = map[string][2]string{}
			}
			f.known[id] = w
		}
		model, effort := w[0], cmp.Or(w[1], jstr(it["effort"]))
		if model == jstr(it["model"]) && effort == jstr(it["effort"]) {
			continue
		}
		card := maps.Clone(it)
		card["model"] = model
		if effort != "" {
			card["effort"] = effort
		}
		items[i] = card
		changed = append(changed, card)
	}
	return changed
}

// scan reads the meta files that no scan has read yet.
func (f *helperFacts) scan(dir string) {
	if f.agents == nil {
		f.agents = map[string]string{}
	}
	read := map[string]bool{}
	for _, name := range f.agents {
		read[name] = true
	}
	list, _ := os.ReadDir(dir)
	for _, e := range list {
		if name, ok := strings.CutSuffix(e.Name(), ".meta.json"); ok && !read[name] {
			if tool := jstr(ceReadJSONMap(filepath.Join(dir, e.Name()))["toolUseId"]); tool != "" {
				f.agents[tool] = name
			}
		}
	}
}

// readHelperFacts reads a subagent transcript up to its first reply. False: it has none yet.
func readHelperFacts(dir, name string) (w [2]string, ok bool) {
	if name == "" {
		return w, false
	}
	file, err := os.Open(filepath.Join(dir, name+".jsonl"))
	if err != nil {
		return w, false
	}
	defer file.Close()
	var stats helperStats
	eachLine(file, func(line []byte) bool {
		stats.feed(line)
		return stats.model == ""
	})
	effort := cmp.Or(stats.effort, jstr(ceReadJSONMap(filepath.Join(dir, name+".meta.json"))["effort"]))
	return [2]string{stats.model, effort}, stats.model != ""
}
