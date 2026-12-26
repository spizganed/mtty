//! `mttyd helper-guard`: the PreToolUse hook of Claude Code for the Bash tool. A call that runs another agent with no screen
//! (`agy -p`, `codex exec`, `claude -p`) is refused with the way to do it: `mtty-delegate`, which the user can see and stop.

use regex::Regex;
use serde_json::Value;
use std::io::Read;
use std::sync::LazyLock;

/// The word that lets one call through: for a user who asked for exactly this.
const ALLOW: &str = "MTTY_HEADLESS=1";

/// The agent that [command] runs with no screen, as `mtty-delegate` names it.
pub fn headless_agent(command: &str) -> Option<&'static str> {
    // The program at the start of a command, after `VAR=x`, `timeout 60`, `nohup` and the like, then its arguments.
    static CALL: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?m)(?:^|[;&|(`]|\bdo\b|\bthen\b)\s*(?:(?:[A-Za-z_0-9]+=\S*|nohup|setsid|env|time|exec|mtty-fast|timeout(?:\s+-\S+)*\s+\S+)\s+)*(?:[A-Za-z0-9_./~$-]*/)?(claude|agy|gemini|codex|opencode|pi|omp|hermes)[ \t]+([^;&|\n]*)").unwrap()
    });
    static PRINT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?:^|\s)(?:-p|--print|--prompt)(?:[\s=]|$)").unwrap());
    if command.contains(ALLOW) {
        return None;
    }
    CALL.captures_iter(command).find_map(|c| {
        let first = c[2].split_whitespace().next().unwrap_or("");
        match &c[1] {
            "claude" if PRINT.is_match(&c[2]) => Some("claude"),
            "agy" | "gemini" if PRINT.is_match(&c[2]) => Some("antigravity"),
            "pi" if PRINT.is_match(&c[2]) => Some("pimono"),
            "omp" if PRINT.is_match(&c[2]) => Some("pi"),
            "codex" if matches!(first, "exec" | "e") => Some("codex"),
            "opencode" if first == "run" => Some("opencode"),
            "hermes" if first == "-z" || (first == "chat" && c[2].contains(" -q")) => Some("hermes"),
            _ => None,
        }
    })
}

/// Exit code 2 refuses the call, and Claude Code reads the reason from stderr.
pub fn run() -> i32 {
    let mut s = String::new();
    let _ = std::io::stdin().read_to_string(&mut s);
    let v: Value = serde_json::from_str(&s).unwrap_or_default();
    let Some(agent) = v.pointer("/tool_input/command").and_then(Value::as_str).and_then(headless_agent) else { return 0 };
    eprintln!("The user cannot see or stop an agent that runs this way. Use: mtty-delegate {agent} --bg --role \"Short title\" \"<task>\". It shows live in the app, and its answer comes to this chat. Only if the user asked for a run with no screen, put {ALLOW} before the command.");
    2
}

#[cfg(test)]
mod tests {
    use super::headless_agent as h;

    #[test]
    fn a_hidden_agent_is_found_and_other_commands_pass() {
        assert_eq!(h("agy --model x -p 'hi'"), Some("antigravity"));
        assert_eq!(h("cd /tmp && timeout 170 agy --model m -p \"$(cat a)\" > o"), Some("antigravity"));
        assert_eq!(h("FOO=1 nohup ~/.local/bin/claude --print hi &"), Some("claude"));
        assert_eq!(h("codex exec 'fix it'"), Some("codex"));
        assert_eq!(h("opencode run hi"), Some("opencode"));
        for ok in ["mtty-delegate antigravity \"use agy -p\"", "agy models", "claude --version", "codex --help", "rg 'claude -p' src", "git commit -m 'drop claude -p'", "mkdir -p codex", "pip install x", "opencode models", "MTTY_HEADLESS=1 claude -p hi"] {
            assert_eq!(h(ok), None, "{ok}");
        }
    }
}
