//! The command of each harness in a terminal window and in chat only (the adapters of server.js): `command(harness, opts)`.
//! A call site asks the adapter, not the harness name: `adapter_of` picks it by name for the known agents, then by the
//! command (Claude Code accounts, an Oh My Pi command).

use super::claude::{self, EFFORTS, Opts, PERMISSION_MODES};
use super::scripts;
use super::table::{AcpRow, acp_agent};
use super::{NODE_DIR, conf, home, keep_prev, sq};
use crate::Config;
use crate::harness;
use anyhow::{Result, bail};
use regex::Regex;
use serde_json::{Value, json};
use std::path::PathBuf;
use std::sync::LazyLock;

/// The adapters, one for each kind of agent.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Adapter {
    Shell,
    Claude,
    Acp(&'static str),
    OpenRouter,
    Pi,
    PiMono,
    Custom,
    /// A harness under another name whose command runs Oh My Pi: custom command, pi slash hints.
    CustomPi,
}

/// The adapter of a harness: by name for the known ones, then by command.
pub fn adapter_of(cfg: &Config, harness: &str) -> Adapter {
    match harness {
        "shell" => Adapter::Shell,
        "openrouter" => Adapter::OpenRouter,
        "pi" => Adapter::Pi,
        "pimono" => Adapter::PiMono,
        "custom" => Adapter::Custom,
        h if acp_agent(h).is_some() => Adapter::Acp(acp_agent(h).unwrap().key),
        h if harness::is_claude(conf(cfg), h) => Adapter::Claude,
        h if harness::is_pi(conf(cfg), h) => Adapter::CustomPi,
        _ => Adapter::Custom,
    }
}

/// The command of a window of [harness] with [o]. Fails on a bad value or a thing the harness cannot do.
pub fn command(cfg: &Config, harness: &str, o: &Opts) -> Result<String> {
    let own = harness::command_of(conf(cfg), harness).unwrap_or_default();
    match adapter_of(cfg, harness) {
        Adapter::Shell => Ok(if own == "shell" { harness::user_shell(o.shell.as_deref(), true, false, &cfg.dir.join("shell")) } else { own }),
        Adapter::Claude => claude::harness_command(cfg, harness, o),
        Adapter::OpenRouter => {
            if harness::is_claude(conf(cfg), harness) { claude::harness_command(cfg, harness, o) } else { custom(&own, o) }
        }
        Adapter::Pi => pi_adapter(cfg, &own, o, false),
        Adapter::PiMono => pi_adapter(cfg, &own, o, true),
        Adapter::Custom | Adapter::CustomPi => custom(&own, o),
        Adapter::Acp(kind) => {
            let row = acp_agent(kind).unwrap();
            if o.headless {
                return acp_headless_command(cfg, row, o.model.as_deref(), o.mode.as_deref(), o.resume.as_deref(), o.effort.as_deref(), o.replay);
            }
            let (model, effort, resume, mode) = (opt(&o.model), opt(&o.effort), opt(&o.resume), opt(&o.mode));
            match kind {
                "opencode" => opencode_command(cfg, model, effort, resume),
                "codex" => codex_command(cfg, model, effort, mode, resume),
                "hermes" => hermes_terminal_command(&own, model, resume),
                "antigravity" => harness::agy_terminal_command(&own, resume, model, mode, effort).map_err(|e| anyhow::anyhow!(e)),
                _ => {
                    if resume.is_some() {
                        bail!("{} resumes a chat only in chat only mode", row.name);
                    }
                    Ok(own)
                }
            }
        }
    }
}

fn opt(v: &Option<String>) -> Option<&str> {
    v.as_deref().filter(|s| !s.is_empty())
}

/// A harness from harness.json that is none of the above: it runs as the user wrote it and cannot resume.
fn custom(own: &str, o: &Opts) -> Result<String> {
    if opt(&o.resume).is_some() {
        bail!("This harness cannot resume a chat yet");
    }
    Ok(own.to_string())
}

fn pi_adapter(cfg: &Config, own: &str, o: &Opts, mono: bool) -> Result<String> {
    let (model, effort, resume) = (opt(&o.model), opt(&o.effort), opt(&o.resume));
    if o.headless {
        return pi_headless_command(cfg, model, effort, resume.is_some(), mono);
    }
    if model.is_some() || resume.is_some() {
        return pi_command(cfg, model, effort, resume.is_some(), mono);
    }
    Ok(own.to_string())
}

// ---- pi and Oh My Pi

/// pi thinking levels. The level applies to models that can reason; pi ignores it for the others.
pub const PI_EFFORTS: [&str; 6] = ["off", "minimal", "low", "medium", "high", "xhigh"];
static PI_MODEL_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_./:-]{1,120}$").unwrap());

pub fn omp_sh(cfg: &Config) -> PathBuf {
    conf(cfg).join("omp.sh")
}
pub fn pimono_sh(cfg: &Config) -> PathBuf {
    conf(cfg).join("pimono.sh")
}

fn check_pi(model: Option<&str>, effort: Option<&str>) -> Result<()> {
    if model.is_some_and(|m| !PI_MODEL_OK.is_match(m)) {
        bail!("bad model name");
    }
    if let Some(e) = effort {
        if !PI_EFFORTS.contains(&e) {
            bail!("unknown effort: {e}");
        }
    }
    Ok(())
}

/// The window command of the pi harness. [model] is "provider/model". --allow-home is a flag of Oh My Pi only.
pub fn pi_command(cfg: &Config, model: Option<&str>, effort: Option<&str>, resume: bool, mono: bool) -> Result<String> {
    check_pi(model, effort)?;
    let sh = if mono { pimono_sh(cfg) } else { omp_sh(cfg) };
    Ok(format!(
        "sh {}{}{}{} --session-dir \"$MTTY_STATUS.pi\"{}",
        sh.display(),
        if mono { "" } else { " --allow-home" },
        model.map(|m| format!(" --model {m}")).unwrap_or_default(),
        effort.map(|e| format!(" --thinking {e}")).unwrap_or_default(),
        if resume { " -c" } else { "" }
    ))
}

/// Chat only for pi and Oh My Pi: pi-rpc-bridge.mjs runs `<omp.sh|pimono.sh> --mode rpc` on the session folder of the window.
/// The bridge stays Node: mttyd starts it with `node`. It writes only the replies to its own slash commands (notes).
pub fn pi_headless_command(cfg: &Config, model: Option<&str>, effort: Option<&str>, resume: bool, mono: bool) -> Result<String> {
    check_pi(model, effort)?;
    let sh = if mono { pimono_sh(cfg) } else { omp_sh(cfg) };
    let chat = home(cfg).join(".local/share/mtty/pi-chat");
    let env: Vec<String> = [
        Some(format!("MTTY_TRANSCRIPT_DIR={}", chat.display())),
        Some(format!("MTTY_PI_SCRIPT={}", sh.display())),
        Some("MTTY_PI_SESSIONS=\"$MTTY_STATUS.pi\"".to_string()),
        model.map(|m| format!("MTTY_PI_MODEL='{m}'")),
        effort.map(|e| format!("MTTY_PI_THINKING={e}")),
        resume.then(|| "MTTY_PI_CONTINUE=1".to_string()),
    ]
    .into_iter()
    .flatten()
    .collect();
    let f = "\"$MTTY_STATUS\"";
    Ok(format!(
        "{}rm -f {f}.in {f}.stream && mkfifo {f}.in && PATH=\"$HOME/.local/bin:$PATH:{NODE_DIR}/node/bin\" {} node {} <> {f}.in > {f}.stream 2> {f}.err",
        keep_prev(f),
        env.join(" "),
        sq(&cfg.dir.join("pi-rpc-bridge.mjs").display().to_string())
    ))
}

// ---- OpenCode and Codex terminals

/// The reasoning levels of OpenCode ("variants"): `reasoningEffort` in the model options, or a thinking budget for Claude models.
pub const OC_EFFORTS: [&str; 3] = ["low", "medium", "high"];
fn oc_budget(effort: &str) -> u32 {
    match effort {
        "low" => 2000,
        "medium" => 8000,
        _ => 16000,
    }
}
static OC_MODEL_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_./-]{1,80}$").unwrap());
static OC_RESUME_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^ses_[A-Za-z0-9]+$").unwrap());

/// A short stable name for a config body: two windows with other models must not share one file.
fn hash10(s: &str) -> String {
    let mut h: u64 = 0xcbf29ce484222325;
    for b in s.bytes() {
        h ^= b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    format!("{h:016x}")[..10].to_string()
}

/// mttyd writes the OpenCode config of the window: the model, and the effort as the model options.
pub fn opencode_command(cfg: &Config, model: Option<&str>, effort: Option<&str>, resume: Option<&str>) -> Result<String> {
    if model.is_some_and(|m| !OC_MODEL_OK.is_match(m)) {
        bail!("bad model name");
    }
    if let Some(e) = effort {
        if !OC_EFFORTS.contains(&e) {
            bail!("unknown effort: {e}");
        }
    }
    if resume.is_some_and(|r| !OC_RESUME_OK.is_match(r)) {
        bail!("bad session id");
    }
    let tail = resume.map(|r| format!(" --session {r}")).unwrap_or_default();
    let sh = conf(cfg).join("opencode.sh");
    let Some(model) = model else { return Ok(format!("sh {}{tail}", sh.display())) };
    let mut c = json!({ "$schema": "https://opencode.ai/config.json", "model": model });
    if let Some(effort) = effort {
        let (provider, rest) = match model.split_once('/') {
            Some((p, r)) => (p, r),
            None => (model, ""),
        };
        let options = if rest.starts_with("claude-") { json!({ "thinking": { "type": "enabled", "budgetTokens": oc_budget(effort) } }) } else { json!({ "reasoningEffort": effort }) };
        c["provider"] = json!({ provider: { "models": { rest: { "options": options } } } });
    }
    let body = c.to_string() + "\n";
    let file = conf(cfg).join(format!("opencode-run-{}.json", hash10(&body)));
    std::fs::create_dir_all(conf(cfg))?;
    std::fs::write(&file, body)?;
    Ok(format!("OPENCODE_CONFIG={} sh {}{tail}", file.display(), sh.display()))
}

pub const CODEX_ALL_EFFORTS: [&str; 6] = ["low", "medium", "high", "xhigh", "max", "ultra"];
pub const CODEX_EFFORTS: [&str; 4] = ["low", "medium", "high", "xhigh"];
static CODEX_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9a-f-]{36}$").unwrap());
static CODEX_MODEL_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_./:-]{1,80}$").unwrap());

/// Codex's own models and their effort levels: Codex keeps them in ~/.codex/models_cache.json (it fills it after a sign-in).
pub fn codex_own_models(cfg: &Config) -> Vec<Value> {
    let cache = crate::util::read_json(&home(cfg).join(".codex/models_cache.json"));
    cache
        .get("models")
        .and_then(Value::as_array)
        .map(|a| a.as_slice())
        .unwrap_or_default()
        .iter()
        .filter(|m| m.get("visibility").and_then(Value::as_str) == Some("list") && m.get("slug").and_then(Value::as_str).is_some_and(|s| !s.is_empty()))
        .map(|m| {
            let slug = m["slug"].as_str().unwrap_or("");
            let efforts: Vec<&str> = m
                .get("supported_reasoning_levels")
                .and_then(Value::as_array)
                .map(|a| a.as_slice())
                .unwrap_or_default()
                .iter()
                .filter_map(|r| r.get("effort").and_then(Value::as_str))
                .filter(|e| CODEX_ALL_EFFORTS.contains(e))
                .collect();
            json!({ "id": slug, "name": m.get("display_name").and_then(Value::as_str).filter(|s| !s.is_empty()).unwrap_or(slug), "group": "Codex", "note": "", "usable": true, "efforts": efforts })
        })
        .collect()
}

/// The terminal command of Codex. The permission mode of the app is a Codex approval policy: only Bypass changes it (`never`).
/// The sandbox stays off (see CODEX_SCRIPT): the approval is the only guard.
pub fn codex_command(cfg: &Config, model: Option<&str>, effort: Option<&str>, mode: Option<&str>, resume: Option<&str>) -> Result<String> {
    if let Some(e) = effort {
        if !CODEX_ALL_EFFORTS.contains(&e) {
            bail!("unknown effort: {e}");
        }
    }
    if let Some(m) = mode {
        if !PERMISSION_MODES.contains(&m) {
            bail!("unknown permission mode: {m}");
        }
    }
    if resume.is_some_and(|r| !CODEX_ID.is_match(r)) {
        bail!("bad session id");
    }
    let approval = if mode == Some("bypassPermissions") { "MTTY_CODEX_APPROVAL=never " } else { "" };
    let base = format!(
        "{approval}sh {}{}{}",
        conf(cfg).join("codex.sh").display(),
        if resume.is_some() { " resume" } else { "" },
        effort.map(|e| format!(" -c 'model_reasoning_effort=\"{e}\"'")).unwrap_or_default()
    );
    let id = resume.map(|r| format!(" {r}")).unwrap_or_default(); // the session id goes last
    let Some(model) = model else { return Ok(base + &id) };
    if !CODEX_MODEL_OK.is_match(model) {
        bail!("bad model name");
    }
    if !codex_own_models(cfg).iter().any(|m| m["id"] == json!(model)) {
        bail!("Codex runs its own models only");
    }
    Ok(format!("{base} -m {model}{id}"))
}

static HERMES_MODEL_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_./:-]{1,80}(\[1m\])?$").unwrap());
static ID80: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_-]{1,80}$").unwrap());

/// The Hermes terminal. A model id of the ACP list is "<provider>:<model>": the terminal takes the two parts as --provider
/// and -m. With no model, Hermes uses model.default of ~/.hermes/config.yaml.
fn hermes_terminal_command(own: &str, model: Option<&str>, resume: Option<&str>) -> Result<String> {
    if let Some(r) = resume {
        if !ID80.is_match(r) {
            bail!("bad session id");
        }
        return Ok(format!("hermes chat -r {r}"));
    }
    let Some(model) = model else { return Ok(own.to_string()) };
    if !HERMES_MODEL_OK.is_match(model) {
        bail!("bad model name");
    }
    Ok(match model.find(':') {
        Some(at) if at > 0 => format!("hermes chat -m '{}' --provider '{}'", &model[at + 1..], &model[..at]),
        _ => format!("hermes chat -m '{model}'"),
    })
}

// ---- ACP agents in chat only

static EFFORT_WORD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[a-z]{1,12}$").unwrap());
/// The npm prefix of the Linux system: ~/.local.
pub fn npm_root(cfg: &Config) -> PathBuf {
    home(cfg).join(".local/lib/node_modules")
}
pub const CODEX_ACP_PKG: &str = "@agentclientprotocol/codex-acp";

/// The folder of the bridge transcripts of an ACP agent.
pub fn acp_chat_dir(cfg: &Config, row: &AcpRow) -> PathBuf {
    home(cfg).join(".local/share/mtty").join(format!("{}-chat", row.slug))
}
/// The bridge writes the model list of the agent here at each start: the app shows it in New chat.
pub fn acp_models_file(cfg: &Config, row: &AcpRow) -> PathBuf {
    home(cfg).join(".cache/mtty").join(format!("{}-models.json", row.slug))
}

/// The program that runs the ACP bridge: this binary with the subcommand `acp-bridge`, in place of `node acp-bridge.mjs`.
fn bridge_program() -> String {
    let exe = std::env::current_exe().map(|p| p.display().to_string()).unwrap_or_else(|_| "mttyd".into());
    format!("{} acp-bridge", sq(&exe))
}

/// The command of a chat-only window of the ACP agent [row]. The bridge takes the program, its arguments, its key files and
/// its env from the row of the agent (MTTY_ACP_AGENT); this command gives it the chat: model, mode, effort, resume,
/// transcript. A model id or a session id is checked here, so no quote of the shell can break out.
pub fn acp_headless_command(cfg: &Config, row: &AcpRow, model: Option<&str>, mode: Option<&str>, resume: Option<&str>, effort: Option<&str>, replay: bool) -> Result<String> {
    let (model, mode, resume, effort) = (model.filter(|s| !s.is_empty()), mode.filter(|s| !s.is_empty()), resume.filter(|s| !s.is_empty()), effort.filter(|s| !s.is_empty()));
    if let Some(m) = mode {
        if !PERMISSION_MODES.contains(&m) {
            bail!("unknown permission mode: {m}");
        }
    }
    if model.is_some_and(|m| !HERMES_MODEL_OK.is_match(m)) {
        bail!("bad model name");
    }
    if resume.is_some_and(|r| !ID80.is_match(r)) {
        bail!("bad session id");
    }
    if let Some(e) = effort {
        if !EFFORT_WORD.is_match(e) {
            bail!("unknown effort: {e}");
        }
    }
    let mut env: Vec<String> = vec![
        format!("MTTY_ACP_AGENT={}", row.key),
        format!("MTTY_TRANSCRIPT_DIR={}", acp_chat_dir(cfg, row).display()),
        format!("MTTY_AGY_MODELS={}", acp_models_file(cfg, row).display()),
    ];
    if let Some(m) = model {
        env.push(format!("MTTY_AGY_MODEL='{m}'"));
    }
    if mode == Some("bypassPermissions") {
        env.push("MTTY_AGY_MODE=bypass".into());
    } else if let Some(m) = mode.filter(|m| *m != "manual") {
        env.push(format!("MTTY_AGY_MODE={m}"));
    }
    if let Some(e) = effort.filter(|e| *e != "default") {
        env.push(format!("MTTY_AGY_EFFORT={e}"));
    }
    if let Some(r) = resume {
        env.push(format!("MTTY_AGY_RESUME={r}"));
        if replay {
            env.push("MTTY_AGY_REPLAY=1".into());
        }
    }
    // An agent with its own store: the bridge writes only its notes. mttyd reads the store.
    if row.store != "bridge" {
        env.push("MTTY_AGY_NOTES_ONLY=1".into());
    }
    // The MCP servers of mtty (the same file as for Claude Code).
    if !claude::tools_mcp(cfg).is_empty() {
        env.push(format!("MTTY_AGY_MCP={}", claude::tools_mcp_file(cfg).display()));
    }
    let f = "\"$MTTY_STATUS\"";
    // codex-acp: a Codex from before mtty brought codex-acp gets it now.
    let setup = match row.npm {
        Some((pkg, main)) => format!(
            "{{ [ -f \"{}\" ] || PATH=\"{NODE_DIR}/node/bin:$PATH\" npm install -g --omit=optional {CODEX_ACP_PKG} >/dev/null 2>{f}.err; }} && ",
            npm_root(cfg).join(pkg).join(main).display()
        ),
        None => String::new(),
    };
    // The folder is trusted by the user when the chat starts: ACP has no trust question.
    Ok(format!(
        "{}rm -f {f}.in {f}.stream && mkfifo {f}.in && {setup}PATH=\"$HOME/.local/bin:$PATH:{NODE_DIR}/node/bin\" {} {} <> {f}.in > {f}.stream 2> {f}.err",
        keep_prev(f),
        env.join(" "),
        bridge_program()
    ))
}

/// The scripts that mttyd writes into the config folder: they are the commands of the harness table.
pub fn write_scripts(cfg: &Config) {
    let c = conf(cfg);
    let _ = std::fs::create_dir_all(c);
    let w = |name: &str, text: &str| {
        if let Err(e) = std::fs::write(c.join(name), text) {
            eprintln!("script {name}: {e}");
        }
    };
    w("pi-install.sh", scripts::PI_INSTALL_SCRIPT);
    w("omp.sh", &scripts::omp_script(c));
    w("pimono.sh", &scripts::pimono_script(c));
    w("agy.sh", scripts::AGY_SCRIPT);
    w("opencode.sh", &scripts::opencode_script());
    w("codex.sh", scripts::CODEX_SCRIPT);
}

/// The effort levels the app can pick for Claude models.
#[allow(dead_code)]
pub fn claude_efforts() -> &'static [&'static str] {
    &EFFORTS
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cfg(name: &str) -> Config {
        let home = std::env::temp_dir().join(format!("mtty-cmd-{}-{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        let conf = home.join(".config").join("mtty");
        std::fs::create_dir_all(&conf).unwrap();
        Config { status: home.join(".cache/mtty/status"), ptyhost_sock: conf.join("ptyhost.sock"), home, conf, port: 1, dir: PathBuf::from("/opt/mtty/mttyd"), token: "t".into() }
    }
    fn o() -> Opts {
        Opts::default()
    }

    #[test]
    fn every_known_agent_has_an_adapter_and_a_command() {
        let c = cfg("adapters");
        assert_eq!(adapter_of(&c, "shell"), Adapter::Shell);
        assert_eq!(adapter_of(&c, "pi"), Adapter::Pi);
        assert_eq!(adapter_of(&c, "pimono"), Adapter::PiMono);
        assert_eq!(adapter_of(&c, "openrouter"), Adapter::OpenRouter);
        assert_eq!(adapter_of(&c, "claude"), Adapter::Claude);
        assert_eq!(adapter_of(&c, "unknown"), Adapter::Custom);
        for r in super::super::table::acp_agents() {
            assert_eq!(adapter_of(&c, r.key), Adapter::Acp(r.key));
        }
        // Claude Code accounts are known by their command.
        std::fs::write(c.conf.join("harness.json"), r#"{"work":"CLAUDE_CONFIG_DIR=/w claude","omp2":"sh omp.sh"}"#).unwrap();
        assert_eq!(adapter_of(&c, "work"), Adapter::Claude);
        assert_eq!(adapter_of(&c, "omp2"), Adapter::CustomPi);
        assert!(command(&c, "omp2", &Opts { resume: Some("abc".into()), ..o() }).unwrap_err().to_string().contains("cannot resume"));
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn the_shell_and_custom_harnesses_run_as_written() {
        let c = cfg("shell");
        let s = command(&c, "shell", &o()).unwrap();
        assert!(s.contains("integration.fish") && s.contains("command -v fish"), "{s}");
        let b = command(&c, "shell", &Opts { shell: Some("bash".into()), ..o() }).unwrap();
        assert!(b.contains("bash --rcfile '/opt/mtty/mttyd/shell/bashrc'"));
        std::fs::write(c.conf.join("harness.json"), r#"{"shell":"zsh -l","mine":"my-agent --x"}"#).unwrap();
        assert_eq!(command(&c, "shell", &o()).unwrap(), "zsh -l");
        assert_eq!(command(&c, "mine", &o()).unwrap(), "my-agent --x");
        assert_eq!(command(&c, "mine", &Opts { resume: Some("x".into()), ..o() }).unwrap_err().to_string(), "This harness cannot resume a chat yet");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn pi_commands_pass_model_effort_and_resume() {
        let c = cfg("pi");
        let p = command(&c, "pi", &Opts { model: Some("deepseek/chat".into()), effort: Some("high".into()), resume: Some("x.jsonl".into()), ..o() }).unwrap();
        assert!(p.starts_with("sh ") && p.contains("omp.sh --allow-home --model deepseek/chat --thinking high --session-dir \"$MTTY_STATUS.pi\" -c"), "{p}");
        let m = command(&c, "pimono", &Opts { model: Some("a/b".into()), ..o() }).unwrap();
        assert!(m.contains("pimono.sh --model a/b") && !m.contains("--allow-home"), "{m}");
        assert!(command(&c, "pi", &o()).unwrap().contains("omp.sh --allow-home --session-dir"));
        let h = command(&c, "pi", &Opts { headless: true, model: Some("a/b".into()), effort: Some("low".into()), resume: Some("r".into()), ..o() }).unwrap();
        assert!(h.contains("mkfifo") && h.contains("MTTY_PI_MODEL='a/b'") && h.contains("MTTY_PI_THINKING=low") && h.contains("MTTY_PI_CONTINUE=1"), "{h}");
        assert!(h.contains("node /opt/mtty/mttyd/pi-rpc-bridge.mjs <>"), "{h}");
        assert_eq!(command(&c, "pi", &Opts { effort: Some("max".into()), model: Some("a/b".into()), ..o() }).unwrap_err().to_string(), "unknown effort: max");
        assert_eq!(command(&c, "pi", &Opts { model: Some("a b".into()), ..o() }).unwrap_err().to_string(), "bad model name");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn opencode_writes_one_config_for_each_model_and_effort() {
        let c = cfg("oc");
        let plain = command(&c, "opencode", &o()).unwrap();
        assert!(plain.ends_with("opencode.sh") && plain.starts_with("sh "));
        let a = command(&c, "opencode", &Opts { model: Some("opencode/big".into()), effort: Some("high".into()), resume: Some("ses_abc".into()), ..o() }).unwrap();
        assert!(a.starts_with("OPENCODE_CONFIG=") && a.ends_with("opencode.sh --session ses_abc"), "{a}");
        let file = a.split(' ').next().unwrap().trim_start_matches("OPENCODE_CONFIG=");
        let j: Value = serde_json::from_str(&std::fs::read_to_string(file).unwrap()).unwrap();
        assert_eq!(j["provider"]["opencode"]["models"]["big"]["options"]["reasoningEffort"], json!("high"));
        let cl = command(&c, "opencode", &Opts { model: Some("p/claude-x".into()), effort: Some("low".into()), ..o() }).unwrap();
        let file = cl.split(' ').next().unwrap().trim_start_matches("OPENCODE_CONFIG=");
        let j: Value = serde_json::from_str(&std::fs::read_to_string(file).unwrap()).unwrap();
        assert_eq!(j["provider"]["p"]["models"]["claude-x"]["options"]["thinking"]["budgetTokens"], json!(2000));
        assert_ne!(a.split(' ').next(), cl.split(' ').next(), "one file for each config");
        assert_eq!(command(&c, "opencode", &Opts { resume: Some("bad".into()), ..o() }).unwrap_err().to_string(), "bad session id");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn codex_runs_its_own_models_only_and_bypass_sets_the_approval() {
        let c = cfg("codex");
        let id = "11111111-2222-3333-4444-555555555555";
        assert!(command(&c, "codex", &o()).unwrap().ends_with("codex.sh"));
        assert_eq!(command(&c, "codex", &Opts { model: Some("gpt-x".into()), ..o() }).unwrap_err().to_string(), "Codex runs its own models only");
        std::fs::create_dir_all(c.home.join(".codex")).unwrap();
        std::fs::write(c.home.join(".codex/models_cache.json"), json!({ "models": [{ "slug": "gpt-x", "visibility": "list", "display_name": "GPT X", "supported_reasoning_levels": [{ "effort": "low" }, { "effort": "odd" }] }, { "slug": "hid", "visibility": "hide" }] }).to_string()).unwrap();
        let full = command(&c, "codex", &Opts { model: Some("gpt-x".into()), effort: Some("high".into()), mode: Some("bypassPermissions".into()), resume: Some(id.into()), ..o() }).unwrap();
        assert!(full.starts_with("MTTY_CODEX_APPROVAL=never sh ") && full.ends_with(&format!("codex.sh resume -c 'model_reasoning_effort=\"high\"' -m gpt-x {id}")), "{full}");
        assert_eq!(codex_own_models(&c).len(), 1);
        assert_eq!(codex_own_models(&c)[0]["efforts"], json!(["low"]));
        assert_eq!(command(&c, "codex", &Opts { resume: Some("nope".into()), ..o() }).unwrap_err().to_string(), "bad session id");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn the_other_terminals_and_the_acp_chat_only_windows() {
        let c = cfg("acp");
        assert_eq!(command(&c, "hermes", &o()).unwrap(), "hermes");
        assert_eq!(command(&c, "hermes", &Opts { resume: Some("20260101_abc".into()), ..o() }).unwrap(), "hermes chat -r 20260101_abc");
        assert_eq!(command(&c, "hermes", &Opts { model: Some("prov:mod[1m]".into()), ..o() }).unwrap(), "hermes chat -m 'mod[1m]' --provider 'prov'");
        assert_eq!(command(&c, "hermes", &Opts { model: Some("mod".into()), ..o() }).unwrap(), "hermes chat -m 'mod'");
        assert_eq!(command(&c, "cursor", &o()).unwrap(), "cursor-agent");
        assert_eq!(command(&c, "grok", &Opts { resume: Some("abc".into()), ..o() }).unwrap_err().to_string(), "Grok resumes a chat only in chat only mode");
        assert!(command(&c, "antigravity", &o()).unwrap().contains("agy.sh"));
        let h = command(&c, "grok", &Opts { headless: true, model: Some("grok-4".into()), mode: Some("bypassPermissions".into()), effort: Some("high".into()), resume: Some("sess-1".into()), replay: true, ..o() }).unwrap();
        for part in ["MTTY_ACP_AGENT=grok", "grok-chat", "grok-models.json", "MTTY_AGY_MODEL='grok-4'", "MTTY_AGY_MODE=bypass", "MTTY_AGY_EFFORT=high", "MTTY_AGY_RESUME=sess-1", "MTTY_AGY_REPLAY=1", "mkfifo \"$MTTY_STATUS\".in", " acp-bridge <> \"$MTTY_STATUS\".in"] {
            assert!(h.contains(part), "{part} in {h}");
        }
        assert!(!h.contains("NOTES_ONLY") && !h.contains("node "), "{h}");
        let codex = command(&c, "codex", &Opts { headless: true, ..o() }).unwrap();
        assert!(codex.contains("MTTY_AGY_NOTES_ONLY=1") && codex.contains("npm install -g --omit=optional @agentclientprotocol/codex-acp"), "{codex}");
        assert!(command(&c, "deepseek", &Opts { headless: true, mode: Some("plan".into()), ..o() }).unwrap().contains("MTTY_AGY_MODE=plan"));
        assert_eq!(command(&c, "cursor", &Opts { headless: true, resume: Some("a b".into()), ..o() }).unwrap_err().to_string(), "bad session id");
        assert_eq!(command(&c, "cursor", &Opts { headless: true, effort: Some("Hi".into()), ..o() }).unwrap_err().to_string(), "unknown effort: Hi");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn the_scripts_are_written_where_the_table_points() {
        let c = cfg("scripts");
        write_scripts(&c);
        for n in ["omp.sh", "pimono.sh", "agy.sh", "opencode.sh", "codex.sh", "pi-install.sh"] {
            assert!(c.conf.join(n).exists(), "{n}");
        }
        assert!(harness::command_of(&c.conf, "codex").unwrap().ends_with("codex.sh"));
        let _ = std::fs::remove_dir_all(&c.home);
    }
}
