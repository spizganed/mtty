//! The slash commands of the chat box: the Claude Code built-ins, skills, command files and the `claude -p` probe.

use super::*;

/// The slash commands for the chat box hints: the Claude Code built-ins, then skills and command files.
pub(super) const BUILTIN: &[(&str, &str)] = &[
    ("clear", "Start a new conversation"), ("compact", "Summarise the conversation to free context"), ("context", "Show the context use"), ("model", "Change the model"),
    ("effort", "Change the effort level"), ("usage", "Show the plan usage limits"), ("cost", "Show the cost of this session"), ("resume", "Open an earlier conversation"),
    ("rewind", "Go back to an earlier point"), ("init", "Write a CLAUDE.md for this project"), ("review", "Review a pull request"), ("memory", "Edit the memory files"),
    ("config", "Open the settings"), ("status", "Show the version, model and account"), ("agents", "Manage subagents"), ("mcp", "Manage MCP servers"),
    ("permissions", "Manage tool permissions"), ("hooks", "Manage hooks"), ("export", "Export the conversation"), ("add-dir", "Add a working folder"),
    ("doctor", "Check the installation"), ("login", "Sign in"), ("logout", "Sign out"), ("help", "Show help"), ("exit", "Quit Claude Code"), ("quit", "Quit Claude Code"),
    ("fast", "Turn fast mode on or off"), ("plan", "Enter plan mode"), ("theme", "Change the theme"), ("diff", "Show the changes of this session"),
    ("copy", "Copy the last reply"), ("branch", "Branch the conversation"), ("btw", "Ask a side question"), ("rename", "Rename the conversation"),
    ("recap", "Recap the conversation"), ("tasks", "Show the background tasks"), ("skills", "List the skills"), ("plugin", "Manage plugins"),
    ("output-style", "Change the output style"), ("color", "Set the prompt bar color"), ("ide", "Connect to an IDE"), ("terminal-setup", "Set up the terminal keys"),
    ("feedback", "Send feedback"), ("upgrade", "Upgrade the plan"), ("security-review", "Review the changes for security problems"),
    ("ultrareview", "Review the branch in the cloud"), ("remote-control", "Control this session from another device"),
];

/// A chat-only bridge window: the commands of its bridge, then the skills and commands that the bridge read from the agent.
pub(super) fn bridge_commands(own: &[(&str, &str)], from_agent: &[Value]) -> Vec<Value> {
    let mut out: Vec<Value> = own.iter().map(|(n, d)| json!({ "name": n, "description": d })).collect();
    let mut seen: HashSet<String> = own.iter().map(|(n, _)| n.to_string()).collect();
    for c in from_agent {
        let name = c.as_str().map(str::to_string).unwrap_or_else(|| s(c, "name").to_string());
        if name.is_empty() || !seen.insert(name.clone()) {
            continue;
        }
        let d = if c.is_string() { String::new() } else { text::head(&s(c, "description").split_whitespace().collect::<Vec<_>>().join(" "), 160).to_string() };
        out.push(json!({ "name": name, "description": d }));
    }
    out
}

/// The slash commands of the window in front. A shell and a terminal window have none (the terminal shows its own).
pub(super) fn commands_of(hub: &Arc<Hub>, cwd: Option<&str>, window: &str, headless: bool, from_agent: &[Value]) -> Vec<Value> {
    let conf = &hub.cfg.conf;
    let kind = kinds::kind_of(conf, window);
    if kinds::is_claude(conf, window) {
        return claude_slash_commands(hub, cwd, window);
    }
    if !headless {
        return vec![];
    }
    if kinds::is_acp(&kind) {
        return bridge_commands(crate::acp_bridge::SLASH, from_agent);
    }
    if kind == "pi" {
        return bridge_commands(&[], from_agent);
    }
    vec![]
}

/// The slash commands of a Claude Code window: the probe, the skills and the command files.
pub(super) fn claude_slash_commands(hub: &Arc<Hub>, cwd: Option<&str>, harness: &str) -> Vec<Value> {
    let home = &hub.cfg.home;
    let config_dir = kinds::config_dir(home, &hub.cfg.conf, harness);
    let key = format!("{}\n{}", config_dir.display(), cwd.unwrap_or(""));
    probe_claude_commands(hub, &key, &config_dir, cwd);
    // The names come from Claude Code itself (a probe, cached). The descriptions come from our list and the skill files.
    let mut known: IndexMap<String, String> = BUILTIN.iter().map(|(n, d)| (n.to_string(), d.to_string())).collect();
    let mut dirs = vec![config_dir.clone(), home.join(".claude")];
    if let Some(c) = cwd {
        dirs.push(Path::new(c).join(".claude"));
    }
    for d in dirs {
        for name in crate::util::safe_list(&d.join("skills")) {
            let f = d.join("skills").join(&name).join("SKILL.md");
            if f.exists() {
                known.insert(name, local_commands::frontmatter(&f, "description"));
            }
        }
        for f in crate::util::safe_list(&d.join("commands")).into_iter().filter(|f| f.ends_with(".md")) {
            let desc = local_commands::frontmatter(&d.join("commands").join(&f), "description");
            known.insert(f[..f.len() - 3].to_string(), desc);
        }
    }
    // The probe is cached for 12 h: a skill or a command file added since then is not in it. The files on disk join the probed names.
    let probed: Option<Vec<String>> = lock(hub).commands_cache.get(&key).and_then(|v| v.get("names")).and_then(Value::as_array).map(|a| a.iter().filter_map(Value::as_str).map(str::to_string).collect());
    let names: Vec<String> = match probed {
        Some(p) => {
            let mut all: IndexMap<String, ()> = p.into_iter().map(|n| (n, ())).collect();
            for k in known.keys().filter(|k| !BUILTIN.iter().any(|(b, _)| b == k)) {
                all.insert(k.clone(), ());
            }
            all.into_keys().collect()
        }
        None => known.keys().cloned().collect(),
    };
    names.into_iter().map(|n| json!({ "description": known.get(&n).cloned().unwrap_or_default(), "name": n })).collect()
}

/// Claude Code names its own slash commands (built-ins, skills, plugins) in the init line of a `claude -p` stream. A probe
/// runs one at most every 12 h for each config folder and folder; it saves no session.
pub(super) fn probe_claude_commands(hub: &Arc<Hub>, key: &str, config_dir: &Path, cwd: Option<&str>) {
    {
        let mut g = lock(hub);
        let fresh = g.commands_cache.get(key).and_then(|v| v.get("at")).and_then(Value::as_u64).is_some_and(|at| now_ms() - at < 12 * 3_600_000);
        if g.probing || fresh {
            return;
        }
        g.probing = true;
    }
    /// Ends the probe in every case, also when its task panics or is dropped: a probe that never ends stops all probes.
    struct Probing(Arc<Hub>);
    impl Drop for Probing {
        fn drop(&mut self) {
            lock(&self.0).probing = false;
        }
    }
    let (hub, key, config_dir) = (hub.clone(), key.to_string(), config_dir.to_path_buf());
    let dir = cwd.map(PathBuf::from).filter(|d| d.is_dir()).unwrap_or_else(|| hub.cfg.home.clone());
    let probing = Probing(hub.clone());
    tokio::spawn(async move {
        use tokio::io::AsyncBufReadExt;
        let _probing = probing;
        let child = tokio::process::Command::new("claude")
            .args(["-p", "x", "--output-format", "stream-json", "--verbose", "--no-session-persistence"])
            .current_dir(dir)
            .env("CLAUDE_CONFIG_DIR", &config_dir)
            .env("IS_SANDBOX", "1")
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::piped())
            .stderr(std::process::Stdio::null())
            .kill_on_drop(true)
            .spawn();
        let names = async {
            let mut child = child.ok()?;
            let mut lines = tokio::io::BufReader::new(child.stdout.take()?).lines();
            while let Ok(Some(l)) = lines.next_line().await {
                if let Ok(e) = serde_json::from_str::<Value>(&l) {
                    if e["subtype"] == "init" {
                        return e.get("slash_commands").and_then(Value::as_array).cloned();
                    }
                }
            }
            None
        };
        let names = tokio::time::timeout(Duration::from_secs(90), names).await.ok().flatten();
        if let Some(n) = names.filter(|n| !n.is_empty()) {
            let (file, data) = {
                let mut g = lock(&hub);
                g.commands_cache.insert(key, json!({ "at": now_ms(), "names": n }));
                (g.conf.join("claude-commands.json"), Value::Object(g.commands_cache.clone()).to_string())
            };
            let _ = write_atomic(&file, data.as_bytes());
        }
    });
}
