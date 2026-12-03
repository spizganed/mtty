//! The kind of a harness and the parts of its feature table that the chat needs (agents.js, harness.js). The agents module
//! owns the full table; the chat keeps this small copy so it reads no private state of another module.

use crate::util::read_json;
use serde_json::Value;
use std::path::{Path, PathBuf};

/// The built-in commands of the harnesses (HARNESS of server.js).
fn built_in(name: &str) -> Option<&'static str> {
    Some(match name {
        "claude" => "claude",
        "openrouter" => "CLAUDE_CONFIG_DIR=$HOME/.claude-or claude",
        "shell" => "shell",
        "hermes" => "hermes",
        "cursor" => "cursor-agent",
        "grok" => "grok",
        "deepseek" => "dsh",
        "antigravity" => "sh \"$HOME/.config/mtty/agy.sh\"",
        "opencode" => "opencode",
        "codex" => "codex",
        "pi" => "sh \"$HOME/.config/mtty/omp.sh\"",
        "pimono" => "sh \"$HOME/.config/mtty/pimono.sh\"",
        _ => return None,
    })
}

/// The command of harness `name`: harness.json wins, then a Claude Code account, then the built-in one. "" when unknown.
pub fn command(conf: &Path, name: &str) -> String {
    if let Some(c) = read_json(&conf.join("harness.json")).get(name).and_then(Value::as_str) {
        return c.to_string();
    }
    if let Some(id) = name.strip_prefix("claude_") {
        if let Some(a) = read_json(&conf.join("claude-accounts.json")).get("accounts").and_then(Value::as_array) {
            if let Some(x) = a.iter().find(|x| x.get("id").and_then(Value::as_str) == Some(id)) {
                return format!("CLAUDE_CONFIG_DIR={} claude", x.get("dir").and_then(Value::as_str).unwrap_or(""));
            }
        }
    }
    built_in(name).unwrap_or("").to_string()
}

fn has_word(cmd: &str, w: &str) -> bool {
    cmd.match_indices(w).any(|(i, _)| {
        let b = cmd.as_bytes();
        let word = |c: u8| c.is_ascii_alphanumeric() || c == b'_';
        (i == 0 || !word(b[i - 1])) && b.get(i + w.len()).is_none_or(|c| !word(*c))
    })
}

pub fn is_claude(conf: &Path, name: &str) -> bool {
    has_word(&command(conf, name), "claude")
}

pub fn is_pi(conf: &Path, name: &str) -> bool {
    let c = command(conf, name);
    has_word(&c, "omp.sh") || has_word(&c, "pimono.sh") || c.contains("/omp.sh") || c.contains("/pimono.sh")
}

const NAMED_KINDS: &[&str] = &["codex", "opencode", "hermes", "antigravity", "cursor", "grok", "deepseek", "shell"];

/// The kind of a harness: a key of the feature table. A name that mttyd does not know is "custom", never Claude Code.
pub fn kind_of(conf: &Path, name: &str) -> String {
    if NAMED_KINDS.contains(&name) {
        name.into()
    } else if is_claude(conf, name) {
        "claude".into()
    } else if is_pi(conf, name) {
        "pi".into()
    } else {
        "custom".into()
    }
}

pub fn is_acp(kind: &str) -> bool {
    matches!(kind, "antigravity" | "hermes" | "cursor" | "grok" | "deepseek" | "opencode" | "codex")
}

/// Chat only (headless): Claude Code runs `claude -p`, pi and Oh My Pi run pi-rpc-bridge.mjs, the others acp-bridge.mjs.
pub fn headless_capable(conf: &Path, name: &str) -> bool {
    let k = kind_of(conf, name);
    k == "claude" || k == "pi" || is_acp(&k)
}

/// An ACP agent that steers: a prompt during a turn goes in at once, else the bridge queues it.
pub fn steers(kind: &str) -> bool {
    kind == "antigravity"
}

/// The display name of an agent kind.
pub fn agent_name(kind: &str) -> Option<&'static str> {
    Some(match kind {
        "claude" => "Claude Code",
        "codex" => "Codex",
        "opencode" => "OpenCode",
        "pi" => "Oh My Pi",
        "pimono" => "pi",
        "hermes" => "Hermes",
        "antigravity" => "Antigravity",
        "cursor" => "Cursor",
        "grok" => "Grok",
        "deepseek" => "DeepSeek",
        _ => return None,
    })
}

/// The slug of the transcript folder of an ACP bridge.
fn acp_slug(kind: &str) -> Option<&'static str> {
    Some(match kind {
        "antigravity" => "agy",
        "hermes" => "hermes",
        "cursor" => "cursor",
        "grok" => "grok",
        "deepseek" => "deepseek",
        "opencode" => "opencode",
        "codex" => "codex",
        _ => return None,
    })
}

/// Where the chat of a chat-only window lives (the `conversation` part in chat mode): "claude" (the transcript of
/// `claude -p`), "bridge" (the transcript of the bridge), or the store of the agent ("codex", "opencode", "hermes", "pi").
pub fn conversation(kind: &str) -> Option<&'static str> {
    Some(match kind {
        "claude" => "claude",
        "pi" => "pi",
        "antigravity" | "cursor" | "grok" | "deepseek" => "bridge",
        "hermes" => "hermes",
        "opencode" => "opencode",
        "codex" => "codex",
        _ => return None,
    })
}

/// How a chat-only window takes an image: "base64" (claude -p) or "path" (the bridges).
pub fn attach_chat(kind: &str) -> Option<&'static str> {
    match kind {
        "claude" => Some("base64"),
        "pi" => Some("path"),
        k if is_acp(k) => Some("path"),
        _ => None,
    }
}

/// How a chat-only window changes its effort: "control" (a control request), "slash" (`/effort` as a message), or the
/// reason that it cannot.
pub fn set_effort(kind: &str, chat: bool) -> Result<&'static str, String> {
    let name = agent_name(kind).unwrap_or("This agent");
    if !chat {
        return Err(match kind {
            "claude" | "pi" | "codex" | "opencode" | "antigravity" | "grok" => "Change the effort in the terminal of the agent".into(),
            "hermes" | "cursor" | "deepseek" => format!("{name} has no effort level"),
            "shell" => "A shell is not an agent".into(),
            _ => "mttyd does not know this harness: it runs as harness.json says".into(),
        });
    }
    match kind {
        "claude" => Ok("slash"),
        "pi" | "codex" | "opencode" | "antigravity" | "grok" => Ok("control"),
        "hermes" | "cursor" | "deepseek" => Err(format!("{name} has no effort level")),
        _ => Err("This agent has no chat-only mode".into()),
    }
}

/// How a chat-only window changes its model: "control" for every chat-only agent.
pub fn set_model(kind: &str, chat: bool) -> Result<&'static str, String> {
    if chat && (kind == "claude" || kind == "pi" || is_acp(kind)) {
        return Ok("control");
    }
    Err(match kind {
        "shell" => "A shell is not an agent".into(),
        "custom" => "mttyd does not know this harness: it runs as harness.json says".into(),
        _ if !chat => "Change the model in the terminal of the agent".into(),
        _ => "This agent has no chat-only mode".into(),
    })
}

/// The bridge slash commands of a chat-only ACP window: the bridge runs them (a `slash` control request).
pub const ACP_SLASH: &[(&str, &str)] = &[("model", "Show or change the model"), ("new", "Start a new conversation"), ("status", "Show the model and the folder"), ("add-dir", "Let the agent use one more folder"), ("help", "Show the commands")];

/// The config folder of a Claude Code harness: CLAUDE_CONFIG_DIR of its command, else ~/.claude.
pub fn config_dir(home: &Path, conf: &Path, harness: &str) -> PathBuf {
    let c = command(conf, harness);
    if let Some(i) = c.find("CLAUDE_CONFIG_DIR=") {
        let v = c[i + 18..].split_whitespace().next().unwrap_or("");
        let v = v.strip_prefix("$HOME").or_else(|| v.strip_prefix('~')).map(|r| format!("{}{r}", home.display())).unwrap_or_else(|| v.to_string());
        return PathBuf::from(v);
    }
    home.join(".claude")
}

/// The slug of a folder in the Claude Code project folder names.
pub fn slug(cwd: &str) -> String {
    cwd.chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '-' }).collect()
}

/// The transcript that the bridge of a chat-only window writes (all of the chat, or only its notes when the agent has its
/// own store), or the Claude Code transcript.
pub fn bridge_transcript(home: &Path, conf: &Path, harness: &str, cwd: &str, id: &str) -> PathBuf {
    let share = home.join(".local").join("share").join("mtty");
    if is_pi(conf, harness) {
        return share.join("pi-chat").join(format!("{id}.jsonl"));
    }
    if let Some(slug) = acp_slug(harness) {
        return share.join(format!("{slug}-chat")).join(format!("{id}.jsonl"));
    }
    config_dir(home, conf, harness).join("projects").join(slug(cwd)).join(format!("{id}.jsonl"))
}

/// A Claude Code account that `claude -p` can use: a key in the environment or the settings, or a login file (only its
/// presence: mttyd reads no login file).
pub fn claude_signed_in(home: &Path, conf: &Path, harness: &str) -> bool {
    if std::env::var("ANTHROPIC_API_KEY").is_ok_and(|v| !v.is_empty()) {
        return true;
    }
    let dir = config_dir(home, conf, harness);
    let s = read_json(&dir.join("settings.json"));
    if s.pointer("/env/ANTHROPIC_AUTH_TOKEN").is_some_and(|v| super::headless::truthy(Some(v))) || s.pointer("/env/ANTHROPIC_API_KEY").is_some_and(|v| super::headless::truthy(Some(v))) {
        return true;
    }
    dir.join(".credentials.json").exists()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kinds_by_name_and_command() {
        let conf = Path::new("/nonexistent");
        assert_eq!(kind_of(conf, "claude"), "claude");
        assert_eq!(kind_of(conf, "openrouter"), "claude");
        assert_eq!(kind_of(conf, "pi"), "pi");
        assert_eq!(kind_of(conf, "codex"), "codex");
        assert_eq!(kind_of(conf, "zzz"), "custom");
        assert!(!headless_capable(conf, "shell"));
        assert_eq!(config_dir(Path::new("/h"), conf, "openrouter"), PathBuf::from("/h/.claude-or"));
        assert_eq!(slug("/root/projects/x"), "-root-projects-x");
    }
}
