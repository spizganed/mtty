//! The process manager of the Linux system. A normal Linux has systemd and a PID 1 that know each process, cgroups that hold
//! back a background job, and an OOM daemon (systemd-oomd, earlyoom). The system of mtty has none of them: no cgroups, no PSI,
//! no PID 1 in /proc. mttyd reads /proc itself: who started each process (the environment tags MTTY_SESSION and MTTY_SVC), its
//! RAM, CPU, disk writes and age. It gives background work a low priority (nice, ionice, the small cores), marks build daemons
//! as the first ones for the kernel OOM killer, stops a build daemon that is idle, and acts before Android kills the app for
//! low memory. Port of procs.js.

use crate::util::LockExt;
use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::{Mutex, OnceLock};

/// Clock ticks a second (USER_HZ).
const TICK: f64 = 100.0;
pub const BUILD_IDLE_MS: u64 = 15 * 60 * 1000;
/// A build daemon with no CPU use for this long works on nothing now: low memory may stop it. One sample of the rules.
pub const BUILD_RESTING_MS: u64 = 30 * 1000;
const IDLE_CPU: f64 = 0.005;
/// Low memory: less than this share of RAM is available, and less than LOW_SWAP of the swap is free.
pub const LOW_MEM: f64 = 0.08;
pub const LOW_SWAP: f64 = 0.2;

fn read(p: impl AsRef<Path>) -> Option<String> {
    std::fs::read(p).ok().map(|b| String::from_utf8_lossy(&b).into_owned())
}

/// Fields of /proc/<pid>/stat.
#[derive(Debug, PartialEq)]
pub struct Stat {
    pub comm: String,
    pub state: String,
    pub ppid: u32,
    pub ticks: u64,
    pub nice: i64,
    pub threads: i64,
    pub start: u64,
    pub rss_pages: u64,
}

/// The name is in parentheses and can hold spaces.
pub fn parse_stat(text: &str) -> Stat {
    let close = text.rfind(')').unwrap_or(0);
    let comm = text.get(text.find('(').map(|i| i + 1).unwrap_or(0)..close).unwrap_or("").to_string();
    // f[0] is field 3 (state)
    let f: Vec<&str> = text.get(close + 2..).unwrap_or("").split(' ').collect();
    let n = |i: usize| f.get(i).and_then(|x| x.trim().parse::<i64>().ok()).unwrap_or(0);
    Stat { comm, state: f.first().unwrap_or(&"").to_string(), ppid: n(1) as u32, ticks: (n(11) + n(12)) as u64, nice: n(16), threads: n(17), start: n(19) as u64, rss_pages: n(21) as u64 }
}

/// One process. The table fills the last group of fields.
#[derive(Clone, Default, Debug)]
pub struct Proc {
    pub pid: u32,
    pub ppid: u32,
    pub comm: String,
    pub args: String,
    pub session: Option<String>,
    pub svc: Option<String>,
    pub ticks: u64,
    pub start: u64,
    pub rss: u64,
    pub writes: u64,
    pub nice: i64,
    pub state: String,
    pub kind: &'static str,
    pub name: String,
    pub cpu: f64,
    pub idle_ms: u64,
    pub is_self: bool,
}

/// The kind of a process, for the screen and the rules.
pub fn classify(p: &Proc) -> &'static str {
    let a = &p.args;
    // Only java: a prompt or a file name can hold these words too.
    if p.comm == "java" && ["GradleDaemon", "KotlinCompileDaemon", "org.jetbrains.kotlin.daemon", "kotlin-daemon"].iter().any(|x| a.contains(x)) {
        return "build";
    }
    // The Android process of the app itself (its threads draw the screen): /proc shows it next to the Linux system.
    if p.comm.starts_with("com.spizganed.mtty") || a.starts_with("com.spizganed.mtty") {
        return "app";
    }
    if p.svc.as_deref().is_some_and(|s| !s.is_empty()) {
        return "service";
    }
    if p.session.as_deref().is_some_and(|s| !s.is_empty()) {
        return "chat";
    }
    if matches!(p.comm.as_str(), "mtty-sync" | "mtty-ptyhost" | "mttyd") || a.contains("mttyd/server.js") || a.starts_with("node server.js") || p.comm.starts_with("tmux") {
        return "mtty";
    }
    "other"
}

/// A short name for people: the program, or the main class of a Java process.
pub fn name_of(p: &Proc) -> String {
    let a = &p.args;
    if p.comm == "java" && a.contains("GradleDaemon") {
        return "Gradle daemon".into();
    }
    if p.comm == "java" && (a.contains("KotlinCompileDaemon") || a.contains("kotlin.daemon")) {
        return "Kotlin daemon".into();
    }
    if a.contains("server.js") && p.kind == "mtty" {
        return "mttyd".into();
    }
    let first = a.split(' ').next().filter(|x| !x.is_empty()).unwrap_or(&p.comm);
    let base = Some(first.rsplit('/').next().unwrap_or("")).filter(|x| !x.is_empty()).unwrap_or(&p.comm).to_string();
    let python = base.strip_prefix("python").is_some_and(|r| r.chars().all(|c| c.is_ascii_digit() || c == '.'));
    // An interpreter names its script: "python server.py", "node bridge.mjs".
    if python || matches!(base.as_str(), "node" | "bun" | "deno" | "ruby" | "perl" | "bash" | "sh") {
        // `sh -c '<commands>'` names no script: the program name stays.
        let words: Vec<&str> = a.split(' ').skip(1).collect();
        let script = if words.contains(&"-c") { None } else { words.iter().find(|x| !x.is_empty() && !x.starts_with('-')) };
        if let Some(s) = script.filter(|s| s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '/' | '@' | '+' | '-'))) {
            return format!("{base} {}", s.rsplit('/').next().unwrap_or(""));
        }
    }
    base
}

/// The small cores: the CPUs with the lowest top frequency. Empty when all cores are the same.
pub fn small_cores(sys: &str) -> Vec<u32> {
    let mut freq: Vec<(u32, u64)> = Vec::new();
    for n in crate::util::safe_list(Path::new(sys)) {
        let Some(id) = n.strip_prefix("cpu").and_then(|r| r.parse::<u32>().ok()) else { continue };
        if let Some(f) = read(Path::new(sys).join(&n).join("cpufreq/cpuinfo_max_freq")).and_then(|t| t.trim().parse::<u64>().ok()) {
            freq.push((id, f));
        }
    }
    let Some(low) = freq.iter().map(|x| x.1).min() else { return vec![] };
    let mut out: Vec<u32> = freq.iter().filter(|x| x.1 == low).map(|x| x.0).collect();
    out.sort();
    if !out.is_empty() && out.len() < freq.len() { out } else { vec![] }
}

/// RAM and swap in bytes, from /proc/meminfo.
#[derive(Clone, Copy, Default, Debug)]
pub struct MemInfo {
    pub total: f64,
    pub available: f64,
    pub swap_total: f64,
    pub swap_free: f64,
}

pub fn mem_info(text: &str) -> MemInfo {
    let kb = |k: &str| -> f64 {
        text.lines().find_map(|l| l.strip_prefix(&format!("{k}:")).map(|r| r.trim().split_whitespace().next().and_then(|x| x.parse::<f64>().ok()).unwrap_or(0.0))).unwrap_or(0.0) * 1024.0
    };
    MemInfo { total: kb("MemTotal"), available: kb("MemAvailable"), swap_total: kb("SwapTotal"), swap_free: kb("SwapFree") }
}

pub fn low_memory(m: &MemInfo) -> bool {
    m.total > 0.0 && m.available / m.total < LOW_MEM && (m.swap_total == 0.0 || m.swap_free / m.swap_total < LOW_SWAP)
}

type Fixed = (String, Option<String>, Option<String>);
/// The command line and the tags of a program never change: they are read once for each pid, start time and name (an exec keeps
/// the pid and the start time, and changes the name).
fn fixed() -> &'static Mutex<HashMap<String, Fixed>> {
    static F: OnceLock<Mutex<HashMap<String, Fixed>>> = OnceLock::new();
    F.get_or_init(|| Mutex::new(HashMap::new()))
}

/// Every process of the system that mttyd may see.
pub fn read_procs(proc: &str) -> Vec<Proc> {
    let mut out = Vec::new();
    let mut live: HashSet<String> = HashSet::new();
    let mut cache = fixed().lock_ok();
    for pid in crate::util::safe_list(Path::new(proc)).into_iter().filter(|x| !x.is_empty() && x.chars().all(|c| c.is_ascii_digit())) {
        let Some(stat) = read(format!("{proc}/{pid}/stat")) else { continue };
        let s = parse_stat(&stat);
        let key = format!("{proc}:{pid}:{}:{}", s.start, s.comm);
        live.insert(key.clone());
        let f = match cache.get(&key) {
            Some(f) => f.clone(),
            None => {
                let args = read(format!("{proc}/{pid}/cmdline")).unwrap_or_default().split('\0').filter(|x| !x.is_empty()).collect::<Vec<_>>().join(" ");
                let (mut session, mut svc) = (None, None);
                for kv in read(format!("{proc}/{pid}/environ")).unwrap_or_default().split('\0') {
                    if let Some(v) = kv.strip_prefix("MTTY_SESSION=") {
                        session = Some(v.to_string());
                    } else if let Some(v) = kv.strip_prefix("MTTY_SVC=") {
                        svc = Some(v.to_string());
                    }
                }
                // A kernel thread or a process that is ending has no command line: it is read again next time.
                let f = (args, session, svc);
                if !f.0.is_empty() {
                    cache.insert(key, f.clone());
                }
                f
            }
        };
        let writes = read(format!("{proc}/{pid}/io")).and_then(|t| t.lines().find_map(|l| l.strip_prefix("write_bytes:").and_then(|r| r.trim().parse::<u64>().ok()))).unwrap_or(0);
        out.push(Proc { pid: pid.parse().unwrap_or(0), ppid: s.ppid, comm: s.comm, args: f.0, session: f.1, svc: f.2, ticks: s.ticks, start: s.start, rss: s.rss_pages * 4096, writes, nice: s.nice, state: s.state, ..Default::default() });
    }
    let prefix = format!("{proc}:");
    cache.retain(|k, _| !k.starts_with(&prefix) || live.contains(k));
    out
}

struct Last {
    start: u64,
    ticks: u64,
    at: u64,
    idle_since: u64,
}

/// The process table with rates. It keeps the last sample of each process: the CPU share comes from the change since then, and
/// `idle_ms` is the time since the last CPU use.
pub struct Table {
    self_pid: u32,
    proc: String,
    last: HashMap<u32, Last>,
}

impl Table {
    pub fn new(self_pid: u32, proc: &str) -> Table {
        Table { self_pid, proc: proc.into(), last: HashMap::new() }
    }

    pub fn sample(&mut self, t: u64) -> Vec<Proc> {
        let up = read(format!("{}/uptime", self.proc)).and_then(|x| x.split(' ').next().and_then(|v| v.trim().parse::<f64>().ok())).unwrap_or(0.0);
        let _ = up;
        let list = read_procs(&self.proc);
        let seen: HashSet<u32> = list.iter().map(|p| p.pid).collect();
        self.last.retain(|pid, _| seen.contains(pid));
        list.into_iter()
            .map(|mut p| {
                let prev = self.last.get(&p.pid).filter(|l| l.start == p.start);
                let dt = prev.map(|l| (t.saturating_sub(l.at)) as f64 / 1000.0).unwrap_or(0.0);
                let cpu = match prev {
                    Some(l) if dt > 0.0 => ((p.ticks as f64 - l.ticks as f64) / TICK / dt).max(0.0),
                    _ => 0.0,
                };
                // A daemon that waits still wakes now and then (a timer, a GC): under IDLE_CPU of one core is idle.
                let idle_since = match prev {
                    Some(l) if cpu < IDLE_CPU => l.idle_since,
                    _ => t,
                };
                self.last.insert(p.pid, Last { start: p.start, ticks: p.ticks, at: t, idle_since });
                p.kind = classify(&p);
                p.name = name_of(&p);
                p.cpu = cpu;
                p.idle_ms = t.saturating_sub(idle_since);
                p.is_self = p.pid == self.self_pid;
                p
            })
            .collect()
    }
}

/// One thing the rules do.
#[derive(Debug, PartialEq)]
pub struct Action {
    pub pid: u32,
    pub what: &'static str,
    pub why: String,
}

/// What the rules do now, from one sample. Pure: the caller runs the actions. `done`: the pids that got their priority already.
/// - mtty-sync: background (nice 10, idle disk class, the small cores).
/// - a build daemon: nice 10 and a high OOM score (the kernel kills it before a chat or the app); stopped after BUILD_IDLE_MS
///   with no CPU use, or at once when memory is low (the biggest resting one first, one at a time). A build that works keeps
///   running on low memory: its OOM score already makes the kernel kill it before the app, and a stop broke release builds.
pub fn plan(list: &[Proc], mem: &MemInfo, done: &HashSet<u32>) -> Vec<Action> {
    let mut out = Vec::new();
    for p in list {
        if done.contains(&p.pid) {
            continue;
        }
        if p.kind == "mtty" && p.comm == "mtty-sync" {
            out.push(Action { pid: p.pid, what: "background", why: "sync runs in the background".into() });
        }
        if p.kind == "build" {
            out.push(Action { pid: p.pid, what: "build", why: "build daemon".into() });
        }
    }
    let builds: Vec<&Proc> = list.iter().filter(|p| p.kind == "build").collect();
    for p in &builds {
        if p.idle_ms >= BUILD_IDLE_MS {
            out.push(Action { pid: p.pid, what: "stop", why: format!("{} idle for {} min", p.name, (p.idle_ms as f64 / 60000.0).round()) });
        }
    }
    if low_memory(mem) && !out.iter().any(|a| a.what == "stop") {
        // The first of equal sizes wins, as in a sort.
        let big = builds.iter().filter(|p| p.idle_ms >= BUILD_RESTING_MS).fold(None::<&&Proc>, |m, p| match m { Some(x) if x.rss >= p.rss => Some(x), _ => Some(p) });
        if let Some(b) = big {
            out.push(Action { pid: b.pid, what: "stop", why: format!("low memory: {} used {} MB", b.name, (b.rss as f64 / 1048576.0).round()) });
        }
    }
    out
}

/// Runs a 'build' or 'background' action. ionice and taskset are programs (`run`); their failure only leaves the priority as it was.
pub fn lower(pid: u32, how: &str, cores: &[u32], run: &dyn Fn(&str, Vec<String>)) {
    // Linux sets the priority of one thread: a JVM works in its other threads.
    let mut tids: Vec<u32> = crate::util::safe_list(Path::new(&format!("/proc/{pid}/task"))).iter().filter_map(|t| t.parse().ok()).collect();
    if tids.is_empty() {
        tids.push(pid);
    }
    for &t in &tids {
        unsafe { libc::setpriority(libc::PRIO_PROCESS, t as libc::id_t, 10) };
    }
    if how == "build" {
        let _ = std::fs::write(format!("/proc/{pid}/oom_score_adj"), "900");
        return;
    }
    run("ionice", ["-c3".into(), "-p".into()].into_iter().chain(tids.iter().map(u32::to_string)).collect());
    if !cores.is_empty() {
        run("taskset", vec!["-a".into(), "-p".into(), "-c".into(), cores.iter().map(u32::to_string).collect::<Vec<_>>().join(","), pid.to_string()]);
    }
}

/// Stops `pid`: SIGTERM, then SIGKILL after 5 s when it still runs with the same start time.
pub fn stop(pid: u32, start: u64, proc: &str) -> bool {
    if unsafe { libc::kill(pid as i32, libc::SIGTERM) } != 0 {
        return false;
    }
    let proc = proc.to_string();
    tokio::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_secs(5)).await;
        if read(format!("{proc}/{pid}/stat")).is_some_and(|s| parse_stat(&s).start == start) {
            unsafe { libc::kill(pid as i32, libc::SIGKILL) };
        }
    });
    true
}

/// Live text for the fake files /proc/uptime, /proc/loadavg and /proc/stat. Android does not let an app read the real ones, so
/// the app binds files that it writes once at its start (Userland.kt fakeProc); mttyd keeps them live. The uptime goes on from
/// the value of the app's file by the wall clock (it counts the time asleep, as the real one). The load is the average of the
/// running processes of the Linux system, as the kernel counts it (every 5 s, over 1, 5 and 15 minutes). The CPU time is the time
/// of the processes of the system, including the ones that ended.
pub struct FakeProc {
    up_at: f64,
    up_value: f64,
    cpus: f64,
    btime: u64,
    seed_busy: f64,
    load: [f64; 3],
    at: u64,
    ended: Option<f64>,
    ticks: HashMap<String, u64>,
    idle: f64,
    decay: [f64; 3],
}

pub struct FakeText {
    pub uptime: String,
    pub loadavg: String,
    pub stat: String,
}

impl FakeProc {
    pub fn new(up_at: f64, up_value: f64, cpus: usize, btime: u64, seed_busy: f64, seed_idle: f64) -> FakeProc {
        FakeProc { up_at, up_value, cpus: cpus as f64, btime, seed_busy, load: [0.0; 3], at: 0, ended: None, ticks: HashMap::new(), idle: seed_idle, decay: [60.0, 300.0, 900.0].map(|s: f64| (-5.0 / s).exp()) }
    }

    pub fn texts(&mut self, list: &[Proc], now: u64) -> FakeText {
        let round = |x: f64| (x + 0.5).floor();
        let up = self.up_value + (now as f64 - self.up_at) / 1000.0;
        let running = list.iter().filter(|p| p.state == "R" || p.state == "D").count();
        // The phone can set its clock back, or far ahead: the loop stays short.
        let steps = if self.at != 0 { round(now.saturating_sub(self.at) as f64 / 5000.0).clamp(1.0, 1000.0) as usize } else { 1 };
        for _ in 0..steps {
            for k in 0..3 {
                self.load[k] = self.load[k] * self.decay[k] + running as f64 * (1.0 - self.decay[k]);
            }
        }
        self.at = now;
        let live: HashMap<String, u64> = list.iter().map(|p| (format!("{}:{}", p.pid, p.start), p.ticks)).collect();
        let live_sum: f64 = live.values().map(|&t| t as f64).sum();
        let mut ended = self.ended.unwrap_or_else(|| (self.seed_busy - live_sum).max(0.0));
        for (k, t) in &self.ticks {
            if !live.contains_key(k) {
                ended += *t as f64;
            }
        }
        self.ended = Some(ended);
        self.ticks = live;
        let busy = round(ended + live_sum);
        self.idle = self.idle.max(round(up * TICK * self.cpus - busy));
        let per = |n: f64| (n / self.cpus).floor();
        let last = list.iter().map(|p| p.pid).max().unwrap_or(0);
        let r = running.max(1);
        let mut stat = format!("cpu  {busy} 0 0 {} 0 0 0 0 0 0\n", self.idle);
        for i in 0..self.cpus as usize {
            stat.push_str(&format!("cpu{i} {} 0 0 {} 0 0 0 0 0 0\n", per(busy), per(self.idle)));
        }
        stat.push_str(&format!("intr 0\nctxt 0\nbtime {}\nprocesses {last}\nprocs_running {r}\nprocs_blocked 0\nsoftirq 0\n", self.btime));
        FakeText {
            uptime: format!("{up:.2} {:.2}\n", self.idle / TICK),
            loadavg: format!("{} {r}/{} {last}\n", self.load.iter().map(|l| format!("{l:.2}")).collect::<Vec<_>>().join(" "), list.len()),
            stat,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const G: f64 = (1u64 << 30) as f64;

    #[test]
    fn parse_stat_a_name_with_spaces_and_parentheses() {
        let s = parse_stat("42 (my (odd) prog) S 7 42 42 0 -1 0 0 0 0 0 150 50 0 0 20 5 3 0 12345 0 2560 0");
        assert_eq!((s.comm.as_str(), s.ppid, s.ticks, s.nice, s.start, s.rss_pages), ("my (odd) prog", 7, 200, 5, 12345, 2560));
    }

    fn p(comm: &str, args: &str, session: Option<&str>, svc: Option<&str>) -> Proc {
        Proc { comm: comm.into(), args: args.into(), session: session.map(str::to_string), svc: svc.map(str::to_string), ..Default::default() }
    }

    #[test]
    fn classify_and_name_of_builds_services_chats_mtty_the_rest() {
        assert_eq!(classify(&p("java", "java -cp x org.gradle.launcher.daemon.bootstrap.GradleDaemon 8.9", Some("a"), None)), "build");
        assert_eq!(classify(&p("claude", "claude -p why does the GradleDaemon die", Some("a"), None)), "chat");
        assert_eq!(classify(&p("vim", "vim GradleDaemon.kt", None, None)), "other");
        assert_eq!(classify(&p("python", "python server.py", None, Some("web"))), "service");
        assert_eq!(classify(&p("claude", "claude", Some("mtty"), None)), "chat");
        assert_eq!(classify(&p("node", "node server.js", None, None)), "mtty");
        assert_eq!(classify(&p("mtty-sync", "/usr/local/bin/mtty-sync run", None, None)), "mtty");
        assert_eq!(classify(&p("mttyd", "mttyd", None, None)), "mtty");
        assert_eq!(classify(&p("ssh", "ssh -fN host", None, None)), "other");
        assert_eq!(classify(&p("com.spizganed.mtty.dev", "", None, None)), "app");
        assert_eq!(name_of(&p("python", "/venv/bin/python /x/compare/server.py 48790", None, None)), "python server.py");
        assert_eq!(name_of(&p("java", "java GradleDaemon", None, None)), "Gradle daemon");
        assert_eq!(name_of(&p("sh", "/bin/sh -c { tail -c 1 x; }", None, None)), "sh");
        assert_eq!(name_of(&Proc { kind: "mtty", ..p("node", "node server.js", None, None) }), "mttyd");
    }

    #[test]
    fn low_memory_needs_little_ram_and_little_free_swap() {
        let m = |available: f64, swap_total: f64, swap_free: f64| MemInfo { total: 10.0 * G, available, swap_total, swap_free };
        assert!(low_memory(&m(0.5 * G, 8.0 * G, 1.0 * G)));
        assert!(!low_memory(&m(0.5 * G, 8.0 * G, 4.0 * G)));
        assert!(!low_memory(&m(3.0 * G, 0.0, 0.0)));
        assert_eq!(mem_info("MemTotal: 100 kB\nMemAvailable: 5 kB\nSwapTotal: 0 kB\nSwapFree: 0 kB").available, 5120.0);
    }

    fn row(pid: u32, comm: &str, kind: &'static str, name: &str, idle_ms: u64, rss: f64) -> Proc {
        Proc { pid, comm: comm.into(), kind, name: name.into(), idle_ms, rss: rss as u64, ..Default::default() }
    }
    fn acts(v: Vec<Action>) -> Vec<(u32, &'static str)> {
        v.into_iter().map(|a| (a.pid, a.what)).collect()
    }

    #[test]
    fn plan_sync_goes_to_the_background_builds_get_a_low_priority_an_idle_or_the_biggest_resting_build_stops() {
        let ok = MemInfo { total: 10.0 * G, available: 5.0 * G, swap_total: 8.0 * G, swap_free: 8.0 * G };
        let low = MemInfo { available: 0.2 * G, swap_free: 0.5 * G, ..ok };
        let mut list = vec![
            row(1, "mtty-sync", "mtty", "", 0, 1.0),
            row(2, "java", "build", "Gradle daemon", BUILD_RESTING_MS, 2.0 * G),
            row(3, "java", "build", "Kotlin daemon", BUILD_RESTING_MS, G),
            row(4, "claude", "chat", "", BUILD_IDLE_MS * 9, 3.0 * G),
        ];
        let none = HashSet::new();
        let all: HashSet<u32> = [1, 2, 3].into();
        assert_eq!(acts(plan(&list, &ok, &none)), [(1, "background"), (2, "build"), (3, "build")]);
        assert!(plan(&list, &ok, &all).is_empty());
        assert_eq!(acts(plan(&list, &low, &all)), [(2, "stop")]);
        list[2].idle_ms = BUILD_IDLE_MS;
        assert_eq!(acts(plan(&list, &low, &all)), [(3, "stop")]);
    }

    #[test]
    fn plan_low_memory_never_stops_a_build_that_works_now() {
        let low = MemInfo { total: 10.0 * G, available: 0.2 * G, swap_total: 8.0 * G, swap_free: 0.5 * G };
        let working = row(2, "java", "build", "Gradle daemon", 0, 3.0 * G);
        let resting = row(3, "java", "build", "Kotlin daemon", BUILD_RESTING_MS, G);
        let done: HashSet<u32> = [2].into();
        assert!(plan(&[working.clone()], &low, &done).is_empty());
        let done: HashSet<u32> = [2, 3].into();
        assert_eq!(acts(plan(&[working, resting], &low, &done)), [(3, "stop")]);
    }

    #[test]
    fn read_procs_and_the_table_this_process_is_in_the_list_with_a_cpu_share_on_the_second_sample() {
        let me = std::process::id();
        let found = read_procs("/proc").into_iter().find(|p| p.pid == me);
        assert!(found.is_some_and(|p| p.rss > 0));
        let mut t = Table::new(me, "/proc");
        let mut now = crate::util::now_ms();
        t.sample(now);
        let end = std::time::Instant::now() + std::time::Duration::from_millis(200);
        while std::time::Instant::now() < end {
            std::hint::black_box(1 + 1);
        }
        now += 1000;
        let row = t.sample(now).into_iter().find(|p| p.pid == me).unwrap();
        assert!(row.cpu > 0.0);
        assert!(row.is_self);
        assert_eq!(row.idle_ms, 0);
    }

    #[test]
    fn fake_proc_the_uptime_goes_on_the_load_follows_running_processes_the_cpu_time_never_goes_back() {
        let mut f = FakeProc::new(0.0, 100.0, 2, 5, 0.0, 0.0);
        let pr = |pid, ticks, state: &str| Proc { pid, start: 1, ticks, state: state.into(), ..Default::default() };
        let a = f.texts(&[pr(1, 500, "R"), pr(2, 100, "S")], 10_000);
        assert!(a.uptime.starts_with("110.00 "));
        let b = f.texts(&[pr(2, 150, "S")], 15 * 60_000);
        assert_eq!(b.stat.lines().next().unwrap().split_whitespace().nth(1), Some("650"));
        let first = |s: &str| s.split(' ').next().unwrap().parse::<f64>().unwrap();
        assert!(first(&a.loadavg) > 0.0);
        assert!(first(&b.loadavg) < first(&a.loadavg));
        assert!(b.stat.contains("btime 5\n"));
        // A clock that went back.
        f.texts(&[pr(2, 150, "S")], 1000);
    }
}
