//! Chats: the `claude -p` stream-json driver (chat only), the bridges that speak the same stream (acp-bridge, pi-rpc-bridge),
//! the queue, permissions and prompts, the chat feed of each session, and messages to terminal windows.
//! Port of headless.js, fifo.js, permission.js, local-commands.js, chatfeed.js, transcript.js, text.js, tools.js,
//! attachments.js, sessionstate.js, notices.js, titles.js and the chat parts of server.js.
//! Owner: the chat worker. Contract: the functions below keep their signatures.

mod attachments;
mod feed;
mod fifo;
#[allow(dead_code)]
mod headless;
mod items;
mod kinds;
mod local_commands;
#[allow(dead_code)]
mod notices;
mod permission;
mod reader;
#[allow(dead_code)]
mod sessionstate;
mod subagent;
#[allow(dead_code)]
mod text;
#[allow(dead_code)]
mod titles;
#[allow(dead_code)]
pub(crate) mod tools;
#[allow(dead_code)]
mod transcript;
mod usage;
mod watch;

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
/// At most this much of a stream in one read: after a restart of mttyd the stream of a long chat is read from its start,
/// and one read of all of it held every client. The next reads go on.
const STREAM_CHUNK: u64 = 4 * 1024 * 1024;
const SENT_CIDS_MAX: usize = 500;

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
    /// lastSent, limitWaits, sentCids, firstMessages: they live on after a restart (session-state.json).
    pub durable: Durable,
    pub cids: CidMatcher,
    pub feeds: HashMap<String, Feed>,
    pub rows: HashMap<String, RowInfo>,
    /// The links that follow each session: the queue and the local replies go to them only.
    pub followers: HashMap<String, Vec<Sender>>,
    pub seen: HashMap<String, Seen>,
    pub missing: HashMap<String, u32>,
    pub drain_sent_at: HashMap<String, u64>,
    pub limit_declined: HashSet<String>,
    /// session -> the status file of the chat-only run whose error the resend of a limit wait clears.
    pub limit_clear: HashMap<String, PathBuf>,
    pub missed_alerts: Vec<(u64, Value)>,
    pub last_replies: HashMap<String, (String, u64)>,
    pub sent: attachments::SentStore,
    /// A kill and a start again with one name: a new chat (part of the key of the reader).
    pub spawns: HashMap<String, u64>,
    pub claude_version: Option<String>,
    /// The last plan limits seen for each Claude Code account (limitOf).
    pub seen_limits: HashMap<String, Value>,
    /// window -> (the signature of its status line limits, when they last changed): the poll wins only over an older sample.
    pub raw_limits: HashMap<String, (String, u64)>,
    pub live_titles: HashMap<String, (u64, String)>,
    /// The probed slash commands of Claude Code, by config folder and cwd.
    pub commands_cache: Map<String, Value>,
    pub probing: bool,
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
            limit_declined: HashSet::new(),
            limit_clear: HashMap::new(),
            missed_alerts: vec![],
            last_replies: HashMap::new(),
            sent: attachments::SentStore::new(home.join(".local").join("share").join("mtty").join("sent")),
            spawns: HashMap::new(),
            claude_version: None,
            seen_limits: HashMap::new(),
            raw_limits: HashMap::new(),
            live_titles: HashMap::new(),
            commands_cache: read_json(&conf.join("claude-commands.json")).as_object().cloned().unwrap_or_default(),
            probing: false,
        }
    }

    pub fn status_file(&self, session: &str, harness: &str) -> PathBuf {
        self.status.join(format!("{session}.{harness}.json"))
    }

    /// The chat-only run of status file `sf`, or None for a terminal window. The marker file (`.headless`) names such a window.
    pub fn run_for(&mut self, sf: &Path) -> Option<&mut Run> {
        let marker_path = side(sf, "headless");
        // A new window with the name of an ended one writes a new marker: its run starts again from nothing.
        let mark = marker_id(&marker_path);
        if self.runs.get(sf).is_some_and(|r| Some(r.mark) != mark) {
            self.runs.remove(sf);
        }
        if !self.runs.contains_key(sf) {
            let mark = mark?;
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
            self.runs.insert(sf.to_path_buf(), Run { sf: sf.to_path_buf(), parser, offset: 0, rest: vec![], pipe: Default::default(), mark });
        }
        let run = self.runs.get_mut(sf)?;
        run.sync();
        Some(run)
    }

    pub fn last_sent(&self, session: &str) -> String {
        self.durable.get("lastSent", session).and_then(Value::as_str).unwrap_or("").to_string()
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
        self.limit_declined.remove(name);
        self.limit_clear.remove(name);
        self.last_replies.remove(name);
        self.seen.remove(name);
        self.save_queues();
        let pre = format!("{name}.");
        self.runs.retain(|sf, _| !sf.file_name().is_some_and(|f| f.to_string_lossy().starts_with(&pre)));
    }

    /// A new session started with this name, or the old one was killed: the reader treats it as a new chat.
    pub fn respawned(&mut self, name: &str) {
        *self.spawns.entry(name.to_string()).or_default() += 1;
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

/// Reads the new part of the stream of the run of `sf` with no chat lock held, then gives it to the run. A run that changed
/// in the meantime (another read, a new window) keeps its state: the stale bytes go. The run itself comes from
/// `Inner::run_for`, which then only checks the size.
fn sync_run(hub: &Hub, sf: &Path) {
    let snap = lock(hub).runs.get(sf).map(|r| (r.mark, r.offset));
    let Some((mark, offset)) = snap else { return };
    if marker_id(&side(sf, "headless")) != Some(mark) {
        return; // a new window: run_for starts its run again
    }
    let Some((size, buf)) = read_stream(&side(sf, "stream"), offset) else { return };
    let mut g = lock(hub);
    if let Some(r) = g.runs.get_mut(sf).filter(|r| r.mark == mark && r.offset == offset) {
        r.apply(offset, size, buf);
    }
}

impl Run {
    /// Reads what the process has written since the last call and updates its state.
    fn sync(&mut self) {
        let offset = self.offset;
        if let Some((size, buf)) = read_stream(&side(&self.sf, "stream"), offset) {
            self.apply(offset, size, buf);
        }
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
        st.sent_at = now_ms();
        if st.since == 0 {
            st.since = now_ms();
        }
    }
}

/// The chat state of all sessions.
#[derive(Default)]
pub struct State {
    inner: Mutex<Option<Inner>>,
    chain: SendChain,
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
    let mut g: MutexGuard<'_, Option<Inner>> = hub.chat.inner.lock().unwrap_or_else(|e| e.into_inner());
    if g.is_none() {
        *g = Some(Inner::new(&hub.cfg.home, &hub.cfg.conf, &hub.cfg.status));
    }
    Guard(g)
}

/// The window and the folder of a live session, from the host list.
async fn window_of(hub: &Arc<Hub>, session: &str) -> Option<(String, String)> {
    let list = hub.host_sessions().await;
    let x = list.iter().find(|x| x.get("id").and_then(Value::as_str) == Some(session))?;
    let names = crate::harness::list(&hub.cfg.conf);
    let win = s(x, "name").to_string();
    let window = if names.contains(&win) { win } else { "shell".into() };
    let cwd = Some(s(x, "cwd").to_string()).filter(|c| !c.is_empty()).unwrap_or_else(|| hub.cfg.home.display().to_string());
    Some((window, cwd))
}

/// The status file of the chat-only run of a session, or None for a terminal window or no session.
async fn headless_of(hub: &Arc<Hub>, session: &str) -> Option<PathBuf> {
    let (window, _) = window_of(hub, session).await?;
    if !kinds::headless_capable(&hub.cfg.conf, &window) {
        return None;
    }
    let sf = hub.cfg.status.join(format!("{session}.{window}.json"));
    sync_run(hub, &sf);
    lock(hub).run_for(&sf).map(|r| r.sf.clone())
}

fn pipe_of(hub: &Hub, sf: &Path) -> Option<Arc<tokio::sync::Mutex<fifo::Pipe>>> {
    lock(hub).runs.get(sf).map(|r| r.pipe.clone())
}

/// Writes one JSON line into the input pipe of a chat-only run: never into a pipe with no reader or an old FIFO.
async fn headless_write(hub: &Hub, sf: &Path, message: &Value) -> Result<()> {
    let pipe = pipe_of(hub, sf).ok_or_else(|| anyhow!(fifo::GONE))?;
    let mut p = pipe.lock().await;
    p.write(sf, json_line(message).as_bytes(), Duration::from_secs(30)).await
}

/// Waits up to 10 s until the pipe has a reader (the window can start after the message). False: no reader came.
async fn pipe_ready(hub: &Hub, sf: &Path) -> bool {
    let Some(pipe) = pipe_of(hub, sf) else { return false };
    let end = now_ms() + 10_000;
    loop {
        if pipe.lock().await.ready(sf) {
            return true;
        }
        if now_ms() >= end {
            return false;
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
}

fn mark_sent(hub: &Hub, sf: &Path, session: &str, text: &str) {
    let mut g = lock(hub);
    if let Some(r) = g.runs.get_mut(sf) {
        r.mark_sent();
    }
    g.durable.set("lastSent", session, json!(text));
}

/// Types text into a terminal window as one bracketed paste: its line breaks do not send it. A key right after the paste
/// must come in a later read: OpenCode took an Enter in the same read as part of the paste.
async fn paste_text(hub: &Arc<Hub>, session: &str, text: &str) -> Result<()> {
    hub.host().await?.write(session, format!("\x1b[200~{text}\x1b[201~").as_bytes()).await?;
    tokio::time::sleep(Duration::from_millis(60)).await;
    Ok(())
}

/// Sends a message to a session. A shell gets the text and a Return; a chat-only agent a user message on its pipe (or a
/// local answer for a slash command it cannot run); an agent in a terminal a bracketed paste and a Return.
pub async fn send(hub: &Arc<Hub>, session: &str, text: &str) -> Result<()> {
    send_text(hub, session, text, None).await
}

async fn send_text(hub: &Arc<Hub>, session: &str, text: &str, uuid: Option<&str>) -> Result<()> {
    let Some((window, _)) = window_of(hub, session).await else { bail!("can't find session: {session}") };
    // A shell has no paste box: the text and a Return go as typed.
    if window == "shell" {
        hub.host().await?.write(session, format!("{text}\r").as_bytes()).await?;
        lock(hub).durable.set("lastSent", session, json!(text));
        return Ok(());
    }
    if let Some(sf) = headless_of(hub, session).await {
        if try_local_command(hub, session, &sf, text).await? || try_bridge_slash(hub, session, &sf, text).await? {
            return Ok(());
        }
        // Busy only after a good write: a write that fails leaves no turn that waits for ever.
        if !pipe_ready(hub, &sf).await {
            bail!(fifo::GONE);
        }
        headless_write(hub, &sf, &user_message(text, &[], uuid)).await?;
        mark_sent(hub, &sf, session, text);
        return Ok(());
    }
    // An empty text (an image with no words) has no paste: only the Return goes.
    if !text.is_empty() {
        paste_text(hub, session, text).await?;
    }
    hub.host().await?.write(session, b"\r").await?;
    lock(hub).durable.set("lastSent", session, json!(text));
    Ok(())
}

/// The bridge slash commands of a chat-only ACP window (/model, /new, /status, /add-dir, /help): the bridge runs them (a
/// `slash` control request). Any other slash command goes to the agent as text: ACP agents run their own commands.
async fn try_bridge_slash(hub: &Arc<Hub>, session: &str, sf: &Path, text: &str) -> Result<bool> {
    let t = text.trim();
    let Some(rest) = t.strip_prefix('/') else { return Ok(false) };
    let (name, args) = rest.split_once(char::is_whitespace).unwrap_or((rest, ""));
    if name.is_empty() || !name.chars().all(|c| c.is_alphanumeric() || c == '_' || c == '-') {
        return Ok(false);
    }
    let Some((window, _)) = window_of(hub, session).await else { return Ok(false) };
    let name = name.to_lowercase();
    if !kinds::is_acp(&kinds::kind_of(&hub.cfg.conf, &window)) || !crate::acp_bridge::SLASH.iter().any(|(n, _)| *n == name) {
        return Ok(false);
    }
    headless_write(hub, sf, &control_request(&format!("slash-{}", now_ms()), json!({ "subtype": "slash", "command": name, "args": args.trim() }))).await?;
    Ok(true)
}

/// Sends a local reply (a user item and a text item) to the links of a session. It is not in the transcript, so a reload
/// of the chat drops it.
fn local_reply(hub: &Hub, session: &str, text: &str, reply: &str) {
    let stamp = now_ms();
    let m = json!({ "t": "chat", "session": session, "items": [{ "id": format!("local-{stamp}-u"), "kind": "user", "text": text.trim() }, { "id": format!("local-{stamp}"), "kind": "text", "text": reply }] });
    lock(hub).to_session(session, &m);
}

/// A slash command that `claude -p` does not run ("isn't available in this environment") gets its answer here.
async fn try_local_command(hub: &Arc<Hub>, session: &str, sf: &Path, text: &str) -> Result<bool> {
    let t = text.trim();
    let Some(rest) = t.strip_prefix('/') else { return Ok(false) };
    // The length of the name in the typed text: a lowercase letter can have more bytes than its capital ("İ").
    let raw_len = rest.char_indices().take_while(|(_, c)| c.is_alphanumeric() || *c == '_' || *c == ':' || *c == '-').map(|(i, c)| i + c.len_utf8()).last().unwrap_or(0);
    let name = rest[..raw_len].to_lowercase();
    if name.is_empty() || !rest[raw_len..].chars().next().is_none_or(char::is_whitespace) || !local_commands::local_commands().contains(&name.as_str()) {
        return Ok(false);
    }
    let Some((window, cwd)) = window_of(hub, session).await else { return Ok(false) };
    let conf = hub.cfg.conf.clone();
    if !kinds::is_claude(&conf, &window) {
        return Ok(false);
    }
    // `claude -p` has no sign-in: /login opens the sign-in of the account in a terminal window of its own.
    if name == "login" {
        let (hub, session, win, text) = (hub.clone(), session.to_string(), window.clone(), text.to_string());
        tokio::spawn(async move {
            match crate::agents::agent_login_start(&hub, &win, None, None).await {
                Ok(s) => local_reply(&hub, &session, &text, &format!("The sign-in runs in the terminal window {s}.")),
                Err(e) => eprintln!("mttyd: login {session}: {e}"),
            }
        });
        return Ok(true);
    }
    let config_dir = kinds::config_dir(&hub.cfg.home, &conf, &window);
    let version = {
        let v = lock(hub).claude_version.clone();
        match v {
            Some(v) => v,
            None => {
                let out = tokio::process::Command::new("claude").arg("--version").output().await.map(|o| String::from_utf8_lossy(&o.stdout).trim().split_whitespace().next().unwrap_or("").to_string()).unwrap_or_default();
                lock(hub).claude_version = Some(out.clone());
                out
            }
        }
    };
    let state = {
        let mut g = lock(hub);
        let Some(r) = g.run_for(sf) else { return Ok(false) };
        r.parser.state.clone()
    };
    let id = state.session_id.clone().or_else(|| read_json(&side(sf, "headless")).get("sessionId").and_then(Value::as_str).map(str::to_string));
    let transcript = id.map(|id| config_dir.join("projects").join(kinds::slug(&cwd)).join(format!("{id}.jsonl"))).filter(|p| p.exists());
    let mut images = items::Images::new();
    let chat: Vec<Value> = transcript.as_ref().and_then(|p| std::fs::read_to_string(p).ok()).map(|t| t.split('\n').filter(|l| !l.is_empty()).flat_map(|l| items::chat_items(l, &mut images, false)).collect()).unwrap_or_default();
    let cmds = commands_of(hub, Some(&cwd), &window, true, &state.commands).into_iter().map(|c| (s(&c, "name").to_string(), s(&c, "description").to_string())).collect();
    let ctx = local_commands::Ctx { cwd: PathBuf::from(&cwd), config_dir, version, state: &state, commands: cmds, items: chat, transcript };
    let Some(answer) = local_commands::local_command(text, &ctx).await else { return Ok(false) };
    if answer.plan {
        set_mode(hub, session, "plan").await?;
    }
    local_reply(hub, session, text, &answer.text);
    Ok(true)
}

/// The permission mode of a chat-only window: a control request of its process.
async fn set_mode(hub: &Arc<Hub>, session: &str, mode: &str) -> Result<()> {
    if !PERMISSION_MODES.contains(&mode) {
        bail!("unknown permission mode: {mode}");
    }
    let Some(sf) = headless_of(hub, session).await else { bail!("Change the mode in the terminal of the agent") };
    let sdk = if mode == "manual" { "default" } else { mode };
    headless_write(hub, &sf, &control_request(&format!("mode-{}", now_ms()), json!({ "subtype": "set_permission_mode", "mode": sdk }))).await?;
    if let Some(r) = lock(hub).runs.get_mut(&sf) {
        r.parser.state.permission_mode = Some(sdk.into());
    }
    Ok(())
}

/// The same chat on another Claude Code account (the command of that account comes from the agents module). Chat only, and
/// only between turns: the process of the window is replaced.
async fn switch_account(hub: &Arc<Hub>, session: &str, to: &str) -> Result<()> {
    let conf = &hub.cfg.conf;
    let Some((win, cwd)) = window_of(hub, session).await else { bail!("can't find session: {session}") };
    if !kinds::is_claude(conf, &win) || !kinds::is_claude(conf, to) || crate::harness::command_of(conf, to).is_none() {
        bail!("Only Claude Code accounts can switch");
    }
    if win == to {
        return Ok(());
    }
    if crate::agents::refuse_outside(&hub.cfg, session, &win)?.is_some() {
        bail!("Send a message first: it takes the chat over from the program that ended");
    }
    // The limit card of a chat-only window offers the switch: a terminal window is a plain terminal.
    let Some(sf) = headless_of(hub, session).await else { bail!("Only a chat-only window can switch its account") };
    let st = {
        let mut g = lock(hub);
        let Some(r) = g.run_for(&sf) else { bail!("Only a chat-only window can switch its account") };
        let st = &r.parser.state;
        if st.busy || !st.pending.is_empty() {
            bail!("Wait until the agent has finished its answer");
        }
        st.clone()
    };
    let id = st.session_id.clone().or_else(|| read_json(&side(&sf, "headless")).get("sessionId").and_then(Value::as_str).map(str::to_string));
    let mode = st.permission_mode.as_deref().and_then(hl_mode).map(str::to_string);
    crate::agents::switch_account(hub, session, &win, to, &cwd, crate::agents::Switch { id, model: st.model.clone(), effort: st.effort.clone(), mode }).await?;
    // The old window has its run no more.
    lock(hub).runs.remove(&sf);
    Ok(())
}

/// The base64 of a file, or an error.
fn b64(bytes: &[u8]) -> String {
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

/// Sends a message with files. An image gets a copy that stays and a record of the message, so the chat shows it for
/// every agent. Chat only: a content block with the bytes (claude -p) or with the path (the bridges). A terminal: an image
/// path pasted alone (Claude Code, Codex and OpenCode take it as an image) or an @path word. Other files are @path words.
async fn send_with_files(hub: &Arc<Hub>, session: &str, text: &str, files: &[String], uuid: Option<&str>) -> Result<()> {
    let Some((window, cwd)) = window_of(hub, session).await else { bail!("The chat is closed.") };
    let conf = hub.cfg.conf.clone();
    let kind = kinds::kind_of(&conf, &window);
    let hl = headless_of(hub, session).await;
    if let Some(sf) = &hl {
        if files.is_empty() && (try_local_command(hub, session, sf, text).await? || try_bridge_slash(hub, session, sf, text).await?) {
            return Ok(());
        }
    }
    // The file mentions go after the text: the bubble shows the message first and its files under it.
    let mut images: Vec<(String, String)> = vec![];
    let mut names: Vec<String> = vec![];
    let sent_dir = lock(hub).sent.dir();
    for f in files {
        let abs = Path::new(&cwd).join(f);
        let mime = abs.extension().and_then(|e| attachments::image_mime(&e.to_string_lossy()));
        let small = std::fs::metadata(&abs).is_ok_and(|m| m.is_file() && m.len() <= MAX_IMAGE);
        match (mime, small) {
            (Some(mime), true) => match attachments::SentStore::keep(&sent_dir, &abs) {
                Ok(p) => images.push((p.display().to_string(), mime.to_string())),
                Err(_) => names.push(format!("@{f}")),
            },
            _ => names.push(format!("@{f}")),
        }
    }
    // The record goes in before the write: the reader can see the user line of the agent at once, and the record gives it
    // its images. A write that fails takes the record back, so no later message gets these images.
    let record = {
        let mut g = lock(hub);
        let chat = g.rows.get(session).map(|r| attachments::window_key(session, &window, r.created, g.spawns.get(session).copied().unwrap_or(0))).unwrap_or_default();
        g.sent.record(&cwd, &chat, text, images.iter().map(|(p, _)| p.clone()).collect())
    };
    let r = send_with_images(hub, session, hl, &kind, text, images, names, uuid).await;
    if let (Err(_), Some(id)) = (&r, &record) {
        lock(hub).sent.forget(id);
    }
    r
}

#[allow(clippy::too_many_arguments)]
async fn send_with_images(hub: &Arc<Hub>, session: &str, hl: Option<PathBuf>, kind: &str, text: &str, images: Vec<(String, String)>, mut names: Vec<String>, uuid: Option<&str>) -> Result<()> {
    let joined = |names: &[String]| std::iter::once(text.to_string()).chain(names.iter().cloned()).filter(|x| !x.trim().is_empty()).collect::<Vec<_>>().join(" ");
    if let Some(sf) = hl {
        let how = kinds::attach_chat(kind);
        let blocks: Vec<headless::Image> = match how.as_deref() {
            Some("base64") => images.iter().filter_map(|(p, m)| std::fs::read(p).ok().map(|b| headless::Image { mime: m.clone(), data: Some(b64(&b)), path: None })).collect(),
            Some("path") => images.iter().map(|(p, m)| headless::Image { mime: m.clone(), data: None, path: Some(p.clone()) }).collect(),
            _ => {
                names.extend(images.iter().map(|(p, _)| format!("@{p}")));
                vec![]
            }
        };
        if !pipe_ready(hub, &sf).await {
            bail!(fifo::GONE);
        }
        headless_write(hub, &sf, &user_message(&joined(&names), &blocks, uuid)).await?;
        mark_sent(hub, &sf, session, text);
        return Ok(());
    }
    // A terminal: Claude Code takes a pasted image path; Codex, OpenCode and the rest take @path words.
    let paste = matches!(kind, "claude" | "codex" | "opencode");
    for (p, _) in &images {
        if paste {
            paste_text(hub, session, p).await?;
            tokio::time::sleep(Duration::from_millis(400)).await; // the agent reads the file and shows [Image #n]
        } else {
            names.push(format!("@{p}"));
        }
    }
    send_text(hub, session, &joined(&names), None).await
}

/// A queued message keeps its files: they go with it as the agent's own input, not as @path words.
async fn send_queued(hub: &Arc<Hub>, session: &str, x: &Value) -> Result<()> {
    let text = s(x, "text").to_string();
    let files: Vec<String> = x.get("files").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).map(str::to_string).collect();
    if files.is_empty() { send_text(hub, session, &text, None).await } else { send_with_files(hub, session, &text, &files, None).await }
}

/// A message of the app for session `s`: typed into the window, or kept in the queue while the agent works. The answer
/// "sent" goes to the app after the message is in the window or in a queue. An error goes up to the caller.
async fn send_message(hub: Arc<Hub>, session: String, m: Value, cid: Option<String>, reply: Sender) -> Result<()> {
    let text = match m.get("text") {
        Some(Value::String(t)) => t.clone(),
        Some(Value::Null) | None => String::new(),
        Some(x) => x.to_string(),
    };
    let files: Vec<String> = m.get("files").and_then(Value::as_array).into_iter().flatten().map(|f| f.as_str().map(str::to_string).unwrap_or_else(|| f.to_string())).collect();
    let done = |queued: bool| {
        lock(&hub).remember_cid(cid.as_deref(), queued);
        if let Some(c) = &cid {
            crate::send_json(&reply, json!({ "t": "sent", "session": session, "cid": c, "queued": queued }));
        }
    };
    // A retry of a cid whose first send ended after the check of the handler: the chain runs it after the first one, which
    // recorded the cid. It gets the same answer and is not typed again.
    if let Some(c) = &cid {
        let known = lock(&hub).durable.get("sentCids", c).cloned();
        if let Some(q) = known {
            crate::send_json(&reply, json!({ "t": "sent", "session": session, "cid": c, "queued": q }));
            return Ok(());
        }
    }
    if text.trim().is_empty() && files.is_empty() {
        done(false);
        return Ok(());
    }
    {
        let mut g = lock(&hub);
        if g.durable.get("firstMessages", &session).and_then(Value::as_str) == Some("") && !text.trim().is_empty() {
            g.durable.set("firstMessages", &session, json!(text));
        }
    }
    let Some((window, _)) = window_of(&hub, &session).await else { bail!("The chat is closed.") };
    // A followed outside chat: read only while the other process runs, then the first message takes it over.
    let outside = crate::agents::refuse_outside(&hub.cfg, &session, &window)?;
    if let Some(marker) = &outside {
        crate::agents::take_over(&hub, &session, &window, marker).await?;
    }
    let hl = headless_of(&hub, &session).await;
    // A takeover that went to a terminal (the account of Claude Code has no login): the agent starts on its own screen, so the
    // message goes there by hand.
    if outside.is_some() && hl.is_none() {
        bail!("The chat goes on in its terminal now: type the message there.");
    }
    // A terminal window: the text goes in as typed. The agent on its screen keeps its own queue.
    let Some(sf) = hl else {
        if files.is_empty() { send_text(&hub, &session, &text, None).await? } else { send_with_files(&hub, &session, &text, &files, None).await? }
        done(false);
        return Ok(());
    };
    let conf = hub.cfg.conf.clone();
    let claude = kinds::is_claude(&conf, &window);
    // Claude Code has a queue of its own: a message during a turn goes in at once. Claude Code reads it at its next step;
    // the transcript then has a "queued_command". An ACP agent that steers takes it into the turn.
    let steer = claude || kinds::steers(&kinds::kind_of(&conf, &window));
    let (busy, queued) = {
        let mut g = lock(&hub);
        let busy = g.runs.get(&sf).is_some_and(|r| r.parser.state.busy);
        g.queue_seq += 1;
        let mut q = json!({ "id": format!("q{}", g.queue_seq), "text": text, "files": files });
        if let Some(c) = &cid {
            q["cid"] = json!(c);
        }
        if !steer && busy {
            let mut list = g.queues.get(&session).cloned().unwrap_or_default();
            list.push(q.clone());
            g.set_queue(&session, list);
            g.tell_queue(&session);
        }
        (busy, q)
    };
    if !steer && busy {
        done(true);
        return Ok(());
    }
    // The message of Claude Code has a uuid, so the chip can withdraw it with cancel_async_message and the stream says when
    // it starts.
    let uuid = claude.then(crate::agents::uuid);
    lock(&hub).cids.sent(&session, cid.as_deref(), &text);
    if files.is_empty() { send_text(&hub, &session, &text, uuid.as_deref()).await? } else { send_with_files(&hub, &session, &text, &files, uuid.as_deref()).await? }
    // Claude Code queues it: a chip shows it until Claude Code takes it, and the chip can take it back.
    if claude && busy {
        let mut g = lock(&hub);
        let mut q = queued;
        q["claude"] = json!(true);
        q["uuid"] = json!(uuid);
        let mut list = g.queues.get(&session).cloned().unwrap_or_default();
        list.push(q);
        g.set_queue(&session, list);
        g.tell_queue(&session);
    }
    done(claude && busy);
    Ok(())
}

/// Sends the next queued message of a session that stopped working. The message stays in the queue file (marked
/// "sending") until the write is done: a kill of mttyd during a long write does not lose it. The mark goes on at once (the
/// next look does not pick it again); the write goes through the send chain of the session, after the sends before it.
fn drain_queue(hub: Arc<Hub>, session: String) {
    let next = {
        let mut g = lock(&hub);
        let Some(q) = g.queues.get_mut(&session) else { return };
        let Some(x) = q.iter_mut().find(|x| !truthy(x.get("claude")) && !truthy(x.get("sending"))) else { return }; // Claude Code sends its own queue
        x["sending"] = json!(true);
        let next = x.clone();
        g.drain_sent_at.insert(session.clone(), now_ms());
        g.tell_queue(&session);
        g.cids.sent(&session, next.get("cid").and_then(Value::as_str), s(&next, "text"));
        next
    };
    let (job, _) = hub.chat.chain.send(&session, None, {
        let (hub, session) = (hub.clone(), session.clone());
        async move {
            // A queued message that cannot go in is not lost in silence: its bubble turns red.
            if let Err(e) = send_queued(&hub, &session, &next).await {
                eprintln!("mttyd: queued send failed: {e}");
                if let Some(c) = next.get("cid") {
                    lock(&hub).to_session(&session, &json!({ "t": "send-failed", "session": session, "cid": c, "error": e.to_string() }));
                }
            }
            let mut g = lock(&hub);
            let rest: Vec<Value> = g.queues.get(&session).cloned().unwrap_or_default().into_iter().filter(|x| x.get("id") != next.get("id")).collect();
            g.set_queue(&session, rest);
            g.tell_queue(&session);
            Ok(())
        }
    });
    drop(job); // the chain runs the job by itself
}

/// Sends a text of mttyd (the resend of a limit wait, the retry of an account switch) in the order of the session: after
/// the sends before it, never inside one (a terminal paste and its Return are two writes).
async fn send_chained(hub: &Arc<Hub>, session: &str, text: &str) -> Result<()> {
    let (job, _) = hub.chat.chain.send(session, None, {
        let (hub, s, t) = (hub.clone(), session.to_string(), text.to_string());
        async move { send_text(&hub, &s, &t, None).await.map_err(|e| e.to_string()) }
    });
    job.await.map_err(|e| anyhow!(e))
}

/// The queue chips of a chat-only Claude Code window go when the stream says that Claude Code took a queued message
/// (started) or dropped it (cancelled). A message from the queue file whose uuid the stream does not know belongs to an
/// earlier run.
fn claude_queue_check(g: &mut Inner, session: &str, sf: Option<&Path>) {
    let Some(q) = g.queues.get(session).cloned() else { return };
    if !q.iter().any(|x| truthy(x.get("claude"))) {
        return;
    }
    let cmd = sf.and_then(|sf| g.runs.get(sf)).map(|r| r.parser.state.cmd.clone());
    let gone = |x: &Value| {
        if !truthy(x.get("claude")) {
            return false;
        }
        let Some(cmd) = &cmd else { return true };
        let Some(u) = x.get("uuid").and_then(Value::as_str) else { return true };
        matches!(cmd.get(u).map(String::as_str), Some("started" | "completed" | "cancelled")) || (truthy(x.get("restored")) && !cmd.contains_key(u))
    };
    let left: Vec<Value> = q.iter().filter(|x| !gone(x)).cloned().collect();
    if left.len() != q.len() {
        g.set_queue(session, left);
        g.tell_queue(session);
    }
}

/// The card of the permission request that a chat-only process asks the app (`can_use_tool`), with its request id, tool
/// and input. A terminal window asks in its own terminal.
fn pending_permission(g: &mut Inner, sf: &Path) -> Option<(headless::Pending, permission::Card)> {
    let r = g.run_for(sf)?;
    let p = r.parser.state.pending.values().next()?.clone();
    let card = permission::permission_card(&p.tool, &p.input, &p.suggestions);
    Some((p, card))
}

/// Answers the permission request or the question form of a chat-only window: option `index` of its card, or the
/// `answers` of the form.
async fn answer(hub: &Arc<Hub>, session: &str, index: Option<usize>, answers: Option<&Value>) -> Result<()> {
    let Some((window, _)) = window_of(hub, session).await else { bail!("no question in this chat") };
    let (sf, p, out) = {
        let mut g = lock(hub);
        let sf = g.status_file(session, &window);
        let perm = if kinds::headless_capable(&hub.cfg.conf, &window) { pending_permission(&mut g, &sf) } else { None };
        let Some((p, card)) = perm else { bail!("no question in this chat") };
        let out = if p.tool == "AskUserQuestion" {
            match answers.filter(|a| a.is_object()) {
                Some(a) => {
                    let mut input = p.input.clone();
                    input["answers"] = a.clone();
                    json!({ "behavior": "allow", "updatedInput": input })
                }
                None => json!({ "behavior": "deny", "message": "The user closed the questions without an answer" }),
            }
        } else {
            let Some(choice) = index.and_then(|i| card.choices.get(i)) else { bail!("no such option") };
            let mut a = choice.answer.clone();
            if a["behavior"] == "allow" {
                a["updatedInput"] = p.input.clone();
            }
            a
        };
        if let Some(r) = g.runs.get_mut(&sf) {
            r.parser.state.pending.shift_remove(&p.id);
        }
        (sf, p, out)
    };
    headless_write(hub, &sf, &permission_answer(&p.id, &out)).await
}

/// The slash commands for the chat box hints: the Claude Code built-ins, then skills and command files.
const BUILTIN: &[(&str, &str)] = &[
    ("clear", "Start a new conversation"), ("compact", "Summarise the conversation to free context"), ("context", "Show the context use"), ("model", "Change the model"),
    ("effort", "Change the effort level"), ("usage", "Show the plan usage limits"), ("cost", "Show the cost of this session"), ("resume", "Open an earlier conversation"),
    ("rewind", "Go back to an earlier point"), ("init", "Write a CLAUDE.md for this project"), ("review", "Review a pull request"), ("memory", "Edit the memory files"),
    ("config", "Open the settings"), ("status", "Show the version, model and account"), ("agents", "Manage subagents"), ("mcp", "Manage MCP servers"),
    ("permissions", "Manage tool permissions"), ("hooks", "Manage hooks"), ("export", "Export the conversation"), ("add-dir", "Add a working folder"),
    ("doctor", "Check the installation"), ("login", "Sign in"), ("logout", "Sign out"), ("help", "Show help"), ("exit", "Quit Claude Code"), ("quit", "Quit Claude Code"),
    ("fast", "Turn fast mode on or off"), ("plan", "Enter plan mode"), ("theme", "Change the theme"), ("diff", "Show the changes of this session"),
    ("copy", "Copy the last reply"), ("branch", "Branch the conversation"), ("btw", "Ask a side question"), ("rename", "Rename the conversation"),
    ("recap", "Recap the conversation"), ("tasks", "Show the background tasks"), ("skills", "List the skills"), ("plugin", "Manage plugins"),
    ("output-style", "Change the output style"), ("color", "Set the prompt bar color"), ("ide", "Connect to an IDE"), ("terminal-setup", "Set up the terminal keys"),
    ("feedback", "Send feedback"), ("upgrade", "Upgrade the plan"), ("security-review", "Review the changes for security problems"),
    ("ultrareview", "Review the branch in the cloud"), ("remote-control", "Control this session from another device"),
];

/// A chat-only bridge window: the commands of its bridge, then the skills and commands that the bridge read from the agent.
fn bridge_commands(own: &[(&str, &str)], from_agent: &[Value]) -> Vec<Value> {
    let mut out: Vec<Value> = own.iter().map(|(n, d)| json!({ "name": n, "description": d })).collect();
    let mut seen: HashSet<String> = own.iter().map(|(n, _)| n.to_string()).collect();
    for c in from_agent {
        let name = c.as_str().map(str::to_string).unwrap_or_else(|| s(c, "name").to_string());
        if name.is_empty() || !seen.insert(name.clone()) {
            continue;
        }
        let d = if c.is_string() { String::new() } else { text::head(&s(c, "description").split_whitespace().collect::<Vec<_>>().join(" "), 160).to_string() };
        out.push(json!({ "name": name, "description": d }));
    }
    out
}

/// The slash commands of the window in front. A shell and a terminal window have none (the terminal shows its own).
fn commands_of(hub: &Arc<Hub>, cwd: Option<&str>, window: &str, headless: bool, from_agent: &[Value]) -> Vec<Value> {
    let conf = &hub.cfg.conf;
    let kind = kinds::kind_of(conf, window);
    if kinds::is_claude(conf, window) {
        return claude_slash_commands(hub, cwd, window);
    }
    if !headless {
        return vec![];
    }
    if kinds::is_acp(&kind) {
        return bridge_commands(crate::acp_bridge::SLASH, from_agent);
    }
    if kind == "pi" {
        return bridge_commands(&[], from_agent);
    }
    vec![]
}

/// The slash commands of a Claude Code window: the probe, the skills and the command files.
fn claude_slash_commands(hub: &Arc<Hub>, cwd: Option<&str>, harness: &str) -> Vec<Value> {
    let home = &hub.cfg.home;
    let config_dir = kinds::config_dir(home, &hub.cfg.conf, harness);
    let key = format!("{}\n{}", config_dir.display(), cwd.unwrap_or(""));
    probe_claude_commands(hub, &key, &config_dir, cwd);
    // The names come from Claude Code itself (a probe, cached). The descriptions come from our list and the skill files.
    let mut known: IndexMap<String, String> = BUILTIN.iter().map(|(n, d)| (n.to_string(), d.to_string())).collect();
    let mut dirs = vec![config_dir.clone(), home.join(".claude")];
    if let Some(c) = cwd {
        dirs.push(Path::new(c).join(".claude"));
    }
    for d in dirs {
        for name in crate::util::safe_list(&d.join("skills")) {
            let f = d.join("skills").join(&name).join("SKILL.md");
            if f.exists() {
                known.insert(name, local_commands::frontmatter(&f, "description"));
            }
        }
        for f in crate::util::safe_list(&d.join("commands")).into_iter().filter(|f| f.ends_with(".md")) {
            let desc = local_commands::frontmatter(&d.join("commands").join(&f), "description");
            known.insert(f[..f.len() - 3].to_string(), desc);
        }
    }
    // The probe is cached for 12 h: a skill or a command file added since then is not in it. The files on disk join the probed names.
    let probed: Option<Vec<String>> = lock(hub).commands_cache.get(&key).and_then(|v| v.get("names")).and_then(Value::as_array).map(|a| a.iter().filter_map(Value::as_str).map(str::to_string).collect());
    let names: Vec<String> = match probed {
        Some(p) => {
            let mut all: IndexMap<String, ()> = p.into_iter().map(|n| (n, ())).collect();
            for k in known.keys().filter(|k| !BUILTIN.iter().any(|(b, _)| b == k)) {
                all.insert(k.clone(), ());
            }
            all.into_keys().collect()
        }
        None => known.keys().cloned().collect(),
    };
    names.into_iter().map(|n| json!({ "description": known.get(&n).cloned().unwrap_or_default(), "name": n })).collect()
}

/// Claude Code names its own slash commands (built-ins, skills, plugins) in the init line of a `claude -p` stream. A probe
/// runs one at most every 12 h for each config folder and folder; it saves no session.
fn probe_claude_commands(hub: &Arc<Hub>, key: &str, config_dir: &Path, cwd: Option<&str>) {
    {
        let mut g = lock(hub);
        let fresh = g.commands_cache.get(key).and_then(|v| v.get("at")).and_then(Value::as_u64).is_some_and(|at| now_ms() - at < 12 * 3_600_000);
        if g.probing || fresh {
            return;
        }
        g.probing = true;
    }
    /// Ends the probe in every case, also when its task panics or is dropped: a probe that never ends stops all probes.
    struct Probing(Arc<Hub>);
    impl Drop for Probing {
        fn drop(&mut self) {
            lock(&self.0).probing = false;
        }
    }
    let (hub, key, config_dir) = (hub.clone(), key.to_string(), config_dir.to_path_buf());
    let dir = cwd.map(PathBuf::from).filter(|d| d.is_dir()).unwrap_or_else(|| hub.cfg.home.clone());
    let probing = Probing(hub.clone());
    tokio::spawn(async move {
        use tokio::io::AsyncBufReadExt;
        let _probing = probing;
        let child = tokio::process::Command::new("claude")
            .args(["-p", "x", "--output-format", "stream-json", "--verbose", "--no-session-persistence"])
            .current_dir(dir)
            .env("CLAUDE_CONFIG_DIR", &config_dir)
            .env("IS_SANDBOX", "1")
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::piped())
            .stderr(std::process::Stdio::null())
            .kill_on_drop(true)
            .spawn();
        let names = async {
            let mut child = child.ok()?;
            let mut lines = tokio::io::BufReader::new(child.stdout.take()?).lines();
            while let Ok(Some(l)) = lines.next_line().await {
                if let Ok(e) = serde_json::from_str::<Value>(&l) {
                    if e["subtype"] == "init" {
                        return e.get("slash_commands").and_then(Value::as_array).cloned();
                    }
                }
            }
            None
        };
        let names = tokio::time::timeout(Duration::from_secs(90), names).await.ok().flatten();
        if let Some(n) = names.filter(|n| !n.is_empty()) {
            let (file, data) = {
                let mut g = lock(&hub);
                g.commands_cache.insert(key, json!({ "at": now_ms(), "names": n }));
                (g.conf.join("claude-commands.json"), Value::Object(g.commands_cache.clone()).to_string())
            };
            let _ = write_atomic(&file, data.as_bytes());
        }
    });
}

/// An image from the transcript ("tx:<id>"), or an image file named in a reply, relative to the session folder.
async fn image(hub: &Arc<Hub>, src: &str, session: Option<&str>) -> Result<(String, String)> {
    if let Some(id) = src.strip_prefix("tx:") {
        let g = lock(hub);
        let img = session.and_then(|s| g.feeds.get(s)).and_then(|f| f.images.get(id)).cloned();
        return img.ok_or_else(|| anyhow!("image no longer in memory"));
    }
    let mime = Path::new(src).extension().and_then(|e| attachments::image_mime(&e.to_string_lossy())).ok_or_else(|| anyhow!("not an image file"))?;
    let file = if src.starts_with('/') {
        PathBuf::from(src)
    } else if let Some(r) = src.strip_prefix("~/") {
        hub.cfg.home.join(r)
    } else {
        let base = match session {
            Some(s) => window_of(hub, s).await.map(|(_, c)| PathBuf::from(c)).unwrap_or_else(|| hub.cfg.home.clone()),
            None => hub.cfg.home.clone(),
        };
        base.join(src)
    };
    let meta = std::fs::metadata(&file)?;
    if !meta.is_file() {
        bail!("not an image file"); // a pipe would block the read
    }
    if meta.len() > MAX_IMAGE {
        bail!("image larger than 15 MB");
    }
    Ok((mime.to_string(), b64(&std::fs::read(&file)?)))
}

/// Attachments live in the temp folder, never in a project. A file stays for 10 min: the agent reads an image when it is
/// sent, and a text file when the message arrives. A file of a queued message stays until the message goes in.
fn attach_dir() -> PathBuf {
    std::env::temp_dir().join("mtty-attach")
}

fn sweep_attachments(g: &Inner) {
    let queued: HashSet<String> = g.queues.values().flatten().flat_map(|x| x.get("files").and_then(Value::as_array).cloned().unwrap_or_default()).filter_map(|f| f.as_str().map(str::to_string)).collect();
    for f in crate::util::safe_list(&attach_dir()) {
        let p = attach_dir().join(&f);
        let old = std::fs::metadata(&p).and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok()).is_some_and(|d| d > Duration::from_secs(600));
        if old && !queued.contains(&p.display().to_string()) {
            let _ = std::fs::remove_file(&p);
        }
    }
}

fn attach_path(name: &str) -> PathBuf {
    let base = name.rsplit('/').next().unwrap_or(name);
    let clean: String = base.chars().map(|c| if c.is_alphanumeric() || c == '_' || c == '.' || c == '-' { c } else { '_' }).collect();
    let r: [u8; 3] = rand::random();
    attach_dir().join(format!("{:02x}{:02x}{:02x}-{clean}", r[0], r[1], r[2]))
}

fn upload(hub: &Hub, name: &str, data: &str) -> Result<String> {
    // base64 holds 3 bytes in 4 characters: a longer text decodes to more than the cap, so it is refused before the decode.
    if data.trim().len() > MAX_UPLOAD.div_ceil(3) * 4 {
        bail!("file too large");
    }
    let bytes = base64::engine::general_purpose::STANDARD.decode(data.trim()).map_err(|_| anyhow!("bad base64"))?;
    if bytes.len() > MAX_UPLOAD {
        bail!("file too large");
    }
    std::fs::create_dir_all(attach_dir())?;
    sweep_attachments(&lock(hub));
    let file = attach_path(name);
    std::fs::write(&file, bytes)?;
    Ok(file.display().to_string())
}

/// Streams an HTTP `POST /upload` body directly to the attachment temp folder with O(1) RAM.
pub async fn upload_http(hub: Arc<Hub>, name: &str, body: axum::body::Body) -> axum::response::Response {
    upload_http_with_limit(hub, name, body, MAX_STREAM_UPLOAD).await
}

async fn upload_http_with_limit(hub: Arc<Hub>, name: &str, body: axum::body::Body, limit: u64) -> axum::response::Response {
    use axum::http::StatusCode;
    use axum::response::IntoResponse;
    use futures_util::StreamExt;
    use tokio::io::AsyncWriteExt;

    let json_resp = |code: StatusCode, v: Value| (code, [("content-type", "application/json")], v.to_string()).into_response();

    if let Err(e) = tokio::fs::create_dir_all(attach_dir()).await {
        return json_resp(StatusCode::INTERNAL_SERVER_ERROR, json!({ "error": e.to_string() }));
    }
    sweep_attachments(&lock(&hub));
    let file = attach_path(name);
    let mut out = match tokio::fs::File::create(&file).await {
        Ok(f) => f,
        Err(e) => return json_resp(StatusCode::INTERNAL_SERVER_ERROR, json!({ "error": e.to_string() })),
    };
    let mut stream = body.into_data_stream();
    let mut written: u64 = 0;
    while let Some(item) = stream.next().await {
        let chunk = match item {
            Ok(c) => c,
            Err(e) => {
                drop(out);
                let _ = tokio::fs::remove_file(&file).await;
                return json_resp(StatusCode::BAD_REQUEST, json!({ "error": e.to_string() }));
            }
        };
        written = written.saturating_add(chunk.len() as u64);
        if written > limit {
            drop(out);
            let _ = tokio::fs::remove_file(&file).await;
            return json_resp(StatusCode::PAYLOAD_TOO_LARGE, json!({ "error": "file too large" }));
        }
        if let Err(e) = out.write_all(&chunk).await {
            drop(out);
            let _ = tokio::fs::remove_file(&file).await;
            return json_resp(StatusCode::INTERNAL_SERVER_ERROR, json!({ "error": e.to_string() }));
        }
    }
    if let Err(e) = out.flush().await {
        drop(out);
        let _ = tokio::fs::remove_file(&file).await;
        return json_resp(StatusCode::INTERNAL_SERVER_ERROR, json!({ "error": e.to_string() }));
    }
    json_resp(StatusCode::OK, json!({ "path": file.display().to_string() }))
}

/// A report for a glitch: what the window shows and what mttyd knows of it. It stays on the phone.
async fn glitch_report(hub: &Arc<Hub>, session: &str) -> Result<String> {
    let (window, _) = window_of(hub, session).await.ok_or_else(|| anyhow!("can't find session: {session}"))?;
    let sf = lock(hub).status_file(session, &window);
    let r = hub.host().await?.request("screen", json!({ "id": session, "from": 0, "joined": true })).await?;
    let screen = r.get("lines").and_then(Value::as_array).map(|l| l.iter().filter_map(Value::as_str).collect::<Vec<_>>().join("\n")).unwrap_or_default();
    let tail = |p: PathBuf| std::fs::read_to_string(p).map(|t| { let l: Vec<&str> = t.split('\n').collect(); l[l.len().saturating_sub(60)..].join("\n") }).unwrap_or_else(|_| "(none)".into());
    let status = read_json(&sf);
    let out = [
        format!("mtty report {}", local_commands::iso_now()),
        format!("session {session}, window {window}"),
        format!("version {}, model {}", status.get("version").and_then(Value::as_str).unwrap_or("?"), status.pointer("/model/id").and_then(Value::as_str).unwrap_or("?")),
        String::new(), "--- screen ---".into(), screen, "--- stream (last 60) ---".into(), tail(side(&sf, "stream")), "--- errors ---".into(), tail(side(&sf, "err")),
    ]
    .join("\n");
    let dir = hub.cfg.home.join(".local").join("share").join("mtty").join("reports");
    std::fs::create_dir_all(&dir)?;
    let path = dir.join(format!("{}.txt", now_ms()));
    std::fs::write(&path, out)?;
    Ok(path.display().to_string())
}

/// Handles a message of a link that belongs to chats. Returns false for a message of another module.
/// Messages: send, stop, answer, unqueue, mode, model, effort, limit-wait, account, commands, image, upload, report.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let hub = l.hub.clone();
    let target = m.get("session").and_then(Value::as_str).map(str::to_string).or_else(|| l.session.clone()).unwrap_or_default();
    // A link that a screen shows reads its chat fast: the pace of its feed follows it.
    if let Some(s) = &l.session {
        if let Some(f) = lock(&hub).feeds.get_mut(s) {
            f.links.add(l.tx.clone(), l.visible);
        }
    }
    match t {
        "send" => {
            {
                let mut g = lock(&hub);
                g.durable.delete("limitWaits", &target);
                g.limit_declined.remove(&target); // a new message of the user: the next limit waits by itself again
            }
            let cid = m.get("cid").filter(|c| truthy(Some(c))).map(|c| c.as_str().map(str::to_string).unwrap_or_else(|| c.to_string()));
            if let Some(c) = &cid {
                let known = lock(&hub).durable.get("sentCids", c).cloned();
                if let Some(q) = known {
                    l.reply(json!({ "t": "sent", "session": target, "cid": c, "queued": q }));
                    return Ok(true);
                }
            }
            let (job, was_inflight) = hub.chat.chain.send(&target, cid.as_deref(), {
                let (hub, s, m, cid, tx) = (hub.clone(), target.clone(), m.clone(), cid.clone(), l.tx.clone());
                async move { send_message(hub, s, m, cid, tx).await.map_err(|e| e.to_string()) }
            });
            // The send runs on its own: the link reads its next message while a long write goes on.
            let (tx, s) = (l.tx.clone(), target.clone());
            let hub2 = hub.clone();
            tokio::spawn(async move {
                match job.await {
                    Ok(()) => {
                        if let (true, Some(c)) = (was_inflight, &cid) {
                            let q = lock(&hub2).durable.get("sentCids", c).cloned().unwrap_or(json!(false));
                            crate::send_json(&tx, json!({ "t": "sent", "session": s, "cid": c, "queued": q }));
                        }
                    }
                    Err(e) => match &cid {
                        Some(c) => crate::send_json(&tx, json!({ "t": "send-failed", "session": s, "cid": c, "error": e })),
                        None => crate::send_json(&tx, json!({ "t": "error", "error": e })),
                    },
                }
                hub2.poke();
            });
        }
        "unqueue" => {
            let id = m.get("id").cloned().unwrap_or(Value::Null);
            let item = lock(&hub).queues.get(&target).and_then(|q| q.iter().find(|x| x.get("id") == Some(&id)).cloned());
            if let Some(item) = item.filter(|x| truthy(x.get("claude")) && x.get("uuid").is_some_and(Value::is_string)) {
                if let Some(sf) = headless_of(&hub, &target).await {
                    // Chat only: Claude Code withdraws the waiting message itself. The chip goes at once.
                    headless_write(&hub, &sf, &control_request(&format!("cancel-{}", now_ms()), json!({ "subtype": "cancel_async_message", "message_uuid": item["uuid"] }))).await?;
                }
            }
            let mut g = lock(&hub);
            let q: Vec<Value> = g.queues.get(&target).cloned().unwrap_or_default().into_iter().filter(|x| x.get("id") != Some(&id)).collect();
            g.set_queue(&target, q);
            g.tell_queue(&target);
        }
        "stop" => match headless_of(&hub, &target).await {
            Some(sf) => headless_write(&hub, &sf, &control_request(&format!("stop-{}", now_ms()), json!({ "subtype": "interrupt" }))).await?,
            // A terminal window: Esc stops the turn of the agent.
            None => hub.host().await?.write(&target, b"\x1b").await?,
        },
        "answer" => answer(&hub, &target, m.get("index").and_then(Value::as_u64).map(|i| i as usize), m.get("answers")).await?,
        "mode" => set_mode(&hub, &target, s(m, "mode")).await?,
        "model" => {
            let model = s(m, "model");
            static OK: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| regex::Regex::new(r"^[0-9A-Za-z_./:-]{1,100}(\[1m\])?$").unwrap());
            if !OK.is_match(model) {
                bail!("bad model name");
            }
            let (window, _) = window_of(&hub, &target).await.ok_or_else(|| anyhow!("can't find session: {target}"))?;
            let hl = headless_of(&hub, &target).await;
            kinds::set_model(&kinds::kind_of(&hub.cfg.conf, &window), hl.is_some()).map_err(|e| anyhow!(e))?;
            let Some(sf) = hl else { bail!("Change the model in the terminal of the agent") };
            // The answer of the process sets the model (the stream keeps it, so a restart of mttyd reads it again).
            headless_write(&hub, &sf, &control_request(&format!("model-{}", now_ms()), json!({ "subtype": "set_model", "model": model }))).await?;
        }
        "effort" => {
            let level = s(m, "level").to_string();
            let (window, _) = window_of(&hub, &target).await.ok_or_else(|| anyhow!("can't find session: {target}"))?;
            let hl = headless_of(&hub, &target).await;
            let how = kinds::set_effort(&kinds::kind_of(&hub.cfg.conf, &window), hl.is_some()).map_err(|e| anyhow!(e))?;
            let Some(sf) = hl else { bail!("Change the effort in the terminal of the agent") };
            // The pill shows the new level only after a good write, as for the mode.
            if how == "control" {
                headless_write(&hub, &sf, &control_request(&format!("effort-{}", now_ms()), json!({ "subtype": "set_effort", "effort": level }))).await?;
            } else {
                // slash: chat-only Claude Code takes `/effort` as a message.
                if !EFFORTS.contains(&level.as_str()) {
                    bail!("unknown effort: {level}");
                }
                send_text(&hub, &target, &format!("/effort {level}"), None).await?;
            }
            if let Some(r) = lock(&hub).runs.get_mut(&sf) {
                r.parser.state.effort = Some(level.clone()); // the bridge takes it for the next turn
            }
        }
        // The limit card: every limit waits by itself. `on` false: Don't Continue; `on` true: continue at `resetsAt`.
        "limit-wait" => {
            let at = m.get("resetsAt").and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|x| x.parse().ok()))).unwrap_or(f64::NAN);
            let mut g = lock(&hub);
            if truthy(m.get("on")) && at.is_finite() && at > 0.0 {
                g.durable.set("limitWaits", &target, json!(at));
                g.limit_declined.remove(&target);
            } else {
                g.durable.delete("limitWaits", &target);
                g.limit_declined.insert(target.clone());
            }
        }
        // The same chat on another Claude Code account: the limit card offers it.
        // [retry] (the limit card): the message that hit the limit goes again on the new account.
        "account" => {
            let last = if m.get("retry").and_then(Value::as_bool).unwrap_or(false) { lock(&hub).last_sent(&target) } else { String::new() };
            switch_account(&hub, &target, s(m, "to")).await?;
            l.reply(json!({ "t": "interface", "session": target, "to": m.get("to") }));
            if !last.trim().is_empty() {
                send_chained(&hub, &target, &last).await?;
            }
        }
        "commands" => {
            let list = match l.session.clone() {
                Some(sess) => {
                    let hl = headless_of(&hub, &sess).await;
                    let (window, cwd) = window_of(&hub, &sess).await.unwrap_or_default();
                    let from = hl.as_ref().and_then(|sf| lock(&hub).runs.get(sf).map(|r| r.parser.state.commands.clone())).unwrap_or_default();
                    commands_of(&hub, Some(&cwd), l.window.as_deref().unwrap_or(&window), hl.is_some(), &from)
                }
                None => vec![],
            };
            l.reply(json!({ "t": "commands", "list": list }));
        }
        "image" => {
            let src = s(m, "src");
            match image(&hub, src, l.session.as_deref()).await {
                Ok((mime, data)) => l.reply(json!({ "t": "image", "src": src, "mime": mime, "data": data })),
                Err(e) => l.reply(json!({ "t": "image", "src": src, "error": e.to_string() })),
            }
        }
        "upload" => {
            let path = upload(&hub, s(m, "name"), s(m, "data"))?;
            // `to` comes back as it came: the app tells the uploads of New Chat from the ones of an open chat.
            l.reply(json!({ "t": "uploaded", "path": path, "to": m.get("to") }));
        }
        "report" => {
            let path = glitch_report(&hub, &target).await?;
            l.reply(json!({ "t": "reported", "path": path }));
        }
        _ => return Ok(false),
    }
    Ok(true)
}

/// A newer Codex: Codex checks it itself and writes ~/.codex/version.json. Its terminal asks; a chat only window has no
/// screen, so the chat gets the notice. None when the installed version is the latest or the user skipped this one in Codex.
fn codex_update(home: &Path) -> Option<Value> {
    let v = read_json(&home.join(".codex").join("version.json"));
    let latest = v.get("latest_version").and_then(Value::as_str).filter(|x| !x.is_empty())?;
    let have = read_json(&home.join(".local/lib/node_modules/@openai/codex/package.json")).get("version").and_then(Value::as_str).filter(|x| !x.is_empty())?.to_string();
    if v.get("dismissed_version").and_then(Value::as_str) == Some(latest) {
        return None;
    }
    // Each part as JS `Number()` gives it, NaN for a missing or odd one; `||` skips a 0 and a NaN.
    let parts = |x: &str| -> Vec<f64> { x.split(['.', '-']).take(3).map(|p| if p.trim().is_empty() { 0.0 } else { p.trim().parse().unwrap_or(f64::NAN) }).collect() };
    let (a, b) = (parts(latest), parts(&have));
    let d = |i: usize| a.get(i).copied().unwrap_or(f64::NAN) - b.get(i).copied().unwrap_or(f64::NAN);
    let newer = [d(0), d(1)].into_iter().find(|x| *x != 0.0 && !x.is_nan()).unwrap_or(d(2));
    (newer > 0.0).then(|| json!({ "agent": "codex", "name": "Codex", "version": latest, "have": have }))
}

/// Adds the chat fields of one session to its row in `sessions`/`status`: busy, prompt, mode, shells, shellTools,
/// cronTools, chat, caps, login, headless, limit, external, update, title, reply, replyAt, ready.
/// `host` is the PTY host entry of the session (id, name, cwd, title, status).
pub async fn decorate(hub: &Arc<Hub>, row: &mut Map<String, Value>, host: &Value) {
    let name = row.get("name").and_then(Value::as_str).unwrap_or("").to_string();
    let window = row.get("window").and_then(Value::as_str).unwrap_or("shell").to_string();
    let path = row.get("path").and_then(Value::as_str).unwrap_or("").to_string();
    let conf = hub.cfg.conf.clone();
    let sf = hub.cfg.status.join(format!("{name}.{window}.json"));
    let claude = kinds::is_claude(&conf, &window);
    let kind = kinds::kind_of(&conf, &window);
    let capable = kinds::headless_capable(&conf, &window);
    // The stream is read with no chat lock held; under the lock the run then only takes the new state.
    if capable {
        let (h, f) = (hub.clone(), sf.clone());
        let _ = tokio::task::spawn_blocking(move || sync_run(&h, &f)).await;
    }
    let (st, prompt, limit, reply) = {
        let mut g = lock(hub);
        g.rows.insert(name.clone(), RowInfo { window: window.clone(), cwd: path.clone(), created: host.get("created").and_then(Value::as_u64).unwrap_or(0) });
        let st = if capable { g.run_for(&sf).map(|r| r.parser.state.clone()) } else { None };
        let prompt = if st.is_some() { pending_permission(&mut g, &sf).map(|(_, c)| c.prompt).unwrap_or(Value::Null) } else { Value::Null };
        // A plan limit stops the window: when it resets, and whether the chat waits for it.
        let limit = st.as_ref().and_then(|st| if claude { reader::limit_of(hub, &mut g, &window, st) } else { reader::other_limit(st) });
        if let Some(lim) = &limit {
            // Every limit waits by itself: the last message goes again after the reset, or after 15 min when no reset is known.
            if !g.limit_declined.contains(&name) && !g.durable.has("limitWaits", &name) {
                let at = lim.get("resetsAt").and_then(Value::as_f64).unwrap_or((now_ms() / 1000 + 15 * 60) as f64);
                g.durable.set("limitWaits", &name, json!(at));
                g.limit_clear.insert(name.clone(), sf.clone());
            }
        }
        let limit = limit.map(|mut l| {
            let wait = g.durable.get("limitWaits", &name).cloned();
            l["wait"] = json!(wait.is_some());
            l["at"] = wait.or_else(|| l.get("resetsAt").cloned()).unwrap_or(Value::Null);
            l
        });
        (st, prompt, limit, g.last_replies.get(&name).cloned())
    };
    // A terminal window is a plain terminal: its busy state is the OSC 7501 state of the program (set by the caller). A
    // chat-only window has its state from the stream of its process.
    if let Some(st) = &st {
        row.insert("busy".into(), json!(st.busy));
        row.insert("mode".into(), json!(st.permission_mode.as_deref().and_then(hl_mode)));
        row.insert("shells".into(), json!(st.bg.len()));
        row.insert("shellTools".into(), Value::Array(st.bg.values().cloned().collect()));
        row.insert("cronTools".into(), json!(cron_tools(st, now_ms())));
        row.insert("prompt".into(), prompt);
        // A bridge that signs its agent in over ACP names the link of the sign-in page.
        let login = st.auth.as_ref().map(|(url, _)| {
            let code = url.split(['?', '&']).find_map(|p| p.strip_prefix("user_code=")).map(str::to_string);
            let mut l = json!({ "url": url, "code": false, "title": format!("Sign In to {}", kinds::agent_name(&kind).unwrap_or(&window)) });
            if let Some(c) = code.filter(|c| !c.is_empty()) {
                l["shown"] = json!(c);
            }
            l
        });
        row.insert("login".into(), login.unwrap_or(Value::Null));
    }
    // The conversation id: a resume of a chat that is open already opens this session. A Claude Code terminal names it in
    // its status line.
    let chat = match &st {
        Some(st) => st.session_id.clone().or_else(|| read_json(&side(&sf, "headless")).get("sessionId").and_then(Value::as_str).map(str::to_string)),
        None if claude => read_json(&sf).get("session_id").and_then(Value::as_str).map(str::to_string),
        None => crate::agents::chat_id(hub, &name),
    };
    row.insert("chat".into(), json!(chat));
    row.insert("limit".into(), limit.unwrap_or(Value::Null));
    // A window that follows a chat that runs outside mtty: the other process while it lives (the same start time, so a
    // reused pid does not count; a Codex chat with no process counts while its rollout is new). It takes a message only
    // after that process ended.
    let ext = crate::agents::external_of(&hub.cfg, &name, &window);
    let mut ready = true;
    if let Some((m, alive)) = &ext {
        ready = !alive;
        row.insert("external".into(), if *alive { json!({ "pid": m.get("pid"), "since": m.get("since") }) } else { Value::Null });
    }
    let chat_mode = st.is_some() || ext.is_some();
    row.insert("caps".into(), crate::agents::caps(&window, chat_mode));
    row.insert("headless".into(), json!(chat_mode));
    if window == "codex" && st.is_some() {
        row.insert("update".into(), codex_update(&hub.cfg.home).unwrap_or(Value::Null));
    }
    row.insert("ready".into(), json!(ready));
    // The app shows the plain title. pi and Oh My Pi put their state in the title: they get none, so the app shows the name.
    let plain = if kind == "pi" { String::new() } else { text::plain_title(s(host, "title")) };
    let snap = reader::title_snap(&lock(hub), &name, chat.as_deref());
    let (title, live) = {
        let (h, home, conf, window, path, chat) = (hub.clone(), hub.cfg.home.clone(), conf.clone(), window.clone(), path.clone(), chat.clone());
        tokio::task::spawn_blocking(move || reader::title_for(&h, &home, &conf, &snap, &plain, &window, &path, chat.as_deref())).await.unwrap_or_default()
    };
    if let (Some(t), Some(c)) = (live, &chat) {
        lock(hub).live_titles.insert(c.clone(), (now_ms(), t));
    }
    row.insert("title".into(), json!(title));
    if let Some((text, at)) = reply {
        row.insert("reply".into(), json!(text));
        row.insert("replyAt".into(), json!(at));
    }
}

/// A link follows a session (`follow`, `attach`): join its chat feed, send the queue and the chat (a reset first).
pub async fn on_follow(l: &mut Link, session: &str) {
    let hub = l.hub.clone();
    {
        let mut g = lock(&hub);
        let followers = g.followers.entry(session.to_string()).or_default();
        let new_link = !followers.iter().any(|t| t.same_channel(&l.tx));
        if new_link {
            followers.push(l.tx.clone());
        }
        let fresh_feed = !g.feeds.contains_key(session);
        let f = g.feeds.entry(session.to_string()).or_insert_with(|| Feed { links: Default::default(), log: Default::default(), reader: reader::Reader::default(), images: Default::default(), reading: 0, delegate_ids: Default::default(), forget: false });
        let joined = f.links.list.iter().any(|(t, _)| t.same_channel(&l.tx));
        if !joined {
            if !f.links.list.is_empty() {
                // One reset with every item of the log: the app merges the items in order but draws the chat once.
                match f.log.replay() {
                    Some(msgs) => {
                        for m in msgs {
                            l.reply(m);
                        }
                    }
                    // The replay is too long: the next read sends the whole chat to every link.
                    None if f.reading != 0 => f.forget = true,
                    None => f.reader.forget(),
                }
            }
            f.links.add(l.tx.clone(), l.visible);
        }
        if fresh_feed {
            reader::spawn_ticker(hub.clone(), session.to_string());
        }
        // The messages that wait from an earlier look at this session.
        l.reply(json!({ "t": "queue", "session": session, "list": g.queue_list(session) }));
    }
    // The chat is read once the status names the window, not at the next tick: a tab switch shows its chat at once.
    let s = session.to_string();
    let _ = tokio::task::spawn_blocking(move || reader::tick(&hub, &s)).await;
}

/// A link stops following `session` (another follow or a close).
pub async fn on_leave(l: &mut Link, session: &str) {
    let mut g = lock(&l.hub);
    if let Some(f) = g.followers.get_mut(session) {
        f.retain(|t| !t.same_channel(&l.tx));
        if f.is_empty() {
            g.followers.remove(session);
        }
    }
    let empty = g.feeds.get_mut(session).is_some_and(|f| f.links.remove(&l.tx));
    if empty {
        g.feeds.remove(session); // its ticker sees the feed gone and stops
    }
}

/// The alerts that waited for a link (the app was closed): main.rs calls this when a link opens.
/// An alert for every app (done, waiting): kept for a link that connects later (replay_alerts).
pub async fn alert(hub: &Arc<Hub>, a: Value) {
    let clients: Vec<Sender> = hub.clients.lock().await.values().cloned().collect();
    lock(hub).alert(&clients, a);
}

pub async fn replay_alerts(hub: &Arc<Hub>, tx: &Sender) {
    let fresh: Vec<Value> = {
        let mut g = lock(hub);
        let now = now_ms();
        g.missed_alerts.drain(..).filter(|(at, _)| now - at < 600_000).map(|(_, a)| a).collect()
    };
    for a in fresh {
        let mut m = json!({ "t": "alert" });
        if let (Value::Object(o), Value::Object(x)) = (&mut m, a) {
            o.extend(x);
        }
        crate::send_json(tx, m);
    }
}

/// A session ended by `kill`: the chat forgets it (forgetSession and respawned of server.js), and its send chain ends.
pub fn forget(hub: &Hub, name: &str) {
    let mut g = lock(hub);
    g.forget_session(name);
    g.respawned(name);
    drop(g);
    hub.chat.chain.forget(name);
}

/// A session started (`newSession` of server.js): a new chat for the reader, whatever name it has.
pub fn respawned(hub: &Hub, name: &str) {
    lock(hub).respawned(name);
}

/// A `new` message made session `session`: a new chat waits for its first message (it makes the title); a resume does not.
pub fn on_new(hub: &Hub, session: &str, m: &Value) {
    let mut g = lock(hub);
    if truthy(m.get("resume")) {
        g.durable.delete("firstMessages", session);
    } else {
        g.durable.set("firstMessages", session, json!(""));
    }
}

/// A link tells whether a screen shows it: a feed that no visible link follows reads its chat slowly.
pub fn set_visible(hub: &Hub, tx: &Sender, session: Option<&str>, on: bool) {
    let Some(s) = session else { return };
    if let Some(f) = lock(hub).feeds.get_mut(s) {
        f.links.set_visible(tx, on);
    }
}

pub use subagent::feed_items;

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
    let _ = crate::history::natives::CLAUDE_STEPS.set(subagent::claude_steps);
    watch::run(hub).await;
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::StatusCode;

    fn test_hub() -> Arc<Hub> {
        let tmp = std::env::temp_dir().join("mttyd-test-hub");
        Arc::new(Hub {
            cfg: crate::Config {
                home: tmp.clone(),
                conf: tmp.clone(),
                status: tmp.clone(),
                port: 0,
                dir: tmp.clone(),
                ptyhost_sock: tmp.join("ptyhost.sock"),
                token: "test-token".into(),
            },
            host: tokio::sync::Mutex::new(None),
            host_list: tokio::sync::Mutex::new(vec![]),
            clients: tokio::sync::Mutex::new(HashMap::new()),
            next_client: std::sync::atomic::AtomicU64::new(1),
            new_lock: tokio::sync::Mutex::new(()),
            poke: tokio::sync::watch::channel(0).0,
            chat: Default::default(),
            agents: Default::default(),
            history: Default::default(),
            settings: Default::default(),
            delegates: Default::default(),
            me: std::sync::OnceLock::new(),
        })
    }

    #[tokio::test]
    async fn a_command_name_with_a_capital_that_grows_in_lowercase_does_not_panic() {
        let hub = test_hub();
        let sf = std::env::temp_dir().join("mttyd-test-hub").join("x.claude.json");
        assert!(!try_local_command(&hub, "x", &sf, "/İtest").await.unwrap());
        assert!(!try_local_command(&hub, "x", &sf, "/İ").await.unwrap());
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
