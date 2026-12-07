//! Follows the chat of one chat-only window: the transcript of its agent (new lines only) and the stream of its process.
//! It makes the app messages (chat, usage, working) of the feed. A terminal window is a plain terminal: it has no chat.
//! Port of `reader`, limitOf, rememberLimits, accountLimits, liveTitle of server.js.

use super::attachments::{SentState, with_sent_images};
use super::headless::{StreamState, plain_error};
use super::items::{Images, chat_items};
use super::transcript::{Followed, Tail, merge_by_time};
use super::{Inner, kinds, lock, side, titles, tools, usage};
use crate::Hub;
use crate::history::db::{oc_session_table, with_db};
use crate::history::env::{codex_resume_file, newest_pi_session};
use crate::history::items::{codex_items, hermes_items, opencode_items, pi_items};
use crate::history::natives::oc_messages;
use crate::history::planusage::{PollView, overlay_usage, pick_limits};
use crate::history::stores::hermes_follow;
use crate::util::{now_ms, read_json, write_atomic};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::collections::{HashMap, HashSet};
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
    /// The last usage message of the agent and the time of its numbers: a new poll answer sends it again with new limits.
    usage_base: Option<Value>,
    usage_base_at: i64,
    plan: Plan,
    plan_seen: u64,
    /// The delegates of this session that the chat on screen started, as last sent.
    delegates_out: String,
    delegates_at: u64,
    delegate_scan: crate::delegates::Scan,
    /// Throttled seed limits & default model for Claude Code before the first request completes.
    seed_at: u64,
    seed_limits: Value,
    seed_model: Option<String>,
    seed_has_model: bool,
    /// Hermes: the session id shown (None: none sent yet), its last row and the time of its database.
    hm_id: Option<Option<String>>,
    hm_last: i64,
    hm_stamp: u128,
    oc: OpenCode,
}

/// The newest plan poll of the account of the window (history module) and its version.
#[derive(Default, Clone)]
pub struct Plan {
    pub view: Option<(Option<Value>, i64, bool)>,
    pub version: u64,
}

/// OpenCode: the chat comes from its database (2.x), else from `opencode session export`, which is slow, so it runs apart.
#[derive(Default)]
struct OpenCode {
    /// When the last read began (ms), and whether the database had the chat (None: not asked yet).
    at: u64,
    db: Option<bool>,
    /// The chat items as last sent: the app draws again on each message.
    sig: Option<String>,
    running: bool,
    inbox: Arc<std::sync::Mutex<Option<Result<Vec<Value>, String>>>>,
    error: Option<String>,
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
            self.usage_base = Some(m["usage"].clone());
            self.usage_base_at = self.usage_src_at as i64;
            return self.send_plan_usage(out);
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

    /// The usage message carries the newest plan limits: the poll or the numbers of the agent, by time. Sent only when it changed.
    fn send_plan_usage(&mut self, out: &mut Vec<Value>) {
        let Some(base) = self.usage_base.clone() else { return };
        let usage = match &self.plan.view {
            Some((data, at, stale)) => overlay_usage(&base, self.usage_base_at, Some(&PollView { data: data.as_ref(), at: *at, stale: *stale })),
            None => base,
        };
        let sig = usage.to_string();
        if self.usage_out.as_ref() != Some(&sig) {
            self.usage_out = Some(sig);
            self.emit(json!({ "t": "usage", "usage": usage }), out);
        }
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
    fn headless_state(&mut self, hub: &Hub, g: &mut Inner, harness: &str, st: &StreamState, has_chat: bool, store_errors: bool, out: &mut Vec<Value>) {
        let mut stw = st.clone();
        stw.model_usage = Some(model_windows(g, st.model_usage.as_ref()));
        let hu = usage::headless_usage(&stw);
        self.usage_src_at = st.limits_at;
        let claude = kinds::is_claude(&g.conf, harness);
        if claude && !hu.is_null() {
            crate::history::remember_limits(hub, harness, &hu["fiveHour"], &hu["sevenDay"], self.usage_src_at as i64);
        }
        // Claude Code names its model only at the first message, and the plan limits after the first request: the default
        // model and the limits of an earlier chat show until then.
        let now_ms_val = now_ms();
        let now = now_ms_val as f64 / 1000.0;
        let u = if !claude || (!hu["fiveHour"].is_null() && !hu["sevenDay"].is_null()) {
            hu
        } else {
            let need_model = hu.is_null();
            if self.seed_at == 0 || now_ms_val.saturating_sub(self.seed_at) >= 1000 || (need_model && !self.seed_has_model) {
                self.seed_limits = crate::history::account_limits(hub, harness, None);
                if need_model {
                    let dir = kinds::config_dir(&g.home, &g.conf, harness);
                    self.seed_model = read_json(&dir.join("settings.json")).get("model").and_then(Value::as_str).map(str::to_string);
                    self.seed_has_model = true;
                }
                self.seed_at = now_ms_val;
            }
            if !hu.is_null() {
                usage::seed_limits(hu, &self.seed_limits, now)
            } else {
                usage::claude_seed_usage(self.seed_model.as_deref(), &self.seed_limits, now)
            }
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

    /// Sends the new items of `want`, or all of them after a change of file. `parse` turns one line of the file into items.
    fn follow(&mut self, g: &mut Inner, want: Option<PathBuf>, parse: &mut dyn FnMut(&str) -> Vec<Value>, from_end: bool, out: &mut Vec<Value>) {
        // The transcript of the window is gone for a moment: keep the chat.
        if want.is_none() && matches!(self.tail.file, Followed::File(_)) {
            return;
        }
        let want = want.map(Followed::File).unwrap_or(Followed::None);
        if want != self.tail.file {
            self.tail.switch_to(want);
            let items = self.tail.read(parse, from_end, MAX_HISTORY);
            let from = items.len().saturating_sub(MAX_HISTORY);
            self.send(g, json!({ "t": "chat", "reset": true, "items": items[from..], "available": true }), out);
            return;
        }
        let items = self.tail.read(parse, false, 0);
        if !items.is_empty() {
            self.send(g, json!({ "t": "chat", "items": items }), out);
        }
    }

    /// Only the delegates that the chat on screen started: a new chat in the same session shows none of the old ones.
    fn check_delegates(&mut self, session: &str, out: &mut Vec<Value>) {
        let now = now_ms();
        if self.delegates_at != 0 && now.saturating_sub(self.delegates_at) < 1000 {
            return;
        }
        self.delegates_at = now;
        let file = match &self.tail.file {
            Followed::File(p) => Some(p.clone()),
            _ => None,
        };
        let ids = crate::delegates::delegate_ids_in(file.as_deref(), &mut self.delegate_scan);
        let list = crate::delegates::list_rows(session, Some(ids));
        let sig = Value::Array(list.clone()).to_string();
        if sig != self.delegates_out {
            self.delegates_out = sig;
            self.emit(json!({ "t": "delegates", "list": list }), out);
        }
    }

    /// Hermes: the chat comes from ~/.hermes/state.db. The bridge names its session `id`; Hermes can go on in a new session of
    /// the same folder (`hermes_follow`).
    fn read_hermes(&mut self, g: &mut Inner, cwd: &str, id: Option<String>, out: &mut Vec<Value>) {
        let db = g.home.join(".hermes").join("state.db");
        let mut stamp = 0u128;
        for f in [db.clone(), PathBuf::from(format!("{}-wal", db.display()))] {
            if let Ok(t) = std::fs::metadata(f).and_then(|m| m.modified()) {
                stamp = stamp.max(t.duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0));
            }
        }
        if self.hm_id.is_some() && stamp == self.hm_stamp && (id.is_none() || id == self.hm_id.clone().flatten()) {
            return;
        }
        self.hm_stamp = stamp;
        let shown = self.hm_id.clone();
        let last = self.hm_last;
        // (the session now, the items, the last row, whether it is a new session for the app)
        let got = with_db(&db, |c| {
            let now = id.as_deref().map(|i| hermes_follow(c, i, cwd, &HashSet::new()));
            if shown.as_ref() != Some(&now) {
                let (items, last) = match &now {
                    Some(n) => hermes_items(c, n, 0)?,
                    None => (vec![], 0),
                };
                return Ok((now, items, last, true));
            }
            match &now {
                Some(n) => hermes_items(c, n, last).map(|(items, last)| (now.clone(), items, last, false)),
                None => Ok((now, vec![], last, false)),
            }
        });
        let Some((now, items, last, reset)) = got else { return };
        self.hm_id = Some(now);
        self.hm_last = last;
        if reset {
            let from = items.len().saturating_sub(MAX_HISTORY);
            self.send(g, json!({ "t": "chat", "reset": true, "items": items[from..], "available": true }), out);
        } else if !items.is_empty() {
            self.send(g, json!({ "t": "chat", "items": items }), out);
        }
    }

    /// The chat of a chat-only OpenCode window `id` (its bridge names it), from the database of OpenCode 2.x, else from
    /// `opencode session export`. The usage and the live text come from the stream of the bridge: this read sends only the
    /// finished items. The database is cheap to read; the CLI is not, so it runs apart and the next look takes its answer.
    fn read_opencode(&mut self, g: &mut Inner, cwd: &str, id: Option<&str>, out: &mut Vec<Value>) {
        let Some(id) = id else { return };
        let answer = self.oc.inbox.lock().unwrap().take();
        if let Some(r) = answer {
            self.oc.running = false;
            match r {
                Ok(items) => self.send_oc_chat(g, items, out),
                Err(e) => {
                    if self.oc.error.as_ref() != Some(&e) {
                        eprintln!("mttyd: opencode chat read failed for {}: {e}", self.session.as_deref().unwrap_or(""));
                        self.oc.error = Some(e);
                    }
                }
            }
        }
        let now = now_ms();
        if self.oc.running || now.saturating_sub(self.oc.at) < if self.oc.db == Some(false) { 2000 } else { 700 } {
            return;
        }
        self.oc.at = now;
        enum Db {
            Old,
            NoRow,
            Items(Vec<Value>),
        }
        let path = g.home.join(".local/share/opencode/opencode.db");
        let from_db = with_db(&path, |c| {
            if oc_session_table(c) != "session_v2" {
                return Ok(Db::Old);
            }
            let row: Option<String> = c.query_row("SELECT id FROM session_v2 WHERE id = ?", [id], |r| r.get(0)).ok();
            if row.is_none() {
                return Ok(Db::NoRow);
            }
            let messages = oc_messages(c, id, false, true)?;
            Ok(Db::Items(opencode_items(&json!({ "messages": messages }), true)))
        })
        .unwrap_or(Db::Old);
        self.oc.db = Some(!matches!(from_db, Db::Old));
        match from_db {
            Db::NoRow => self.send_oc_chat(g, vec![], out),
            Db::Items(items) => self.send_oc_chat(g, items, out),
            Db::Old => {
                self.oc.running = true;
                let (inbox, id, cwd) = (self.oc.inbox.clone(), id.to_string(), cwd.to_string());
                let path = format!("{}/.opencode/bin:{}", g.home.display(), std::env::var("PATH").unwrap_or_default());
                tokio::spawn(async move {
                    let run = tokio::process::Command::new("opencode").args(["session", "export", &id]).current_dir(&cwd).env("PATH", path).kill_on_drop(true).output();
                    let r = match tokio::time::timeout(Duration::from_secs(120), run).await {
                        Ok(Ok(o)) if o.status.success() => serde_json::from_slice::<Value>(&o.stdout).map(|v| opencode_items(&v, true)).map_err(|e| e.to_string()),
                        Ok(Ok(o)) => Err(String::from_utf8_lossy(&o.stderr).trim().to_string()),
                        Ok(Err(e)) => Err(e.to_string()),
                        Err(_) => Err("opencode session export timed out".to_string()),
                    };
                    *inbox.lock().unwrap() = Some(r);
                });
            }
        }
    }

    /// The whole chat of OpenCode, only when it changed: the app draws again on each message.
    fn send_oc_chat(&mut self, g: &mut Inner, items: Vec<Value>, out: &mut Vec<Value>) {
        let from = items.len().saturating_sub(MAX_HISTORY);
        let items = &items[from..];
        let sig = Value::Array(items.to_vec()).to_string();
        if self.oc.sig.as_ref() == Some(&sig) {
            return;
        }
        self.oc.sig = Some(sig);
        self.send(g, json!({ "t": "chat", "reset": true, "items": items, "available": true }), out);
    }

    /// One read of the chat of `session` (window `harness`, folder `cwd`). Returns the messages for the links.
    pub fn check(&mut self, hub: &Hub, g: &mut Inner, images: &mut Images, plan: Plan, session: &str, harness: &str, cwd: &str) -> Vec<Value> {
        let mut out = vec![];
        self.session = Some(session.to_string());
        self.shown_cwd = cwd.to_string();
        self.harness = harness.to_string();
        // A new poll answer: the usage goes out again with the new limits.
        self.plan = plan;
        if self.plan_seen != self.plan.version {
            self.plan_seen = self.plan.version;
            self.send_plan_usage(&mut out);
        }
        self.check_delegates(session, &mut out);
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
                    self.follow(g, Some(p), &mut |l| chat_items(l, images, false), true, &mut out);
                } else if kinds::kind_of(&conf, harness) == "codex" {
                    self.follow(g, codex_resume_file(&home, id), &mut |l| codex_items(l), false, &mut out);
                } else {
                    self.clear_chat(g, &mut out);
                }
                return out;
            }
            // A terminal window has no chat: the app shows its terminal.
            self.clear_chat(g, &mut out);
            return out;
        }
        let st = hl.unwrap();
        let kind = kinds::kind_of(&conf, harness);
        // The conversation part of the agent names the store of the chat. An agent with none has no chat to show.
        let Some(src) = kinds::conversation(kind) else {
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
            self.hm_id = None;
            self.delegates_out.clear();
            self.delegates_at = 0;
            self.seed_at = 0;
            self.seed_has_model = false;
            self.oc = OpenCode::default();
            self.send(g, json!({ "t": "usage", "usage": null }), &mut out);
            self.send(g, json!({ "t": "working", "working": null }), &mut out);
        }
        // The conversation id that the process names (its init), else the one that the window started with.
        let id = st.session_id.clone().or_else(|| read_json(&side(&sf, "headless")).get("sessionId").and_then(Value::as_str).map(str::to_string));
        let transcript = id.as_deref().map(|id| kinds::bridge_transcript(&home, &conf, harness, cwd, id));
        // native: the store of the agent (the bridge writes only its notes); else the transcript of the bridge or of Claude Code.
        let native = matches!(src.as_str(), "codex" | "opencode" | "hermes" | "pi");
        let has_chat = if native { st.session_id.is_some() } else { transcript.as_ref().is_some_and(|p| p.exists()) };
        self.headless_state(hub, g, harness, &st, has_chat, matches!(src.as_str(), "claude" | "codex" | "pi"), &mut out);
        let notes_path = if native { transcript.clone() } else { None };
        self.read_notes(notes_path, images, &mut out);
        match src.as_str() {
            "opencode" => self.read_opencode(g, cwd, id.as_deref(), &mut out),
            // The rollout of the thread that codex-acp names (codex app-server writes it).
            "codex" => self.follow(g, id.as_deref().and_then(|i| codex_resume_file(&home, i)), &mut |l| codex_items(l), false, &mut out),
            "hermes" => self.read_hermes(g, cwd, id, &mut out),
            // pi: the session file in the session folder of the window. The live text and the usage come from the stream.
            "pi" => self.follow(g, newest_pi_session(&PathBuf::from(format!("{}.pi", sf.display()))), &mut |l| pi_items(l), false, &mut out),
            // 'bridge': the transcript that the bridge writes. 'claude': the transcript of `claude -p`.
            _ => {
                let want = transcript.filter(|p| p.exists());
                self.follow(g, want, &mut |l| chat_items(l, images, false), true, &mut out);
            }
        }
        out
    }
}

/// One read of the feed of `session`: its messages go to its links and into its replay log.
pub fn tick(hub: &Arc<Hub>, session: &str) {
    let mut g = lock(hub);
    let Some(mut f) = g.feeds.remove(session) else { return };
    if let Some(row) = g.rows.get(session).cloned() {
        // A throw here would end the feed: a file that a restart removes must not.
        let plan = Plan { view: crate::history::plan_view(hub, &row.window), version: crate::history::plan_version(hub) };
        let msgs = f.reader.check(hub, &mut g, &mut f.images, plan, session, &row.window, &row.cwd);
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
                let h = hub.clone();
                let s = session.clone();
                let _ = tokio::task::spawn_blocking(move || tick(&h, &s)).await;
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
pub fn limit_of(hub: &Hub, g: &mut Inner, win: &str, st: &StreamState) -> Option<Value> {
    let mut limits = st.limits.clone().unwrap_or(Value::Null);
    if st.limits.is_some() {
        // The status line numbers have a time: the poll replaces them only when it is newer.
        let sig = json!([limits["fiveHour"], limits["sevenDay"]]).to_string();
        let at = match g.raw_limits.get(win) {
            Some((s, at)) if *s == sig => *at,
            _ => now_ms(),
        };
        g.raw_limits.insert(win.to_string(), (sig, at));
        let poll = crate::history::plan_view(hub, win);
        limits = pick_limits(&limits, at as i64, poll.as_ref().map(|(d, at, stale)| PollView { data: d.as_ref(), at: *at, stale: *stale }).as_ref());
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
            let mut l = crate::history::account_limits(hub, &h, None);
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

/// One writer and metadata-keyed cache of context-windows.json: the turn ends and the model catalog both add to it.
static WINDOWS_CACHE: std::sync::Mutex<Option<(PathBuf, crate::util::FileStamp, Value)>> = std::sync::Mutex::new(None);

fn windows_file(status: &std::path::Path) -> PathBuf {
    status.parent().map(|p| p.join("context-windows.json")).unwrap_or_default()
}

fn load_windows(cache: &mut Option<(PathBuf, crate::util::FileStamp, Value)>, f: &std::path::Path) -> Value {
    let stamp = crate::util::file_stamp(f);
    if let Some((p, s, v)) = cache.as_ref() {
        if p == f && *s == stamp {
            return v.clone();
        }
    }
    let mut known = read_json(f);
    if !known.is_object() {
        known = json!({});
    }
    *cache = Some((f.to_path_buf(), stamp, known.clone()));
    known
}

/// Adds known windows (`(model id, size)`) that the file does not have yet. A window from a turn end stays the truth.
pub fn seed_windows(status: &std::path::Path, pairs: impl IntoIterator<Item = (String, f64)>) {
    let mut cache = WINDOWS_CACHE.lock().unwrap_or_else(|e| e.into_inner());
    let f = windows_file(status);
    let mut known = load_windows(&mut cache, &f);
    let mut changed = false;
    for (id, size) in pairs {
        if size > 0.0 && !super::headless::truthy(known.get(&id)) {
            known[&id] = json!({ "contextWindow": size });
            changed = true;
        }
    }
    if changed && write_atomic(&f, known.to_string().as_bytes()).is_ok() {
        *cache = Some((f.clone(), crate::util::file_stamp(&f), known));
    }
}

/// The context window of each model, from the last turn end that named it. A chat-only session learns its window only at
/// the end of a turn: until then this file gives it, so the context ring shows from the first reply.
fn model_windows(g: &Inner, model_usage: Option<&Value>) -> Value {
    let mut cache = WINDOWS_CACHE.lock().unwrap_or_else(|e| e.into_inner());
    let f = windows_file(&g.status);
    let mut known = load_windows(&mut cache, &f);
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
    if changed && write_atomic(&f, known.to_string().as_bytes()).is_ok() {
        *cache = Some((f.clone(), crate::util::file_stamp(&f), known.clone()));
    }
    let mut out: Map<String, Value> = known.as_object().cloned().unwrap_or_default();
    if let Some(mu) = model_usage.and_then(Value::as_object) {
        out.extend(mu.clone());
    }
    Value::Object(out)
}

/// The title of a row: the plain window title, the kept title of the chat, or the own title of a live chat whose window
/// has none (Claude Code and the ACP bridges write it into their transcript, OpenCode and Hermes keep it in their database;
/// it is read again each 5 s). A made title of the agents with no title of their own comes from the first message: a long
/// one goes to the history module, which asks for a title.
pub fn title_for(hub: &Arc<Hub>, g: &mut Inner, plain: &str, name: &str, window: &str, path: &str, chat: Option<&str>) -> String {
    let titles_file = g.home.join(".cache").join("mtty").join("session-titles.json");
    let kept = chat.and_then(|c| crate::history::saved_title_of(&titles_file, c));
    let shown = titles::title_shown(plain, kept.as_deref());
    if !shown.is_empty() {
        return shown;
    }
    let Some(chat) = chat else { return String::new() };
    if window == "shell" {
        return String::new();
    }
    let kind = kinds::kind_of(&g.conf, window);
    let made = titles::TITLE_KINDS.contains(&window) || titles::TITLE_KINDS.contains(&kind);
    if made {
        if let Some(k) = kept {
            return k;
        }
        let first = g.durable.get("firstMessages", name).and_then(Value::as_str).unwrap_or("").to_string();
        if first.is_empty() {
            return String::new();
        }
        // A short first message is the title itself, as in History.
        if !titles::needs_title(&first) {
            return super::text::head(&first.split_whitespace().collect::<Vec<_>>().join(" "), 80).to_string();
        }
        let harness = if titles::TITLE_KINDS.contains(&window) { window } else { kind };
        crate::history::titles::queue_titles(hub, &[json!({ "id": chat, "harness": harness, "title": first })]);
        return String::new();
    }
    if let Some((at, t)) = g.live_titles.get(chat) {
        if now_ms() - at < 5000 {
            return t.clone();
        }
    }
    let home = g.home.display().to_string();
    let title = match window {
        "opencode" => with_db(&g.home.join(".local/share/opencode/opencode.db"), |db| db.query_row(&format!("SELECT title FROM {} WHERE id = ?", oc_session_table(db)), [chat], |r| r.get::<_, Option<String>>(0)))
            .flatten()
            .filter(|t| !t.is_empty())
            // The placeholder until OpenCode names the chat.
            .filter(|t| {
                let l = t.to_lowercase();
                !(l.starts_with("new session") && !l["new session".len()..].chars().next().is_some_and(|c| c.is_alphanumeric() || c == '_'))
            }),
        "hermes" => with_db(&g.home.join(".hermes/state.db"), |db| db.query_row("SELECT title FROM sessions WHERE id = ?", [chat], |r| r.get::<_, Option<String>>(0))).flatten().filter(|t| !t.is_empty()),
        _ => None,
    };
    let title = title.or_else(|| {
        let file = kinds::bridge_transcript(&g.home, &g.conf, window, if path.is_empty() { &home } else { path }, chat);
        if kind == "claude" || kinds::is_acp(window) { titles::claude_title(&file) } else { None }
    });
    let t = super::text::head(&title.or(kept).unwrap_or_default().split_whitespace().collect::<Vec<_>>().join(" "), 120).to_string();
    g.live_titles.insert(chat.to_string(), (now_ms(), t.clone()));
    t
}
