//! History, search and usage: the saved chats of every agent, their search, the token usage by day, chat sizes and the
//! subagent steps of native stores. Port of stores.js, codex-store.js, opencode-store.js, external.js, search.js,
//! usage.js, usagehistory.js, planusage.js, subagent-stats.js, chatsize.js, agy-subagents.js and those parts of server.js.
//! Owner: the history worker.
//!
//! For the other modules:
//! - `external_now(hub)` and `outside_of(hub, harness, cwd, id)`: the chats that run outside mtty.
//! - `resume_settings`, `claude_last`, `codex_last`, `pi_last`, `opencode_last`, `agy_last` (in `stores`): the model and the effort of a chat.
//! - `plan_view`, `plan_version`, `account_limits`, `remember_limits`, `kept_limits`: the plan limits of the Claude accounts.
//! - `queue_titles` (in `titles`): the chat module asks for a made title of a live chat.
//! - `set_agy_plan`: the agents module hands over the Antigravity plan usage, for `usage-all`.
//! - `natives::CLAUDE_STEPS`: the chat module registers the reader of Claude Code subagent steps.
//! - `usage`, `items`, `agysub`, `search`, `stores`, `planusage`: the pure functions of the ported files.

mod acplists;
pub mod agysub;
mod chats;
pub use chats::{claude_title, saved_title_of};
pub mod db;
pub mod env;
pub mod external;
pub mod items;
pub mod natives;
pub mod planusage;
mod scan;
pub mod search;
pub mod stores;
pub mod timeutil;
pub mod titles;
pub mod usage;
pub mod usagehistory;

use crate::util::LockExt;
use crate::{Hub, Link};
use anyhow::Result;
use env::Env;
use external::Outside;
use planusage::PollState;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::Arc;
use std::sync::Mutex;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

/// A Codex rollout written in the last 30 s with no mtty Codex window in its folder runs elsewhere too: a `codex` with no id
/// on its command line. Claude Code has its process files; the other agents have no file for one chat that tells it.
pub const RECENT_MS: f64 = 30_000.0;
/// The Usage page waits at most this long for the answer of each account.
const USAGE_ALL_WAIT: Duration = Duration::from_secs(8);

#[derive(Default, Clone)]
struct PollEntry {
    state: Option<PollState>,
    busy: bool,
}

/// The Antigravity plan usage, as the agents module keeps it.
#[derive(Default, Clone)]
pub struct AgyPlan {
    pub signed_in: bool,
    pub data: Option<Value>,
    pub stale: bool,
    pub at: i64,
}

#[derive(Default)]
pub struct State {
    /// The heads of the chat files already read (history-index.json).
    index: Mutex<Option<Value>>,
    /// The outside chats, kept for 2 s: History and the session list both ask.
    external: Mutex<Option<(Instant, Arc<HashMap<String, Outside>>)>>,
    /// One usage scan at a time.
    pub(crate) scan: tokio::sync::Mutex<()>,
    plan: Mutex<HashMap<String, PollEntry>>,
    plan_version: AtomicU64,
    /// The last limits of each account (limits.json), read once: mttyd is the only writer.
    limits: Mutex<Option<Value>>,
    limits_written: Mutex<String>,
    agy_plan: Mutex<Option<AgyPlan>>,
    titles: titles::Titles,
    acp_lists: acplists::Lists,
}

fn blocking<T: Send + 'static>(f: impl FnOnce() -> T + Send + 'static) -> impl std::future::Future<Output = T> {
    async move { tokio::task::spawn_blocking(f).await.expect("history job") }
}

/// The History list: the chats of the agents, OpenCode's, with the outside mark, the hidden ones left out.
async fn history_list(hub: &Arc<Hub>) -> Vec<Value> {
    // The ACP session lists refresh in the background: the next History has the new lists.
    acplists::refresh(hub);
    let h = hub.clone();
    let env = Env::of(hub);
    let list = blocking(move || {
        let list = chats::chat_history(&env, &h.history.index, chats::HISTORY_MAX);
        chats::with_open_code_chats(&env, list, chats::HISTORY_MAX)
    }).await;
    // The agents with no title of their own get a made one (in the background): the next History shows it.
    titles::queue_titles(hub, &list);
    let list = with_external(hub, list).await;
    let env = Env::of(hub);
    blocking(move || chats::visible_chats(&env, list)).await
}

/// History with the `external` mark: `{ pid, since }` for a chat that runs outside mtty (pid null: only its file shows it).
async fn with_external(hub: &Arc<Hub>, list: Vec<Value>) -> Vec<Value> {
    let ext = external_now(hub).await;
    let live = hub.sessions().await;
    let held: std::collections::HashSet<String> = live.iter().filter_map(|s| s["chat"].as_str().map(str::to_string)).collect();
    let now = crate::util::now_ms() as f64;
    list.into_iter().map(|mut e| {
        let id = e["id"].as_str().unwrap_or("").to_string();
        if let Some(x) = ext.get(&id) {
            e["external"] = x.json();
            return e;
        }
        let cwd = e["cwd"].as_str().unwrap_or("");
        let busy_here = live.iter().any(|s| s["window"] == "codex" && s["path"] == cwd);
        let modified = e["modified"].as_f64().unwrap_or(0.0);
        if e["harness"] == "codex" && !held.contains(&id) && !busy_here && now - modified < RECENT_MS {
            e["external"] = json!({ "pid": null, "since": modified.round() as i64 });
        }
        e
    }).collect()
}

/// The chats that run outside mtty: conversation id to the process. The root processes of the agent windows are the shells of
/// the host sessions. A shell window is no root: a `claude` that the user starts in it is not the agent of a mtty chat. Kept
/// for 2 s: History and the session list both ask.
pub async fn external_now(hub: &Arc<Hub>) -> Arc<HashMap<String, Outside>> {
    if let Some((at, m)) = hub.history.external.lock_ok().as_ref() {
        if at.elapsed() < Duration::from_secs(2) {
            return m.clone();
        }
    }
    // mttyd itself is a root too: its probes (`claude -p` for the usage and the commands) are not outside chats. The shells of
    // the shell windows end the walk: a job that the user starts there runs outside mtty.
    let hosted = hub.host_sessions().await;
    let pid = |x: &Value| x["pid"].as_i64().filter(|p| *p != 0);
    let mut roots: std::collections::HashSet<i64> = [std::process::id() as i64].into();
    roots.extend(hosted.iter().filter(|x| x["name"] != "shell").filter_map(pid));
    let shells: std::collections::HashSet<i64> = hosted.iter().filter(|x| x["name"] == "shell").filter_map(pid).collect();
    let env = Env::of(hub);
    let map = blocking(move || {
        let dirs: Vec<_> = env.claude_configs().into_iter().map(|c| c.0).collect();
        external::external_chats(&dirs, &roots, &shells, std::path::Path::new("/proc"))
    }).await;
    let map = Arc::new(map);
    *hub.history.external.lock_ok() = Some((Instant::now(), map.clone()));
    map
}

/// A chat that runs outside mtty: `{ pid, since }`, or None. A Codex rollout with no process to name: pid None.
pub async fn outside_of(hub: &Arc<Hub>, harness: &str, cwd: &str, id: &str) -> Option<Outside> {
    if let Some(x) = external_now(hub).await.get(id) {
        return Some(x.clone());
    }
    if harness != "codex" {
        return None;
    }
    let file = env::codex_resume_file(&hub.cfg.home, id)?;
    let m = std::fs::metadata(file).ok()?.modified().ok()?.duration_since(std::time::UNIX_EPOCH).ok()?.as_secs_f64() * 1000.0;
    let live = hub.sessions().await;
    if crate::util::now_ms() as f64 - m < RECENT_MS && !live.iter().any(|s| s["window"] == "codex" && s["path"] == cwd) {
        Some(Outside { pid: None, since: Some(m.round() as i64) })
    } else {
        None
    }
}

/// The model for a new Hermes chat with no pick: that of the last chat, unless the config of Hermes changed after it. The
/// default that Hermes ships costs too much for a small credit.
pub fn hermes_model(hub: &Hub) -> Option<String> {
    let env = Env::of(hub);
    let set = std::fs::metadata(env.home.join(".hermes/config.yaml")).and_then(|m| m.modified()).ok()?;
    let since = set.duration_since(std::time::UNIX_EPOCH).ok()?.as_secs_f64();
    db::with_db(&env.hermes_db(), |db| Ok(stores::hermes_last_model(db, since))).flatten()
}

/// The model and the effort that the chat `id` used last, from the store of its agent: `{ model, effort }`.
pub fn resume_settings(hub: &Hub, harness: &str, cwd: &str, id: &str) -> Value {
    natives::resume_settings(&Env::of(hub), harness, cwd, id)
}

// ---- plan limits ----

fn limits_file(env: &Env) -> std::path::PathBuf {
    env.cache_dir().join("limits.json")
}

/// The last limits of each account, kept on disk: a chat only window writes no status line file, and a restart of mttyd keeps them.
pub fn kept_limits(hub: &Hub) -> Value {
    let mut g = hub.history.limits.lock_ok();
    g.get_or_insert_with(|| { let v = crate::util::read_json(&limits_file(&Env::of(hub))); if v.is_object() { v } else { json!({}) } }).clone()
}

/// Keeps the limits of an account. `at` is the time of the numbers (ms), not of their arrival: an older sample never
/// overwrites a newer one.
pub fn remember_limits(hub: &Hub, harness: &str, five: &Value, seven: &Value, at: i64) {
    if !five.is_object() && !seven.is_object() {
        return;
    }
    let env = Env::of(hub);
    // The writers of limits.json take turns, and each one takes its copy of the limits in its turn: a write of an older
    // copy never comes after a write of a newer one (the poll runs for each account at the same time).
    let mut last = hub.history.limits_written.lock_ok();
    let snapshot = {
        let mut g = hub.history.limits.lock_ok();
        let all = g.get_or_insert_with(|| {
            let v = crate::util::read_json(&limits_file(&env));
            if v.is_object() { v } else { json!({}) }
        });
        if all[harness]["at"].as_i64().is_some_and(|old| at <= old) {
            return;
        }
        let next_five = if five.is_object() { five } else { &Value::Null };
        let next_seven = if seven.is_object() { seven } else { &Value::Null };
        let unchanged = all[harness]["fiveHour"] == *next_five && all[harness]["sevenDay"] == *next_seven;
        all[harness] = json!({ "fiveHour": next_five, "sevenDay": next_seven, "at": at });
        if unchanged {
            return;
        }
        all.clone()
    };
    let data = snapshot.to_string();
    if *last == data {
        return;
    }
    let _ = std::fs::create_dir_all(env.cache_dir());
    if crate::util::write_atomic(&limits_file(&env), data.as_bytes()).is_ok() {
        *last = data;
    }
}

/// The newest plan limits of an agent account, from the kept limits and the status line files of its windows: a new chat shows
/// them before its first request. `except`: the file of the window that asks. `{ fiveHour, sevenDay }` or null.
pub fn account_limits(hub: &Hub, harness: &str, except: Option<&std::path::Path>) -> Value {
    let kept = &kept_limits(hub)[harness];
    let (mut best, mut at) = if kept.is_object() { (json!({ "fiveHour": kept["fiveHour"], "sevenDay": kept["sevenDay"] }), kept["at"].as_i64().unwrap_or(0)) } else { (Value::Null, 0) };
    let status = &hub.cfg.status;
    for f in crate::util::safe_list(status) {
        let path = status.join(&f);
        if !f.ends_with(&format!(".{harness}.json")) || Some(path.as_path()) == except {
            continue;
        }
        let st = crate::util::read_json(&path);
        let m = planusage::status_sample_at(&st);
        if m <= at {
            continue;
        }
        let rl = &st["rate_limits"];
        if rl["five_hour"].is_object() || rl["seven_day"].is_object() {
            best = json!({ "fiveHour": rl["five_hour"], "sevenDay": rl["seven_day"] });
            at = m;
        }
    }
    best
}

/// The poll of an account for `planusage::overlay_usage`: `(data, at, stale)`.
pub fn plan_view(hub: &Hub, harness: &str) -> Option<(Option<Value>, i64, bool)> {
    // Antigravity has its own poll (agents::agy).
    if harness == "antigravity" {
        return hub.history.agy_plan.lock_ok().as_ref().map(|p| (p.data.clone(), p.at, p.stale));
    }
    let g = hub.history.plan.lock_ok();
    let s = g.get(harness)?.state.as_ref()?;
    Some((s.data.clone(), s.at, s.stale))
}

/// Counts up when a poll answer changes what a usage message shows: each reader sends its usage again.
pub fn plan_version(hub: &Hub) -> u64 {
    hub.history.plan_version.load(Ordering::Relaxed)
}

/// The agents module hands over the Antigravity plan usage (its own poll) for the Usage page.
pub fn set_agy_plan(hub: &Hub, plan: AgyPlan) {
    let old = hub.history.agy_plan.lock_ok().replace(plan.clone());
    // A new answer (or a failed one) changes what a usage message shows: each reader sends its usage again.
    if old.as_ref().is_none_or(|o| o.at != plan.at || o.stale != plan.stale) {
        hub.history.plan_version.fetch_add(1, Ordering::Relaxed);
        hub.poke();
    }
}

/// Polls the usage API for one account. The token is read inside `planusage::fetch_plan_usage` and goes nowhere else.
async fn poll_plan_usage(hub: &Arc<Hub>, harness: &str) {
    let old = {
        let mut g = hub.history.plan.lock_ok();
        let e = g.entry(harness.to_string()).or_default();
        if e.busy {
            return;
        }
        e.busy = true;
        e.state.clone()
    };
    /// Ends the poll of the account in every case: a panic in the blocking call must not stop its polls for good.
    struct Busy<'a>(&'a Hub, &'a str, bool);
    impl Drop for Busy<'_> {
        fn drop(&mut self) {
            if self.2 {
                if let Some(e) = self.0.history.plan.lock_ok().get_mut(self.1) {
                    e.busy = false;
                }
            }
        }
    }
    let mut busy = Busy(hub, harness, true);
    let dir = Env::of(hub).config_dir(harness);
    let (status, data) = blocking(move || planusage::fetch_plan_usage(&dir, &planusage::call_usage_api)).await;
    let next = planusage::poll_step(old.as_ref(), status, data, crate::util::now_ms() as i64);
    {
        let mut g = hub.history.plan.lock_ok();
        g.insert(harness.to_string(), PollEntry { state: Some(next.clone()), busy: false });
        busy.2 = false; // the entry says it already; a new poll may run from now on
    }
    // Each answer is newer than a status line that came before it, so each answer counts, even with the same numbers.
    if next.stale != old.as_ref().is_some_and(|o| o.stale) || Some(next.at) != old.as_ref().map(|o| o.at) {
        hub.history.plan_version.fetch_add(1, Ordering::Relaxed);
        hub.poke();
    }
    if status == 200 {
        if let Some(d) = &next.data {
            remember_limits(hub, harness, &d["fiveHour"], &d["sevenDay"], next.at);
        }
    }
}

/// Live plan usage. While an app is connected, mttyd asks the usage API of each signed-in Claude Code account every 30 s
/// (60 s after a 429 or a 401), and at once on `usage-refresh` (the app opens the Usage screen). The answer goes to limits.json
/// and, by `plan_version`, to the usage message of each reader.
async fn poll_plan_all(hub: &Arc<Hub>, force: bool) {
    if hub.clients.lock().await.is_empty() {
        return;
    }
    if force {
        let h = hub.clone();
        tokio::spawn(async move { crate::agents::agy_refresh(&h, true).await });
    }
    let env = Env::of(hub);
    let now = crate::util::now_ms() as i64;
    for a in blocking(move || env.claude_accounts()).await {
        let due = hub.history.plan.lock_ok().get(&a.harness).and_then(|e| e.state.as_ref().map(|s| s.next)).unwrap_or(0);
        if a.signed_in && (force || now >= due) {
            let h = hub.clone();
            tokio::spawn(async move { poll_plan_usage(&h, &a.harness).await });
        }
    }
}

/// The Usage page of all agents: the plan limits of each Claude Code account, Antigravity and Codex, with no chat open. Each
/// signed-in Claude account is asked again now (at most 8 s); an account with no answer shows its kept limits with their time.
/// Codex has no usage API: the limits of its newest chat (its rollout) show.
async fn usage_all(hub: &Arc<Hub>) -> Vec<Value> {
    let env = Env::of(hub);
    let e2 = env.clone();
    let accounts = blocking(move || e2.claude_accounts()).await;
    let tasks: Vec<_> = accounts.iter().filter(|a| a.signed_in).map(|a| { let h = hub.clone(); let n = a.harness.clone(); async move { poll_plan_usage(&h, &n).await } }).collect();
    // A kept Antigravity answer shows at once; the refresh runs in the background.
    let agy = { let h = hub.clone(); let kept = hub.history.agy_plan.lock_ok().as_ref().is_some_and(|a| a.data.is_some());
        async move { if kept { tokio::spawn(async move { crate::agents::agy_refresh(&h, false).await }); } else { crate::agents::agy_refresh(&h, false).await } } };
    let _ = tokio::time::timeout(USAGE_ALL_WAIT, async { futures_util::future::join(futures_util::future::join_all(tasks), agy).await }).await;
    let kept = kept_limits(hub);
    let mut list: Vec<Value> = accounts.iter().map(|a| {
        let poll = hub.history.plan.lock_ok().get(&a.harness).and_then(|e| e.state.clone());
        let k = &kept[&a.harness];
        let pdata = poll.as_ref().and_then(|p| p.data.clone());
        let data = pdata.clone().unwrap_or_else(|| k.clone());
        json!({ "harness": a.harness, "agent": "claude", "name": a.name, "signedIn": a.signed_in, "stale": poll.as_ref().is_some_and(|p| p.stale) || pdata.is_none(),
            "fiveHour": if data["fiveHour"].is_object() { data["fiveHour"].clone() } else { Value::Null }, "sevenDay": if data["sevenDay"].is_object() { data["sevenDay"].clone() } else { Value::Null },
            "windows": pdata.as_ref().map(|d| d["windows"].clone()).filter(|w| w.is_array()).unwrap_or(json!([])),
            "at": poll.as_ref().map(|p| p.at).filter(|a| *a != 0).or(k["at"].as_i64()).unwrap_or(0) })
    }).collect();
    let agy = hub.history.agy_plan.lock_ok().clone();
    if let Some(a) = agy.filter(|a| a.signed_in || a.data.is_some()) {
        let d = a.data.clone().unwrap_or(Value::Null);
        list.push(json!({ "harness": "antigravity", "agent": "antigravity", "name": "Antigravity", "signedIn": a.signed_in, "stale": a.stale || a.data.is_none(),
            "fiveHour": if d["fiveHour"].is_object() { d["fiveHour"].clone() } else { Value::Null }, "sevenDay": if d["sevenDay"].is_object() { d["sevenDay"].clone() } else { Value::Null },
            "windows": if d["windows"].is_array() { d["windows"].clone() } else { json!([]) }, "at": a.at }));
    }
    let codex = blocking(move || {
        // A new chat has no limits before its first reply: the chat before it has them.
        let has = |u: &Value| u["fiveHour"].is_object() || u["sevenDay"].is_object() || u["windows"].as_array().is_some_and(|w| !w.is_empty());
        chats::chat_files(&env).into_iter().filter(|f| f.harness == "codex").take(5).find_map(|f| items::codex_usage(std::path::Path::new(&f.file)).filter(has).map(|u| (u, f.modified)))
    }).await;
    if let Some((cu, modified)) = codex {
        list.push(json!({ "harness": "codex", "agent": "codex", "name": "Codex", "signedIn": true, "stale": true, "fiveHour": cu["fiveHour"], "sevenDay": cu["sevenDay"], "windows": cu["windows"], "at": modified }));
    }
    list
}

fn s(m: &Value, k: &str) -> String {
    match &m[k] { Value::String(x) => x.clone(), Value::Null => String::new(), o => o.to_string() }
}

/// Messages: history, history-peek, history-hide, history-search, chat-size, usage-history, usage-all, usage-refresh, subagent.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let hub = l.hub.clone();
    match t {
        "history" => l.reply(json!({ "t": "history", "list": history_list(&hub).await })),
        "history-peek" => {
            let (harness, id) = (s(m, "harness"), s(m, "id"));
            let env = Env::of(&hub);
            let (h2, i2) = (harness.clone(), id.clone());
            let messages = blocking(move || chats::peek_chat(&env, &h2, &i2)).await;
            l.reply(json!({ "t": "history-peek", "harness": harness, "id": id, "messages": messages }));
        }
        "history-hide" => {
            if let Some(id) = m["id"].as_str().filter(|i| !i.is_empty()) {
                chats::hide_chat(&Env::of(&hub), id);
            }
            l.reply(json!({ "t": "history", "list": history_list(&hub).await }));
        }
        "history-search" => {
            let q = s(m, "q").trim().to_string();
            let n = q.encode_utf16().count();
            if (2..=200).contains(&n) {
                let env = Env::of(&hub);
                let h = hub.clone();
                let mut r = blocking(move || chats::search_chats(&env, &h.history.index, &q)).await;
                let list: Vec<Value> = r["list"].as_array().cloned().unwrap_or_default();
                let env = Env::of(&hub);
                r["list"] = json!(blocking(move || chats::visible_chats(&env, list)).await);
                r["t"] = json!("history-search");
                l.reply(r);
            }
        }
        "chat-size" => {
            let env = Env::of(&hub);
            let (h2, i2) = (s(m, "harness"), s(m, "id"));
            let mut r = blocking(move || chats::chat_size(&env, &h2, &i2)).await;
            r["t"] = json!("chat-size");
            r["id"] = m["id"].clone();
            r["harness"] = m["harness"].clone();
            l.reply(r);
        }
        "usage-history" => {
            let n = m["days"].as_f64().filter(|d| *d != 0.0 && !d.is_nan()).unwrap_or(14.0).clamp(1.0, scan::USAGE_DAYS as f64) as usize;
            let env = Env::of(&hub);
            let _one = hub.history.scan.lock().await;
            let (days, facets) = blocking(move || scan::scan_usage(&env)).await;
            let list = usagehistory::last_days(&days, n, &timeutil::day_of(crate::util::now_ms() as i64));
            let first = list[0]["day"].as_str().unwrap_or("").to_string();
            let refs: Vec<&usagehistory::Facets> = facets.iter().collect();
            let mut r = usagehistory::sum_facets(&refs, &first);
            r["t"] = json!("usage-history");
            r["days"] = json!(list);
            l.reply(r);
        }
        "usage-all" => l.reply(json!({ "t": "usage-all", "list": usage_all(&hub).await })),
        "usage-refresh" => poll_plan_all(&hub, true).await,
        "subagent" => {
            let session = m["session"].as_str().filter(|x| !x.is_empty()).map(str::to_string).or_else(|| l.session.clone()).unwrap_or_default();
            let row = hub.sessions().await.into_iter().find(|x| x["name"] == json!(session));
            let tool = s(m, "tool");
            let mut r = match row {
                Some(row) => natives::subagents_of(&hub, &row, &tool).await?,
                None => natives::none_steps(),
            };
            r["t"] = json!("subagent");
            r["tool"] = m["tool"].clone();
            r["session"] = json!(session);
            l.reply(r);
        }
        _ => return Ok(false),
    }
    Ok(true)
}

/// Background jobs (the plan usage poll). Started once.
pub async fn start(hub: Arc<Hub>) {
    loop {
        tokio::time::sleep(Duration::from_secs(5)).await;
        poll_plan_all(&hub, false).await;
    }
}
