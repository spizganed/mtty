//! Agents and harnesses: the feature table of each agent (agents.js), the command of each harness for a terminal or a
//! chat-only window (the adapters of server.js, claudeHarnessCommand, piCommand, opencodeCommand ...), new sessions
//! (resume, outside chats, Claude Code accounts), the agent list and install, sign-in, models and keys, agent notes.
//! Port of agents.js, harness.js, models.js, notes.js, opensessions.js and those parts of server.js.
//! Owner: the agents worker.

use crate::{Hub, Link, harness};
use anyhow::{Result, bail};
use serde_json::{Map, Value, json};
use std::path::PathBuf;
use std::sync::Arc;

#[derive(Default)]
pub struct State {}

/// Messages: agents, agent-install, agent-remove, agent-login-start, oc-auth-list, models, claude-accounts,
/// claude-account-add, claude-account-remove, pi-status, pi-install, pi-key, openrouter-key, agent-key, go-key,
/// agy-usage, agy-orchestrator, agy-orchestrator-set, window.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let _ = (l, t, m);
    Ok(false)
}

/// The caps of a harness in a mode ("terminal" or "chat"), as the app reads them in a session row.
pub fn caps(harness: &str, chat: bool) -> Value {
    let _ = (harness, chat);
    Value::Null
}

/// Starts a session for a `new` message. Each session runs one program in the PTY host.
pub async fn new_session(hub: &Arc<Hub>, m: &Value) -> Result<String> {
    let _g = hub.new_lock.lock().await;
    let conf = &hub.cfg.conf;
    let harness = m.get("harness").and_then(Value::as_str).unwrap_or("claude");
    if !harness::is_harness(conf, harness) {
        bail!("unknown harness: {harness}");
    }
    let dir = m.get("cwd").and_then(Value::as_str).map(PathBuf::from).unwrap_or_else(|| hub.cfg.home.clone());
    if !dir.is_dir() {
        bail!("No such folder: {}", dir.display());
    }
    let name = m.get("name").and_then(Value::as_str).map(str::to_string).or_else(|| dir.file_name().map(|f| f.to_string_lossy().into_owned())).unwrap_or_default();
    let base = crate::clean_name(&name);
    let taken: Vec<String> = hub.host_sessions().await.iter().filter_map(|x| x.get("id").and_then(Value::as_str).map(str::to_string)).collect();
    let mut id = base.clone();
    let mut n = 2;
    while taken.contains(&id) {
        id = format!("{base}-{n}");
        n += 1;
    }
    let shell = m.get("shell").and_then(Value::as_str);
    let command = match harness::custom_command(conf, harness) {
        Some(c) if c != "shell" => c,
        _ if harness == "shell" => harness::user_shell(shell, true, false, &hub.cfg.dir.join("shell")),
        _ => bail!("{harness} is not in the Rust mttyd yet"),
    };
    let status = hub.fresh_status(&id, harness)?;
    let mut env: Map<String, Value> = std::env::vars().filter(|(k, _)| !crate::strip_env(k)).map(|(k, v)| (k, json!(v))).collect();
    for (k, v) in [("SHELL", "/bin/bash"), ("COLORTERM", "truecolor"), ("TERM", "xterm-256color")] {
        env.insert(k.into(), json!(v));
    }
    env.insert("MTTY_SESSION".into(), json!(id));
    env.insert("MTTY_STATUS".into(), json!(status.display().to_string()));
    let c = hub.host().await?;
    c.request("spawn", json!({ "id": id, "name": harness, "file": "/bin/sh", "args": ["-c", command], "cwd": dir.display().to_string(), "env": env, "cols": 80, "rows": 24 })).await?;
    hub.host_sessions().await;
    Ok(id)
}
