//! Projects, the system update, the Tools page, the /tmp clean loop, the process rules and the work at the start of mttyd.
//! Port of those parts of server.js.

use futures_util::StreamExt;
use crate::util::LockExt;
use super::common::{RunOpts, capture, num, run, run_simple};
use super::installed::{Probe, agent_installed};
use super::storage::{first_version, is_newer};
use super::sysupdate::{Installs, OutputLog, labels_in, step_count, update_script};
use super::tmpclean::{self, Job, Spot};
use super::workspaces::load_workspaces;
use crate::Hub;
use anyhow::{Result, bail};
use serde_json::{Value, json};
use std::collections::HashSet;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;
use tokio::io::AsyncReadExt;
use tokio::process::Command;

pub const NODE_DIR: &str = "$HOME/.local/share/mtty/lfm3";
const PI_PKG: &str = "@earendil-works/pi-coding-agent";
const PI_OLD_PKG: &str = "@mariozechner/pi-coding-agent";
const NPM: &str = "PATH=\"$HOME/.local/share/mtty/lfm3/node/bin:$PATH\" npm";
/// Debian and Ubuntu have no npm that works with new packages: use the official Node.js, shared with the pi install.
const NODE_SETUP: &str = "if [ ! -x \"$HOME/.local/share/mtty/lfm3/node/bin/npm\" ]; then
  echo \"Downloading Node.js.\"
  NODE=$(curl -fsSL https://nodejs.org/dist/latest-v22.x/ | grep -o 'node-v22[0-9.]*-linux-arm64.tar.gz' | head -1)
  mkdir -p \"$HOME/.local/share/mtty/lfm3/node\"
  curl -fsSL \"https://nodejs.org/dist/latest-v22.x/$NODE\" | tar -xz -C \"$HOME/.local/share/mtty/lfm3/node\" --strip-components=1
fi
export PATH=\"$HOME/.local/share/mtty/lfm3/node/bin:$PATH\"";
/// An install script runs from a file, with no stdin.
const OPENCODE_INSTALL: &str = "curl -fsSL https://raw.githubusercontent.com/anomalyco/opencode/refs/heads/dev/install -o /tmp/mtty-opencode-install.sh && bash /tmp/mtty-opencode-install.sh </dev/null";
const OMP_INSTALL: &str = "curl -fsSL https://omp.sh/install -o /tmp/mtty-omp-install.sh && sh /tmp/mtty-omp-install.sh --binary </dev/null";

pub fn projects_dir(hub: &Hub) -> PathBuf {
    hub.cfg.home.join("projects")
}

fn npm_root(home: &Path) -> PathBuf {
    home.join(".local/lib/node_modules")
}

/// The ids of the installed agents, in the order of the agent list.
pub fn installed_agents(home: &Path) -> Vec<&'static str> {
    let path = std::env::var("PATH").unwrap_or_default();
    let exe = |p: &str| Probe { exe: vec![home.join(p)], ..Default::default() };
    let table: Vec<(&'static str, Probe)> = vec![
        ("claude", Probe { exe: vec![home.join(".local/bin/claude")], cmd: Some("claude"), ..Default::default() }),
        ("pi", exe(".local/bin/omp")),
        ("pimono", exe(".local/bin/pi")),
        ("opencode", Probe { exe: vec![home.join(".opencode/bin/opencode")], cmd: Some("opencode"), ..Default::default() }),
        ("codex", Probe { dir: Some(npm_root(home).join("@openai/codex")), ..Default::default() }),
        ("hermes", Probe { exe: vec![home.join(".local/bin/hermes")], cmd: Some("hermes"), ..Default::default() }),
        ("cursor", exe(".local/bin/cursor-agent")),
        ("grok", exe(".local/bin/grok")),
        ("deepseek", Probe { dir: Some(npm_root(home).join("@deepseek-ai/dsh")), ..Default::default() }),
        ("antigravity", Probe { exe: vec![home.join(".local/bin/agy")], cmd: Some("agy"), ..Default::default() }),
    ];
    table.into_iter().filter(|(id, p)| if *id == "pi" { home.join(".local/bin/omp").exists() } else { agent_installed(p, &path) }).map(|(id, _)| id).collect()
}

// ---- Projects ----

fn dir_mtime(p: &Path) -> Option<f64> {
    std::fs::metadata(p).ok().map(|m| m.mtime() as f64 * 1000.0 + m.mtime_nsec() as f64 / 1e6)
}

fn base(p: &Path) -> String {
    p.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default()
}

/// Branch and the count of changed files, from one `git status` call.
async fn git_state(path: &Path) -> Value {
    if !path.join(".git").exists() {
        return Value::Null;
    }
    let p = path.display().to_string();
    // No mtty-fast: it put every git of the list on one core, and its own start cost more than most of them.
    let limit = RunOpts { timeout: Some(Duration::from_secs(30)), ..Default::default() };
    let Ok(out) = run("git", &["-C", &p, "--no-optional-locks", "status", "--porcelain=v1", "-b"], limit).await else { return Value::Null };
    let lines: Vec<&str> = out.split('\n').filter(|l| !l.is_empty()).collect();
    let Some(first) = lines.first() else { return Value::Null };
    let branch = first.strip_prefix("## ").unwrap_or(first).split("...").next().unwrap_or("");
    let branch = branch.strip_prefix("No commits yet on ").unwrap_or(branch);
    json!({ "branch": branch, "changed": lines.len() - 1 })
}

/// A folder of ~/projects with no git of its own that holds git repos (~/projects/mtty with mtty, mtty-sync, ...) is a group.
/// Its main repo has the name of the folder; with no such repo, the folder itself is the main choice. None: not a group.
fn repo_group(dir: &Path) -> Option<(Option<PathBuf>, Vec<PathBuf>)> {
    if dir.join(".git").exists() {
        return None;
    }
    let rd = std::fs::read_dir(dir).ok()?;
    let repos: Vec<PathBuf> = rd.filter_map(|e| e.ok()).filter(|e| e.file_type().map(|t| t.is_dir()).unwrap_or(false) && !e.file_name().to_string_lossy().starts_with('.') && e.path().join(".git").exists()).map(|e| e.path()).collect();
    if repos.is_empty() {
        return None;
    }
    let main = repos.iter().find(|r| base(r) == base(dir)).cloned();
    Some((main, repos))
}

pub async fn projects(hub: &Arc<Hub>) -> Vec<Value> {
    let pdir = projects_dir(hub);
    let _ = std::fs::create_dir_all(&pdir);
    let paths: Vec<PathBuf> = std::fs::read_dir(&pdir)
        .map(|rd| rd.filter_map(|e| e.ok()).filter(|e| e.file_type().map(|t| t.is_dir()).unwrap_or(false) && !e.file_name().to_string_lossy().starts_with('.')).map(|e| e.path()).collect())
        .unwrap_or_default();
    let pset: Vec<String> = paths.iter().map(|p| p.display().to_string()).collect();
    let saved: Vec<PathBuf> = load_workspaces(&hub.cfg.conf.join("workspaces.json")).into_iter().filter(|p| !pset.contains(p)).map(PathBuf::from).collect();
    let all: Vec<(PathBuf, bool)> = paths.into_iter().map(|p| (p, false)).chain(saved.into_iter().map(|p| (p, true))).collect();
    // A folder can go between the read of the list and its stat (moved, or a saved workspace deleted): it is not in the list.
    let work = all.into_iter().filter_map(|(dir, own)| dir_mtime(&dir).map(|m| (dir, own, m))).map(|(dir, own, modified)| async move {
        let group = if own { None } else { repo_group(&dir) };
        // A group of repos is one project: a new chat opens in its main repo, the other repos are a choice under it.
        let path = group.as_ref().and_then(|g| g.0.clone()).unwrap_or_else(|| dir.clone());
        let repos: Option<Vec<Value>> = match &group {
            Some((_, rs)) => {
                let mut v = Vec::new();
                for r in rs.iter().filter(|r| **r != path) {
                    v.push(json!({ "name": base(r), "path": r.display().to_string(), "git": git_state(r).await }));
                }
                Some(v)
            }
            None => None,
        };
        // It walks the project: not on the two async threads.
        let (p, d) = (path.clone(), group.is_some().then(|| dir.clone()));
        let icon = tokio::task::spawn_blocking(move || super::projecticon::project_icon(&p).or_else(|| d.and_then(|d| super::projecticon::project_icon(&d)))).await.ok().flatten();
        let mut o = serde_json::Map::new();
        o.insert("name".into(), json!(base(&dir)));
        o.insert("path".into(), json!(path.display().to_string()));
        o.insert("git".into(), git_state(&path).await);
        o.insert("modified".into(), num(modified));
        o.insert("saved".into(), json!(own));
        if let Some(i) = icon {
            o.insert("icon".into(), json!(i));
        }
        if group.is_some() {
            o.insert("dir".into(), json!(dir.display().to_string()));
            o.insert("repos".into(), json!(repos));
        }
        Value::Object(o)
    });
    // Four at a time: one git for each repo at once is too much for a phone.
    let mut list: Vec<Value> = futures_util::stream::iter(work).buffered(4).collect().await;
    list.sort_by(|a, b| b["modified"].as_f64().partial_cmp(&a["modified"].as_f64()).unwrap_or(std::cmp::Ordering::Equal));
    list
}

fn word_start(c: char) -> bool {
    c.is_ascii_alphanumeric() || c == '_'
}

/// A project name uses letters, digits, ".", "_" and "-" only.
pub fn project_path(hub: &Hub, name: &str) -> Result<PathBuf> {
    let ok = name.chars().next().is_some_and(word_start) && name.chars().count() <= 64 && name.chars().all(|c| word_start(c) || c == '.' || c == '-');
    if !ok {
        bail!("A project name uses letters, digits, \".\", \"_\" and \"-\" only");
    }
    Ok(projects_dir(hub).join(name))
}

/// owner/name: no leading "-": the name goes to gh as an argument.
pub fn is_repo(s: &str) -> bool {
    let Some((o, n)) = s.split_once('/') else { return false };
    o.chars().next().is_some_and(word_start) && o.chars().all(|c| word_start(c) || c == '.' || c == '-') && !n.is_empty() && n.chars().all(|c| word_start(c) || c == '.' || c == '-')
}

/// `2026-12-03T10-20-30-123Z`: an ISO time with ":" and "." made "-".
fn iso_file_time() -> String {
    chrono::Utc::now().format("%Y-%m-%dT%H-%M-%S-%3fZ").to_string()
}

/// Trash moves the folder out of ~/projects. Nothing is deleted. `sessions` is the host list: a folder that holds an open
/// session (also in a folder below) stays.
pub fn trash_project(hub: &Hub, name: &str, sessions: &[Value]) -> Result<String> {
    let path = project_path(hub, name)?;
    if !path.exists() {
        bail!("no project {name}");
    }
    let real = |p: &Path| std::fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
    let dir = real(&path);
    if sessions.iter().filter_map(|s| s["cwd"].as_str()).any(|c| real(Path::new(c)).starts_with(&dir)) {
        bail!("This project has an open chat. Close the chat first.");
    }
    let trash = hub.cfg.home.join(".local/share/mtty/trash");
    std::fs::create_dir_all(&trash)?;
    let to = trash.join(format!("{name}-{}", iso_file_time()));
    std::fs::rename(&path, &to)?;
    Ok(to.display().to_string())
}

// ---- The system update ----

#[derive(Default)]
pub struct Sys {
    pub running: bool,
    pub line: String,
    pub step: i64,
    pub steps: i64,
    pub error: Option<String>,
    pub log: Vec<String>,
}

pub fn system_state(hub: &Hub) -> Value {
    let s = hub.settings.sys.lock_ok();
    json!({ "t": "system", "running": s.running, "line": if s.running { s.line.clone() } else { String::new() }, "error": s.error, "step": if s.running { s.step } else { 0 }, "steps": if s.running { s.steps } else { 0 }, "log": s.log })
}

/// Update everything in the Linux system: the distro packages, then each installed agent.
pub async fn system_update(hub: &Arc<Hub>) {
    {
        let mut s = hub.settings.sys.lock_ok();
        if s.running {
            return;
        }
        *s = Sys { running: true, line: "Starting".into(), ..Default::default() };
    }
    hub.broadcast(system_state(hub)).await;
    let have = installed_agents(&hub.cfg.home);
    let (script, labels) = update_script(&have, &Installs { opencode_install: OPENCODE_INSTALL, omp_install: OMP_INSTALL, npm: NPM, pi_pkg: PI_PKG });
    // pacman and dnf have one step, apt two: count the steps of the package manager in use.
    let apt = capture("sh", &["-c", "command -v apt-get"], None, &[]).await.code == 0;
    hub.settings.sys.lock_ok().steps = step_count(&labels, apt);
    let spawned = Command::new("sh").args(["-c", &script]).env("NO_COLOR", "1").stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped()).kill_on_drop(true).spawn();
    let mut child = match spawned {
        Ok(c) => c,
        Err(e) => {
            *hub.settings.sys.lock_ok() = Sys { error: Some(e.to_string()), ..Default::default() };
            hub.broadcast(system_state(hub)).await;
            return;
        }
    };
    let out = Arc::new(std::sync::Mutex::new((OutputLog::new(80), String::new())));
    let timer = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let mut readers = Vec::new();
    for mut o in [child.stdout.take().map(|o| Box::new(o) as Box<dyn tokio::io::AsyncRead + Unpin + Send>), child.stderr.take().map(|o| Box::new(o) as Box<dyn tokio::io::AsyncRead + Unpin + Send>)].into_iter().flatten() {
        let (hub, out, labels, timer) = (hub.clone(), out.clone(), labels.clone(), timer.clone());
        readers.push(tokio::spawn(async move {
            let mut b = [0u8; 4096];
            while let Ok(n) = o.read(&mut b).await {
                if n == 0 {
                    break;
                }
                let last = {
                    let mut g = out.lock_ok();
                    let ended = g.0.push(&String::from_utf8_lossy(&b[..n]));
                    let mut s = hub.settings.sys.lock_ok();
                    if !s.running {
                        continue;
                    }
                    s.step += labels_in(&labels, &ended) as i64;
                    s.log = g.0.lines();
                    g.1 = g.0.last();
                    g.1.clone()
                };
                if last.is_empty() {
                    continue;
                }
                hub.settings.sys.lock_ok().line = last.chars().take(120).collect();
                // Many lines come at once: tell the app at most 4 times a second.
                if !timer.swap(true, Ordering::SeqCst) {
                    let (hub, timer) = (hub.clone(), timer.clone());
                    tokio::spawn(async move {
                        tokio::time::sleep(Duration::from_millis(250)).await;
                        timer.store(false, Ordering::SeqCst);
                        hub.broadcast(system_state(&hub)).await;
                    });
                }
            }
        }));
    }
    let status = child.wait().await;
    for r in readers {
        let _ = r.await;
    }
    let last = out.lock_ok().1.clone();
    {
        let mut s = hub.settings.sys.lock_ok();
        s.running = false;
        s.error = if status.ok().and_then(|s| s.code()) == Some(0) { None } else { Some(if last.is_empty() { "The update failed".into() } else { last }) };
    }
    hub.broadcast(system_state(hub)).await;
}

pub async fn shells() -> Vec<&'static str> {
    let mut out = Vec::new();
    for s in ["fish", "bash"] {
        if capture("sh", &["-c", &format!("command -v {s}")], None, &[]).await.code == 0 {
            out.push(s);
        }
    }
    out
}

// ---- The Tools page ----

pub(super) fn tool_bin(id: &str) -> Option<&'static str> {
    Some(match id {
        "claude" => "claude", "pi" => "omp", "pimono" => "pi", "opencode" => "opencode", "codex" => "codex", "hermes" => "hermes",
        "cursor" => "cursor-agent", "grok" => "grok", "deepseek" => "dsh", "antigravity" => "agy",
        _ => return None,
    })
}

fn tool_npm(id: &str) -> Option<&'static str> {
    Some(match id {
        "codex" => "@openai/codex", "pimono" => PI_PKG, "grok" => "@xai-official/grok", "deepseek" => "@deepseek-ai/dsh@latest",
        _ => return None,
    })
}

fn tool_paths(home: &Path, id: &str) -> Vec<PathBuf> {
    let r = npm_root(home);
    match id {
        "claude" => vec![home.join(".local/share/claude")],
        "opencode" => vec![home.join(".opencode")],
        "hermes" => vec![home.join(".hermes/hermes-agent")],
        "cursor" => vec![home.join(".local/share/cursor-agent")],
        "grok" => vec![home.join(".grok")],
        "pi" => vec![home.join(".local/bin/omp")],
        "codex" => vec![r.join("@openai/codex")],
        "pimono" => vec![r.join(PI_PKG)],
        "deepseek" => vec![r.join("@deepseek-ai/dsh")],
        "antigravity" => vec![home.join(".local/bin/agy"), home.join(".gemini/antigravity-cli")],
        _ => vec![],
    }
}

/// A sign-in that a file shows: only that the file exists, never its content. None: mttyd cannot tell.
pub(super) fn tool_signed_in(home: &Path, id: &str) -> Value {
    match id {
        "claude" => json!(claude_signed_in(&home.join(".claude"))),
        "deepseek" => json!(std::fs::read_to_string(home.join(".dsh/.env")).is_ok_and(|t| t.lines().any(|l| l.strip_prefix("DEEPSEEK_API_KEY=").is_some_and(|v| v.chars().next().is_some_and(|c| !c.is_whitespace()))))),
        "codex" => json!(home.join(".codex/auth.json").exists()),
        "opencode" => json!(home.join(".local/share/opencode/auth.json").exists()),
        "antigravity" => json!(std::fs::metadata(home.join(".gemini/antigravity-cli/antigravity-oauth-token")).is_ok_and(|m| m.len() > 0)),
        _ => Value::Null,
    }
}

/// Only the file is there: mttyd does not read a login file of an agent.
fn claude_signed_in(config_dir: &Path) -> bool {
    if std::env::var("ANTHROPIC_API_KEY").is_ok_and(|v| !v.is_empty()) {
        return true;
    }
    let settings = crate::util::read_json(&config_dir.join("settings.json"));
    let set = |k: &str| settings.pointer(&format!("/env/{k}")).is_some_and(super::mcpconf::truthy);
    set("ANTHROPIC_AUTH_TOKEN") || set("ANTHROPIC_API_KEY") || config_dir.join(".credentials.json").exists()
}

pub async fn tool_agent_info(hub: &Arc<Hub>, id: &str, fresh: bool) -> Value {
    if let Some((at, v)) = hub.settings.tool_memo.lock_ok().get(id) {
        if !fresh && crate::util::now_ms() - at < 600_000 {
            return v.clone();
        }
    }
    let home = &hub.cfg.home;
    let shell = |cmd: String| async move { capture("timeout", &["30", "sh", "-c", &format!("PATH=\"$HOME/.local/bin:$HOME/.opencode/bin:{NODE_DIR}/node/bin:$PATH\"; {cmd}")], None, &[]).await.text };
    let ver = async { match tool_bin(id) { Some(b) => shell(format!("{b} --version 2>&1 | head -1")).await, None => String::new() } };
    let newest = async { match tool_npm(id) { Some(p) => shell(format!("npm view {p} version 2>/dev/null | tail -1")).await, None => String::new() } };
    let bytes = async {
        let st = hub.settings.storage(hub);
        let mut n = 0;
        for p in tool_paths(home, id) {
            n += st.path_bytes(&p.display().to_string(), false).await;
        }
        n
    };
    let (ver, newest, bytes) = tokio::join!(ver, newest, bytes);
    let version = first_version(&ver);
    let latest = first_version(&newest);
    let info = json!({ "kind": "agent", "id": id, "version": version, "latest": latest, "update": is_newer(latest.as_deref(), version.as_deref()), "signedIn": tool_signed_in(home, id), "bytes": bytes });
    hub.settings.tool_memo.lock_ok().insert(id.to_string(), (crate::util::now_ms(), info.clone()));
    info
}

/// The modules (Settings, Advanced, Developer tools): their size on disk, and the version of the Android build tools.
pub async fn tool_module_info(hub: &Arc<Hub>, id: &str) -> Value {
    let home = &hub.cfg.home;
    let paths: Vec<PathBuf> = match id {
        "android-builds" => vec![home.join("android-sdk"), "/usr/lib/jvm/java-21-openjdk-arm64".into()],
        "agentadb" => vec![home.join(".local/share/agentADB")],
        _ => vec![],
    };
    let st = hub.settings.storage(hub);
    let mut bytes = 0;
    for p in paths.iter().filter(|p| p.exists()) {
        bytes += st.path_bytes(&p.display().to_string(), false).await;
    }
    let mut version = Value::Null;
    if id == "android-builds" {
        let mut l = crate::util::safe_list(&home.join("android-sdk/build-tools"));
        l.sort();
        version = l.pop().map(Value::from).unwrap_or(Value::Null);
    }
    json!({ "kind": "module", "id": id, "version": version, "latest": null, "update": false, "signedIn": null, "bytes": bytes })
}

// ---- The /tmp clean ----

fn tmp_clean_state(hub: &Hub) -> serde_json::Map<String, Value> {
    let mut o = serde_json::Map::new();
    o.insert("off".into(), json!(false));
    o.insert("last".into(), Value::Null);
    if let Value::Object(f) = crate::util::read_json(&hub.cfg.conf.join("tmp-clean.json")) {
        o.extend(f);
    }
    o
}

pub fn tmp_clean_reply(hub: &Hub) -> Value {
    let mut o = tmp_clean_state(hub);
    o.insert("t".into(), json!("tmp-clean"));
    o.insert("running".into(), json!(hub.settings.tmp_cleaning.load(Ordering::SeqCst)));
    Value::Object(o)
}

pub fn tmp_clean_save(hub: &Hub, patch: Vec<(&str, Value)>) {
    let mut o = tmp_clean_state(hub);
    for (k, v) in patch {
        o.insert(k.into(), v);
    }
    let _ = crate::util::write_atomic(&hub.cfg.conf.join("tmp-clean.json"), Value::Object(o).to_string().as_bytes());
}

/// The other folders that the clean empties (tmpclean clean_spot). Claude Code makes a session-env folder for each session and
/// never removes it (thousands of empty folders that each sync scan walks). The status files of closed sessions (the stream, the
/// error log, the input pipe) stay a week. The .deb files of apt wait until no apt or dpkg runs.
fn leftover_spots(hub: &Hub, open: &[String], chats: &[String]) -> Vec<Job> {
    const DAY: f64 = 24.0 * 3600.0 * 1000.0;
    const HOUR: f64 = 3600.0 * 1000.0;
    let home = &hub.cfg.home;
    let status = hub.cfg.status.display().to_string();
    let mut claude: Vec<String> = vec![home.join(".claude").display().to_string()];
    if let Some(a) = crate::util::read_json(&hub.cfg.conf.join("claude-accounts.json")).get("accounts").and_then(Value::as_array) {
        for x in a {
            if let Some(d) = x.get("dir").and_then(Value::as_str) {
                let d = d.strip_prefix("$HOME").or_else(|| d.strip_prefix('~')).map(|r| format!("{}{r}", home.display())).unwrap_or(d.to_string());
                if !claude.contains(&d) {
                    claude.push(d);
                }
            }
        }
    }
    let open_keep: Vec<String> = open.iter().map(|n| format!("{n}.")).collect();
    let tmp_leftovers = |n: &str| n.starts_with("mtty-acp-auth-") || n.ends_with(".apk") || (n.ends_with(".log") && n[..n.len() - 4].contains("build")) || (n.starts_with("kotlin-daemon") && n.ends_with(".log") && n.len() >= 17);
    let mut jobs: Vec<Job> = claude.into_iter().map(|d| Job::Dir(Spot { dir: format!("{d}/session-env"), max_age: DAY, keep: chats.to_vec(), ..Default::default() })).collect();
    jobs.extend([
        Job::Dir(Spot { dir: status.clone(), max_age: 7.0 * DAY, keep: open_keep.clone(), ..Default::default() }),
        Job::Dir(Spot { dir: "/var/cache/apt/archives".into(), max_age: HOUR, only: Some(|n| n.ends_with(".deb")), busy: Some("/var/lib/dpkg".into()), ..Default::default() }),
        // Build and tool leftovers in /tmp that the 6 h clean keeps too long, and a lock file that no process holds.
        Job::Dir(Spot { dir: "/tmp".into(), max_age: HOUR, only: Some(tmp_leftovers), ..Default::default() }),
        Job::Dir(Spot { dir: "/tmp".into(), max_age: HOUR, only: Some(|n| n.ends_with(".lock")), locks: true, ..Default::default() }),
        Job::Dir(Spot { dir: home.join(".cache/mtty").display().to_string(), max_age: DAY, only: Some(|n| n.ends_with(".cpuprofile")), ..Default::default() }),
        Job::Dir(Spot { dir: status, max_age: HOUR, empty: true, keep: open_keep, ..Default::default() }),
        Job::Log { log: "/var/log/dpkg.log".into(), max: 1024 * 1024, busy: Some("/var/lib/dpkg".into()) },
    ]);
    jobs
}

pub async fn open_chats(hub: &Arc<Hub>) -> super::storage::OpenChats {
    let open = hub.sessions().await;
    let all = |k: &str| open.iter().filter_map(|x| x[k].as_str().filter(|c| !c.is_empty()).map(str::to_string)).collect();
    super::storage::OpenChats { sessions: all("name"), chats: all("chat") }
}

/// Cleans /tmp of entries untouched for `max_age` ms (`why`: hourly, closed or manual). `done` gets the new state.
pub async fn tmp_clean(hub: &Arc<Hub>, max_age: f64, why: &str, done: impl FnOnce(Value)) {
    if why != "manual" && tmp_clean_state(hub).get("off") == Some(&json!(true)) {
        return;
    }
    // "Clean now" waits for a clean that runs, then does its own: the app waits for the message of `done`.
    while hub.settings.tmp_cleaning.swap(true, Ordering::SeqCst) {
        if why != "manual" {
            return;
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
    // The folders of the open chats in /tmp/claude-0 have the session id of the chat as their name: they stay.
    let super::storage::OpenChats { sessions, chats } = open_chats(hub).await;
    let spots = leftover_spots(hub, &sessions, &chats);
    let names: HashSet<String> = chats.into_iter().collect();
    let r = tokio::task::spawn_blocking(move || tmpclean::clean_all("/tmp", max_age, &names, &spots, crate::util::now_ms() as f64)).await;
    hub.settings.tmp_cleaning.store(false, Ordering::SeqCst);
    match r {
        Ok(c) => tmp_clean_save(hub, vec![("last", json!({ "count": c.count, "bytes": c.bytes, "at": c.at, "why": why }))]),
        Err(e) => eprintln!("mttyd: tmp clean: {e}"),
    }
    done(tmp_clean_reply(hub));
}

// ---- The process rules and the fake /proc files ----

pub struct ProcState {
    pub table: super::procs::Table,
    pub done: HashSet<u32>,
    pub list: Vec<super::procs::Proc>,
    pub at: u64,
    pub actions: Vec<(u64, String, String)>,
}

fn proc_sample(ps: &mut ProcState) {
    let now = crate::util::now_ms();
    ps.list = ps.table.sample(now);
    ps.at = now;
    let live: HashSet<u32> = ps.list.iter().map(|p| p.pid).collect();
    ps.done.retain(|p| live.contains(p));
}

/// The rules run every 30 s.
pub async fn proc_rules(hub: &Arc<Hub>) {
    let h = hub.clone();
    let notes = tokio::task::spawn_blocking(move || {
        use super::procs::{lower, mem_info, plan, stop};
        let mem = mem_info(&std::fs::read_to_string("/proc/meminfo").unwrap_or_default());
        let mut notes: Vec<String> = Vec::new();
        let mut g = h.settings.procs.lock_ok();
        let Some(ps) = g.as_mut() else { return notes };
        proc_sample(ps);
        let acts = plan(&ps.list, &mem, &ps.done);
        for a in acts {
            let Some(p) = ps.list.iter().find(|x| x.pid == a.pid).cloned() else { continue };
            if a.what == "stop" {
                if !stop(p.pid, p.start, "/proc") {
                    continue;
                }
                ps.actions.insert(0, (crate::util::now_ms(), p.name.clone(), a.why.clone()));
                ps.actions.truncate(20);
                if a.why.starts_with("low memory") {
                    notes.push(format!("Low memory\nmtty stopped the {} ({} MB) so that Android does not close the app.", p.name, (p.rss as f64 / 1048576.0).round()));
                }
            } else {
                lower(p.pid);
                ps.done.insert(p.pid);
            }
        }
        notes
    })
    .await
    .unwrap_or_default();
    for n in notes {
        super::relay::phone_api(hub, "notify", &n, "mtty", "").await;
    }
}

/// The app binds fake /proc files that it writes once (Android does not let it read the real ones): mttyd keeps them live, so
/// top, ps, uptime and load show the real time and load. Only a fake file (a plain file with text) is written.
pub fn fake_proc_live(hub: &Arc<Hub>) {
    let Ok(st) = std::fs::metadata("/proc/uptime") else { return };
    let Some(up) = std::fs::read_to_string("/proc/uptime").ok().and_then(|t| t.split_whitespace().next().and_then(|x| x.parse::<f64>().ok())) else { return };
    if !st.is_file() || st.len() == 0 || up <= 0.0 {
        return;
    }
    let stat = std::fs::read_to_string("/proc/stat").unwrap_or_default();
    let cpu: Vec<f64> = stat.lines().find(|l| l.starts_with("cpu ")).map(|l| l[4..].split_whitespace().filter_map(|x| x.parse().ok()).collect()).unwrap_or_default();
    let btime = stat.lines().find_map(|l| l.strip_prefix("btime ").and_then(|x| x.trim().parse::<u64>().ok())).unwrap_or(0);
    // The CPU times go on from the file: a restart of mttyd does not make them go back.
    let g = |i: usize| cpu.get(i).copied().unwrap_or(0.0);
    let cpus = (unsafe { libc::sysconf(libc::_SC_NPROCESSORS_CONF) }).max(1) as usize;
    let up_at = st.mtime() as f64 * 1000.0 + st.mtime_nsec() as f64 / 1e6;
    let mut fake = super::procs::FakeProc::new(up_at, up, cpus, btime, g(0) + g(1) + g(2), g(3));
    let hub = hub.clone();
    tokio::spawn(async move {
        loop {
            let h = hub.clone();
            fake = match tokio::task::spawn_blocking(move || {
                let t = {
                    let mut gd = h.settings.procs.lock_ok();
                    match gd.as_mut() {
                        Some(ps) => {
                            if crate::util::now_ms() - ps.at >= 5000 {
                                proc_sample(ps);
                            }
                            fake.texts(&ps.list.clone(), crate::util::now_ms())
                        }
                        None => fake.texts(&[], crate::util::now_ms()),
                    }
                };
                for (path, text) in [("/proc/uptime", &t.uptime), ("/proc/loadavg", &t.loadavg), ("/proc/stat", &t.stat)] {
                    use std::io::Write;
                    if let Ok(mut f) = std::fs::OpenOptions::new().read(true).write(true).open(path) {
                        let _ = f.write_all(text.as_bytes());
                        let _ = f.set_len(text.len() as u64);
                    }
                }
                fake
            })
            .await
            {
                Ok(f) => f,
                Err(_) => break,
            };
            tokio::time::sleep(Duration::from_secs(10)).await;
        }
    });
}

// ---- The work at the start ----

fn link_dir() -> String {
    std::env::var("MTTY_LINK_DIR").unwrap_or_else(|_| "/usr/local/bin".into())
}

fn write_exec(path: &str, text: &str) {
    if std::fs::read_to_string(path).is_ok_and(|t| t == text) {
        return;
    }
    if std::fs::write(path, text).is_ok() {
        let _ = std::fs::set_permissions(path, std::os::unix::fs::PermissionsExt::from_mode(0o755));
    }
}

/// The `mtty-<name>` commands are links to this binary: it runs the command named by the link (cli::which). `systemctl` and
/// `journalctl` are small scripts that name themselves, as /usr/local/bin comes before /usr/bin.
pub fn install_cli_links(hub: &Hub) {
    let Ok(exe) = std::env::current_exe() else { return };
    // MTTY_LINK_DIR is for tests: they must not replace the commands of the real system.
    let bin = std::env::var("MTTY_LINK_DIR").unwrap_or_else(|_| "/usr/local/bin".into());
    let bin = bin.as_str();
    for name in ["svc", "screen", "run", "api", "browser", "help", "delegate", "systemctl"] {
        let link = format!("{bin}/mtty-{name}");
        if std::fs::read_link(&link).is_ok_and(|t| t == exe) {
            continue;
        }
        let _ = std::fs::remove_file(&link);
        let _ = std::os::unix::fs::symlink(&exe, &link);
    }
    for name in ["systemctl", "journalctl"] {
        let link = format!("{bin}/{name}");
        if std::fs::read_link(&link).is_ok_and(|t| t == exe) {
            continue;
        }
        let _ = std::fs::remove_file(&link);
        let _ = std::os::unix::fs::symlink(&exe, &link);
    }
    let as_user = hub.cfg.dir.join("mtty-as-user.sh");
    if as_user.exists() {
        let _ = std::fs::copy(&as_user, format!("{bin}/mtty-as-user"));
        let _ = std::fs::set_permissions(format!("{bin}/mtty-as-user"), std::os::unix::fs::PermissionsExt::from_mode(0o755));
    }
    // Modules: big optional installs (mttyd/modules/<id>.sh). `mtty-module` lists them and runs one.
    let dir = hub.cfg.dir.join("modules");
    write_exec(
        &format!("{bin}/mtty-module"),
        &format!("#!/bin/sh\n# mtty-module list | install <id>\ndir='{}'\ncase \"$1\" in\n  list) for f in \"$dir\"/*.sh; do printf '%s\\t%s\\n' \"$(basename \"$f\" .sh)\" \"$(sed -n '2s/^# *//p' \"$f\")\"; done ;;\n  install) [ -f \"$dir/$2.sh\" ] || {{ echo \"no module: $2\" >&2; exit 1; }}; exec sh \"$dir/$2.sh\" ;;\n  *) echo \"usage: mtty-module list | install <id>\"; exit 1 ;;\nesac\n", dir.display()),
    );
}

/// The terminal of the desktop (Konsole, the XFCE terminal) starts $SHELL, and the desktop sets it to this script: the same
/// shell, PATH, IS_SANDBOX and hooks as a mtty window. Written at each start, so it follows mttyd.
pub fn ensure_desktop_shell(hub: &Hub) {
    let cmd = crate::harness::user_shell(Some("fish"), true, true, &hub.cfg.dir.join("shell"));
    write_exec(&format!("{}/mtty-shell", link_dir()), &format!("#!/bin/sh\n# Written by mttyd: the shell of a mtty window, for the terminal of the desktop.\n{cmd}\n"));
}

/// Finds the CPU core index with the highest `cpuinfo_max_freq` once at daemon startup.
fn fastest_cpu_core() -> Option<u32> {
    let mut best_freq = 0u64;
    let mut best_core = None;
    let rd = std::fs::read_dir("/sys/devices/system/cpu").ok()?;
    for entry in rd.flatten() {
        let name = entry.file_name();
        let Some(s) = name.to_str() else { continue };
        let Some(rest) = s.strip_prefix("cpu") else { continue };
        if rest.is_empty() || !rest.bytes().all(|b| b.is_ascii_digit()) {
            continue;
        }
        let Ok(core) = rest.parse::<u32>() else { continue };
        let freq_path = entry.path().join("cpufreq/cpuinfo_max_freq");
        if let Ok(text) = std::fs::read_to_string(freq_path) {
            if let Ok(freq) = text.trim().parse::<u64>() {
                if freq > best_freq {
                    best_freq = freq;
                    best_core = Some(core);
                }
            }
        }
    }
    best_core
}

/// mtty-fast <command>: runs one command on the fastest CPU core. A one-thread job runs faster there. Parallel work gets
/// slower: only for one-thread jobs. Precomputes the fastest core once so each invocation avoids scanning sysfs with 8+ forks.
pub fn ensure_fast_command() {
    let script = match fastest_cpu_core() {
        Some(core) => format!("#!/bin/sh\n# Written by mttyd: runs a command on the fastest CPU core.\nif command -v taskset >/dev/null 2>&1; then exec taskset -c {core} \"$@\"; fi\nexec \"$@\"\n"),
        None => "#!/bin/sh\n# Written by mttyd: runs a command on the fastest CPU core.\nexec \"$@\"\n".to_string(),
    };
    write_exec(&format!("{}/mtty-fast", link_dir()), &script);
}

/// git creates objects with link(). fastroot turns each hard link into a symlink and hidden .l2s.* files, which break sync tools.
/// createObject=rename avoids link(). Set it once in the global git config; keep a value the user chose. untrackedCache: each
/// stat is slow on the phone, and the cache skips the scan of folders that did not change. One key after the other: two writes
/// at a time collide on the lock file of ~/.gitconfig.
pub async fn ensure_git_defaults() {
    for (key, value) in [("core.createObject", "rename"), ("core.untrackedCache", "true")] {
        if capture("git", &["config", "--global", "--get", key], None, &[]).await.code != 0 {
            capture("git", &["config", "--global", key, value], None, &[]).await;
        }
    }
}

/// One global npm prefix for the Linux system: ~/.local. Installs of older versions move there once, so `pi update`, the Codex
/// update notice and `npm install -g` by the user or an agent all reach the copy that runs.
pub async fn ensure_npm_prefix(hub: &Arc<Hub>) {
    let home = &hub.cfg.home;
    let rc = home.join(".npmrc");
    // A file that does not read stays as it is.
    let text = crate::util::read_user_file(&rc).ok().and_then(|b| String::from_utf8(b.unwrap_or_default()).ok());
    if let Some(text) = text.filter(|t| !t.lines().any(|l| l.strip_prefix("prefix").is_some_and(|r| r.trim_start().starts_with('=')))) {
        let sep = if !text.is_empty() && !text.ends_with('\n') { "\n" } else { "" };
        let _ = crate::util::write_user_file(&rc, format!("{text}{sep}prefix={}\n", home.join(".local").display()).as_bytes());
    }
    let local = home.join(".local/share/mtty");
    let root = npm_root(home);
    let mut moves: Vec<String> = Vec::new();
    // The old pi packages go, and the system gets Oh My Pi. Pi is its own agent (pimono).
    if [root.join(PI_OLD_PKG), local.join("pi/node_modules")].iter().any(|f| f.exists()) {
        moves.push(format!("{NODE_SETUP}\nsh {}", hub.cfg.conf.join("pi-install.sh").display()));
    }
    if local.join("codex/bin/codex").exists() && !root.join("@openai/codex").exists() {
        moves.push(format!("{NODE_SETUP}\nif {NPM} --version >/dev/null 2>&1; then {NPM} install -g @openai/codex && rm -rf \"$HOME/.local/share/mtty/codex\"; fi"));
    }
    if moves.is_empty() {
        return;
    }
    if let Err(e) = run("sh", &["-c", &moves.join("\n")], RunOpts { timeout: Some(Duration::from_secs(600)), ..Default::default() }).await {
        eprintln!("mttyd: npm move failed: {e}");
    }
}

/// Programs every system needs. A system made before a program joined the list has some missing: install them in the background
/// at each start. Each entry: the command to look for, then the package for apt, pacman and dnf. A name with a slash is a file.
const TOOLS: &[[&str; 4]] = &[
    ["fish", "fish", "fish", "fish"], ["man", "man-db", "man-db man-pages", "man-db man-pages"],
    ["tree", "tree", "tree", "tree"], ["sl", "sl", "sl", "sl"],
    ["adb", "adb", "android-tools", "android-tools"], ["python3", "python3 python3-pil", "python python-pillow", "python3 python3-pillow"],
    ["rg", "ripgrep", "ripgrep", "ripgrep"], ["jq", "jq", "jq", "jq"], ["unzip", "unzip", "unzip", "unzip"], ["nano", "nano", "nano", "nano"],
    ["zip", "zip", "zip", "zip"], ["htop", "htop", "htop", "htop"], ["rsync", "rsync", "rsync", "rsync"],
    ["ssh", "openssh-client", "openssh", "openssh-clients"], ["file", "file", "file", "file"],
    ["ping", "iputils-ping", "iputils", "iputils"], ["ip", "iproute2", "iproute2", "iproute"],
    ["dig", "bind9-dnsutils", "bind", "bind-utils"], ["nc", "netcat-openbsd", "openbsd-netcat", "nmap-ncat"],
    ["traceroute", "traceroute", "traceroute", "traceroute"], ["wget", "wget", "wget", "wget"],
    ["ps", "procps", "procps-ng", "procps-ng"], ["killall", "psmisc", "psmisc", "psmisc"], ["less", "less", "less", "less"],
    ["vim", "vim", "vim", "vim-enhanced"], ["sudo", "sudo", "sudo", "sudo"], ["lsof", "lsof", "lsof", "lsof"],
    ["hostname", "hostname", "inetutils", "hostname"],
    ["xz", "xz-utils", "xz", "xz"], ["bzip2", "bzip2", "bzip2", "bzip2"], ["zstd", "zstd", "zstd", "zstd"], ["7z", "7zip", "7zip", "7zip"],
    ["gpg", "gnupg", "gnupg", "gnupg2"], ["openssl", "openssl", "openssl", "openssl"], ["sqlite3", "sqlite3", "sqlite", "sqlite"], ["bc", "bc", "bc", "bc"],
    ["gcc", "build-essential", "gcc", "gcc gcc-c++"], ["pkg-config", "pkg-config", "pkgconf", "pkgconf"],
    ["make", "make", "make", "make"], ["pip3", "python3-pip python3-venv", "python-pip", "python3-pip"],
    ["/usr/share/zoneinfo/UTC", "tzdata", "tzdata", "tzdata"],
];

fn is_executable_file(p: &Path) -> bool {
    use std::os::unix::fs::PermissionsExt;
    std::fs::metadata(p).is_ok_and(|m| m.is_file() && m.permissions().mode() & 0o111 != 0)
}

fn in_path(cmd: &str, dirs: &[PathBuf]) -> bool {
    dirs.iter().any(|d| is_executable_file(&d.join(cmd)))
}

fn stamp_due(home: &Path, name: &str) -> bool {
    let p = home.join(".cache/mtty").join(format!("{name}.stamp"));
    !std::fs::metadata(&p)
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| t.elapsed().ok())
        .is_some_and(|d| d.as_secs() < 86400)
}

pub async fn ensure_tools() {
    // MTTY_LINK_DIR names a test: it installs no packages.
    if std::env::var("MTTY_LINK_DIR").is_ok() {
        return;
    }
    let home = std::env::var("HOME").map(PathBuf::from).unwrap_or_else(|_| PathBuf::from("/root"));
    let check = tokio::task::spawn_blocking(move || {
        let path_dirs: Vec<PathBuf> = std::env::var_os("PATH").map(|p| std::env::split_paths(&p).collect()).unwrap_or_default();
        let mut apt = Vec::new();
        let mut pac = Vec::new();
        let mut dnf = Vec::new();
        for t in TOOLS {
            let cmd = t[0];
            let present = if cmd == "sl" {
                is_executable_file(Path::new("/usr/games/sl")) || in_path("sl", &path_dirs)
            } else if cmd.starts_with('/') {
                Path::new(cmd).exists()
            } else {
                in_path(cmd, &path_dirs)
            };
            if !present {
                apt.push(t[1]);
                pac.push(t[2]);
                dnf.push(t[3]);
            }
        }
        let need_tools = !apt.is_empty() && stamp_due(&home, "tools");
        let need_agentadb = home.join(".local/share/agentADB/.git").is_dir() && stamp_due(&home, "agentadb");
        (need_tools, apt.join(" "), pac.join(" "), dnf.join(" "), need_agentadb)
    })
    .await;
    let Ok((need_tools, apt, pac, dnf, need_agentadb)) = check else { return };
    if !need_tools && !need_agentadb {
        return;
    }
    let mut script = String::from("done_() { mkdir -p \"$HOME/.cache/mtty\" && touch \"$HOME/.cache/mtty/$1.stamp\"; }\n");
    if need_tools {
        script.push_str(&format!(
            "apt=\"{apt}\"; pac=\"{pac}\"; dnf=\"{dnf}\"\n\
             if command -v apt-get >/dev/null; then\n\
               export DEBIAN_FRONTEND=noninteractive\n\
               apt-get update >/dev/null 2>&1\n\
               apt-get -y install --no-install-recommends $apt && done_ tools || for p in $apt; do apt-get -y install --no-install-recommends $p || true; done\n\
             elif command -v dnf >/dev/null; then\n\
               dnf -y install $dnf && done_ tools || for p in $dnf; do dnf -y install $p || true; done\n\
             else\n\
               pacman -Sy --noconfirm --needed $pac && done_ tools || for p in $pac; do pacman -S --noconfirm --needed $p || true; done\n\
             fi\n"
        ));
    }
    if need_agentadb {
        script.push_str("dir=\"$HOME/.local/share/agentADB\"\n(cd \"$dir\" && timeout 30 git pull -q --ff-only) && done_ agentadb || true\n");
    }
    script.push_str("true");
    if let Err(e) = run_simple("sh", &["-c", &script]).await {
        eprintln!("mttyd: tools install failed: {e}");
    }
}

/// A folder made or removed in ~/projects, by the app or by an agent, reaches every open app. The folder is checked every
/// 2 s (stat first, `read_dir` only on mtime change) and a change is told 300 ms after.
pub async fn watch_projects(hub: Arc<Hub>) {
    let dir = projects_dir(&hub);
    let d0 = dir.clone();
    let (mut last_stamp, mut last) = tokio::task::spawn_blocking(move || {
        let _ = std::fs::create_dir_all(&d0);
        let stamp = crate::util::file_stamp(&d0);
        let mut l = crate::util::safe_list(&d0);
        l.sort();
        (stamp, l)
    })
    .await
    .unwrap_or_default();
    loop {
        tokio::time::sleep(Duration::from_secs(2)).await;
        let d = dir.clone();
        let prev_stamp = last_stamp;
        let checked = tokio::task::spawn_blocking(move || {
            let stamp = crate::util::file_stamp(&d);
            if stamp == prev_stamp {
                return (stamp, None);
            }
            let mut l = crate::util::safe_list(&d);
            l.sort();
            (stamp, Some(l))
        })
        .await;
        let Ok((stamp, maybe_now)) = checked else { continue };
        last_stamp = stamp;
        if let Some(now) = maybe_now {
            if now != last {
                last = now;
                tokio::time::sleep(Duration::from_millis(300)).await;
                let list = projects(&hub).await;
                hub.broadcast(json!({ "t": "projects", "list": list })).await;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn a_project_with_an_open_chat_does_not_go_to_the_trash() {
        let d = crate::settings::common::temp_dir("trash");
        let hub = Hub::for_test(&d);
        let app = d.join("projects/app");
        std::fs::create_dir_all(app.join("sub")).unwrap();
        let at = |p: PathBuf| vec![json!({ "id": "s", "cwd": p.display().to_string() })];
        for busy in [app.clone(), app.join("sub")] {
            assert!(trash_project(&hub, "app", &at(busy)).unwrap_err().to_string().contains("open chat"));
        }
        assert!(app.exists());
        trash_project(&hub, "app", &at(d.join("projects/app2"))).unwrap();
        assert!(!app.exists());
        let _ = std::fs::remove_dir_all(&d);
    }
}
