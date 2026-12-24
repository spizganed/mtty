//! The agents a person can install or remove (AGENTS of server.js): the list with its install state, the install and remove
//! jobs with their output, and the sign-in commands. A fresh app ships none: the first-run card and Settings, Agents do it.

use crate::util::LockExt;
use super::scripts::{self, from_url};
use super::{NODE_DIR, conf, home, session};
use crate::{Config, Hub};
use anyhow::{Result, bail};
use regex::Regex;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, LazyLock};
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncReadExt};

/// Debian and Ubuntu have no npm that works with new packages: use the official Node.js, shared with the pi install.
/// The tarball matches the CPU (`uname -m`) and must match its line in SHASUMS256.txt before it is unpacked.
pub fn node_setup() -> String {
    format!(
        r#"if [ ! -x "{NODE_DIR}/node/bin/npm" ]; then
  echo "Downloading Node.js."
  case "$(uname -m)" in x86_64|amd64) NA=x64 ;; *) NA=arm64 ;; esac
  NU=https://nodejs.org/dist/latest-v22.x
  NSUM=$(curl -fsSL --connect-timeout 15 --speed-limit 1000 --speed-time 60 "$NU/SHASUMS256.txt" | grep " node-v22[0-9.]*-linux-$NA.tar.gz$" | head -1)
  [ -n "$NSUM" ] || {{ echo "Node.js: no download for linux-$NA."; exit 1; }}
  NODE=${{NSUM##* }}
  NT=$(mktemp -d)
  if curl -fsSL --connect-timeout 15 --speed-limit 1000 --speed-time 60 "$NU/$NODE" -o "$NT/$NODE" && (cd "$NT" && echo "$NSUM" | sha256sum -c - >/dev/null); then
    # Into a folder beside it, then one rename: a cut unpack must not look like an installed Node.js.
    rm -rf "{NODE_DIR}/node.new" && mkdir -p "{NODE_DIR}/node.new" && tar -xzf "$NT/$NODE" -C "{NODE_DIR}/node.new" --strip-components=1 &&
      rm -rf "{NODE_DIR}/node" && mv "{NODE_DIR}/node.new" "{NODE_DIR}/node"; NR=$?
  else
    echo "Node.js: the download does not match its checksum."; NR=1
  fi
  rm -rf "$NT"
  [ "$NR" = 0 ] || exit 1
fi
export PATH="{NODE_DIR}/node/bin:$PATH""#
    )
}

/// npm agents (pi, Codex) are normal global npm installs in one prefix, ~/.local (set in ~/.npmrc): `npm install -g`,
/// `pi update` and the update notices of the agents all work on the same copy. ~/.local/bin is in every PATH.
pub fn npm() -> String {
    format!("PATH=\"{NODE_DIR}/node/bin:$PATH\" npm")
}

/// The new pi package needs Node 22.19 or newer (node_setup gives it). The old package name stays at 0.73.1.
pub const PI_PKG: &str = "@earendil-works/pi-coding-agent";
const CODEX_ACP_INSTALL: &str = "npm install -g --omit=optional @agentclientprotocol/codex-acp";
/// How the app knows that an agent is installed (installed.js).
#[derive(Default)]
pub struct Installed {
    pub exe: Vec<PathBuf>,
    pub dir: Option<PathBuf>,
    pub cmd: Option<&'static str>,
}

/// A start script of an installer is smaller than this, in bytes.
const LAUNCHER_MAX: u64 = 4096;

/// A start script (`exec /path/to/program "$@"`) whose program is gone. Hermes left one behind, and showed as installed.
fn dead_launcher(f: &Path) -> bool {
    let text = std::fs::read_to_string(f).unwrap_or_default();
    text.starts_with("#!") && text.lines().filter_map(|l| l.trim().strip_prefix("exec ")?.split_whitespace().next()).map(|p| p.trim_matches('"')).any(|p| p.starts_with('/') && !Path::new(p).exists())
}

/// An agent is installed when one of its programs ([exe]) is an executable file, its npm folder ([dir]) is there, or its
/// command ([cmd]) is a program on PATH. Checked in this process: a `sh -c test` for each of the agents cost a spawn each.
pub fn agent_installed(i: &Installed, path: &str) -> bool {
    let runs = |f: &Path| {
        let ok = std::ffi::CString::new(f.as_os_str().as_encoded_bytes()).map(|c| unsafe { libc::access(c.as_ptr(), libc::X_OK) } == 0).unwrap_or(false);
        ok && f.metadata().is_ok_and(|m| m.is_file() && (m.len() > LAUNCHER_MAX || !dead_launcher(f)))
    };
    if i.exe.iter().any(|f| runs(f)) {
        return true;
    }
    if i.dir.as_ref().is_some_and(|d| d.is_dir()) {
        return true;
    }
    i.cmd.is_some_and(|c| path.split(':').any(|d| !d.is_empty() && runs(&Path::new(d).join(c))))
}

pub struct AgentDef {
    pub id: &'static str,
    pub name: &'static str,
    pub about: &'static str,
    pub installed: Installed,
    pub install: String,
    pub remove: String,
}

/// The agents in the order of the list.
pub fn agents(cfg: &Config) -> Vec<AgentDef> {
    let h = home(cfg);
    let npm_root = h.join(".local/lib/node_modules");
    let bin = |n: &str| h.join(".local/bin").join(n);
    let ns = node_setup();
    let npm = npm();
    let def = |id, name, about, installed, install: String, remove: String| AgentDef { id, name, about, installed, install, remove };
    vec![
        def("claude", "Claude Code", "Anthropic's coding agent. Needs a Claude plan or an API key.",
            Installed { exe: vec![bin("claude")], cmd: Some("claude"), ..Default::default() },
            from_url("https://claude.ai/install.sh", "claude", "bash", ""),
            "rm -rf \"$HOME/.local/bin/claude\" \"$HOME/.local/share/claude\"".into()),
        // pi uses its own install job (pi-install.sh).
        def("pi", "Oh My Pi", "Pi with tools built in: LSP, subagents, web search. It shares its keys with pi.",
            Installed { exe: vec![bin("omp")], ..Default::default() }, String::new(), "rm -f \"$HOME/.local/bin/omp\"".into()),
        def("pimono", "pi", "The small agent of Mario Zechner that Oh My Pi forks. It shares its keys with Oh My Pi.",
            Installed { exe: vec![bin("pi")], ..Default::default() },
            format!("{ns}\nnpm install -g {PI_PKG}"), format!("{npm} uninstall -g {PI_PKG}")),
        def("opencode", "OpenCode", "An open source agent. Free models need no account.",
            Installed { exe: vec![h.join(".opencode/bin/opencode")], cmd: Some("opencode"), ..Default::default() },
            format!("{} && mkdir -p \"$HOME/.local/bin\" && ln -sf \"$HOME/.opencode/bin/opencode\" \"$HOME/.local/bin/opencode\"", scripts::opencode_install()),
            "rm -rf \"$HOME/.opencode\" \"$HOME/.local/bin/opencode\"".into()),
        def("codex", "Codex", "OpenAI's coding agent. Needs a ChatGPT plan or an API key.",
            Installed { dir: Some(npm_root.join("@openai/codex")), ..Default::default() },
            // codex-acp is the chat-only way: it runs this Codex over ACP.
            format!("{ns}\nnpm install -g @openai/codex\n{CODEX_ACP_INSTALL}"),
            format!("{npm} uninstall -g @openai/codex @agentclientprotocol/codex-acp")),
        def("hermes", "Hermes", "The self-improving agent of Nous Research. Chat or terminal. Sign In sets its provider.",
            Installed { exe: vec![bin("hermes")], cmd: Some("hermes"), ..Default::default() },
            // A failed earlier install leaves a broken venv ("unable to read METADATA"), uv cache and pnpm store: drop them, so
            // the install builds new ones. No cua-driver: it is a desktop tool (Computer Use) and needs libX11.
            format!(
                "rm -rf \"$HOME\"/.hermes/installs/*/environments \"$HOME\"/.hermes/cache/pnpm/store \"$HOME\"/.hermes/cache/uv\n{}\n{}",
                from_url("https://hermes-agent.nousresearch.com/install.sh", "hermes", "bash", "--non-interactive --skip-computer-use"),
                // The installer can still end early: a missing hermes command is an error, not a quiet success.
                "test -x \"$HOME/.local/bin/hermes\" || { echo \"The Hermes installer ended, but the hermes command is missing.\"; exit 1; }"
            ),
            // The program goes. Its settings and memory in ~/.hermes stay.
            "rm -rf \"$HOME/.hermes/hermes-agent\" \"$HOME/.local/bin/hermes\"".into()),
        def("cursor", "Cursor", "Cursor's coding agent (cursor-agent). Chat or terminal. Needs a Cursor account: sign in on this page.",
            Installed { exe: vec![bin("cursor-agent")], ..Default::default() },
            from_url("https://cursor.com/install", "cursor", "bash", ""),
            "rm -rf \"$HOME/.local/share/cursor-agent\" \"$HOME/.local/bin/cursor-agent\" \"$HOME/.local/bin/agent\"".into()),
        def("grok", "Grok", "xAI's coding agent (Grok Build). Chat or terminal. Sign in on this page, or put XAI_API_KEY in ~/.config/mtty/omp.env.",
            Installed { exe: vec![bin("grok")], ..Default::default() },
            // npm brings the arm64 binary of the platform as an optional dependency. Its postinstall puts the program in
            // ~/.grok/bin, where grok also updates itself, and npm made no link in ~/.local/bin here: the link goes to
            // ~/.grok/bin/grok, so an update keeps it.
            format!("{ns}\nnpm install -g @xai-official/grok\nln -sf \"$HOME/.grok/bin/grok\" \"$HOME/.local/bin/grok\"\ntest -x \"$HOME/.local/bin/grok\""),
            format!("{npm} uninstall -g @xai-official/grok; rm -f \"$HOME/.local/bin/grok\"")),
        def("deepseek", "DeepSeek", "DeepSeek Harness (dsh), the agent of DeepSeek. Chat only. Put a DeepSeek key in ~/.dsh/.env (DEEPSEEK_API_KEY), or another provider in ~/.dsh/cordis.patch.yml.",
            Installed { dir: Some(npm_root.join("@deepseek-ai/dsh")), ..Default::default() },
            // Only pre-releases exist: a plain name finds no version in npm 10 ("@*" skips them). The latest tag works.
            format!("{ns}\nnpm install -g @deepseek-ai/dsh@latest"), format!("{npm} uninstall -g @deepseek-ai/dsh")),
        def("antigravity", "Antigravity", "Google's terminal coding agent (agy). It replaced Gemini CLI. Chat or terminal. Sign in with a Google account in the terminal, or add a Google Gemini key in the Oh My Pi accounts.",
            Installed { exe: vec![bin("agy")], cmd: Some("agy"), ..Default::default() },
            from_url("https://antigravity.google/cli/install.sh", "antigravity", "bash", ""),
            "rm -f \"$HOME/.local/bin/agy\"".into()),
    ]
}

/// The sign-in command of an agent in a terminal window of its own: the user signs in on the screen of the agent. A link that
/// the agent opens goes to the browser of the phone ($BROWSER is open-url.sh). mttyd reads nothing from that screen.
fn agent_login(cfg: &Config, id: &str) -> Option<String> {
    let c = conf(cfg);
    let usage = c.join("agy-usage");
    Some(match id {
        "codex" => "codex login --device-auth".into(),
        "grok" => "grok login --device-auth".into(),
        "cursor" => "cursor-agent login".into(),
        // Antigravity has no login command: agy runs in an empty folder, and the user picks Google OAuth on its screen.
        "antigravity" => format!("cd \"{}\" && sh \"{}\"", usage.display(), c.join("agy.sh").display()),
        // Hermes: its own wizard picks the provider and runs the right login for it (OAuth, device code or key).
        "hermes" => "hermes model".into(),
        // pi and Oh My Pi: their screen runs; /login in it signs in.
        "pi" => format!("echo 'Type /login and press Enter.'; cd \"{}\" && sh \"{}\"", usage.display(), c.join("omp.sh").display()),
        "pimono" => format!("echo 'Type /login and press Enter.'; cd \"{}\" && sh \"{}\"", usage.display(), c.join("pimono.sh").display()),
        // OpenCode: `opencode auth login [service]`, or logout. The accounts page gives the service.
        "opencode" => "opencode auth".into(),
        _ => return None,
    })
}

pub const OC_PATH: &str = "export PATH=\"$HOME/.opencode/bin:$PATH\"";
static TARGET_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_ .+\-/:()]{1,80}$").unwrap());

/// The login command of an agent, or of a Claude Code account (its harness: claude, claude_<id>).
pub fn login_command(cfg: &Config, id: &str, target: Option<&str>, action: Option<&str>) -> Result<Option<String>> {
    if super::claude::account_list(cfg).iter().any(|a| a["harness"] == json!(id)) {
        return Ok(Some(if id == "claude" { "claude auth login".into() } else { format!("CLAUDE_CONFIG_DIR=\"{}\" claude auth login", super::claude::config_dir(cfg, id).display()) }));
    }
    if id == "opencode" {
        let action = action.filter(|a| !a.is_empty()).unwrap_or("login");
        if !["login", "logout"].contains(&action) {
            bail!("bad action");
        }
        let target = target.filter(|t| !t.is_empty());
        if target.is_some_and(|t| !TARGET_OK.is_match(t)) {
            bail!("bad target");
        }
        return Ok(Some(format!("{OC_PATH}; opencode auth {action}{}", target.map(|t| format!(" \"{t}\"")).unwrap_or_default())));
    }
    Ok(agent_login(cfg, id))
}

/// Opens a terminal window that runs the login command of [id] (an agent, or a Claude Code account), then the shell of the
/// user. Returns the session name: the app shows its terminal.
pub async fn agent_login_start(hub: &Arc<Hub>, id: &str, target: Option<&str>, action: Option<&str>) -> Result<String> {
    let cmd = login_command(&hub.cfg, id, target, action)?.ok_or_else(|| anyhow::anyhow!("no sign-in for {id}"))?;
    std::fs::create_dir_all(conf(&hub.cfg).join("agy-usage"))?; // an empty folder for agy, pi and Oh My Pi
    let open_url = conf(&hub.cfg).join("open-url.sh");
    std::fs::write(&open_url, "#!/bin/sh\nexec mtty-api open \"$1\"\n")?;
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&open_url, std::fs::Permissions::from_mode(0o755))?;
    }
    let name = format!("sign-in-{}", id.strip_prefix("claude_").map(|r| format!("claude-{r}")).unwrap_or_else(|| id.to_string()));
    session::new_session_with(
        hub,
        session::NewArgs { name: Some(name), cwd: Some(home(&hub.cfg).display().to_string()), harness: "shell".into(), login: Some(format!("export PATH=\"$HOME/.local/bin:$PATH\" BROWSER=\"{}\"; {cmd}", open_url.display())), ..Default::default() },
    )
    .await
}

// ---- the list and the jobs

/// A line reader of an install log: a line ends at \n, a \r returns to the line start (progress bars), blank lines go.
pub struct OutputLog {
    done: Vec<String>,
    cur: String,
    cr: bool,
    max: usize,
}

impl OutputLog {
    pub fn new(max: usize) -> OutputLog {
        OutputLog { done: vec![], cur: String::new(), cr: false, max }
    }
    /// Adds a chunk; returns the lines that ended with it.
    pub fn push(&mut self, chunk: &str) -> Vec<String> {
        let mut ended: Vec<String> = vec![];
        for ch in chunk.chars() {
            if self.cr {
                self.cr = false;
                if ch == '\n' {
                    ended.push(std::mem::take(&mut self.cur));
                    continue;
                }
                self.cur.clear();
            }
            match ch {
                '\r' => self.cr = true,
                '\n' => ended.push(std::mem::take(&mut self.cur)),
                c => self.cur.push(c),
            }
        }
        let kept: Vec<String> = ended.iter().map(|l| l.trim_end().to_string()).filter(|l| !l.trim().is_empty()).collect();
        self.done.extend(kept.iter().cloned());
        if self.done.len() > self.max {
            let cut = self.done.len() - self.max;
            self.done.drain(..cut);
        }
        kept
    }
    pub fn lines(&self) -> Vec<String> {
        let mut all = self.done.clone();
        if !self.cur.trim().is_empty() {
            all.push(self.cur.trim_end().to_string());
        }
        let skip = all.len().saturating_sub(self.max);
        all.into_iter().skip(skip).map(|l| l.chars().take(200).collect()).collect()
    }
    pub fn last(&self) -> String {
        self.lines().last().map(|l| l.trim().to_string()).unwrap_or_default()
    }
}

const AGENT_LOG_LINES: usize = 120;

/// The jobs of the agents page: an install or a remove that runs, the last error and the last lines of output.
#[derive(Default)]
pub struct Jobs {
    job: HashMap<String, (String, String)>,
    error: HashMap<String, String>,
    log: HashMap<String, Vec<String>>,
}

pub fn agent_key_info(id: &str) -> Option<(&'static str, &'static str)> {
    // Agents with no sign-in of their own: the API key goes into the env file that the agent reads.
    (id == "deepseek").then_some(("DEEPSEEK_API_KEY", ".dsh/.env"))
}

pub fn agent_key_set(cfg: &Config, id: &str) -> bool {
    let Some((name, file)) = agent_key_info(id) else { return false };
    std::fs::read_to_string(home(cfg).join(file)).is_ok_and(|t| t.lines().any(|l| l.strip_prefix(&format!("{name}=")).is_some_and(|v| v.chars().next().is_some_and(|c| !c.is_whitespace()))))
}

/// The agents as the app lists them (`agents`).
pub fn agent_list(hub: &Arc<Hub>) -> Vec<Value> {
    let cfg = &hub.cfg;
    let path = std::env::var("PATH").unwrap_or_default();
    let jobs = hub.agents.jobs.lock_ok();
    let pi_line = hub.agents.pi_install.lock_ok().clone();
    agents(cfg)
        .iter()
        .map(|a| {
            let installed = if a.id == "pi" { super::modellist::pi_installed(cfg) } else { agent_installed(&a.installed, &path) };
            let job: Option<(String, String)> = if a.id == "pi" && pi_line.is_some() { Some(("install".into(), pi_line.clone().unwrap_or_default())) } else { jobs.job.get(a.id).cloned() };
            let error = jobs.error.get(a.id);
            let kind = if a.id == "pimono" { "pi" } else { a.id };
            let mut row = json!({
                "id": a.id, "name": a.name, "about": a.about, "caps": super::table::caps_of(kind, None),
                "login": agent_login(cfg, a.id).is_some() && a.id != "opencode",
            });
            if let Some((name, _)) = agent_key_info(a.id) {
                row["key"] = json!(name);
                row["hasKey"] = json!(agent_key_set(cfg, a.id));
            }
            row["installed"] = json!(installed);
            row["busy"] = json!(job.as_ref().map(|j| j.0.clone()));
            row["line"] = json!(job.as_ref().map(|j| j.1.clone()).unwrap_or_default());
            row["error"] = json!(error);
            row["log"] = json!(if job.is_some() || error.is_some() { jobs.log.get(a.id).cloned().unwrap_or_default() } else { vec![] });
            row
        })
        .collect()
}

pub async fn tell_agents(hub: &Arc<Hub>) {
    let list = agent_list(hub);
    hub.broadcast(json!({ "t": "agents", "list": list })).await;
}

/// Takes the text at the start of [rest] and leaves only an unfinished UTF-8 character (a chunk can end inside one).
/// A byte that can never start valid UTF-8 becomes U+FFFD, so one bad byte does not stop the log.
fn drain_utf8(rest: &mut Vec<u8>) -> String {
    let mut out = String::new();
    loop {
        match std::str::from_utf8(rest) {
            Ok(s) => {
                out.push_str(s);
                rest.clear();
                return out;
            }
            Err(e) => {
                let ok = e.valid_up_to();
                out.push_str(std::str::from_utf8(&rest[..ok]).unwrap_or_default());
                match e.error_len() {
                    Some(bad) => {
                        out.push('\u{FFFD}');
                        rest.drain(..ok + bad);
                    }
                    None => {
                        rest.drain(..ok);
                        return out;
                    }
                }
            }
        }
    }
}

/// Reads a pipe in chunks and passes each chunk (as text) to [f].
async fn pump<R: AsyncRead + Unpin>(mut r: R, mut f: impl FnMut(&str)) {
    let mut buf = vec![0u8; 8192];
    let mut rest: Vec<u8> = vec![];
    loop {
        match r.read(&mut buf).await {
            Ok(0) | Err(_) => break,
            Ok(n) => {
                rest.extend_from_slice(&buf[..n]);
                let text = drain_utf8(&mut rest);
                if !text.is_empty() {
                    f(&text);
                }
            }
        }
    }
}

/// Installs or removes an agent (`agent-install`, `agent-remove`): one shell script, its output shown as a log.
pub async fn agent_run(hub: &Arc<Hub>, id: &str, what: &str) -> Result<()> {
    let defs = agents(&hub.cfg);
    let Some(a) = defs.iter().find(|a| a.id == id) else { bail!("unknown agent: {id}") };
    let busy = hub.agents.jobs.lock_ok().job.contains_key(id) || (id == "pi" && hub.agents.pi_install.lock_ok().is_some());
    if busy {
        return Ok(());
    }
    hub.agents.jobs.lock_ok().error.remove(id);
    if id == "pi" && what == "install" {
        install_pi(hub);
        let hub2 = hub.clone();
        tokio::spawn(async move {
            loop {
                tokio::time::sleep(Duration::from_secs(2)).await;
                tell_agents(&hub2).await;
                if hub2.agents.pi_install.lock_ok().is_none() {
                    break;
                }
            }
        });
        tell_agents(hub).await;
        return Ok(());
    }
    {
        let mut j = hub.agents.jobs.lock_ok();
        j.job.insert(id.to_string(), (what.to_string(), "Starting".into()));
        j.log.insert(id.to_string(), vec![]);
    }
    let script = format!("set -e\nexport PATH=\"$HOME/.local/bin:$PATH\"\n{}", if what == "install" { &a.install } else { &a.remove });
    let spawned = tokio::process::Command::new("sh").args(["-c", &script]).env("NO_COLOR", "1").stdin(std::process::Stdio::null()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped()).kill_on_drop(false).spawn();
    let mut child = match spawned {
        Ok(c) => c,
        Err(e) => {
            {
                let mut j = hub.agents.jobs.lock_ok();
                j.job.remove(id);
                j.error.insert(id.to_string(), e.to_string());
            }
            tell_agents(hub).await;
            return Ok(());
        }
    };
    let out = Arc::new(std::sync::Mutex::new(OutputLog::new(AGENT_LOG_LINES)));
    let timer = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let (id_s, what_s) = (id.to_string(), what.to_string());
    let read = {
        let (hub, out, timer, id) = (hub.clone(), out.clone(), timer.clone(), id_s.clone());
        move |d: &str| {
            let mut o = out.lock_ok();
            let mut j = hub.agents.jobs.lock_ok();
            if !j.job.contains_key(&id) {
                return;
            }
            o.push(d);
            j.log.insert(id.clone(), o.lines());
            let last = o.last();
            if last.is_empty() {
                return;
            }
            if let Some(job) = j.job.get_mut(&id) {
                job.1 = last.chars().take(120).collect();
            }
            // Many lines come at once: tell the app at most 4 times a second.
            if !timer.swap(true, std::sync::atomic::Ordering::SeqCst) {
                let (hub, timer) = (hub.clone(), timer.clone());
                tokio::spawn(async move {
                    tokio::time::sleep(Duration::from_millis(250)).await;
                    timer.store(false, std::sync::atomic::Ordering::SeqCst);
                    tell_agents(&hub).await;
                });
            }
        }
    };
    let (so, se) = (child.stdout.take(), child.stderr.take());
    let hub2 = hub.clone();
    tokio::spawn(async move {
        let a = async { if let Some(s) = so { pump(s, read.clone()).await } };
        let b = async { if let Some(s) = se { pump(s, read.clone()).await } };
        tokio::join!(a, b);
        let code = child.wait().await.ok().and_then(|s| s.code());
        {
            let last = out.lock_ok().last();
            let mut j = hub2.agents.jobs.lock_ok();
            j.job.remove(&id_s);
            if code != Some(0) {
                j.error.insert(id_s.clone(), if last.is_empty() { format!("{what_s} failed") } else { last });
            }
        }
        tell_agents(&hub2).await;
    });
    tell_agents(hub).await;
    Ok(())
}

// ---- pi

/// Runs the pi install script. The last output line is shown; the app hears each line.
pub fn install_pi(hub: &Arc<Hub>) {
    if hub.agents.pi_install.lock_ok().is_some() || super::modellist::pi_installed(&hub.cfg) {
        return;
    }
    *hub.agents.pi_install.lock_ok() = Some("Starting".into());
    let script = conf(&hub.cfg).join("pi-install.sh");
    let hub = hub.clone();
    tokio::spawn(async move {
        let mut failed: Option<String> = None;
        let child = tokio::process::Command::new("sh").arg(&script).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped()).spawn();
        match child {
            Ok(mut child) => {
                let (so, se) = (child.stdout.take(), child.stderr.take());
                let on = {
                    let hub = hub.clone();
                    move |d: &str| {
                        // Progress bars use carriage returns: the last non-empty piece is the current line.
                        if let Some(line) = d.split(['\r', '\n']).map(str::trim).filter(|l| !l.is_empty()).next_back() {
                            *hub.agents.pi_install.lock_ok() = Some(line.chars().take(160).collect());
                        }
                    }
                };
                let a = async { if let Some(s) = so { pump(s, on.clone()).await } };
                let b = async { if let Some(s) = se { pump(s, on.clone()).await } };
                tokio::join!(a, b);
                match child.wait().await {
                    Ok(st) if st.success() => {}
                    Ok(st) => failed = Some(format!("pi install failed (exit {})", st.code().map_or("signal".into(), |c| c.to_string()))),
                    Err(e) => failed = Some(format!("pi install failed: {e}")),
                }
            }
            Err(e) => failed = Some(format!("pi install failed: {e}")),
        }
        // The error goes in before the job ends: the poll in agent_run sends the list once more when it sees the end.
        if let Some(f) = failed {
            let last = hub.agents.pi_install.lock_ok().clone().filter(|l| l != "Starting");
            hub.agents.jobs.lock_ok().error.insert("pi".into(), last.map_or(f.clone(), |l| format!("{f}: {l}")));
        }
        *hub.agents.pi_install.lock_ok() = None;
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;

    #[test]
    fn drain_utf8_replaces_a_bad_byte_and_keeps_an_unfinished_character() {
        let mut rest = vec![b'a', 0xFF, b'b', 0xC3];
        assert_eq!(drain_utf8(&mut rest), "a\u{FFFD}b");
        assert_eq!(rest, vec![0xC3]);
        rest.push(0xA9);
        assert_eq!(drain_utf8(&mut rest), "\u{e9}");
        assert!(rest.is_empty());
    }

    #[test]
    fn agent_installed_an_executable_program_an_npm_folder_or_a_command_on_path_nothing_else() {
        let d = std::env::temp_dir().join(format!("mtty-inst-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        let bin = d.join("bin");
        std::fs::create_dir_all(&bin).unwrap();
        let (prog, plain) = (bin.join("agent"), bin.join("notes"));
        std::fs::write(&prog, "#!/bin/sh\n").unwrap();
        std::fs::set_permissions(&prog, std::fs::Permissions::from_mode(0o755)).unwrap();
        std::fs::write(&plain, "x").unwrap();
        std::fs::set_permissions(&plain, std::fs::Permissions::from_mode(0o644)).unwrap();
        let i = |exe: Vec<&Path>, dir: Option<&Path>, cmd| Installed { exe: exe.iter().map(|p| p.to_path_buf()).collect(), dir: dir.map(Path::to_path_buf), cmd };
        assert!(agent_installed(&i(vec![&prog], None, None), ""));
        assert!(!agent_installed(&i(vec![&plain], None, None), ""), "a file that does not run");
        assert!(!agent_installed(&i(vec![&bin], None, None), ""), "a folder is no program");
        assert!(agent_installed(&i(vec![], Some(&bin), None), ""));
        assert!(!agent_installed(&i(vec![], Some(&prog), None), ""), "a file is no npm folder");
        assert!(agent_installed(&i(vec![], None, Some("agent")), &format!("/nowhere:{}", bin.display())));
        assert!(!agent_installed(&i(vec![], None, Some("notes")), &bin.display().to_string()));
        assert!(!agent_installed(&i(vec![&d.join("gone")], None, Some("gone")), &bin.display().to_string()));
        assert!(!agent_installed(&Installed::default(), &bin.display().to_string()));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn the_list_has_the_ten_agents_in_order() {
        let home = std::env::temp_dir().join("mtty-agents-list");
        let cfg = Config { status: home.join("s"), ptyhost_sock: home.join("p"), home: home.clone(), conf: home.join("c"), port: 1, dir: home.clone(), token: "t".into() };
        let ids: Vec<&str> = agents(&cfg).iter().map(|a| a.id).collect();
        assert_eq!(ids, ["claude", "pi", "pimono", "opencode", "codex", "hermes", "cursor", "grok", "deepseek", "antigravity"]);
        for a in agents(&cfg) {
            assert!(!a.about.is_empty());
            if a.id != "pi" {
                assert!(!a.install.is_empty(), "{}", a.id);
            }
            assert!(!a.remove.is_empty(), "{}", a.id);
        }
    }

    #[test]
    fn the_output_log_keeps_lines_and_the_progress_line() {
        let mut l = OutputLog::new(3);
        assert_eq!(l.push("one\ntwo\n\nthr"), vec!["one", "two"]);
        assert_eq!(l.lines(), vec!["one", "two", "thr"]);
        assert_eq!(l.push("ee\nfour\r10%\r50%"), vec!["three"]);
        // A carriage return starts the line again: the progress bar replaces "four".
        assert_eq!(l.lines(), vec!["two".to_string(), "three".into(), "50%".into()]);
        assert_eq!(l.last(), "50%");
    }

    #[test]
    fn the_login_command_of_opencode_is_checked() {
        let home = std::env::temp_dir().join("mtty-login");
        let cfg = Config { status: home.join("s"), ptyhost_sock: home.join("p"), home: home.clone(), conf: home.join("c"), port: 1, dir: home.clone(), token: "t".into() };
        assert_eq!(login_command(&cfg, "opencode", Some("Google"), Some("logout")).unwrap().unwrap(), format!("{OC_PATH}; opencode auth logout \"Google\""));
        assert_eq!(login_command(&cfg, "opencode", None, None).unwrap().unwrap(), format!("{OC_PATH}; opencode auth login"));
        assert_eq!(login_command(&cfg, "opencode", None, Some("x")).unwrap_err().to_string(), "bad action");
        assert_eq!(login_command(&cfg, "opencode", Some("a;b|c"), None).unwrap_err().to_string(), "bad target");
        assert_eq!(login_command(&cfg, "codex", None, None).unwrap().as_deref(), Some("codex login --device-auth"));
        assert_eq!(login_command(&cfg, "deepseek", None, None).unwrap(), None);
        assert!(login_command(&cfg, "pi", None, None).unwrap().unwrap().contains("Type /login"));
    }

    #[test]
    fn a_start_script_with_no_program_behind_it_is_no_install() {
        use std::os::unix::fs::PermissionsExt;
        let d = crate::settings::common::temp_dir("launcher");
        let (script, real) = (d.join("hermes"), d.join("real/hermes"));
        std::fs::write(&script, format!("#!/bin/sh\nexec {} \"$@\"\n", real.display())).unwrap();
        std::fs::set_permissions(&script, std::fs::Permissions::from_mode(0o755)).unwrap();
        let i = Installed { exe: vec![script], ..Default::default() };
        assert!(!agent_installed(&i, ""));
        std::fs::create_dir_all(real.parent().unwrap()).unwrap();
        std::fs::write(&real, "x").unwrap();
        assert!(agent_installed(&i, ""));
        // A script that finds its program through a variable counts: nobody can tell from here.
        std::fs::write(&i.exe[0], "#!/bin/sh\nexec \"$HOME/x\" \"$@\"\n").unwrap();
        assert!(agent_installed(&i, ""));
        let _ = std::fs::remove_dir_all(&d);
    }
}
