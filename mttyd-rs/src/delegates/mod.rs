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

/// How long a timed-out `mttyd delegate` has after SIGTERM: it stops its agent group with a 2 s grace first.
const DELEGATE_TERM_GRACE: Duration = Duration::from_secs(10);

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
                "done": d.get("done").is_some_and(engine::is_truthy), "error": if d.get("error").is_some_and(engine::is_truthy) { g("error") } else { Value::Null },
                "startedAt": g("startedAt"), "endedAt": g("endedAt"),
            })
        })
        .collect()
}

/// Messages: subagent-stop, and `api` with cmd `delegate` (the CLI and the MCP route).
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    match t {
        "subagent-stop" => {
            let target = m.get("session").and_then(Value::as_str).filter(|s| !s.is_empty()).map(String::from).or_else(|| l.session.clone());
            if let Some(target) = target {
                if let Some(id) = m.get("id").filter(|v| engine::is_truthy(v)) {
                    let id = id.as_str().map(String::from).unwrap_or_else(|| id.to_string());
                    engine::stop_delegate(&target, &id, &engine::delegates_dir(), 2000);
                }
                // The same filter as the list of the feed: only the delegates that the chat on screen started.
                let only = crate::chat::delegate_ids(&l.hub, &target);
                l.reply(json!({ "t": "delegates", "session": target, "list": list_rows(&target, only.as_ref()) }));
            }
            Ok(true)
        }
        // A delegate runs inside mttyd, not in the app: `mtty-api mcp` (stdio) takes the same route as the HTTP MCP server.
        "api" if m.get("req").is_none() && m.get("cmd").and_then(Value::as_str) == Some("delegate") => {
            let sess = m.get("session").and_then(Value::as_str).filter(|s| session_name(s)).unwrap_or("").to_string();
            let text = m.get("text").and_then(Value::as_str).unwrap_or("").to_string();
            let (hub, tx) = (l.hub.clone(), l.tx.clone());
            tokio::spawn(async move {
                let mut r = run_mcp(&hub, &text, &sess).await;
                if let Some(o) = r.as_object_mut() {
                    o.insert("t".into(), json!("api-res"));
                }
                crate::send_json(&tx, r);
            });
            Ok(true)
        }
        _ => Ok(false),
    }
}

/// `^[\w.-]{1,80}$`
fn session_name(s: &str) -> bool {
    (1..=80).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'-'))
}

/// Runs a delegate for the MCP tool `delegate` of `session`. Answers the `api-res` fields (ok, text or error).
/// It starts `mttyd delegate ...` as a child, as the Node mttyd started mtty-delegate.mjs: the child ends with the
/// daemon, and a run that takes more than 10 minutes gets SIGTERM.
pub async fn run_mcp(hub: &Arc<Hub>, text: &str, session: &str) -> Value {
    let Ok(req) = serde_json::from_str::<Value>(if text.is_empty() { "{}" } else { text }) else { return json!({ "ok": false, "error": "Bad delegate JSON" }) };
    let home = hub.cfg.home.display().to_string();
    let given = req.get("cwd").and_then(Value::as_str).filter(|s| !s.is_empty()).map(String::from);
    let cwd = match given {
        Some(c) => c,
        None if !session.is_empty() => hub.sessions().await.iter().find(|x| x["name"] == json!(session)).and_then(|x| x["path"].as_str().map(String::from)).filter(|p| !p.is_empty()).unwrap_or(home.clone()),
        None => home.clone(),
    };
    let field = |k: &str| req.get(k).filter(|v| engine::is_truthy(v)).map(|v| v.as_str().map(String::from).unwrap_or_else(|| v.to_string()));
    let mut args: Vec<String> = vec!["delegate".into(), field("harness").unwrap_or_default(), "--cwd".into(), cwd.clone()];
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
    cmd.args(&args).current_dir(&cwd).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped()).kill_on_drop(true);
    if !session.is_empty() {
        cmd.env("MTTY_SESSION", session);
    }
    let child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => return json!({ "ok": false, "error": e.to_string() }),
    };
    let pid = child.id();
    let wait = child.wait_with_output();
    tokio::pin!(wait);
    let out = tokio::select! {
        r = &mut wait => r,
        _ = tokio::time::sleep(Duration::from_secs(600)) => {
            // SIGTERM: `mttyd delegate` stops its agent group (2 s grace) and ends. A child that does not end in
            // DELEGATE_TERM_GRACE gets SIGKILL; the wait then ends with the pipes (the agent has pipes of its own).
            if let Some(p) = pid {
                unsafe { libc::kill(p as i32, libc::SIGTERM) };
            }
            match tokio::time::timeout(DELEGATE_TERM_GRACE, &mut wait).await {
                Ok(r) => r,
                Err(_) => {
                    if let Some(p) = pid {
                        unsafe { libc::kill(p as i32, libc::SIGKILL) };
                    }
                    tokio::time::timeout(Duration::from_secs(3), &mut wait).await.unwrap_or_else(|_| Err(std::io::Error::other("The delegate did not end after SIGKILL")))
                }
            }
        }
    };
    match out {
        Err(e) => json!({ "ok": false, "error": e.to_string() }),
        Ok(o) => {
            let (so, se) = (String::from_utf8_lossy(&o.stdout).into_owned(), String::from_utf8_lossy(&o.stderr).into_owned());
            if o.status.code() == Some(0) {
                let t = so.trim();
                json!({ "ok": true, "text": if t.is_empty() { "Done" } else { t } })
            } else {
                let code = o.status.code().map(|c| c.to_string()).unwrap_or_else(|| "null".into());
                let msg = [se.as_str(), so.as_str()].into_iter().find(|s| !s.is_empty()).map(String::from).unwrap_or_else(|| format!("Delegate exited with {code}"));
                let msg = msg.trim();
                let n = msg.chars().count();
                json!({ "ok": false, "error": msg.chars().skip(n.saturating_sub(2000)).collect::<String>() })
            }
        }
    }
}

/// The steps of a delegate for the subagent view, if `tool` names one in `session`. [parse_lines] turns one transcript
/// line into chat items (the `chatItems` of the chat module).
pub fn steps_with(session: &str, tool: &str, parent_text: &str, parse_lines: &dyn Fn(&str) -> Vec<Value>) -> Option<Value> {
    steps_in(&engine::delegates_dir(), session, tool, parent_text, parse_lines)
}

fn steps_in(root: &Path, session: &str, tool: &str, parent_text: &str, parse_lines: &dyn Fn(&str) -> Vec<Value>) -> Option<Value> {
    let del = engine::find_delegate(session, tool, parent_text, root)?;
    engine::delegate_steps(session, del.get("id").and_then(Value::as_str)?, parse_lines, root)
}
