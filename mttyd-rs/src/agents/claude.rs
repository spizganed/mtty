//! Claude Code: its config folders and accounts, the first-start answers, its model list and the command of a window
//! (terminal or chat only through `claude -p` with stream-json on FIFOs). Port of claudeHarnessCommand and its helpers.

use super::{conf, home, keep_prev};
use crate::Config;
use crate::harness;
use crate::util::{edit_object, log_error, read_json, write_atomic};
use anyhow::{Result, bail};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;

pub const PERMISSION_MODES: [&str; 5] = ["manual", "acceptEdits", "plan", "auto", "bypassPermissions"];
/// The effort levels of the Claude models: a model of the catalog lists its own.
pub const EFFORTS: [&str; 5] = ["low", "medium", "high", "xhigh", "max"];
/// The variables that the Bash tool of a Claude Code window loses: the status of the window and the entry point.
const SCRUB_ENV: &str = "MTTY_STATUS CLAUDE_CODE_ENTRYPOINT";

static CONFIG_DIR_VAR: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"CLAUDE_CONFIG_DIR=(\S+)").unwrap());
static MODEL_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_./:-]{1,100}$").unwrap());
static RESUME_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_-]{8,64}$").unwrap());

/// The options of a window start (the `opts` of the adapters).
#[derive(Clone, Debug, Default)]
pub struct Opts {
    pub mode: Option<String>,
    pub bypass: bool,
    pub shell: Option<String>,
    pub model: Option<String>,
    pub effort: Option<String>,
    pub resume: Option<String>,
    pub cwd: Option<String>,
    pub headless: bool,
    pub session_id: Option<String>,
    pub replay: bool,
}

/// The config folder of a Claude Code harness: the CLAUDE_CONFIG_DIR of its command, or ~/.claude.
pub fn config_dir(cfg: &Config, harness: &str) -> PathBuf {
    config_dir_in(home(cfg), conf(cfg), harness)
}

/// `config_dir` from the two folders (the chat state holds no `Config`).
pub fn config_dir_in(home: &Path, conf: &Path, harness: &str) -> PathBuf {
    let cmd = harness::command_of(conf, harness).unwrap_or_default();
    match CONFIG_DIR_VAR.captures(&cmd) {
        Some(m) => {
            let d = &m[1];
            let h = home.display().to_string();
            let d = if let Some(rest) = d.strip_prefix("$HOME") { format!("{h}{rest}") } else if let Some(rest) = d.strip_prefix('~') { format!("{h}{rest}") } else { d.to_string() };
            PathBuf::from(d)
        }
        None => home.join(".claude"),
    }
}

/// The folder of a path as Claude Code names a project folder: every character but letters and digits becomes "-".
pub fn project_slug(cwd: &str) -> String {
    cwd.chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '-' }).collect()
}

/// A Claude Code window without a login shows the sign-in screen, and a message sent into it is lost. Only the file is
/// looked for: mttyd does not read a login file of an agent.
pub fn signed_in(cfg: &Config, harness: &str) -> bool {
    signed_in_in(home(cfg), conf(cfg), harness)
}

/// `signed_in` from the two folders (the chat state holds no `Config`).
pub fn signed_in_in(home: &Path, conf: &Path, harness: &str) -> bool {
    if std::env::var("ANTHROPIC_API_KEY").is_ok_and(|v| !v.is_empty()) {
        return true;
    }
    let dir = config_dir_in(home, conf, harness);
    let settings = read_json(&dir.join("settings.json"));
    let env = settings.get("env");
    let set = |k: &str| env.and_then(|e| e.get(k)).is_some_and(|v| v.as_str().is_some_and(|s| !s.is_empty()) || (v.is_object() || v.is_array() || v.as_bool() == Some(true) || v.is_number()));
    if set("ANTHROPIC_AUTH_TOKEN") || set("ANTHROPIC_API_KEY") {
        return true;
    }
    dir.join(".credentials.json").exists()
}

/// The Claude Code variants with their own config folder (Go and OpenRouter models) share the user's instructions with the
/// main folder, ~/.claude: CLAUDE.md, skills, commands, agents, and the memory of each project. Each one is a link. Chats
/// and settings stay apart.
pub fn share_claude_config(cfg: &Config, harness: &str) {
    let main = home(cfg).join(".claude");
    let dir = config_dir(cfg, harness);
    if dir == main {
        return;
    }
    let link = |from: &Path, to: &Path| {
        if !from.exists() || to.symlink_metadata().is_ok() {
            return; // nothing to link, or already there: a link, or the user's own
        }
        if let Some(p) = to.parent() {
            let _ = std::fs::create_dir_all(p);
        }
        if let Err(e) = std::os::unix::fs::symlink(from, to) {
            eprintln!("share {}: {e}", to.display());
        }
    };
    for name in ["CLAUDE.md", "skills", "commands", "agents"] {
        link(&main.join(name), &dir.join(name));
    }
    for slug in crate::util::safe_list(&main.join("projects")) {
        link(&main.join("projects").join(&slug).join("memory"), &dir.join("projects").join(&slug).join("memory"));
    }
}

pub fn account_harness(id: &str) -> String {
    format!("claude_{id}")
}

fn accounts_file(cfg: &Config) -> PathBuf {
    conf(cfg).join("claude-accounts.json")
}

/// The extra Claude Code accounts: [{ id, name, dir }].
pub fn accounts(cfg: &Config) -> Vec<Value> {
    read_json(&accounts_file(cfg)).get("accounts").and_then(Value::as_array).cloned().unwrap_or_default()
}

/// The accounts as the app lists them: the main one first, each with its sign-in state.
pub fn account_list(cfg: &Config) -> Vec<Value> {
    let mut list = vec![json!({ "id": "main", "harness": "claude", "name": "Main" })];
    for a in accounts(cfg) {
        let id = a.get("id").and_then(Value::as_str).unwrap_or("");
        list.push(json!({ "id": id, "harness": account_harness(id), "name": a.get("name").cloned().unwrap_or(Value::Null) }));
    }
    for a in list.iter_mut() {
        let h = a["harness"].as_str().unwrap_or("claude").to_string();
        a["signedIn"] = json!(signed_in(cfg, &h));
    }
    list
}

/// A claude-accounts.json that does not parse is an error and stays.
fn save_accounts(cfg: &Config, list: Vec<Value>) -> Result<()> {
    crate::util::edit_object(&accounts_file(cfg), |o| drop(o.insert("accounts".into(), list.into())))
}

pub fn account_add(cfg: &Config, name: &str) -> Result<()> {
    let name: String = name.trim().chars().take(30).collect();
    let mut id = String::new();
    for c in name.to_lowercase().chars() {
        if c.is_ascii_lowercase() || c.is_ascii_digit() {
            id.push(c);
        } else if !id.ends_with('-') {
            id.push('-');
        }
    }
    let id: String = id.trim_matches('-').chars().take(20).collect();
    if id.is_empty() {
        bail!("Give the account a name with letters or digits");
    }
    let list = accounts(cfg);
    // go and or are the folders of the OpenCode Go and OpenRouter variants.
    if ["main", "go", "or"].contains(&id.as_str())
        || harness::command_of(conf(cfg), &account_harness(&id)).is_some()
        || list.iter().any(|a| a.get("name").and_then(Value::as_str).is_some_and(|n| n.to_lowercase() == name.to_lowercase()))
    {
        bail!("An account has that name already");
    }
    let a = json!({ "id": id, "name": name, "dir": format!("$HOME/.claude-{id}") });
    std::fs::create_dir_all(conf(cfg))?;
    let mut all = list;
    all.push(a);
    save_accounts(cfg, all)?;
    let h = account_harness(&id);
    std::fs::create_dir_all(config_dir(cfg, &h))?;
    share_claude_config(cfg, &h);
    Ok(())
}

/// Removes an account whose config folder was made for it. The open sessions of the account are checked by the caller.
pub fn account_remove(cfg: &Config, id: &str) -> Result<()> {
    let list = accounts(cfg);
    let h = account_harness(id);
    if !list.iter().any(|a| a.get("id").and_then(Value::as_str) == Some(id)) {
        bail!("No such account");
    }
    let dir = config_dir(cfg, &h);
    // Only a folder made for an account goes. The links in it go as links: the shared files stay.
    if dir.parent() == Some(home(cfg).as_path()) && dir.file_name().is_some_and(|n| n.to_string_lossy().starts_with(".claude-")) {
        let _ = std::fs::remove_dir_all(&dir);
    }
    let rest: Vec<Value> = list.into_iter().filter(|a| a.get("id").and_then(Value::as_str) != Some(id)).collect();
    save_accounts(cfg, rest)
}

/// Claude Code asks three things on its first start in a folder: the theme, the security notes and trust in the folder. A
/// message sent into those screens is lost. The app answers them here, before the window starts.
pub fn onboard(cfg: &Config, harness: &str, cwd: &str) {
    let dir = config_dir(cfg, harness);
    // A file that does not parse stays as it is: Claude Code itself tells the user about it.
    let edit = |path: PathBuf, f: &dyn Fn(&mut Map<String, Value>)| {
        if let Err(e) = edit_object(&path, f) {
            log_error(conf(cfg), "claude onboarding", &format!("{e:#}"));
        }
    };
    let theme = |o: &mut Map<String, Value>| {
        if !o.get("theme").and_then(Value::as_str).is_some_and(|t| !t.is_empty()) {
            o.insert("theme".into(), json!("dark"));
        }
    };
    // The main account runs with no CLAUDE_CONFIG_DIR: Claude Code then reads the file in the home folder.
    edit(if harness == "claude" { home(cfg).join(".claude.json") } else { dir.join(".claude.json") }, &|c| {
        // An account with no login keeps the first-start flow: its sign-in menu becomes the sign-in card of the chat.
        if signed_in(cfg, harness) {
            c.insert("hasCompletedOnboarding".into(), json!(true));
        }
        // Claude Code asks for the theme at a window with no theme in this file, whatever settings.json holds.
        theme(c);
        let projects = c.entry("projects").or_insert_with(|| json!({}));
        if !projects.is_object() {
            *projects = json!({});
        }
        let project = &mut projects[cwd];
        if !project.is_object() {
            *project = json!({});
        }
        project["hasTrustDialogAccepted"] = json!(true);
    });
    // The theme lives in settings.json, which the picker asks for at a window with no theme.
    edit(dir.join("settings.json"), &|s| {
        theme(s);
        // A second account takes the bypass consent of the main one, so its first window does not ask again.
        if read_json(&home(cfg).join(".claude").join("settings.json")).get("skipDangerousModePermissionPrompt") == Some(&json!(true)) {
            s.insert("skipDangerousModePermissionPrompt".into(), json!(true));
        }
    });
}

/// Writes a file that only the owner reads, through a temporary file of its own and a rename.
pub fn write_private(path: &Path, data: &[u8]) -> std::io::Result<()> {
    crate::util::write_atomic_private(path, data)
}

/// Models of Claude Code: the list that Claude Code itself shows in /model. Claude Code keeps it for each account in
/// <config>/cache/model-catalog/<org>-<id>-cc.json: the main models, then older ones ("overflow"). A model the account
/// cannot use is not in it. Before Claude Code ran once there is no file: the fallback is the main four.
pub fn models(cfg: &Config, harness: &str) -> Vec<Value> {
    let dir = config_dir(cfg, harness).join("cache").join("model-catalog");
    let mut best: Option<Value> = None;
    for f in crate::util::safe_list(&dir) {
        if !f.ends_with("-cc.json") || f.starts_with("tok-") || f.starts_with("published") {
            continue;
        }
        let d = read_json(&dir.join(&f));
        let has = d.pointer("/catalog/config/models").is_some_and(Value::is_array);
        let at = |v: &Value| v.get("fetchedAt").and_then(Value::as_f64).unwrap_or(0.0);
        if has && best.as_ref().is_none_or(|b| at(&d) > at(b)) {
            best = Some(d);
        }
    }
    let Some(best) = best else {
        return [("claude-opus-5-5", "Opus 5.5"), ("claude-sonnet-5-5", "Sonnet 5.5"), ("claude-haiku-5-5", "Haiku 5.5"), ("claude-fable-5-2", "Fable 5.2")]
            .iter()
            .map(|(id, n)| json!({ "id": id, "name": super::models::pretty_model(n) }))
            .collect();
    };
    best.pointer("/catalog/config/models")
        .and_then(Value::as_array)
        .map(|a| a.as_slice())
        .unwrap_or_default()
        .iter()
        .filter(|m| m.get("id").is_some_and(|v| v.as_str().is_some_and(|s| !s.is_empty())) && m.get("name").is_some_and(|v| v.as_str().is_some_and(|s| !s.is_empty())))
        .map(|m| {
            let note: Vec<String> = [m.pointer("/badge/message"), m.get("description")].into_iter().flatten().filter_map(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string).collect();
            json!({
                "id": m["id"], "name": m["name"],
                "group": if m.get("section").and_then(Value::as_str) == Some("main") { "" } else { "Older models" },
                "note": note.join(" · "),
                "efforts": m.pointer("/runtime/effort_levels").cloned().unwrap_or(json!([])),
            })
        })
        .collect()
}

/// The MCP servers of mtty for the agents: the phone (`mtty-api mcp`) always, the browser of mtty-browser once the user or
/// an agent installed it.
pub fn mtty_mcp_servers(cfg: &Config) -> Map<String, Value> {
    let mut m = Map::new();
    m.insert("phone".into(), json!({ "command": "mtty-api", "args": ["mcp"] }));
    if home(cfg).join(".local/share/mtty/browser/node_modules/@playwright/mcp/cli.js").exists() {
        m.insert("browser".into(), json!({ "command": "mtty-browser", "args": ["mcp"] }));
    }
    m
}

pub fn tools_mcp_file(cfg: &Config) -> PathBuf {
    conf(cfg).join("tools-mcp.json")
}

/// Writes the MCP file of the ACP agents and Claude Code. Returns ` --mcp-config <file>`, or "" when the file cannot be written.
pub fn tools_mcp(cfg: &Config) -> String {
    let f = tools_mcp_file(cfg);
    if write_atomic(&f, json!({ "mcpServers": mtty_mcp_servers(cfg) }).to_string().as_bytes()).is_err() {
        return String::new();
    }
    format!(" --mcp-config {}", f.display())
}

/// Claude Code takes the phone over HTTP from mttyd: no node process for each chat. It puts the chat of its window in the
/// header (Claude Code expands ${VAR} in an MCP config). The file holds the token: only the owner reads it.
fn claude_tools_mcp(cfg: &Config) -> String {
    if tools_mcp(cfg).is_empty() {
        return String::new();
    }
    let mut servers = mtty_mcp_servers(cfg);
    servers.insert(
        "phone".into(),
        json!({ "type": "http", "url": format!("http://127.0.0.1:{}/mcp", cfg.port), "headers": { "X-Mtty-Token": cfg.token, "X-Mtty-Session": "${MTTY_SESSION}" } }),
    );
    let f = conf(cfg).join("tools-mcp-claude.json");
    if write_private(&f, json!({ "mcpServers": servers }).to_string().as_bytes()).is_err() {
        return String::new();
    }
    format!(" --mcp-config {}", f.display())
}

fn is_root() -> bool {
    unsafe { libc::getuid() == 0 }
}

/// The command of a Claude Code window (also for accounts and OpenRouter).
pub fn harness_command(cfg: &Config, harness: &str, o: &Opts) -> Result<String> {
    let cmd = harness::command_of(conf(cfg), harness).unwrap_or_default();
    onboard(cfg, harness, o.cwd.as_deref().map(str::to_string).unwrap_or_else(|| home(cfg).display().to_string()).as_str());
    // Claude Code refuses bypass permissions as root, and fastroot makes mttyd root in the userland. IS_SANDBOX=1 tells it
    // the root user is a sandbox. Also the default mode of settings.json can be bypassPermissions: then a window with no
    // mode flag exits at once.
    let sandbox = if is_root() { "IS_SANDBOX=1 " } else { "" };
    let pick = |v: &Option<String>| v.as_deref().filter(|s| !s.is_empty()).map(str::to_string);
    let (mode, model, effort, resume) = (pick(&o.mode), pick(&o.model), pick(&o.effort), pick(&o.resume));
    if let Some(m) = &mode {
        if !PERMISSION_MODES.contains(&m.as_str()) {
            bail!("unknown permission mode: {m}");
        }
    }
    if let Some(m) = &model {
        if !MODEL_OK.is_match(m) {
            bail!("bad model name");
        }
    }
    if let Some(e) = &effort {
        if !EFFORTS.contains(&e.as_str()) {
            bail!("unknown effort: {e}");
        }
    }
    if let Some(r) = &resume {
        if !RESUME_OK.is_match(r) {
            bail!("bad session id");
        }
    }
    let flags: Vec<String> = [
        mode.map(|m| format!("--permission-mode {m}")),
        o.bypass.then(|| "--allow-dangerously-skip-permissions".to_string()),
        model.map(|m| format!("--model {m}")),
        effort.map(|e| format!("--effort {e}")),
        resume.as_ref().map(|r| format!("--resume {r}")),
    ]
    .into_iter()
    .flatten()
    .collect();
    // A model with its own config folder shares the instructions of the main one.
    if harness != "claude" {
        share_claude_config(cfg, harness);
    }
    let own = read_json(&home(cfg).join(".claude").join("settings.json")).pointer("/statusLine/command").and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_string);
    let status_line = json!({ "type": "command", "command": match &own { Some(o) => format!("tee \"$MTTY_STATUS\" | {o}"), None => "cat > \"$MTTY_STATUS\"".to_string() } });
    let headless = o.headless;
    let file = conf(cfg).join(if headless { "claude-settings-headless.json" } else { "claude-settings.json" });
    std::fs::create_dir_all(conf(cfg))?;
    // The Stop hook marks each finished turn: the done alert of a terminal window and of chat only. The Bash tool of the
    // agent gets no status variables: a program that it starts cannot write the status of this window. Claude Code sources
    // $CLAUDE_ENV_FILE before each Bash command; its own hooks keep the variables.
    let scrub = json!({ "type": "command", "command": format!("[ -n \"$CLAUDE_ENV_FILE\" ] && echo 'unset {SCRUB_ENV}' >> \"$CLAUDE_ENV_FILE\"; true") });
    // A terminal window asks its questions in its own terminal; chat only asks the app through its protocol (`can_use_tool`).
    // Another agent that runs with no screen is refused: the user can neither see nor stop it (cli/helperguard.rs).
    let exe = std::env::current_exe().map(|p| p.display().to_string()).unwrap_or_else(|_| "mttyd".into());
    let guard = json!({ "type": "command", "command": format!("'{exe}' helper-guard"), "timeout": 5 });
    let hooks = json!({
        "SessionStart": [{ "hooks": [scrub] }],
        "PreToolUse": [{ "matcher": "Bash", "hooks": [guard] }],
        "Stop": [{ "hooks": [{ "type": "command", "command": "echo stop >> \"$MTTY_STATUS.events\"" }] }],
    });
    // Claude Code installs a new version of itself in the background (about 200 MB): on a phone that costs data, flash and
    // battery during a chat. Tools in the app updates it when the user asks. Telemetry, error reports and other calls that
    // are not needed cost start time and CPU on a phone. The claude.ai connectors and the user's own MCP servers stay.
    let env = json!({ "DISABLE_AUTOUPDATER": "1", "DISABLE_TELEMETRY": "1", "DISABLE_ERROR_REPORTING": "1", "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1" });
    // The status line of a terminal window gives mttyd the conversation id and the plan limits (no screen read).
    let settings = if headless { json!({ "env": env, "hooks": hooks }) } else { json!({ "env": env, "statusLine": status_line, "hooks": hooks }) };
    write_atomic(&file, settings.to_string().as_bytes())?;
    // The notes say if this session has a terminal: chat only and the terminal mode each get their own file.
    let prompt = conf(cfg).join(if headless { "claude-prompt-headless.md" } else { "claude-prompt.md" });
    let facts = super::notes::note_facts(home(cfg), conf(cfg));
    let text = super::notes::env_notes(&facts, "claude", Some(headless));
    std::fs::write(&prompt, text)?;
    // A chat-only run names itself: the entrypoint is `mtty`, not the SDK default `sdk-cli`.
    let entry = if headless { "CLAUDE_CODE_ENTRYPOINT=mtty " } else { "" };
    // Prevent headless `--resume` from auto-replaying a prior failed turn before the user's new prompt.
    let resume_reason = if headless && resume.is_some() { "CLAUDE_CODE_RESUME_REASON=user_resume " } else { "" };
    let line = format!(
        "{sandbox}{entry}{resume_reason}{cmd} --settings {} --append-system-prompt-file {}{}{}",
        file.display(),
        prompt.display(),
        claude_tools_mcp(cfg),
        if flags.is_empty() { String::new() } else { format!(" {}", flags.join(" ")) }
    );
    if !headless {
        return Ok(line);
    }
    // Headless: JSON lines in through a pipe, JSON lines out to a file. mttyd writes the pipe and follows the file. A new
    // chat names its session id, so the app can resume it later in the terminal.
    let f = "\"$MTTY_STATUS\"";
    let sid = match (&resume, &o.session_id) {
        (None, Some(s)) => format!(" --session-id {s}"),
        _ => String::new(),
    };
    // `<>`: the open does not wait for a writer, so Claude Code starts with the chat.
    Ok(format!(
        "{}rm -f {f}.in {f}.stream {f}.pid && mkfifo {f}.in && echo $$ > {f}.pid && {line}{sid} -p --input-format stream-json --output-format stream-json --verbose --include-partial-messages --permission-prompt-tool stdio <> {f}.in > {f}.stream 2> {f}.err",
        keep_prev(f)
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::Config;

    pub fn cfg(name: &str) -> Config {
        let home = std::env::temp_dir().join(format!("mtty-claude-{}-{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        let conf = home.join(".config").join("mtty");
        std::fs::create_dir_all(&conf).unwrap();
        Config { status: home.join(".cache/mtty/status"), ptyhost_sock: conf.join("ptyhost.sock"), home, conf, port: 8767, dir: PathBuf::from("/opt/mtty/mttyd"), token: "tok".into() }
    }

    #[test]
    fn a_new_account_leaves_an_accounts_file_that_does_not_parse() {
        let c = cfg("accounts-bad");
        let bad = r#"{"accounts": [{"id": "work"},]}"#;
        std::fs::write(accounts_file(&c), bad).unwrap();
        assert!(account_add(&c, "Home").is_err());
        assert_eq!(std::fs::read_to_string(accounts_file(&c)).unwrap(), bad);
        std::fs::write(accounts_file(&c), r#"{"accounts": [], "note": 1}"#).unwrap();
        account_add(&c, "Home").unwrap();
        assert_eq!(read_json(&accounts_file(&c))["note"], 1);
        assert_eq!(accounts(&c)[0]["id"], "home");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn a_terminal_window_runs_claude_with_the_status_line_and_the_notes() {
        let c = cfg("term");
        let cmd = harness_command(&c, "claude", &Opts { mode: Some("plan".into()), model: Some("claude-opus-5-5".into()), resume: Some("12345678-aaaa".into()), cwd: Some(c.home.display().to_string()), ..Default::default() }).unwrap();
        assert!((cmd.starts_with("claude --settings ") || cmd.contains(" claude --settings ")) && cmd.contains("claude-settings.json"), "{cmd}");
        assert!(cmd.contains("--permission-mode plan --model claude-opus-5-5 --resume 12345678-aaaa"), "{cmd}");
        assert!(!cmd.contains("mkfifo"));
        let s = read_json(&c.conf.join("claude-settings.json"));
        assert_eq!(s["statusLine"]["command"], json!("cat > \"$MTTY_STATUS\""));
        assert!(c.conf.join("claude-prompt.md").exists());
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn a_chat_only_window_reads_and_writes_the_fifos_and_names_its_session() {
        let c = cfg("chat");
        let cmd = harness_command(&c, "claude", &Opts { headless: true, session_id: Some("sid-1".into()), cwd: Some("/tmp".into()), ..Default::default() }).unwrap();
        assert!(cmd.contains("mkfifo \"$MTTY_STATUS\".in") && cmd.contains("--session-id sid-1") && cmd.contains("-p --input-format stream-json"), "{cmd}");
        assert!(cmd.contains("<> \"$MTTY_STATUS\".in > \"$MTTY_STATUS\".stream 2> \"$MTTY_STATUS\".err"));
        assert!(cmd.starts_with("{ tail -c 200000"), "keepPrev first: {cmd}");
        assert!(cmd.contains("CLAUDE_CODE_ENTRYPOINT=mtty "));
        assert!(!cmd.contains("CLAUDE_CODE_RESUME_REASON="));
        assert!(cmd.contains("echo $$ > \"$MTTY_STATUS\".pid"));
        let s = read_json(&c.conf.join("claude-settings-headless.json"));
        assert!(s.get("statusLine").is_none() && s["hooks"]["Stop"].is_array());
        // A resume keeps its own id: no --session-id, and sets CLAUDE_CODE_RESUME_REASON=user_resume.
        let again = harness_command(&c, "claude", &Opts { headless: true, session_id: Some("sid-1".into()), resume: Some("sid-12345".into()), cwd: Some("/tmp".into()), ..Default::default() }).unwrap();
        assert!(!again.contains("--session-id") && again.contains("--resume sid-12345"));
        assert!(again.contains("CLAUDE_CODE_RESUME_REASON=user_resume "), "{again}");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn bad_values_are_refused_before_a_command_exists() {
        let c = cfg("bad");
        let e = |o: Opts| harness_command(&c, "claude", &o).unwrap_err().to_string();
        assert_eq!(e(Opts { resume: Some("x; rm -rf /".into()), ..Default::default() }), "bad session id");
        assert_eq!(e(Opts { model: Some("a b".into()), ..Default::default() }), "bad model name");
        assert_eq!(e(Opts { effort: Some("extreme".into()), ..Default::default() }), "unknown effort: extreme");
        assert_eq!(e(Opts { mode: Some("yolo".into()), ..Default::default() }), "unknown permission mode: yolo");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn an_account_gets_its_own_config_folder_and_the_phone_mcp_file_holds_the_token() {
        let c = cfg("acct");
        account_add(&c, "Work account").unwrap();
        assert!(c.home.join(".claude-work-account").is_dir());
        assert_eq!(account_list(&c)[1]["harness"], json!("claude_work-account"));
        assert_eq!(config_dir(&c, "claude_work-account"), c.home.join(".claude-work-account"));
        assert_eq!(account_add(&c, "work ACCOUNT").unwrap_err().to_string(), "An account has that name already");
        assert_eq!(account_add(&c, "Main").unwrap_err().to_string(), "An account has that name already");
        assert_eq!(account_add(&c, "!!!").unwrap_err().to_string(), "Give the account a name with letters or digits");
        assert_eq!(account_remove(&c, "main").unwrap_err().to_string(), "No such account");
        harness_command(&c, "claude_work-account", &Opts { headless: true, cwd: Some("/tmp".into()), ..Default::default() }).unwrap();
        let m = read_json(&c.conf.join("tools-mcp-claude.json"));
        assert_eq!(m["mcpServers"]["phone"]["headers"]["X-Mtty-Token"], json!("tok"));
        assert_eq!(m["mcpServers"]["phone"]["url"], json!("http://127.0.0.1:8767/mcp"));
        use std::os::unix::fs::PermissionsExt;
        assert_eq!(std::fs::metadata(c.conf.join("tools-mcp-claude.json")).unwrap().permissions().mode() & 0o777, 0o600);
        account_remove(&c, "work-account").unwrap();
        assert!(!c.home.join(".claude-work-account").exists());
        assert_eq!(account_list(&c).len(), 1);
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn onboarding_trusts_the_folder_and_sets_the_theme() {
        let c = cfg("onboard");
        onboard(&c, "claude", "/x/y");
        let j = read_json(&c.home.join(".claude.json"));
        assert_eq!(j["projects"]["/x/y"]["hasTrustDialogAccepted"], json!(true));
        assert_eq!(j["theme"], json!("dark"));
        assert_eq!(j.get("hasCompletedOnboarding"), None, "an account with no login keeps its first-start flow");
        assert_eq!(read_json(&c.home.join(".claude").join("settings.json"))["theme"], json!("dark"));
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn onboarding_leaves_a_file_that_does_not_parse() {
        let c = cfg("onboard-bad");
        let dir = c.home.join(".claude");
        std::fs::create_dir_all(&dir).unwrap();
        let bad = "{\"hooks\": {}, \"env\": {},}";
        let files = [dir.join("settings.json"), c.home.join(".claude.json")];
        for f in &files {
            std::fs::write(f, bad).unwrap();
        }
        onboard(&c, "claude", "/x/y");
        for f in &files {
            assert_eq!(std::fs::read_to_string(f).unwrap(), bad);
        }
        assert!(std::fs::read_to_string(c.conf.join("errors.log")).unwrap().contains("settings.json"));
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn the_model_list_falls_back_to_the_main_four_and_reads_the_catalog() {
        let c = cfg("models");
        assert_eq!(models(&c, "claude").len(), 4);
        let dir = c.home.join(".claude/cache/model-catalog");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(
            dir.join("a-cc.json"),
            json!({ "fetchedAt": 5, "catalog": { "config": { "models": [
                { "id": "m1", "name": "M1", "section": "main", "runtime": { "effort_levels": ["low", "high"] }, "badge": { "message": "New" }, "description": "d" },
                { "id": "m2", "name": "M2", "section": "overflow" }, { "id": "", "name": "bad" } ] } } }).to_string(),
        )
        .unwrap();
        let l = models(&c, "claude");
        assert_eq!(l.len(), 2);
        assert_eq!(l[0]["group"], json!(""));
        assert_eq!(l[0]["note"], json!("New · d"));
        assert_eq!(l[0]["efforts"], json!(["low", "high"]));
        assert_eq!(l[1]["group"], json!("Older models"));
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn signed_in_looks_for_a_token_or_the_credentials_file() {
        let c = cfg("signed");
        if std::env::var("ANTHROPIC_API_KEY").is_ok() {
            return;
        }
        assert!(!signed_in(&c, "claude"));
        std::fs::create_dir_all(c.home.join(".claude")).unwrap();
        std::fs::write(c.home.join(".claude/.credentials.json"), "{}").unwrap();
        assert!(signed_in(&c, "claude"));
        let _ = std::fs::remove_dir_all(&c.home);
    }
}
