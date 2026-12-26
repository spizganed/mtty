//! Cross-harness delegates: another signed-in agent runs a task in its own process group and writes its stream.
//! Port of delegates.js and the delegate parts of server.js (runDelegateMcp, subagent-stop, delegates list).
//! The engine (store, commands, the run) is in `engine`: plain threads, shared with the `mttyd delegate` command.
//! Owner: the CLI worker.

pub mod engine;

use crate::{Hub, Link};
use anyhow::Result;
use serde_json::{Value, json};
use std::collections::HashSet;
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

pub use engine::{Scan, delegate_ids_in};

#[derive(Default)]
pub struct State {}

/// How long the MCP tool `delegate` waits for the answer. A longer run goes on, and its finish note brings the answer.
const MCP_WAIT_SECS: u64 = 540;

type Ids = std::sync::Mutex<HashSet<String>>;
/// The delegates whose finish note is on its way, and those that a `delegate_wait` waits for.
static NOTING: std::sync::LazyLock<Ids> = std::sync::LazyLock::new(Default::default);
static WAITED: std::sync::LazyLock<Ids> = std::sync::LazyLock::new(Default::default);

/// An id in one of the sets, until the drop.
struct Hold(&'static Ids, String);
impl Hold {
    /// None: another task holds it.
    fn take(set: &'static Ids, id: &str) -> Option<Hold> {
        set.lock().unwrap_or_else(|e| e.into_inner()).insert(id.to_string()).then(|| Hold(set, id.to_string()))
    }
}
impl Drop for Hold {
    fn drop(&mut self) {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).remove(&self.1);
    }
}

fn truthy_key(m: &Value, k: &str) -> bool {
    m.get(k).is_some_and(engine::is_truthy)
}

/// How many tasks that [session] handed to other agents run now. Every look at the sessions asks: a folder where none ran is read
/// again only when it changed (each write of a meta file renames it into place).
pub fn running(session: &str) -> usize {
    static IDLE: std::sync::LazyLock<std::sync::Mutex<std::collections::HashMap<String, std::time::SystemTime>>> = std::sync::LazyLock::new(Default::default);
    let Some(at) = engine::safe_id(session).then(|| engine::delegates_dir().join(session)).and_then(|d| std::fs::metadata(d).ok()?.modified().ok()) else { return 0 };
    if IDLE.lock().unwrap_or_else(|e| e.into_inner()).get(session) == Some(&at) {
        return 0;
    }
    let n = engine::list_delegates(session, &engine::delegates_dir()).iter().filter(|m| !m.get("done").is_some_and(engine::is_truthy)).count();
    // The clock of the file system ticks every few ms: a folder that changed just now can change again with the same time.
    if n == 0 && at.elapsed().is_ok_and(|age| age > Duration::from_secs(1)) {
        IDLE.lock().unwrap_or_else(|e| e.into_inner()).insert(session.to_string(), at);
    }
    n
}

/// The rows of the `delegates` message: the delegates of [session], newest first. With [only] (the ids that the chat on
/// screen started, from `delegate_ids_in`) the others are left out: a new chat in the same session shows none of the old ones.
pub fn list_rows(session: &str, only: Option<&HashSet<String>>) -> Vec<Value> {
    engine::list_delegates(session, &engine::delegates_dir())
        .into_iter()
        .filter(|d| only.is_none_or(|ids| ids.contains(d.get("id").and_then(Value::as_str).unwrap_or(""))))
        .map(|d| {
            let g = |k: &str| d.get(k).cloned().unwrap_or(Value::Null);
            json!({
                "id": g("id"), "harness": g("harness"), "role": g("role"), "model": g("model"), "effort": g("effort"),
                "done": d.get("done").is_some_and(engine::is_truthy), "stopped": d.get("stopped").is_some_and(engine::is_truthy),
                "waiting": g("waiting"),
                "error": if d.get("error").is_some_and(engine::is_truthy) { g("error") } else { Value::Null },
                "startedAt": g("startedAt"), "endedAt": g("endedAt"),
            })
        })
        .collect()
}

fn api_reply(tx: &crate::Sender, mut r: Value) {
    if let Some(o) = r.as_object_mut() {
        o.insert("t".into(), json!("api-res"));
    }
    crate::send_json(tx, r);
}

/// Messages: subagent-stop, delegate-notify, and `api` with delegate cmds (the CLI and the MCP route).
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    match t {
        "subagent-stop" => {
            let target = m.get("session").and_then(Value::as_str).filter(|s| !s.is_empty()).map(String::from).or_else(|| l.session.clone());
            if let Some(target) = target {
                if let Some(id) = m.get("id").filter(|v| engine::is_truthy(v)) {
                    let id = id.as_str().map(String::from).unwrap_or_else(|| id.to_string());
                    if !engine::stop_delegate(&target, &id, &engine::delegates_dir(), 2000) {
                        // No run of ours: a subagent of the agent itself. The id is its tool call.
                        let (hub, target) = (l.hub.clone(), target.clone());
                        tokio::spawn(async move {
                            if let Err(e) = crate::chat::stop_own_subagent(&hub, &target, &id).await {
                                eprintln!("mttyd: the stop of subagent {id} failed: {e}");
                            }
                        });
                    }
                }
                // The same filter as the list of the feed: only the delegates that the chat on screen started.
                let only = crate::chat::delegate_ids(&l.hub, &target);
                l.reply(json!({ "t": "delegates", "session": target, "list": list_rows(&target, only.as_ref()) }));
            }
            Ok(true)
        }
        // The user types to a helper that works.
        "subagent-say" => {
            let target = m.get("session").and_then(Value::as_str).filter(|s| !s.is_empty()).map(String::from).or_else(|| l.session.clone()).unwrap_or_default();
            let text = |k: &str| m.get(k).and_then(Value::as_str).unwrap_or("");
            engine::say_to_delegate(&target, text("id"), text("text"), &engine::delegates_dir()).map_err(|e| anyhow::anyhow!(e))?;
            Ok(true)
        }
        "delegate-notify" => {
            let event = m.get("event").and_then(Value::as_str).unwrap_or("").to_string();
            let id = m.get("id").and_then(Value::as_str).unwrap_or("").to_string();
            let session = m.get("session").and_then(Value::as_str).filter(|s| session_name(s)).unwrap_or("").to_string();
            let waiting_arg = m.get("waiting").and_then(Value::as_str).unwrap_or("").to_string();
            let hub = l.hub.clone();
            tokio::spawn(async move {
                let root = engine::delegates_dir();
                let Some((_, meta)) = engine::find_delegate(&id, (!session.is_empty()).then_some(session.as_str()), &root) else {
                    return;
                };
                let target = if !session.is_empty() {
                    session
                } else {
                    meta.get("session").and_then(Value::as_str).filter(|s| session_name(s)).unwrap_or("").to_string()
                };
                if target.is_empty() || target == "standalone" {
                    return;
                }
                match event.as_str() {
                    // The run asks again until its meta file says `noted`: a chat that cannot take the note now gets it later.
                    "finished" => {
                        if truthy_key(&meta, "noted") {
                            return;
                        }
                        // One send at a time. A `delegate_wait` on it gives the result itself.
                        let Some(_busy) = Hold::take(&NOTING, &id) else { return };
                        if WAITED.lock().unwrap_or_else(|e| e.into_inner()).contains(&id) {
                            return;
                        }
                        let (full_text, result_file) = engine::delegate_result(&id, Some(&target), &root).unwrap_or_default();
                        let note = engine::format_bg_completion_note(&meta, &full_text, result_file.as_deref());
                        match crate::chat::send_chained_note(&hub, &target, &note).await {
                            Ok(()) => engine::mark_noted(&target, &id, &root),
                            Err(e) => eprintln!("mttyd: the finish note of {id} did not reach {target}, it comes again: {e}"),
                        }
                    }
                    "waiting" => {
                        let w = if !waiting_arg.is_empty() {
                            waiting_arg
                        } else {
                            meta.get("waiting").and_then(Value::as_str).filter(|s| !s.is_empty()).unwrap_or("permission prompt").to_string()
                        };
                        let note = engine::format_bg_waiting_note(&meta, &w);
                        let _ = crate::chat::send_chained_note(&hub, &target, &note).await;
                        let agent = meta.get("harness").and_then(Value::as_str).unwrap_or("");
                        let role = meta.get("role").and_then(Value::as_str).unwrap_or("");
                        let title = if !role.is_empty() { format!("Delegate {agent}: {role}") } else { format!("Delegate {agent}") };
                        crate::chat::alert(&hub, json!({
                            "kind": "waiting",
                            "session": target,
                            "title": title,
                            "text": w,
                            "detail": w,
                            "agent": agent,
                        })).await;
                    }
                    _ => {}
                }
            });
            Ok(true)
        }
        // Delegates run inside mttyd, not in the app: `mtty-api mcp` (stdio) takes the same route as the HTTP MCP server.
        "api" if m.get("req").is_none() && matches!(m.get("cmd").and_then(Value::as_str), Some("delegate" | "delegate_status" | "delegate_result" | "delegate_wait")) => {
            let cmd = m.get("cmd").and_then(Value::as_str).unwrap_or("").to_string();
            let sess = m.get("session").and_then(Value::as_str).filter(|s| session_name(s)).unwrap_or("").to_string();
            let text = m.get("text").and_then(Value::as_str).unwrap_or("").to_string();
            let (hub, tx) = (l.hub.clone(), l.tx.clone());
            tokio::spawn(async move {
                let r = match cmd.as_str() {
                    "delegate" => run_mcp(&hub, &text, &sess).await,
                    "delegate_status" => mcp_status(&text, &sess),
                    "delegate_result" => mcp_result(&text, &sess),
                    "delegate_wait" => mcp_wait(&text, &sess).await,
                    _ => json!({ "ok": false, "error": "Unknown delegate command" }),
                };
                api_reply(&tx, r);
            });
            Ok(true)
        }
        _ => Ok(false),
    }
}

/// MCP `delegate_status`: returns one delegate's status (if `id` given) or all delegates in [session] (or across all sessions).
pub fn mcp_status(text: &str, session: &str) -> Value {
    let Ok(req) = serde_json::from_str::<Value>(if text.is_empty() { "{}" } else { text }) else {
        return json!({ "ok": false, "error": "Bad delegate_status JSON" });
    };
    let root = engine::delegates_dir();
    let sess = (!session.is_empty()).then_some(session);
    if let Some(id) = req.get("id").and_then(Value::as_str).filter(|s| !s.is_empty()) {
        let Some((_, meta)) = engine::find_delegate(id, sess, &root) else {
            return json!({ "ok": false, "error": format!("Delegate not found: {id}") });
        };
        return json!({
            "ok": true,
            "text": engine::format_status_line(&meta),
            "data": { "id": id, "state": engine::delegate_state(&meta), "meta": meta },
        });
    }
    let list = engine::list_all_delegates(sess, &root);
    let summary = if list.is_empty() {
        "No delegates.".into()
    } else {
        list.iter().map(engine::format_status_line).collect::<Vec<_>>().join("\n")
    };
    json!({ "ok": true, "text": summary, "data": { "list": list } })
}

/// MCP `delegate_result`: returns the full saved answer (or latest streaming assistant reply) of delegate `id`.
pub fn mcp_result(text: &str, session: &str) -> Value {
    let Ok(req) = serde_json::from_str::<Value>(if text.is_empty() { "{}" } else { text }) else {
        return json!({ "ok": false, "error": "Bad delegate_result JSON" });
    };
    let Some(id) = req.get("id").and_then(Value::as_str).filter(|s| !s.is_empty()) else {
        return json!({ "ok": false, "error": "Missing delegate id" });
    };
    let root = engine::delegates_dir();
    let sess = (!session.is_empty()).then_some(session);
    let Some((body, path)) = engine::delegate_result(id, sess, &root) else {
        return json!({ "ok": false, "error": format!("Delegate not found: {id}") });
    };
    json!({
        "ok": true,
        "text": if body.is_empty() { "(no output yet)".into() } else { body },
        "data": { "id": id, "resultFile": path.map(|p| p.display().to_string()) },
    })
}

/// MCP `delegate_wait`: polls every 250 ms until delegate `id` finishes or `timeout` seconds elapse (default 600 s).
pub async fn mcp_wait(text: &str, session: &str) -> Value {
    let Ok(req) = serde_json::from_str::<Value>(if text.is_empty() { "{}" } else { text }) else {
        return json!({ "ok": false, "error": "Bad delegate_wait JSON" });
    };
    let Some(id) = req.get("id").and_then(Value::as_str).filter(|s| !s.is_empty()) else {
        return json!({ "ok": false, "error": "Missing delegate id" });
    };
    let timeout_secs = req.get("timeout").and_then(Value::as_u64).unwrap_or(600);
    let timeout = Duration::from_secs(timeout_secs);
    let start = tokio::time::Instant::now();
    let root = engine::delegates_dir();
    let sess = (!session.is_empty()).then_some(session);
    let _hold = Hold::take(&WAITED, id);
    loop {
        let Some((_, meta)) = engine::find_delegate(id, sess, &root) else {
            return json!({ "ok": false, "error": format!("Delegate not found: {id}") });
        };
        if meta.get("done").is_some_and(engine::is_truthy) {
            let (body, path) = engine::delegate_result(id, sess, &root).unwrap_or_default();
            engine::mark_noted(meta.get("session").and_then(Value::as_str).unwrap_or(session), id, &root);
            let state = engine::delegate_state(&meta);
            let rf = path.map(|p| p.display().to_string());
            return if state == "ok" {
                json!({
                    "ok": true,
                    "text": if body.is_empty() { "Done".into() } else { body },
                    "data": { "id": id, "state": state, "resultFile": rf },
                })
            } else {
                let err = meta.get("error").and_then(Value::as_str).unwrap_or(&state);
                json!({
                    "ok": false,
                    "error": err,
                    "text": body,
                    "data": { "id": id, "state": state, "resultFile": rf },
                })
            };
        }
        if start.elapsed() >= timeout {
            return json!({
                "ok": false,
                "error": format!("Timed out after {timeout_secs}s waiting for {id}"),
                "data": { "id": id, "state": engine::delegate_state(&meta) },
            });
        }
        tokio::time::sleep(Duration::from_millis(250)).await;
    }
}

/// `^[\w.-]{1,80}$`
fn session_name(s: &str) -> bool {
    (1..=80).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'-'))
}

/// The folders that the agent in window `window` of `session` may change (FR_GUARD, `agents/session.rs`). None: a chat with no guard.
pub fn guard_of(cfg: &crate::Config, session: &str, window: &str) -> Option<String> {
    std::fs::read_to_string(cfg.status.join(format!("{session}.{window}.json.guard"))).ok().filter(|g| !g.is_empty())
}

/// Runs a delegate for the MCP tool `delegate` of `session`. Answers the `api-res` fields (ok, text or error).
/// It starts `mttyd delegate <agent> --bg ...`, so the run lives on its own: a long one is not killed, and its note brings the answer.
pub async fn run_mcp(hub: &Arc<Hub>, text: &str, session: &str) -> Value {
    let Ok(req) = serde_json::from_str::<Value>(if text.is_empty() { "{}" } else { text }) else { return json!({ "ok": false, "error": "Bad delegate JSON" }) };
    let home = hub.cfg.home.display().to_string();
    let given = req.get("cwd").and_then(Value::as_str).filter(|s| !s.is_empty()).map(String::from);
    let row = if session.is_empty() { None } else { hub.sessions().await.into_iter().find(|x| x["name"] == json!(session)) };
    let row_text = |k: &str| row.as_ref().and_then(|x| x[k].as_str()).filter(|p| !p.is_empty()).map(String::from);
    let cwd = given.or_else(|| row_text("path")).unwrap_or(home);
    let field = |k: &str| req.get(k).filter(|v| engine::is_truthy(v)).map(|v| v.as_str().map(String::from).unwrap_or_else(|| v.to_string()));
    let mut args: Vec<String> = vec!["delegate".into(), field("harness").unwrap_or_default(), "--bg".into(), "--cwd".into(), cwd.clone()];
    for k in ["role", "model", "effort"] {
        if let Some(v) = field(k) {
            args.extend([format!("--{k}"), v]);
        }
    }
    args.push(field("prompt").unwrap_or_default());
    let exe = match std::env::current_exe() {
        Ok(e) => e,
        Err(e) => return json!({ "ok": false, "error": e.to_string() }),
    };
    let mut cmd = tokio::process::Command::new(exe);
    cmd.args(&args).current_dir(&cwd).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped());
    if !session.is_empty() {
        cmd.env("MTTY_SESSION", session);
        // mttyd starts it, not the agent: it gets the guard of the chat here. `mtty-delegate` in the chat has it already.
        if let Some(g) = row_text("window").and_then(|w| guard_of(&hub.cfg, session, &w)) {
            cmd.env("FR_GUARD", g);
        }
    }
    let out = match cmd.output().await {
        Ok(o) => o,
        Err(e) => return json!({ "ok": false, "error": e.to_string() }),
    };
    let (so, se) = (String::from_utf8_lossy(&out.stdout).into_owned(), String::from_utf8_lossy(&out.stderr).into_owned());
    // "[mtty-delegate:<id>:<agent>] Started in background (pid N)"
    let marker = so.lines().next().unwrap_or("").split(']').next().unwrap_or("").to_string() + "]";
    let Some(id) = marker.strip_prefix("[mtty-delegate:").and_then(|r| r.split(':').next()).map(str::to_string).filter(|_| out.status.success()) else {
        let msg = if se.trim().is_empty() { so.trim() } else { se.trim() };
        return json!({ "ok": false, "error": if msg.is_empty() { "The helper did not start" } else { msg } });
    };
    // With no chat there is nobody to send a note to: wait to the end.
    let wait = if session.is_empty() { 24 * 3600 } else { MCP_WAIT_SECS };
    let mut r = mcp_wait(&json!({ "id": id, "timeout": wait }).to_string(), if session.is_empty() { "standalone" } else { session }).await;
    if r["ok"] == json!(false) && r["error"].as_str().is_some_and(|e| e.starts_with("Timed out after")) {
        return json!({ "ok": true, "text": format!("{marker}\nIt still works. Go on with other work or end your turn: its answer comes as a message in this chat. Do not start it again.") });
    }
    if let Some(t) = r["text"].as_str().map(|t| format!("{marker}\n{t}")) {
        r["text"] = json!(t);
    }
    r
}

/// The steps of a delegate for the subagent view, if `tool` names one in `session`. [parse_lines] turns one transcript
/// line into chat items (the `chatItems` of the chat module).
pub fn steps_with(session: &str, tool: &str, parent_text: &str, parse_lines: &dyn Fn(&str) -> Vec<Value>) -> Option<Value> {
    steps_in(&engine::delegates_dir(), session, tool, parent_text, parse_lines)
}

fn steps_in(root: &Path, session: &str, tool: &str, parent_text: &str, parse_lines: &dyn Fn(&str) -> Vec<Value>) -> Option<Value> {
    let del = engine::find_delegate_for_tool(session, tool, parent_text, root)?;
    engine::delegate_steps(session, del.get("id").and_then(Value::as_str)?, parse_lines, root)
}
