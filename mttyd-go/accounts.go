// Several accounts for the agents beside Claude Code (its accounts are in sessions.go). One account of each agent is in use:
// every program of that agent that starts from then on has it.
//
// An agent with folderAccounts gets another folder of its own (configDir/accounts/<agent>/<id>): the CLI keeps its login
// there, and the chats, settings and skills are links to the main folder, so a chat goes on under the other account.
// mttyd never opens, copies, moves or links a login file: it only looks if one is there.
//
// OpenCode keeps several accounts of one service itself: its own commands list, pick, rename and remove them.
package main

import (
	"cmp"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

type folderAccounts struct {
	main   string   // the main folder, from the home folder
	env    string   // the variable that names the folder of an account
	more   []string // variables that name the main folder: what stays one for all accounts
	login  []string // the files that a sign-in writes: one is enough
	shared []string // linked to the main folder; "/" at the end: a folder. Never a login file.
}

var accountAgents = map[string]folderAccounts{
	"codex": {
		main: ".codex", env: "CODEX_HOME", more: []string{"CODEX_SQLITE_HOME"}, login: []string{"auth.json"},
		shared: []string{"sessions/", "archived_sessions/", "skills/", "prompts/", "rules/", "memories/", "config.toml", "AGENTS.md", "history.jsonl", "session_index.jsonl", "models_cache.json"},
	},
	// agy has no variable for its folder: agy.sh turns MTTY_AGY_DIR into --gemini_dir.
	"antigravity": {
		main: ".gemini", env: "MTTY_AGY_DIR", login: []string{"antigravity-cli/antigravity-oauth-token"},
		shared: []string{"config/", "skills/", "AGENTS.md", "antigravity-cli/conversations/", "antigravity-cli/brain/", "antigravity-cli/knowledge/",
			"antigravity-cli/skills/", "antigravity-cli/plugins/", "antigravity-cli/conversation_summaries.db", "antigravity-cli/settings.json"},
	},
	"pi": {
		main: ".config/mtty/omp-agent", env: "MTTY_PI_AGENT_DIR", login: []string{"agent.db"},
		shared: []string{"sessions/", "skills/", "extensions/", "AGENTS.md", "config.yml", "models.json", "mcp.json"},
	},
	"pimono": {
		main: ".config/mtty/pi-agent", env: "MTTY_PI_AGENT_DIR", login: []string{"auth.json"},
		shared: []string{"sessions/", "skills/", "extensions/", "prompts/", "themes/", "AGENTS.md", "settings.json", "models.json", "mcp.json"},
	},
	"grok": {
		main: ".grok", env: "GROK_HOME", login: []string{"auth.json"},
		shared: []string{"sessions/", "skills/", "config.toml", "AGENTS.md"},
	},
	"hermes": {
		main: ".hermes", env: "HERMES_HOME", login: []string{"auth.json", ".env"},
		shared: []string{"skills/", "memories/", "config.yaml", "SOUL.md", "state.db"},
	},
}

type agentAccount struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

type agentAccountSet struct {
	Active   string         `json:"active,omitempty"` // "": the main one
	Since    int64          `json:"since,omitempty"`  // ms of the last change of Active
	MainName string         `json:"mainName,omitempty"`
	List     []agentAccount `json:"list"`
}

func (s agentAccountSet) has(id string) bool {
	return id == "main" || slices.ContainsFunc(s.List, func(a agentAccount) bool { return a.ID == id })
}

func (h *Hub) agentAccountsPath() string { return filepath.Join(h.configDir, "agent-accounts.json") }

func (h *Hub) readAgentAccounts() (map[string]agentAccountSet, error) {
	all := map[string]agentAccountSet{}
	b, err := os.ReadFile(h.agentAccountsPath())
	if errors.Is(err, fs.ErrNotExist) {
		return all, nil
	}
	if err == nil {
		err = json.Unmarshal(b, &all)
	}
	if all == nil {
		all = map[string]agentAccountSet{}
	}
	return all, err
}

func (h *Hub) agentAccountSet(agent string) agentAccountSet {
	all, _ := h.readAgentAccounts()
	set := all[agent]
	// An id is part of a path that Remove deletes.
	set.List = slices.DeleteFunc(set.List, func(a agentAccount) bool { return a.ID == "main" || !safeID(a.ID) })
	if !set.has(set.Active) {
		set.Active = ""
	}
	return set
}

// editAgentAccounts changes the file. One that does not parse is an error and stays.
func (h *Hub) editAgentAccounts(agent string, fn func(*agentAccountSet) error) error {
	h.confMu.Lock()
	defer h.confMu.Unlock()
	all, err := h.readAgentAccounts()
	if err != nil {
		return fmt.Errorf("%s: %w", h.agentAccountsPath(), err)
	}
	set := all[agent]
	if err := fn(&set); err != nil {
		return err
	}
	all[agent] = set
	b, err := json.MarshalIndent(all, "", "  ")
	if err != nil {
		return err
	}
	return writeAtomicFile(h.agentAccountsPath(), append(b, '\n'), 0o600)
}

// accountFolder is the folder of an account. The main one has the folder of the agent.
func (h *Hub) accountFolder(agent, id string) string {
	if id == "" || id == "main" {
		return filepath.Join(h.home, accountAgents[agent].main)
	}
	return filepath.Join(h.configDir, "accounts", agent, id)
}

func (h *Hub) accountSignedIn(agent, id string) bool {
	dir := h.accountFolder(agent, id)
	return slices.ContainsFunc(accountAgents[agent].login, func(f string) bool { return hasLogin(filepath.Join(dir, f)) })
}

// activeSignedIn is the sign-in state of the account in use. false as ok: the main one, which the rules of the agent know.
func (h *Hub) activeSignedIn(agent string) (state any, ok bool) {
	set := h.agentAccountSet(agent)
	if _, folders := accountAgents[agent]; !folders || set.Active == "" || set.Active == "main" {
		return nil, false
	}
	if h.accountSignedIn(agent, set.Active) {
		return true, true
	}
	return false, true
}

// shareAccount makes the folder of an account and links what all accounts share into it. What is there already stays.
func (h *Hub) shareAccount(agent, id string) error {
	if id == "" || id == "main" {
		return nil
	}
	main, dir := h.accountFolder(agent, "main"), h.accountFolder(agent, id)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	for _, n := range accountAgents[agent].shared {
		isFolder := strings.HasSuffix(n, "/")
		n = strings.TrimSuffix(n, "/")
		from, to := filepath.Join(main, n), filepath.Join(dir, n)
		if _, err := os.Lstat(to); err == nil {
			continue
		}
		// A folder must be there before its link. A file can come later: the program writes it through the link.
		need := filepath.Dir(from)
		if isFolder {
			need = from
		}
		if err := os.MkdirAll(need, 0o700); err != nil {
			return err
		}
		if err := os.MkdirAll(filepath.Dir(to), 0o700); err != nil {
			return err
		}
		if err := os.Symlink(from, to); err != nil {
			return err
		}
	}
	return nil
}

// accountEnv is the variables of an account as NAME=value words for a shell, and their names. None for the main one.
func (h *Hub) accountEnv(agent, id string) (words, names []string) {
	k, ok := accountAgents[agent]
	if !ok || id == "" || id == "main" {
		return nil, nil
	}
	words, names = []string{k.env + "=" + shellQuote(h.accountFolder(agent, id))}, []string{k.env}
	for _, n := range k.more {
		words, names = append(words, n+"="+shellQuote(h.accountFolder(agent, "main"))), append(names, n)
	}
	return words, names
}

// accountShell gives the command of an agent the account in use. The shell that stays after it has no trace of it.
func (h *Hub) accountShell(agent, cmd string) string {
	id := h.agentAccountSet(agent).Active
	words, names := h.accountEnv(agent, id)
	if words == nil {
		return cmd
	}
	if err := h.shareAccount(agent, id); err != nil {
		h.logError(agent+" account "+id, err.Error())
	}
	return "export " + strings.Join(words, " ") + "; " + cmd + "; unset " + strings.Join(names, " ")
}

// delegateAccount gives a delegate the account called name (or its id), "": the one in use of its agent. `mtty-delegate` runs
// with no hub. The account in use stays the same.
func delegateAccount(agent, name string, env map[string]string) error {
	home, conf, err := hubDirs()
	if err != nil {
		if name != "" {
			return err
		}
		return nil
	}
	h := &Hub{home: home, configDir: conf}
	set := h.agentAccountSet(agent)
	id := set.Active
	k, folders := accountAgents[agent]
	if name != "" {
		var list []claudeAccount
		switch {
		case agent == "claude":
			list = h.loadClaudeAccounts()
		case folders:
			for _, a := range append([]agentAccount{{"main", cmp.Or(set.MainName, "Main")}}, set.List...) {
				list = append(list, claudeAccount{ID: a.ID, Name: a.Name, SignedIn: h.accountSignedIn(agent, a.ID)})
			}
		default:
			return fmt.Errorf("%s has no accounts to pick for one run", agent)
		}
		i := slices.IndexFunc(list, func(a claudeAccount) bool { return a.ID == name || strings.EqualFold(a.Name, name) })
		if i < 0 {
			var names []string
			for _, a := range list {
				names = append(names, a.Name)
			}
			return fmt.Errorf("No account %q of %s. Accounts: %s", name, agent, strings.Join(names, ", "))
		}
		if !list[i].SignedIn {
			return fmt.Errorf("The account %q of %s is not signed in", list[i].Name, agent)
		}
		id = list[i].ID
		if agent == "claude" {
			if delete(env, "CLAUDE_CONFIG_DIR"); id != "main" {
				env["CLAUDE_CONFIG_DIR"] = list[i].Dir
			}
			return nil
		}
		for _, n := range append([]string{k.env}, k.more...) { // the chat that asks can run on another one
			delete(env, n)
		}
		if err := h.shareAccount(agent, id); err != nil {
			return err
		}
	}
	if words, _ := h.accountEnv(agent, id); words == nil {
		return nil
	}
	env[k.env] = h.accountFolder(agent, id)
	for _, n := range k.more {
		env[n] = h.accountFolder(agent, "main")
	}
	return nil
}

// accountLines tells an agent the accounts that a delegate can run on, and how much of their limits is used.
func accountLines(rows []Msg, now time.Time) string {
	lines := []string{}
	for _, row := range rows {
		name := row.Str("name")
		if row["agent"] != "claude" {
			_, own, _ := strings.Cut(name, " · ")
			name = cmp.Or(own, "Main")
		}
		line := fmt.Sprintf("%s, account %q: ", row.Str("agent"), name)
		if row["signedIn"] != true {
			lines = append(lines, line+"not signed in")
			continue
		}
		parts := []string{}
		add := func(label string, v any) {
			w, ok := v.(Msg)
			if !ok {
				w = mapOf(v)
			}
			used, ok := ceAsFloat(w["used_percentage"])
			if !ok {
				return
			}
			part := fmt.Sprintf("%s %.0f%% used", label, used)
			if at, _ := ceAsFloat(w["resets_at"]); at > 0 && int64(at) <= now.Unix() {
				part = label + " has reset since"
			} else if at > 0 {
				part += ", resets in " + dlgDuration((int64(at)-now.Unix())*1000)
			}
			parts = append(parts, part)
		}
		add("5 hours", row["fiveHour"])
		add("7 days", row["sevenDay"])
		windows, _ := row["windows"].([]any)
		for _, w := range windows {
			m, ok := w.(Msg)
			if !ok {
				m = mapOf(w)
			}
			add(jstr(m["label"]), m)
		}
		if len(parts) == 0 {
			parts = append(parts, "limits not known")
		} else if at, _ := ceAsFloat(row["at"]); at > 0 && now.UnixMilli()-int64(at) > 2*time.Minute.Milliseconds() {
			parts = append(parts, "seen "+dlgDuration(now.UnixMilli()-int64(at))+" ago")
		}
		lines = append(lines, line+strings.Join(parts, "; "))
	}
	return strings.Join(append(lines, "An agent that is not here tells no limits."), "\n")
}

// ---- OpenCode ----

// openCode runs a command of OpenCode. No value goes through the shell.
func openCode(args ...string) (string, error) {
	openCodePort(cmp.Or(os.Getenv("HOME"), "/root"))
	out, errOut, ok := apRunOut(30*time.Second, "sh", append([]string{"-c", apOCPath + `; exec opencode "$@"`, "sh"}, args...)...)
	if !ok {
		return "", fmt.Errorf("OpenCode: %s", cmp.Or(ssHead(strings.TrimSpace(apReANSI.ReplaceAllString(errOut+out, "")), 200), "the command did not run"))
	}
	return out, nil
}

// parseOpenCodeAccounts reads `opencode auth list --format json`, which holds no key. The first account of a service is
// the one in use. A key from the environment has no id: nothing can be done with it.
func parseOpenCodeAccounts(out string) ([]Msg, error) {
	var services []struct {
		ID          string `json:"id"`
		Name        string `json:"name"`
		Connections []struct {
			Type  string `json:"type"`
			ID    string `json:"id"`
			Label string `json:"label"`
			Name  string `json:"name"`
		} `json:"connections"`
	}
	start := strings.Index(out, "[")
	if start < 0 {
		return nil, errors.New("OpenCode gave no list of accounts")
	}
	if err := json.Unmarshal([]byte(out[start:]), &services); err != nil {
		return nil, fmt.Errorf("OpenCode gave a list that does not read: %w", err)
	}
	list := []Msg{}
	for _, s := range services {
		active := true
		for _, c := range s.Connections {
			row := Msg{"id": c.ID, "name": cmp.Or(c.Label, c.Name, s.Name), "service": s.ID, "serviceName": s.Name, "signedIn": true, "active": false}
			if c.Type == "credential" && c.ID != "" {
				row["active"], active = active, false
			} else {
				row["id"] = ""
			}
			list = append(list, row)
		}
	}
	return list, nil
}

// ---- the list and its messages ----

func (h *Hub) agentAccountList(agent string) ([]Msg, error) {
	if agent == "opencode" {
		out, err := openCode("auth", "list", "--format", "json")
		if err != nil {
			return nil, err
		}
		return parseOpenCodeAccounts(out)
	}
	if _, ok := accountAgents[agent]; !ok {
		return nil, errors.New("This agent has one account")
	}
	set := h.agentAccountSet(agent)
	list := make([]Msg, 0, len(set.List)+1)
	for _, a := range append([]agentAccount{{"main", cmp.Or(set.MainName, "Main")}}, set.List...) {
		var signedIn any = h.accountSignedIn(agent, a.ID)
		if agent == "pi" && signedIn == true { // Oh My Pi makes agent.db with no sign-in too
			signedIn = nil
		}
		list = append(list, Msg{"id": a.ID, "name": a.Name, "signedIn": signedIn, "active": a.ID == cmp.Or(set.Active, "main")})
	}
	return list, nil
}

func (h *Hub) accountsMsg(agent string) (Msg, error) {
	list, err := h.agentAccountList(agent)
	return Msg{"t": "agent-accounts", "agent": agent, "list": list}, err
}

func (h *Hub) tellAgentAccounts(agent string) {
	m, err := h.accountsMsg(agent)
	if err != nil {
		h.logError(agent+" accounts", err.Error())
		return
	}
	h.Broadcast(m)
}

func accountName(m Msg) string { return ssHead(strings.TrimSpace(m.Str("name")), 30) }

func (h *Hub) addAgentAccount(agent, name string) error {
	if _, ok := accountAgents[agent]; !ok {
		return errors.New("This agent adds an account at its sign-in")
	}
	id := slugify(name)
	if len(id) > 20 {
		id = strings.Trim(id[:20], "-")
	}
	if id == "" {
		return errors.New("Give the account a name with letters or digits")
	}
	err := h.editAgentAccounts(agent, func(s *agentAccountSet) error {
		if s.has(id) || slices.ContainsFunc(s.List, func(a agentAccount) bool { return strings.EqualFold(a.Name, name) }) {
			return errors.New("An account has that name already")
		}
		s.List = append(s.List, agentAccount{id, name})
		return nil
	})
	if err != nil {
		return err
	}
	return h.shareAccount(agent, id)
}

func (h *Hub) renameAgentAccount(agent, id, name string) error {
	if name == "" {
		return errors.New("Give the account a name")
	}
	if agent == "opencode" {
		if !apReTargetOK.MatchString(id) || strings.Contains(id, "/") || strings.Contains(id, "..") { // it is a part of a path
			return errors.New("No such account")
		}
		body, _ := json.Marshal(map[string]string{"label": name})
		out, err := openCode("api", "patch", "/api/credential/"+id, "--data", string(body))
		if err == nil && strings.TrimSpace(out) != "" { // it ends well also when OpenCode refuses, and then says why
			err = fmt.Errorf("OpenCode: %s", ssHead(strings.TrimSpace(out), 200))
		}
		return err
	}
	return h.editAgentAccounts(agent, func(s *agentAccountSet) error {
		if id == "main" {
			s.MainName = name
			return nil
		}
		i := slices.IndexFunc(s.List, func(a agentAccount) bool { return a.ID == id })
		if i < 0 {
			return errors.New("No such account")
		}
		s.List[i].Name = name
		return nil
	})
}

// openCodeArgs checks a service and an account of OpenCode: a value that starts with "-" would be a flag.
func openCodeArgs(service, id string) error {
	for _, v := range []string{service, id} {
		if !apReTargetOK.MatchString(v) || strings.HasPrefix(v, "-") {
			return errors.New("No such account")
		}
	}
	return nil
}

// removeAgentAccount removes an account. Its folder holds its sign-in and links: the links go, what they point to stays.
func (h *Hub) removeAgentAccount(agent, service, id string) error {
	if agent == "opencode" {
		if err := openCodeArgs(service, id); err != nil {
			return err
		}
		_, err := openCode("auth", "logout", service, id)
		return err
	}
	if _, ok := accountAgents[agent]; !ok || id == "main" || !safeID(id) {
		return errors.New("No such account")
	}
	h.mu.RLock()
	for _, s := range h.sessions { // a chat does not say which account it started with
		if s.Window == agent {
			h.mu.RUnlock()
			return errors.New("Close the chats of this agent first")
		}
	}
	h.mu.RUnlock()
	err := h.editAgentAccounts(agent, func(s *agentAccountSet) error {
		i := slices.IndexFunc(s.List, func(a agentAccount) bool { return a.ID == id })
		if i < 0 {
			return errors.New("No such account")
		}
		s.List = slices.Delete(s.List, i, i+1)
		if s.Active == id {
			s.Active, s.Since = "", time.Now().UnixMilli()
		}
		return nil
	})
	if err != nil {
		return err
	}
	return os.RemoveAll(h.accountFolder(agent, id))
}

// useAgentAccount makes an account the one in use.
func (h *Hub) useAgentAccount(agent, service, id string) error {
	if agent == "opencode" {
		if err := openCodeArgs(service, id); err != nil {
			return err
		}
		_, err := openCode("auth", "switch", service, id)
		clearModelCache()
		return err
	}
	if _, ok := accountAgents[agent]; !ok {
		return errors.New("This agent has one account")
	}
	if err := h.editAgentAccounts(agent, func(s *agentAccountSet) error {
		if !s.has(id) {
			return errors.New("No such account")
		}
		if cmp.Or(s.Active, "main") != id {
			s.Active, s.Since = id, time.Now().UnixMilli()
		}
		return nil
	}); err != nil {
		return err
	}
	if agent == "antigravity" {
		h.apAgyForget() // the numbers were those of the other account
	}
	clearModelCache()
	return h.shareAccount(agent, id)
}

func (h *Hub) handleAgentAccountMsg(c *Client, t string, m Msg) {
	agent, service, id := m.Str("agent"), m.Str("service"), strings.TrimSpace(m.Str("id"))
	// The commands of OpenCode take seconds.
	h.spawn("agent accounts", func() {
		var err error
		switch t {
		case "agent-account-add":
			err = h.addAgentAccount(agent, accountName(m))
		case "agent-account-rename":
			err = h.renameAgentAccount(agent, id, accountName(m))
		case "agent-account-remove":
			err = h.removeAgentAccount(agent, service, id)
		case "agent-account-use":
			err = h.useAgentAccount(agent, service, id)
		}
		if err != nil {
			c.SendError(err.Error())
		}
		reply, err := h.accountsMsg(agent)
		switch {
		case err != nil && agent == "opencode":
			// New Chat asks for this list too: plain words there, the output of OpenCode in errors.log.
			h.logError("OpenCode accounts", strings.ReplaceAll(err.Error(), "\n", " "))
			c.SendError("OpenCode did not answer, so its accounts are not shown.")
		case err != nil:
			c.SendError(err.Error())
		case t == "agent-accounts":
			_ = c.SendJSON(reply)
		default:
			h.Broadcast(reply)
			h.apTellAgents()
		}
	})
}

func (h *Hub) renameClaudeAccount(c *Client, m Msg) {
	id, name := strings.TrimSpace(m.Str("id")), accountName(m)
	err := h.editAccounts(func(list []accountEntry) ([]accountEntry, error) {
		i := slices.IndexFunc(list, func(a accountEntry) bool { return a.ID == id })
		switch {
		case i < 0:
			return nil, errors.New("No such account")
		case name == "" || slices.ContainsFunc(list, func(a accountEntry) bool { return a.ID != id && strings.EqualFold(a.Name, name) }):
			return nil, errors.New("Give the account a name of its own")
		}
		list[i].Name = name
		return list, nil
	})
	if err != nil {
		c.SendError(err.Error())
		return
	}
	h.Broadcast(Msg{"t": "claude-accounts", "list": h.loadClaudeAccounts()})
	h.BroadcastSessions()
}

// ---- the same chat on another account ----

// switchAgentChat runs a chat of an agent beside Claude Code on another of its accounts: the account becomes the one in
// use, and the program of the chat starts again. Its chat is in the shared store.
func (h *Hub) switchAgentChat(name, service, to string) error {
	s, ok := h.chat.sessionCopy(name)
	if !ok {
		return errors.New("can't find session: " + name)
	}
	if !s.Headless {
		return errors.New("Only a chat-only chat can switch accounts")
	}
	if m := h.outsideMark(&s); m != nil {
		if m.runs(h) {
			return errors.New(m.refusal())
		}
		return errors.New("Send a message first: it takes the chat over from the program that ended")
	}
	if s.Busy {
		return errors.New("Wait until the agent has finished its answer")
	}
	m := Msg{"name": name, "cwd": s.Path, "harness": s.Window, "headless": true, "guard": pathExists(s.StatusFile + ".guard")}
	if ps := h.pty.get(name); ps != nil {
		ps.stream.mu.Lock()
		mode, model, effort := ps.stream.mode, ps.stream.model, ps.stream.effort
		ps.stream.mu.Unlock()
		if mode != "" {
			m["mode"], m["bypass"] = mode, mode == "bypassPermissions"
		}
		if modelRe.MatchString(model) {
			m["model"] = model
		}
		if effortRe.MatchString(effort) {
			m["effort"] = effort
		}
	}
	if s.JSONLFile != "" && pathExists(s.JSONLFile) {
		m["resume"] = chatIDOf(s.JSONLFile)
	}
	back := h.agentAccountSet(s.Window).Active
	if err := h.useAgentAccount(s.Window, service, to); err != nil {
		return err
	}
	if _, err := h.startSession(maps.Clone(m), name); err != nil {
		if s.Window != "opencode" {
			_ = h.useAgentAccount(s.Window, "", cmp.Or(back, "main"))
		}
		return err
	}
	h.spawn("account list", func() { h.tellAgentAccounts(s.Window) })
	return nil
}

// ---- usage ----

// accountUsage splits the usage row of an agent by account. mttyd learns the numbers of the account in use only, so each
// account keeps the last ones that came while it was in use. list: the rows of the Usage page.
func (h *Hub) accountUsage(list []Msg) []Msg {
	h.plans.fileMu.Lock()
	defer h.plans.fileMu.Unlock()
	file := filepath.Join(h.cacheDir, "account-usage.json")
	kept := ceReadJSONMap(file)
	changed := false
	for i, n := 0, len(list); i < n; i++ {
		row := list[i]
		agent := row.Str("harness")
		if _, ok := accountAgents[agent]; !ok {
			continue
		}
		set := h.agentAccountSet(agent)
		if len(set.List) == 0 {
			continue
		}
		active := cmp.Or(set.Active, "main")
		rows := mapOf(kept[agent])
		if rows == nil {
			rows = map[string]any{}
		}
		title := row.Str("name")
		at, _ := ceAsFloat(row["at"])
		if int64(at) > set.Since { // numbers from the time of the account in use
			saved := maps.Clone(row)
			rows[active], kept[agent], changed = map[string]any(saved), rows, true
		}
		for _, a := range append([]agentAccount{{"main", cmp.Or(set.MainName, "Main")}}, set.List...) {
			own := Msg{}
			if a.ID == active && int64(at) > set.Since {
				own = maps.Clone(row)
			} else if old := mapOf(rows[a.ID]); old != nil {
				own = maps.Clone(Msg(old))
				own["stale"] = true
			} else {
				own = Msg{"agent": row["agent"], "fiveHour": nil, "sevenDay": nil, "windows": []any{}, "at": int64(0), "stale": true}
			}
			own["name"], own["signedIn"], own["harness"] = title+" · "+a.Name, h.accountSignedIn(agent, a.ID), agent+"_"+a.ID
			if a.ID == active {
				own["harness"] = agent
				list[i] = own
			} else {
				list = append(list, own)
			}
		}
	}
	if changed {
		_ = ceWriteJSONAtomic(file, kept)
	}
	return list
}
