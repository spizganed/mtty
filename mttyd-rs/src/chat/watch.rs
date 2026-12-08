//! The watcher of the chats: done and waiting alerts, the queue drain, the queue chips of Claude Code, the limit waits, the
//! forget of ended sessions and the sweep of attachments. Port of the chat parts of watchSessions of server.js.

use super::headless::truthy;
use super::sessionstate::{Seen, drain_due};
use super::{Inner, drain_queue, kinds, lock, send_chained, side, sweep_attachments};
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
fn each_line_back(file: &Path, visit: &mut dyn FnMut(&str) -> bool) {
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

/// Who started the last turn of a Claude Code transcript: 'task-notification' for a finished background task or
/// subagent, 'human' for a message of the user.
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
        kind = Some(e.pointer("/origin/kind").and_then(Value::as_str).map(str::to_string).unwrap_or_else(|| if c.and_then(Value::as_str).is_some_and(|s| s.starts_with("<task-notification>")) { "task-notification".into() } else { "human".into() }));
        true
    });
    kind
}

fn events_size(g: &Inner, name: &str, window: &str) -> i64 {
    std::fs::metadata(side(&g.status_file(name, window), "events")).map(|m| m.len() as i64).unwrap_or(0)
}

/// One look at all sessions. Returns true while an agent works.
async fn look(hub: &Arc<Hub>) -> bool {
    let all = hub.sessions().await;
    let clients: Vec<crate::Sender> = hub.clients.lock().await.values().cloned().collect();
    let names: HashSet<String> = all.iter().filter_map(|s| s["name"].as_str().map(str::to_string)).collect();
    let mut drains = vec![];
    // (session, alert, the reply of the stream, the transcript to read the reply from)
    let mut done: Vec<(String, Value, Option<String>, Option<std::path::PathBuf>)> = vec![];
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
        for map in ["firstMessages", "lastSent", "limitWaits"] {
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
            let was = g.seen.get(&name).cloned().unwrap_or(Seen { events: -1, prompt: String::new(), busy: false, turns: -1 });
            let events = events_size(&g, &name, &window);
            let prompt = if s["prompt"].is_object() { json!([s["prompt"]["question"], s["prompt"]["options"]]).to_string() } else { String::new() };
            let claude = kinds::is_claude(&conf, &window);
            // Chat only of an agent with no Stop hook (all but Claude Code): the stream counts the turns that ended. A new run
            // starts the count again at 0.
            let sf = g.status_file(&name, &window);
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
                let a = json!({ "session": name, "kind": "done", "title": title, "text": format!("{window} finished in {base}") });
                // The transcript of Claude Code is read after the lock goes (up to 4 MB twice).
                done.push((name.clone(), a, parsed.as_ref().map(|(_, r)| r.clone()), transcript));
            }
            if has_prompt && prompt != was.prompt {
                let base = path.rsplit('/').next().unwrap_or(&path);
                let q = s["prompt"]["question"].as_str().filter(|q| !q.is_empty()).unwrap_or("Needs your answer");
                g.alert(&clients, json!({ "session": name, "kind": "waiting", "title": q, "text": format!("{window} waits in {base}") }));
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
            g.seen.insert(name, Seen { events, prompt, busy: truthy(s.get("busy")), turns });
        }
        g.durable.flush();
    }
    if !done.is_empty() {
        // The reply goes with the alert: the shade shows it, not only "Done". A turn that a finished subagent or background
        // task started is no answer to the user: no done alert.
        let read = tokio::task::spawn_blocking(move || {
            done.into_iter()
                .map(|(name, a, text, transcript)| {
                    let text = text.or_else(|| transcript.as_ref().and_then(|t| claude_last_reply(t, 300)));
                    let reply = text.filter(|t| !t.is_empty()).map(|t| if t.chars().count() > 300 { format!("{}...", super::text::head(&t, 297)) } else { t });
                    let task = transcript.as_ref().and_then(|t| claude_turn_origin(t)).as_deref() == Some("task-notification");
                    (name, a, reply, task)
                })
                .collect::<Vec<_>>()
        })
        .await
        .unwrap_or_default();
        let mut g = lock(hub);
        for (name, mut a, reply, task) in read {
            g.last_replies.insert(name, (reply.clone().unwrap_or_default(), now_ms()));
            if !task {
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

/// The limit card: LIMIT_WAIT_SLACK after the reset, the last message goes again. A new message of the user ends the wait.
async fn limit_waits(hub: &Arc<Hub>) {
    let now = now_ms() as f64 / 1000.0;
    let due: Vec<(String, String)> = {
        let mut g = lock(hub);
        let list: Vec<(String, f64)> = g.durable.maps.get("limitWaits").map(|m| m.iter().map(|(k, v)| (k.clone(), v.as_f64().unwrap_or(0.0))).collect()).unwrap_or_default();
        let mut due = vec![];
        for (s, at) in list {
            if now < at + LIMIT_WAIT_SLACK {
                continue;
            }
            g.durable.delete("limitWaits", &s);
            // The old error goes, so a new limit of this resend starts a new wait.
            if let Some(sf) = g.limit_clear.remove(&s) {
                if let Some(r) = g.runs.get_mut(&sf) {
                    r.parser.state.error = None;
                }
            }
            let last = g.last_sent(&s);
            due.push((s, if last.trim().is_empty() { "Continue.".into() } else { last.trim().to_string() }));
        }
        due
    };
    // Through the send chain of the session; the watcher does not wait for a long send.
    for (s, text) in due {
        let hub = hub.clone();
        tokio::spawn(async move {
            if let Err(e) = send_chained(&hub, &s, &text).await {
                eprintln!("mttyd: limit wait: {e}");
            }
        });
    }
}

/// The watcher loop. It looks each 1.5 s while an agent works and each 3 s when all are idle, and at once when the events
/// file of a window grows (the Stop hook of Claude Code writes it): no done alert waits for a slow look.
pub async fn run(hub: Arc<Hub>) {
    let mut last_look = 0u64;
    let mut busy = true;
    let mut last_wait = 0u64;
    let mut last_sweep = 0u64;
    let mut sizes: HashMap<String, i64> = HashMap::new();
    loop {
        tokio::time::sleep(Duration::from_millis(250)).await;
        let now = now_ms();
        // A cheap check of the events files between looks.
        let grew = {
            let g = lock(&hub);
            let mut grew = false;
            for (name, row) in &g.rows {
                let n = events_size(&g, name, &row.window);
                if sizes.insert(name.clone(), n).is_some_and(|old| n > old) {
                    grew = true;
                }
            }
            grew
        };
        if grew || now - last_look >= if busy { 1500 } else { 3000 } {
            last_look = now;
            busy = look(&hub).await;
        }
        if now - last_wait >= 30_000 {
            last_wait = now;
            limit_waits(&hub).await;
        }
        if now - last_sweep >= 60_000 {
            last_sweep = now;
            sweep_attachments(&lock(&hub));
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
        let _ = std::fs::remove_file(f);
    }
}
