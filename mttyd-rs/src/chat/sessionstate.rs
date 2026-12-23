//! The state that the chat keeps for each session: the queue file, the drain rule, the send chain, the cid matcher and the
//! maps that live on after a restart. Port of sessionstate.js.

use crate::util::LockExt;
use super::headless::truthy;
use futures_util::FutureExt;
use futures_util::future::{BoxFuture, Shared};
use indexmap::IndexMap;
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

/// A message in the queue of Claude Code (claude: true) stays in the file only with its uuid (chat only): the stream that
/// mttyd reads again after a restart says when Claude Code took it.
fn kept_in_file(x: &Value) -> bool {
    !truthy(x.get("claude")) || x.get("uuid").is_some_and(Value::is_string)
}

/// The queues in the queue file: { session: [message] }.
pub fn queue_file_data(queues: &IndexMap<String, Vec<Value>>) -> Value {
    let mut out = Map::new();
    for (s, q) in queues {
        let own: Vec<Value> = q.iter().filter(|x| kept_in_file(x)).cloned().collect();
        if !own.is_empty() {
            out.insert(s.clone(), Value::Array(own));
        }
    }
    Value::Object(out)
}

/// The queues from the queue file (any JSON): the sessions with their messages, and the highest number of a queue id (q<n>).
pub fn queues_from_file(data: &Value) -> (Vec<(String, Vec<Value>)>, u64) {
    let mut list = vec![];
    let mut seq = 0u64;
    let Some(o) = data.as_object() else { return (list, 0) };
    for (s, q) in o {
        let own: Vec<&Value> = q.as_array().map(|a| a.iter().filter(|x| x.get("text").is_some_and(Value::is_string) && x.get("id").is_some_and(Value::is_string) && kept_in_file(x)).collect()).unwrap_or_default();
        if own.is_empty() {
            continue;
        }
        // A message that was in the write when mttyd stopped goes again after the restart. A message of the queue of Claude
        // Code is marked restored: when the stream no longer knows its uuid (a new run of the agent), it is gone.
        let back: Vec<Value> = own
            .iter()
            .map(|x| {
                let mut m = x.as_object().cloned().unwrap_or_default();
                m.remove("sending");
                if truthy(m.get("claude")) {
                    m.insert("restored".into(), json!(true));
                }
                Value::Object(m)
            })
            .collect();
        for x in &own {
            let id = x["id"].as_str().unwrap_or("");
            seq = seq.max(id.get(1..).and_then(|n| n.parse().ok()).unwrap_or(0));
        }
        list.push((s.clone(), back));
    }
    (list, seq)
}

/// True for a message that mttyd must still send: not one in the queue of Claude Code, in the write, or that could not go in
/// (`failed`: it waits for the user).
pub fn to_send(x: &Value) -> bool {
    !["claude", "sending", "failed"].iter().any(|k| truthy(x.get(k)))
}

/// A terminal shows its spinner a moment after a send: no second queued message goes in sooner than this after one.
pub const DRAIN_QUIET_MS: u64 = 8000;

/// What the watcher saw of a session at its last look.
#[derive(Clone, Debug, Default)]
pub struct Seen {
    pub events: i64,
    pub prompt: String,
    pub busy: bool,
    pub turns: i64,
}

/// True when the next message of the mttyd queue of a session must go in now. `q` is the queue, `s` the session row as
/// the watcher sees it, `was` its state at the last look, `sent_at` when the last queued message went in.
/// A turn that ends is one cause. It is not the only one: a poll misses a turn that is shorter than its interval, and a
/// turn that ends with an open question (s.prompt) ends at a look that must not send. So an idle agent with a message in
/// its queue sends it, whatever the last look saw. Only one queued message is in the write at a time.
pub fn drain_due(q: Option<&Vec<Value>>, s: &Value, was: Option<&Seen>, now: u64, sent_at: u64) -> bool {
    let Some(q) = q else { return false };
    if !q.iter().any(to_send) || q.iter().any(|x| truthy(x.get("sending"))) {
        return false;
    }
    let b = |k: &str| truthy(s.get(k));
    // Antigravity closes open ask_question / plan cards when a user message arrives (acp-bridge.mjs), so queued messages drain.
    let blocked = b("prompt") && !(b("headless") && s.get("window").and_then(Value::as_str) == Some("antigravity"));
    if was.is_some_and(|w| w.busy) && !b("busy") && !blocked {
        return true;
    }
    if !b("ready") || b("busy") || blocked || b("login") {
        return false;
    }
    // Chat only: busy is set by the write itself and cleared by the result, so idle is exact. A terminal needs a moment.
    b("headless") || now.saturating_sub(sent_at) >= DRAIN_QUIET_MS
}

/// The input pipe of a chat-only run (`<sf>.in`) exists, was made at `since` (ms) or later (1 s of slack), and the output
/// file is there. The window command removes the pipe of an earlier run with the same name and makes it again, so an old
/// pipe means "not ready yet".
pub fn pipe_fresh(sf: &Path, since: u64) -> bool {
    let p = |x: &str| PathBuf::from(format!("{}.{x}", sf.display()));
    let Ok(m) = std::fs::metadata(p("in")) else { return false };
    let mt = m.modified().ok().and_then(|t| t.duration_since(SystemTime::UNIX_EPOCH).ok()).map(|d| d.as_millis() as u64).unwrap_or(0);
    mt + 1000 >= since && p("stream").exists()
}

type Job = Shared<BoxFuture<'static, Result<(), String>>>;

/// Runs the sends of one session one after the other. A call with a message id (cid) that is still on its way gives the
/// same job: a retry of the app waits for the first send and does not type the message again.
#[derive(Default)]
pub struct SendChain {
    chains: Mutex<HashMap<String, Shared<BoxFuture<'static, ()>>>>,
    inflight: Arc<Mutex<HashMap<String, Job>>>,
}

impl SendChain {
    /// Queues `run` after the earlier sends of `session`. The bool is true when the cid was still on its way: the caller
    /// then gets the job of the first send, and `run` does not run. The check and the insert are one step under one lock,
    /// so two sends of one cid never both run.
    pub fn send<F>(&self, session: &str, cid: Option<&str>, run: F) -> (Job, bool)
    where
        F: std::future::Future<Output = Result<(), String>> + Send + 'static,
    {
        let mut inflight = self.inflight.lock_ok();
        if let Some(j) = cid.and_then(|c| inflight.get(c)) {
            return (j.clone(), true);
        }
        let mut chains = self.chains.lock_ok();
        let prev = chains.get(session).cloned();
        let job: Job = async move {
            if let Some(p) = prev {
                p.await;
            }
            run.await
        }
        .boxed()
        .shared();
        chains.insert(session.to_string(), job.clone().map(|_| ()).boxed().shared());
        drop(chains);
        if let Some(c) = cid {
            inflight.insert(c.to_string(), job.clone());
        }
        drop(inflight);
        // The job runs even when the caller stops waiting; a cid leaves the in-flight list when its job ends.
        let inflight = self.inflight.clone();
        let (j, c) = (job.clone(), cid.map(str::to_string));
        tokio::spawn(async move {
            let _ = j.await;
            if let Some(c) = c {
                inflight.lock_ok().remove(&c);
            }
        });
        (job, false)
    }

    #[cfg(test)]
    pub fn inflight(&self, cid: &str) -> bool {
        self.inflight.lock_ok().contains_key(cid)
    }

    /// A session that ends forgets its chain.
    pub fn forget(&self, session: &str) {
        self.chains.lock_ok().remove(session);
    }
}

/// Gives a user line of a transcript the message id (cid) of the app message that made it. The first user line that holds
/// its words takes its cid; a later read of the same line (a reload, a second connection) gets the same cid. The app then
/// replaces the bubble by its cid, not by its text.
#[derive(Default)]
pub struct CidMatcher {
    pending: HashMap<String, Vec<(String, String)>>,
    by_line: IndexMap<String, String>,
}

const CID_LINES: usize = 2000;

fn words(t: &str) -> String {
    t.to_lowercase().split_whitespace().collect::<Vec<_>>().join(" ")
}

impl CidMatcher {
    pub fn sent(&mut self, session: &str, cid: Option<&str>, text: &str) {
        let Some(cid) = cid.filter(|c| !c.is_empty()) else { return };
        let l = self.pending.entry(session.to_string()).or_default();
        l.retain(|(c, _)| c != cid);
        l.push((cid.to_string(), words(text)));
        if l.len() > 50 {
            let n = l.len() - 50;
            l.drain(..n);
        }
    }

    /// The message `cid` makes no line: its send failed, or the user took it back.
    pub fn cancel(&mut self, session: &str, cid: &str) {
        if let Some(l) = self.pending.get_mut(session) {
            l.retain(|(c, _)| c != cid);
        }
    }

    /// The newest message with `text` makes no line: mttyd answered it (a slash command).
    pub fn cancel_text(&mut self, session: &str, text: &str) {
        let w = words(text);
        if let Some(l) = self.pending.get_mut(session) {
            if let Some(i) = l.iter().rposition(|(_, p)| *p == w) {
                l.remove(i);
            }
        }
    }

    /// The cid of the user line `id` with `text`, if any.
    pub fn cid_of(&mut self, session: &str, id: &str, text: &str) -> Option<String> {
        let k = format!("{session}\n{id}");
        if let Some(c) = self.by_line.get(&k) {
            return Some(c.clone());
        }
        let w = words(text);
        let list = self.pending.get_mut(session)?;
        let i = list.iter().position(|(_, p)| !p.is_empty() && (w == *p || w.starts_with(&format!("{p} "))))?;
        let (cid, _) = list.remove(i);
        self.by_line.insert(k, cid.clone());
        if self.by_line.len() > CID_LINES {
            self.by_line.shift_remove_index(0);
        }
        Some(cid)
    }

    pub fn forget(&mut self, session: &str) {
        self.pending.remove(session);
    }
}

/// Maps that live on in a file after a restart of mttyd. Each change marks the file dirty; `flush` writes it (atomic).
pub struct Durable {
    file: PathBuf,
    pub maps: HashMap<String, IndexMap<String, Value>>,
    dirty: bool,
}

impl Durable {
    pub fn load(file: PathBuf) -> Self {
        let saved = crate::util::read_json(&file);
        let mut maps = HashMap::new();
        if let Some(o) = saved.as_object() {
            for (name, pairs) in o {
                let mut m = IndexMap::new();
                for p in pairs.as_array().into_iter().flatten() {
                    if let (Some(k), Some(v)) = (p.get(0), p.get(1)) {
                        m.insert(k.as_str().map(str::to_string).unwrap_or_else(|| k.to_string()), v.clone());
                    }
                }
                maps.insert(name.clone(), m);
            }
        }
        Durable { file, maps, dirty: false }
    }

    pub fn get(&self, map: &str, k: &str) -> Option<&Value> {
        self.maps.get(map).and_then(|m| m.get(k))
    }
    pub fn has(&self, map: &str, k: &str) -> bool {
        self.get(map, k).is_some()
    }
    pub fn set(&mut self, map: &str, k: &str, v: Value) {
        self.maps.entry(map.to_string()).or_default().insert(k.to_string(), v);
        self.dirty = true;
    }
    pub fn delete(&mut self, map: &str, k: &str) -> bool {
        let gone = self.maps.get_mut(map).and_then(|m| m.shift_remove(k)).is_some();
        self.dirty |= gone;
        gone
    }
    pub fn len(&self, map: &str) -> usize {
        self.maps.get(map).map(IndexMap::len).unwrap_or(0)
    }
    /// Drops the oldest entry of a map.
    pub fn drop_oldest(&mut self, map: &str) {
        if let Some(m) = self.maps.get_mut(map) {
            m.shift_remove_index(0);
            self.dirty = true;
        }
    }
    /// Removes the keys of `session` and its windows ("<session>.<...>") from every map.
    pub fn forget(&mut self, session: &str) {
        let pre = format!("{session}.");
        for m in self.maps.values_mut() {
            let n = m.len();
            m.retain(|k, _| k != session && !k.starts_with(&pre));
            self.dirty |= m.len() != n;
        }
    }
    pub fn flush(&mut self) {
        if !self.dirty {
            return;
        }
        self.dirty = false;
        let o: Map<String, Value> = self.maps.iter().map(|(n, m)| (n.clone(), Value::Array(m.iter().map(|(k, v)| json!([k, v])).collect()))).collect();
        let _ = crate::util::write_atomic(&self.file, Value::Object(o).to_string().as_bytes());
    }
}

/// Sleeps a short while: the poll step of the pipe and the ready checks.
pub async fn nap(ms: u64) {
    tokio::time::sleep(Duration::from_millis(ms)).await;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_message_taken_back_leaves_its_line_to_the_next_send() {
        let mut m = CidMatcher::default();
        m.sent("a", Some("c1"), "hello");
        m.cancel("a", "c1");
        m.sent("a", Some("c2"), "hello");
        m.sent("a", Some("c3"), "/cost");
        m.cancel_text("a", "/cost");
        assert_eq!(m.cid_of("a", "l1", "hello").as_deref(), Some("c2"));
        assert_eq!(m.cid_of("a", "l2", "/cost"), None);
    }

    #[test]
    fn the_queue_file_keeps_the_queue_of_mttyd_not_the_queue_of_claude_code() {
        let mut queues = IndexMap::new();
        queues.insert("home".to_string(), vec![json!({ "id": "q24", "text": "red text", "files": [] }), json!({ "id": "q25", "text": "usage too", "cid": "c1", "files": [] })]);
        queues.insert("cc".to_string(), vec![json!({ "id": "q3", "text": "x", "claude": true })]);
        let data = queue_file_data(&queues);
        assert_eq!(data.as_object().unwrap().keys().collect::<Vec<_>>(), vec!["home"]);
        let (list, seq) = queues_from_file(&data);
        assert_eq!(list, vec![("home".to_string(), queues["home"].clone())]);
        assert_eq!(seq, 25);
        assert_eq!(queues_from_file(&Value::Null), (vec![], 0));
        assert_eq!(queues_from_file(&json!({ "a": "bad", "b": [{ "id": "q1" }] })), (vec![], 0));
    }

    #[test]
    fn a_message_in_the_write_comes_back_as_a_normal_queued_message() {
        let mut queues = IndexMap::new();
        queues.insert("s".to_string(), vec![json!({ "id": "q4", "text": "hi", "cid": "c1", "sending": true }), json!({ "id": "q5", "text": "two" })]);
        let (list, seq) = queues_from_file(&queue_file_data(&queues));
        assert_eq!(list, vec![("s".to_string(), vec![json!({ "id": "q4", "text": "hi", "cid": "c1" }), json!({ "id": "q5", "text": "two" })])]);
        assert_eq!(seq, 5);
    }

    #[test]
    fn a_claude_code_queued_message_stays_with_its_uuid() {
        let mut queues = IndexMap::new();
        queues.insert("mtty".to_string(), vec![json!({ "id": "q7", "text": "change it", "claude": true, "uuid": "u1" })]);
        let (list, _) = queues_from_file(&queue_file_data(&queues));
        assert_eq!(list, vec![("mtty".to_string(), vec![json!({ "id": "q7", "text": "change it", "claude": true, "uuid": "u1", "restored": true })])]);
    }

    #[test]
    fn pipe_fresh_refuses_an_old_pipe() {
        let d = std::env::temp_dir().join(format!("mtty-pipe-{}-{}", std::process::id(), rand::random::<u32>()));
        std::fs::create_dir_all(&d).unwrap();
        let sf = d.join("digest.claude_b.json");
        let since = crate::util::now_ms();
        assert!(!pipe_fresh(&sf, since));
        let in_ = d.join("digest.claude_b.json.in");
        std::fs::write(&in_, "").unwrap();
        std::fs::write(d.join("digest.claude_b.json.stream"), "").unwrap();
        let f = std::fs::File::options().write(true).open(&in_).unwrap();
        f.set_modified(SystemTime::UNIX_EPOCH + Duration::from_millis(since - 60_000)).unwrap();
        assert!(!pipe_fresh(&sf, since));
        f.set_modified(SystemTime::UNIX_EPOCH + Duration::from_millis(since)).unwrap();
        assert!(pipe_fresh(&sf, since));
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn a_queued_message_goes_in_when_the_agent_is_idle() {
        let q = vec![json!({ "id": "q1", "text": "next" })];
        let idle = json!({ "ready": true, "busy": false, "prompt": null, "login": false, "headless": true });
        let with = |patch: Value| {
            let mut s = idle.clone();
            for (k, v) in patch.as_object().unwrap() {
                s[k] = v.clone();
            }
            s
        };
        let busy = Seen { busy: true, ..Default::default() };
        let calm = Seen::default();
        assert!(drain_due(Some(&q), &idle, Some(&busy), 0, 0));
        assert!(drain_due(Some(&q), &idle, Some(&calm), 0, 0));
        assert!(!drain_due(Some(&q), &with(json!({ "prompt": { "question": "ok?" } })), Some(&busy), 0, 0));
        assert!(drain_due(Some(&q), &with(json!({ "window": "antigravity", "prompt": { "kind": "form", "form": [] } })), Some(&calm), 0, 0));
        assert!(!drain_due(Some(&q), &with(json!({ "window": "antigravity", "busy": true, "prompt": { "kind": "form", "form": [] } })), Some(&busy), 0, 0));
        assert!(!drain_due(Some(&q), &with(json!({ "busy": true })), Some(&busy), 0, 0));
        assert!(!drain_due(Some(&q), &with(json!({ "ready": false })), Some(&calm), 0, 0));
        assert!(!drain_due(Some(&q), &with(json!({ "login": true })), Some(&calm), 0, 0));
        assert!(!drain_due(Some(&vec![json!({ "id": "q1", "sending": true }), json!({ "id": "q2" })]), &idle, Some(&busy), 0, 0));
        assert!(!drain_due(Some(&vec![json!({ "id": "q1", "claude": true })]), &idle, Some(&busy), 0, 0));
        assert!(!drain_due(None, &idle, Some(&busy), 0, 0));
        let term = with(json!({ "headless": false }));
        let q2 = vec![json!({ "id": "q2", "text": "two" })];
        assert!(!drain_due(Some(&q2), &term, Some(&calm), 1000 + DRAIN_QUIET_MS, 1001));
        assert!(drain_due(Some(&q2), &term, Some(&calm), 1000 + DRAIN_QUIET_MS, 1000));
        assert!(drain_due(Some(&q2), &term, Some(&busy), 1000, 999));
    }

    #[test]
    fn a_user_line_takes_the_cid_of_the_message_with_its_words() {
        let mut m = CidMatcher::default();
        m.sent("s", Some("c1"), "Hello   there");
        m.sent("s", Some("c2"), "look at this");
        assert_eq!(m.cid_of("s", "u9", "something else"), None);
        assert_eq!(m.cid_of("s", "u1", "hello there").as_deref(), Some("c1"));
        assert_eq!(m.cid_of("s", "u1", "hello there").as_deref(), Some("c1"));
        assert_eq!(m.cid_of("s", "u2", "look at this @/tmp/mtty-attach/a.png").as_deref(), Some("c2"));
        assert_eq!(m.cid_of("t", "u1", "hello there"), None);
    }

    #[test]
    fn a_durable_map_comes_back_after_a_restart() {
        let f = std::env::temp_dir().join(format!("durable-{}-{}.json", std::process::id(), rand::random::<u32>()));
        let mut a = Durable::load(f.clone());
        a.set("cids", "c1", json!(false));
        a.set("cids", "c2", json!(true));
        a.delete("cids", "c1");
        a.flush();
        let b = Durable::load(f.clone());
        assert_eq!(b.maps["cids"].iter().map(|(k, v)| (k.clone(), v.clone())).collect::<Vec<_>>(), vec![("c2".to_string(), json!(true))]);
        let _ = std::fs::remove_file(f);
    }

    #[tokio::test]
    async fn the_sends_of_one_session_go_in_order_and_a_retry_waits() {
        let chain: &'static SendChain = Box::leak(Box::default());
        let log: &'static Mutex<Vec<String>> = Box::leak(Box::default());
        let busy: &'static Mutex<bool> = Box::leak(Box::default());
        let job = |text: &'static str, ms: u64| async move {
            let b = std::mem::replace(&mut *busy.lock_ok(), true);
            log.lock_ok().push(format!("s:{text}:{}", if b { "saw busy" } else { "idle" }));
            nap(ms).await;
            Ok(())
        };
        let (a, _) = chain.send("s", Some("c1"), job("one", 50));
        let (b, _) = chain.send("s", Some("c2"), job("two", 1));
        let (_retry, joined) = chain.send("s", Some("c1"), job("one again", 1));
        assert!(joined);
        assert!(chain.inflight("c1"));
        let _ = a.await;
        let _ = b.await;
        nap(10).await;
        assert_eq!(*log.lock_ok(), vec!["s:one:idle", "s:two:saw busy"]);
        assert!(!chain.inflight("c1"));
        let (bad, joined) = chain.send("s", Some("c3"), async { Err("no".to_string()) });
        assert!(!joined);
        assert_eq!(bad.await, Err("no".to_string()));
        assert_eq!(chain.send("s", Some("c4"), async { Ok(()) }).0.await, Ok(()));
    }
}
