//! systemctl and journalctl for a Linux system with no systemd. A package (PostgreSQL, nginx, Redis) brings a unit file and
//! tells the user to run `systemctl enable --now <unit>`; here PID 1 is no systemd, so the real systemctl only says "System
//! has not been booted with systemd". This one reads the unit file and runs it as an mtty service: `start` adds the entry to
//! ~/.config/mtty/services.toml (the app starts it), `enable` sets autostart, `journalctl -u` shows its log.
//! It is installed as /usr/local/bin/systemctl and /usr/local/bin/journalctl, before the real ones in PATH.
//! Port of mtty-systemctl.mjs.

use regex::Regex;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

fn home() -> PathBuf {
    crate::delegates::engine::home()
}

fn services_file() -> PathBuf {
    home().join(".config/mtty/services.toml")
}

/// A unit file as { Section: { Key: [values] } }. Continuation lines (a \ at the end) join.
pub type Unit = HashMap<String, HashMap<String, Vec<String>>>;

pub fn parse_unit(text: &str) -> Unit {
    let mut out: Unit = HashMap::new();
    let mut sec: Option<String> = None;
    let sec_re = Regex::new(r"^\[(.+)\]$").unwrap();
    let kv_re = Regex::new(r"^([0-9A-Za-z_-]+)\s*=\s*(.*)$").unwrap();
    for raw in text.replace("\\\n", " ").split('\n') {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') || line.starts_with(';') {
            continue;
        }
        if let Some(s) = sec_re.captures(line) {
            out.entry(s[1].to_string()).or_default();
            sec = Some(s[1].to_string());
            continue;
        }
        if let (Some(kv), Some(s)) = (kv_re.captures(line), &sec) {
            out.get_mut(s).unwrap().entry(kv[1].to_string()).or_default().push(kv[2].to_string());
        }
    }
    out
}

/// The words of an Environment= line: A=b "C=d e" -> ["A=b", "C=d e"].
fn env_words(v: &str) -> Vec<String> {
    let re = Regex::new(r#""([^"]*)"|'([^']*)'|(\S+)"#).unwrap();
    re.captures_iter(v).map(|m| m.get(1).or(m.get(2)).or(m.get(3)).map(|x| x.as_str().to_string()).unwrap_or_default()).collect()
}

fn quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "'\\''"))
}

pub struct UnitName {
    pub name: String,
    pub file: String,
    pub instance: String,
}

/// The unit name with .service, and its file name (a template for name@instance).
pub fn unit_name(arg: &str) -> UnitName {
    let name = if Regex::new(r"\.(service|socket|timer|target|mount|path)$").unwrap().is_match(arg) { arg.to_string() } else { format!("{arg}.service") };
    let re = Regex::new(r"^([^@]+)@([^.]*)\.([0-9A-Za-z_]+)$").unwrap();
    match re.captures(&name) {
        Some(m) => UnitName { file: format!("{}@.{}", &m[1], &m[3]), instance: m[2].to_string(), name },
        None => UnitName { file: name.clone(), instance: String::new(), name },
    }
}

/// The id of the mtty service of a unit: postgresql@18-main.service -> postgresql-18-main.
pub fn service_id(name: &str) -> String {
    let n = name.strip_suffix(".service").unwrap_or(name);
    let n = Regex::new(r"[^A-Za-z0-9_-]+").unwrap().replace_all(n, "-");
    // The app reads no id over 40 characters (`SECTION` in Services.kt).
    n.trim_matches('-').chars().take(40).collect::<String>().trim_end_matches('-').to_string()
}

#[derive(Debug, PartialEq, Clone)]
pub enum Restart {
    Bool(bool),
    OnFailure,
}

#[derive(Debug, Clone)]
pub struct Entry {
    pub id: String,
    pub label: String,
    pub command: String,
    pub cwd: String,
    pub restart: Restart,
}

fn last<'a>(svc: &'a HashMap<String, Vec<String>>, k: &str) -> Option<&'a String> {
    svc.get(k).and_then(|v| v.last())
}

/// The service entry for a unit. The command runs the ExecStartPre lines, then the ExecStart line in the foreground (a
/// forking daemon: the command waits while the process of its PIDFile runs). It loads the EnvironmentFile and Environment
/// lines, and runs as User= when that is not root. None when the unit has no ExecStart.
pub fn entry_of(unit: &Unit, name: &str, instance: &str) -> Option<Entry> {
    let empty = HashMap::new();
    let svc = unit.get("Service").unwrap_or(&empty);
    let home_s = home().display().to_string();
    let spec = |s: &str| -> String {
        s.replace("%%", "\0").replace("%i", instance).replace("%I", instance).replace("%n", name)
            .replace("%N", name.strip_suffix(".service").unwrap_or(name))
            .replace("%p", { let p = name.split('@').next().unwrap_or(""); p.strip_suffix(".service").unwrap_or(p) })
            .replace("%h", &home_s).replace("%t", "/run").replace('\0', "%")
    };
    let exec = |v: &str| spec(v).trim_start_matches(['-', '@', ':', '+', '!']).to_string();
    let start: Vec<&String> = svc.get("ExecStart").map(|v| v.iter().filter(|s| !s.is_empty()).collect()).unwrap_or_default();
    if start.is_empty() {
        return None;
    }
    let typ = last(svc, "Type").cloned().unwrap_or_else(|| "simple".into());
    let mut parts: Vec<String> = Vec::new();
    for f in svc.get("EnvironmentFile").into_iter().flatten() {
        let opt = f.starts_with('-');
        let path = spec(f.strip_prefix('-').unwrap_or(f));
        parts.push(if opt { format!("[ -f {0} ] && . {0}", quote(&path)) } else { format!(". {}", quote(&path)) });
    }
    let name_re = Regex::new(r"^[A-Za-z_][0-9A-Za-z_]*=").unwrap();
    let env: Vec<String> = svc.get("Environment").into_iter().flatten().flat_map(|v| env_words(&spec(v))).filter(|w| name_re.is_match(w)).collect();
    if !env.is_empty() {
        let items: Vec<String> = env.iter().map(|w| { let i = w.find('=').unwrap(); format!("{}={}", &w[..i], quote(&w[i + 1..])) }).collect();
        parts.push(format!("export {}", items.join(" ")));
    }
    for p in svc.get("ExecStartPre").into_iter().flatten() {
        parts.push(if p.starts_with('-') { format!("{} || true", exec(p)) } else { exec(p) });
    }
    let pid_file = last(svc, "PIDFile");
    if typ == "forking" && pid_file.is_some() {
        // A PID file of an earlier run (Android killed the app) would name a dead or foreign process.
        parts.push(format!("rm -f {pf} && {} && i=0 && while [ ! -s {pf} ] && [ \"$i\" -lt 100 ]; do sleep 0.1; i=$((i+1)); done && exec tail --pid=\"$(cat {pf})\" -f /dev/null", exec(start.last().unwrap()), pf = quote(&spec(pid_file.unwrap()))));
    } else if typ == "oneshot" {
        parts.extend(start.iter().map(|s| exec(s)));
    } else {
        parts.push(format!("exec {}", exec(start.last().unwrap())));
    }
    if svc.get("EnvironmentFile").is_some_and(|v| !v.is_empty()) {
        parts.insert(0, "set -a".into());
    }
    let mut command = parts.join("; ");
    let user = last(svc, "User").filter(|u| !u.is_empty() && *u != "root" && *u != "0");
    if let Some(user) = user {
        command = format!("su -s /bin/sh -c {} {}", quote(&command), quote(user));
    }
    // Before the `su`: the user cannot make a folder in /run.
    let dirs: Vec<String> = svc.get("RuntimeDirectory").into_iter().flatten().flat_map(|d| d.split_whitespace()).map(|x| quote(&format!("/run/{x}"))).collect();
    if !dirs.is_empty() {
        let dirs = dirs.join(" ");
        let own = user.map(|u| format!("chown {} {dirs}; ", quote(u))).unwrap_or_default();
        command = format!("mkdir -p {dirs}; {own}{command}");
    }
    let r = last(svc, "Restart").cloned().unwrap_or_else(|| "no".into());
    let restart = if typ == "oneshot" { Restart::Bool(false) } else if r == "always" { Restart::Bool(true) } else if r == "no" { Restart::Bool(false) } else { Restart::OnFailure };
    let desc = unit.get("Unit").and_then(|u| last(u, "Description")).filter(|d| !d.is_empty()).cloned().unwrap_or_else(|| name.to_string());
    let cwd = last(svc, "WorkingDirectory").map(|w| w.strip_prefix('-').unwrap_or(w).to_string()).filter(|w| !w.is_empty()).unwrap_or_else(|| "/".into());
    Some(Entry { id: service_id(name), label: spec(&desc).chars().take(80).collect(), command: format!("sh -c {}", quote(&command)), cwd: spec(&cwd), restart })
}

fn toml_str(s: &str) -> String {
    format!("\"{}\"", s.replace('\\', "\\\\").replace('"', "\\\""))
}

/// Byte offset of the whole-line header `[service.<id>]` (so `app` does not match `app-worker`).
fn find_service_section(toml: &str, id: &str) -> Option<usize> {
    let header = format!("[service.{id}]");
    let mut offset = 0;
    for line in toml.split_inclusive('\n') {
        if line.trim() == header {
            return Some(offset);
        }
        offset += line.len();
    }
    None
}

/// services.toml with the entry [e] added, or with autostart set when it is there.
pub fn with_entry(toml: &str, e: &Entry, autostart: Option<bool>) -> String {
    let head = format!("[service.{}]", e.id);
    if let Some(at) = find_service_section(toml, &e.id) {
        let Some(auto) = autostart else { return toml.to_string() };
        let end = toml[at + 1..].find("\n[").map(|i| i + at + 1);
        let block = &toml[at..end.unwrap_or(toml.len())];
        let re = Regex::new(r"(?m)^autostart\s*=.*$").unwrap();
        let line = format!("autostart = {auto}");
        let nb = if re.is_match(block) { re.replace(block, regex::NoExpand(&line)).into_owned() } else { block.replacen(&head, &format!("{head}\n{line}"), 1) };
        return format!("{}{}{}", &toml[..at], nb, end.map(|i| &toml[i..]).unwrap_or(""));
    }
    let restart = match &e.restart { Restart::Bool(b) => b.to_string(), Restart::OnFailure => toml_str("on-failure") };
    let lines = [head, format!("label = {}", toml_str(&e.label)), format!("command = {}", toml_str(&e.command)), format!("cwd = {}", toml_str(&e.cwd)),
        format!("autostart = {}", autostart.unwrap_or(false)), format!("restart = {restart}")];
    let base = toml.trim_end_matches('\n');
    format!("{base}{}{}\n", if toml.trim().is_empty() { "" } else { "\n\n" }, lines.join("\n"))
}

const UNIT_DIRS: &[&str] = &["/etc/systemd/system", "/run/systemd/system", "/usr/local/lib/systemd/system", "/lib/systemd/system", "/usr/lib/systemd/system"];

fn find_unit(file: &str) -> Option<PathBuf> {
    let mut dirs: Vec<PathBuf> = UNIT_DIRS.iter().map(PathBuf::from).collect();
    dirs.push(home().join(".config/systemd/user"));
    dirs.extend(["/etc/systemd/user", "/usr/lib/systemd/user"].map(PathBuf::from));
    dirs.into_iter().map(|d| d.join(file)).find(|p| p.exists())
}

/// `mttyd svc ...` with the output passed through: the exit code.
fn svc(args: &[&str]) -> i32 {
    let exe = std::env::current_exe().unwrap_or_else(|_| "mttyd".into());
    Command::new(exe).arg("svc").args(args).status().ok().and_then(|s| s.code()).unwrap_or(1)
}

/// `mttyd svc ...` with the output captured: (exit code, stdout).
fn svc_out(args: &[&str]) -> (i32, String) {
    let exe = std::env::current_exe().unwrap_or_else(|_| "mttyd".into());
    match Command::new(exe).arg("svc").args(args).stdin(Stdio::null()).stderr(Stdio::null()).output() {
        Ok(o) => (o.status.code().unwrap_or(1), String::from_utf8_lossy(&o.stdout).into_owned()),
        Err(_) => (1, String::new()),
    }
}

fn known(id: &str) -> bool {
    std::fs::read_to_string(services_file()).is_ok_and(|t| find_service_section(&t, id).is_some())
}

/// Makes sure a unit has its service entry. Returns the id, or None with a message when the unit is not found.
fn ensure(arg: &str, autostart: Option<bool>) -> Option<String> {
    let u = unit_name(arg);
    let id = service_id(&u.name);
    if known(&id) && autostart.is_none() {
        return Some(id);
    }
    if !u.name.ends_with(".service") {
        eprintln!("{}: only .service units run here (no systemd)", u.name);
        return None;
    }
    let Some(path) = find_unit(&u.file) else {
        if known(&id) {
            // An entry that the user wrote: `enable` and `disable` still set its autostart.
            if autostart.is_some() {
                let e = Entry { id: id.clone(), label: String::new(), command: String::new(), cwd: String::new(), restart: Restart::Bool(false) };
                if let Err(err) = add_entry(&services_file(), &e, autostart) {
                    eprintln!("{}: {err:#}", u.name);
                    return None;
                }
            }
            return Some(id);
        }
        eprintln!("Unit {} not found.", u.name);
        return None;
    };
    let Some(e) = entry_of(&parse_unit(&std::fs::read_to_string(path).unwrap_or_default()), &u.name, &u.instance) else {
        eprintln!("{} has no ExecStart.", u.name);
        return None;
    };
    let toml = match add_entry(&services_file(), &e, autostart) {
        Ok(t) => t,
        Err(err) => {
            eprintln!("{}: {err:#}", u.name);
            return None;
        }
    };
    // The entry stays as it is (the user can edit it): say when the unit file no longer matches.
    if autostart.is_none() && other_command(&toml, &e) {
        eprintln!("{}: the command in {} differs from the unit file. Edit it, or remove the entry and start again.", u.name, services_file().display());
    }
    // The app reads the file when it changes: wait until it knows the new service (5 s at most), so a start that follows finds it.
    if find_service_section(&toml, &id).is_none() {
        for _ in 0..20 {
            if svc_out(&["status", &id]).0 == 0 {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(250));
        }
    }
    Some(id)
}

/// Writes the entry of `e` into services.toml and gives the text from before. A file that does not read stays as it is.
fn add_entry(file: &Path, e: &Entry, autostart: Option<bool>) -> anyhow::Result<String> {
    let old = String::from_utf8(crate::util::read_user_file(file)?.unwrap_or_default()).map_err(|_| anyhow::anyhow!("{}: not UTF-8 text", file.display()))?;
    let new = with_entry(&old, e, autostart);
    if new != old {
        crate::util::write_user_file(file, new.as_bytes())?;
    }
    Ok(old)
}

/// True when the entry of `e` is in `toml` with another command line.
fn other_command(toml: &str, e: &Entry) -> bool {
    let Some(at) = find_service_section(toml, &e.id) else { return false };
    let want = format!("command = {}", toml_str(&e.command));
    !toml[at..].lines().skip(1).take_while(|l| !l.starts_with('[')).any(|l| l.trim() == want)
}

/// The verb and the units: no flags, and not the value of a flag that takes one (`-n 20`).
fn plain_words(argv: &[String]) -> Vec<&String> {
    const WITH_VALUE: &[&str] = &["-n", "--lines", "-o", "--output", "-t", "--type", "-p", "--property", "-H", "--host", "-M", "--machine", "-s", "--signal", "--state", "--job-mode", "--kill-mode", "--kill-whom", "--root"];
    let mut skip = false;
    argv.iter().filter(|a| !std::mem::replace(&mut skip, WITH_VALUE.contains(&a.as_str())) && !a.starts_with('-')).collect()
}

fn systemctl(argv: &[String]) -> i32 {
    let flags: Vec<&String> = argv.iter().filter(|a| a.starts_with('-')).collect();
    let has = |f: &str| flags.iter().any(|x| x.as_str() == f);
    if has("--version") {
        return Command::new("/usr/bin/systemctl").arg("--version").status().ok().and_then(|s| s.code()).unwrap_or(1);
    }
    let plain = plain_words(argv);
    let verb = plain.first().map(|s| s.as_str()).unwrap_or("");
    let units = if plain.is_empty() { &[][..] } else { &plain[1..] };
    let now = has("--now");
    let quiet = has("-q") || has("--quiet");
    let mut code = 0;
    let mut each = |f: &mut dyn FnMut(&str) -> i32| {
        for u in units {
            let r = f(u);
            if r != 0 {
                code = r;
            }
        }
        code
    };
    match verb {
        // Only a service that runs: `try-restart` never starts one.
        "try-restart" => each(&mut |u| {
            let id = service_id(&unit_name(u).name);
            let running = known(&id) && serde_json::from_str::<serde_json::Value>(svc_out(&["status", &id, "--json"]).1.trim()).is_ok_and(|v| v["state"] == "running");
            if running { svc(&["restart", &id]) } else { 0 }
        }),
        "start" | "restart" | "reload" | "reload-or-restart" => each(&mut |u| match ensure(u, None) {
            Some(id) => svc(&[if verb == "start" { "start" } else { "restart" }, &id]),
            None => 5,
        }),
        "stop" => each(&mut |u| {
            let id = service_id(&unit_name(u).name);
            if known(&id) { svc(&["stop", &id]) } else { 0 }
        }),
        "enable" => each(&mut |u| {
            let Some(id) = ensure(u, Some(true)) else { return 1 };
            if !quiet {
                println!("{u}: autostart on in mtty Services");
            }
            if now { svc(&["start", &id]) } else { 0 }
        }),
        "disable" => each(&mut |u| {
            let id = service_id(&unit_name(u).name);
            if known(&id) && ensure(u, Some(false)).is_none() {
                return 1;
            }
            if now && known(&id) { svc(&["stop", &id]) } else { 0 }
        }),
        "status" | "is-active" | "is-failed" => each(&mut |u| {
            let id = service_id(&unit_name(u).name);
            let st: Option<String> = if known(&id) {
                serde_json::from_str::<serde_json::Value>(svc_out(&["status", &id, "--json"]).1.trim()).ok().and_then(|v| v.get("state").and_then(|s| s.as_str().map(String::from)))
            } else {
                None
            };
            let active = st.as_deref() == Some("running");
            let failed = matches!(st.as_deref(), Some("crashed") | Some("failed"));
            if verb == "status" {
                let state = match &st { Some(s) => if active { "active (running)".to_string() } else { format!("inactive ({s})") }, None => "inactive (not added)".into() };
                println!("\u{25cf} {} - mtty service {id}\n     Active: {state}", unit_name(u).name);
                if known(&id) {
                    svc(&["logs", &id, "10"]);
                }
                return if active { 0 } else { 3 };
            }
            if !quiet {
                println!("{}", if verb == "is-failed" { if failed { "failed" } else { "active" } } else if active { "active" } else { "inactive" });
            }
            if verb == "is-failed" { if failed { 0 } else { 1 } } else if active { 0 } else { 3 }
        }),
        "is-enabled" => each(&mut |u| {
            let on = std::fs::read_to_string(services_file()).is_ok_and(|t| {
                let id = service_id(&unit_name(u).name);
                find_service_section(&t, &id).is_some_and(|h| Regex::new(r"(?m)^autostart\s*=\s*true").unwrap().is_match(t[h..].split("\n[").next().unwrap_or("")))
            });
            if !quiet {
                println!("{}", if on { "enabled" } else { "disabled" });
            }
            if on { 0 } else { 1 }
        }),
        "list-units" | "list-unit-files" => svc(&["list"]),
        "cat" => each(&mut |u| match find_unit(&unit_name(u).file) {
            Some(p) => {
                println!("# {}\n{}", p.display(), std::fs::read_to_string(&p).unwrap_or_default());
                0
            }
            None => 1,
        }),
        "daemon-reload" | "daemon-reexec" | "reset-failed" | "mask" | "unmask" | "preset" => 0,
        "is-system-running" => {
            println!("offline");
            1
        }
        _ => {
            eprintln!("This Linux system has no systemd. mtty runs units as services: systemctl start|stop|restart|enable|disable|status|is-active|is-enabled|cat <unit>, and journalctl -u <unit>.");
            1
        }
    }
}

/// The unit, the number of lines and "follow" of a journalctl call. Short flags join: -xeu nginx, -fu, -unginx, -n50.
fn journal_args(argv: &[String]) -> (Option<String>, i64, bool) {
    let (mut unit, mut lines, mut follow) = (None::<String>, 200i64, false);
    let num = |s: Option<String>| s.and_then(|s| s.trim().parse::<i64>().ok()).filter(|n| *n != 0).unwrap_or(200);
    let mut args = argv.iter();
    while let Some(a) = args.next() {
        if let Some(long) = a.strip_prefix("--") {
            let (name, v) = long.split_once('=').map_or((long, None), |(n, v)| (n, Some(v.to_string())));
            match name {
                "unit" => unit = v.or_else(|| args.next().cloned()),
                "lines" => lines = num(v.or_else(|| args.next().cloned())),
                "follow" => follow = true,
                _ => {}
            }
        } else if let Some(short) = a.strip_prefix('-') {
            for (i, c) in short.char_indices() {
                let rest = Some(short[i + c.len_utf8()..].to_string()).filter(|r| !r.is_empty());
                match c {
                    'f' => follow = true,
                    'u' => unit = rest.or_else(|| args.next().cloned()),
                    'n' => lines = num(rest.or_else(|| args.next().cloned())),
                    // Flags with a value that mtty does not use: the rest of the word is that value.
                    'o' | 'p' | 't' | 'S' | 'U' | 'g' | 'D' | 'M' => {}
                    _ => continue,
                }
                if c != 'f' {
                    break;
                }
            }
        }
    }
    (unit, lines, follow)
}

fn journalctl(argv: &[String]) -> i32 {
    let (unit, lines, follow) = journal_args(argv);
    let Some(unit) = unit.filter(|u| !u.is_empty()) else {
        eprintln!("No journal here: journalctl -u <unit> shows the log of an mtty service.");
        return 1;
    };
    let id = service_id(&unit_name(&unit).name);
    if follow {
        let log = home().join(".config/mtty/logs").join(format!("{id}.log"));
        return Command::new("tail").args(["-n", &lines.to_string(), "-F"]).arg(log).status().ok().and_then(|s| s.code()).unwrap_or(1);
    }
    svc(&["logs", &id, &lines.to_string()])
}

/// `name` is "systemctl" or "journalctl" (the link name). `MTTY_SYSTEMCTL_AS` picks journalctl for `mttyd systemctl`.
pub fn run(name: &str, args: &[String]) -> i32 {
    let as_ = if name == "journalctl" { "journalctl".to_string() } else { std::env::var("MTTY_SYSTEMCTL_AS").unwrap_or_default() };
    if as_ == "journalctl" { journalctl(args) } else { systemctl(args) }
}

#[allow(dead_code)]
fn _unused(_: &Path) {}

#[cfg(test)]
mod tests {
    use super::*;

    const PG: &str = "[Unit]\nDescription=PostgreSQL Cluster %i\n[Service]\nType=forking\nUser=postgres\nEnvironmentFile=-/etc/default/pg\nEnvironment=\"PGDATA=/var/lib/pg/%i\" LANG=C\nExecStartPre=-/usr/bin/pg_check %i\nExecStart=-/usr/bin/pg_ctlcluster --skip-systemctl-redirect %i start\nPIDFile=/run/postgresql/%i.pid\nRuntimeDirectory=postgresql\nRestart=on-failure\n";

    #[test]
    fn service_section_matches_whole_header() {
        assert_eq!(find_service_section("[service.app-worker]\n", "app"), None);
        assert!(find_service_section("[service.app-worker]\n[service.app]\n", "app").is_some());
    }

    #[test]
    fn unit_name_and_service_id() {
        let u = unit_name("postgresql@18-main");
        assert_eq!((u.name.as_str(), u.file.as_str(), u.instance.as_str()), ("postgresql@18-main.service", "postgresql@.service", "18-main"));
        assert_eq!(unit_name("nginx.service").file, "nginx.service");
        assert_eq!(service_id("postgresql@18-main.service"), "postgresql-18-main");
    }

    #[test]
    fn entry_of_a_forking_unit() {
        let e = entry_of(&parse_unit(PG), "postgresql@18-main.service", "18-main").unwrap();
        assert_eq!(e.id, "postgresql-18-main");
        assert_eq!(e.label, "PostgreSQL Cluster 18-main");
        assert_eq!(e.restart, Restart::OnFailure);
        for p in ["^sh -c ", "su -s /bin/sh -c", "set -a", "PGDATA=", "/var/lib/pg/18-main", r"pg_check 18-main \|\| true", "tail --pid=", r"/run/postgresql/18-main\.pid"] {
            assert!(Regex::new(p).unwrap().is_match(&e.command), "{p} in {}", e.command);
        }
        assert!(!Regex::new("ExecStart|%i").unwrap().is_match(&e.command));
    }

    #[test]
    fn entry_of_a_simple_unit_and_none_without_exec_start() {
        let e = entry_of(&parse_unit("[Service]\nExecStart=/usr/bin/redis-server /etc/redis.conf\nWorkingDirectory=/var/lib/redis\nRestart=always\n"), "redis.service", "").unwrap();
        assert_eq!(e.command, "sh -c 'exec /usr/bin/redis-server /etc/redis.conf'");
        assert_eq!(e.cwd, "/var/lib/redis");
        assert_eq!(e.restart, Restart::Bool(true));
        assert!(entry_of(&parse_unit("[Unit]\nDescription=x\n"), "x.service", "").is_none());
    }

    #[test]
    fn runtime_directory_is_made_and_owned_before_su_and_an_old_pid_file_goes() {
        let e = entry_of(&parse_unit(PG), "postgresql@18-main.service", "18-main").unwrap();
        let at = |p: &str| e.command.find(p).unwrap_or_else(|| panic!("{p} in {}", e.command));
        assert!(at("mkdir -p") < at("su -s /bin/sh -c"));
        assert!(at("chown") < at("su -s /bin/sh -c"));
        assert!(at("rm -f") < at("pg_ctlcluster"));
    }

    #[test]
    fn journalctl_short_forms() {
        let j = |a: &str| journal_args(&a.split(' ').map(str::to_string).collect::<Vec<_>>());
        for a in ["-xeu nginx", "-unginx", "-u nginx --no-pager", "--unit=nginx", "-o cat -u nginx"] {
            assert_eq!(j(a), (Some("nginx".into()), 200, false), "{a}");
        }
        assert_eq!(j("-fu nginx -n50"), (Some("nginx".into()), 50, true));
        assert_eq!(j("-n 20 -ojson-short -u x"), (Some("x".into()), 20, false));
    }

    #[test]
    fn a_services_file_that_does_not_read_stays_and_a_changed_unit_is_seen() {
        let d = crate::settings::common::temp_dir("systemctl");
        let f = d.join("services.toml");
        let mut e = Entry { id: "r".into(), label: "r".into(), command: "a".into(), cwd: "/".into(), restart: Restart::Bool(false) };
        std::fs::write(&f, b"# \xff\n").unwrap();
        assert!(add_entry(&f, &e, Some(true)).is_err());
        assert_eq!(std::fs::read(&f).unwrap(), b"# \xff\n");
        std::fs::remove_file(&f).unwrap();
        add_entry(&f, &e, None).unwrap();
        let toml = std::fs::read_to_string(&f).unwrap();
        assert!(!other_command(&toml, &e));
        e.command = "b".into();
        assert!(other_command(&toml, &e));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn with_entry_adds_once_then_changes_autostart() {
        let e = Entry { id: "redis".into(), label: "Redis \"x\"".into(), command: "sh -c 'exec r'".into(), cwd: "/".into(), restart: Restart::OnFailure };
        let a = with_entry("[service.web]\nlabel = \"w\"\ncommand = \"w\"\n", &e, Some(false));
        assert!(a.contains("\n\n[service.redis]\nlabel = \"Redis \\\"x\\\"\"\n"), "{a}");
        assert!(a.contains("restart = \"on-failure\""));
        assert_eq!(with_entry(&a, &e, None), a);
        let b = with_entry(&a, &e, Some(true));
        assert!(Regex::new(r"\[service\.redis\][^\[]*autostart = true").unwrap().is_match(&b));
        assert!(b.contains("[service.web]\nlabel = \"w\""));
    }

    #[test]
    fn a_flag_value_is_no_verb_and_a_long_id_fits_the_app() {
        let argv: Vec<String> = ["-n", "20", "status", "--no-pager", "x", "--type=service", "-o", "cat"].iter().map(|s| s.to_string()).collect();
        assert_eq!(plain_words(&argv), ["status", "x"]);
        assert_eq!(service_id(&format!("{}-b.service", "a".repeat(39))), "a".repeat(39));
    }
}
