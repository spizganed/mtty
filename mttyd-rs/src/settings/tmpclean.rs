//! The /tmp clean of the Linux system, and the other leftovers (clean_spot). A normal Linux empties /tmp at boot or with
//! systemd-tmpfiles; the system of mtty has neither, so mttyd does it: every hour (entries untouched for TMP_AGE_IDLE), and
//! when the last session closes (entries untouched for TMP_AGE_CLOSED). It never removes what a process uses (an open file, a
//! working folder), a socket, a pipe, a lock, or the folders of tmux and X. `/tmp/claude-0` holds a folder for each Claude Code
//! session (claude-0/<folder>/<session>): it is cleaned one session folder at a time. Port of tmpclean.js.

use std::collections::HashSet;
use std::os::unix::fs::{FileTypeExt, MetadataExt};
use std::path::{Path, PathBuf};

pub const TMP_AGE_IDLE: f64 = 6.0 * 3600.0 * 1000.0;
pub const TMP_AGE_CLOSED: f64 = 3600.0 * 1000.0;
/// A folder with more entries than this is not walked to its end: it counts as in use, so nothing big goes by a guess.
const WALK_MAX: usize = 20000;

/// Names that a running system needs in /tmp, at any age. mtty-attach holds the pictures of chats (an old chat shows them);
/// the bridge transcripts stay too.
fn keep_name(n: &str) -> bool {
    let x11_lock = n.strip_prefix(".X").and_then(|r| r.strip_suffix("-lock")).is_some_and(|d| !d.is_empty() && d.chars().all(|c| c.is_ascii_digit()));
    matches!(n, "mtty-attach" | "opencode-chat" | "codex-chat" | ".X11-unix" | ".ICE-unix" | ".font-unix" | ".XIM-unix" | ".Test-unix")
        || n.starts_with("tmux-")
        || x11_lock
        || n.starts_with("systemd-")
        || n.starts_with("ssh-")
        || n.ends_with(".lock")
        || n.ends_with(".pid")
        || n.ends_with(".sock")
}

/// Folders whose entries are cleaned one level deeper (each one holds a folder for each session).
fn nested(name: &str) -> Option<usize> {
    (name == "claude-0").then_some(2)
}

#[derive(Clone, Debug, PartialEq)]
pub enum Kind {
    File,
    Dir,
    Link,
    Socket,
    Fifo,
    Other,
}

/// { path, name, kind, newest (ms: the newest change of the entry or of anything in it; None when unknown), bytes }
#[derive(Clone, Debug)]
pub struct Entry {
    pub path: String,
    pub name: String,
    pub kind: Kind,
    pub newest: Option<f64>,
    pub bytes: u64,
}

/// The entries to remove. `in_use`: the paths that a process holds (an open file, a working folder); an entry that holds one
/// of them stays. `names`: names that stay at any age (the session ids of the open chats: their folder in claude-0).
/// Pure: the caller reads the files and removes them.
pub fn tmp_victims(entries: &[Entry], in_use: &HashSet<String>, now: f64, max_age: f64, names: &HashSet<String>, use_keep: bool) -> Vec<Entry> {
    entries
        .iter()
        .filter(|e| {
            if (use_keep && keep_name(&e.name)) || names.contains(&e.name) {
                return false;
            }
            if matches!(e.kind, Kind::Socket | Kind::Fifo | Kind::Other) {
                return false;
            }
            let Some(newest) = e.newest else { return false };
            if now - newest < max_age {
                return false;
            }
            !in_use.iter().any(|p| *p == e.path || p.starts_with(&format!("{}/", e.path)))
        })
        .cloned()
        .collect()
}

/// The paths under `root` that the processes in `proc` hold: their working folder and their open files.
pub fn held_paths(root: &str, proc: &str) -> HashSet<String> {
    let mut out = HashSet::new();
    let prefix = format!("{root}/");
    let mut add = |link: PathBuf| {
        if let Ok(t) = std::fs::read_link(&link) {
            let t = t.to_string_lossy().into_owned();
            if t.starts_with(&prefix) {
                out.insert(t.strip_suffix(" (deleted)").unwrap_or(&t).to_string());
            }
        }
    };
    let Ok(rd) = std::fs::read_dir(proc) else { return HashSet::new() };
    for pid in rd.filter_map(|e| e.ok()).map(|e| e.file_name().to_string_lossy().into_owned()).filter(|p| !p.is_empty() && p.chars().all(|c| c.is_ascii_digit())) {
        let base = Path::new(proc).join(&pid);
        add(base.join("cwd"));
        let Ok(fds) = std::fs::read_dir(base.join("fd")) else { continue };
        for fd in fds.filter_map(|e| e.ok()) {
            add(fd.path());
        }
    }
    out
}

/// When a file came or changed. tar, unzip and `cp -p` give a new file its old mtime: its ctime is the time it came.
fn touched_ms(m: &std::fs::Metadata) -> f64 {
    (m.mtime() as f64 * 1000.0 + m.mtime_nsec() as f64 / 1e6).max(m.ctime() as f64 * 1000.0 + m.ctime_nsec() as f64 / 1e6)
}

/// The newest change time and the size of `path` and everything in it. newest is None when the walk passed WALK_MAX entries.
fn measure(path: &Path) -> (Option<f64>, u64) {
    let (mut newest, mut bytes, mut seen) = (0f64, 0u64, 0usize);
    let mut stack = vec![path.to_path_buf()];
    while let Some(p) = stack.pop() {
        seen += 1;
        if seen > WALK_MAX {
            return (None, bytes);
        }
        let Ok(st) = std::fs::symlink_metadata(&p) else { continue };
        newest = newest.max(touched_ms(&st));
        bytes += st.size();
        if st.is_dir() {
            if let Ok(rd) = std::fs::read_dir(&p) {
                stack.extend(rd.filter_map(|e| e.ok()).map(|e| e.path()));
            }
        }
    }
    (Some(newest), bytes)
}

fn kind_of(st: &std::fs::Metadata) -> Kind {
    let t = st.file_type();
    if t.is_symlink() { Kind::Link } else if t.is_dir() { Kind::Dir } else if t.is_file() { Kind::File } else if t.is_socket() { Kind::Socket } else if t.is_fifo() { Kind::Fifo } else { Kind::Other }
}

/// The entries of `dir` to look at: its children, and the children `depth` levels down in a nested folder.
fn entries_of(dir: &Path, depth: usize, pass: &dyn Fn(&str) -> bool) -> Vec<Entry> {
    let mut out = Vec::new();
    let Ok(rd) = std::fs::read_dir(dir) else { return out };
    for e in rd.filter_map(|e| e.ok()) {
        let name = e.file_name().to_string_lossy().into_owned();
        let path = dir.join(&name);
        let Ok(st) = std::fs::symlink_metadata(&path) else { continue };
        if depth == 1 {
            if let Some(n) = nested(&name).filter(|_| st.is_dir()) {
                out.extend(entries_of(&path, n, pass));
                continue;
            }
        }
        if depth > 1 && st.is_dir() {
            out.extend(entries_of(&path, depth - 1, pass));
            continue;
        }
        // Before the walk of a folder: a spot with a name filter does not measure the rest.
        if !pass(&name) {
            continue;
        }
        let kind = kind_of(&st);
        let (newest, bytes) = if kind == Kind::Dir { measure(&path) } else { (Some(touched_ms(&st)), st.size()) };
        out.push(Entry { path: path.display().to_string(), name, kind, newest, bytes });
    }
    out
}

fn remove_all(victims: &[Entry]) -> (u64, u64) {
    let (mut count, mut bytes) = (0, 0);
    for v in victims {
        let p = Path::new(&v.path);
        let ok = match std::fs::symlink_metadata(p) {
            Ok(m) if m.is_dir() => std::fs::remove_dir_all(p).is_ok(),
            Ok(_) => std::fs::remove_file(p).is_ok(),
            Err(_) => true,
        };
        if ok {
            count += 1;
            bytes += v.bytes;
        }
    }
    (count, bytes)
}

/// The result of a clean: how many entries and bytes went, and when.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Cleaned {
    pub count: u64,
    pub bytes: u64,
    pub at: u64,
}

/// Cleans `root` (/tmp): removes the entries that `tmp_victims` picks.
pub fn clean_tmp(root: &str, max_age: f64, names: &HashSet<String>, now: f64) -> Cleaned {
    let victims = tmp_victims(&entries_of(Path::new(root), 1, &|_| true), &held_paths(root, "/proc"), now, max_age, names, true);
    let (count, bytes) = remove_all(&victims);
    Cleaned { count, bytes, at: now as u64 }
}

/// One more folder of leftovers that a normal Linux rotates or that no program removes (the session-env folders of Claude Code,
/// old chat streams of mtty, downloaded .deb files of apt). `only`: only these names. `keep`: name prefixes that stay (the
/// open sessions). `busy`: a folder: when a process holds a file in it, the spot waits (for example /var/lib/dpkg while apt
/// runs). `empty`: only empty files. `locks`: only lock files that no process holds.
#[derive(Default, Clone)]
pub struct Spot {
    pub dir: String,
    pub max_age: f64,
    pub only: Option<fn(&str) -> bool>,
    pub keep: Vec<String>,
    pub busy: Option<String>,
    pub empty: bool,
    pub locks: bool,
}

pub fn clean_spot(spot: &Spot, now: f64) -> (u64, u64) {
    if spot.busy.as_ref().is_some_and(|b| !held_paths(b, "/proc").is_empty()) {
        return (0, 0);
    }
    let pass = |n: &str| spot.only.is_none_or(|f| f(n)) && !spot.keep.iter().any(|k| n.starts_with(k.as_str()));
    let entries: Vec<Entry> = entries_of(Path::new(&spot.dir), 1, &pass)
        .into_iter()
        .filter(|e| !spot.empty || (e.kind == Kind::File && e.bytes == 0))
        .filter(|e| !spot.locks || e.kind == Kind::File)
        .collect();
    // locks: a lock file stays while a process holds it open; a dead one goes (a flock holder keeps the file open).
    remove_all(&tmp_victims(&entries, &held_paths(&spot.dir, "/proc"), now, spot.max_age, &HashSet::new(), !spot.locks))
}

/// Empties a log that grew over `max` bytes (a log that nothing rotates, /var/log/dpkg.log). A running dpkg holds it: it waits.
pub fn trim_log(log: &str, max: u64, busy: Option<&str>) -> (u64, u64) {
    if busy.is_some_and(|b| !held_paths(b, "/proc").is_empty()) {
        return (0, 0);
    }
    let Ok(m) = std::fs::symlink_metadata(log) else { return (0, 0) };
    if m.size() <= max {
        return (0, 0);
    }
    match std::fs::OpenOptions::new().write(true).open(log).and_then(|f| f.set_len(0)) {
        Ok(()) => (1, m.size()),
        Err(_) => (0, 0),
    }
}

/// A spot or a log to trim.
pub enum Job {
    Dir(Spot),
    Log { log: String, max: u64, busy: Option<String> },
}

/// The /tmp clean, then each spot: one total.
pub fn clean_all(root: &str, max_age: f64, names: &HashSet<String>, spots: &[Job], now: f64) -> Cleaned {
    let mut r = clean_tmp(root, max_age, names, now);
    for s in spots {
        let (c, b) = match s {
            Job::Log { log, max, busy } => trim_log(log, *max, busy.as_deref()),
            Job::Dir(sp) => clean_spot(sp, now),
        };
        r.count += c;
        r.bytes += b;
    }
    r
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::common::temp_dir;
    use std::fs;

    const H: f64 = 3600.0 * 1000.0;
    fn now_ms() -> f64 {
        crate::util::now_ms() as f64
    }
    fn set_time(p: &Path, secs: f64) {
        let t = std::time::UNIX_EPOCH + std::time::Duration::from_secs_f64(secs);
        std::fs::File::open(p).unwrap().set_modified(t).unwrap();
    }

    #[test]
    fn old_entries_go_new_held_kept_names_sockets_and_unknown_ages_stay() {
        let now = 100.0 * H;
        let e = |name: &str, kind: Kind, age: Option<f64>| Entry { path: format!("/tmp/{name}"), name: name.into(), kind, newest: age.map(|a| now - a), bytes: 1 };
        let list = vec![
            e("old", Kind::Dir, Some(10.0 * H)), e("new", Kind::Dir, Some(H)), e("tmux-0", Kind::Dir, Some(50.0 * H)), e("s.sock", Kind::File, Some(50.0 * H)),
            e("sock", Kind::Socket, Some(50.0 * H)), e("held", Kind::Dir, Some(50.0 * H)), e("huge", Kind::Dir, None), e("x.lock", Kind::File, Some(50.0 * H)),
            e("mtty-attach", Kind::Dir, Some(50.0 * H)), e("sess-1", Kind::Dir, Some(50.0 * H)),
        ];
        let held: HashSet<String> = ["/tmp/held/out.txt".to_string()].into();
        let names: HashSet<String> = ["sess-1".to_string()].into();
        let out: Vec<String> = tmp_victims(&list, &held, now, 6.0 * H, &names, true).into_iter().map(|v| v.name).collect();
        assert_eq!(out, ["old"]);
    }

    #[test]
    fn a_file_just_unpacked_with_an_old_mtime_stays() {
        let root = temp_dir("tmpclean-tar");
        fs::create_dir(root.join("src")).unwrap();
        fs::write(root.join("src/f"), "x").unwrap();
        fs::write(root.join("one"), "x").unwrap();
        for p in ["src/f", "src", "one"] {
            set_time(&root.join(p), 1_700_000_000.0);
        }
        assert_eq!(clean_tmp(&root.display().to_string(), 6.0 * H, &HashSet::new(), now_ms()).count, 0);
        assert_eq!(clean_tmp(&root.display().to_string(), 6.0 * H, &HashSet::new(), now_ms() + 7.0 * H).count, 2);
    }

    /// A test cannot set the ctime: the cleans below run 10 h from now, and a new entry has its mtime there.
    fn later() -> f64 {
        now_ms() + 10.0 * H
    }

    #[test]
    fn clean_tmp_removes_an_old_folder_keeps_a_new_one_and_cleans_claude_0_one_session_at_a_time() {
        let root = temp_dir("tmpclean");
        let new = later() / 1000.0;
        let mk = |p: &str, t: Option<f64>| {
            fs::create_dir_all(root.join(p)).unwrap();
            fs::write(root.join(p).join("f"), "x").unwrap();
            if let Some(t) = t {
                set_time(&root.join(p).join("f"), t);
                set_time(&root.join(p), t);
            }
        };
        mk("stale", None);
        mk("fresh", Some(new));
        mk("claude-0/-root-x/old-session", None);
        mk("claude-0/-root-x/live-session", Some(new));
        let r = clean_tmp(&root.display().to_string(), 6.0 * H, &HashSet::new(), later());
        assert!(!root.join("stale").exists());
        assert!(root.join("fresh").exists());
        assert!(!root.join("claude-0/-root-x/old-session").exists());
        assert!(root.join("claude-0/-root-x/live-session").exists());
        assert_eq!(r.count, 2);
    }

    fn is_deb(n: &str) -> bool {
        n.ends_with(".deb")
    }
    fn is_lock(n: &str) -> bool {
        n.ends_with(".lock")
    }

    #[test]
    fn clean_spot_old_names_go_kept_prefixes_other_names_new_entries_and_a_busy_spot_stay() {
        let root = temp_dir("cleanspot");
        let mk = |n: &str, t: Option<f64>| {
            fs::write(root.join(n), "x").unwrap();
            if let Some(t) = t {
                set_time(&root.join(n), t);
            }
        };
        mk("a.deb", None);
        mk("b.deb", Some(later() / 1000.0));
        mk("lock", None);
        mk("open.claude.json.stream", None);
        mk("gone.claude.json.stream", None);
        let dir = root.display().to_string();
        let spot = |f: &dyn Fn(&mut Spot)| {
            let mut s = Spot { dir: dir.clone(), max_age: 6.0 * H, ..Default::default() };
            f(&mut s);
            s
        };
        assert_eq!(clean_spot(&spot(&|s| s.only = Some(is_deb)), later()).0, 1);
        assert!(!root.join("a.deb").exists());
        assert!(root.join("b.deb").exists());
        assert!(root.join("lock").exists());
        clean_spot(&spot(&|s| s.keep = vec!["open.".into()]), later());
        assert!(root.join("open.claude.json.stream").exists());
        assert!(!root.join("gone.claude.json.stream").exists());
        mk("c.deb", None);
        let busy = temp_dir("cleanspot-busy");
        let _fd = fs::File::create(busy.join("lock")).unwrap();
        assert_eq!(clean_spot(&spot(&|s| s.busy = Some(busy.display().to_string())), later()).0, 0);
        assert!(root.join("c.deb").exists());
    }

    #[test]
    fn a_dead_lock_goes_a_held_lock_stays_empty_files_go_and_trim_log_empties_a_big_log() {
        let root = temp_dir("cleanspot-lock");
        let mk = |n: &str, body: &str| fs::write(root.join(n), body).unwrap();
        mk("dead.lock", "");
        mk("held.lock", "");
        mk("empty.json", "");
        mk("full.json", "x");
        let dir = root.display().to_string();
        let held = fs::File::open(root.join("held.lock")).unwrap();
        let locks = Spot { dir: dir.clone(), max_age: H, only: Some(is_lock), locks: true, ..Default::default() };
        assert_eq!(clean_spot(&locks, later()).0, 1);
        drop(held);
        assert!(!root.join("dead.lock").exists());
        assert!(root.join("held.lock").exists());
        assert_eq!(clean_spot(&Spot { dir, max_age: H, empty: true, ..Default::default() }, later()).0, 1);
        assert!(!root.join("empty.json").exists());
        assert!(root.join("full.json").exists());
        let log = root.join("dpkg.log");
        fs::write(&log, "x".repeat(2000)).unwrap();
        let l = log.display().to_string();
        assert_eq!(trim_log(&l, 5000, None).0, 0);
        assert_eq!(trim_log(&l, 1000, None).0, 1);
        assert_eq!(fs::metadata(&log).unwrap().len(), 0);
    }
}
