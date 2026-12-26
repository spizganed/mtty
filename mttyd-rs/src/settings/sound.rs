//! Sound of the Linux programs in the app (docs/SERVICES.md, "Sound"). PulseAudio is a child process of mttyd.
//! Each new stream goes to the null sink `held`, so it is silent. The stream of an agent program, or of a program that the
//! user unmuted, moves to the pipe sink `phone`: the app plays its FIFO (PipeAudio.kt).

use super::common::{RunOpts, run};
use crate::util::LockExt;
use crate::{Hub, Link};
use serde::Serialize;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::path::Path;
use std::process::Stdio;
use std::sync::{Arc, Mutex as StdMutex, OnceLock};
use std::time::{Duration, Instant};
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::{Child, Command};
use tokio::sync::watch;

const SERVER: &str = "unix:/tmp/mtty-pulse";
const SCRIPT_PA: &str = "/etc/pulse/mtty.pa";
const CLIENT_CONF: &str = "/etc/pulse/client.conf.d/mtty.conf";
/// The socket needs no login: only programs of this Linux system can reach it. An idle sink stops, so silence costs no battery.
const PA: &str = "load-module module-native-protocol-unix socket=/tmp/mtty-pulse auth-anonymous=1
load-module module-null-sink sink_name=held format=s16le rate=48000 channels=2
load-module module-pipe-sink file=/tmp/mtty-sound sink_name=phone format=s16le rate=48000 channels=2
load-module module-suspend-on-idle timeout=1
set-default-sink held
";
const CLIENT: &str = "default-server = unix:/tmp/mtty-pulse\nautospawn = no\n";
const AGENTS: [&str; 10] = ["claude", "agy", "codex", "opencode", "pi", "omp", "hermes", "cursor-agent", "grok", "dsh"];

/// The program name in a chat: what one choice of the user is for.
type Program = (Option<String>, String);

/// One sink input of PulseAudio, as the app shows it.
#[derive(Serialize, Clone)]
struct Stream {
    id: u64,
    name: String,
    session: Option<String>,
    agent: bool,
    /// It goes to the phone.
    on: bool,
}

struct Inner {
    state: &'static str,
    error: Option<String>,
    list: Vec<Stream>,
    /// The choices of the user. They hold until mttyd ends.
    choices: HashMap<Program, bool>,
}

impl Default for Inner {
    fn default() -> Self {
        Inner { state: "off", error: None, list: Vec::new(), choices: HashMap::new() }
    }
}

impl Inner {
    fn view(&self) -> Value {
        json!({ "t": "sound", "state": self.state, "error": self.error, "list": self.list })
    }

    /// True when a stream of this program goes to the phone: the choice of the user, else only an agent is heard.
    fn wanted(&self, session: &Option<String>, name: &str, agent: bool) -> bool {
        self.choices.get(&(session.clone(), name.to_string())).copied().unwrap_or(agent)
    }
}

#[derive(Default)]
pub struct State {
    inner: StdMutex<Inner>,
    /// Held over each change of the list and its broadcast, so the app gets the changes in order.
    order: tokio::sync::Mutex<()>,
    want: OnceLock<watch::Sender<bool>>,
}

/// Messages: sound-enable, sound-set.
pub async fn handle(l: &mut Link, t: &str, m: &Value) {
    let hub = l.hub.clone();
    let st = &hub.settings.sound;
    let on = m.get("on").and_then(Value::as_bool).unwrap_or(false);
    if t == "sound-enable" {
        let want = st.want.get_or_init(|| {
            let (tx, rx) = watch::channel(false);
            tokio::spawn(supervise(hub.clone(), rx));
            tx
        });
        // A settled state gets its answer here. Else the next change of the supervisor is the answer.
        let settled = matches!((on, st.inner.lock_ok().state), (true, "on" | "installing") | (false, "off"));
        want.send_replace(on);
        if settled {
            let v = st.inner.lock_ok().view();
            l.reply(v);
        }
        return;
    }
    let _order = st.order.lock().await;
    let id = m.get("id").and_then(Value::as_u64);
    let same: Vec<u64> = {
        let mut g = st.inner.lock_ok();
        match g.list.iter().find(|s| Some(s.id) == id).map(|s| (s.session.clone(), s.name.clone())) {
            Some(key) => {
                g.choices.insert(key.clone(), on);
                g.list.iter().filter(|s| (&s.session, &s.name) == (&key.0, &key.1)).map(|s| s.id).collect()
            }
            None => Vec::new(),
        }
    };
    if same.is_empty() {
        let v = st.inner.lock_ok().view();
        l.reply(v);
        return;
    }
    for id in same {
        // A failed move means that the stream ended: its event takes it off the list.
        if move_stream(id, on).await.is_ok() {
            if let Some(s) = st.inner.lock_ok().list.iter_mut().find(|s| s.id == id) {
                s.on = on;
            }
        }
    }
    let v = st.inner.lock_ok().view();
    hub.broadcast(v).await;
}

/// Sets the state and tells every link. The list is only there while the state is "on".
async fn tell(hub: &Hub, state: &'static str, error: Option<String>) {
    let st = &hub.settings.sound;
    let _order = st.order.lock().await;
    let v = {
        let mut g = st.inner.lock_ok();
        g.state = state;
        g.error = error;
        if state != "on" {
            g.list.clear();
        }
        g.view()
    };
    hub.broadcast(v).await;
}

/// Follows the switch of the app: installs, runs PulseAudio and starts it again when it dies.
async fn supervise(hub: Arc<Hub>, mut want: watch::Receiver<bool>) {
    let mut wait = 1;
    loop {
        if !*want.borrow_and_update() {
            tell(&hub, "off", None).await;
            if want.changed().await.is_err() {
                return;
            }
            continue;
        }
        if let Err(e) = prepare(&hub).await {
            eprintln!("mttyd: sound: {e}");
            tell(&hub, "failed", Some(e)).await;
            // Only a new message tries again.
            want.mark_unchanged();
            if want.changed().await.is_err() {
                return;
            }
            continue;
        }
        if !*want.borrow_and_update() {
            continue;
        }
        let began = Instant::now();
        let Some(e) = serve_once(&hub, &mut want).await else { continue };
        if began.elapsed() > Duration::from_secs(30) {
            wait = 1;
        }
        eprintln!("mttyd: sound: {e}");
        tell(&hub, "failed", Some(e)).await;
        tokio::select! {
            _ = tokio::time::sleep(Duration::from_secs(wait)) => {}
            r = want.changed() => if r.is_err() { return },
        }
        wait = (wait * 2).min(30);
    }
}

fn found(program: &str) -> bool {
    Path::new("/usr/bin").join(program).exists() || std::env::var_os("PATH").is_some_and(|p| std::env::split_paths(&p).any(|d| d.join(program).exists()))
}

/// True when services.toml still has the service "sound", which would start a second PulseAudio.
fn has_old_service(toml: &str) -> bool {
    toml.lines().any(|l| l.trim_start().starts_with("[service.sound]"))
}

/// Installs what is missing and writes the two PulseAudio files.
async fn prepare(hub: &Hub) -> Result<(), String> {
    let missing = || !found("pulseaudio") || !found("pactl");
    let old = std::fs::read_to_string(hub.cfg.home.join(".config/mtty/services.toml")).is_ok_and(|t| has_old_service(&t));
    if missing() || old {
        if missing() {
            tell(hub, "installing", None).await;
        }
        // Not killed with its caller: a killed package manager leaves a broken system.
        let out = Command::new("sh").arg(hub.cfg.dir.join("modules/sound.sh")).env("HOME", &hub.cfg.home).stdin(Stdio::null()).process_group(0).output().await;
        if missing() {
            let text = match out {
                Ok(o) => last_line(&format!("{}\n{}", String::from_utf8_lossy(&o.stdout), String::from_utf8_lossy(&o.stderr))),
                Err(e) => e.to_string(),
            };
            return Err(format!("The install failed: {text}"));
        }
    }
    for (file, text) in [(SCRIPT_PA, PA), (CLIENT_CONF, CLIENT)] {
        let path = Path::new(file);
        path.parent().map_or(Ok(()), std::fs::create_dir_all).and_then(|()| crate::util::write_atomic(path, text.as_bytes())).map_err(|e| format!("{file}: {e}"))?;
    }
    Ok(())
}

fn last_line(text: &str) -> String {
    text.lines().rev().find(|l| !l.trim().is_empty()).unwrap_or("no output").trim().to_string()
}

/// A child that gets SIGTERM when mttyd ends in any way, and SIGKILL when its handle is dropped.
fn child(program: &str) -> Command {
    let mut c = Command::new(program);
    c.stdin(Stdio::null()).kill_on_drop(true);
    // SAFETY: prctl is async-signal-safe.
    unsafe {
        c.pre_exec(|| {
            libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGTERM);
            Ok(())
        });
    }
    c
}

/// The PulseAudio processes that run our script.
fn ours() -> Vec<i32> {
    crate::util::safe_list(Path::new("/proc"))
        .iter()
        .filter_map(|n| n.parse::<i32>().ok())
        .filter(|pid| {
            let args = nul_list(&format!("/proc/{pid}/cmdline"));
            args.iter().any(|a| a == SCRIPT_PA) && args.first().is_some_and(|a| base_name(a).starts_with("pulseaudio"))
        })
        .collect()
}

/// Ends a PulseAudio of an earlier mttyd, or of the old service: it holds the socket.
async fn end_stale() {
    for signal in [libc::SIGTERM, libc::SIGKILL] {
        let pids = ours();
        if pids.is_empty() {
            return;
        }
        for pid in pids {
            // SAFETY: kill has no memory effect.
            unsafe { libc::kill(pid, signal) };
        }
        for _ in 0..20 {
            if ours().is_empty() {
                return;
            }
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
    }
}

async fn stop(c: &mut Child) {
    if let Some(pid) = c.id() {
        // SAFETY: the child is not reaped yet, so the pid is still its pid.
        unsafe { libc::kill(pid as i32, libc::SIGTERM) };
    }
    if tokio::time::timeout(Duration::from_secs(2), c.wait()).await.is_err() {
        let _ = c.kill().await;
    }
}

/// Runs PulseAudio and follows its streams. None: the app switched sound off. Else the reason why it ended.
async fn serve_once(hub: &Arc<Hub>, want: &mut watch::Receiver<bool>) -> Option<String> {
    end_stale().await;
    let mut pa = match child("pulseaudio")
        .args(["--daemonize=no", "--exit-idle-time=-1", "-n", "-F", SCRIPT_PA, "--use-pid-file=no"])
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
    {
        Ok(c) => c,
        Err(e) => return Some(format!("PulseAudio did not start: {e}")),
    };
    // Its stderr must drain. Its last error line says why it ended.
    let said = Arc::new(StdMutex::new(String::new()));
    if let Some(err) = pa.stderr.take() {
        let said = said.clone();
        tokio::spawn(async move {
            let mut lines = BufReader::new(err).lines();
            while let Ok(Some(line)) = lines.next_line().await {
                if line.starts_with("E:") {
                    *said.lock_ok() = line;
                }
            }
        });
    }
    let began = Instant::now();
    let (mut up, mut heard) = (false, false);
    let mut events = None;
    let mut tick = tokio::time::interval(Duration::from_millis(200));
    loop {
        if events.is_none() {
            events = child("pactl").arg("subscribe").env("PULSE_SERVER", SERVER).env("LC_ALL", "C.UTF-8").stdout(Stdio::piped()).stderr(Stdio::null()).spawn().ok().and_then(|mut c| {
                let out = c.stdout.take()?;
                Some((c, BufReader::new(out).lines()))
            });
        }
        tokio::select! {
            _ = async { let _ = want.wait_for(|w| !*w).await; } => {
                stop(&mut pa).await;
                return None;
            }
            status = pa.wait() => {
                let why = said.lock_ok().clone();
                return Some(format!("PulseAudio ended ({}) {why}", status.map(|s| s.to_string()).unwrap_or_default()).trim().to_string());
            }
            line = async { match events.as_mut() { Some((_, lines)) => lines.next_line().await.ok().flatten(), None => std::future::pending().await } }, if events.is_some() => {
                match line {
                    // The first line shows that the subscription is there: a stream from before it has no event.
                    Some(line) if !heard || is_stream_event(&line) => {
                        heard = true;
                        up = sync(hub).await || up;
                    }
                    Some(_) => {}
                    None => (events, heard) = (None, false),
                }
            }
            // Until the server answers and the subscription is there. Each pactl call makes an event for the subscription.
            _ = tick.tick(), if !up || !heard => {
                up = sync(hub).await || up;
                if !up && began.elapsed() > Duration::from_secs(10) {
                    stop(&mut pa).await;
                    return Some(format!("PulseAudio does not answer. {}", said.lock_ok()));
                }
            }
        }
    }
}

fn is_stream_event(line: &str) -> bool {
    line.contains(" on sink-input #") && (line.contains("'new'") || line.contains("'remove'"))
}

async fn pactl(args: &[&str]) -> anyhow::Result<String> {
    let env = vec![("PULSE_SERVER".into(), SERVER.into()), ("LC_ALL".into(), "C.UTF-8".into())];
    run("pactl", args, RunOpts { env, timeout: Some(Duration::from_secs(5)), ..Default::default() }).await
}

async fn move_stream(id: u64, on: bool) -> anyhow::Result<String> {
    pactl(&["move-sink-input", &id.to_string(), if on { "phone" } else { "held" }]).await
}

/// One sink input of `pactl -f json list sink-inputs`.
#[derive(Debug, PartialEq)]
struct Input {
    id: u64,
    pid: Option<u32>,
    name: String,
}

fn parse_inputs(text: &str) -> Option<Vec<Input>> {
    let v: Value = serde_json::from_str(text).ok()?;
    Some(
        v.as_array()?
            .iter()
            .filter_map(|x| {
                let p = |k: &str| x.get("properties").and_then(|p| p.get(k)).and_then(Value::as_str).filter(|s| !s.is_empty());
                Some(Input {
                    id: x.get("index").and_then(Value::as_u64)?,
                    pid: p("application.process.id").and_then(|s| s.parse().ok()),
                    name: p("application.process.binary").or_else(|| p("application.name")).or_else(|| p("media.name")).unwrap_or("program").to_string(),
                })
            })
            .collect(),
    )
}

fn base_name(path: &str) -> &str {
    path.rsplit('/').next().unwrap_or(path)
}

/// True when the process is an agent program itself, not a program that an agent started.
fn is_agent(argv: &[String]) -> bool {
    let Some(first) = argv.first().map(|a| base_name(a)) else { return false };
    let runtime = matches!(first.trim_end_matches(|c: char| c.is_ascii_digit() || c == '.'), "node" | "bun" | "python");
    let program = if runtime { argv.get(1).map(|a| base_name(a)) } else { Some(first) };
    program.is_some_and(|p| AGENTS.contains(&p))
}

/// A NUL separated file of /proc.
fn nul_list(file: &str) -> Vec<String> {
    std::fs::read(file).map(|b| b.split(|c| *c == 0).filter(|p| !p.is_empty()).map(|p| String::from_utf8_lossy(p).into_owned()).collect()).unwrap_or_default()
}

/// Reads the streams, places each new one and tells a change. False: the server did not answer.
async fn sync(hub: &Arc<Hub>) -> bool {
    let st = &hub.settings.sound;
    let _order = st.order.lock().await;
    let Some(inputs) = pactl(&["-f", "json", "list", "sink-inputs"]).await.ok().and_then(|t| parse_inputs(&t)) else { return false };
    let old = st.inner.lock_ok().list.clone();
    let mut list = Vec::new();
    for i in &inputs {
        if let Some(s) = old.iter().find(|s| s.id == i.id) {
            list.push(s.clone());
            continue;
        }
        let session = i.pid.and_then(|p| nul_list(&format!("/proc/{p}/environ")).iter().find_map(|e| e.strip_prefix("MTTY_SESSION=").filter(|s| !s.is_empty()).map(str::to_string)));
        let agent = i.pid.is_some_and(|p| is_agent(&nul_list(&format!("/proc/{p}/cmdline"))));
        let on = st.inner.lock_ok().wanted(&session, &i.name, agent);
        // Also a muted one moves: a program can ask for the sink "phone" by name.
        let moved = move_stream(i.id, on).await.is_ok();
        list.push(Stream { id: i.id, name: i.name.clone(), session, agent, on: on && moved });
    }
    let v = {
        let mut g = st.inner.lock_ok();
        let changed = g.state != "on" || list.len() != old.len() || list.iter().zip(&old).any(|(a, b)| a.id != b.id);
        g.state = "on";
        g.error = None;
        g.list = list;
        changed.then(|| g.view())
    };
    if let Some(v) = v {
        hub.broadcast(v).await;
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_the_sink_inputs_of_pactl() {
        let text = r#"[{"index":3,"sink":0,"properties":{"application.name":"paplay","application.process.id":"42","application.process.binary":"pacat"}},
            {"index":4,"properties":{"application.name":"Zwölf"}}]"#;
        let got = parse_inputs(text).unwrap();
        assert_eq!(got, [Input { id: 3, pid: Some(42), name: "pacat".into() }, Input { id: 4, pid: None, name: "Zwölf".into() }]);
        assert!(parse_inputs("Connection failure").is_none());
    }

    #[test]
    fn only_the_agent_program_itself_is_an_agent() {
        let is = |a: &[&str]| is_agent(&a.iter().map(|s| s.to_string()).collect::<Vec<_>>());
        assert!(is(&["claude", "-p"]));
        assert!(is(&["/usr/local/bin/codex"]));
        assert!(is(&["node", "/root/.local/bin/pi"]));
        assert!(is(&["/usr/bin/python3.11", "/usr/local/bin/hermes"]));
        assert!(!is(&["paplay", "claude"]));
        assert!(!is(&["python3", "beep.py"]));
        assert!(!is(&["bash", "/usr/bin/claude"]));
        assert!(!is(&[]));
    }

    #[test]
    fn a_choice_holds_for_the_program_in_its_chat() {
        let mut g = Inner::default();
        let chat = Some("mtty".to_string());
        assert!(!g.wanted(&chat, "python3", false));
        assert!(g.wanted(&chat, "claude", true));
        g.choices.insert((chat.clone(), "python3".into()), true);
        g.choices.insert((chat.clone(), "claude".into()), false);
        assert!(g.wanted(&chat, "python3", false));
        assert!(!g.wanted(&chat, "claude", true));
        assert!(!g.wanted(&None, "python3", false));
    }

    #[test]
    fn finds_the_old_service_and_stream_events() {
        assert!(has_old_service("[service.a]\n\n[service.sound]\nlabel = \"Sound\"\n"));
        assert!(!has_old_service("# [service.sound]\n[service.soundboard]\n"));
        assert!(is_stream_event("Event 'new' on sink-input #5"));
        assert!(!is_stream_event("Event 'change' on sink-input #5"));
        assert!(!is_stream_event("Event 'new' on client #5"));
    }
}
