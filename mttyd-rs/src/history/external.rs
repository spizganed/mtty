//! Chats that run outside mtty: a `claude -p` job, a `claude` or `codex` in another terminal. Two processes on one
//! conversation break it, so mttyd must know them: it shows them as active and follows them read only.
//! Two sources, both exact:
//! - Claude Code keeps a file for each process in `<config>/sessions/<pid>.json` (pid, sessionId, cwd, procStart, startedAt).
//!   A file stays after the process ends: the process is alive only when /proc/<pid>/stat has the same start time.
//! - Any agent that resumes a chat has its id on the command line (`claude --resume <id>`, `codex resume <id>`).
//!
//! A process is mtty's own when a root process of a window (the shell of a host session) is its ancestor and no other agent
//! is between them. A job that an agent of mtty starts (`claude -p` from the Bash tool) is not mtty's own.

use regex::Regex;
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

/// The fields of /proc/<pid>/stat after the name (field 3 on).
fn stat_rest(pid: i64, proc: &Path) -> Option<Vec<String>> {
    let stat = std::fs::read_to_string(proc.join(pid.to_string()).join("stat")).ok()?;
    // The name (field 2) is in parentheses and can hold spaces: count from the last ')'.
    let at = stat.rfind(')')?;
    Some(stat.get(at + 2..)?.split(' ').map(str::to_string).collect())
}

/// The start time of `pid` in clock ticks (field 22 of /proc/<pid>/stat), as a string. None when the process is gone.
pub fn proc_start(pid: i64, proc: &Path) -> Option<String> {
    stat_rest(pid, proc)?.get(19).cloned()
}

/// True when `pid` runs and is the process that had the start time `start` (a pid can go to another process).
pub fn runs_since(pid: i64, start: &str) -> bool {
    stat_rest(pid, Path::new("/proc")).is_some_and(|s| s[0] != "Z" && s.get(19).is_some_and(|x| x == start))
}

/// The parent of `pid`, or None.
pub fn parent_of(pid: i64, proc: &Path) -> Option<i64> {
    stat_rest(pid, proc)?.get(1)?.parse().ok().filter(|p| *p != 0)
}

const AGENTS: &[&str] = &["claude", "codex", "opencode", "hermes", "omp", "pi", "cursor-agent", "agy", "dsh", "gemini"];

fn base(a: &str) -> &str {
    a.rsplit('/').next().unwrap_or("")
}

/// True when `args` run an agent. An interpreter (node, python, bun) runs the script that names the agent.
pub fn is_agent(args: &[String]) -> bool {
    static R: OnceLock<Regex> = OnceLock::new();
    let interp = R.get_or_init(|| Regex::new(r"^(node|nodejs|bun|python[0-9.]*|deno)$").unwrap());
    let first = args.first().map(|a| base(a)).unwrap_or("");
    if AGENTS.contains(&first) {
        return true;
    }
    interp.is_match(first) && args.iter().skip(1).find(|a| !a.starts_with('-')).is_some_and(|a| AGENTS.contains(&base(a)))
}

/// True when `pid` belongs to a mtty window: a root in `roots` is its ancestor, and no agent is between them.
/// `args_of`: pid to argv. `shells`: the shells of the shell windows. What the user starts in one runs outside mtty, also
/// when mttyd (a root for its own probes) is an ancestor of that shell through the pty host.
pub fn owned_by(pid: i64, roots: &HashSet<i64>, args_of: &dyn Fn(i64) -> Option<Vec<String>>, proc: &Path, shells: &HashSet<i64>) -> bool {
    let mut p = pid;
    for _ in 0..12 {
        if p == 0 {
            break;
        }
        if shells.contains(&p) {
            return false;
        }
        if roots.contains(&p) {
            return true;
        }
        let Some(up) = parent_of(p, proc) else { return false };
        if up == 1 {
            return false;
        }
        if !roots.contains(&up) && is_agent(&args_of(up).unwrap_or_default()) {
            return false;
        }
        p = up;
    }
    false
}

/// A process file of a Claude Code config folder.
#[derive(Debug, Clone, PartialEq)]
pub struct ClaudeProc {
    pub pid: i64,
    pub id: String,
    pub cwd: Option<String>,
    pub proc_start: Option<String>,
    pub since: Option<i64>,
}

/// The process files of a Claude Code config folder.
pub fn claude_processes(config_dir: &Path) -> Vec<ClaudeProc> {
    static R: OnceLock<Regex> = OnceLock::new();
    let name = R.get_or_init(|| Regex::new(r"^[0-9]+\.json$").unwrap());
    let dir = config_dir.join("sessions");
    let mut out = Vec::new();
    for f in crate::util::safe_list(&dir) {
        if !name.is_match(&f) {
            continue;
        }
        let e = crate::util::read_json(&dir.join(&f));
        let pid = e["pid"].as_i64().or_else(|| e["pid"].as_str().and_then(|s| s.parse().ok())).unwrap_or(0);
        let Some(id) = e["sessionId"].as_str().filter(|s| !s.is_empty()) else { continue };
        if pid == 0 {
            continue;
        }
        let ps = match &e["procStart"] { serde_json::Value::Null => None, serde_json::Value::String(s) => Some(s.clone()), v => Some(v.to_string()) };
        out.push(ClaudeProc { pid, id: id.to_string(), cwd: e["cwd"].as_str().filter(|s| !s.is_empty()).map(str::to_string), proc_start: ps, since: e["startedAt"].as_i64() });
    }
    out
}

/// The conversation ids on a command line (`args`: argv). The flags that name a conversation to resume or to start, for each
/// agent CLI. `codex resume <id>` is a sub-command.
pub fn ids_in_args(args: &[String]) -> Vec<String> {
    static ID: OnceLock<Regex> = OnceLock::new();
    static UUID: OnceLock<Regex> = OnceLock::new();
    static EQ: OnceLock<Regex> = OnceLock::new();
    let id = ID.get_or_init(|| Regex::new(r"^[0-9A-Za-z_-]{8,100}$").unwrap());
    let uuid = UUID.get_or_init(|| Regex::new(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$").unwrap());
    let eq = EQ.get_or_init(|| Regex::new(r"^(--resume|--session-id|--session)=(.+)$").unwrap());
    let flags = ["--resume", "-r", "--session-id", "--session", "-s", "resume"];
    let mut ids: Vec<String> = Vec::new();
    for (i, a) in args.iter().enumerate() {
        if let Some(m) = eq.captures(a) {
            if id.is_match(&m[2]) {
                ids.push(m[2].to_string());
            }
        } else if flags.contains(&a.as_str()) && args.get(i + 1).is_some_and(|n| id.is_match(n)) {
            ids.push(args[i + 1].clone());
        }
    }
    // `codex resume [flags] <id>`: the id is the last word, after the flags.
    if let Some(sub) = args.iter().position(|a| a == "resume") {
        if let Some(last) = args.last() {
            if sub > 0 && args.len() > sub + 2 && uuid.is_match(last) && !ids.contains(last) {
                ids.push(last.clone());
            }
        }
    }
    ids
}

/// Each process: (pid, ppid, args).
pub fn processes(proc: &Path) -> Vec<(i64, Option<i64>, Vec<String>)> {
    let mut out = Vec::new();
    for n in crate::util::safe_list(proc) {
        let Ok(pid) = n.parse::<i64>() else { continue };
        let Ok(raw) = std::fs::read(proc.join(&n).join("cmdline")) else { continue };
        let args: Vec<String> = raw.split(|b| *b == 0).filter(|s| !s.is_empty()).map(|s| String::from_utf8_lossy(s).into_owned()).collect();
        if args.is_empty() {
            continue;
        }
        out.push((pid, parent_of(pid, proc), args));
    }
    out
}

/// An outside chat: the process and when it started (epoch ms).
#[derive(Debug, Clone, PartialEq)]
pub struct Outside {
    pub pid: Option<i64>,
    pub since: Option<i64>,
}

impl Outside {
    pub fn json(&self) -> serde_json::Value {
        serde_json::json!({ "pid": self.pid, "since": self.since })
    }
}

/// The chats that run outside mtty: conversation id to the process. `config_dirs`: the Claude Code config folders. `roots`:
/// the pids of the root processes of the mtty windows. `shells`: the pids of the shells of the shell windows (see `owned_by`).
pub fn external_chats(config_dirs: &[PathBuf], roots: &HashSet<i64>, shells: &HashSet<i64>, proc: &Path) -> HashMap<String, Outside> {
    let list = processes(proc);
    let by_pid: HashMap<i64, Vec<String>> = list.iter().map(|(p, _, a)| (*p, a.clone())).collect();
    let args_of = |x: i64| by_pid.get(&x).cloned();
    let own = |pid: i64| owned_by(pid, roots, &args_of, proc, shells);
    let mut found: HashMap<String, Outside> = HashMap::new();
    fn add(found: &mut HashMap<String, Outside>, id: &str, pid: i64, since: Option<i64>) {
        if found.get(id).is_none_or(|old| since.unwrap_or(0) > old.since.unwrap_or(0)) {
            found.insert(id.to_string(), Outside { pid: Some(pid), since });
        }
    }
    for dir in config_dirs {
        for p in claude_processes(dir) {
            if p.proc_start.is_none() || proc_start(p.pid, proc) != p.proc_start || own(p.pid) {
                continue;
            }
            add(&mut found, &p.id, p.pid, p.since);
        }
    }
    for (pid, _, args) in &list {
        let ids = ids_in_args(args);
        if ids.is_empty() || own(*pid) {
            continue;
        }
        let since = std::fs::metadata(proc.join(pid.to_string())).and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis() as i64);
        for id in ids {
            if !found.contains_key(&id) {
                add(&mut found, &id, *pid, since);
            }
        }
    }
    found
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    struct Fake {
        dir: PathBuf,
        proc: PathBuf,
        config: PathBuf,
    }

    impl Fake {
        fn new(name: &str) -> Fake {
            let dir = std::env::temp_dir().join(format!("hist-ex-{}-{name}", std::process::id()));
            let _ = std::fs::remove_dir_all(&dir);
            let proc = dir.join("proc");
            let config = dir.join(".claude-b");
            std::fs::create_dir_all(config.join("sessions")).unwrap();
            std::fs::create_dir_all(&proc).unwrap();
            Fake { dir, proc, config }
        }
        /// A fake /proc: each process has a stat line (field 22 is the start time) and a cmdline.
        fn add(&self, pid: i64, ppid: i64, args: &[&str]) {
            let d = self.proc.join(pid.to_string());
            std::fs::create_dir_all(&d).unwrap();
            let rest = format!("S {ppid} {} {}", ["0"; 17].join(" "), 1000 + pid); // fields 3 to 22
            let name = args[0].rsplit('/').next().unwrap();
            std::fs::write(d.join("stat"), format!("{pid} ({name} x) {rest} 0 0\n")).unwrap();
            std::fs::write(d.join("cmdline"), format!("{}\0", args.join("\0"))).unwrap();
        }
        fn registry(&self, pid: i64, id: &str, start: i64) {
            std::fs::write(self.config.join("sessions").join(format!("{pid}.json")), json!({ "pid": pid, "sessionId": id, "cwd": "/root/p", "procStart": start.to_string(), "startedAt": 5000 + pid }).to_string()).unwrap();
        }
    }

    impl Drop for Fake {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.dir);
        }
    }

    fn v(a: &[&str]) -> Vec<String> {
        a.iter().map(|s| s.to_string()).collect()
    }
    fn set(a: &[i64]) -> HashSet<i64> {
        a.iter().copied().collect()
    }

    #[test]
    fn proc_start_reads_field_22() {
        let f = Fake::new("ps");
        f.add(10, 1, &["claude"]);
        assert_eq!(proc_start(10, &f.proc).as_deref(), Some("1010"));
        assert_eq!(proc_start(99, &f.proc), None);
    }

    #[test]
    fn ids_of_each_agent_cli() {
        assert_eq!(ids_in_args(&v(&["claude", "--resume", "0b9aceee-a4ad-4d1b-b139-61137e0ca0a6", "--model", "x"])), v(&["0b9aceee-a4ad-4d1b-b139-61137e0ca0a6"]));
        assert_eq!(ids_in_args(&v(&["claude", "-p", "hi", "--session-id", "aaaaaaaa-1111"])), v(&["aaaaaaaa-1111"]));
        assert_eq!(ids_in_args(&v(&["codex", "resume", "-m", "gpt", "01a1d204-5dd2-7c63-855a-6a324945fb07"])), v(&["01a1d204-5dd2-7c63-855a-6a324945fb07"]));
        assert_eq!(ids_in_args(&v(&["codex", "resume", "01a1d204-5dd2-7c63-855a-6a324945fb07"])), v(&["01a1d204-5dd2-7c63-855a-6a324945fb07"]));
        assert_eq!(ids_in_args(&v(&["opencode", "--session", "ses_abcdefgh12"])), v(&["ses_abcdefgh12"]));
        assert_eq!(ids_in_args(&v(&["hermes", "chat", "-r", "local-3f9a1fab"])), v(&["local-3f9a1fab"]));
        assert_eq!(ids_in_args(&v(&["claude", "--resume=abcdefgh-12"])), v(&["abcdefgh-12"]));
        assert!(ids_in_args(&v(&["ls", "-r", "x"])).is_empty());
    }

    #[test]
    fn is_agent_behind_an_interpreter() {
        assert!(is_agent(&v(&["/root/.local/bin/claude", "-p"])));
        assert!(is_agent(&v(&["python3", "/root/.local/bin/hermes", "chat"])));
        assert!(is_agent(&v(&["node", "--no-warnings", "/usr/bin/codex"])));
        assert!(!is_agent(&v(&["/bin/bash", "-c", "claude -p hi"])));
        assert!(!is_agent(&v(&["sh", "/root/.config/mtty/codex.sh", "resume"])));
    }

    #[test]
    fn a_live_job_outside_counts_a_stale_file_and_windows_do_not() {
        let f = Fake::new("live");
        f.add(100, 1, &["/opt/ptyhost"]);
        f.add(200, 100, &["/bin/sh", "-c", "claude --settings x; exec fish"]); // the root of a mtty window
        f.add(201, 200, &["claude", "--settings", "x", "--resume", "own-chat-0001"]);
        f.add(300, 201, &["/bin/bash", "-c", "claude -p job"]); // the Bash tool of that agent
        f.add(301, 300, &["claude", "-p", "job"]); // a job that the agent started: not mtty's own
        f.add(400, 1, &["claude", "--resume", "other-term-0001"]); // a claude in another terminal
        f.registry(201, "own-chat-0001", 1201);
        f.registry(301, "job-chat-0001", 1301);
        f.registry(500, "gone-chat-0001", 1500); // the process ended: no /proc/500
        f.registry(400, "reused-pid-0001", 9999); // pid 400 now runs another process: the start time differs
        let found = external_chats(&[f.config.clone()], &set(&[200]), &set(&[]), &f.proc);
        let mut keys: Vec<_> = found.keys().cloned().collect();
        keys.sort();
        assert_eq!(keys, v(&["job-chat-0001", "other-term-0001"]));
        assert_eq!(found["job-chat-0001"], Outside { pid: Some(301), since: Some(5301) });
        assert_eq!(found["other-term-0001"].pid, Some(400));
    }

    #[test]
    fn a_wrapper_script_between_root_and_agent_is_still_own() {
        let f = Fake::new("wrap");
        f.add(200, 1, &["/bin/sh", "-c", "sh codex.sh resume abc; exec fish"]);
        f.add(201, 200, &["sh", "/root/.config/mtty/codex.sh", "resume", "01a1d204-5dd2-7c63-855a-6a324945fb07"]);
        f.add(202, 201, &["codex", "resume", "01a1d204-5dd2-7c63-855a-6a324945fb07"]);
        assert_eq!(external_chats(&[], &set(&[200]), &set(&[]), &f.proc).len(), 0);
        assert_eq!(external_chats(&[], &set(&[]), &set(&[]), &f.proc).len(), 1);
    }

    #[test]
    fn a_claude_p_in_a_shell_window_runs_outside() {
        let f = Fake::new("shell");
        f.add(100, 1, &["node", "server.js"]); // mttyd: a root for its own probes
        f.add(110, 100, &["mtty-ptyhost"]); // the pty host, a child of mttyd
        f.add(120, 110, &["fish"]); // the shell of a shell window
        f.add(130, 120, &["claude", "-p", "hi"]);
        f.registry(130, "job-1", 1130);
        f.add(140, 110, &["/bin/sh", "-c", "claude"]); // the root of an agent window
        f.add(150, 140, &["claude"]);
        f.registry(150, "win-1", 1150);
        let map = external_chats(&[f.config.clone()], &set(&[100, 140]), &set(&[120]), &f.proc);
        assert_eq!(map.keys().cloned().collect::<Vec<_>>(), v(&["job-1"]));
    }
}
