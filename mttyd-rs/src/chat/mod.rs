//! Chats: the `claude -p` stream-json driver (chat only), the bridges that speak the same stream (acp-bridge, pi-bridge),
//! the queue, permissions and prompts, the chat feed of each session, and messages to terminal windows.
//! Port of headless.js, fifo.js, permission.js, local-commands.js, chatfeed.js, transcript.js, text.js, tools.js,
//! attachments.js, sessionstate.js, notices.js, titles.js and the chat parts of server.js.
//! Owner: the chat worker. Contract: the functions below keep their signatures.

mod attachments;
mod feed;
mod fifo;
mod fsnotify;
mod headless;
mod items;
mod kinds;
mod local_commands;
mod notices;
mod permission;
mod picsize;
mod pins;
mod reader;
mod sessionstate;
mod subagent;
mod text;
mod titles;
pub(crate) mod tools;
mod transcript;
mod usage;
mod watch;
mod handle;
mod lifecycle;
mod send;
mod slash;
mod uploads;

use crate::util::LockExt;
use crate::util::{now_ms, read_json, s, write_atomic};
use crate::{Hub, Link, Out, Sender};
use anyhow::{Result, anyhow, bail};
use base64::Engine;
use headless::{Parser, control_request, cron_tools, json_line, permission_answer, truthy, user_message};
use indexmap::IndexMap;
use serde_json::{Map, Value, json};
use sessionstate::{CidMatcher, Durable, SendChain, Seen};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

/// The permission modes of the app. The SDK names "manual" "default".
const PERMISSION_MODES: &[&str] = &["manual", "acceptEdits", "plan", "auto", "bypassPermissions"];
const EFFORTS: &[&str] = &["low", "medium", "high", "xhigh", "max"];
const MAX_IMAGE: u64 = 15 * 1024 * 1024;
const MAX_UPLOAD: usize = 20 * 1024 * 1024;
pub const MAX_STREAM_UPLOAD: u64 = 512 * 1024 * 1024;
/// At most this much of a stream in one read: the stream of a long chat has 100 MB and more.
const STREAM_CHUNK: u64 = 4 * 1024 * 1024;
const SENT_CIDS_MAX: usize = 500;
const ANSWERED_MAX: usize = 100;

/// The app name of a permission mode of the stream.
fn hl_mode(m: &str) -> Option<&'static str> {
    Some(match m {
        "default" => "manual",
        "acceptEdits" => "acceptEdits",
        "plan" => "plan",
        "auto" => "auto",
        "bypassPermissions" => "bypassPermissions",
        _ => return None,
    })
}

/// A chat-only run: the status file `sf` of its window, the parser of its stream and how far it read, and its input pipe.
pub(crate) struct Run {
    pub sf: PathBuf,
    pub parser: Parser,
    offset: u64,
    rest: Vec<u8>,
    pub pipe: Arc<tokio::sync::Mutex<fifo::Pipe>>,
    /// The identity of the marker file of the window (inode and change time).
    mark: (u64, i64, i64),
    /// `parser.state.ok_turns` already observed (new successful turns clear limit state).
    pub ok_seen: u64,
    /// The turn that got the Stop of the step limit (`watch::pause_long_turns`).
    pause_asked: Option<handle::Turn>,
}

/// The identity of a marker file, or None when it is missing.
fn marker_id(p: &Path) -> Option<(u64, i64, i64)> {
    use std::os::unix::fs::MetadataExt;
    let m = std::fs::metadata(p).ok()?;
    Some((m.ino(), m.mtime(), m.mtime_nsec()))
}

/// What the chat knows of a listed session: its window, its folder and its start time (a new window with the name of a
/// killed one is a new chat).
#[derive(Clone, Default)]
pub(crate) struct RowInfo {
    pub window: String,
    pub cwd: String,
    pub created: u64,
}

/// The chat feed of one session: its links, its replay log, its reader and the images of its transcript.
#[derive(Default)]
pub(crate) struct Feed {
    pub links: feed::Links,
    pub log: feed::Log,
    pub reader: reader::Reader,
    pub images: items::Images,
    /// The number of the read that has the reader now (0: none). The read runs with no chat lock (`reader::tick`).
    pub reading: u64,
    /// The delegate ids of the reader as its last read left them: [delegate_ids] answers with it while a read runs.
    pub delegate_ids: HashSet<String>,
    /// A new link asked for the whole chat while a read ran: the reader forgets what it sent when it comes back.
    pub forget: bool,
}

impl Feed {
    /// Adds the images of a read; the oldest go over the cap.
    fn add_images(&mut self, images: items::Images) {
        for (id, img) in images {
            self.images.shift_remove(&id);
            self.images.insert(id, img);
        }
        while self.images.len() > items::MAX_IMAGES {
            self.images.shift_remove_index(0);
        }
    }
}

/// The state of all chats. All of it sits behind one lock that is never held across an await.
pub(crate) struct Inner {
    pub home: PathBuf,
    pub conf: PathBuf,
    pub status: PathBuf,
    pub runs: HashMap<PathBuf, Run>,
    /// The messages the user sent while the agent worked, for each session. They go in when the turn ends.
    pub queues: IndexMap<String, Vec<Value>>,
    pub queue_seq: u64,
    /// The sessions whose queue came back from the file: they send their first message once they are idle.
    pub restored: HashSet<String>,
    /// lastSent, limitWaits, limitWaitUnknown, limitDeclined, limitModes, limitDismissed, limitRetries, sentCids, firstMessages, answered: they live on after a restart (session-state.json).
    pub durable: Durable,
    pub cids: CidMatcher,
    pub feeds: HashMap<String, Feed>,
    pub rows: HashMap<String, RowInfo>,
    /// The links that follow each session: the queue and the local replies go to them only.
    pub followers: HashMap<String, Vec<Sender>>,
    pub seen: HashMap<String, Seen>,
    pub missing: HashMap<String, u32>,
    pub drain_sent_at: HashMap<String, u64>,
    /// session -> the status file of the chat-only run whose error the resend of a limit wait clears.
    pub limit_clear: HashMap<String, PathBuf>,
    pub missed_alerts: Vec<(u64, Value)>,
    pub last_replies: HashMap<String, (String, u64)>,
    pub sent: attachments::SentStore,
    /// The pictures of the replies as they were when they came.
    pub pins: pins::Pins,
    pub claude_version: Option<String>,
    /// The last plan limits seen for each Claude Code account (limitOf).
    pub seen_limits: HashMap<String, Value>,
    pub live_titles: HashMap<String, (u64, String)>,
    /// The probed slash commands of Claude Code, by config folder and cwd.
    pub commands_cache: Map<String, Value>,
    pub probing: bool,
    /// The chat settings of the app (chat-prefs.json): `checkpoints` (default on), `stepLimit` (0: off) and `guard` (default off).
    pub prefs: Value,
}

impl Inner {
    fn new(home: &Path, conf: &Path, status: &Path) -> Inner {
        let mut queues = IndexMap::new();
        let mut restored = HashSet::new();
        let (list, seq) = sessionstate::queues_from_file(&read_json(&conf.join("queue.json")));
        for (s, l) in list {
            queues.insert(s.clone(), l);
            restored.insert(s);
        }
        Inner {
            home: home.into(),
            conf: conf.into(),
            status: status.into(),
            runs: HashMap::new(),
            queues,
            queue_seq: seq,
            restored,
            durable: Durable::load(conf.join("session-state.json")),
            cids: CidMatcher::default(),
            feeds: HashMap::new(),
            rows: HashMap::new(),
            followers: HashMap::new(),
            seen: HashMap::new(),
            missing: HashMap::new(),
            drain_sent_at: HashMap::new(),
            limit_clear: HashMap::new(),
            missed_alerts: vec![],
            last_replies: HashMap::new(),
            sent: attachments::SentStore::new(home.join(".local").join("share").join("mtty").join("sent")),
            pins: pins::Pins::new(pins::dir(&home)),
            claude_version: None,
            seen_limits: HashMap::new(),
            live_titles: HashMap::new(),
            commands_cache: read_json(&conf.join("claude-commands.json")).as_object().cloned().unwrap_or_default(),
            probing: false,
            prefs: read_json(&conf.join("chat-prefs.json")),
        }
    }

    /// Pause a turn after this many steps. 0: never.
    pub fn step_limit(&self) -> u64 {
        self.prefs["stepLimit"].as_u64().unwrap_or(0)
    }

    /// New chats may change only their project (`agents/session.rs`, FR_GUARD).
    pub fn guard_on(&self) -> bool {
        self.prefs["guard"] == json!(true)
    }

    pub fn checkpoints_on(&self) -> bool {
        self.prefs["checkpoints"] != json!(false)
    }

    pub fn status_file(&self, session: &str, harness: &str) -> PathBuf {
        self.status.join(format!("{session}.{harness}.json"))
    }

    /// The chat-only run of status file `sf`, or None for a terminal window. The marker file (`.headless`) names such a window.
    /// Call [sync_run] first, with no lock held: then the run is here and only its last bytes are read under the lock.
    pub fn run_for(&mut self, sf: &Path) -> Option<&mut Run> {
        // A new window with the name of an ended one writes a new marker: its run starts again from nothing.
        let mark = marker_id(&side(sf, "headless"));
        if self.runs.get(sf).is_some_and(|r| Some(r.mark) != mark) {
            self.runs.remove(sf);
        }
        if !self.runs.contains_key(sf) {
            self.add_run(Run::open(sf)?);
            return self.runs.get_mut(sf);
        }
        let run = self.runs.get_mut(sf)?;
        run.sync();
        Some(run)
    }

    /// Takes a run that was just opened, unless the run of that window is here already.
    fn add_run(&mut self, mut run: Run) {
        if self.runs.get(&run.sf).is_some_and(|r| r.mark == run.mark) {
            return;
        }
        // The stream has the requests, not the answers: a request that was answered before the restart must not ask again.
        let (mark, sf, durable) = (json!(run.mark), run.sf.clone(), &self.durable);
        run.parser.state.pending.retain(|id, _| durable.get("answered", &answer_key(&sf, id)) != Some(&mark));
        self.runs.insert(sf, run);
    }

    /// The permission request `id` of the run of `sf` has its answer.
    fn remember_answer(&mut self, sf: &Path, id: &str) {
        let Some(mark) = self.runs.get(sf).map(|r| json!(r.mark)) else { return };
        self.durable.set("answered", &answer_key(sf, id), mark);
        if self.durable.len("answered") > ANSWERED_MAX {
            self.durable.drop_oldest("answered");
        }
        self.durable.flush();
    }

    /// Clears limit state for `name` when a new successful turn (`result` with `is_error != true`) completes.
    pub fn clear_limit_on_ok_turn(&mut self, name: &str, sf: &Path) {
        let advanced = self.runs.get_mut(sf).is_some_and(|r| {
            if r.parser.state.ok_turns > r.ok_seen {
                r.ok_seen = r.parser.state.ok_turns;
                true
            } else {
                false
            }
        });
        if advanced {
            self.durable.delete("limitWaits", name);
            self.durable.delete("limitWaitUnknown", name);
            self.durable.delete("limitDismissed", name);
            self.durable.delete("limitRetries", name);
            self.limit_clear.remove(name);
            self.durable.flush();
        }
    }

    pub fn last_sent(&self, session: &str) -> String {
        self.durable.get("lastSent", session).and_then(Value::as_str).unwrap_or("").to_string()
    }

    /// The files of the message in `last_sent`.
    pub fn last_files(&self, session: &str) -> Vec<String> {
        self.durable.get("lastFiles", session).and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).map(str::to_string).collect()
    }

    /// Keeps a message of the user: a limit wait or an account switch sends it again.
    fn keep_last(&mut self, session: &str, text: &str, files: &[String]) {
        self.durable.set("lastSent", session, json!(text));
        if files.is_empty() {
            self.durable.delete("lastFiles", session);
        } else {
            self.durable.set("lastFiles", session, json!(files));
        }
    }

    fn save_queues(&self) {
        let data = sessionstate::queue_file_data(&self.queues);
        if let Err(e) = write_atomic(&self.conf.join("queue.json"), data.to_string().as_bytes()) {
            eprintln!("mttyd: queue save: {e}");
        }
    }

    /// The queue of a session as the app shows it: no message that is in the write; a message with files only shows the
    /// file names on its chip.
    fn queue_list(&self, session: &str) -> Vec<Value> {
        self.queues
            .get(session)
            .map(|q| {
                q.iter()
                    .filter(|x| !truthy(x.get("sending")))
                    .map(|x| {
                        let mut x = x.clone();
                        if x.get("text").and_then(Value::as_str).is_none_or(str::is_empty) {
                            let names: Vec<String> = x.get("files").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).map(|f| f.rsplit('/').next().unwrap_or(f).to_string()).collect();
                            x["text"] = json!(names.join(" "));
                        }
                        x
                    })
                    .collect()
            })
            .unwrap_or_default()
    }

    /// Only the links that show the session get its queue: another session's queue is not their news.
    fn tell_queue(&self, session: &str) {
        self.save_queues();
        self.to_session(session, &json!({ "t": "queue", "session": session, "list": self.queue_list(session) }));
    }

    pub fn to_session(&self, session: &str, m: &Value) {
        let text = m.to_string();
        for tx in self.followers.get(session).into_iter().flatten() {
            let _ = tx.send(Out::Text(text.clone()));
        }
    }

    fn set_queue(&mut self, session: &str, q: Vec<Value>) {
        if q.is_empty() {
            self.queues.shift_remove(session);
        } else {
            self.queues.insert(session.to_string(), q);
        }
    }

    /// A queued message that could not go in stays in the queue as `failed`: its bubble turns red, and a tap (the same `cid`
    /// again) or a take-back still finds it.
    fn queue_failed(&mut self, session: &str, item: &Value, error: &str) {
        for x in self.queues.get_mut(session).into_iter().flatten().filter(|x| x.get("id") == item.get("id")) {
            x["failed"] = json!(error);
            if let Some(o) = x.as_object_mut() {
                o.remove("sending");
            }
        }
        self.tell_queue(session);
        if let Some(c) = item.get("cid").and_then(Value::as_str) {
            self.cids.cancel(session, c);
            self.durable.delete("sentCids", c);
            self.durable.flush();
            self.to_session(session, &json!({ "t": "send-failed", "session": session, "cid": c, "error": error }));
        }
    }

    /// The message `cid` went out again: its failed copy leaves the queue.
    fn drop_failed(&mut self, session: &str, cid: &str) {
        let Some(q) = self.queues.get(session) else { return };
        let left: Vec<Value> = q.iter().filter(|x| !(truthy(x.get("failed")) && x.get("cid").and_then(Value::as_str) == Some(cid))).cloned().collect();
        if left.len() != q.len() {
            self.set_queue(session, left);
            self.tell_queue(session);
        }
    }

    fn remember_cid(&mut self, cid: Option<&str>, queued: bool) {
        let Some(cid) = cid else { return };
        self.durable.set("sentCids", cid, json!(queued));
        if self.durable.len("sentCids") > SENT_CIDS_MAX {
            self.durable.drop_oldest("sentCids");
        }
    }

    /// Drops all that the chat keeps for session `name`: a new session with this name is a new instance and starts empty.
    pub fn forget_session(&mut self, name: &str) {
        self.missing.remove(name);
        self.queues.shift_remove(name);
        self.restored.remove(name);
        self.cids.forget(name);
        self.durable.forget(name);
        self.drain_sent_at.remove(name);
        self.limit_clear.remove(name);
        self.last_replies.remove(name);
        self.seen.remove(name);
        self.save_queues();
        let pre = format!("{name}.");
        self.runs.retain(|sf, _| !sf.file_name().is_some_and(|f| f.to_string_lossy().starts_with(&pre)));
    }

    /// An alert for the app notifications. With no link (the app starts, or Android stopped it) it waits, and the next
    /// link gets it: at most 20, at most 10 minutes old; a session keeps its newest.
    fn alert(&mut self, clients: &[Sender], a: Value) {
        if clients.is_empty() {
            self.missed_alerts.retain(|(_, x)| x.get("session") != a.get("session"));
            self.missed_alerts.push((now_ms(), a));
            if self.missed_alerts.len() > 20 {
                self.missed_alerts.remove(0);
            }
            return;
        }
        let mut m = json!({ "t": "alert" });
        if let (Value::Object(o), Value::Object(x)) = (&mut m, a) {
            o.extend(x);
        }
        let text = m.to_string();
        for tx in clients {
            let _ = tx.send(Out::Text(text.clone()));
        }
    }
}

/// A side file of a status file: `<sf>.<x>`.
pub(crate) fn side(sf: &Path, x: &str) -> PathBuf {
    PathBuf::from(format!("{}.{x}", sf.display()))
}

/// The key of an answered request in `Durable`: "<session>.<request id>", so it goes with its session.
fn answer_key(sf: &Path, id: &str) -> String {
    let name = sf.file_name().unwrap_or_default().to_string_lossy();
    format!("{}.{id}", name.split('.').next().unwrap_or(""))
}

/// What a stream file holds past `offset`: its size and at most STREAM_CHUNK bytes. None when there is nothing new or the
/// file is gone. A file that shrank (a new run) is read from its start. Pure file I/O: the caller holds no lock.
fn read_stream(path: &Path, offset: u64) -> Option<(u64, Vec<u8>)> {
    use std::io::{Read, Seek, SeekFrom};
    let size = std::fs::metadata(path).ok()?.len();
    let from = if size < offset { 0 } else { offset };
    if size == from {
        return (size < offset).then(|| (size, vec![]));
    }
    let mut f = std::fs::File::open(path).ok()?; // a restart removed the file
    f.seek(SeekFrom::Start(from)).ok()?;
    let mut buf = vec![];
    f.take((size - from).min(STREAM_CHUNK)).read_to_end(&mut buf).ok()?;
    Some((size, buf))
}

/// Brings the run of `sf` up to the end of its stream. The files are read with no chat lock held. A run that is not here yet
/// (mttyd started again, or a new window) comes in only when its whole stream is read: a state from the middle of the stream
/// would show old turns, limits and questions as new. `Inner::run_for` then only checks the size. It blocks.
pub(crate) fn sync_run(hub: &Hub, sf: &Path) {
    let Some(mark) = marker_id(&side(sf, "headless")) else { return };
    let offset_of = || lock(hub).runs.get(sf).filter(|r| r.mark == mark).map(|r| r.offset);
    if offset_of().is_none() {
        // One at a time: the links and the watcher ask for the same run at once.
        let _one = hub.chat.opening.lock_ok();
        if offset_of().is_none() {
            if let Some(run) = Run::open(sf) {
                lock(hub).add_run(run);
            }
        }
        return;
    }
    while let Some(offset) = offset_of() {
        let Some((size, buf)) = read_stream(&side(sf, "stream"), offset) else { return };
        // A run that changed in the meantime (another read, a new window) keeps its state: the stale bytes go.
        if let Some(r) = lock(hub).runs.get_mut(sf).filter(|r| r.mark == mark && r.offset == offset) {
            r.apply(offset, size, buf);
        }
    }
}

impl Run {
    /// The run of the window of `sf`, read to the end of its stream. None: a terminal window.
    fn open(sf: &Path) -> Option<Run> {
        let marker_path = side(sf, "headless");
        let mark = marker_id(&marker_path)?;
        let mut parser = Parser::new();
        // Before the first message the process has said nothing: the pill shows what the window was started with.
        let marker = read_json(&marker_path);
        let st = &mut parser.state;
        st.session_id = marker.get("sessionId").and_then(Value::as_str).map(str::to_string);
        if let Some(m) = marker.get("mode").and_then(Value::as_str) {
            st.permission_mode = Some(if m == "manual" { "default".into() } else { m.into() });
        }
        if let Some(m) = marker.get("model").and_then(Value::as_str).filter(|m| m.starts_with("claude-")) {
            st.model = Some(m.into());
        }
        st.effort = marker.get("effort").and_then(Value::as_str).filter(|e| !e.is_empty()).map(str::to_string);
        let mut run = Run { sf: sf.to_path_buf(), parser, offset: 0, rest: vec![], pipe: Default::default(), mark, ok_seen: 0, pause_asked: None };
        while run.sync() {}
        // What the replay read is as old as the stream, not new: a newer poll of the limits wins, a cold cache stays cold.
        if let Ok(t) = std::fs::metadata(side(sf, "stream")).and_then(|m| m.modified()) {
            run.parser.state.written_by(t.duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64));
        }
        run.ok_seen = run.parser.state.ok_turns;
        Some(run)
    }

    /// Reads what the process has written since the last call (at most STREAM_CHUNK) and updates its state. False: nothing new.
    fn sync(&mut self) -> bool {
        let offset = self.offset;
        let Some((size, buf)) = read_stream(&side(&self.sf, "stream"), offset) else { return false };
        self.apply(offset, size, buf);
        true
    }

    /// Takes the bytes that [read_stream] read at `offset` from a file of `size` bytes.
    fn apply(&mut self, offset: u64, size: u64, buf: Vec<u8>) {
        if size < offset {
            self.offset = 0;
            self.rest.clear();
            self.parser = Parser::new();
        }
        self.offset += buf.len() as u64;
        // A UTF-8 character can lie across two reads: the bytes wait in `rest` until their line ends.
        let mut all = std::mem::take(&mut self.rest);
        all.extend(buf);
        let mut parts: Vec<&[u8]> = all.split(|c| *c == b'\n').collect();
        let last = parts.pop().unwrap_or(&[]).to_vec();
        for p in parts {
            self.parser.feed(&String::from_utf8_lossy(p), &mut |_| vec![]);
        }
        self.rest = last;
    }

    /// A user message went into the pipe: the turn starts now.
    fn mark_sent(&mut self) {
        let st = &mut self.parser.state;
        st.busy = true;
        st.error = None;
        st.frozen_limit = None;
        st.paused = None;
        st.pausing = None;
        st.sent_at = now_ms();
        if st.since == 0 {
            st.since = now_ms();
        }
    }
}

/// Canonical signature of a limit for `limitDismissed`: error text when present (stable across restarts for relative
/// waits like "Resets in 32m41s"), else reset timestamp.
pub(crate) fn limit_dismiss_key(lim: &Value, err: Option<&str>) -> String {
    if let Some(e) = err.map(str::trim).filter(|e| !e.is_empty()) {
        format!("err:{e}")
    } else if let Some(r) = lim.get("resetsAt").and_then(Value::as_f64).filter(|r| r.is_finite() && *r > 0.0) {
        format!("at:{}", r.round() as i64)
    } else {
        "err:".into()
    }
}

/// True when a stored `limitDismissed` value matches the current limit (by error text or reset timestamp).
pub(crate) fn is_limit_dismissed(stored: Option<&str>, lim: &Value, err: Option<&str>) -> bool {
    let Some(stored) = stored else { return false };
    if stored == limit_dismiss_key(lim, err) {
        return true;
    }
    if let Some(r) = lim.get("resetsAt").and_then(Value::as_f64).filter(|r| r.is_finite() && *r > 0.0) {
        if stored == format!("at:{}", r.round() as i64) {
            return true;
        }
    }
    false
}

/// Computes the `limitDismissed` key for the current limit of `session` before its error/limit state is cleared.
pub(crate) fn current_limit_dismiss_key(hub: &Hub, g: &mut Inner, session: &str) -> String {
    let row_win = g.rows.get(session).map(|r| r.window.clone());
    let sf = row_win.as_deref().map(|w| g.status_file(session, w));
    let mut st = sf.as_deref().and_then(|sf| g.run_for(sf)).map(|r| r.parser.state.clone());
    let claude = row_win.as_deref().is_some_and(|w| kinds::is_claude(&hub.cfg.conf, w));
    let lim = st.as_mut().and_then(|st| {
        if claude {
            reader::limit_of(hub, g, row_win.as_deref().unwrap_or(""), st)
        } else {
            reader::other_limit(st)
        }
    });
    let err = st.as_ref().and_then(|s| s.error.as_deref());
    match lim {
        Some(l) => limit_dismiss_key(&l, err),
        None => format!("err:{}", err.map(str::trim).unwrap_or("")),
    }
}

pub(crate) fn limit_mode_of(durable: &Durable, name: &str) -> String {
    match durable.get("limitModes", name).and_then(Value::as_str) {
        Some(m @ ("auto" | "same" | "new")) => m.to_string(),
        _ => "auto".to_string(),
    }
}

/// The chat state of all sessions.
#[derive(Default)]
pub struct State {
    inner: Mutex<Option<Inner>>,
    chain: SendChain,
    /// Held while a run is opened ([sync_run]).
    opening: Mutex<()>,
    pub(crate) checkpoints: crate::checkpoints::State,
    started: std::sync::atomic::AtomicBool,
}

/// The locked chat state.
pub(crate) struct Guard<'a>(MutexGuard<'a, Option<Inner>>);

impl std::ops::Deref for Guard<'_> {
    type Target = Inner;
    fn deref(&self) -> &Inner {
        self.0.as_ref().unwrap()
    }
}

impl std::ops::DerefMut for Guard<'_> {
    fn deref_mut(&mut self) -> &mut Inner {
        self.0.as_mut().unwrap()
    }
}

/// The chat state, made on first use from the paths of the hub.
pub(crate) fn lock(hub: &Hub) -> Guard<'_> {
    let mut g: MutexGuard<'_, Option<Inner>> = hub.chat.inner.lock_ok();
    if g.is_none() {
        *g = Some(Inner::new(&hub.cfg.home, &hub.cfg.conf, &hub.cfg.status));
    }
    Guard(g)
}

pub use handle::*;
pub use lifecycle::*;
pub use send::*;
pub use uploads::*;
use slash::*;

pub use subagent::feed_items;
pub(crate) use attachments::{plain_text, window_key};

/// The ids of the delegates that the chat of `session` started, as its feed last read them: the `delegates` message of
/// the session shows only these. During a read it gives the ids of the read before. None when no feed follows the session.
pub fn delegate_ids(hub: &Hub, session: &str) -> Option<HashSet<String>> {
    lock(hub).feeds.get(session).map(|f| f.delegate_ids.clone())
}

/// Adds the context windows of known models that the usage reader does not have yet (see `reader::seed_windows`).
pub fn seed_windows(hub: &Hub, pairs: impl IntoIterator<Item = (String, f64)>) {
    reader::seed_windows(&hub.cfg.status, pairs);
}

/// A message of the app (a first message of a new chat, no cid) goes in the order of the session: after the sends before it.
pub async fn send_in_order(hub: &Arc<Hub>, session: &str, m: Value, reply: &Sender) -> std::result::Result<(), String> {
    let (job, _) = hub.chat.chain.send(session, None, {
        let (hub, s, tx) = (hub.clone(), session.to_string(), reply.clone());
        async move { send_message(hub, s, m, None, tx).await.map_err(|e| e.to_string()) }
    });
    job.await
}

/// The first message of a chat whose agent is not ready yet (a sign-in that takes long) waits in the queue. False: no such chat.
pub fn queue_first(hub: &Hub, session: &str, text: &str, files: &[Value]) -> bool {
    let mut g = lock(hub);
    if !g.rows.contains_key(session) {
        return false;
    }
    g.queue_seq += 1;
    let mut list = g.queues.get(session).cloned().unwrap_or_default();
    list.insert(0, json!({ "id": format!("q{}", g.queue_seq), "text": text, "files": files }));
    g.set_queue(session, list);
    g.tell_queue(session);
    true
}

/// Waits until the agent of `session` is ready for a message (at most `ms`). False: it never got ready. A chat-only window
/// is ready only when its input pipe is the new one: the window command removes the pipe of an earlier run with the same
/// name and makes it again, so a pipe older than `since` (ms) does not count.
pub async fn ready_soon(hub: &Arc<Hub>, session: &str, ms: u64, since: u64) -> bool {
    let end = now_ms() + ms;
    while now_ms() < end {
        if let Some(row) = hub.sessions().await.into_iter().find(|x| x["name"] == session) {
            let on = |k: &str| truthy(row.get(k));
            if on("ready") && !on("busy") && !on("login") {
                match headless_of(hub, session).await {
                    None => return true,
                    Some(sf) if sessionstate::pipe_fresh(&sf, since) => return true,
                    _ => {}
                }
            }
        }
        tokio::time::sleep(Duration::from_secs(1)).await;
    }
    false
}

/// Background jobs of chats (the queue drain, the watcher of chat-only streams, done alerts, limit waits). Started once.
pub async fn start(hub: Arc<Hub>) {
    if hub.chat.started.swap(true, std::sync::atomic::Ordering::SeqCst) {
        return;
    }
    tokio::spawn(crate::checkpoints::sweep(hub.clone()));
    let _ = crate::history::natives::CLAUDE_STEPS.set(subagent::claude_steps);
    watch::run(hub).await;
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::StatusCode;

    fn test_hub() -> Arc<Hub> {
        crate::Hub::for_test(&std::env::temp_dir().join("mttyd-test-hub"))
    }

    #[tokio::test]
    async fn a_command_name_with_a_capital_that_grows_in_lowercase_does_not_panic() {
        let hub = test_hub();
        let sf = std::env::temp_dir().join("mttyd-test-hub").join("x.claude.json");
        assert!(!try_local_command(&hub, "x", &sf, "/İtest").await.unwrap());
        assert!(!try_local_command(&hub, "x", &sf, "/İ").await.unwrap());
    }

    #[test]
    fn a_long_stream_comes_in_whole_after_a_restart_and_an_answered_request_does_not_ask_again() {
        let d = crate::settings::common::temp_dir("long-stream");
        let sf = d.join("s.claude.json");
        std::fs::write(side(&sf, "headless"), "{}").unwrap();
        let ok = json!({ "type": "result", "result": "x".repeat(1 << 20) }).to_string();
        let ask = |id: &str| json!({ "type": "control_request", "request_id": id, "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": {} } }).to_string();
        let start = json!({ "type": "stream_event", "event": { "type": "message_start" } }).to_string();
        std::fs::write(side(&sf, "stream"), [format!("{start}\n{ok}\n").repeat(6), format!("{start}\n{}\n{}\n", ask("r1"), ask("r2"))].concat()).unwrap();
        {
            let hub = Hub::for_test(&d);
            sync_run(&hub, &sf);
            lock(&hub).remember_answer(&sf, "r1");
        }
        let hub = Hub::for_test(&d);
        lock(&hub).durable.set("limitDismissed", "s", json!("at:5"));
        sync_run(&hub, &sf);
        let mut g = lock(&hub);
        g.clear_limit_on_ok_turn("s", &sf);
        assert!(g.durable.has("limitDismissed", "s"), "old turns are not new");
        let r = &g.runs[&sf];
        assert_eq!((r.parser.state.turns, r.offset), (6, std::fs::metadata(side(&sf, "stream")).unwrap().len()));
        assert_eq!(r.parser.state.pending.keys().collect::<Vec<_>>(), ["r2"]);
        drop(g);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[tokio::test]
    async fn a_limit_resend_that_fails_stays_in_the_queue() {
        let d = crate::settings::common::temp_dir("limit-unsent");
        let hub = Hub::for_test(&d);
        watch::resume_after_limit(hub.clone(), "gone".into(), false, "do it".into(), vec![]).await;
        let q = lock(&hub).queues["gone"].clone();
        assert_eq!((q[0]["text"].as_str(), truthy(q[0].get("failed"))), (Some("do it"), true));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[tokio::test]
    async fn a_queued_message_that_cannot_go_in_stays_and_can_go_again() {
        let d = crate::settings::common::temp_dir("queue-failed");
        let hub = Hub::for_test(&d);
        {
            let mut g = lock(&hub);
            g.remember_cid(Some("c1"), true);
            g.set_queue("gone", vec![json!({ "id": "q1", "text": "hi", "files": [], "cid": "c1" }), json!({ "id": "q2", "text": "two", "files": [] })]);
        }
        drain_queue(hub.clone(), "gone".into());
        for _ in 0..200 {
            if truthy(lock(&hub).queues["gone"][0].get("failed")) {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
        }
        // The file has it too: a restart does not lose it, and does not send it by itself.
        let (list, _) = sessionstate::queues_from_file(&read_json(&d.join("queue.json")));
        assert_eq!(list[0].1[0]["text"], "hi");
        assert!(!sessionstate::to_send(&list[0].1[0]) && sessionstate::to_send(&list[0].1[1]));
        let mut g = lock(&hub);
        assert!(!truthy(g.queues["gone"][0].get("sending")));
        assert_eq!(g.durable.get("sentCids", "c1"), None, "the same cid can go again");
        g.drop_failed("gone", "c1");
        assert_eq!(g.queues["gone"].len(), 1);
        drop(g);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn upload_refuses_base64_that_decodes_larger_than_the_cap_before_it_decodes() {
        let hub = test_hub();
        let big = "A".repeat(MAX_UPLOAD / 3 * 4 + 8);
        assert_eq!(upload(&hub, "x.bin", &big).unwrap_err().to_string(), "file too large");
    }

    #[tokio::test]
    async fn upload_http_streams_and_enforces_limit() {
        let hub = test_hub();
        let body = axum::body::Body::from(b"hello streaming world".to_vec());
        let resp = upload_http_with_limit(hub.clone(), "../../dir/my file!.bin", body, 64).await;
        assert_eq!(resp.status(), StatusCode::OK);
        let bytes = axum::body::to_bytes(resp.into_body(), 4096).await.unwrap();
        let v: Value = serde_json::from_slice(&bytes).unwrap();
        let path = PathBuf::from(v["path"].as_str().unwrap());
        assert!(path.file_name().unwrap().to_str().unwrap().ends_with("-my_file_.bin"));
        assert_eq!(std::fs::read(&path).unwrap(), b"hello streaming world");
        let _ = std::fs::remove_file(&path);

        let big = axum::body::Body::from(vec![b'x'; 100]);
        let resp = upload_http_with_limit(hub, "too-big.bin", big, 64).await;
        assert_eq!(resp.status(), StatusCode::PAYLOAD_TOO_LARGE);
        let bytes = axum::body::to_bytes(resp.into_body(), 4096).await.unwrap();
        let v: Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(v["error"], "file too large");
    }
}
