//! Chat titles: the made titles for the agents that write no title of their own (Codex, pi, Oh My Pi, Cursor, Grok,
//! DeepSeek), and the title of a live chat. Pure parts of titles.js, and claudeTitle and titleShown of server.js.

use regex::Regex;
use std::sync::LazyLock;

// The made titles (which kinds, when, the prompt and its answer) are the ones of the history module: one copy.
pub use crate::history::titles::{TITLE_KINDS, needs_title};

pub use crate::history::claude_title;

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
    use crate::history::titles::{parse_title, title_prompt};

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
