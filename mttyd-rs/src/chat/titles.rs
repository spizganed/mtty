//! Chat titles: the made titles for the agents that write no title of their own (Codex, pi, Oh My Pi, Cursor, Grok,
//! DeepSeek), and the title of a live chat. Pure parts of titles.js, and claudeTitle and titleShown of server.js.

use regex::Regex;
use serde_json::Value;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use std::sync::LazyLock;

/// The harness kinds whose chats get a made title.
pub const TITLE_KINDS: &[&str] = &["codex", "pi", "pimono", "omp", "cursor", "grok", "deepseek"];

/// A first message this short is a title already: no model call.
pub fn needs_title(first: &str) -> bool {
    first.split_whitespace().count() > 6
}

/// The prompt for the model: the first message of the chat, cut to 2000 characters.
pub fn title_prompt(first: &str) -> String {
    format!(
        "Write a title of 2 to 6 words for a chat with a coding agent that starts with the message below. Answer with the title only: no quotes, no period, no markdown.\n\n<message>\n{}\n</message>",
        super::text::head(first, 2000)
    )
}

/// The title from the JSON output of `claude -p --output-format json`, or None when it is not a usable title.
pub fn parse_title(stdout: &str) -> Option<String> {
    static LEAD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"^["'`*#\s]+|["'`*.\s]+$"#).unwrap());
    static PREFIX: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^title:\s*").unwrap());
    let r: Value = serde_json::from_str(stdout).ok()?;
    if super::headless::truthy(r.get("is_error")) {
        return None;
    }
    let res = r.get("result")?.as_str()?;
    let line = res.split('\n').map(str::trim).find(|l| !l.is_empty())?;
    let t = PREFIX.replace(&LEAD.replace_all(line, ""), "").to_string();
    (!t.is_empty() && t.chars().count() <= 80 && t.split_whitespace().count() <= 10).then_some(t)
}

const TITLE_TAIL: u64 = 512 * 1024;

/// The title of a Claude Code (or bridge) transcript: the agent name, the /rename title or the AI title, from its end.
pub fn claude_title(file: &Path) -> Option<String> {
    let mut f = std::fs::File::open(file).ok()?;
    let size = f.metadata().ok()?.len();
    let len = size.min(TITLE_TAIL);
    f.seek(SeekFrom::Start(size - len)).ok()?;
    let mut buf = vec![];
    f.take(len).read_to_end(&mut buf).ok()?;
    let text = String::from_utf8_lossy(&buf);
    let (mut agent, mut custom, mut ai) = (None, None, None);
    for line in text.split('\n') {
        if !(line.contains("\"agentName\"") || line.contains("\"customTitle\"") || line.contains("\"aiTitle\"")) {
            continue;
        }
        let Ok(e) = serde_json::from_str::<Value>(line) else { continue };
        let pick = |k: &str| e.get(k).and_then(Value::as_str).map(str::trim).filter(|x| !x.is_empty()).map(str::to_string);
        agent = pick("agentName").or(agent);
        custom = pick("customTitle").or(custom);
        ai = pick("aiTitle").or(ai);
    }
    agent.or(custom).or(ai)
}

/// The host name of this system.
pub fn hostname() -> String {
    std::fs::read_to_string("/proc/sys/kernel/hostname").or_else(|_| std::fs::read_to_string("/etc/hostname")).map(|s| s.trim().to_string()).unwrap_or_default()
}

/// The title that the app shows for a window title. A shell sets the host name, and Claude Code sets its plain name while
/// it has no topic title: these say nothing. Then the app gets the title kept for the chat (`kept`), or none.
pub fn title_shown(plain: &str, kept: Option<&str>) -> String {
    static PLAIN_CLAUDE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^claude( code)?$").unwrap());
    let t = plain.trim();
    if t == hostname() || t == "localhost" {
        return String::new();
    }
    if t.is_empty() || PLAIN_CLAUDE.is_match(t) {
        return kept.unwrap_or("").to_string();
    }
    t.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn titles() {
        assert!(!needs_title("fix the build"));
        assert!(needs_title("please fix the build of the app on the phone"));
        assert!(title_prompt("hi").contains("<message>\nhi\n</message>"));
        assert_eq!(parse_title(r#"{"result":"\"Fix the build.\""}"#).as_deref(), Some("Fix the build"));
        assert_eq!(parse_title(r#"{"result":"Title: Pear tree"}"#).as_deref(), Some("Pear tree"));
        assert_eq!(parse_title(r#"{"is_error":true,"result":"x"}"#), None);
        assert_eq!(parse_title("nope"), None);
        assert_eq!(title_shown("Claude Code", Some("Kept")), "Kept");
        assert_eq!(title_shown("Fix it", Some("Kept")), "Fix it");
    }
}
