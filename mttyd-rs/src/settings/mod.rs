//! Settings and the system: schedules, skills, MCP servers, agent CLI settings, projects,
//! workspaces and branches, storage and /tmp clean, files (cat, save, open), the system update, tools info,
//! the svc/api/run relays to the app, the phone tools over HTTP (`POST /mcp`), process rules and the fake /proc files.
//! Port of schedules.js, skills.mjs, mcp.mjs, agent-config.mjs, workspaces.js, storage.js, storageinfo.js, tmpclean.js,
//! openpath.js, projecticon.js, system-update.js, procs.js, installed.js, mcp-phone.mjs and those parts of server.js.
//! Owner: the settings worker.

mod agentcfg;
#[allow(dead_code)]
pub(crate) mod common;
mod files;
mod installed;
mod mcpconf;
mod openpath;
pub(crate) mod phone;
#[allow(dead_code)]
mod procs;
pub(crate) mod projecticon;
mod providers;
mod relay;
mod schedules;
mod selfcheck;
#[allow(dead_code)]
mod skills;
mod sound;
mod storage;
mod sysops;
mod sysupdate;
mod tmpclean;
#[allow(dead_code)]
mod workspaces;

use crate::util::LockExt;
use crate::{Hub, Link, Sender};
use anyhow::{Result, anyhow, bail};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use common::jstr;
use schedules::{Schedule, clean_schedule, next_run};
use serde_json::{Map, Value, json};
use std::collections::HashMap;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex as StdMutex, OnceLock};
use std::time::Duration;

/// Most chats that `mcp_states` remembers.
const MCP_STATES_MAX: usize = 256;

/// The state of this module in the hub.
#[derive(Default)]
pub struct State {
    relays: relay::Relays,
    svc_seq: AtomicU64,
    api_seq: AtomicU64,
    run_seq: AtomicU64,
    /// The chat -> the name of its MCP agent (from `initialize`).
    /// Capped at `MCP_STATES_MAX`: the entry used longest ago goes first.
    mcp_states: StdMutex<HashMap<String, (std::time::Instant, String)>>,
    /// Held over each read-modify-write of schedules.json, so two writers (two schedules due in one tick) keep each other's change.
    /// The text is the last error: the 30 s tick logs it once.
    schedules_lock: StdMutex<String>,
    sys: StdMutex<sysops::Sys>,
    storage: OnceLock<Arc<storage::Storage>>,
    /// One scan at a time for each connection: a new one stops sending the old one.
    scans: StdMutex<Vec<(Sender, [Arc<AtomicU64>; 2])>>,
    tmp_cleaning: AtomicBool,
    procs: StdMutex<Option<sysops::ProcState>>,
    tool_memo: StdMutex<HashMap<String, (u64, Value)>>,
    sound: sound::State,
}

impl State {
    fn storage(&self, hub: &Hub) -> Arc<storage::Storage> {
        self.storage.get_or_init(|| storage::Storage::new(&hub.cfg.home, &hub.cfg.conf, Path::new("/tmp"), true)).clone()
    }

    /// The scan counter of this link for kind 0 (folders), 1 (caches) or 2 (safe cleans).
    fn scan_counter(&self, tx: &Sender, kind: usize) -> Arc<AtomicU64> {
        let mut g = self.scans.lock_ok();
        g.retain(|(s, _)| !s.is_closed());
        if let Some((_, c)) = g.iter().find(|(s, _)| s.same_channel(tx)) {
            return c[kind].clone();
        }
        let c: [Arc<AtomicU64>; 2] = Default::default();
        let out = c[kind].clone();
        g.push((tx.clone(), c));
        out
    }
}

// ---- Schedules ----

fn schedules_file(hub: &Hub) -> std::path::PathBuf {
    hub.cfg.conf.join("schedules.json")
}

fn schedules(hub: &Hub) -> Vec<Schedule> {
    crate::util::read_json(&schedules_file(hub)).get("list").and_then(Value::as_array).map(|l| l.iter().filter_map(clean_schedule).collect()).unwrap_or_default()
}

/// Reads the list, lets `f` change it and writes a change back, all under the lock. `f` returns what the caller needs.
fn edit_schedules<T>(hub: &Hub, f: impl FnOnce(&mut Vec<Schedule>) -> T) -> Result<T> {
    let mut last = hub.settings.schedules_lock.lock_ok();
    let res = schedules::edit_file(&schedules_file(hub), f);
    let err = res.as_ref().err().map(|e| format!("{e:#}")).unwrap_or_default();
    if !err.is_empty() && err != *last {
        crate::util::log_error(&hub.cfg.conf, "schedules", &err);
    }
    *last = err;
    res
}

/// The schedules that are due at `now`, each marked as run in the same locked step: a second tick or a wake finds the mark
/// and does not start the schedule again.
fn claim_due(hub: &Hub, now: i64) -> Vec<Schedule> {
    // Not saved: do not start them, or the next tick starts them again.
    edit_schedules(hub, |list| schedules::claim(list, now)).unwrap_or_default()
}

fn schedule_view(hub: &Hub) -> Vec<Value> {
    let now = crate::util::now_ms() as i64;
    schedules(hub)
        .into_iter()
        .map(|s| {
            let next = next_run(&s, now);
            let mut v = serde_json::to_value(&s).unwrap_or(Value::Null);
            v["next"] = json!(next);
            v
        })
        .collect()
}

/// Every client gets each change of the list: the app sets its alarm from it (ScheduleAlarm.kt), also for a change by a CLI.
async fn tell_schedules(hub: &Arc<Hub>) {
    hub.broadcast(json!({ "t": "schedules", "list": schedule_view(hub) })).await;
}

/// A scheduled chat starts as a new chat of the app does (chat only when the agent can), and the done alert of that chat tells
/// the user.
async fn run_schedule(hub: &Arc<Hub>, s: &Schedule) -> Result<()> {
    let now = crate::util::now_ms() as i64;
    edit_schedules(hub, |list| schedules::ran(list, &s.id, now))?;
    start_schedule(hub, s).await
}

/// Starts the chat of a schedule that is already marked as run.
async fn start_schedule(hub: &Arc<Hub>, s: &Schedule) -> Result<()> {
    let kind = if s.harness.starts_with("claude") { "claude" } else { s.harness.as_str() };
    let headless = crate::agents::caps(kind, false).get("chat") == Some(&json!(true));
    let mut args = json!({ "cwd": s.cwd, "harness": s.harness, "headless": headless });
    if let Some(m) = &s.model {
        args["model"] = json!(m);
    }
    // Before the chat: its start can fail, and the app needs the next time for its alarm (the old one is used up).
    tell_schedules(hub).await;
    let since = crate::util::now_ms();
    let name = crate::agents::new_session(hub, &args).await?;
    if crate::chat::ready_soon(hub, &name, 90_000, since).await {
        crate::chat::send(hub, &name, &s.prompt).await?;
        Ok(())
    } else {
        Err(anyhow!("the chat {name} did not get ready in 90 s"))
    }
}

/// Starts each schedule that is due at `now`.
fn spawn_due(hub: &Arc<Hub>, now: i64) {
    for s in claim_due(hub, now) {
        let hub = hub.clone();
        tokio::spawn(async move {
            if let Err(e) = start_schedule(&hub, &s).await {
                // No user waits for this run: say that it failed.
                crate::util::log_error(&hub.cfg.conf, &format!("schedule {}", s.id), &e.to_string());
                let text = format!("Scheduled chat failed\n{}: {e}", s.name.replace('\n', " "));
                relay::phone_api(&hub, "notify", &text, "mtty", "").await;
            }
        });
    }
}

fn with_t(t: &str, v: Value) -> Value {
    let mut o = Map::new();
    o.insert("t".into(), json!(t));
    if let Value::Object(x) = v {
        o.extend(x);
    }
    Value::Object(o)
}

fn sender_reply(tx: &Sender) -> impl Fn(Value) + Send + Sync + 'static {
    let tx = tx.clone();
    move |v: Value| crate::send_json(&tx, v)
}

/// Runs `fut` in the background; an error goes back to the link as `{t: "error", id}`.
fn background(l: &Link, id: Option<Value>, fut: impl std::future::Future<Output = Result<()>> + Send + 'static) {
    let tx = l.tx.clone();
    tokio::spawn(async move {
        if let Err(e) = fut.await {
            crate::send_json(&tx, json!({ "t": "error", "id": id, "error": e.to_string() }));
        }
    });
}

/// A path with a `:line` or `:line:col` end: the path and the line.
fn split_line(p: &str) -> (String, Option<u64>) {
    let digits = |s: &str| !s.is_empty() && s.chars().all(|c| c.is_ascii_digit());
    if let Some((r1, l2)) = p.rsplit_once(':').filter(|(_, l)| digits(l)) {
        if let Some((r0, l1)) = r1.rsplit_once(':').filter(|(_, l)| digits(l)) {
            return (r0.to_string(), l1.parse().ok());
        }
        return (r1.to_string(), l2.parse().ok());
    }
    (p.to_string(), None)
}

/// Messages: svc, api, run (relays), schedules, schedule-*, skills, skill-*, mcp, agent_config,
/// projects, project-*, repos, workspace-*, branches, branch-use, storage-*, tmp-clean*, tools-info, cat, save, open,
/// system, system-update, shells, providers, provider-*, self-check, sound-enable, sound-set.
pub async fn handle(l: &mut Link, t: &str, m: &Value) -> Result<bool> {
    let hub = l.hub.clone();
    let home = hub.cfg.home.clone();
    let id = m.get("id").cloned();
    match t {
        "svc" | "api" | "run" => return Ok(relay::handle(l, t, m).await),
        // Schedules
        "schedules" => l.reply(json!({ "t": "schedules", "list": schedule_view(&hub) })),
        "schedule-save" => {
            let Some(s) = m.get("schedule").and_then(clean_schedule) else { bail!("This schedule cannot run: check the prompt, the folder and the time.") };
            edit_schedules(&hub, |list| schedules::save(list, s, crate::util::now_ms() as i64))?;
            tell_schedules(&hub).await;
        }
        "schedule-remove" => {
            let rid = m.get("id").and_then(Value::as_str).unwrap_or("");
            edit_schedules(&hub, |list| list.retain(|x| x.id != rid))?;
            tell_schedules(&hub).await;
        }
        // An alarm of the app started it (ScheduleAlarm.kt): run what is due now, not at the next 30 s tick.
        "schedule-wake" => spawn_due(&hub, crate::util::now_ms() as i64),
        "schedule-run" => {
            let rid = m.get("id").and_then(Value::as_str).unwrap_or("").to_string();
            let Some(s) = schedules(&hub).into_iter().find(|x| x.id == rid) else { bail!("No such schedule") };
            let h = hub.clone();
            background(l, id, async move { run_schedule(&h, &s).await });
        }
        // The user's own providers: files and the network, beside the queue.
        "providers" | "provider-save" | "provider-remove" | "provider-models" | "provider-test" => {
            let (h, reply, t, m) = (hub.clone(), sender_reply(&l.tx), t.to_string(), m.clone());
            tokio::task::spawn_blocking(move || {
                let r = providers::request(&h.cfg, &t, &m);
                if r.get("saved").is_some() || t == "provider-remove" {
                    h.agents.caches.lock_ok().clear_memo(); // the model lists change
                }
                reply(r);
            });
        }
        "self-check" => selfcheck::run(hub.clone(), l.tx.clone()),
        "sound-enable" | "sound-set" => sound::handle(l, t, m).await,
        // Skills
        "skills" => l.reply(skills::skills_reply(&home, &jstr(m.get("harness").unwrap_or(&Value::Null)))),
        "skill-text" => {
            let file = jstr(m.get("path").unwrap_or(&Value::Null));
            let text = if skills::is_skill_file(&home, &file) { std::fs::read_to_string(&file).ok().map(|t| common::head(&t, 256 * 1024)) } else { None };
            l.reply(json!({ "t": "skill-text", "path": file, "text": text }));
        }
        "skill-command-only" => {
            let file = jstr(m.get("path").unwrap_or(&Value::Null));
            let harness = jstr(m.get("harness").unwrap_or(&Value::Null));
            if !skills::is_skill_file(&home, &file) {
                l.reply(json!({ "t": "skills", "harness": harness, "error": "Not a skill file." }));
            } else {
                match skills::set_command_only(Path::new(&file), m.get("on").is_some_and(mcpconf::truthy)) {
                    Ok(()) => l.reply(skills::skills_reply(&home, &harness)),
                    Err(e) => {
                        let mut r = skills::skills_reply(&home, &harness);
                        r["error"] = json!(e.to_string());
                        l.reply(r);
                    }
                }
            }
        }
        "mcp" => l.reply(with_t("mcp", mcpconf::mcp_request(m, &home))),
        "agent_config" => l.reply(with_t("agent_config", agentcfg::config_request(m, &home))),
        // Projects, workspaces, branches
        "projects" => l.reply(json!({ "t": "projects", "list": sysops::projects(&hub).await })),
        "repos" => {
            let out = common::run_simple("gh", &["repo", "list", "--limit", "200", "--json", "nameWithOwner,isPrivate,description,updatedAt"]).await?;
            l.reply(json!({ "t": "repos", "list": serde_json::from_str::<Value>(&out)? }));
        }
        "project-clone" => {
            let repo = jstr(m.get("repo").unwrap_or(&Value::Null));
            if !sysops::is_repo(&repo) {
                bail!("A repo is owner/name");
            }
            let path = sysops::project_path(&hub, repo.split('/').nth(1).unwrap_or(""))?;
            let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
            if path.exists() {
                bail!("{name} exists already");
            }
            common::run_simple("gh", &["repo", "clone", &repo, &path.display().to_string()]).await?;
            l.reply(json!({ "t": "cloned", "name": name }));
        }
        "project-new" => {
            let name = jstr(m.get("name").unwrap_or(&Value::Null));
            let path = sysops::project_path(&hub, &name)?;
            if path.exists() {
                bail!("{name} exists already");
            }
            std::fs::create_dir(&path)?;
            common::run_simple("git", &["init", "-q", "-b", "main", &path.display().to_string()]).await?;
        }
        "project-trash" => {
            let name = jstr(m.get("name").unwrap_or(&Value::Null));
            let to = sysops::trash_project(&hub, &name, &hub.host_sessions().await)?;
            l.reply(json!({ "t": "trashed", "name": m.get("name"), "to": to }));
        }
        "workspace-add" | "workspace-remove" => {
            let file = hub.cfg.conf.join("workspaces.json");
            let p = jstr(m.get("path").unwrap_or(&Value::Null));
            if t == "workspace-add" { workspaces::add_workspace(&file, &p)?; } else { workspaces::remove_workspace(&file, &p)?; }
            hub.broadcast(json!({ "t": "projects", "list": sysops::projects(&hub).await })).await;
        }
        "workspace-find" => {
            let known: Vec<String> = sysops::projects(&hub).await.iter().filter_map(|p| p["path"].as_str().map(str::to_string)).collect();
            let skip = vec![sysops::projects_dir(&hub).display().to_string(), home.join(".local/share/mtty/worktrees").display().to_string()];
            l.reply(json!({ "t": "workspace-found", "list": workspaces::find_repos(&home.display().to_string(), &known, &skip).await }));
        }
        "branches" => {
            let mut r = json!({ "t": "branches", "path": m.get("path") });
            if let Value::Object(i) = workspaces::branch_info(&jstr(m.get("path").unwrap_or(&Value::Null))).await? {
                r.as_object_mut().unwrap().extend(i);
            }
            l.reply(r);
        }
        "branch-use" => {
            let wt = home.join(".local/share/mtty/worktrees").display().to_string();
            let path = workspaces::use_branch(&jstr(m.get("path").unwrap_or(&Value::Null)), &jstr(m.get("branch").unwrap_or(&Value::Null)), &jstr(m.get("mode").unwrap_or(&Value::Null)), &wt).await?;
            hub.broadcast(json!({ "t": "projects", "list": sysops::projects(&hub).await })).await;
            l.reply(json!({ "t": "branch-ready", "path": path, "branch": m.get("branch") }));
        }
        // Storage
        "storage-caches" | "storage-safe" => {
            let kind = if t == "storage-caches" { 0 } else { 1 };
            let counter = hub.settings.scan_counter(&l.tx, kind);
            let n = counter.fetch_add(1, Ordering::SeqCst) + 1;
            let live: storage::Live = Arc::new(move || counter.load(Ordering::SeqCst) == n);
            let reply = sender_reply(&l.tx);
            let name = t.to_string();
            let send: storage::Send_ = Arc::new(move |r| reply(with_t(&name, r)));
            let st = hub.settings.storage(&hub);
            let fresh = m.get("fresh").is_some_and(mcpconf::truthy);
            let h = hub.clone();
            tokio::spawn(async move {
                match kind {
                    0 => st.storage_caches(send, live, fresh).await,
                    _ => st.storage_safe(&sysops::open_chats(&h).await, send, live).await,
                }
            });
        }
        "storage-clean" => {
            let cid = jstr(m.get("id").unwrap_or(&Value::Null));
            let freed = hub.settings.storage(&hub).storage_clean(&cid, &sysops::open_chats(&hub).await).await?;
            l.reply(json!({ "t": "storage-cleaned", "id": m.get("id"), "freed": freed }));
        }
        "storage-delete" => {
            let (st, path) = (hub.settings.storage(&hub), jstr(m.get("path").unwrap_or(&Value::Null)));
            let freed = tokio::task::spawn_blocking(move || st.storage_delete(&path)).await??;
            l.reply(json!({ "t": "storage-deleted", "path": m.get("path"), "freed": freed }));
        }
        "tmp-clean-state" => l.reply(sysops::tmp_clean_reply(&hub)),
        "tmp-clean" => {
            if let Some(off) = m.get("off").and_then(Value::as_bool) {
                sysops::tmp_clean_save(&hub, vec![("off", json!(off))]);
            }
            if m.get("now").is_some_and(mcpconf::truthy) {
                let (h, tx) = (hub.clone(), l.tx.clone());
                tokio::spawn(async move {
                    sysops::tmp_clean(&h, tmpclean::TMP_AGE_CLOSED, "manual", |mut st| {
                        st["running"] = json!(false);
                        crate::send_json(&tx, st);
                    })
                    .await;
                });
            }
            l.reply(sysops::tmp_clean_reply(&hub));
        }
        "tools-info" => {
            let fresh = m.get("fresh").is_some_and(mcpconf::truthy);
            let (h, tx) = (hub.clone(), l.tx.clone());
            tokio::spawn(async move {
                let mut jobs: Vec<std::pin::Pin<Box<dyn std::future::Future<Output = Value> + Send>>> = Vec::new();
                for a in sysops::installed_agents(&h.cfg.home) {
                    let h2 = h.clone();
                    jobs.push(Box::pin(async move { sysops::tool_agent_info(&h2, a, fresh).await }));
                }
                for id in ["android-builds", "agentadb", "sound"] {
                    let h2 = h.clone();
                    jobs.push(Box::pin(async move { sysops::tool_module_info(&h2, id).await }));
                }
                let tx = &tx;
                futures_util::future::join_all(jobs.into_iter().map(|j| async move { crate::send_json(tx, with_t("tools-info", j.await)) })).await;
            });
        }
        // Files
        "cat" => {
            let dir = l.cwd.clone();
            let file = files::file_path(&jstr(m.get("path").unwrap_or(&Value::Null)), &home, dir.as_deref());
            l.reply(with_t("file", files::read_text_file(&file)?));
        }
        "save" => {
            let p = jstr(m.get("path").unwrap_or(&Value::Null));
            // `force`: the user chose to overwrite a file that changed since the load.
            let mtime = m.get("mtime").and_then(Value::as_i64).filter(|_| !m.get("force").is_some_and(mcpconf::truthy));
            match files::save_text_file(&home, &p, m.get("text").unwrap_or(&Value::Null), mtime) {
                Ok(r) => l.reply(with_t("saved", r)),
                Err(e) => l.reply(json!({ "t": "save-error", "path": m.get("path"), "error": e.to_string(), "conflict": e.to_string() == files::CONFLICT })),
            }
        }
        // Resolves a path that an agent named in a reply (relative to the session folder, ~ or absolute, with an optional :line).
        "open" => {
            let (raw, line) = split_line(&jstr(m.get("path").unwrap_or(&Value::Null)));
            let h = home.display().to_string();
            let base = match m.get("cwd").filter(|c| mcpconf::truthy(c)) {
                Some(c) => skills::normalize(&format!("{h}/{}", c.as_str().unwrap_or(""))).to_string().replace("//", "/"),
                None => h.clone(),
            };
            let base = if m.get("cwd").and_then(Value::as_str).is_some_and(|c| c.starts_with('/')) { skills::normalize(m["cwd"].as_str().unwrap()) } else { base };
            // Also a phone storage path ("Download/x.apk") and a bare file name, found under the folder (openpath).
            let raw2 = raw.clone();
            let Some(full) = tokio::task::spawn_blocking(move || openpath::resolve_named(&raw2, &base, &h, &openpath::RealFs, "/sdcard")).await? else {
                let b = raw.trim_end_matches('/').rsplit('/').next().unwrap_or(&raw);
                bail!("Cannot find {b}. It is not in this chat folder, your home folder or the phone storage.");
            };
            l.reply(json!({ "t": "opened", "path": full, "dir": Path::new(&full).is_dir(), "line": line }));
        }
        // The system
        "system" => l.reply(sysops::system_state(&hub)),
        "system-update" => {
            let h = hub.clone();
            tokio::spawn(async move { sysops::system_update(&h).await });
        }
        "shells" => l.reply(json!({ "t": "shells", "list": sysops::shells().await })),
        _ => return Ok(false),
    }
    Ok(true)
}

/// `POST /mcp`: the phone tools as an MCP server over HTTP (MCP streamable HTTP with no event stream): one JSON-RPC message, a
/// JSON answer. An agent session gives its chat in X-Mtty-Session and the token of mttyd in X-Mtty-Token. It replaces one
/// `mtty-api mcp` node process for each chat. Called for every HTTP request that is no WebSocket upgrade.
pub async fn mcp_http(hub: Arc<Hub>, method: &str, path: &str, headers: &HeaderMap, body: &[u8]) -> Response {
    let end = |code: StatusCode, body: Option<Value>| -> Response {
        match body {
            Some(b) => (code, [("content-type", "application/json")], b.to_string()).into_response(),
            None => code.into_response(),
        }
    };
    if path != "/mcp" {
        return end(StatusCode::NOT_FOUND, None);
    }
    let token = headers.get("x-mtty-token").and_then(|v| v.to_str().ok()).map(str::to_string);
    if headers.contains_key("origin") || !crate::good_token(&hub, token.as_ref()) {
        return end(StatusCode::FORBIDDEN, None);
    }
    if method == "DELETE" {
        return end(StatusCode::OK, None);
    }
    if method != "POST" {
        return end(StatusCode::METHOD_NOT_ALLOWED, None);
    }
    let session = headers.get("x-mtty-session").and_then(|v| v.to_str().ok()).filter(|s| (1..=80).contains(&s.chars().count()) && s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '-'))).unwrap_or("").to_string();
    let Ok(msg) = serde_json::from_slice::<Value>(body) else {
        return end(StatusCode::BAD_REQUEST, Some(json!({ "jsonrpc": "2.0", "id": null, "error": { "code": -32700, "message": "Parse error" } })));
    };
    let mut agent = hub.settings.mcp_states.lock_ok().get_mut(&session).map(|e| { e.0 = std::time::Instant::now(); e.1.clone() }).unwrap_or_default();
    let h = hub.clone();
    let sess = session.clone();
    let api = move |cmd: String, text: String, from: String| -> std::pin::Pin<Box<dyn std::future::Future<Output = Value> + Send>> {
        let (h, sess) = (h.clone(), sess.clone());
        Box::pin(async move { relay::phone_api(&h, &cmd, &text, &from, &sess).await })
    };
    let out = match &msg {
        Value::Array(list) => {
            let mut all = Vec::new();
            for m in list {
                if let Some(r) = phone::handle(m, &api, &mut agent).await {
                    all.push(r);
                }
            }
            if all.is_empty() { None } else { Some(Value::Array(all)) }
        }
        m => phone::handle(m, &api, &mut agent).await,
    };
    {
        let mut g = hub.settings.mcp_states.lock_ok();
        if g.len() >= MCP_STATES_MAX && !g.contains_key(&session) {
            if let Some(old) = g.iter().min_by_key(|(_, v)| v.0).map(|(k, _)| k.clone()) {
                g.remove(&old);
            }
        }
        g.insert(session, (std::time::Instant::now(), agent));
    }
    match out {
        Some(o) => end(StatusCode::OK, Some(o)),
        None => end(StatusCode::ACCEPTED, None),
    }
}

/// Startup work and background jobs: schedules, the /tmp clean, process rules, fake /proc files, CLI links.
pub async fn start(hub: Arc<Hub>) {
    let st = &hub.settings;
    // One port file: a file of the older daemon name goes.
    for f in crate::util::safe_list(&hub.cfg.conf) {
        if f.ends_with(".port") && f != "mttyd.port" {
            let _ = std::fs::remove_file(hub.cfg.conf.join(f));
        }
    }
    sysops::install_cli_links(&hub);
    sysops::ensure_desktop_shell(&hub);
    sysops::ensure_fast_command();
    *st.procs.lock_ok() = Some(sysops::ProcState { table: procs::Table::new(std::process::id(), "/proc"), done: Default::default(), list: vec![], at: 0, actions: vec![] });
    sysops::fake_proc_live(&hub);
    let h = hub.clone();
    tokio::spawn(async move {
        sysops::ensure_git_defaults().await;
        sysops::ensure_npm_prefix(&h).await;
        sysops::ensure_tools().await;
    });
    tokio::spawn(sysops::watch_projects(hub.clone()));
    // Every 30 s a due schedule starts a chat with its prompt. A run that was missed runs once when mttyd is back.
    let h = hub.clone();
    tokio::spawn(async move {
        let mut tick = tokio::time::interval(Duration::from_secs(30));
        tick.tick().await;
        loop {
            tick.tick().await;
            spawn_due(&h, crate::util::now_ms() as i64);
        }
    });
    // The process rules, 5 s after the start and then every 30 s.
    let h = hub.clone();
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_secs(5)).await;
        loop {
            sysops::proc_rules(&h).await;
            tokio::time::sleep(Duration::from_secs(30)).await;
        }
    });
    // /tmp: a minute after the start, then every hour; and when the last session closes (entries an hour old).
    let h = hub.clone();
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_secs(60)).await;
        loop {
            sysops::tmp_clean(&h, tmpclean::TMP_AGE_IDLE, "hourly", |_| {}).await;
            let _ = tokio::task::spawn_blocking(|| crate::delegates::engine::prune(&crate::delegates::engine::delegates_dir(), crate::util::now_ms())).await;
            tokio::time::sleep(Duration::from_secs(3540)).await;
        }
    });
    let h = hub.clone();
    tokio::spawn(async move {
        let mut last = 0usize;
        loop {
            tokio::time::sleep(Duration::from_secs(3)).await;
            let n = h.host_list.lock().await.len(); // `watch_sessions` keeps it new
            if last > 0 && n == 0 {
                sysops::tmp_clean(&h, tmpclean::TMP_AGE_CLOSED, "closed", |_| {}).await;
            }
            last = n;
        }
    });
}
