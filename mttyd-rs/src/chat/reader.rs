//! Follows the chat of one chat-only window: the transcript of its agent (new lines only) and the stream of its process.
//! It makes the app messages (chat, usage, working) of the feed. A terminal window is a plain terminal: it has no chat.
//! Port of `reader`, limitOf, rememberLimits, accountLimits, liveTitle of server.js.

use super::attachments::{SentState, with_sent_images};
use super::headless::{StreamState, plain_error};
use super::items::{Images, chat_items};
use super::transcript::{Followed, Tail, merge_by_time};
use super::{Inner, kinds, lock, side, titles, tools, usage};
use crate::Hub;
use crate::util::{now_ms, read_json, write_atomic};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, LazyLock};
use std::time::Duration;

/// Items sent on a reset.
const MAX_HISTORY: usize = 400;

#[derive(Default)]
pub struct Reader {
    key: String,
    session: Option<String>,
    tail: Tail,
    notes_tail: Tail,
    notes: Vec<Value>,
    /// The text that the agent got for a skill -> the "/name args" that the user typed.
    aliases: HashMap<String, String>,
    sent_st: SentState,
    shown_cwd: String,
    harness: String,
    usage_out: Option<String>,
    sent_usage: Option<String>,
    usage_src_at: u64,
    hl_working: Option<String>,
    hl_live: Option<String>,
    hl_start_error: Option<String>,
    turn_error: Option<Value>,
}

impl Reader {
    /// After a new attach: the app dropped its chat, so the next read sends everything again.
    pub fn forget(&mut self) {
        self.key.clear();
    }

    /// The chat, usage and working messages name the session that they belong to. The app drops a message of a session
    /// that it no longer shows (ghost bubbles after a tab switch).
    fn emit(&self, mut m: Value, out: &mut Vec<Value>) {
        if matches!(m.get("t").and_then(Value::as_str), Some("chat" | "usage" | "working" | "delegates")) {
            m["session"] = json!(self.session);
        }
        out.push(m);
    }

    /// Every chat message passes the layer of the sent images, the cids and the subagent marks.
    fn send(&mut self, g: &mut Inner, mut m: Value, out: &mut Vec<Value>) {
        if m["t"] == "usage" {
            // The newest plan limits come with the numbers of the agent (the plan poll is in the history module).
            let sig = m["usage"].to_string();
            if self.usage_out.as_ref() != Some(&sig) {
                self.usage_out = Some(sig);
                self.emit(m, out);
            }
            return;
        }
        if m["t"] != "chat" || m.get("items").is_none() {
            return self.emit(m, out);
        }
        let reset = m.get("reset") == Some(&json!(true));
        if reset {
            self.sent_st = SentState::default();
        }
        let items: Vec<Value> = m["items"].as_array().cloned().unwrap_or_default();
        let items = if reset {
            let mut notes = self.notes.clone();
            if let Some(e) = &self.turn_error {
                notes.push(e.clone());
            }
            merge_by_time(items, &notes)
        } else {
            items
        };
        let session = self.session.clone().unwrap_or_default();
        let items: Vec<Value> = items
            .into_iter()
            .map(|mut i| {
                if i["kind"] == "user" {
                    if let Some(a) = i["text"].as_str().and_then(|t| self.aliases.get(t.trim())) {
                        i["text"] = json!(a);
                    }
                    if i.get("cid").is_none() {
                        let id = i.get("id").map(|v| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string())).unwrap_or_default();
                        if let Some(c) = g.cids.cid_of(&session, &id, i["text"].as_str().unwrap_or("")) {
                            i["cid"] = json!(c);
                        }
                    }
                }
                i
            })
            .collect();
        let records = g.sent.records();
        let items = with_sent_images(items, &records, &self.shown_cwd, &mut self.sent_st);
        let kind = if self.harness.is_empty() { None } else { Some(kinds::kind_of(&g.conf, &self.harness)) };
        m["items"] = Value::Array(tools::with_subagent_marks(items, kind.as_deref()));
        self.emit(m, out);
    }

    fn send_usage(&mut self, g: &mut Inner, usage: Value, out: &mut Vec<Value>) {
        let sig = usage.to_string();
        if !usage.is_null() && self.sent_usage.as_ref() != Some(&sig) {
            self.sent_usage = Some(sig);
            self.send(g, json!({ "t": "usage", "usage": usage }), out);
        }
    }

    /// For the windows that have no chat to show: a terminal window, the shell, or no session.
    fn clear_chat(&mut self, g: &mut Inner, out: &mut Vec<Value>) {
        if self.key != "-" {
            self.key = "-".into();
            self.tail.file = Followed::None;
            self.send(g, json!({ "t": "chat", "reset": true, "items": [], "available": false }), out);
            self.send(g, json!({ "t": "usage", "usage": null }), out);
        }
    }

    /// Chat only: the state comes from the stream of the process, with no screen and no status line: the usage, the
    /// working line, the turn error and the live text. `has_chat`: the chat has begun in its store.
    fn headless_state(&mut self, g: &mut Inner, harness: &str, st: &StreamState, has_chat: bool, store_errors: bool, out: &mut Vec<Value>) {
        let mut stw = st.clone();
        stw.model_usage = Some(model_windows(g, st.model_usage.as_ref()));
        let hu = usage::headless_usage(&stw);
        self.usage_src_at = st.limits_at;
        let claude = kinds::is_claude(&g.conf, harness);
        if claude && !hu.is_null() {
            remember_limits(g, harness, &hu["fiveHour"], &hu["sevenDay"], self.usage_src_at);
        }
        // Claude Code names its model only at the first message, and the plan limits after the first request: the default
        // model and the limits of an earlier chat show until then.
        let now = now_ms() as f64 / 1000.0;
        let u = if !claude || (!hu["fiveHour"].is_null() && !hu["sevenDay"].is_null()) {
            hu
        } else if !hu.is_null() {
            usage::seed_limits(hu, &account_limits(g, harness), now)
        } else {
            let dir = kinds::config_dir(&g.home, &g.conf, harness);
            let model = read_json(&dir.join("settings.json")).get("model").and_then(Value::as_str).map(str::to_string);
            usage::claude_seed_usage(model.as_deref(), &account_limits(g, harness), now)
        };
        self.send_usage(g, u, out);
        let kind = kinds::kind_of(&g.conf, harness);
        let (w, wsig) = usage::headless_working(st, now_ms(), kind == "claude" || kind == "pi");
        if self.hl_working.as_ref() != Some(&wsig) {
            self.hl_working = Some(wsig);
            self.send(g, json!({ "t": "working", "working": w }), out);
        }
        // A failed turn. Claude Code and Codex write their errors into their store, so the chat has them once it has begun.
        // The other agents keep no record of a failed turn: the error of the stream is the only answer the user gets.
        if let Some(err) = &st.error {
            let sig = format!("{}|{err}", st.errors);
            if self.hl_start_error.as_ref() != Some(&sig) && (!has_chat || !store_errors) {
                self.hl_start_error = Some(sig);
                let e = json!({ "id": format!("turn-error-{}", st.errors), "kind": "error", "text": plain_error(err), "ts": st.error_at });
                self.turn_error = Some(e.clone());
                self.send(g, json!({ "t": "chat", "items": [e] }), out);
            }
        }
        let live_sig = format!("{}|{}|{:?}|{:?}", st.live.len(), st.think.len(), st.tool_live.as_ref().map(|t| &t.id), st.tool_live.as_ref().map(|t| t.text.len()));
        if self.hl_live.as_ref() != Some(&live_sig) {
            self.hl_live = Some(live_sig);
            if !st.think.is_empty() {
                self.send(g, json!({ "t": "chat", "items": [{ "id": "live-think", "kind": "thinking", "text": st.think }] }), out);
            }
            if !st.live.is_empty() {
                self.send(g, json!({ "t": "chat", "items": [{ "id": "live", "kind": "text", "text": st.live }] }), out);
            }
            // The output of a command that runs now: the result of its tool card, marked running, until the real result.
            if let Some(t) = &st.tool_live {
                self.send(g, json!({ "t": "chat", "items": [{ "id": format!("{}.live", t.id), "kind": "result", "tool": t.id, "text": t.text, "running": true, "images": [] }] }), out);
            }
        }
    }

    /// The replies of a bridge to its own slash commands: the bridge writes them, and only them, to its transcript when
    /// the agent has its own store. They go into the chat by their time. An alias line names the text that the agent got
    /// for a skill and the "/name args" that the chat shows.
    fn read_notes(&mut self, path: Option<PathBuf>, images: &mut Images, out: &mut Vec<Value>) {
        let want = path.clone().map(Followed::File).unwrap_or(Followed::None);
        let switching = want != self.notes_tail.file;
        if switching {
            self.aliases.clear();
        }
        let aliases = &mut self.aliases;
        let mut parse = |line: &str| -> Vec<Value> {
            if line.contains("\"mtty-alias\"") {
                if let Ok(e) = serde_json::from_str::<Value>(line) {
                    if e["type"] == "mtty-alias" {
                        let text = e["text"].as_str().map(str::to_string).unwrap_or_else(|| e["text"].to_string());
                        aliases.insert(text.trim().to_string(), e["shown"].as_str().map(str::to_string).unwrap_or_else(|| e["shown"].to_string()));
                        return vec![];
                    }
                }
            }
            chat_items(line, images, false)
        };
        if switching {
            self.notes_tail.switch_to(want);
            self.notes = if path.is_some() { self.notes_tail.read(&mut parse, false, 0) } else { vec![] };
            if !self.notes.is_empty() {
                let mut m = json!({ "t": "chat", "items": self.notes });
                m["session"] = json!(self.session);
                out.push(m);
            }
            return;
        }
        if path.is_none() {
            return;
        }
        let more = self.notes_tail.read(&mut parse, false, 0);
        if !more.is_empty() {
            self.notes.extend(more.iter().cloned());
            let mut m = json!({ "t": "chat", "items": more });
            m["session"] = json!(self.session);
            out.push(m);
        }
    }

    /// Sends the new items of `want`, or all of them after a change of file.
    fn follow(&mut self, g: &mut Inner, want: Option<PathBuf>, images: &mut Images, from_end: bool, out: &mut Vec<Value>) {
        // The transcript of the window is gone for a moment: keep the chat.
        if want.is_none() && matches!(self.tail.file, Followed::File(_)) {
            return;
        }
        let want = want.map(Followed::File).unwrap_or(Followed::None);
        if want != self.tail.file {
            self.tail.switch_to(want);
            let items = self.tail.read(&mut |l| chat_items(l, images, false), from_end, MAX_HISTORY);
            let from = items.len().saturating_sub(MAX_HISTORY);
            self.send(g, json!({ "t": "chat", "reset": true, "items": items[from..], "available": true }), out);
            return;
        }
        let items = self.tail.read(&mut |l| chat_items(l, images, false), false, 0);
        if !items.is_empty() {
            self.send(g, json!({ "t": "chat", "items": items }), out);
        }
    }

    /// One read of the chat of `session` (window `harness`, folder `cwd`). Returns the messages for the links.
    pub fn check(&mut self, g: &mut Inner, images: &mut Images, session: &str, harness: &str, cwd: &str) -> Vec<Value> {
        let mut out = vec![];
        self.session = Some(session.to_string());
        self.shown_cwd = cwd.to_string();
        self.harness = harness.to_string();
        // A session that the list does not hold (killed, or new and not listed yet) has no start time: read nothing until
        // the list names it.
        let Some(row) = g.rows.get(session).cloned() else { return out };
        let conf = g.conf.clone();
        let home = g.home.clone();
        let sf = g.status_file(session, harness);
        // A new window with the name and harness of a killed one is a new chat: its start time is part of the key.
        let window_key = format!("{session}.{harness}.{}.{}", row.created, g.spawns.get(session).copied().unwrap_or(0));
        let hl = g.run_for(&sf).map(|r| r.parser.state.clone());
        // A window that follows a chat of a process outside mtty shows the store of that chat, read only.
        if hl.is_none() {
            let ext = read_json(&side(&sf, "external"));
            if let Some(id) = ext.get("id").and_then(Value::as_str) {
                let k = format!("{window_key}.external");
                if k != self.key {
                    self.key = k;
                    self.tail.file = Followed::Unset;
                    self.sent_usage = None;
                    self.send(g, json!({ "t": "usage", "usage": null }), &mut out);
                    self.send(g, json!({ "t": "working", "working": null }), &mut out);
                }
                if kinds::is_claude(&conf, harness) {
                    let p = kinds::bridge_transcript(&home, &conf, harness, ext.get("cwd").and_then(Value::as_str).unwrap_or(""), id);
                    self.follow(g, Some(p), images, true, &mut out);
                    return out;
                }
                self.clear_chat(g, &mut out);
                return out;
            }
            // A terminal window has no chat: the app shows its terminal.
            self.clear_chat(g, &mut out);
            return out;
        }
        let st = hl.unwrap();
        let kind = kinds::kind_of(&conf, harness);
        // The conversation part of the agent names the store of the chat. An agent with none has no chat to show.
        let Some(src) = kinds::conversation(&kind) else {
            self.clear_chat(g, &mut out);
            return out;
        };
        // The key is the window: a new window starts a new chat.
        if window_key != self.key {
            self.key = window_key;
            self.tail.file = Followed::Unset;
            self.sent_usage = None;
            self.usage_src_at = 0;
            self.hl_start_error = None;
            self.turn_error = None;
            self.send(g, json!({ "t": "usage", "usage": null }), &mut out);
            self.send(g, json!({ "t": "working", "working": null }), &mut out);
        }
        // The conversation id that the process names (its init), else the one that the window started with.
        let id = st.session_id.clone().or_else(|| read_json(&side(&sf, "headless")).get("sessionId").and_then(Value::as_str).map(str::to_string));
        let transcript = id.as_deref().map(|id| kinds::bridge_transcript(&home, &conf, harness, cwd, id));
        // native: the store of the agent (the bridge writes only its notes); else the transcript of the bridge or of Claude Code.
        let native = matches!(src, "codex" | "opencode" | "hermes" | "pi");
        let has_chat = if native { st.session_id.is_some() } else { transcript.as_ref().is_some_and(|p| p.exists()) };
        self.headless_state(g, harness, &st, has_chat, matches!(src, "claude" | "codex" | "pi"), &mut out);
        let notes_path = if native { transcript.clone() } else { None };
        self.read_notes(notes_path, images, &mut out);
        if native {
            // The stores of Codex, OpenCode, Hermes and pi are read by the history module (codex-store, opencode-store):
            // the chat shows the notes, the live text and the errors of the stream.
            self.follow(g, None, images, false, &mut out);
            return out;
        }
        // 'bridge': the transcript that the bridge writes. 'claude': the transcript of `claude -p`.
        let want = transcript.filter(|p| p.exists());
        self.follow(g, want, images, true, &mut out);
        out
    }
}

/// One read of the feed of `session`: its messages go to its links and into its replay log.
pub fn tick(hub: &Arc<Hub>, session: &str) {
    let mut g = lock(hub);
    let Some(mut f) = g.feeds.remove(session) else { return };
    if let Some(row) = g.rows.get(session).cloned() {
        // A throw here would end the feed: a file that a restart removes must not.
        let msgs = f.reader.check(&mut g, &mut f.images, session, &row.window, &row.cwd);
        for m in msgs {
            f.links.send(&m);
            f.log.record(&m);
        }
    }
    g.feeds.insert(session.to_string(), f);
}

/// The timer of a feed: a feed that a screen shows reads each 200 ms, else each 2 s. It ends when the feed goes.
pub fn spawn_ticker(hub: Arc<Hub>, session: String) {
    tokio::spawn(async move {
        let mut n: u64 = 0;
        loop {
            tokio::time::sleep(Duration::from_millis(200)).await;
            n += 1;
            let visible = {
                let g = lock(&hub);
                match g.feeds.get(&session) {
                    Some(f) => f.links.visible(),
                    None => break,
                }
            };
            if visible || n % 10 == 0 {
                tick(&hub, &session);
            }
        }
    });
}

/// The limit line of Claude Code ("⎿ 5-hour limit reached ∙ resets 3pm", "You've hit your limit · resets 6pm"). Anchored to
/// the line start: a chat about limits must not count.
static LIMIT_TEXT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?im)^[\s⎿]*(?:You['’]ve hit your (?:usage )?limit|(?:5-hour|weekly|Opus weekly|session) limit reached|Claude AI usage limit reached)").unwrap());

fn full(w: &Value) -> bool {
    let used = w.get("used_percentage").and_then(Value::as_f64).unwrap_or(0.0);
    let reset = w.get("resets_at").and_then(Value::as_f64).unwrap_or(0.0);
    used >= 100.0 && (reset == 0.0 || reset * 1000.0 > now_ms() as f64)
}

fn reset_of(l: &Value) -> Value {
    let m = ["fiveHour", "sevenDay"].iter().filter_map(|k| l.get(*k)).filter(|w| full(w)).map(|w| w.get("resets_at").and_then(Value::as_f64).unwrap_or(0.0)).fold(0.0, f64::max);
    if m > 0.0 { json!(m) } else { Value::Null }
}

/// The Claude Code accounts: the main one and the ones of claude-accounts.json.
fn claude_accounts(g: &Inner) -> Vec<(String, String)> {
    let mut v = vec![("claude".to_string(), "Main".to_string())];
    for a in read_json(&g.conf.join("claude-accounts.json")).get("accounts").and_then(Value::as_array).into_iter().flatten() {
        if let Some(id) = a.get("id").and_then(Value::as_str) {
            v.push((format!("claude_{id}"), a.get("name").and_then(Value::as_str).unwrap_or(id).to_string()));
        }
    }
    v
}

/// A Claude Code window at a plan limit: when it resets, and the other accounts with their last known use. None when no
/// limit stops the window.
pub fn limit_of(g: &mut Inner, win: &str, st: &StreamState) -> Option<Value> {
    let limits = st.limits.clone().unwrap_or(Value::Null);
    if st.limits.is_some() {
        let mut seen = limits.clone();
        seen["at"] = json!(now_ms());
        g.seen_limits.insert(win.to_string(), seen);
    }
    let hit = full(&limits["fiveHour"]) || full(&limits["sevenDay"]) || LIMIT_TEXT.is_match(st.error.as_deref().unwrap_or(""));
    if !hit {
        return None;
    }
    let accounts: Vec<Value> = claude_accounts(g)
        .into_iter()
        .filter(|(h, _)| h != win)
        .map(|(h, name)| {
            let mut l = account_limits(g, &h);
            if l.is_null() {
                l = g.seen_limits.get(&h).cloned().unwrap_or(Value::Null);
            }
            let used = if l.is_null() {
                Value::Null
            } else {
                let u = |k: &str| l.get(k).and_then(|w| w.get("used_percentage")).and_then(Value::as_f64).unwrap_or(0.0);
                json!(u("fiveHour").max(u("sevenDay")))
            };
            json!({ "harness": h, "name": name, "signedIn": kinds::claude_signed_in(&g.home, &g.conf, &h), "used": used, "resetsAt": reset_of(&l) })
        })
        .collect();
    let r = reset_of(&limits);
    Some(json!({ "resetsAt": r, "accounts": accounts, "retry": r.is_null() }))
}

/// The limit of a chat-only window of an agent other than Claude Code: the error of its last turn.
pub fn other_limit(st: &StreamState) -> Option<Value> {
    let info = super::notices::limit_info(st.error.as_deref()?, now_ms() as i64)?;
    Some(json!({ "resetsAt": info, "accounts": [], "retry": info.is_none() }))
}

fn limits_file(g: &Inner) -> PathBuf {
    g.status.parent().map(|p| p.join("limits.json")).unwrap_or_else(|| g.status.join("limits.json"))
}

/// The last limits of each account, kept on disk: a chat-only window writes no status line file, and a restart of mttyd
/// keeps them. `at` is the time of the numbers (ms): an older sample never overwrites a newer one.
fn remember_limits(g: &Inner, harness: &str, five: &Value, seven: &Value, at: u64) {
    if five.is_null() && seven.is_null() {
        return;
    }
    let f = limits_file(g);
    let mut all = read_json(&f);
    if !all.is_object() {
        all = json!({});
    }
    if all.get(harness).and_then(|o| o.get("at")).and_then(Value::as_u64).is_some_and(|old| at <= old) {
        return;
    }
    all[harness] = json!({ "fiveHour": five, "sevenDay": seven, "at": at });
    let _ = write_atomic(&f, all.to_string().as_bytes());
}

/// The newest plan limits of an account, kept on disk: a new chat shows them before its first request.
fn account_limits(g: &Inner, harness: &str) -> Value {
    match read_json(&limits_file(g)).get(harness) {
        Some(k) if k.is_object() => json!({ "fiveHour": k.get("fiveHour").cloned().unwrap_or(Value::Null), "sevenDay": k.get("sevenDay").cloned().unwrap_or(Value::Null) }),
        _ => Value::Null,
    }
}

/// The context window of each model, from the last turn end that named it. A chat-only session learns its window only at
/// the end of a turn: until then this file gives it, so the context ring shows from the first reply.
fn model_windows(g: &Inner, model_usage: Option<&Value>) -> Value {
    let f = g.status.parent().map(|p| p.join("context-windows.json")).unwrap_or_default();
    let mut known = read_json(&f);
    if !known.is_object() {
        known = json!({});
    }
    let mut changed = false;
    if let Some(mu) = model_usage.and_then(Value::as_object) {
        for (id, m) in mu {
            if let Some(cw) = m.get("contextWindow").filter(|v| super::headless::truthy(Some(v))) {
                if known.get(id).and_then(|k| k.get("contextWindow")) != Some(cw) {
                    known[id] = json!({ "contextWindow": cw });
                    changed = true;
                }
            }
        }
    }
    if changed {
        let _ = write_atomic(&f, known.to_string().as_bytes());
    }
    let mut out: Map<String, Value> = known.as_object().cloned().unwrap_or_default();
    if let Some(mu) = model_usage.and_then(Value::as_object) {
        out.extend(mu.clone());
    }
    Value::Object(out)
}

/// The title of a row: the plain window title, the kept title of the chat, or the own title of a live chat whose window
/// has none (Claude Code and the ACP bridges write it into their transcript; it is read again each 5 s). A made title of
/// the agents with no title of their own comes from the first message (the history module makes longer ones).
pub fn title_for(g: &mut Inner, plain: &str, name: &str, window: &str, path: &str, chat: Option<&str>) -> String {
    let titles_file = g.home.join(".cache").join("mtty").join("session-titles.json");
    let kept_all = read_json(&titles_file);
    let kept = chat.and_then(|c| kept_all.get(c)).and_then(Value::as_str).map(str::to_string);
    let shown = titles::title_shown(plain, kept.as_deref());
    if !shown.is_empty() {
        return shown;
    }
    let Some(chat) = chat else { return String::new() };
    if window == "shell" {
        return String::new();
    }
    let kind = kinds::kind_of(&g.conf, window);
    if titles::TITLE_KINDS.contains(&window) || titles::TITLE_KINDS.contains(&kind.as_str()) {
        if let Some(k) = kept {
            return k;
        }
        let first = g.durable.get("firstMessages", name).and_then(Value::as_str).unwrap_or("").to_string();
        if !first.is_empty() && !titles::needs_title(&first) {
            return super::text::head(&first.split_whitespace().collect::<Vec<_>>().join(" "), 80).to_string();
        }
        return String::new();
    }
    if let Some((at, t)) = g.live_titles.get(chat) {
        if now_ms() - at < 5000 {
            return t.clone();
        }
    }
    let home = g.home.display().to_string();
    let file = kinds::bridge_transcript(&g.home, &g.conf, window, if path.is_empty() { &home } else { path }, chat);
    let title = if kind == "claude" || kinds::is_acp(window) { titles::claude_title(&file) } else { None };
    let t = super::text::head(&title.or(kept).unwrap_or_default().split_whitespace().collect::<Vec<_>>().join(" "), 120).to_string();
    g.live_titles.insert(chat.to_string(), (now_ms(), t.clone()));
    t
}
