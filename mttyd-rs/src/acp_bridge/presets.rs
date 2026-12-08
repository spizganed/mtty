//! The presets of the ACP agents (ACP_AGENTS of agents.js), the tool name tables of tools.js that the bridge uses, and the
//! command of an agent (`agent_spawn`). Data and pure functions.

use super::jsx::{env_file, shell_words};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::path::Path;

/// One row of ACP_AGENTS: the program of the agent, its arguments and its rules (docs/HARNESSES.md).
pub struct Row {
    pub key: &'static str,
    pub name: &'static str,
    pub slug: &'static str,
    pub program: &'static str,
    pub args: &'static [&'static str],
    /// A script of mttyd in ~/.config/mtty that runs the program (agy.sh).
    pub script: Option<&'static str>,
    /// A package of the npm prefix ~/.local: (package, main file).
    pub npm: Option<(&'static str, &'static str)>,
    /// Folders that go before PATH ($HOME allowed).
    pub path: &'static [&'static str],
    /// The key files of mtty (~/.config/mtty/<name>.env).
    pub env_files: &'static [&'static str],
    pub env: &'static [(&'static str, &'static str)],
    /// Where mttyd reads the chat: "bridge" or the store of the agent.
    pub store: &'static str,
    pub auth: &'static str,
    pub models: &'static str,
    pub list: bool,
    pub steer: bool,
    pub mode_alias: &'static [(&'static str, &'static str)],
    pub plan_option: Option<&'static str>,
    pub sign_in: Option<&'static str>,
}

const BASE: Row = Row {
    key: "", name: "", slug: "", program: "", args: &[], script: None, npm: None, path: &[], env_files: &["omp", "opencode"], env: &[],
    store: "bridge", auth: "acp", models: "bridge", list: false, steer: false, mode_alias: &[], plan_option: None, sign_in: None,
};

/// The ACP agents of chat only, in the order of agents.js.
pub static ACP_AGENTS: &[Row] = &[
    // agy.sh (written by mttyd) runs agy with the Google key of mtty; MTTY_AGY_TRUST: the folder of the chat is trusted.
    Row { key: "antigravity", name: "Antigravity", slug: "agy", program: "agy", args: &["acp"], script: Some("agy.sh"), env: &[("MTTY_AGY_TRUST", "1")], steer: true, ..BASE },
    Row { key: "hermes", name: "Hermes", slug: "hermes", program: "hermes", args: &["acp"], store: "hermes", ..BASE },
    Row { key: "cursor", name: "Cursor", slug: "cursor", program: "cursor-agent", args: &["acp"], list: true, ..BASE },
    Row { key: "grok", name: "Grok", slug: "grok", program: "grok", args: &["agent", "stdio"], list: true, ..BASE },
    // bwrap and Landlock cannot run under fastroot: the dsh sandbox refuses every command. Full access runs them.
    Row { key: "deepseek", name: "DeepSeek", slug: "deepseek", program: "dsh", args: &["--profile", "acp"], env: &[("DSH_PERMISSION_MODE", "danger-full-access")], auth: "key", list: true,
        sign_in: Some("DeepSeek Harness has no key. Put DEEPSEEK_API_KEY in ~/.dsh/.env, or a provider in ~/.dsh/cordis.patch.yml."), ..BASE },
    Row { key: "opencode", name: "OpenCode", slug: "opencode", program: "opencode", args: &["acp"], path: &["$HOME/.opencode/bin"], env_files: &["opencode"], store: "opencode", models: "opencode",
        mode_alias: &[("default", "build"), ("manual", "build")], ..BASE },
    // codex-acp runs `codex app-server` of CODEX_PATH. The Codex sandbox does not run under fastroot: full access.
    Row { key: "codex", name: "Codex", slug: "codex", program: "codex-acp", npm: Some(("@agentclientprotocol/codex-acp", "dist/index.js")), env_files: &[],
        env: &[("INITIAL_AGENT_MODE", "agent-full-access"), ("CODEX_PATH", "$HOME/.local/bin/codex")], store: "codex", models: "codex", plan_option: Some("collaboration_mode"), ..BASE },
];

/// The row of `kind`, or None.
pub fn row_of(kind: &str) -> Option<&'static Row> {
    ACP_AGENTS.iter().find(|r| r.key == kind)
}

/// The row of `kind`; an unknown kind is Antigravity.
pub fn row_or_default(kind: &str) -> &'static Row {
    row_of(kind).unwrap_or(&ACP_AGENTS[0])
}

/// The error text of a chat of `kind` that did not start for want of a sign-in.
pub fn acp_sign_in(kind: &str) -> String {
    match row_of(kind) {
        Some(r) => r.sign_in.map(str::to_string).unwrap_or_else(|| format!("{} is not signed in. Tap Sign In.", r.name)),
        None => "The agent is not signed in. Tap Sign In.".into(),
    }
}

/// The slash commands of a chat-only window: the bridge answers them.
pub const SLASH: &[(&str, &str)] = &[
    ("model", "Show or change the model"), ("new", "Start a new conversation"), ("status", "Show the model and the folder"),
    ("add-dir", "Let the agent use one more folder"), ("help", "Show the commands"),
];

// The tool names of each agent are the table of the chat module (tools.js): one copy.
pub use crate::chat::tools::{known_tool, tool_name};

fn span_text(s: f64) -> String {
    if s < 60.0 {
        format!("{} s", super::jsx::fmt_num(s))
    } else {
        // Round to whole minutes first: 7190 s is 2 h 00 min, not 1 h 60 min.
        let mins = (s / 60.0).round().max(0.0) as i64;
        if mins < 60 { format!("{} min", super::jsx::fmt_num(mins as f64)) } else { format!("{} h {:02} min", mins / 60, mins % 60) }
    }
}

/// The CronCreate input of an Antigravity `schedule` call.
pub fn agy_schedule_input(raw: &Value, at: f64) -> Value {
    use super::jsx::{jnum0, jstr, truthy};
    let prompt = if truthy(&raw["Prompt"]) { jstr(&raw["Prompt"]) } else { String::new() };
    if truthy(&raw["CronExpression"]) {
        return json!({ "prompt": prompt, "cron": jstr(&raw["CronExpression"]), "recurring": true });
    }
    let s = jnum0(&raw["DurationSeconds"]).max(0.0);
    let next = if at != 0.0 { at + s * 1000.0 } else { 0.0 };
    let mut o = json!({ "prompt": prompt, "recurring": false, "after": span_text(s) });
    if next != 0.0 { o["next"] = Value::String(super::jsx::fmt_num(next)); }
    o
}

/// The script that an agent runs as $BROWSER or xdg-open: it adds the link to the file of $MTTY_AUTH_URL_FILE.
pub const OPENER_SCRIPT: &str = "#!/bin/sh\nprintf '%s\\n' \"$1\" >> \"$MTTY_AUTH_URL_FILE\"\n";

/// The program, the arguments and the env of an ACP agent.
pub struct Spawn {
    pub command: String,
    pub args: Vec<String>,
    pub env: Vec<(String, String)>,
}

/// File access of `agent_spawn`, replaceable in tests.
pub struct SpawnIo<'a> {
    pub exists: &'a dyn Fn(&Path) -> bool,
    pub read: &'a dyn Fn(&Path) -> Option<String>,
    pub node: String,
}

impl SpawnIo<'static> {
    /// The real file system and the `node` of PATH.
    pub fn real() -> SpawnIo<'static> {
        SpawnIo { exists: &|p| p.exists(), read: &|p| std::fs::read_to_string(p).ok(), node: "node".into() }
    }
}

/// The program, the arguments and the env of the ACP agent `kind` (an unknown kind is Antigravity). MTTY_AGY_COMMAND and
/// MTTY_AGY_ARGS of `env` override the row. A script of mttyd (agy.sh) runs through sh when it exists. A program from npm
/// (codex-acp) runs as `node <main file>` from the npm prefix ~/.local, so no PATH lookup and no npx. A program that ends in
/// .js or .mjs runs through node. The key files of the row and the env of the row come on top of `env`; $HOME in a value of
/// the row is the home folder. Err: MTTY_AGY_ARGS has an open quote.
pub fn agent_spawn(kind: &str, env: &HashMap<String, String>, io: &SpawnIo) -> Result<Spawn, String> {
    let row = row_or_default(kind);
    let home = env.get("HOME").filter(|h| !h.is_empty()).cloned().unwrap_or_else(|| "/root".into());
    let conf = Path::new(&home).join(".config").join("mtty");
    let expand = |v: &str| expand_home(v, &home);
    let script = row.script.map(|s| conf.join(s)).filter(|p| (io.exists)(p));
    let npm_main = row.npm.map(|(pkg, main)| Path::new(&home).join(".local").join("lib").join("node_modules").join(pkg).join(main));
    let own_command = env.get("MTTY_AGY_COMMAND").filter(|c| !c.is_empty()).cloned();
    let mut command = own_command.clone().unwrap_or_else(|| {
        if script.is_some() { "sh".into() } else if let Some(m) = npm_main.as_ref().filter(|m| (io.exists)(m)) { m.to_string_lossy().into_owned() } else { row.program.into() }
    });
    let mut args: Vec<String> = match env.get("MTTY_AGY_ARGS") {
        Some(a) => shell_words(a)?,
        None => script.iter().filter(|_| own_command.is_none()).map(|s| s.to_string_lossy().into_owned()).chain(row.args.iter().map(|a| a.to_string())).collect(),
    };
    if command.ends_with(".js") || command.ends_with(".mjs") {
        args.insert(0, command);
        command = io.node.clone();
    }
    let mut out: Vec<(String, String)> = Vec::new();
    let mut set = |k: String, v: String| match out.iter_mut().find(|(x, _)| *x == k) {
        Some(e) => e.1 = v,
        None => out.push((k, v)),
    };
    let mut base: Vec<(&String, &String)> = env.iter().collect();
    base.sort();
    for (k, v) in base { set(k.clone(), v.clone()); }
    for f in row.env_files {
        if let Some(t) = (io.read)(&conf.join(format!("{f}.env"))) {
            for (k, v) in env_file(&t) { set(k, v); }
        }
    }
    for (k, v) in row.env { set((*k).into(), expand(v)); }
    let path: Vec<String> = row.path.iter().map(|p| expand(p)).chain([format!("{home}/.local/bin"), env.get("PATH").cloned().unwrap_or_default()]).filter(|p| !p.is_empty()).collect();
    set("PATH".into(), path.join(":"));
    Ok(Spawn { command, args, env: out })
}

/// `v` with each `$HOME` (not followed by a word character) replaced by the home folder.
fn expand_home(v: &str, home: &str) -> String {
    let mut out = String::new();
    let mut rest = v;
    while let Some(i) = rest.find("$HOME") {
        out.push_str(&rest[..i]);
        let after = &rest[i + 5..];
        if after.chars().next().is_some_and(|c| c.is_ascii_alphanumeric() || c == '_') { out.push_str("$HOME"); } else { out.push_str(home); }
        rest = after;
    }
    out.push_str(rest);
    out
}

#[cfg(test)]
mod tests {
    use super::span_text;

    #[test]
    fn a_span_rounds_to_whole_minutes_before_it_splits_hours() {
        assert_eq!(span_text(7190.0), "2 h 00 min");
        assert_eq!(span_text(3590.0), "1 h 00 min");
        assert_eq!(span_text(5400.0), "1 h 30 min");
        assert_eq!(span_text(600.0), "10 min");
        assert_eq!(span_text(30.0), "30 s");
    }
}
