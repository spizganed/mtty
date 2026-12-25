//! Storage: the size of folders, the build caches and deletes. Used by the storage page of the app. Port of storage.js and
//! storageinfo.js. du is slow on a big home folder, so a scan sends each folder as soon as it has its size. The sizes stay in a
//! file until a scan asks for fresh ones ("Scan again"): the page opens on the last scan at once.

use crate::util::LockExt;
use anyhow::{Context, Result, bail};
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::Mutex as StdMutex;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::time::Duration;
use tokio::process::Command;

pub const DAY_MS: f64 = 86_400_000.0;

pub type Send_ = Arc<dyn Fn(Value) + Send + Sync>;
pub type Live = Arc<dyn Fn() -> bool + Send + Sync>;

/// The names of the open sessions and the ids of their chats: a clean keeps their files, also when they are quiet.
pub struct OpenChats {
    pub sessions: Vec<String>,
    pub chats: Vec<String>,
}

/// The entries (`path`, `newest` = ms of the newest file in it) that no file touched for `max_age` ms.
pub fn old_paths(list: &[(String, f64)], now: f64, max_age: f64) -> Vec<String> {
    list.iter().filter(|(_, n)| n.is_finite() && now - n >= max_age).map(|(p, _)| p.clone()).collect()
}

/// True for the log file of a Gradle daemon.
pub fn is_daemon_log(name: &str) -> bool {
    name.len() >= 15 && name.starts_with("daemon-") && name.ends_with(".out.log")
}

/// The first version number in the output of `<tool> --version`. None: none.
pub fn first_version(text: &str) -> Option<String> {
    let b: Vec<char> = text.chars().collect();
    let digits = |mut i: usize| -> usize {
        let s = i;
        while i < b.len() && b[i].is_ascii_digit() {
            i += 1;
        }
        i - s
    };
    for i in 0..b.len() {
        if !b[i].is_ascii_digit() {
            continue;
        }
        let mut j = i + digits(i);
        if b.get(j) != Some(&'.') || digits(j + 1) == 0 {
            continue;
        }
        j += 1 + digits(j + 1);
        if b.get(j) == Some(&'.') && digits(j + 1) > 0 {
            j += 1 + digits(j + 1);
        }
        if b.get(j) == Some(&'-') {
            let n = b[j + 1..].iter().take_while(|c| c.is_ascii_alphanumeric() || **c == '.').count();
            if n > 0 {
                j += 1 + n;
            }
        }
        return Some(b[i..j].iter().collect());
    }
    None
}

/// True when version `latest` is higher than `current`. A pre-release tag after "-" ranks below the same plain version.
pub fn is_newer(latest: Option<&str>, current: Option<&str>) -> bool {
    let (Some(latest), Some(current)) = (latest, current) else { return false };
    let parts = |v: &str| -> Vec<i64> { v.split('-').next().unwrap_or("").split('.').map(|n| n.parse::<f64>().ok().filter(|x| x.is_finite()).unwrap_or(0.0) as i64).collect() };
    let (a, b) = (parts(latest), parts(current));
    for i in 0..a.len().max(b.len()) {
        let d = a.get(i).copied().unwrap_or(0) - b.get(i).copied().unwrap_or(0);
        if d != 0 {
            return d > 0;
        }
    }
    current.contains('-') && !latest.contains('-')
}

const GLOBAL_CACHES: &[(&str, &str)] = &[
    (".gradle/caches", "Gradle cache"), (".gradle/wrapper/dists", "Gradle versions"), (".m2/repository", "Maven repository"),
    (".cache/yarn", "Yarn cache"), (".bun/install/cache", "Bun cache"), (".local/share/pnpm/store", "pnpm store"),
    (".cache/pip", "pip cache"), (".cache/uv", "uv cache"), (".cache/go-build", "Go build cache"), ("go/pkg/mod", "Go modules"),
    (".cargo/registry", "Cargo registry"), (".cargo/git", "Cargo git sources"), (".ccache", "ccache"), (".cache/ccache", "ccache"),
    (".android/cache", "Android cache"), (".konan", "Kotlin/Native"), (".cache/node-gyp", "node-gyp headers"), (".cache/ms-playwright", "Playwright browsers"),
];
const PROJECT_CACHE: &[&str] = &["node_modules", "target", "build", ".gradle", ".kotlin", "__pycache__", ".next", ".dart_tool", ".cxx"];

/// The label of a build folder `name` inside `d`, or None when the folder is no cache of that project.
fn project_cache_label(name: &str, d: &Path) -> Option<&'static str> {
    Some(match name {
        "node_modules" => "node_modules",
        "target" => if d.join("Cargo.toml").exists() { "Rust build (target)" } else if d.join("pom.xml").exists() { "Maven build (target)" } else { return None },
        "build" => if ["build.gradle", "build.gradle.kts", "CMakeLists.txt", "settings.gradle", "settings.gradle.kts"].iter().any(|f| d.join(f).exists()) { "Build output" } else { return None },
        ".gradle" => "Gradle project cache",
        ".kotlin" => "Kotlin compiler cache",
        "__pycache__" => "Python bytecode",
        ".next" => "Next.js build",
        ".dart_tool" => "Dart tool cache",
        ".cxx" => "Android NDK build",
        _ => return None,
    })
}

/// The safe cleans of the Space page. Each one names what it removes; mttyd finds the paths itself at each call, so the app
/// never sends a path to delete here.
const SAFE: &[(&str, &str, &str)] = &[
    ("pip", "pip cache", "Downloaded Python packages. pip downloads them again when needed."),
    ("gradle-logs", "Gradle daemon logs", "Logs of Gradle daemons, older than 1 day."),
    ("claude-versions", "Old Claude Code versions", "Installed versions of Claude Code, except the one the claude command runs."),
    ("claude-cli-cache", "Claude Code cache", "The cache of the Claude Code CLI (~/.cache/claude-cli-nodejs). It fills again."),
    ("npm", "npm cache", "Downloaded npm packages and logs (~/.npm). npm downloads them again when needed."),
    ("gradle-caches", "Gradle caches", "Downloaded dependencies of Gradle (~/.gradle/caches). The next build downloads them again."),
    ("status-streams", "Old session streams", "Chat stream files in ~/.cache/mtty/status that no file touched for 1 day."),
    ("claude-tmp", "Old Claude Code temp folders", "Session folders in /tmp/claude-0 that no file touched for 1 day."),
];

pub struct Storage {
    home: PathBuf,
    conf: PathBuf,
    tmp: PathBuf,
    #[allow(dead_code)]
    use_fast: bool,
    du_file: PathBuf,
    du: StdMutex<HashMap<String, (u64, u64)>>,
    saving: AtomicBool,
}

fn now() -> u64 {
    crate::util::now_ms()
}

impl Storage {
    /// `home` and `conf` are folders. `tmp` is /tmp. `use_fast`: run du through mtty-fast (the single-core wrapper) when it exists.
    pub fn new(home: &Path, conf: &Path, tmp: &Path, use_fast: bool) -> Arc<Storage> {
        let du_file = home.join(".cache").join("mtty").join("du.json");
        let mut map = HashMap::new();
        if let Value::Object(o) = crate::util::read_json(&du_file) {
            for (k, v) in o {
                if let (Some(at), Some(b)) = (v.get("at").and_then(Value::as_f64), v.get("bytes").and_then(Value::as_f64)) {
                    map.insert(k, (at as u64, b as u64));
                }
            }
        }
        Arc::new(Storage { home: home.into(), conf: conf.into(), tmp: tmp.into(), use_fast, du_file, du: StdMutex::new(map), saving: AtomicBool::new(false) })
    }

    fn save_du(self: &Arc<Self>) {
        if self.saving.swap(true, Ordering::SeqCst) {
            return;
        }
        let me = self.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_secs(2)).await;
            me.saving.store(false, Ordering::SeqCst);
            let o: serde_json::Map<String, Value> = me.du.lock_ok().iter().map(|(k, (at, b))| (k.clone(), json!({ "at": at, "bytes": b }))).collect();
            let _ = crate::util::write_atomic(&me.du_file, &serde_json::to_vec(&Value::Object(o)).unwrap_or_default());
        });
    }

    /// The size of a folder in bytes, from the last scan unless `fresh`.
    /// Walks the directory tree in-process (same filesystem as `root`, deduplicating hardlinks by `(dev, ino)`).
    pub async fn du_bytes(self: &Arc<Self>, p: &str, fresh: bool) -> u64 {
        let hit = self.du.lock_ok().get(p).copied();
        if let (Some(h), false) = (hit, fresh) {
            return h.1;
        }
        let root = PathBuf::from(p);
        let walked = tokio::task::spawn_blocking(move || du_walk(&root)).await.ok().flatten();
        let Some(bytes) = walked else { return hit.map(|h| h.1).unwrap_or(0) };
        self.du.lock_ok().insert(p.to_string(), (now(), bytes));
        self.save_du();
        bytes
    }

    /// The time of the oldest size in a list: the page says how old the scan is.
    fn oldest_at(&self, paths: &[String]) -> u64 {
        let du = self.du.lock_ok();
        paths.iter().fold(now(), |m, p| m.min(du.get(p).map(|x| x.0).unwrap_or_else(now)))
    }

    pub async fn storage_caches(self: &Arc<Self>, send: Send_, live: Live, fresh: bool) {
        let home = self.home.display().to_string();
        let items: Arc<StdMutex<Vec<Value>>> = Arc::new(StdMutex::new(Vec::new()));
        let push = {
            let (me, items, send) = (self.clone(), items.clone(), send.clone());
            move |done: bool| {
                let mut e = items.lock_ok().clone();
                e.sort_by(|a, b| b["bytes"].as_u64().cmp(&a["bytes"].as_u64()));
                let paths: Vec<String> = e.iter().filter_map(|x| x["path"].as_str().map(str::to_string)).collect();
                send(json!({ "items": e, "done": done, "at": me.oldest_at(&paths) }));
            }
        };
        let mut found: Vec<Value> = Vec::new();
        for (rel, label) in GLOBAL_CACHES {
            let p = self.home.join(rel);
            if p.exists() {
                found.push(json!({ "path": p.display().to_string(), "label": label }));
            }
        }
        if Path::new("/var/cache/apt/archives").exists() {
            found.push(json!({ "path": "/var/cache/apt/archives", "label": "apt downloads" }));
        }
        // The project folders, five levels down. A cache folder is not searched inside.
        let projects = format!("{home}/projects");
        let mut args: Vec<String> = vec![projects.clone(), "-maxdepth".into(), "6".into(), "-type".into(), "d".into(), "(".into()];
        for (i, n) in PROJECT_CACHE.iter().enumerate() {
            if i > 0 {
                args.push("-o".into());
            }
            args.push("-name".into());
            args.push((*n).into());
        }
        args.extend([")".into(), "-prune".into(), "-print".into()]);
        let out = match tokio::time::timeout(Duration::from_secs(120), Command::new("find").args(&args).kill_on_drop(true).output()).await {
            Ok(Ok(o)) => String::from_utf8_lossy(&o.stdout).into_owned(),
            _ => String::new(),
        };
        for p in out.lines().filter(|l| !l.is_empty()) {
            let (parent, name) = p.rsplit_once('/').unwrap_or(("", p));
            if let Some(label) = project_cache_label(name, Path::new(parent)) {
                let project = parent.strip_prefix(&format!("{projects}/")).unwrap_or(if parent == projects { "" } else { parent });
                found.push(json!({ "path": p, "label": label, "project": project }));
            }
        }
        push(false);
        let found = Arc::new(found);
        let next = Arc::new(AtomicUsize::new(0));
        let worker = || {
            let (me, next, found, live, items, push) = (self.clone(), next.clone(), found.clone(), live.clone(), items.clone(), push.clone());
            async move {
                while live() {
                    let i = next.fetch_add(1, Ordering::SeqCst);
                    let Some(f) = found.get(i) else { break };
                    let bytes = me.du_bytes(f["path"].as_str().unwrap_or(""), fresh).await;
                    if !live() {
                        return;
                    }
                    if bytes > 0 {
                        let mut it = f.clone();
                        it["bytes"] = json!(bytes);
                        items.lock_ok().push(it);
                    }
                    push(false);
                }
            }
        };
        tokio::join!(worker(), worker());
        if live() {
            push(true);
        }
    }

    fn forget(self: &Arc<Self>, matches: impl Fn(&str) -> bool) {
        self.du.lock_ok().retain(|k, _| !matches(k));
        self.save_du();
    }

    /// Deletes a file or folder. A few folders must never go, whatever the app asks. Returns the bytes that the last scan knew.
    pub fn storage_delete(self: &Arc<Self>, path: &str) -> Result<u64> {
        let p = super::skills::normalize(path);
        let home = self.home.display().to_string();
        let allowed = p.starts_with(&format!("{home}/")) || p.starts_with("/var/cache/apt/") || p == "/var/cache/apt/archives" || p.starts_with("/tmp/");
        let keep: Vec<String> = [self.home.clone(), self.home.join("projects"), self.home.join(".config"), self.home.join(".local"), self.home.join(".local/share"), self.home.join(".cache"), self.conf.clone(), PathBuf::from("/")]
            .iter().map(|x| x.display().to_string()).collect();
        if !allowed || keep.contains(&p) {
            bail!("mtty does not delete {p}.");
        }
        // The check above reads the text of the path. A link in the middle (~/link/x with ~/link -> /etc) must not carry
        // the delete out of the allowed folders.
        let root = if p.starts_with(&format!("{home}/")) { home.as_str() } else if p.starts_with("/tmp/") { "/tmp" } else { "/var/cache/apt" };
        if !parent_inside(Path::new(root), Path::new(&p))? {
            bail!("mtty does not delete {p}.");
        }
        let bytes = self.du.lock_ok().get(&p).map(|x| x.1).unwrap_or(0);
        let gone = if p == "/var/cache/apt/archives" {
            let debs = crate::util::safe_list(Path::new(&p)).into_iter().filter(|f| f.ends_with(".deb"));
            debs.map(|f| remove_path(&Path::new(&p).join(f))).fold(Ok(()), |a, b| a.and(b))
        } else {
            remove_path(Path::new(&p))
        };
        // Every cached size above this path is wrong now, also after a delete that stopped half way.
        self.forget(|k| k == p || k.starts_with(&format!("{p}/")) || p.starts_with(&format!("{k}/")));
        gone.with_context(|| format!("mtty could not delete all of {p}"))?;
        Ok(bytes)
    }

    /// The newest file time in a folder: walks in-process and stops immediately when any entry is newer than a day.
    async fn newest_in(&self, path: &str) -> f64 {
        let root = PathBuf::from(path);
        let now_f = now() as f64;
        tokio::task::spawn_blocking(move || {
            let cutoff = now_f - DAY_MS;
            let mtime_ms = |m: &std::fs::Metadata| m.mtime() as f64 * 1000.0 + m.mtime_nsec() as f64 / 1e6;
            let Ok(root_meta) = std::fs::symlink_metadata(&root) else { return now_f };
            let root_mtime = mtime_ms(&root_meta);
            if root_mtime > cutoff {
                return now_f;
            }
            let mut stack = vec![root];
            while let Some(dir) = stack.pop() {
                let Ok(rd) = std::fs::read_dir(&dir) else { continue };
                for entry in rd.flatten() {
                    let p = entry.path();
                    let Ok(m) = std::fs::symlink_metadata(&p) else { continue };
                    if mtime_ms(&m) > cutoff {
                        return now_f;
                    }
                    if m.is_dir() {
                        stack.push(p);
                    }
                }
            }
            root_mtime
        })
        .await
        .unwrap_or(now_f)
    }

    async fn safe_paths(&self, id: &str, open: &OpenChats) -> Vec<String> {
        let now_f = now() as f64;
        let home = &self.home;
        let one = |p: PathBuf| if p.exists() { vec![p.display().to_string()] } else { vec![] };
        let mtime = |p: &Path| std::fs::metadata(p).map(|m| m.mtime() as f64 * 1000.0 + m.mtime_nsec() as f64 / 1e6).ok();
        match id {
            "pip" => one(home.join(".cache/pip")),
            "claude-cli-cache" => one(home.join(".cache/claude-cli-nodejs")),
            "npm" => one(home.join(".npm")),
            "gradle-caches" => one(home.join(".gradle/caches")),
            "claude-versions" => {
                let base = home.join(".local/share/claude/versions");
                let Ok(current) = std::fs::canonicalize(home.join(".local/bin/claude")) else { return vec![] };
                // The claude command must point into the versions folder, else nothing is known to be in use.
                let Ok(rel) = current.strip_prefix(&base) else { return vec![] };
                let keep = rel.components().next().map(|c| c.as_os_str().to_string_lossy().into_owned()).unwrap_or_default();
                // A chat that started before an update still runs its old version.
                let run = running_exes(Path::new("/proc"));
                crate::util::safe_list(&base).into_iter().filter(|n| *n != keep).map(|n| base.join(n)).filter(|p| !run.iter().any(|x| x.starts_with(p))).map(|p| p.display().to_string()).collect()
            }
            "status-streams" => {
                let base = home.join(".cache/mtty/status");
                let list: Vec<(String, f64)> = crate::util::safe_list(&base).into_iter().filter(|f| f.ends_with(".stream") && !open.sessions.iter().any(|s| f.starts_with(&format!("{s}.")))).filter_map(|f| mtime(&base.join(&f)).map(|m| (base.join(f).display().to_string(), m))).collect();
                old_paths(&list, now_f, DAY_MS)
            }
            "gradle-logs" => {
                let base = home.join(".gradle/daemon");
                let mut out = Vec::new();
                for v in crate::util::safe_list(&base) {
                    if !base.join(&v).is_dir() {
                        continue;
                    }
                    for f in crate::util::safe_list(&base.join(&v)) {
                        if is_daemon_log(&f) {
                            let p = base.join(&v).join(&f);
                            if let Some(m) = mtime(&p) {
                                out.push((p.display().to_string(), m));
                            }
                        }
                    }
                }
                old_paths(&out, now_f, DAY_MS)
            }
            "claude-tmp" => {
                let base = self.tmp.join("claude-0");
                let mut list = Vec::new();
                for proj in crate::util::safe_list(&base) {
                    if !base.join(&proj).is_dir() {
                        continue;
                    }
                    for s in crate::util::safe_list(&base.join(&proj)) {
                        let p = base.join(&proj).join(&s);
                        if p.is_dir() && !open.chats.contains(&s) {
                            let n = self.newest_in(&p.display().to_string()).await;
                            list.push((p.display().to_string(), n));
                        }
                    }
                }
                old_paths(&list, now_f, DAY_MS)
            }
            _ => vec![],
        }
    }

    async fn paths_bytes(self: &Arc<Self>, paths: &[String]) -> u64 {
        let mut n = 0;
        for p in paths {
            if let Ok(m) = std::fs::symlink_metadata(p) {
                n += if m.is_dir() { self.du_bytes(p, true).await } else { m.size() };
            }
        }
        n
    }

    /// Sends one `storage-safe` message with every item that has something to remove, then ends with done.
    pub async fn storage_safe(self: &Arc<Self>, open: &OpenChats, send: Send_, live: Live) {
        let mut items: Vec<Value> = Vec::new();
        for (id, label, detail) in SAFE {
            let paths = self.safe_paths(id, open).await;
            if !live() {
                return;
            }
            if !paths.is_empty() {
                let bytes = self.paths_bytes(&paths).await;
                items.push(json!({ "id": id, "label": label, "detail": detail, "count": paths.len(), "bytes": bytes }));
            }
            send(json!({ "items": items, "done": false }));
        }
        if live() {
            send(json!({ "items": items, "done": true }));
        }
    }

    /// Removes what a safe clean names now. Returns the bytes freed.
    pub async fn storage_clean(self: &Arc<Self>, id: &str, open: &OpenChats) -> Result<u64> {
        if !SAFE.iter().any(|s| s.0 == id) {
            bail!("No such clean: {id}");
        }
        let paths = self.safe_paths(id, open).await;
        let freed = self.paths_bytes(&paths).await;
        let home = format!("{}/", self.home.display());
        let claude_tmp = format!("{}/claude-0/", self.tmp.display());
        let gone: Vec<String> = paths.iter().filter(|p| p.starts_with(&home) || p.starts_with(&claude_tmp)).cloned().collect();
        // Every path gets its try; the first error goes to the user.
        let done = tokio::task::spawn_blocking(move || gone.iter().map(|p| remove_path(Path::new(p)).with_context(|| format!("mtty could not delete all of {p}"))).fold(Ok(()), |a, b| a.and(b))).await?;
        if id == "claude-tmp" {
            // A project folder that has no session left goes too.
            let base = self.tmp.join("claude-0");
            for e in crate::util::safe_list(&base) {
                let _ = std::fs::remove_dir(base.join(e));
            }
        }
        self.forget(|k| paths.iter().any(|p| k == p || k.starts_with(&format!("{p}/")) || p.starts_with(&format!("{k}/"))));
        done?;
        Ok(freed)
    }

    /// The size of a path for the Tools page.
    pub async fn path_bytes(self: &Arc<Self>, p: &str, fresh: bool) -> u64 {
        self.du_bytes(p, fresh).await
    }
}

/// In-process `du -x -s` equivalent: stays on `root`'s device and deduplicates hardlinks by `(dev, ino)`.
fn du_walk(root: &Path) -> Option<u64> {
    let root_meta = std::fs::symlink_metadata(root).ok()?;
    let root_dev = root_meta.dev();
    let entry_bytes = |m: &std::fs::Metadata| {
        let b = m.blocks().saturating_mul(512);
        if b > 0 { b } else { m.len() }
    };
    let mut total = entry_bytes(&root_meta);
    if !root_meta.is_dir() {
        return Some(total);
    }
    let mut seen: HashSet<(u64, u64)> = HashSet::new();
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let Ok(rd) = std::fs::read_dir(&dir) else { continue };
        for entry in rd.flatten() {
            let p = entry.path();
            let Ok(m) = std::fs::symlink_metadata(&p) else { continue };
            if m.dev() != root_dev {
                continue;
            }
            if m.nlink() > 1 && !m.is_dir() && !seen.insert((m.dev(), m.ino())) {
                continue;
            }
            total = total.saturating_add(entry_bytes(&m));
            if m.is_dir() {
                stack.push(p);
            }
        }
    }
    Some(total)
}

/// True when the folder that holds `target`, with its links resolved, is `root` or lies inside it. The last name is not
/// resolved: a link itself may go. A missing parent means nothing to delete, so it passes.
fn parent_inside(root: &Path, target: &Path) -> Result<bool> {
    let Some(parent) = target.parent() else { return Ok(false) };
    let parent = match std::fs::canonicalize(parent) {
        Ok(p) => p,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(true),
        Err(e) => return Err(e.into()),
    };
    Ok(parent.starts_with(std::fs::canonicalize(root)?))
}

/// `rm -rf` of a path (a link is removed, not followed).
pub fn remove_path(p: &Path) -> std::io::Result<()> {
    let r = match std::fs::symlink_metadata(p) {
        Ok(m) if m.is_dir() => std::fs::remove_dir_all(p),
        Ok(_) => std::fs::remove_file(p),
        Err(e) => Err(e),
    };
    // Already gone is what the caller wants.
    r.or_else(|e| if e.kind() == std::io::ErrorKind::NotFound { Ok(()) } else { Err(e) })
}

/// The programs that run now.
fn running_exes(proc: &Path) -> Vec<PathBuf> {
    crate::util::safe_list(proc).into_iter().filter(|n| n.bytes().all(|b| b.is_ascii_digit())).filter_map(|n| std::fs::read_link(proc.join(n).join("exe")).ok()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::common::temp_dir;

    #[test]
    fn a_link_in_the_path_cannot_carry_a_delete_out_of_home() {
        let d = temp_dir("storage-link");
        let (home, outside) = (d.join("home"), d.join("outside"));
        std::fs::create_dir_all(&home).unwrap();
        std::fs::create_dir_all(&outside).unwrap();
        std::fs::write(outside.join("victim.txt"), "x").unwrap();
        std::os::unix::fs::symlink(&outside, home.join("escape")).unwrap();
        assert!(!parent_inside(&home, &home.join("escape/victim.txt")).unwrap());
        assert!(parent_inside(&home, &home.join("escape")).unwrap());
        assert!(parent_inside(&home, &home.join("a/b")).unwrap());
    }
    use std::fs;

    fn setup() -> (PathBuf, PathBuf, Arc<Storage>) {
        let home = temp_dir("storage");
        let conf = home.join(".config/mtty");
        fs::create_dir_all(&conf).unwrap();
        fs::create_dir_all(home.join("projects/app/node_modules")).unwrap();
        fs::write(home.join("projects/app/node_modules/x.bin"), "x".repeat(5000)).unwrap();
        let s = Storage::new(&home, &conf, Path::new("/tmp"), false);
        (home, conf, s)
    }
    fn collect() -> (Arc<StdMutex<Vec<Value>>>, Send_) {
        let got = Arc::new(StdMutex::new(Vec::new()));
        let g = got.clone();
        (got, Arc::new(move |v| g.lock_ok().push(v)))
    }

    #[tokio::test]
    async fn caches_finds_a_node_modules_of_a_project() {
        let (_, _, s) = setup();
        let (got, send) = collect();
        s.storage_caches(send, Arc::new(|| true), true).await;
        let got = got.lock_ok();
        assert!(got.last().unwrap()["items"].as_array().unwrap().iter().any(|i| i["label"] == "node_modules" && i["project"] == "app"));
    }

    #[tokio::test]
    async fn delete_removes_a_cache_and_refuses_a_protected_folder() {
        let (home, conf, s) = setup();
        let target = home.join("projects/app/node_modules");
        s.storage_delete(&target.display().to_string()).unwrap();
        assert!(!target.exists());
        for p in [home.display().to_string(), conf.display().to_string(), "/etc".to_string()] {
            assert!(s.storage_delete(&p).unwrap_err().to_string().contains("does not delete"));
        }
    }

    #[tokio::test]
    async fn safe_and_clean_handle_the_pip_cache_and_old_temp_folders() {
        let home = temp_dir("storage-safe");
        let tmp = temp_dir("storage-tmp");
        fs::create_dir_all(home.join(".cache/pip")).unwrap();
        fs::write(home.join(".cache/pip/w.whl"), "x".repeat(3000)).unwrap();
        for id in ["old", "new", "quiet"] {
            fs::create_dir_all(tmp.join("claude-0/proj").join(id)).unwrap();
            fs::write(tmp.join("claude-0/proj").join(id).join("f.txt"), "hi").unwrap();
        }
        let day = std::time::UNIX_EPOCH + Duration::from_secs_f64((now() as f64 - 3.0 * DAY_MS) / 1000.0);
        let status = home.join(".cache/mtty/status");
        let (open_stream, old_stream) = (status.join("open.claude.json.stream"), status.join("open-2.claude.json.stream"));
        fs::create_dir_all(&status).unwrap();
        fs::write(&open_stream, "x").unwrap();
        fs::write(&old_stream, "x").unwrap();
        for p in [&tmp.join("claude-0/proj/old/f.txt"), &tmp.join("claude-0/proj/old"), &tmp.join("claude-0/proj/quiet/f.txt"), &tmp.join("claude-0/proj/quiet"), &open_stream, &old_stream] {
            fs::File::open(p).unwrap().set_modified(day).unwrap();
        }
        let s = Storage::new(&home, &home.join("c"), &tmp, false);
        let (got, send) = collect();
        let open = OpenChats { sessions: vec!["open".into()], chats: vec!["quiet".into()] };
        s.storage_safe(&open, send, Arc::new(|| true)).await;
        let items = got.lock_ok().last().unwrap()["items"].as_array().unwrap().clone();
        assert!(items.iter().find(|i| i["id"] == "pip").unwrap()["bytes"].as_u64().unwrap() >= 3000);
        assert_eq!(items.iter().find(|i| i["id"] == "claude-tmp").unwrap()["count"], 1);
        assert_eq!(items.iter().find(|i| i["id"] == "status-streams").unwrap()["count"], 1);
        s.storage_clean("status-streams", &open).await.unwrap();
        assert!(open_stream.exists() && !old_stream.exists());
        s.storage_clean("claude-tmp", &open).await.unwrap();
        assert!(tmp.join("claude-0/proj/quiet").exists());
        assert!(!tmp.join("claude-0/proj/old").exists());
        assert!(tmp.join("claude-0/proj/new").exists());
        s.storage_clean("pip", &open).await.unwrap();
        assert!(!home.join(".cache/pip").exists());
        assert!(s.storage_clean("../etc", &open).await.unwrap_err().to_string().contains("No such clean"));
    }

    #[test]
    fn old_paths_keeps_what_a_file_touched_inside_the_age() {
        let now = 10.0 * DAY_MS;
        let list = vec![("a".to_string(), now - 2.0 * DAY_MS), ("b".to_string(), now - 1000.0), ("c".to_string(), f64::NAN)];
        assert_eq!(old_paths(&list, now, DAY_MS), ["a"]);
    }

    #[test]
    fn daemon_logs_versions_and_newer() {
        assert!(is_daemon_log("daemon-1234.out.log"));
        assert!(!is_daemon_log("daemon-1234.pid"));
        assert_eq!(first_version("2.1.138 (Claude Code)").as_deref(), Some("2.1.138"));
        assert_eq!(first_version("no number"), None);
        assert!(is_newer(Some("2.1.139"), Some("2.1.138")));
        assert!(!is_newer(Some("2.1.138"), Some("2.1.138")));
        assert!(!is_newer(Some("0.9.0"), Some("0.10.0")));
        assert!(is_newer(Some("1.0.0"), Some("1.0.0-beta.1")));
    }

    #[test]
    fn a_delete_that_fails_is_an_error_and_a_gone_path_is_not() {
        let dir = temp_dir("rm");
        std::fs::write(dir.join("f"), "x").unwrap();
        assert!(remove_path(&dir.join("f/below")).is_err());
        assert!(remove_path(&dir.join("gone")).is_ok());
        assert!(remove_path(&dir.join("f")).is_ok() && !dir.join("f").exists());
        assert!(running_exes(Path::new("/proc")).contains(&std::env::current_exe().unwrap()));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
