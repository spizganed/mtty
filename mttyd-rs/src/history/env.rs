//! The paths and the harness table that the readers of this module need. A `Env` is cheap to clone: it goes into the
//! blocking jobs. Port of the path constants and the harness helpers of server.js (CONFIG_DIR, isClaude, kindOf, claudeAccounts ...).

use crate::util::LockExt;
use crate::Hub;
use regex::Regex;
use serde_json::Value;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

#[derive(Clone, Debug)]
pub struct Env {
    pub home: PathBuf,
    pub conf: PathBuf,
    pub status: PathBuf,
}

/// One Claude Code account of the Usage page: the main one and each `claude-accounts.json` entry.
#[derive(Clone, Debug)]
pub struct Account {
    pub harness: String,
    pub name: String,
    pub signed_in: bool,
}

/// The kinds that are known by their harness name (agents.js NAMED_KINDS).
const NAMED_KINDS: &[&str] = &["codex", "opencode", "hermes", "antigravity", "cursor", "grok", "deepseek", "shell"];
/// The ACP agents whose chat the bridge writes in full (store "bridge"), and those with a session list (`list`).
pub const BRIDGE_AGENTS: &[&str] = &["antigravity", "cursor", "grok", "deepseek"];
pub const LIST_AGENTS: &[&str] = &["cursor", "grok", "deepseek"];

/// The folder name of the bridge transcripts of an ACP agent (`<slug>-chat`).
pub fn acp_slug(harness: &str) -> Option<&'static str> {
    Some(match harness {
        "antigravity" => "agy",
        "hermes" => "hermes",
        "cursor" => "cursor",
        "grok" => "grok",
        "deepseek" => "deepseek",
        "opencode" => "opencode",
        "codex" => "codex",
        _ => return None,
    })
}

fn re(cell: &'static OnceLock<Regex>, p: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(p).expect("regex"))
}

impl Env {
    pub fn of(hub: &Hub) -> Env {
        Env::of_cfg(&hub.cfg)
    }
    pub fn of_cfg(cfg: &crate::Config) -> Env {
        Env { home: cfg.home.clone(), conf: cfg.conf.clone(), status: cfg.status.clone() }
    }

    pub fn cache_dir(&self) -> PathBuf {
        self.home.join(".cache").join("mtty")
    }
    pub fn pi_history(&self, harness: &str) -> PathBuf {
        self.home.join(".local/share/mtty").join(if harness == "pimono" { "pimono-history" } else { "pi-history" })
    }
    /// The folders with sessions of Oh My Pi (`pi`) and pi (`pimono`): the kept ones and the one of each window.
    pub fn pi_dirs(&self) -> Vec<(PathBuf, &'static str)> {
        let mut dirs = vec![(self.pi_history("pi"), "pi"), (self.pi_history("pimono"), "pimono")];
        for f in crate::util::safe_list(&self.status).into_iter().filter(|f| f.ends_with(".pi")) {
            dirs.push((self.status.join(&f), if f.ends_with(".pimono.json.pi") { "pimono" } else { "pi" }));
        }
        dirs
    }
    /// The newest copy of the session file `name` of `harness`: the one that History lists.
    pub fn pi_file(&self, harness: &str, name: &str) -> Option<PathBuf> {
        let files = self.pi_dirs().into_iter().filter(|(_, h)| (*h == "pimono") == (harness == "pimono")).flat_map(|(d, _)| pi_files(&d));
        files.filter(|f| f.file_name().is_some_and(|n| n == name)).max_by_key(|f| f.metadata().and_then(|m| m.modified()).ok())
    }
    pub fn pi_chat(&self) -> PathBuf {
        self.home.join(".local/share/mtty/pi-chat")
    }
    pub fn acp_chat_dir(&self, harness: &str) -> Option<PathBuf> {
        acp_slug(harness).map(|s| self.home.join(".local/share/mtty").join(format!("{s}-chat")))
    }
    pub fn hermes_db(&self) -> PathBuf {
        self.home.join(".hermes/state.db")
    }
    pub fn oc_db(&self) -> PathBuf {
        self.home.join(".local/share/opencode/opencode.db")
    }
    pub fn agy_index(&self) -> PathBuf {
        self.home.join(".gemini/antigravity-cli/conversation_summaries.db")
    }
    pub fn agy_brain(&self) -> PathBuf {
        super::agysub::brain_of(&self.home)
    }
    pub fn status_file(&self, session: &str, harness: &str) -> PathBuf {
        self.status.join(format!("{session}.{harness}.json"))
    }

    /// The command of a harness: the built-in Claude Code ones, harness.json, then the accounts (as the Node mttyd builds HARNESS).
    pub fn command_of(&self, harness: &str) -> String {
        if let Some(a) = self.accounts_file().iter().find(|a| format!("claude_{}", a.0) == harness) {
            return format!("CLAUDE_CONFIG_DIR={} claude", a.2);
        }
        if let Some(c) = crate::harness::custom_command(&self.conf, harness) {
            return c;
        }
        match harness {
            "claude" => "claude".into(),
            "openrouter" => "CLAUDE_CONFIG_DIR=$HOME/.claude-or claude".into(),
            "pi" => "omp.sh".into(),
            "pimono" => "pimono.sh".into(),
            _ => String::new(),
        }
    }

    /// `(id, name, dir)` of each entry of claude-accounts.json.
    fn accounts_file(&self) -> Vec<(String, String, String)> {
        crate::util::read_json(&self.conf.join("claude-accounts.json"))["accounts"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter_map(|a| {
            Some((a["id"].as_str()?.to_string(), a["name"].as_str().unwrap_or("").to_string(), a["dir"].as_str().unwrap_or("").to_string()))
        }).collect()
    }

    /// True when the command of the harness runs Claude Code.
    pub fn is_claude(&self, harness: &str) -> bool {
        static R: OnceLock<Regex> = OnceLock::new();
        re(&R, r"\bclaude\b").is_match(&self.command_of(harness))
    }

    /// True when the command of the harness runs pi or Oh My Pi.
    pub fn is_pi(&self, harness: &str) -> bool {
        static R: OnceLock<Regex> = OnceLock::new();
        re(&R, r"\b(omp|pimono)\.sh\b").is_match(&self.command_of(harness))
    }

    /// The kind of a harness: a key of the feature table of agents.js. A name that is not known is "custom".
    pub fn kind_of(&self, harness: &str) -> &'static str {
        if let Some(k) = NAMED_KINDS.iter().find(|k| **k == harness) {
            return k;
        }
        if self.is_claude(harness) {
            "claude"
        } else if self.is_pi(harness) {
            "pi"
        } else {
            "custom"
        }
    }

    /// The config folder of a Claude Code harness.
    pub fn config_dir(&self, harness: &str) -> PathBuf {
        static R: OnceLock<Regex> = OnceLock::new();
        let cmd = self.command_of(harness);
        match re(&R, r"CLAUDE_CONFIG_DIR=(\S+)").captures(&cmd) {
            Some(m) => {
                let d = &m[1];
                let rest = d.strip_prefix("$HOME").or_else(|| d.strip_prefix('~'));
                match rest {
                    Some(r) => PathBuf::from(format!("{}{r}", self.home.display())),
                    None => PathBuf::from(d),
                }
            }
            None => self.home.join(".claude"),
        }
    }

    /// The Claude Code harnesses, one for each config folder: `(folder, harness)`.
    pub fn claude_configs(&self) -> Vec<(PathBuf, String)> {
        let mut out: Vec<(PathBuf, String)> = Vec::new();
        for h in crate::harness::list(&self.conf) {
            if h == "shell" || !self.is_claude(&h) {
                continue;
            }
            let d = self.config_dir(&h);
            if !out.iter().any(|(x, _)| *x == d) {
                out.push((d, h));
            }
        }
        out
    }

    /// True when the account can run: a key in the environment or its settings, or a login file there (only its presence is
    /// checked: mttyd does not read a login file of an agent here).
    pub fn claude_signed_in(&self, harness: &str) -> bool {
        if std::env::var("ANTHROPIC_API_KEY").is_ok_and(|v| !v.is_empty()) {
            return true;
        }
        let dir = self.config_dir(harness);
        let s = crate::util::read_json(&dir.join("settings.json"));
        let set = |k: &str| s["env"][k].as_str().is_some_and(|v| !v.is_empty());
        if set("ANTHROPIC_AUTH_TOKEN") || set("ANTHROPIC_API_KEY") {
            return true;
        }
        dir.join(".credentials.json").exists()
    }

    /// The main account and each account of claude-accounts.json.
    pub fn claude_accounts(&self) -> Vec<Account> {
        let mut list = vec![("claude".to_string(), "Main".to_string())];
        list.extend(self.accounts_file().into_iter().map(|(id, name, _)| (format!("claude_{id}"), name)));
        list.into_iter().map(|(harness, name)| Account { signed_in: self.claude_signed_in(&harness), harness, name }).collect()
    }

    /// The transcript that the bridge of a chat-only window writes (all of the chat, or only its notes when the agent has its
    /// own store), or the Claude Code transcript.
    pub fn bridge_transcript(&self, harness: &str, cwd: &str, id: &str) -> PathBuf {
        if self.is_pi(harness) {
            return self.pi_chat().join(format!("{id}.jsonl"));
        }
        if let Some(d) = self.acp_chat_dir(harness) {
            return d.join(format!("{id}.jsonl"));
        }
        self.config_dir(harness).join("projects").join(slug(cwd)).join(format!("{id}.jsonl"))
    }

    /// The project of a folder: the folder after a "projects" folder (any case, any machine: a chat synced from a PC counts),
    /// when ~/projects has a folder of that name. A renamed project keeps its chats through project-aliases.json in the config
    /// folder (`{ "old name": "new name" }`). Null: a folder of the phone (home, /tmp, a folder that is gone).
    pub fn project_of(&self, dir: &str, names: &[String]) -> Value {
        let parts: Vec<&str> = dir.split('/').collect();
        let Some(at) = parts.iter().position(|x| x.eq_ignore_ascii_case("projects")) else { return Value::Null };
        let Some(first) = parts.get(at + 1).filter(|n| !n.is_empty()) else { return Value::Null };
        let aliases = crate::util::read_json(&self.conf.join("project-aliases.json"));
        let name = aliases[*first].as_str().filter(|s| !s.is_empty()).unwrap_or(first);
        names.iter().find(|x| x.eq_ignore_ascii_case(name)).map(|x| Value::from(x.clone())).unwrap_or(Value::Null)
    }

    /// The folders in ~/projects.
    pub fn project_names(&self) -> Vec<String> {
        std::fs::read_dir(self.home.join("projects")).map(|d| d.filter_map(|e| e.ok()).filter(|e| e.path().is_dir()).map(|e| e.file_name().to_string_lossy().into_owned()).collect()).unwrap_or_default()
    }
}

/// The folder name Claude Code gives a project folder: every character that is no letter or digit becomes "-".
pub fn slug(cwd: &str) -> String {
    cwd.chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '-' }).collect()
}

/// The newest `.jsonl` below a pi session folder (the `--session-dir` of a window), at most 2 levels deep.
pub fn newest_pi_session(dir: &Path) -> Option<PathBuf> {
    fn walk(d: &Path, depth: usize, best: &mut Option<(PathBuf, std::time::SystemTime)>) {
        for f in crate::util::safe_list(d) {
            let path = d.join(&f);
            let Ok(st) = std::fs::metadata(&path) else { continue };
            if st.is_dir() && depth < 2 {
                walk(&path, depth + 1, best);
            } else if f.ends_with(".jsonl") && !pi_sub_file(&path) {
                let m = st.modified().unwrap_or(std::time::UNIX_EPOCH);
                if best.as_ref().is_none_or(|b| m > b.1) {
                    *best = Some((path, m));
                }
            }
        }
    }
    let mut best = None;
    walk(dir, 0, &mut best);
    best.map(|b| b.0)
}

/// A session of Oh My Pi keeps its subagents (and its change log) in a folder with its own name: `<id>/<agent>.jsonl` next to
/// `<id>.jsonl`. Those files are not chats of the user.
pub fn pi_sub_file(path: &Path) -> bool {
    path.parent().is_some_and(|d| {
        let mut s = d.as_os_str().to_os_string();
        s.push(".jsonl");
        Path::new(&s).exists()
    })
}

/// The `.jsonl` chat files of a pi folder, at most 2 levels deep, with no subagent files.
pub fn pi_files(dir: &Path) -> Vec<PathBuf> {
    fn walk(d: &Path, depth: usize, out: &mut Vec<PathBuf>) {
        for f in crate::util::safe_list(d) {
            let path = d.join(&f);
            let Ok(st) = std::fs::metadata(&path) else { continue };
            if st.is_dir() && depth < 2 {
                walk(&path, depth + 1, out);
            } else if f.ends_with(".jsonl") && !pi_sub_file(&path) {
                out.push(path);
            }
        }
    }
    let mut out = Vec::new();
    walk(dir, 0, &mut out);
    out
}

/// The rollout file of a Codex chat, found by the chat id in its name. A found file is kept: the reader asks 5 times a second.
pub fn codex_resume_file(home: &Path, id: &str) -> Option<PathBuf> {
    static KNOWN: std::sync::Mutex<Option<std::collections::HashMap<String, PathBuf>>> = std::sync::Mutex::new(None);
    if id.is_empty() {
        return None;
    }
    if let Some(p) = KNOWN.lock_ok().get_or_insert_with(Default::default).get(id) {
        if p.exists() {
            return Some(p.clone());
        }
    }
    fn walk(d: &Path, depth: usize, suffix: &str, found: &mut Option<PathBuf>) {
        for f in crate::util::safe_list(d) {
            let path = d.join(&f);
            if f.ends_with(suffix) {
                *found = Some(path);
            } else if found.is_none() && depth < 3 && path.is_dir() {
                walk(&path, depth + 1, suffix, found);
            }
        }
    }
    let mut found = None;
    walk(&home.join(".codex/sessions"), 0, &format!("{id}.jsonl"), &mut found);
    if let Some(p) = &found {
        KNOWN.lock_ok().get_or_insert_with(Default::default).insert(id.to_string(), p.clone());
    }
    found
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slug_replaces_every_non_alphanumeric() {
        assert_eq!(slug("/root/projects/my app"), "-root-projects-my-app");
    }

    #[test]
    fn project_of_follows_aliases_and_case() {
        let e = Env { home: "/h".into(), conf: "/nonexistent".into(), status: "/s".into() };
        let names = vec!["Mtty".to_string()];
        assert_eq!(e.project_of("/root/Projects/mtty/app", &names), Value::from("Mtty"));
        assert_eq!(e.project_of("/root", &names), Value::Null);
        assert_eq!(e.project_of("/root/projects/other", &names), Value::Null);
    }
}
