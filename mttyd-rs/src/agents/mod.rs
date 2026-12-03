//! Agents and harnesses: the feature table of each agent (agents.js), the command of each harness for a terminal or a
//! chat-only window (the adapters of server.js, claudeHarnessCommand, piCommand, opencodeCommand ...), new sessions
//! (resume, outside chats, Claude Code accounts), the agent list and install, sign-in, models and keys, agent notes.
//! Port of agents.js, harness.js, models.js, notes.js, opensessions.js and those parts of server.js.
//! Owner: the agents worker.

pub mod table;

mod agy;
pub(crate) mod claude;
mod commands;
mod install;
mod keys;
mod modellist;
mod models;
mod notes;
mod opensessions;
mod scripts;
mod session;

pub use install::OC_PATH;
#[allow(unused_imports)]
pub use agy::refresh as agy_refresh;
pub use install::agent_login_start;
pub use session::{Switch, forget_open, refuse_outside, switch_account, take_over, uuid};

use crate::{Config, Hub, Link, harness};
use anyhow::Result;
use regex::Regex;
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::{Duration, Instant};

/// The Node of mtty in the Linux system (shell text: $HOME is the shell's).
pub const NODE_DIR: &str = "$HOME/.local/share/mtty/lfm3";

pub fn conf(cfg: &Config) -> &PathBuf {
    &cfg.conf
}
pub fn home(cfg: &Config) -> &PathBuf {
    &cfg.home
}
pub fn conf_home(cfg: &Config) -> &PathBuf {
    &cfg.home
}

/// A new run keeps the end of the old stream and the old errors as `.prev`: a hang can be traced after the restart of the chat.
pub fn keep_prev(f: &str) -> String {
    format!("{{ tail -c 200000 {f}.stream > {f}.stream.prev; mv -f {f}.err {f}.err.prev; }} 2>/dev/null; ")
}

static PLAIN_WORD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_./+:@%=-]+$").unwrap());

/// A word for the shell: as it is when it has no special character, else in single quotes.
pub fn sq(s: &str) -> String {
    if PLAIN_WORD.is_match(s) { s.to_string() } else { format!("'{}'", s.replace('\'', "'\\''")) }
}

/// Runs a program and collects its output. None when it cannot start or runs past [timeout] (it is killed). The first value
/// tells if it exited with 0.
pub async fn run_out(program: &str, args: &[&str], timeout: Duration) -> Option<(bool, String, String)> {
    let child = tokio::process::Command::new(program).args(args).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped()).kill_on_drop(true).spawn().ok()?;
    let out = tokio::time::timeout(timeout, child.wait_with_output()).await.ok()?.ok()?;
    Some((out.status.success(), String::from_utf8_lossy(&out.stdout).into_owned(), String::from_utf8_lossy(&out.stderr).into_owned()))
}

/// A JSON document from a URL, through curl (the daemon has no HTTP client of its own). None on any failure.
pub async fn fetch_json(url: &str, secs: u64) -> Option<Value> {
    let (ok, out, _) = run_out("curl", &["-fsSL", "--max-time", &secs.to_string(), url], Duration::from_secs(secs + 2)).await?;
    if !ok {
        return None;
    }
    serde_json::from_str(&out).ok()
}

/// The state of a poll of `agy usage`.
#[derive(Default)]
pub struct AgyPoll {
    pub busy: bool,
    /// The card of the last good answer (`{ account, groups }`).
    pub raw: Option<Value>,
    /// The plan numbers of the last good answer (`{ fiveHour, sevenDay, windows }`) and its time (ms).
    pub data: Option<Value>,
    pub at: i64,
    /// False after a failed answer: the numbers are old.
    pub fresh: bool,
    /// The earliest time (ms) of the next poll while a chat works.
    pub next: i64,
}

/// Which open sessions the file holds, and when it was written. `ready` is false until the start has opened the saved ones.
pub struct OpenState {
    pub ready: bool,
    pub sig: String,
    pub at: Instant,
}

impl Default for OpenState {
    fn default() -> Self {
        OpenState { ready: false, sig: String::new(), at: Instant::now() }
    }
}

#[derive(Default)]
pub struct State {
    /// session name -> the conversation id of the window in the store of its agent: the chat that a terminal window resumed.
    /// The chat module reads it (`chat_id`) for the `chat` field of a terminal window.
    pub chat_ids: Mutex<HashMap<String, String>>,
    pub jobs: Mutex<install::Jobs>,
    pub pi_install: Mutex<Option<String>>,
    pub caches: Mutex<modellist::Caches>,
    pub memo_lock: tokio::sync::Mutex<()>,
    pub agy: Mutex<AgyPoll>,
    pub open: Mutex<OpenState>,
    setup: std::sync::OnceLock<()>,
}

/// The conversation id that the window [name] resumed, if any.
pub fn chat_id(hub: &Hub, name: &str) -> Option<String> {
    hub.agents.chat_ids.lock().unwrap().get(name).cloned()
}

/// Writes the scripts, the keys and the notes of the agents once. Each start of a session checks it; `start` runs it first.
pub fn ensure_setup(hub: &Arc<Hub>) {
    hub.agents.setup.get_or_init(|| {
        let cfg = &hub.cfg;
        let _ = std::fs::create_dir_all(keys::pi_dir(cfg));
        // The keys live in the folder of pi first: Oh My Pi gets a copy (it also gets them as variables).
        if let Ok(auth) = std::fs::read_to_string(keys::pi_dir(cfg).join("auth.json")) {
            let _ = keys::to_pi_dirs(cfg, "auth.json", &auth, true);
        }
        commands::write_scripts(cfg);
        let _ = keys::write_omp_env(cfg, &hub.agents);
        write_agent_notes(cfg, &hub.agents);
        let _ = keys::to_pi_dirs(cfg, "models.json", &(serde_json::to_string_pretty(&json!({ "$schema": "https://pi.dev/schemas/models.schema.json", "providers": {} })).unwrap_or_default() + "\n"), false);
    });
}

/// The notes of the agents that read one file for all sessions. Claude Code gets its own file for each start.
pub fn write_agent_notes(cfg: &Config, _st: &State) {
    let go = || -> std::io::Result<()> {
        let f = session::notes_facts(cfg);
        let h = home(cfg);
        keys::to_pi_dirs(cfg, "AGENTS.md", &notes::env_notes(&f, "pi", None), false)?; // pi and Oh My Pi read AGENTS.md in their agent folder
        std::fs::create_dir_all(h.join(".config/opencode"))?;
        std::fs::write(h.join(".config/opencode/AGENTS.md"), notes::env_notes(&f, "opencode", None))?;
        std::fs::create_dir_all(h.join(".codex"))?;
        std::fs::write(h.join(".codex/AGENTS.md"), notes::env_notes(&f, "codex", None))?; // Codex reads it as its global instructions
        // Antigravity reads ~/.gemini/AGENTS.md as global rules; Hermes reads ~/.hermes/SOUL.md in each session. The user can
        // edit both: the notes go in a marked block. SOUL.md only when Hermes made it: its installer writes the default persona.
        std::fs::create_dir_all(h.join(".gemini"))?;
        for file in [h.join(".gemini/AGENTS.md"), h.join(".hermes/SOUL.md")] {
            let hermes = file.to_string_lossy().contains(".hermes");
            if hermes && !file.exists() {
                continue;
            }
            let old = std::fs::read_to_string(&file).unwrap_or_default();
            let next = notes::with_block(&old, &notes::env_notes(&f, if hermes { "hermes" } else { "antigravity" }, None));
            if next != old {
                std::fs::write(&file, next)?;
            }
        }
        Ok(())
    };
    if let Err(e) = go() {
        eprintln!("agent notes: {e}");
    }
}

/// Startup work: the scripts and notes, the saved sessions open again after the end of the whole app, and the list of open
/// sessions is kept in a file. Started once (main.rs: `tokio::spawn(agents::start(hub.clone()))`).
pub async fn start(hub: Arc<Hub>) {
    ensure_setup(&hub);
    session::restore_open_sessions(&hub).await;
    // The Antigravity plan poll runs every 5 s like pollPlanAll, only while an app is connected.
    let mut tick = 0u32;
    loop {
        let rows = hub.sessions().await;
        session::save_open_sessions(&hub, &rows);
        tokio::time::sleep(Duration::from_secs(2)).await;
        tick += 1;
        if tick % 3 == 0 && !hub.clients.lock().await.is_empty() {
            agy::poll_plan(&hub, false).await;
        }
    }
}

/// The saved list holds only the sessions that run: a closed session leaves it (main.rs: call it from `kill`).
pub fn forget(hub: &Arc<Hub>, name: &str) {
    forget_open(hub, name);
}

fn text<'a>(m: &'a Value, k: &str) -> &'a str {
    m.get(k).and_then(Value::as_str).unwrap_or("")
}

fn opt<'a>(m: &'a Value, k: &str) -> Option<&'a str> {
    m.get(k).and_then(Value::as_str).filter(|s| !s.is_empty())
}

async fn models_reply(hub: &Arc<Hub>, harness: &Value) -> Value {
    let name = harness.as_str().unwrap_or("");
    let mut o = Map::new();
    o.insert("t".into(), json!("models"));
    o.insert("harness".into(), harness.clone());
    if let Some(l) = modellist::model_list(hub, name).await.as_object() {
        o.extend(l.clone());
    }
    Value::Object(o)
}

static ANSI: LazyLock<Regex> = LazyLock::new(|| Regex::new("\x1b\\[[0-9;]*m").unwrap());
static BOX: LazyLock<Regex> = LazyLock::new(|| Regex::new("^[│◇◆└┌●○\\s]+").unwrap());

/// Messages: agents, agent-install, agent-remove, agent-login-start, oc-auth-list, models, claude-accounts,
/// claude-account-add, claude-account-remove, pi-status, pi-install, pi-key, openrouter-key, agent-key, go-key,
/// agy-usage, agy-orchestrator, agy-orchestrator-set, window.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let hub = l.hub.clone();
    let cfg = &hub.cfg;
    match t {
        "agents" => l.reply(json!({ "t": "agents", "list": install::agent_list(&hub) })),
        "agent-install" => install::agent_run(&hub, text(m, "id"), "install").await?,
        "agent-remove" => install::agent_run(&hub, text(m, "id"), "remove").await?,
        "agy-usage" => {
            let mut r = json!({ "t": "agy-usage" });
            if let (Some(o), Some(u)) = (r.as_object_mut(), agy::usage(&hub, true).await.as_object()) {
                o.extend(u.clone());
            }
            l.reply(r);
        }
        "agy-orchestrator" => l.reply(with_t("agy-orchestrator", agy::orchestrator_state(cfg))),
        "agy-orchestrator-set" => l.reply(with_t("agy-orchestrator", agy::orchestrator_save(cfg, opt(m, "planner"), opt(m, "executor"))?)),
        // Sign In: the login command of the agent runs in a terminal window of its own; the app opens it.
        "agent-login-start" => {
            let s = install::agent_login_start(&hub, text(m, "id"), opt(m, "target"), opt(m, "action")).await?;
            l.reply(json!({ "t": "created", "session": s }));
            l.reply(json!({ "t": "agent-login", "id": m.get("id"), "kind": "terminal", "session": s }));
        }
        "oc-auth-list" => {
            let out = match run_out("sh", &["-c", &format!("{OC_PATH}; opencode auth list 2>&1")], Duration::from_secs(20)).await {
                Some((_, o, e)) => if o.is_empty() { e } else { o },
                None => String::new(),
            };
            let lines: Vec<String> = out.split('\n').map(|x| BOX.replace(&ANSI.replace_all(x, ""), "").trim().to_string()).filter(|x| !x.is_empty()).take(40).collect();
            l.reply(json!({ "t": "ocauth-list", "lines": lines }));
        }
        "claude-accounts" => l.reply(json!({ "t": "claude-accounts", "list": claude::account_list(cfg) })),
        "claude-account-add" => {
            claude::account_add(cfg, text(m, "name"))?;
            hub.broadcast(json!({ "t": "claude-accounts", "list": claude::account_list(cfg) })).await;
        }
        "claude-account-remove" => {
            let id = text(m, "id");
            let h = claude::account_harness(id);
            if claude::accounts(cfg).iter().any(|a| a["id"] == json!(id)) && hub.sessions().await.iter().any(|s| s["window"] == json!(h)) {
                anyhow::bail!("Close the sessions of this account first");
            }
            claude::account_remove(cfg, id)?;
            hub.broadcast(json!({ "t": "claude-accounts", "list": claude::account_list(cfg) })).await;
        }
        "pi-status" => l.reply(install::pi_status(&hub)),
        "pi-install" => {
            install::install_pi(&hub);
            l.reply(install::pi_status(&hub));
        }
        "pi-key" => {
            keys::save_pi_key(cfg, &hub.agents, text(m, "provider"), text(m, "key"))?;
            install::tell_pi(&hub).await;
        }
        "models" => {
            let r = models_reply(&hub, m.get("harness").unwrap_or(&Value::Null)).await;
            l.reply(r);
        }
        "openrouter-key" => {
            keys::save_or_key(cfg, &hub.agents, text(m, "key"))?;
            l.reply(models_reply(&hub, &json!("openrouter")).await);
            install::tell_pi(&hub).await;
        }
        // The API key of an agent with no sign-in: the sign-in sheet of the app asks for it.
        "agent-key" => {
            match keys::save_agent_key(cfg, &hub.agents, text(m, "id"), text(m, "key")) {
                Ok(()) => l.reply(json!({ "t": "agent-key", "id": m.get("id"), "ok": true })),
                Err(e) => l.reply(json!({ "t": "agent-key", "id": m.get("id"), "ok": false, "error": e.to_string() })),
            }
            l.reply(json!({ "t": "agents", "list": install::agent_list(&hub) }));
        }
        "go-key" => {
            keys::save_go_key(cfg, &hub.agents, text(m, "key"))?;
            l.reply(models_reply(&hub, &json!("opencode")).await);
        }
        "window" => {
            let s = opt(m, "session").map(str::to_string).or_else(|| l.session.clone()).unwrap_or_default();
            session::select_window(&hub, &s, text(m, "harness")).await?;
        }
        _ => return Ok(false),
    }
    Ok(true)
}

fn with_t(t: &str, v: Value) -> Value {
    let mut o = Map::new();
    o.insert("t".into(), json!(t));
    if let Some(m) = v.as_object() {
        o.extend(m.clone());
    }
    Value::Object(o)
}

/// The caps of a harness in a mode ("terminal" or "chat"), as the app reads them in a session row. The kind of a harness comes
/// from its name, then from its command in harness.json (the config folder is ~/.config/mtty, as in main.rs).
pub fn caps(harness: &str, chat: bool) -> Value {
    let conf = std::env::var("HOME").map(|h| PathBuf::from(h).join(".config").join("mtty")).unwrap_or_default();
    table::caps_of(harness::kind_of(&conf, harness), Some(if chat { "chat" } else { "terminal" }))
}

/// Starts a session for a `new` message. Each session runs one program in the PTY host.
pub async fn new_session(hub: &Arc<Hub>, m: &Value) -> Result<String> {
    session::new_session_with(hub, session::NewArgs::from_message(m)).await
}
