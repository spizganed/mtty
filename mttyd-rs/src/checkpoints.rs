//! File checkpoints: the files of a project as they were before a message of the user went to an agent, and the way back.
//!
//! Each project (a folder in a git repo of the user) has a private bare repo in `~/.local/share/mtty/checkpoints/<hash>` with
//! its own index. A checkpoint is a ref to a tree there: no commit, so no identity, and no hook runs. The repo of the user is
//! only asked for its file names (`git ls-files`, with no lock): its index, HEAD, config and hooks stay as they are.
//! A checkpoint that cannot be trusted is not kept: see `before`.

use crate::Hub;
use crate::chat::lock;
use crate::util::{LockExt, now_ms, read_json, write_atomic};
use anyhow::{Result, anyhow, bail};
use serde_json::{Map, Value, json};
use sha2::{Digest, Sha256};
use std::collections::{BTreeSet, HashMap, HashSet};
use std::ffi::OsStr;
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::AsyncWriteExt;
use tokio::sync::OwnedRwLockReadGuard;

/// A larger file stays out of a checkpoint, and a rewind does not touch it.
const MAX_FILE: u64 = 20 * 1024 * 1024;
/// How long a send waits for its checkpoint.
const SEND_WAIT: Duration = Duration::from_millis(300);
/// A project that needs longer gets no more checkpoints.
const TOO_SLOW: Duration = Duration::from_secs(5);
/// A rewind, and the cleaning of a store, may take longer: nothing waits for them.
const PATIENT: Duration = Duration::from_secs(120);
/// The line of a tool call can come a moment after the call began.
const SETTLE: Duration = Duration::from_millis(250);
const KEEP: usize = 30;
const KEEP_MS: u64 = 14 * DAY_MS;
const DAY_MS: u64 = 24 * 60 * 60 * 1000;
/// The names of a preview that go to the app, for each list. The counts are whole.
const NAMES: usize = 200;
/// A user item belongs to a checkpoint that began at most this long before it, or a moment after it (a store with whole seconds).
const MATCH_MS: i64 = 10 * 60 * 1000;
const MATCH_EARLY_MS: i64 = 1500;

/// What the agent reads with the first message after a rewind. The chat leaves it out (`without_note`).
const NOTE: &str = "\n\n<system-reminder>The user set the files of this project back to an earlier state. Files that you read or changed can be different now: read them again before you change them.</system-reminder>";

pub fn with_note(text: &str) -> String {
    format!("{text}{NOTE}")
}

/// The text of a user item with no note, or None when it has none.
pub fn without_note(text: &str) -> Option<String> {
    text.contains(NOTE.trim_start()).then(|| text.replace(NOTE.trim_start(), "").trim_end().to_string())
}

/// One checkpoint. `chat`: the conversation it belongs to; `text`: the words of the message. A checkpoint that a rewind made has none.
#[derive(Clone, Debug, PartialEq)]
pub struct Record {
    id: String,
    at: u64,
    chat: String,
    text: String,
}

pub struct Project {
    top: PathBuf,
    store: PathBuf,
    /// Sends hold it to read until the message is with the agent, a rewind to write: no message goes in during a rewind.
    gate: Arc<tokio::sync::RwLock<()>>,
    /// One git job at a time.
    lock: tokio::sync::Mutex<()>,
    list: Mutex<Vec<Record>>,
}

#[derive(Default)]
pub struct State {
    projects: Mutex<HashMap<PathBuf, Arc<Project>>>,
    /// Grows with each change of a list: the chat readers look again.
    version: AtomicU64,
    /// A line for the chat of a session, until its reader takes it: checkpoints went off for its project.
    said: Mutex<HashMap<String, Value>>,
}

/// What a rewind changes: files that come back, change and go away. `kept` were there at the checkpoint, but left out of it.
#[derive(Default, Debug)]
struct Plan {
    back: Vec<String>,
    change: Vec<String>,
    gone: Vec<String>,
    kept: Vec<u8>,
}

fn root(home: &Path) -> PathBuf {
    home.join(".local/share/mtty/checkpoints")
}

/// The folder of the git repo that holds `cwd`. A repo of the whole home folder does not count: the logins of the agents and
/// the chats live there.
fn top_of(home: &Path, cwd: &Path) -> Option<PathBuf> {
    let cwd = cwd.canonicalize().ok()?;
    let top = cwd.ancestors().find(|d| d.join(".git").exists())?;
    let home = home.canonicalize().unwrap_or_else(|_| home.to_path_buf());
    (!home.starts_with(top)).then(|| top.to_path_buf())
}

impl State {
    fn project(&self, home: &Path, cwd: &Path) -> Option<Arc<Project>> {
        let top = top_of(home, cwd)?;
        let mut all = self.projects.lock_ok();
        Some(all.entry(top.clone()).or_insert_with(|| Arc::new(Project::open(home, top))).clone())
    }

    pub fn version(&self) -> u64 {
        self.version.load(Ordering::Relaxed)
    }

    pub fn take_said(&self, session: &str) -> Option<Value> {
        self.said.lock_ok().remove(session)
    }

    /// The checkpoints of the user items of a chat: item id to checkpoint id. `keys` name the chat, its conversation id
    /// first; `users` are its user items (id, words, time) in order. A checkpoint under another key moves to the conversation id,
    /// so a chat that wakes in a new window still finds it.
    pub fn marks(&self, home: &Path, cwd: &Path, keys: &[&str], users: &[(String, String, i64)]) -> Map<String, Value> {
        let Some(p) = self.project(home, cwd) else { return Map::new() };
        let mut list = p.list.lock_ok();
        let out = marks(&list, keys, users);
        if adopt(&mut list, keys) {
            drop(list);
            let _ = p.save();
        }
        out
    }
}

/// Gives the checkpoints of the other `keys` the first one. True when one changed.
fn adopt(list: &mut [Record], keys: &[&str]) -> bool {
    let Some((id, other)) = keys.split_first().filter(|(id, _)| !id.is_empty()) else { return false };
    let mut changed = false;
    for r in list.iter_mut().filter(|r| !r.chat.is_empty() && r.chat != *id && other.contains(&r.chat.as_str())) {
        r.chat = id.to_string();
        changed = true;
    }
    changed
}

fn marks(list: &[Record], keys: &[&str], users: &[(String, String, i64)]) -> Map<String, Value> {
    let mut out = Map::new();
    let mut open: Vec<&Record> = list.iter().filter(|r| !r.text.is_empty() && keys.contains(&r.chat.as_str())).collect();
    for (id, words, ts) in users {
        // The newest one before the item: the same words can come twice.
        let hit = open.iter().rposition(|r| r.text == *words && r.at as i64 <= *ts + MATCH_EARLY_MS && *ts <= r.at as i64 + MATCH_MS);
        if let Some(i) = hit {
            out.insert(id.clone(), json!(open.remove(i).id));
        }
    }
    out
}

/// The checkpoints that stay and the ones that go: the newest KEEP, none older than KEEP_MS.
fn split_old(list: Vec<Record>, now: u64) -> (Vec<Record>, Vec<Record>) {
    let n = list.len().saturating_sub(KEEP);
    let (mut keep, mut gone) = (vec![], vec![]);
    for (i, r) in list.into_iter().enumerate() {
        if i < n || r.at + KEEP_MS < now { gone.push(r) } else { keep.push(r) }
    }
    (keep, gone)
}

/// Runs git in `top`. `store`: with that private repo and its index; None: the repo of the user, to read only. No config of the
/// user or the system reaches the private repo, and no hook runs in either.
async fn git(top: &Path, store: Option<&Path>, args: &[&str], input: &[u8]) -> Result<Vec<u8>> {
    let mut c = tokio::process::Command::new("git");
    for (k, _) in std::env::vars_os().filter(|(k, _)| k.as_bytes().starts_with(b"GIT_")) {
        c.env_remove(k);
    }
    c.env("LC_ALL", "C").env("GIT_OPTIONAL_LOCKS", "0").env("GIT_TERMINAL_PROMPT", "0");
    if let Some(s) = store {
        c.env("GIT_CONFIG_GLOBAL", "/dev/null").env("GIT_CONFIG_NOSYSTEM", "1");
        // `init` names its folder itself: a bare init refuses a work tree.
        if args[0] != "init" {
            c.env("GIT_DIR", s).env("GIT_WORK_TREE", top).env("GIT_INDEX_FILE", s.join("index"));
        }
    }
    c.args(["-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false"]).args(args).current_dir(top);
    c.stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped()).kill_on_drop(true);
    let mut child = c.spawn()?;
    let mut stdin = child.stdin.take().ok_or_else(|| anyhow!("no stdin"))?;
    let write = async move {
        let _ = stdin.write_all(input).await; // a git that stopped early says why itself
    };
    let (_, out) = tokio::join!(write, child.wait_with_output());
    let out = out?;
    if !out.status.success() {
        bail!("git {}: {}", args[0], String::from_utf8_lossy(&out.stderr).trim());
    }
    Ok(out.stdout)
}

fn split0(b: &[u8]) -> impl Iterator<Item = &[u8]> {
    b.split(|c| *c == 0).filter(|p| !p.is_empty())
}

fn join0<'a>(paths: impl IntoIterator<Item = &'a [u8]>) -> Vec<u8> {
    let mut out = vec![];
    for p in paths {
        out.extend_from_slice(p);
        out.push(0);
    }
    out
}

/// What the paths are on the disk now: `add` for the index (a path that is gone too: git removes it), `drop` out of the index,
/// and `left`: there, but not in a checkpoint (too large, or a repo of its own, as "<folder>/").
#[derive(Default)]
struct Sorted {
    add: Vec<u8>,
    drop: Vec<u8>,
    left: Vec<u8>,
}

fn sort_paths(top: &Path, paths: &BTreeSet<&[u8]>, had: &HashSet<&[u8]>) -> Result<Sorted> {
    /// True when no folder on the way from `top` to `dir` is a link: git refuses a path behind one.
    fn real(top: &Path, dir: &Path, seen: &mut HashMap<PathBuf, bool>) -> bool {
        if dir.as_os_str().is_empty() {
            return true;
        }
        if let Some(r) = seen.get(dir) {
            return *r;
        }
        let r = dir.parent().is_none_or(|d| real(top, d, seen)) && !top.join(dir).is_symlink();
        seen.insert(dir.to_path_buf(), r);
        r
    }
    let mut out = Sorted::default();
    let mut seen = HashMap::new();
    let put = |to: &mut Vec<u8>, p: &[u8], end: &[u8]| {
        to.extend_from_slice(p);
        to.extend_from_slice(end);
    };
    for p in paths {
        if p.ends_with(b"/") {
            put(&mut out.left, p, b"\0");
            continue;
        }
        let rel = Path::new(OsStr::from_bytes(p));
        let abs = top.join(rel);
        let meta = if rel.parent().is_none_or(|d| real(top, d, &mut seen)) { Some(abs.symlink_metadata()) } else { None };
        let keep = match meta {
            Some(Ok(m)) if m.is_file() && m.len() > MAX_FILE => {
                put(&mut out.left, p, b"\0");
                false
            }
            Some(Ok(m)) if m.is_dir() => {
                if abs.join(".git").exists() {
                    put(&mut out.left, p, b"/\0");
                }
                false
            }
            Some(Ok(m)) => m.is_file() || m.is_symlink(),
            Some(Err(e)) if matches!(e.kind(), std::io::ErrorKind::NotFound | std::io::ErrorKind::NotADirectory) => true,
            Some(Err(e)) => return Err(e.into()),
            None => false,
        };
        if keep {
            put(&mut out.add, p, b"\0");
        } else if had.contains(p) {
            put(&mut out.drop, p, b"\0");
        }
    }
    Ok(out)
}

/// Whether `path` was there at the checkpoint, but left out of it: its name, or a folder over it, is in `left`.
fn was_left(left: &HashSet<&[u8]>, path: &[u8]) -> bool {
    left.contains(path) || path.iter().enumerate().any(|(i, c)| *c == b'/' && left.contains(&path[..=i]))
}

impl Project {
    fn open(home: &Path, top: PathBuf) -> Project {
        let hash: String = Sha256::digest(top.as_os_str().as_bytes()).iter().take(8).map(|b| format!("{b:02x}")).collect();
        Self::at(root(home).join(hash), top)
    }

    fn at(store: PathBuf, top: PathBuf) -> Project {
        let s = |x: &Value, k: &str| crate::util::s(x, k).to_string();
        let list = read_json(&store.join("mtty.json"))["list"].as_array().into_iter().flatten().map(|x| Record { id: s(x, "id"), at: x["at"].as_u64().unwrap_or(0), chat: s(x, "chat"), text: s(x, "text") }).collect();
        Project { top, store, gate: Default::default(), lock: Default::default(), list: Mutex::new(list) }
    }

    fn save(&self) -> Result<()> {
        let list: Vec<Value> = self.list.lock_ok().iter().map(|r| json!({ "id": r.id, "at": r.at, "chat": r.chat, "text": r.text })).collect();
        Ok(write_atomic(&self.store.join("mtty.json"), json!({ "top": self.top.to_string_lossy(), "list": list }).to_string().as_bytes())?)
    }

    fn has(&self, id: &str) -> bool {
        self.list.lock_ok().iter().any(|r| r.id == id)
    }

    fn off_file(&self) -> PathBuf {
        self.store.join("mtty-off")
    }

    fn left_file(&self, id: &str) -> PathBuf {
        self.store.join("mtty-left").join(id)
    }

    async fn own(&self, args: &[&str], input: &[u8]) -> Result<Vec<u8>> {
        git(&self.top, Some(&self.store), args, input).await
    }

    /// Makes the private repo. The attributes file comes last, so a start that was cut runs again. The bytes of a file go in
    /// and out as they are: no line end change, no filter (LFS), whatever the project asks for.
    async fn init(&self) -> Result<()> {
        // Only this process uses the store, one job at a time: a lock is from a git that was killed.
        let _ = std::fs::remove_file(self.store.join("index.lock"));
        let attributes = self.store.join("info").join("attributes");
        if attributes.exists() {
            return Ok(());
        }
        std::fs::create_dir_all(&self.store)?;
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(root_of(&self.store), std::fs::Permissions::from_mode(0o700))?;
        let store = self.store.to_string_lossy();
        self.own(&["init", "-q", "--bare", "--template=", &store], b"").await?;
        Ok(write_atomic(&attributes, b"* -text !eol !filter !ident !working-tree-encoding\n")?)
    }

    /// The tree of the files as they are now, and the paths that are there but not in it (the ignored, the large, other repos).
    /// `more`: paths to look at too, also when the project ignores them now. The caller holds `lock`.
    async fn snapshot(&self, more: &[u8]) -> Result<(String, Vec<u8>)> {
        self.init().await?;
        let (files, ignored, had) = tokio::try_join!(
            git(&self.top, None, &["ls-files", "-z", "-c", "-o", "--exclude-standard"], b""),
            git(&self.top, None, &["ls-files", "-z", "-o", "-i", "--exclude-standard", "--directory"], b""),
            self.own(&["ls-files", "-z"], b""),
        )?;
        let (top, more) = (self.top.clone(), more.to_vec());
        let mut sorted = tokio::task::spawn_blocking(move || {
            // A file that a checkpoint has stays in the next ones, also when the project ignores it later.
            let paths = split0(&files).chain(split0(&had)).chain(split0(&more)).collect();
            sort_paths(&top, &paths, &split0(&had).collect())
        })
        .await??;
        if !sorted.drop.is_empty() {
            self.own(&["update-index", "--force-remove", "-z", "--stdin"], &sorted.drop).await?;
        }
        self.own(&["update-index", "--add", "--remove", "--replace", "-z", "--stdin"], &sorted.add).await?;
        sorted.left.extend(ignored);
        Ok((self.tree().await?, sorted.left))
    }

    async fn tree(&self) -> Result<String> {
        Ok(String::from_utf8(self.own(&["write-tree"], b"").await?)?.trim().to_string())
    }

    /// Keeps a tree as a checkpoint and drops the old ones. Returns its id.
    async fn keep(&self, tree: &str, left: &[u8], at: u64, chat: &str, text: &str) -> Result<String> {
        let id = format!("{at}-{:08x}", rand::random::<u32>());
        write_atomic(&self.left_file(&id), left)?;
        self.own(&["update-ref", &format!("refs/cp/{id}"), tree], b"").await?;
        self.list.lock_ok().push(Record { id: id.clone(), at, chat: chat.into(), text: text.into() });
        self.prune(now_ms()).await?;
        Ok(id)
    }

    /// Drops the old checkpoints, saves the list, and at most once each day drops the objects that no checkpoint needs.
    async fn prune(&self, now: u64) -> Result<()> {
        let gone = {
            let mut list = self.list.lock_ok();
            let (keep, gone) = split_old(std::mem::take(&mut *list), now);
            *list = keep;
            gone
        };
        self.save()?;
        if !gone.is_empty() {
            let cmds: String = gone.iter().map(|r| format!("delete refs/cp/{}\n", r.id)).collect();
            self.own(&["update-ref", "--stdin"], cmds.as_bytes()).await?;
            gone.iter().for_each(|r| drop(std::fs::remove_file(self.left_file(&r.id))));
        }
        let mark = self.store.join("mtty-gc");
        let last = std::fs::read_to_string(&mark).ok().and_then(|t| t.parse::<u64>().ok());
        if last.is_none_or(|t| t + DAY_MS < now) {
            write_atomic(&mark, now.to_string().as_bytes())?;
            if last.is_some() {
                tokio::time::timeout(PATIENT, self.own(&["gc", "--quiet", "--prune=now"], b"")).await.map_err(|_| anyhow!("git gc: too slow"))??;
            }
        }
        Ok(())
    }

    /// What the way from the tree `now` to checkpoint `id` changes.
    async fn plan(&self, now: &str, id: &str) -> Result<Plan> {
        let out = self.own(&["diff-tree", "-r", "-z", "--no-renames", "--name-status", now, &format!("refs/cp/{id}")], b"").await?;
        let left = std::fs::read(self.left_file(id))?;
        let left: HashSet<&[u8]> = split0(&left).collect();
        let mut plan = Plan::default();
        let mut parts = split0(&out);
        while let (Some(what), Some(path)) = (parts.next(), parts.next()) {
            let name = String::from_utf8_lossy(path).into_owned();
            match what {
                b"A" => plan.back.push(name),
                b"D" if was_left(&left, path) => plan.kept.extend(join0([path])),
                b"D" => plan.gone.push(name),
                _ => plan.change.push(name),
            }
        }
        Ok(plan)
    }

    /// The files now, with the paths of checkpoint `id`, and the plan to go there.
    async fn look(&self, id: &str) -> Result<(String, Vec<u8>, Plan)> {
        let paths = self.own(&["ls-tree", "-r", "-z", "--name-only", &format!("refs/cp/{id}")], b"").await?;
        let (now, left) = self.snapshot(&paths).await?;
        let plan = self.plan(&now, id).await?;
        Ok((now, left, plan))
    }

    /// Sets the files back to checkpoint `id`. `seen`: the tree of the preview; other files by now refuse. Returns the
    /// checkpoint of the files before it, and how many files changed. The caller holds `lock`.
    async fn restore(&self, id: &str, seen: Option<&str>) -> Result<(String, usize)> {
        let (mut now, left, plan) = self.look(id).await?;
        if seen.is_some_and(|s| s != now) {
            bail!("The files changed in the meantime. Try again.");
        }
        let undo = self.keep(&now, &left, now_ms(), "", "").await?;
        if !self.has(id) {
            bail!("This checkpoint is too old.");
        }
        if !plan.kept.is_empty() {
            self.own(&["update-index", "--force-remove", "-z", "--stdin"], &plan.kept).await?;
            now = self.tree().await?;
        }
        // Git writes and removes only what differs. It checks first, and stops before any change when a file that no
        // checkpoint holds is in the way.
        if let Err(e) = self.own(&["read-tree", "-m", "-u", &now, &format!("refs/cp/{id}")], b"").await {
            self.forget_index();
            return Err(e);
        }
        Ok((undo, plan.back.len() + plan.change.len() + plan.gone.len()))
    }

    /// The next checkpoint reads every file again.
    fn forget_index(&self) {
        let _ = std::fs::remove_file(self.store.join("index"));
    }

    /// No more checkpoints here until the user turns them on again. A store with none in it frees its room.
    fn turn_off(&self) -> Result<()> {
        if self.list.lock_ok().is_empty() {
            let _ = std::fs::remove_dir_all(&self.store);
        }
        Ok(write_atomic(&self.off_file(), b"")?)
    }
}

fn root_of(store: &Path) -> &Path {
    store.parent().unwrap_or(store)
}

/// The user turned checkpoints on again: every project gets a new try.
pub fn clear_off(home: &Path) {
    for d in crate::util::safe_list(&root(home)) {
        let _ = std::fs::remove_file(root(home).join(d).join("mtty-off"));
    }
}

/// The folder of a session, as the last look at the sessions knows it.
fn project_of(hub: &Hub, session: &str) -> Option<Arc<Project>> {
    let cwd = lock(hub).rows.get(session)?.cwd.clone();
    hub.chat.checkpoints.project(&hub.cfg.home, Path::new(&cwd))
}

/// Whether an agent works in the project: a turn, or helpers after it. `own`: a session whose turn does not count.
fn works_in(rows: &[Value], top: &Path, own: Option<&str>) -> bool {
    rows.iter().any(|r| {
        let busy = r["busy"] == json!(true) && r["name"].as_str() != own;
        (busy || r["helpers"].as_u64().unwrap_or(0) > 0) && Path::new(crate::util::s(r, "path")).canonicalize().is_ok_and(|p| p.starts_with(top) || top.starts_with(&p))
    })
}

/// Call right before a message goes to the agent of the chat-only run `sf`, and keep the answer until it is there. `own`: a message
/// of the user; another one gets no checkpoint. It waits
/// SEND_WAIT at most, or for a rewind that runs. A checkpoint that takes longer goes on beside the agent, and counts only if
/// the agent had started no tool when it was complete.
pub async fn before(hub: &Arc<Hub>, session: &str, sf: &Path, text: &str, own: bool) -> Option<OwnedRwLockReadGuard<()>> {
    let p = project_of(hub, session)?;
    let gate = p.gate.clone().read_owned().await;
    let words = crate::chat::plain_text(text);
    let on = own && lock(hub).checkpoints_on();
    if on && !words.is_empty() && !p.off_file().exists() {
        let sent = Arc::new(AtomicBool::new(false));
        let mut job = tokio::spawn(checkpoint(hub.clone(), p, session.to_string(), sf.to_path_buf(), words, sent.clone()));
        if tokio::time::timeout(SEND_WAIT, &mut job).await.is_err() {
            sent.store(true, Ordering::SeqCst);
        }
    }
    Some(gate)
}

async fn checkpoint(hub: Arc<Hub>, p: Arc<Project>, session: String, sf: PathBuf, words: String, sent: Arc<AtomicBool>) {
    let at = now_ms();
    // The calls of the run so far, and the chat: its conversation id, else its window.
    let look = |hub: &Hub| {
        let g = lock(hub);
        let row = g.rows.get(&session)?.clone();
        let st = &g.runs.get(&sf)?.parser.state;
        let chat = st.session_id.clone().unwrap_or_else(|| crate::chat::window_key(&session, &row.window, row.created));
        Some((row.created, st.calls, st.busy, chat))
    };
    let Some((created, calls, false, chat)) = look(&hub) else { return };
    if works_in(&hub.sessions_shared().await, &p.top, Some(&session)) {
        return;
    }
    let _one = p.lock.lock().await;
    let (tree, left) = match tokio::time::timeout(TOO_SLOW, p.snapshot(b"")).await {
        Ok(Ok(x)) => x,
        Ok(Err(e)) => {
            p.forget_index();
            return crate::util::log_error(&hub.cfg.conf, "file checkpoint", &e.to_string());
        }
        Err(_) => {
            if p.turn_off().is_ok() {
                let name = p.top.file_name().unwrap_or_default().to_string_lossy();
                let text = format!("File checkpoints are off for {name}: they take too long here. To try again, turn File checkpoints off and on in Settings, Chats and alerts.");
                hub.chat.checkpoints.said.lock_ok().insert(session, json!({ "id": format!("local-{at}-cp"), "kind": "notice", "text": text, "ts": now_ms() }));
                hub.chat.checkpoints.version.fetch_add(1, Ordering::Relaxed);
            }
            return;
        }
    };
    if sent.load(Ordering::SeqCst) {
        tokio::time::sleep(SETTLE).await;
        let (h, f) = (hub.clone(), sf.clone());
        let _ = tokio::task::spawn_blocking(move || crate::chat::sync_run(&h, &f)).await;
        if !look(&hub).is_some_and(|l| (l.0, l.1) == (created, calls)) || works_in(&hub.sessions_shared().await, &p.top, Some(&session)) {
            return;
        }
    }
    if let Err(e) = p.keep(&tree, &left, at, &chat, &words).await {
        crate::util::log_error(&hub.cfg.conf, "file checkpoint", &e.to_string());
    }
    hub.chat.checkpoints.version.fetch_add(1, Ordering::Relaxed);
}

/// The messages `rewind-look` (what a rewind would change) and `rewind`.
pub async fn handle(hub: &Arc<Hub>, session: &str, m: &Value) -> Result<Value> {
    let id = crate::util::s(m, "id");
    let p = project_of(hub, session).filter(|p| p.has(id)).ok_or_else(|| anyhow!("This checkpoint is gone."))?;
    let busy = "Wait until the agents in this folder have finished.";
    // A message on its way to an agent holds the gate.
    let _gate = p.gate.try_write().map_err(|_| anyhow!(busy))?;
    if works_in(&hub.sessions().await, &p.top, None) {
        bail!(busy);
    }
    let _one = p.lock.lock().await;
    let slow = |_| anyhow!("The files took too long.");
    if m["t"] == "rewind-look" {
        let (now, _, plan) = tokio::time::timeout(PATIENT, p.look(id)).await.map_err(slow)??;
        let part = |l: &[String]| json!({ "count": l.len(), "names": l[..l.len().min(NAMES)] });
        return Ok(json!({ "t": "rewind-look", "session": session, "id": id, "now": now, "back": part(&plan.back), "change": part(&plan.change), "gone": part(&plan.gone) }));
    }
    // It runs on its own: a link that closes in the middle must not leave half of it.
    let (q, id2, seen) = (p.clone(), id.to_string(), m["now"].as_str().map(str::to_string));
    let done = tokio::spawn(async move { tokio::time::timeout(PATIENT, q.restore(&id2, seen.as_deref())).await }).await?;
    hub.chat.checkpoints.version.fetch_add(1, Ordering::Relaxed);
    let (undo, count) = done.map_err(slow)??;
    {
        // The agent hears of it with the next message. `rewound` holds the files as the agent knows them: back there, there is
        // nothing to tell.
        let mut g = lock(hub);
        if g.durable.get("rewound", session) == Some(&json!(id)) {
            g.durable.delete("rewound", session);
        } else if !g.durable.has("rewound", session) {
            g.durable.set("rewound", session, json!(undo));
        }
        g.durable.flush();
    }
    Ok(json!({ "t": "rewound", "session": session, "undo": undo, "count": count }))
}

/// Drops the old checkpoints of every project, once each day: also of a project that is no longer used.
pub async fn sweep(hub: Arc<Hub>) {
    loop {
        tokio::time::sleep(Duration::from_secs(120)).await;
        for d in crate::util::safe_list(&root(&hub.cfg.home)) {
            let store = root(&hub.cfg.home).join(d);
            let top = PathBuf::from(crate::util::s(&read_json(&store.join("mtty.json")), "top"));
            let p = {
                let mut all = hub.chat.checkpoints.projects.lock_ok();
                if top.as_os_str().is_empty() { Arc::new(Project::at(store, top)) } else { all.entry(top.clone()).or_insert_with(|| Arc::new(Project::at(store, top))).clone() }
            };
            let _one = p.lock.lock().await;
            if let Err(e) = clean(&p, now_ms()).await {
                crate::util::log_error(&hub.cfg.conf, "file checkpoints: clean", &e.to_string());
            }
        }
        hub.chat.checkpoints.version.fetch_add(1, Ordering::Relaxed);
        tokio::time::sleep(Duration::from_millis(DAY_MS)).await;
    }
}

/// Drops the old checkpoints of a store, and a store with none left. A project that is off stays off.
async fn clean(p: &Project, now: u64) -> Result<()> {
    if p.list.lock_ok().iter().any(|r| r.at + KEEP_MS >= now) {
        // The folder of the project can be gone: git needs one that exists.
        return if p.top.is_dir() { p.prune(now).await } else { Ok(()) };
    }
    p.list.lock_ok().clear();
    if !p.off_file().exists() {
        std::fs::remove_dir_all(&p.store)?;
    }
    Ok(())
}

#[cfg(test)]
mod tests;
