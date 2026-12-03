//! The kind of a harness and what the chat asks of the feature table. The table itself is `agents::table`; the commands
//! and the kind of a harness name are in `harness`. This module only fits their answers to what the chat code needs.

use crate::agents::claude;
use crate::agents::table::{Val, acp_agent, need, part_of};
use std::path::{Path, PathBuf};

pub use crate::harness::{headless_capable, is_claude, kind_of};

/// An ACP agent (a bridge that speaks the Agent Client Protocol), by its kind.
pub fn is_acp(kind: &str) -> bool {
    acp_agent(kind).is_some()
}

/// An ACP agent that steers: a prompt during a turn goes in at once, else the bridge queues it.
pub fn steers(kind: &str) -> bool {
    acp_agent(kind).is_some_and(|r| r.steer)
}

/// The display name of an agent kind.
pub fn agent_name(kind: &str) -> Option<&'static str> {
    match kind {
        "claude" => Some("Claude Code"),
        "pi" => Some("Oh My Pi"),
        "pimono" => Some("pi"),
        k => acp_agent(k).map(|r| r.name),
    }
}

/// The named way of a part in chat only ("claude", "bridge", "base64" ...), or None when the agent has no such part.
fn chat_way(kind: &str, part: &str) -> Option<String> {
    match part_of(kind, part, Some("chat")) {
        Ok(Val::Is(s)) => Some(s),
        _ => None,
    }
}

/// Where the chat of a chat-only window lives (the `conversation` part in chat mode): "claude" (the transcript of
/// `claude -p`), "bridge" (the transcript of the bridge), or the store of the agent ("codex", "opencode", "hermes", "pi").
pub fn conversation(kind: &str) -> Option<String> {
    chat_way(kind, "conversation")
}

/// How a chat-only window takes an image: "base64" (claude -p) or "path" (the bridges).
pub fn attach_chat(kind: &str) -> Option<String> {
    chat_way(kind, "attach")
}

fn way(kind: &str, part: &str, chat: bool) -> Result<String, String> {
    match need(kind, part, Some(if chat { "chat" } else { "terminal" }))? {
        Val::Is(s) => Ok(s),
        _ => Ok(String::new()),
    }
}

/// How a chat-only window changes its effort: "control" (a control request), "slash" (`/effort` as a message), or the
/// reason that it cannot.
pub fn set_effort(kind: &str, chat: bool) -> Result<String, String> {
    way(kind, "setEffort", chat)
}

/// How a chat-only window changes its model: "control", or the reason that it cannot.
pub fn set_model(kind: &str, chat: bool) -> Result<String, String> {
    way(kind, "setModel", chat)
}

/// The config folder of a Claude Code harness: CLAUDE_CONFIG_DIR of its command, else ~/.claude.
pub fn config_dir(home: &Path, conf: &Path, harness: &str) -> PathBuf {
    claude::config_dir_in(home, conf, harness)
}

/// The slug of a folder in the Claude Code project folder names.
pub fn slug(cwd: &str) -> String {
    claude::project_slug(cwd)
}

/// The transcript that the bridge of a chat-only window writes (all of the chat, or only its notes when the agent has its
/// own store), or the Claude Code transcript.
pub fn bridge_transcript(home: &Path, conf: &Path, harness: &str, cwd: &str, id: &str) -> PathBuf {
    let share = home.join(".local").join("share").join("mtty");
    if crate::harness::is_pi(conf, harness) {
        return share.join("pi-chat").join(format!("{id}.jsonl"));
    }
    if let Some(row) = acp_agent(harness) {
        return share.join(format!("{}-chat", row.slug)).join(format!("{id}.jsonl"));
    }
    config_dir(home, conf, harness).join("projects").join(slug(cwd)).join(format!("{id}.jsonl"))
}

/// A Claude Code account that `claude -p` can use: a key in the environment or the settings, or a login file (only its
/// presence: mttyd reads no login file).
pub fn claude_signed_in(home: &Path, conf: &Path, harness: &str) -> bool {
    claude::signed_in_in(home, conf, harness)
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

    #[test]
    fn the_table_answers_the_chat() {
        assert_eq!(conversation("claude").as_deref(), Some("claude"));
        assert_eq!(conversation("antigravity").as_deref(), Some("bridge"));
        assert_eq!(conversation("codex").as_deref(), Some("codex"));
        assert_eq!(conversation("shell"), None);
        assert_eq!(attach_chat("claude").as_deref(), Some("base64"));
        assert_eq!(attach_chat("hermes").as_deref(), Some("path"));
        assert_eq!(set_effort("claude", true).unwrap(), "slash");
        assert_eq!(set_effort("codex", true).unwrap(), "control");
        assert_eq!(set_effort("claude", false).unwrap_err(), "Change the effort in the terminal of the agent");
        assert!(set_effort("hermes", true).unwrap_err().contains("no effort"));
        assert_eq!(set_model("pi", true).unwrap(), "control");
        assert!(steers("antigravity") && !steers("codex"));
        assert!(is_acp("opencode") && !is_acp("pi"));
    }
}
