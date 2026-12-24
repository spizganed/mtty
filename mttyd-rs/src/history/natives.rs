//! The steps of a subagent from the native store of its agent: OpenCode, pi and Oh My Pi, Hermes, Codex and Antigravity. Port of
//! opencodeSubagent, piSubagent, hermesSubagent, codexSubagent and subagentsOf of server.js, and of resumeSettings.
//! A step list is `{ found, title, done, items, ... }`; `none_steps()` is the answer for a subagent that is not found.

use super::agysub::agy_subagent_steps;
use super::db::with_db;
use super::env::{Env, codex_resume_file, newest_pi_session};
use super::items::{codex_done, codex_items, codex_spawn_id, delegate_title, hermes_items, opencode_items, pi_items};
use super::stores::{agy_last, claude_last, codex_last, last_json, opencode_last, pi_last};
use crate::Hub;
use anyhow::{Result, bail};
use regex::Regex;
use rusqlite::Connection;
use serde_json::{Value, json};
use std::path::Path;
use std::sync::{Arc, OnceLock};

/// Items sent on a reset.
const MAX_HISTORY: usize = 400;

/// The answer for a subagent that is not found.
pub fn none_steps() -> Value {
    json!({ "found": false, "title": "Subagent", "done": true, "items": [] })
}

fn tool_ok(tool: &str) -> Result<()> {
    static R: OnceLock<Regex> = OnceLock::new();
    if !R.get_or_init(|| Regex::new(r"^[0-9A-Za-z_-]{1,100}$").unwrap()).is_match(tool) {
        bail!("bad tool id");
    }
    Ok(())
}

pub(super) fn last_items(mut v: Vec<Value>) -> Vec<Value> {
    let skip = v.len().saturating_sub(MAX_HISTORY);
    v.drain(..skip);
    v
}

/// The messages of an OpenCode chat from `session_message`, in the shape of `opencode session export`. A reply keeps its text in
/// `session_part`: `parts` puts it back into the content. `only_ua`: user and assistant rows only.
pub fn oc_messages(db: &Connection, session: &str, only_ua: bool, parts: bool) -> rusqlite::Result<Vec<Value>> {
    let q = if only_ua { "SELECT id, type, data FROM session_message WHERE session_id = ? AND type IN ('user', 'assistant') ORDER BY seq" } else { "SELECT id, type, data FROM session_message WHERE session_id = ? ORDER BY seq" };
    let mut st = db.prepare(q)?;
    let rows = st.query_map([session], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?, r.get::<_, String>(2)?)))?;
    let mut msgs: Vec<Value> = rows.flatten().filter_map(|(id, ty, data)| {
        let mut v: Value = serde_json::from_str(&data).ok()?;
        v["id"] = json!(id);
        v["type"] = json!(ty);
        Some(v)
    }).collect();
    if parts {
        let part_rows: Option<Vec<(String, String)>> = db.prepare("SELECT message_id, data FROM session_part WHERE session_id = ? ORDER BY message_id, ordinal").ok()
            .and_then(|mut st| st.query_map([session], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))).ok().map(|r| r.flatten().collect()));
        if let Some(rows) = part_rows {
            let mut by: std::collections::HashMap<String, Vec<Value>> = Default::default();
            for (mid, data) in rows {
                if let Ok(d) = serde_json::from_str::<Value>(&data) {
                    by.entry(mid).or_default().push(d);
                }
            }
            for m in &mut msgs {
                let empty = m["content"].as_array().is_none_or(|c| c.is_empty());
                if let (Some(p), true) = (m["id"].as_str().and_then(|i| by.get(i)), empty) {
                    m["content"] = json!(p);
                }
            }
        }
    }
    Ok(msgs)
}

/// The steps of one OpenCode subagent (its `subagent` tool, `task` before 2.x). The tool call names the child chat
/// (state.metadata.sessionID); the database holds its messages in the shape of `opencode session export`.
pub fn opencode_subagent(env: &Env, tool: &str) -> Result<Value> {
    tool_ok(tool)?;
    let r = with_db(&env.oc_db(), |db| {
        let pat = format!("%\"id\":\"{tool}\"%");
        let row: Option<String> = db.query_row("SELECT data FROM session_message WHERE type = 'assistant' AND data LIKE ? ORDER BY time_created DESC LIMIT 1", [&pat], |r| r.get(0)).ok();
        let Some(data) = row else { return Ok(none_steps()) };
        let d: Value = serde_json::from_str(&data).unwrap_or(Value::Null);
        let call = d["content"].as_array().and_then(|c| c.iter().find(|c| c["id"] == json!(tool))).cloned().unwrap_or(Value::Null);
        let m = &call["state"]["metadata"];
        let Some(child) = m["sessionID"].as_str().or_else(|| m["sessionId"].as_str()).filter(|s| !s.is_empty()) else { return Ok(none_steps()) };
        let messages = oc_messages(db, child, false, false)?;
        let done = call["state"]["status"] != "running" && m["status"] != "running";
        let title = call["state"]["input"]["description"].as_str().filter(|s| !s.is_empty()).unwrap_or("Subagent");
        Ok(json!({ "found": true, "title": title, "done": done, "items": last_items(opencode_items(&json!({ "messages": messages }), false)) }))
    });
    Ok(r.unwrap_or_else(none_steps))
}

/// The steps of the subagents of one Oh My Pi task tool call. The result of the call names its agents (details.progress[].id);
/// each one writes `<chat file without .jsonl>/<agent>.jsonl` in the format of the chat.
pub fn pi_subagent(chat_file: Option<&Path>, tool: &str) -> Result<Value> {
    tool_ok(tool)?;
    let Some(chat_file) = chat_file.filter(|f| f.extension().is_some_and(|e| e == "jsonl")) else { return Ok(none_steps()) };
    let Ok(text) = std::fs::read_to_string(chat_file) else { return Ok(none_steps()) };
    let (mut details, mut title) = (Value::Null, "Subagent".to_string());
    for l in text.split('\n') {
        let Ok(e) = serde_json::from_str::<Value>(l) else { continue };
        let m = &e["message"];
        if m["role"] == "assistant" {
            for c in m["content"].as_array().map(Vec::as_slice).unwrap_or(&[]) {
                if c["type"] == "toolCall" && c["id"] == json!(tool) {
                    if let Some(i) = c["arguments"]["i"].as_str().filter(|s| !s.is_empty()) {
                        title = i.to_string();
                    }
                }
            }
        }
        if m["role"] == "toolResult" && m["toolCallId"] == json!(tool) {
            details = m["details"].clone();
        }
    }
    static R: OnceLock<Regex> = OnceLock::new();
    let ok = R.get_or_init(|| Regex::new(r"^[0-9A-Za-z_-]{1,100}$").unwrap());
    let list = if details["progress"].as_array().is_some_and(|l| !l.is_empty()) { &details["progress"] } else { &details["results"] };
    let agents: Vec<String> = list.as_array().map(Vec::as_slice).unwrap_or(&[]).iter().filter_map(|x| x["id"].as_str()).filter(|x| ok.is_match(x)).map(str::to_string).collect();
    if agents.is_empty() {
        return Ok(none_steps());
    }
    let dir = chat_file.with_extension("");
    let items: Vec<Value> = agents.iter().flat_map(|a| std::fs::read_to_string(dir.join(format!("{a}.jsonl"))).unwrap_or_default().split('\n').filter(|l| !l.is_empty()).flat_map(pi_items).collect::<Vec<_>>()).collect();
    let done = details["progress"].as_array().map(Vec::as_slice).unwrap_or(&[]).iter().all(|x| !matches!(x["status"].as_str(), Some("pending") | Some("running"))) || dir.join(format!("{}.md", agents[0])).exists();
    Ok(json!({ "found": true, "title": title, "done": done, "items": last_items(items) }))
}

/// The steps of the subagents of one Hermes delegate_task call `tool` in the chat `session`. Hermes keeps each subagent as a
/// session in ~/.hermes/state.db (source "subagent", parent_session_id = the chat). The subagents of a call start with it: the
/// sessions that started from the call on, one for each task.
pub fn hermes_subagent(env: &Env, session: &str, tool: &str) -> Result<Value> {
    tool_ok(tool)?;
    if session.is_empty() {
        return Ok(none_steps());
    }
    let r = with_db(&env.hermes_db(), |db| {
        let row: Option<(f64, String)> = db.query_row("SELECT timestamp, tool_calls FROM messages WHERE session_id = ? AND tool_calls LIKE ? ORDER BY id DESC LIMIT 1", rusqlite::params![session, format!("%{tool}%")], |r| Ok((r.get(0)?, r.get::<_, Option<String>>(1)?.unwrap_or_default()))).ok();
        let Some((ts, calls)) = row else { return Ok(none_steps()) };
        let list: Vec<Value> = serde_json::from_str(if calls.is_empty() { "[]" } else { &calls }).unwrap_or_default();
        let Some(call) = list.iter().find(|c| c["id"] == json!(tool) || c["call_id"] == json!(tool)) else { return Ok(none_steps()) };
        let args: Value = call["function"]["arguments"].as_str().and_then(|s| serde_json::from_str(s).ok()).unwrap_or_else(|| json!({}));
        let count = args["tasks"].as_array().filter(|t| !t.is_empty()).map(|t| t.len()).unwrap_or(1);
        let mut st = db.prepare("SELECT id, ended_at FROM sessions WHERE parent_session_id = ? AND source = 'subagent' AND started_at >= ? ORDER BY started_at LIMIT ?")?;
        let kids: Vec<(String, Option<f64>)> = st.query_map(rusqlite::params![session, ts - 2.0, count as i64], |r| Ok((r.get(0)?, r.get(1)?)))?.flatten().collect();
        if kids.is_empty() {
            return Ok(none_steps());
        }
        let mut items = Vec::new();
        for (k, _) in &kids {
            items.extend(hermes_items(db, k, 0)?.0);
        }
        let title = Some(delegate_title(&args)).filter(|t| !t.is_empty()).unwrap_or_else(|| "Subagent".into());
        Ok(json!({ "found": true, "title": title, "done": kids.len() == count && kids.iter().all(|k| k.1.is_some_and(|e| e != 0.0)), "items": last_items(items) }))
    });
    Ok(r.unwrap_or_else(none_steps))
}

/// The steps of a Codex subagent: the spawn_agent output in the rollout of the window names the thread of the child, and the
/// child has its own rollout (same folder, same shape). Done: the last turn of the child has ended.
pub fn codex_subagent(env: &Env, chat: &str, tool: &str) -> Result<Value> {
    tool_ok(tool)?;
    let Some(parent) = codex_resume_file(&env.home, chat) else { return Ok(none_steps()) };
    let Ok(text) = std::fs::read_to_string(parent) else { return Ok(none_steps()) };
    let lines: Vec<String> = text.split('\n').map(str::to_string).collect();
    let spawned = codex_spawn_id(&lines, tool);
    let child = spawned.as_ref().and_then(|(id, _)| codex_resume_file(&env.home, id));
    let Some(child) = child else {
        // The child starts: its rollout comes soon.
        let mut n = none_steps();
        n["done"] = json!(false);
        return Ok(n);
    };
    let Ok(text) = std::fs::read_to_string(child) else { return Ok(none_steps()) };
    let lines: Vec<String> = text.split('\n').filter(|l| !l.is_empty()).map(str::to_string).collect();
    let nick = spawned.and_then(|s| s.1).filter(|n| !n.is_empty()).unwrap_or_else(|| "Subagent".into());
    Ok(json!({ "found": true, "title": nick, "done": codex_done(&lines), "items": last_items(lines.iter().flat_map(|l| codex_items(l)).collect()) }))
}

/// The hook for the steps of a Claude Code subagent. The chat module owns the transcript parser: it sets this at its start.
/// Arguments: the hub, the session, the transcript of the chat and the tool call id; the answer is the step list.
pub static CLAUDE_STEPS: OnceLock<fn(&Arc<Hub>, &str, &Path, &str) -> Result<Value>> = OnceLock::new();

/// The subagents of a session: checks cross-harness delegates (mtty-delegate / MCP delegate) first, then falls back to the
/// native subagent store of the harness of the session. `s` is a row of `Hub::sessions`. Always attaches harness, model and
/// effort when known.
pub async fn subagents_of(hub: &Arc<Hub>, s: &Value, tool: &str) -> Result<Value> {
    let env = Env::of(hub);
    let name = s["name"].as_str().unwrap_or("").to_string();
    let window = s["window"].as_str().unwrap_or("").to_string();
    let path = s["path"].as_str().unwrap_or("").to_string();
    let chat = s["chat"].as_str().unwrap_or("").to_string();
    let transcript = if chat.is_empty() { None } else { Some(env.bridge_transcript(&window, &path, &chat)) };
    // The whole chat is read only when a delegate can be the answer, and never on a thread that serves the links.
    let delegate = {
        let (hub, name, tool, transcript) = (hub.clone(), name.clone(), tool.to_string(), transcript.clone());
        tokio::task::spawn_blocking(move || {
            if crate::delegates::list_rows(&name, None).is_empty() {
                return None;
            }
            let text = transcript.as_ref().and_then(|t| std::fs::read_to_string(t).ok()).unwrap_or_default();
            crate::delegates::steps_with(&name, &tool, &text, &|l| crate::chat::feed_items(&hub, &name, l))
        })
        .await?
    };
    if let Some(mut res) = delegate {
        if let Some(items) = res["items"].as_array().cloned() {
            res["items"] = json!(last_items(items));
        }
        return Ok(res);
    }
    let kind = env.kind_of(&window);
    let tool = tool.to_string();
    let how = match kind {
        "claude" => "claude",
        "codex" => "codex",
        "opencode" => "opencode",
        "pi" => "pi",
        "hermes" => "hermes",
        "antigravity" => "agy",
        _ => "",
    };
    let pi_dir = env.status_file(&name, &window).display().to_string() + ".pi";
    let hub = hub.clone();
    let r: Result<Value> = tokio::task::spawn_blocking(move || match how {
        "opencode" => opencode_subagent(&env, &tool),
        "pi" => pi_subagent(newest_pi_session(Path::new(&pi_dir)).as_deref(), &tool),
        "hermes" => hermes_subagent(&env, &chat, &tool),
        "codex" => codex_subagent(&env, &chat, &tool),
        "agy" => {
            tool_ok(&tool)?;
            Ok(agy_subagent_steps(&chat, &tool, &env.agy_brain()).unwrap_or_else(none_steps))
        }
        "claude" => match (transcript.as_deref(), CLAUDE_STEPS.get()) {
            (Some(t), Some(f)) => f(&hub, &name, t, &tool),
            _ => Ok(none_steps()),
        },
        _ => Ok(none_steps()),
    }).await?;
    let mut r = r?;
    if r["found"].as_bool().unwrap_or(false) {
        if r["harness"].as_str().is_none_or(str::is_empty) {
            r["harness"] = json!(kind);
        }
        let model = r["model"].as_str().filter(|m| !m.is_empty()).or_else(|| r["stats"]["model"].as_str().filter(|m| !m.is_empty())).map(str::to_string);
        r["model"] = json!(model);
        if r["effort"].as_str().is_none_or(str::is_empty) {
            r["effort"] = Value::Null;
        }
    }
    Ok(r)
}

/// The model and the effort that the chat `id` used last, from the store of its agent. Hermes keeps its own on a resume
/// (`hermes chat -r` refuses -m); an agent with no store that mttyd reads gives none.
pub fn resume_settings(env: &Env, harness: &str, cwd: &str, id: &str) -> Value {
    static R1: OnceLock<Regex> = OnceLock::new();
    static R2: OnceLock<Regex> = OnceLock::new();
    let none = (None, None);
    let last = match env.kind_of(harness) {
        "claude" => claude_last(&env.config_dir(harness).join("projects").join(super::env::slug(cwd)).join(format!("{id}.jsonl"))),
        "codex" => codex_resume_file(&env.home, id).map(|f| codex_last(&f)).unwrap_or(none),
        "pi" if R1.get_or_init(|| Regex::new(r"^[0-9A-Za-z_.-]+\.jsonl$").unwrap()).is_match(id) => env.pi_file(harness, id).map(|f| pi_last(&f)).unwrap_or(none),
        "opencode" => with_db(&env.oc_db(), |db| Ok(opencode_last(db, id))).unwrap_or(none),
        "antigravity" if R2.get_or_init(|| Regex::new(r"^[0-9A-Za-z_-]{1,80}$").unwrap()).is_match(id) => agy_last(&env.acp_chat_dir("antigravity").unwrap().join(format!("{id}.jsonl"))),
        _ => none,
    };
    last_json(last)
}
