//! The feature table of each kind of agent (port of agents.js). Pure data, no I/O.
//! Each part is a value that says how mttyd does it for that agent, or "unsupported" with a reason. A part that differs
//! between the terminal (TUI) and chat only is a pair. A terminal window is a plain terminal: its chat parts are
//! unsupported. There is no default: a kind names every part (the tests check it).

use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::OnceLock;

/// The parts of an adapter, in the order of the table.
pub const PARTS: [&str; 12] = ["terminal", "chat", "conversation", "live", "subagents", "attach", "stop", "setModel", "setEffort", "slash", "history", "resume"];

/// The value of one part.
#[derive(Clone, Debug, PartialEq)]
pub enum Val {
    /// `true`: the agent has the part, with no named way.
    On,
    /// A named way ("claude", "stream", "Escape" ...).
    Is(String),
    /// The agent has no such part; the text says why (it is the error text of a request for it).
    No(String),
    /// A part that differs between the terminal and chat only.
    Both(Box<Val>, Box<Val>),
}

impl Val {
    pub fn is_unsupported(&self) -> bool {
        matches!(self, Val::No(_))
    }
}

fn is(s: &str) -> Val {
    Val::Is(s.to_string())
}
fn no(s: &str) -> Val {
    Val::No(s.to_string())
}
fn both(t: Val, c: Val) -> Val {
    Val::Both(Box::new(t), Box::new(c))
}

const NO_CHAT: &str = "This agent has no chat-only mode";
const NO_TUI: &str = "DeepSeek Harness has no terminal";
// A terminal window is a plain terminal: mttyd reads no chat from it and drives no screen of it.
const TUI_PLAIN: &str = "A terminal window shows only its terminal: use the agent in it";
const TUI_MODEL: &str = "Change the model in the terminal of the agent";
const TUI_EFFORT: &str = "Change the effort in the terminal of the agent";

/// The parts of one kind, by name.
#[derive(Clone, Debug)]
pub struct Parts(Vec<(&'static str, Val)>);

impl Parts {
    pub fn get(&self, part: &str) -> Option<&Val> {
        self.0.iter().find(|(k, _)| *k == part).map(|(_, v)| v)
    }
    pub fn keys(&self) -> Vec<&'static str> {
        self.0.iter().map(|(k, _)| *k).collect()
    }
}

/// One row of the ACP agents (acp-bridge): how mttyd starts the program and where it reads the chat.
/// - program, args: the ACP server. npm: a package in the npm prefix ~/.local whose main file runs through node (codex-acp).
/// - script: a script of mttyd in ~/.config/mtty that runs the program (agy.sh: the Google key of mtty).
/// - path: folders that go before PATH. env_files: the key files of mtty (~/.config/mtty/<name>.env) that the command loads.
/// - env: more variables for the agent.
/// - store: where mttyd reads the chat. "bridge": the transcript of the bridge. Any other value names the store of the agent.
/// - slug: the name of the folder of the bridge transcripts and of the model list file.
/// - auth: "acp" (the agent signs in over ACP `authenticate`) or "key" (a key in an env file).
/// - models: "bridge" (the list that the bridge saved at the last start), "codex" or "opencode" (the own list).
/// - list: History asks the agent for its sessions (session/list). steer: a prompt during a turn goes in at once.
/// - mode_alias: an app permission mode as the mode id of the agent. plan_option: the configOptions category of plan mode.
/// - sign_in: the error text of a chat that did not start for want of a sign-in.
#[derive(Clone, Debug, Default)]
pub struct AcpRow {
    pub id: &'static str,
    pub name: &'static str,
    pub slug: &'static str,
    pub program: &'static str,
    pub args: &'static [&'static str],
    pub npm: Option<(&'static str, &'static str)>,
    pub script: Option<&'static str>,
    pub env_files: &'static [&'static str],
    pub path: &'static [&'static str],
    pub env: &'static [(&'static str, &'static str)],
    pub store: &'static str,
    pub auth: &'static str,
    pub models: &'static str,
    pub list: bool,
    pub steer: bool,
    pub mode_alias: &'static [(&'static str, &'static str)],
    pub plan_option: Option<&'static str>,
    pub sign_in: Option<&'static str>,
}

/// The ACP agents of chat only, in the order of the Node table.
pub fn acp_agents() -> &'static [AcpRow] {
    static ROWS: OnceLock<Vec<AcpRow>> = OnceLock::new();
    ROWS.get_or_init(|| {
        vec![
            // agy.sh (written by mttyd) runs agy with the Google key of mtty; MTTY_AGY_TRUST: the folder of the chat is trusted.
            AcpRow { id: "antigravity", name: "Antigravity", slug: "agy", program: "agy", args: &["acp"], script: Some("agy.sh"), env_files: &["omp", "opencode"], env: &[("MTTY_AGY_TRUST", "1")], store: "bridge", auth: "acp", models: "bridge", steer: true, ..Default::default() },
            AcpRow { id: "hermes", name: "Hermes", slug: "hermes", program: "hermes", args: &["acp"], env_files: &["omp", "opencode"], store: "hermes", auth: "acp", models: "bridge", ..Default::default() },
            AcpRow { id: "cursor", name: "Cursor", slug: "cursor", program: "cursor-agent", args: &["acp"], env_files: &["omp", "opencode"], store: "bridge", auth: "acp", models: "bridge", list: true, ..Default::default() },
            AcpRow { id: "grok", name: "Grok", slug: "grok", program: "grok", args: &["agent", "stdio"], env_files: &["omp", "opencode"], store: "bridge", auth: "acp", models: "bridge", list: true, ..Default::default() },
            // bwrap and Landlock cannot run under fastroot: the dsh sandbox refuses every command. Full access runs them, and
            // dsh then asks no permission.
            AcpRow { id: "deepseek", name: "DeepSeek", slug: "deepseek", program: "dsh", args: &["--profile", "acp"], env_files: &["omp", "opencode"], env: &[("DSH_PERMISSION_MODE", "danger-full-access")], store: "bridge", auth: "key", models: "bridge", list: true,
                sign_in: Some("DeepSeek Harness has no key. Put DEEPSEEK_API_KEY in ~/.dsh/.env, or a provider in ~/.dsh/cordis.patch.yml."), ..Default::default() },
            AcpRow { id: "opencode", name: "OpenCode", slug: "opencode", program: "opencode", args: &["acp"], path: &["$HOME/.opencode/bin"], env_files: &["opencode"], store: "opencode", auth: "acp", models: "opencode", mode_alias: &[("default", "build"), ("manual", "build")], ..Default::default() },
            // codex-acp (npm @agentclientprotocol/codex-acp) runs `codex app-server` of CODEX_PATH: the Codex of Settings, Agents.
            // The Codex sandbox (bubblewrap) does not run under fastroot, so the session starts in full access.
            AcpRow { id: "codex", name: "Codex", slug: "codex", program: "codex-acp", npm: Some(("@agentclientprotocol/codex-acp", "dist/index.js")), args: &[],
                env: &[("INITIAL_AGENT_MODE", "agent-full-access"), ("CODEX_PATH", "$HOME/.local/bin/codex")], store: "codex", auth: "acp", models: "codex", plan_option: Some("collaboration_mode"), ..Default::default() },
        ]
    })
}

pub fn acp_agent(id: &str) -> Option<&'static AcpRow> {
    acp_agents().iter().find(|r| r.id == id)
}

/// The row as the JSON object that the bridge reads (field names as in acp-bridge.mjs).
#[allow(dead_code)]
pub fn acp_row_json(r: &AcpRow) -> Value {
    let mut v = json!({
        "name": r.name, "slug": r.slug, "program": r.program, "args": r.args, "store": r.store, "auth": r.auth, "models": r.models,
        "envFiles": r.env_files,
    });
    let m = v.as_object_mut().unwrap();
    if let Some((pkg, main)) = r.npm {
        m.insert("npm".into(), json!({ "pkg": pkg, "main": main }));
    }
    if let Some(s) = r.script {
        m.insert("script".into(), json!(s));
    }
    if !r.path.is_empty() {
        m.insert("path".into(), json!(r.path));
    }
    if !r.env.is_empty() {
        m.insert("env".into(), Value::Object(r.env.iter().map(|(k, v)| (k.to_string(), json!(v))).collect()));
    }
    if r.list {
        m.insert("list".into(), json!(true));
    }
    if r.steer {
        m.insert("steer".into(), json!(true));
    }
    if !r.mode_alias.is_empty() {
        m.insert("modeAlias".into(), Value::Object(r.mode_alias.iter().map(|(k, v)| (k.to_string(), json!(v))).collect()));
    }
    if let Some(p) = r.plan_option {
        m.insert("planOption".into(), json!(p));
    }
    if let Some(s) = r.sign_in {
        m.insert("signIn".into(), json!(s));
    }
    v
}

/// The error text of a chat of [kind] that did not start for want of a sign-in.
pub fn acp_sign_in(kind: &str) -> String {
    match acp_agent(kind) {
        Some(r) => r.sign_in.map(str::to_string).unwrap_or_else(|| format!("{} is not signed in. Tap Sign In.", r.name)),
        None => "The agent is not signed in. Tap Sign In.".into(),
    }
}

/// An ACP agent in chat only. Its terminal (if it has one) is a plain TUI.
/// effort: the agent has an ACP thinking level in chat only. subagents: how mttyd reads the subagents of a chat.
/// tui_resume: the terminal resumes a chat of the same store.
fn acp(kind: &str, tui: bool, subagents: Option<&str>, tui_resume: Option<&str>, effort: bool) -> Parts {
    let row = acp_agent(kind).expect("an ACP row");
    let name = row.name;
    let t = |v: Val| if tui { v } else { no(NO_TUI) };
    Parts(vec![
        ("terminal", if tui { Val::On } else { no(NO_TUI) }),
        ("chat", Val::On),
        ("conversation", both(t(no(TUI_PLAIN)), is(row.store))),
        ("live", both(t(no(TUI_PLAIN)), is("stream"))),
        ("subagents", subagents.map(is).unwrap_or_else(|| Val::No(format!("{name} has no subagents that mttyd can read")))),
        ("attach", both(t(is("mention")), is("path"))),
        ("stop", both(t(is("Escape")), is("interrupt"))),
        ("setModel", both(t(no(TUI_MODEL)), is("control"))),
        ("setEffort", if effort { both(t(no(TUI_EFFORT)), is("control")) } else { Val::No(format!("{name} has no effort level")) }),
        ("slash", Val::On),
        ("history", Val::On),
        ("resume", both(
            match tui_resume {
                Some(v) => is(v),
                None if tui => Val::No(format!("{name} resumes a chat only in chat only mode")),
                None => no(NO_TUI),
            },
            is("acp"),
        )),
    ])
}

/// pi and Oh My Pi. Chat only runs `--mode rpc` through pi-rpc-bridge.mjs on the session folder of the window.
fn pi() -> Parts {
    Parts(vec![
        ("terminal", Val::On),
        ("chat", Val::On),
        ("conversation", both(no(TUI_PLAIN), is("pi"))),
        ("live", both(no(TUI_PLAIN), is("stream"))),
        ("subagents", is("pi")),
        ("attach", both(is("mention"), is("path"))),
        ("stop", both(is("Escape"), is("interrupt"))),
        ("setModel", both(no(TUI_MODEL), is("control"))),
        ("setEffort", both(no(TUI_EFFORT), is("control"))),
        ("slash", Val::On),
        ("history", Val::On),
        ("resume", both(is("pi"), is("pi"))),
    ])
}

fn plain(reason: &str) -> Parts {
    Parts(vec![
        ("terminal", Val::On),
        ("chat", no(NO_CHAT)),
        ("conversation", no(reason)),
        ("live", no(reason)),
        ("subagents", no(reason)),
        ("attach", both(is("mention"), no(NO_CHAT))),
        ("stop", no(reason)),
        ("setModel", no(reason)),
        ("setEffort", no(reason)),
        ("slash", no(reason)),
        ("history", no(reason)),
        ("resume", no("This harness cannot resume a chat yet")),
    ])
}

fn claude() -> Parts {
    // Chat only runs the real `claude -p` with stream-json in and out.
    Parts(vec![
        ("terminal", Val::On),
        ("chat", Val::On),
        ("conversation", both(no(TUI_PLAIN), is("claude"))),
        ("live", both(no(TUI_PLAIN), is("stream"))),
        ("subagents", is("claude")),
        ("attach", both(is("paste"), is("base64"))),
        ("stop", both(is("Escape"), is("interrupt"))),
        ("setModel", both(no(TUI_MODEL), is("control"))),
        ("setEffort", both(no(TUI_EFFORT), is("slash"))),
        ("slash", Val::On),
        ("history", Val::On),
        ("resume", both(is("claude"), is("claude"))),
    ])
}

/// The feature table, one entry for each kind.
pub fn agent_parts() -> &'static HashMap<&'static str, Parts> {
    static T: OnceLock<HashMap<&'static str, Parts>> = OnceLock::new();
    T.get_or_init(|| {
        let mut m = HashMap::new();
        m.insert("claude", claude());
        // spawn_agent: the output names the thread of the child, which has its own rollout.
        m.insert("codex", acp("codex", true, Some("codex"), Some("codex"), true));
        m.insert("opencode", acp("opencode", true, Some("opencode"), Some("opencode"), true));
        m.insert("pi", pi());
        m.insert("hermes", acp("hermes", true, Some("hermes"), Some("hermes"), false));
        // agy --conversation resumes an ACP session in the terminal.
        m.insert("antigravity", acp("antigravity", true, Some("agy"), Some("agy"), true));
        m.insert("cursor", acp("cursor", true, None, None, false));
        m.insert("grok", acp("grok", true, None, None, true));
        m.insert("deepseek", acp("deepseek", false, None, None, false));
        m.insert("shell", plain("A shell is not an agent"));
        m.insert("custom", plain("mttyd does not know this harness: it runs as harness.json says"));
        m
    })
}

/// The kinds that are known by their harness name. The others come from the command (Claude Code, pi) or are custom.
pub const NAMED_KINDS: [&str; 8] = ["codex", "opencode", "hermes", "antigravity", "cursor", "grok", "deepseek", "shell"];

/// The value of [part] of [kind] in [mode] ("terminal" or "chat"; none: the part as a whole). Can be unsupported.
/// An unknown kind is "custom". An unknown part is an error.
pub fn part_of(kind: &str, part: &str, mode: Option<&str>) -> Result<Val, String> {
    let t = agent_parts();
    let parts = t.get(kind).unwrap_or(&t["custom"]);
    let Some(v) = parts.get(part) else { return Err(format!("unknown part: {part}")) };
    if let (Some(mode), Val::Both(term, chat)) = (mode, v) {
        return Ok(if mode == "terminal" { (**term).clone() } else { (**chat).clone() });
    }
    Ok(v.clone())
}

/// Like part_of, but the reason of an unsupported part is the error.
pub fn need(kind: &str, part: &str, mode: Option<&str>) -> Result<Val, String> {
    match part_of(kind, part, mode)? {
        Val::No(why) => Err(why),
        v => Ok(v),
    }
}

fn has(kind: &str, part: &str, mode: Option<&str>) -> bool {
    match part_of(kind, part, mode) {
        Ok(Val::No(_)) | Err(_) => false,
        Ok(Val::Both(a, b)) if mode.is_none() => !a.is_unsupported() || !b.is_unsupported(),
        Ok(_) => true,
    }
}

/// The capability booleans of the protocol (`caps` of a session and of an agent). [mode]: "terminal" or "chat" for a
/// running session, none for the agent as a whole.
pub fn caps_of(kind: &str, mode: Option<&str>) -> Value {
    json!({
        "chat": has(kind, "chat", None),
        "terminal": has(kind, "terminal", None),
        "attach": has(kind, "attach", mode),
        "model": has(kind, "setModel", mode),
        "effort": has(kind, "setEffort", mode),
        "subagents": has(kind, "subagents", None),
        "history": has(kind, "history", None),
        "resume": has(kind, "resume", mode),
        "slash": has(kind, "slash", None),
        "stop": has(kind, "stop", mode),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const MODES: [&str; 2] = ["terminal", "chat"];
    const CAPS: [&str; 10] = ["chat", "terminal", "attach", "model", "effort", "subagents", "history", "resume", "slash", "stop"];

    fn values(v: &Val) -> Vec<&Val> {
        match v {
            Val::Both(a, b) => vec![a, b],
            v => vec![v],
        }
    }

    #[test]
    fn every_kind_has_every_part_or_lists_it_as_unsupported_with_a_reason() {
        for kind in NAMED_KINDS.iter().chain(["claude", "pi", "custom"].iter()) {
            assert!(agent_parts().contains_key(kind), "no kind {kind}");
        }
        for (kind, parts) in agent_parts() {
            let mut keys = parts.keys();
            keys.sort();
            let mut want = PARTS.to_vec();
            want.sort();
            assert_eq!(keys, want, "{kind}: the parts");
            for part in PARTS {
                for v in values(parts.get(part).unwrap()) {
                    match v {
                        Val::No(why) => assert!(why.len() > 8, "{kind}.{part}: a reason"),
                        Val::Is(s) => assert!(!s.is_empty(), "{kind}.{part}: a value"),
                        _ => {}
                    }
                }
            }
        }
    }

    #[test]
    fn a_mode_that_the_agent_does_not_have_is_unsupported_in_every_part_of_that_mode() {
        for (kind, parts) in agent_parts() {
            for mode in MODES {
                if !parts.get(mode).unwrap().is_unsupported() {
                    continue;
                }
                for part in PARTS {
                    if part == "terminal" || part == "chat" {
                        continue;
                    }
                    let whole = parts.get(part).unwrap();
                    if matches!(whole, Val::Both(..)) {
                        assert!(part_of(kind, part, Some(mode)).unwrap().is_unsupported(), "{kind}.{part}.{mode}");
                    }
                }
            }
        }
    }

    #[test]
    fn no_claude_code_default_an_unknown_harness_can_do_nothing_but_run_in_its_terminal() {
        let c = caps_of("custom", None);
        assert_eq!(c["terminal"], json!(true));
        for k in CAPS.iter().filter(|k| !["terminal", "attach"].contains(k)) {
            assert_eq!(c[k], json!(false), "{k}");
        }
        assert!(need("custom", "setModel", Some("chat")).unwrap_err().contains("harness"));
        assert!(part_of("nobody", "conversation", Some("terminal")).unwrap().is_unsupported());
    }

    #[test]
    fn caps_are_the_booleans_of_the_protocol_per_session_mode_and_per_agent() {
        for kind in agent_parts().keys() {
            for mode in [None, Some("terminal"), Some("chat")] {
                let c = caps_of(kind, mode);
                let mut keys: Vec<&String> = c.as_object().unwrap().keys().collect();
                keys.sort();
                let mut want: Vec<String> = CAPS.iter().map(|s| s.to_string()).collect();
                want.sort();
                assert_eq!(keys, want.iter().collect::<Vec<_>>());
            }
        }
        assert!(caps_of("claude", Some("chat")).as_object().unwrap().values().all(|v| v == &json!(true)), "chat-only Claude Code can do all");
        assert_eq!(caps_of("deepseek", None)["terminal"], json!(false));
        assert_eq!(caps_of("pi", None)["chat"], json!(true));
        // A terminal window is a plain terminal: no chat, no model or effort control.
        for kind in agent_parts().keys() {
            let conv_t = part_of(kind, "conversation", Some("terminal")).unwrap();
            let conv = part_of(kind, "conversation", None).unwrap();
            assert!(conv_t.is_unsupported() || conv.is_unsupported(), "{kind}: no chat in the terminal");
            assert_eq!(caps_of(kind, Some("terminal"))["model"], json!(false), "{kind}: model in the terminal");
            assert_eq!(caps_of(kind, Some("terminal"))["effort"], json!(false), "{kind}: effort in the terminal");
        }
        assert_eq!(caps_of("opencode", Some("chat"))["effort"], json!(true));
        assert_eq!(caps_of("codex", Some("chat"))["effort"], json!(true));
        assert_eq!(caps_of("hermes", Some("chat"))["effort"], json!(false));
        assert_eq!(caps_of("shell", Some("terminal"))["stop"], json!(false));
    }

    #[test]
    fn acp_agents_one_row_for_each_acp_agent_and_the_store_of_the_row_is_the_store_of_the_table() {
        let mut ids: Vec<&str> = acp_agents().iter().map(|r| r.id).collect();
        ids.sort();
        assert_eq!(ids, ["antigravity", "codex", "cursor", "deepseek", "grok", "hermes", "opencode"]);
        for r in acp_agents() {
            assert_eq!(part_of(r.id, "conversation", Some("chat")).unwrap(), Val::Is(r.store.to_string()), "{}: store", r.id);
            assert!(!r.name.is_empty() && !r.slug.is_empty() && !r.program.is_empty(), "{}: name, slug, program", r.id);
            assert!(["acp", "key"].contains(&r.auth));
            assert!(["bridge", "codex", "opencode"].contains(&r.models));
            let s = acp_sign_in(r.id);
            assert!(s.contains("Sign In") || s.contains("key"), "{s}");
        }
        assert_eq!(acp_agent("codex").unwrap().store, "codex");
        assert_eq!(acp_agent("opencode").unwrap().store, "opencode");
        assert!(acp_agent("antigravity").unwrap().steer);
        assert_eq!(acp_agents().iter().filter(|r| r.steer).count(), 1, "only Antigravity steers a turn");
        let mut slugs: Vec<&str> = acp_agents().iter().map(|r| r.slug).collect();
        slugs.sort();
        slugs.dedup();
        assert_eq!(slugs.len(), acp_agents().len(), "one folder each");
    }
}
