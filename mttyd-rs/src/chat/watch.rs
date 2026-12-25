//! The watcher of the chats: done and waiting alerts, the queue drain, the queue chips of Claude Code, the limit waits, the
//! forget of ended sessions and the sweep of attachments. Port of the chat parts of watchSessions of server.js.

use super::headless::truthy;
use super::sessionstate::{Seen, drain_due};
use super::{Inner, current_limit_dismiss_key, drain_queue, hl_mode, kinds, limit_mode_of, lock, send_chained, side, sweep_attachments, usage};
use crate::Hub;
use crate::util::now_ms;
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

/// The last limit wait goes this long after the reset (s).
const LIMIT_WAIT_SLACK: f64 = 60.0;

/// Visits the lines of a file from its end, at most 4 MB back, until `visit` returns true.
pub(super) fn each_line_back(file: &Path, visit: &mut dyn FnMut(&str) -> bool) {
    let Ok(mut f) = std::fs::File::open(file) else { return };
    let Ok(size) = f.metadata().map(|m| m.len()) else { return };
    let len = size.min(4 * 1024 * 1024);
    if f.seek(SeekFrom::Start(size - len)).is_err() {
        return;
    }
    let mut buf = vec![];
    if f.take(len).read_to_end(&mut buf).is_err() {
        return;
    }
    let text = String::from_utf8_lossy(&buf);
    let mut lines: Vec<&str> = text.split('\n').collect();
    if len < size && !lines.is_empty() {
        lines.remove(0);
    }
    for l in lines.into_iter().rev() {
        if !l.is_empty() && visit(l) {
            return;
        }
    }
}

/// The last main reply of a Claude Code transcript, not a subagent.
fn claude_last_reply(file: &Path, max: usize) -> Option<String> {
    let mut text = None;
    each_line_back(file, &mut |line| {
        if !line.contains("\"assistant\"") {
            return false;
        }
        let Ok(e) = serde_json::from_str::<Value>(line) else { return false };
        if e["type"] != "assistant" || truthy(e.get("isSidechain")) {
            return false;
        }
        let t = match e.pointer("/message/content") {
            Some(Value::String(s)) => s.clone(),
            Some(Value::Array(a)) => a.iter().filter(|b| b["type"] == "text").filter_map(|b| b["text"].as_str()).collect::<Vec<_>>().join("\n"),
            _ => String::new(),
        };
        let t = t.trim().to_string();
        if t.is_empty() {
            return false;
        }
        text = Some(if t.chars().count() > max { format!("{}...", super::text::head(&t, max - 3)) } else { t });
        true
    });
    text
}

/// Who started the last turn of a Claude Code transcript: 'task-done' for a finished background task or subagent,
/// 'task-notification' for a monitor event, 'human' for a message of the user.
fn claude_turn_origin(file: &Path) -> Option<String> {
    let mut kind = None;
    each_line_back(file, &mut |line| {
        if !line.contains("\"user\"") && !line.contains("queued_command") {
            return false;
        }
        let Ok(e) = serde_json::from_str::<Value>(line) else { return false };
        if truthy(e.get("isSidechain")) || truthy(e.get("isMeta")) {
            return false;
        }
        if e["type"] == "attachment" && e.pointer("/attachment/type").and_then(Value::as_str) == Some("queued_command") {
            let a = &e["attachment"];
            if a["prompt"].as_str().is_some_and(|s| s.contains("<task-notification>") && s.contains("<status>")) {
                kind = Some("task-done".into());
                return true;
            }
            kind = Some(a.pointer("/origin/kind").and_then(Value::as_str).map(str::to_string).unwrap_or_else(|| if a["commandMode"] == "task-notification" { "task-notification".into() } else { "human".into() }));
            return true;
        }
        if e["type"] != "user" {
            return false;
        }
        let c = e.pointer("/message/content");
        if c.and_then(Value::as_array).is_some_and(|a| a.iter().any(|b| b["type"] == "tool_result")) {
            return false;
        }
        // A background task that ended has a status; a monitor event has none.
        if c.and_then(Value::as_str).is_some_and(|s| s.starts_with("<task-notification>") && s.contains("<status>")) {
            kind = Some("task-done".into());
            return true;
        }
        kind = Some(e.pointer("/origin/kind").and_then(Value::as_str).map(str::to_string).unwrap_or_else(|| if c.and_then(Value::as_str).is_some_and(|s| s.starts_with("<task-notification>")) { "task-notification".into() } else { "human".into() }));
        true
    });
    kind
}

fn events_size(g: &Inner, name: &str, window: &str) -> i64 {
    std::fs::metadata(side(&g.status_file(name, window), "events")).map(|m| m.len() as i64).unwrap_or(0)
}

/// Auto-denies expired background subagent permission requests when timeout > 0.
pub(super) async fn expire_subagent_permissions(hub: &Arc<Hub>, now: u64) -> Vec<(std::path::PathBuf, String)> {
    let timeout_mins = hub.subagent_perm_timeout_mins();
    if timeout_mins == 0 {
        return vec![];
    }
    let limit_ms = timeout_mins.saturating_mul(60_000);
    let expired: Vec<(std::path::PathBuf, String)> = {
        let mut g = lock(hub);
        let mut out = vec![];
        for (sf, run) in &mut g.runs {
            let ids: Vec<String> = run
                .parser
                .state
                .pending
                .values()
                .filter(|p| p.agent_id.is_some() && now.saturating_sub(p.at) >= limit_ms)
                .map(|p| p.id.clone())
                .collect();
            for id in ids {
                run.parser.state.pending.shift_remove(&id);
                out.push((sf.clone(), id));
            }
        }
        out
    };
    let deny = json!({ "behavior": "deny", "message": "the user did not answer" });
    for (sf, id) in &expired {
        if let Err(e) = super::headless_write(hub, sf, &super::headless::permission_answer(id, &deny)).await {
            eprintln!("mttyd: subagent auto-deny {id}: {e}");
        } else {
            lock(hub).remember_answer(sf, id);
        }
    }
    if !expired.is_empty() {
        hub.poke();
    }
    expired
}

/// A turn that ended: its alert, the reply of the stream or the transcript to read it from, the helpers that still work, and
/// whether a queued message comes next.
struct Ended {
    name: String,
    alert: Value,
    reply: Option<String>,
    transcript: Option<std::path::PathBuf>,
    helpers: u64,
    more: bool,
}

/// Whether the end of a turn is news for the user, by what started it ([claude_turn_origin]).
fn worth_an_alert(origin: Option<&str>, helpers: u64) -> bool {
    match origin {
        Some("task-notification") => false,
        Some("task-done") => helpers == 0,
        _ => true,
    }
}

/// One look at all sessions (`fresh`: not one that another timer just took). Returns true while an agent works.
async fn look(hub: &Arc<Hub>, fresh: bool) -> bool {
    // Its own task: a write to an agent that does not read takes up to 30 s, and the other chats must not wait.
    let h = hub.clone();
    tokio::spawn(async move { expire_subagent_permissions(&h, now_ms()).await });
    let all = if fresh { hub.sessions().await } else { hub.sessions_shared().await };
    let clients: Vec<crate::Sender> = hub.clients.lock().await.values().cloned().collect();
    let names: HashSet<String> = all.iter().filter_map(|s| s["name"].as_str().map(str::to_string)).collect();
    let mut drains = vec![];
    let mut done: Vec<Ended> = vec![];
    {
        let mut g = lock(hub);
        // A session that is not listed has no start time: its reader reads nothing until the list names it again.
        g.rows.retain(|k, _| names.contains(k));
        // A queue from the file for a chat that no longer exists has nowhere to go.
        let gone: Vec<String> = g.restored.iter().filter(|n| !names.contains(*n)).cloned().collect();
        for n in gone {
            g.restored.remove(&n);
            g.queues.shift_remove(&n);
            g.save_queues();
        }
        // A session that is gone for 3 looks in a row has ended: forget its state.
        let known: Vec<String> = g.seen.keys().cloned().collect();
        for n in known {
            if names.contains(&n) {
                g.missing.remove(&n);
                continue;
            }
            let c = g.missing.entry(n.clone()).or_default();
            *c += 1;
            if *c >= 3 {
                g.forget_session(&n);
                hub.chat.chain.forget(&n);
            }
        }
        // The durable maps of sessions that no longer run go too.
        for map in ["firstMessages", "lastSent", "lastFiles", "limitWaits", "limitWaitUnknown", "limitDeclined", "limitModes", "limitDismissed", "limitRetries", "answered", "rewound"] {
            let stale: Vec<String> = g.durable.maps.get(map).map(|m| m.keys().filter(|k| !names.contains(k.split('.').next().unwrap_or(""))).cloned().collect()).unwrap_or_default();
            for k in stale {
                g.durable.delete(map, &k);
            }
        }
        let conf = g.conf.clone();
        for s in &all {
            let name = s["name"].as_str().unwrap_or("").to_string();
            let window = s["window"].as_str().unwrap_or("shell").to_string();
            let path = s["path"].as_str().unwrap_or("").to_string();
            let was = g.seen.get(&name).cloned().unwrap_or(Seen { events: -1, prompt: String::new(), busy: false, turns: -1, paused: false });
            let events = events_size(&g, &name, &window);
            let prompt = if s["prompt"].is_object() { json!([s["prompt"]["id"], s["prompt"]["question"], s["prompt"]["options"]]).to_string() } else { String::new() };
            let claude = kinds::is_claude(&conf, &window);
            // Chat only of an agent with no Stop hook (all but Claude Code): the stream counts the turns that ended. A new run
            // starts the count again at 0.
            let sf = g.status_file(&name, &window);
            if truthy(s.get("headless")) {
                g.clear_limit_on_ok_turn(&name, &sf);
            }
            let parsed = if truthy(s.get("headless")) && !claude { g.run_for(&sf).map(|r| (r.parser.state.turns as i64, r.parser.state.reply.clone())) } else { None };
            let turns = parsed.as_ref().map(|p| p.0).unwrap_or(-1);
            let has_prompt = !prompt.is_empty();
            let stream_done = parsed.is_some() && was.turns >= 0 && turns > 0 && turns != was.turns && !has_prompt;
            if (was.events >= 0 && events > was.events && !has_prompt) || stream_done {
                let transcript = if claude {
                    crate::util::read_json(&sf).get("transcript_path").and_then(Value::as_str).map(std::path::PathBuf::from).or_else(|| s["chat"].as_str().map(|c| kinds::bridge_transcript(&g.home, &conf, &window, &path, c)))
                } else {
                    None
                };
                let title = s["title"].as_str().unwrap_or("").trim_start_matches(|c: char| !c.is_alphanumeric()).trim_start().to_string();
                let base = path.rsplit('/').next().unwrap_or(&path);
                let helpers = s["helpers"].as_u64().unwrap_or(0);
                let failed = s["failed"] == json!(true);
                let a = json!({
                    "session": name, "kind": if failed { "failed" } else { "done" }, "title": title, "helpers": helpers,
                    "text": format!("{window} {} in {base}", if failed { "failed" } else { "finished" }),
                });
                // A message in the queue starts the next turn at once: the chat is not done yet.
                let more = g.queues.get(&name).is_some_and(|q| q.iter().any(|x| !truthy(x.get("failed"))));
                // The transcript of Claude Code is read after the lock goes (up to 4 MB twice).
                done.push(Ended { name: name.clone(), alert: a, reply: parsed.as_ref().map(|(_, r)| r.clone()), transcript, helpers, more });
            }
            if has_prompt && prompt != was.prompt {
                let base = path.rsplit('/').next().unwrap_or(&path);
                let p = &s["prompt"];
                let q = p["question"].as_str().filter(|q| !q.is_empty()).unwrap_or("Needs your answer");
                let mut alert = json!({ "session": name, "kind": "waiting", "title": q, "text": format!("{window} waits in {base}") });
                for k in ["id", "agent", "tool", "reason", "detail", "options"] {
                    if let Some(v) = p.get(k).filter(|v| !v.is_null()) {
                        alert[k] = v.clone();
                    }
                }
                g.alert(&clients, alert);
            }
            // The step limit stopped the turn: the chat waits for the user, unless a queued message goes on with it.
            let paused = s["paused"].as_u64();
            if let Some(n) = paused.filter(|_| !was.paused && was.events >= 0 && !g.queues.get(&name).is_some_and(|q| q.iter().any(|x| !truthy(x.get("failed"))))) {
                let base = path.rsplit('/').next().unwrap_or(&path);
                g.alert(&clients, json!({ "session": name, "kind": "waiting", "title": format!("Paused after {n} steps"), "text": format!("{window} waits in {base}") }));
            }
            // The messages that the user sent during a turn go in when the agent is idle: at the end of the turn, and at any
            // later look if one is still there.
            if g.restored.contains(&name) && truthy(s.get("ready")) && !truthy(s.get("busy")) && !truthy(s.get("prompt")) {
                g.restored.remove(&name);
            }
            let sent_at = g.drain_sent_at.get(&name).copied().unwrap_or(0);
            if drain_due(g.queues.get(&name), s, Some(&was), now_ms(), sent_at) {
                drains.push(name.clone());
            }
            let hl = if truthy(s.get("headless")) { Some(sf.clone()) } else { None };
            super::claude_queue_check(&mut g, &name, hl.as_deref());
            g.seen.insert(name, Seen { events, prompt, busy: truthy(s.get("busy")), turns, paused: paused.is_some() });
        }
        g.durable.flush();
    }
    if !done.is_empty() {
        // The reply goes with the alert: the shade shows it, not only "Done". A turn that a monitor event started is no answer to
        // the user: no alert. A turn that a finished helper started counts once no other helper works.
        let read = tokio::task::spawn_blocking(move || {
            done.into_iter()
                .map(|Ended { name, alert, reply, transcript, helpers, more }| {
                    let text = reply.or_else(|| transcript.as_ref().and_then(|t| claude_last_reply(t, 300)));
                    let reply = text.filter(|t| !t.is_empty()).map(|t| if t.chars().count() > 300 { format!("{}...", super::text::head(&t, 297)) } else { t });
                    let origin = transcript.as_ref().and_then(|t| claude_turn_origin(t));
                    (name, alert, reply, !more && worth_an_alert(origin.as_deref(), helpers))
                })
                .collect::<Vec<_>>()
        })
        .await
        .unwrap_or_default();
        let mut g = lock(hub);
        for (name, mut a, reply, tell) in read {
            g.last_replies.insert(name, (reply.clone().unwrap_or_default(), now_ms()));
            if tell {
                if let Some(r) = &reply {
                    a["reply"] = json!(r);
                }
                g.alert(&clients, a);
            }
        }
    }
    for name in drains {
        drain_queue(hub.clone(), name);
    }
    all.iter().any(|s| s["busy"] == json!(true))
}

/// Stops each turn that reached the step limit, as the Stop button does, once for each turn. The stream says when it ended
/// (`StreamState::paused`).
async fn pause_long_turns(hub: &Arc<Hub>) {
    let (limit, busy) = {
        let g = lock(hub);
        let limit = g.step_limit();
        if limit == 0 {
            return;
        }
        let busy: Vec<_> = g.rows.iter().map(|(name, row)| (g.status_file(name, &row.window), row.window.clone())).filter(|(sf, _)| g.runs.get(sf).is_some_and(|r| r.parser.state.busy)).collect();
        (limit, busy)
    };
    for (sf, window) in busy {
        let (h, f) = (hub.clone(), sf.clone());
        let _ = tokio::task::spawn_blocking(move || super::sync_run(&h, &f)).await;
        if !lock(hub).runs.get_mut(&sf).is_some_and(|r| pause_due(r, limit)) {
            continue;
        }
        // Its own task: a write to an agent that does not read takes up to 30 s.
        let hub = hub.clone();
        tokio::spawn(async move {
            if let Err(e) = super::handle::stop_turn(&hub, &sf, &window, &format!("{}{limit}-", super::headless::STOP_STEPS)).await {
                crate::util::log_error(&hub.cfg.conf, "step limit: the stop did not go in", &e.to_string());
                if let Some(r) = lock(&hub).runs.get_mut(&sf) {
                    r.pause_asked = None;
                }
            }
            hub.poke();
        });
    }
}

/// Whether the turn of `r` must stop now. True once for each turn.
fn pause_due(r: &mut super::Run, limit: u64) -> bool {
    let turn = super::handle::busy_turn(r);
    if turn.is_none() || (r.parser.state.steps.len() as u64) < limit || r.pause_asked == turn {
        return false;
    }
    r.pause_asked = turn;
    true
}

/// Extracts the last `max_turns` (role, text) entries from a JSONL transcript or stream file.
fn recent_turns(file: &Path, max_turns: usize, max_chars_each: usize) -> Vec<(String, String)> {
    let mut out = vec![];
    each_line_back(file, &mut |line| {
        if !line.contains("\"user\"") && !line.contains("\"assistant\"") {
            return false;
        }
        let Ok(e) = serde_json::from_str::<Value>(line) else { return false };
        let t = e.get("type").and_then(Value::as_str).unwrap_or("");
        if (t != "user" && t != "assistant") || truthy(e.get("isSidechain")) || truthy(e.get("isMeta")) || truthy(e.get("parent_tool_use_id")) {
            return false;
        }
        let c = e.pointer("/message/content");
        if t == "user" && c.and_then(Value::as_array).is_some_and(|a| a.iter().any(|b| b["type"] == "tool_result")) {
            return false;
        }
        let text = match c {
            Some(Value::String(s)) => s.clone(),
            Some(Value::Array(a)) => a.iter().filter(|b| b["type"] == "text").filter_map(|b| b["text"].as_str()).collect::<Vec<_>>().join("\n"),
            _ => String::new(),
        };
        let text = text.trim();
        if text.is_empty() || text.starts_with("<task-notification>") {
            return false;
        }
        let role = if t == "user" { "User" } else { "Reply" };
        let clipped = if text.chars().count() > max_chars_each {
            format!("{}...", super::text::head(text, max_chars_each - 3))
        } else {
            text.to_string()
        };
        out.push((role.to_string(), clipped));
        out.len() >= max_turns
    });
    out.reverse();
    out
}

/// Builds a concise handoff prompt for a fresh session spawned to avoid cold-cache cost.
pub(super) fn build_handoff_prompt(recent: &[(String, String)], last_sent: &str) -> String {
    let mut parts = vec!["Continuing from a previous chat that hit a usage limit (fresh session to avoid cold-cache cost).".to_string()];
    if !recent.is_empty() {
        parts.push("Recent context:".into());
        for (role, text) in recent {
            parts.push(format!("{role}: {text}"));
        }
    }
    let next = if last_sent.trim().is_empty() { "Continue." } else { last_sent.trim() };
    parts.push(format!("Please continue with this request:\n{next}"));
    parts.join("\n\n")
}

/// The text that goes again after a limit. A message with files only stays without words.
pub(super) fn resend_text(last: &str, files: &[String]) -> String {
    if last.trim().is_empty() && files.is_empty() { "Continue.".into() } else { last.trim().to_string() }
}

/// A resend after a limit that did not go in stays in the queue as `failed`: the wait is gone, the message is not.
fn keep_unsent(hub: &Arc<Hub>, session: &str, text: &str, files: &[String], error: &str) {
    crate::util::log_error(&hub.cfg.conf, "limit wait: the message did not go in", error);
    let mut g = lock(hub);
    g.queue_seq += 1;
    let item = json!({ "id": format!("q{}", g.queue_seq), "text": text, "files": files });
    g.queues.entry(session.to_string()).or_default().push(item.clone());
    g.queue_failed(session, &item, error);
}

/// Resumes after a usage limit: continues in the same session when cache is warm (or mode == "same"), or spawns a fresh
/// session in the same cwd/harness with a concise handoff prompt when `will_hand_off` is true.
pub(super) async fn resume_after_limit(hub: Arc<Hub>, session: String, will_hand_off: bool, text: String, files: Vec<String>) {
    if !will_hand_off {
        if let Err(e) = send_chained(&hub, &session, &text, &files).await {
            keep_unsent(&hub, &session, &text, &files, &e.to_string());
        }
        return;
    }
    let info = {
        let mut g = lock(&hub);
        // Never re-arm limitWaits on the old session (or after a restart) once we hand off to a fresh session.
        g.durable.set("limitDeclined", &session, json!(true));
        if !g.durable.has("limitDismissed", &session) {
            let key = current_limit_dismiss_key(&hub, &mut g, &session);
            g.durable.set("limitDismissed", &session, json!(key));
        }
        g.durable.flush();
        let row = g.rows.get(&session).cloned();
        row.map(|row| {
            let sf = g.status_file(&session, &row.window);
            let headless = g.runs.contains_key(&sf) || side(&sf, "headless").exists();
            let claude = kinds::is_claude(&g.conf, &row.window);
            let st = g.run_for(&sf).map(|r| r.parser.state.clone());
            let transcript = if claude {
                crate::util::read_json(&sf)
                    .get("transcript_path")
                    .and_then(Value::as_str)
                    .map(std::path::PathBuf::from)
                    .or_else(|| {
                        st.as_ref()
                            .and_then(|s| s.session_id.as_deref())
                            .map(|c| kinds::bridge_transcript(&g.home, &g.conf, &row.window, &row.cwd, c))
                    })
            } else {
                Some(side(&sf, "stream"))
            };
            (row.window, row.cwd, headless, st, transcript)
        })
    };
    let Some((window, cwd, headless, st, transcript)) = info else {
        if let Err(e) = send_chained(&hub, &session, &text, &files).await {
            keep_unsent(&hub, &session, &text, &files, &e.to_string());
        }
        return;
    };
    let fallback_reply = st.as_ref().map(|s| s.reply.clone()).unwrap_or_default();
    let recent = tokio::task::spawn_blocking(move || {
        let mut turns = transcript.as_deref().map(|p| recent_turns(p, 6, 800)).unwrap_or_default();
        if turns.is_empty() && !fallback_reply.trim().is_empty() {
            let r = fallback_reply.trim();
            let clipped = if r.chars().count() > 800 { format!("{}...", super::text::head(r, 797)) } else { r.to_string() };
            turns.push(("Reply".into(), clipped));
        }
        turns
    })
    .await
    .unwrap_or_default();
    let prompt = build_handoff_prompt(&recent, &text);
    let mode = st.as_ref().and_then(|s| s.permission_mode.as_deref()).and_then(hl_mode);
    let mut m = json!({
        "harness": window,
        "cwd": cwd,
        "headless": headless,
        "bypass": mode == Some("bypassPermissions"),
    });
    if let Some(md) = mode {
        m["mode"] = json!(md);
    }
    if let Some(model) = st.as_ref().and_then(|s| s.model.as_deref()).filter(|s| !s.is_empty()) {
        m["model"] = json!(model);
    }
    if let Some(effort) = st.as_ref().and_then(|s| s.effort.as_deref()).filter(|s| !s.is_empty()) {
        m["effort"] = json!(effort);
    }
    let created = now_ms();
    match crate::agents::new_session(&hub, &m).await {
        Ok(new_sess) => {
            crate::chat::on_new(&hub, &new_sess, &m);
            hub.poke();
            if crate::chat::ready_soon(&hub, &new_sess, 90_000, created).await {
                if let Err(e) = send_chained(&hub, &new_sess, &prompt, &files).await {
                    keep_unsent(&hub, &new_sess, &prompt, &files, &e.to_string());
                }
            } else {
                keep_unsent(&hub, &session, &text, &files, &format!("new session {new_sess} did not become ready"));
            }
        }
        Err(e) => keep_unsent(&hub, &session, &text, &files, &e.to_string()),
    }
}

/// The limit card: LIMIT_WAIT_SLACK after the reset, the last message goes again. A new message of the user ends the wait.
async fn limit_waits(hub: &Arc<Hub>) {
    let now = now_ms() as f64 / 1000.0;
    let due: Vec<(String, bool, String, Vec<String>)> = {
        let mut g = lock(hub);
        let list: Vec<(String, f64)> = g.durable.maps.get("limitWaits").map(|m| m.iter().map(|(k, v)| (k.clone(), v.as_f64().unwrap_or(0.0))).collect()).unwrap_or_default();
        let mut due = vec![];
        for (s, at) in list {
            if now < at + LIMIT_WAIT_SLACK {
                continue;
            }
            g.durable.delete("limitWaits", &s);
            if g.durable.delete("limitWaitUnknown", &s) {
                let prev = g.durable.get("limitRetries", &s).and_then(Value::as_u64).unwrap_or(0);
                g.durable.set("limitRetries", &s, json!(prev + 1));
            }
            let mode = limit_mode_of(&g.durable, &s);
            // The old error goes, so a new limit of this resend starts a new wait (works after restarts without limit_clear).
            let sf = g.limit_clear.remove(&s).or_else(|| g.rows.get(&s).map(|row| g.status_file(&s, &row.window)));
            let will_hand_off = if let Some(r) = sf.as_deref().and_then(|sf| g.run_for(sf)) {
                let (ho, _) = usage::limit_handoff(&r.parser.state, now, &mode);
                ho
            } else {
                mode == "new"
            };
            if will_hand_off {
                let key = current_limit_dismiss_key(hub, &mut g, &s);
                g.durable.set("limitDeclined", &s, json!(true));
                g.durable.set("limitDismissed", &s, json!(key));
            }
            if let Some(r) = sf.as_deref().and_then(|sf| g.run_for(sf)) {
                r.parser.state.error = None;
                r.parser.state.frozen_limit = None;
            }
            let last = g.last_sent(&s);
            let files = g.last_files(&s);
            due.push((s, will_hand_off, resend_text(&last, &files), files));
        }
        if !due.is_empty() {
            g.durable.flush();
        }
        due
    };
    // Through the send chain of the session (or fresh handoff session); the watcher does not wait for a long send.
    for (s, will_hand_off, text, files) in due {
        let hub = hub.clone();
        tokio::spawn(async move {
            resume_after_limit(hub, s, will_hand_off, text, files).await;
        });
    }
}

/// The watcher loop. Wakes immediately via `inotify` on the status directory when any events/stream file changes,
/// with a fallback heartbeat of 1.5 s while an agent works and 3 s when all are idle.
pub async fn run(hub: Arc<Hub>) {
    let mut last_look = 0u64;
    let mut busy = true;
    let mut last_wait = 0u64;
    let mut last_sweep = 0u64;
    let mut sizes: HashMap<String, i64> = HashMap::new();
    let mut watcher = super::fsnotify::Watcher::new();
    watcher.watch(&hub.cfg.status);
    loop {
        watcher.watch(&hub.cfg.status);
        let timeout = Duration::from_millis(if busy { 1500 } else { 3000 });
        let woken = watcher.wait(timeout).await;
        if woken {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        let now = now_ms();
        // Check events file sizes off the tokio worker thread and without holding the chat lock.
        let targets: Vec<(String, std::path::PathBuf)> = {
            let g = lock(&hub);
            g.rows.iter().map(|(name, row)| (name.clone(), side(&g.status_file(name, &row.window), "events"))).collect()
        };
        let checked = tokio::task::spawn_blocking(move || {
            targets
                .into_iter()
                .map(|(name, p)| (name, std::fs::metadata(&p).map(|m| m.len() as i64).unwrap_or(0)))
                .collect::<Vec<_>>()
        })
        .await
        .unwrap_or_default();
        let mut grew = false;
        for (name, n) in checked {
            if sizes.insert(name, n).is_some_and(|old| n > old) {
                grew = true;
            }
        }
        if grew || now - last_look >= if busy { 1500 } else { 3000 } {
            last_look = now;
            busy = look(&hub, grew).await;
        }
        pause_long_turns(&hub).await;
        if now - last_wait >= 30_000 {
            last_wait = now;
            limit_waits(&hub).await;
        }
        if now - last_sweep >= 60_000 {
            last_sweep = now;
            let h = hub.clone();
            let _ = tokio::task::spawn_blocking(move || sweep_attachments(&lock(&h))).await;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_last_reply_and_the_origin_of_the_last_turn() {
        let f = std::env::temp_dir().join(format!("lr-{}-{}.jsonl", std::process::id(), rand::random::<u32>()));
        let lines = [
            json!({ "type": "user", "message": { "content": "go" } }),
            json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "MAIN" }] } }),
            json!({ "type": "assistant", "isSidechain": true, "message": { "content": [{ "type": "text", "text": "SUB" }] } }),
        ];
        std::fs::write(&f, lines.iter().map(Value::to_string).collect::<Vec<_>>().join("\n")).unwrap();
        assert_eq!(claude_last_reply(&f, 300).as_deref(), Some("MAIN"));
        assert_eq!(claude_turn_origin(&f).as_deref(), Some("human"));
        let tn = json!({ "type": "user", "message": { "content": "<task-notification><summary>x</summary></task-notification>" } });
        std::fs::write(&f, [lines[1].to_string(), tn.to_string()].join("\n")).unwrap();
        assert_eq!(claude_turn_origin(&f).as_deref(), Some("task-notification"));
        let ended = json!({ "type": "user", "message": { "content": "<task-notification><status>completed</status><summary>x</summary></task-notification>" } });
        std::fs::write(&f, [lines[1].to_string(), ended.to_string()].join("\n")).unwrap();
        assert_eq!(claude_turn_origin(&f).as_deref(), Some("task-done"));
        let _ = std::fs::remove_file(f);
    }

    #[test]
    fn a_turn_at_the_step_limit_stops_once() {
        let d = crate::settings::common::temp_dir("step-limit");
        let sf = d.join("s.codex.json");
        std::fs::write(super::side(&sf, "headless"), "{}").unwrap();
        let hub = Hub::for_test(&d);
        let mut g = lock(&hub);
        assert_eq!(g.step_limit(), 0, "off by default");
        let r = g.run_for(&sf).unwrap();
        r.mark_sent();
        let call = |r: &mut super::super::Run, id: &str| drop(r.parser.feed(&json!({ "type": "system", "subtype": "tool_started", "tool_use_id": id }).to_string(), &mut |_| vec![]));
        call(r, "a");
        assert!(!pause_due(r, 2));
        call(r, "b");
        assert!(pause_due(r, 2) && !pause_due(r, 2));
        r.parser.feed(&json!({ "type": "result" }).to_string(), &mut |_| vec![]);
        assert!(!pause_due(r, 2));
        r.mark_sent();
        call(r, "c");
        assert!(!pause_due(r, 2), "a new turn counts from 0");
        drop(g);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn the_last_helper_that_ends_is_news_and_a_monitor_event_is_not() {
        assert!(worth_an_alert(Some("human"), 2) && worth_an_alert(None, 0));
        assert!(!worth_an_alert(Some("task-done"), 1) && worth_an_alert(Some("task-done"), 0));
        assert!(!worth_an_alert(Some("task-notification"), 0));
    }
}
