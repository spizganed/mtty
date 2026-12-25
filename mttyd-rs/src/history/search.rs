//! Search in the text of the chats (History search). Pure: no I/O. The caller gives each chat file and its lines.

use regex::Regex;
use serde_json::Value;
use std::sync::OnceLock;

/// The message of one transcript line of any file store: `(role, text)` with the role "user" or "assistant", or None for a
/// tool line, a side chain, a meta line or a line with no text.
pub fn line_message(line: &str) -> Option<(&'static str, String)> {
    let e: Value = serde_json::from_str(line).ok()?;
    if !e.is_object() {
        return None;
    }
    let parts = |c: &Value| match c {
        Value::String(s) => s.clone(),
        Value::Array(l) => l.iter().filter(|x| matches!(x["type"].as_str(), Some("text") | Some("input_text") | Some("output_text"))).map(|x| x["text"].as_str().unwrap_or("").to_string()).collect::<Vec<_>>().join("\n"),
        _ => String::new(),
    };
    let of = |role: &str, text: String| clean(&text).map(|t| (if role == "user" { "user" } else { "assistant" }, t));
    let ty = e["type"].as_str().unwrap_or("");
    let flag = |k: &str| e[k].as_bool().unwrap_or(false) || e[k].as_str().is_some_and(|s| !s.is_empty());
    // Claude Code and the bridges: { type: user|assistant, message: { content } }. Skip the side chains and the meta lines.
    if (ty == "user" || ty == "assistant") && !e["message"].is_null() && e["message"].as_bool() != Some(false) && !flag("isSidechain") && !flag("isMeta") {
        return of(ty, parts(&e["message"]["content"]));
    }
    // Codex: { type: response_item, payload: { type: message, role, content } }. Its developer lines are not the chat.
    if ty == "response_item" && e["payload"]["type"] == "message" {
        let role = e["payload"]["role"].as_str().unwrap_or("");
        return if role == "developer" { None } else { of(role, parts(&e["payload"]["content"])) };
    }
    // pi and Oh My Pi: { type: message, message: { role, content } }.
    if ty == "message" && matches!(e["message"]["role"].as_str(), Some("user") | Some("assistant")) {
        return of(e["message"]["role"].as_str().unwrap_or(""), parts(&e["message"]["content"]));
    }
    // An Antigravity transcript: USER_INPUT and PLANNER_RESPONSE steps.
    if ty == "USER_INPUT" || ty == "PLANNER_RESPONSE" {
        let c = match &e["content"] { Value::String(s) => s.clone(), Value::Null => String::new(), o => o.to_string() };
        return of(if ty == "USER_INPUT" { "user" } else { "assistant" }, c);
    }
    None
}

/// The message text of one transcript line, or None.
pub fn line_text(line: &str) -> Option<String> {
    line_message(line).map(|m| m.1)
}

/// The system reminders and the image tags are not what the user or the agent wrote.
fn clean(t: &str) -> Option<String> {
    static A: OnceLock<Regex> = OnceLock::new();
    static B: OnceLock<Regex> = OnceLock::new();
    let a = A.get_or_init(|| Regex::new(r"(?s)<system-reminder>.*?</system-reminder>").unwrap());
    let b = B.get_or_init(|| Regex::new(r"</?(?:USER_REQUEST|image)[^>]*>").unwrap());
    let t = b.replace_all(&a.replace_all(t, ""), "").trim().to_string();
    if t.is_empty() { None } else { Some(t) }
}

/// About `width` characters of `text` around the first hit of `q` (any case), on one line. None when `text` has no hit.
pub fn snippet(text: &str, q: &str, width: usize) -> Option<String> {
    let chars: Vec<char> = text.chars().collect();
    let low: String = text.to_lowercase();
    let at_byte = low.find(&q.to_lowercase())?;
    let at = low[..at_byte].chars().count().min(chars.len());
    let qlen = q.chars().count();
    let from = at.saturating_sub(width.saturating_sub(qlen) / 2);
    let to = (from + width).min(chars.len());
    static W: OnceLock<Regex> = OnceLock::new();
    let body: String = chars[from..to].iter().collect();
    let body = W.get_or_init(|| Regex::new(r"\s+").unwrap()).replace_all(&body, " ").trim().to_string();
    Some(format!("{}{}{}", if from > 0 { "…" } else { "" }, body, if to < chars.len() { "…" } else { "" }))
}

/// The first hit of `q` in the lines of one chat file: `(snippet, count)` (count: the lines with a hit), or None.
pub fn search_lines<'a>(lines: impl Iterator<Item = &'a str>, q: &str) -> Option<(String, usize)> {
    // The lines are JSON: a quote, a backslash or a line break of the query has its escape there.
    let low = json_inner(q).to_lowercase();
    // An ASCII query is matched on the bytes, with no lowercase copy of each line (a line can be megabytes of tool output).
    let ascii = low.is_ascii();
    let (mut first, mut count) = (None, 0);
    for line in lines {
        // A cheap test before the JSON parse.
        let hit = if ascii { contains_ascii_ci(line.as_bytes(), low.as_bytes()) } else { line.to_lowercase().contains(&low) };
        if line.is_empty() || !hit {
            continue;
        }
        let Some(s) = line_text(line).and_then(|t| snippet(&t, q, 90)) else { continue };
        count += 1;
        first.get_or_insert(s);
    }
    first.map(|f| (f, count))
}

/// Streams the last `max_bytes` of `file` line-by-line looking for `q`, without loading the whole file into memory.
/// Returns `Some((hit, whole))` where `whole` is true if the entire file was searched.
pub fn search_file(file: &std::path::Path, max_bytes: u64, q: &str) -> Option<(Option<(String, usize)>, bool)> {
    use std::io::{BufRead, BufReader, Read, Seek, SeekFrom};
    let mut f = std::fs::File::open(file).ok()?;
    let size = f.metadata().ok()?.len();
    let from = size.saturating_sub(max_bytes);
    f.seek(SeekFrom::Start(from)).ok()?;
    let mut reader = BufReader::with_capacity(64 * 1024, f.take(max_bytes));
    let low = json_inner(q).to_lowercase();
    let ascii = low.is_ascii();
    let (mut first, mut count) = (None, 0usize);
    let mut buf = Vec::with_capacity(4096);
    loop {
        buf.clear();
        let n = reader.read_until(b'\n', &mut buf).ok()?;
        if n == 0 {
            break;
        }
        if buf.last() == Some(&b'\n') {
            buf.pop();
        }
        if buf.is_empty() {
            continue;
        }
        let hit = if ascii {
            contains_ascii_ci(&buf, low.as_bytes())
        } else {
            String::from_utf8_lossy(&buf).to_lowercase().contains(&low)
        };
        if !hit {
            continue;
        }
        let line = String::from_utf8_lossy(&buf);
        let Some(s) = line_text(&line).and_then(|t| snippet(&t, q, 90)) else { continue };
        count += 1;
        first.get_or_insert(s);
    }
    Some((first.map(|f| (f, count)), from == 0))
}

/// `q` as it stands inside a JSON string.
pub fn json_inner(q: &str) -> String {
    let s = serde_json::to_string(q).unwrap_or_default();
    s[1..s.len().max(2) - 1].to_string()
}

/// True when `hay` holds `needle` (lowercase ASCII), any case of ASCII letters.
fn contains_ascii_ci(hay: &[u8], needle: &[u8]) -> bool {
    needle.is_empty() || (hay.len() >= needle.len() && hay.windows(needle.len()).any(|w| w.eq_ignore_ascii_case(needle)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn a_query_with_quotes_or_a_line_break_finds_its_text() {
        let line = json!({ "type": "user", "message": { "content": "say \"hi\" to C:\\tmp\nnow" } }).to_string();
        for q in ["\"HI\"", "c:\\tmp", "tmp\nnow"] {
            assert!(search_lines([line.as_str()].into_iter(), q).is_some(), "{q}");
        }
    }

    #[test]
    fn line_text_of_each_store() {
        let t = |v: Value| line_text(&v.to_string());
        assert_eq!(t(json!({ "type": "user", "message": { "content": "fix the <system-reminder>x</system-reminder>build" } })).as_deref(), Some("fix the build"));
        assert_eq!(t(json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "Done." }, { "type": "tool_use", "name": "Bash" }] } })).as_deref(), Some("Done."));
        assert_eq!(t(json!({ "type": "user", "isSidechain": true, "message": { "content": "sub" } })), None);
        assert_eq!(t(json!({ "type": "response_item", "payload": { "type": "message", "role": "user", "content": [{ "type": "input_text", "text": "codex q" }] } })).as_deref(), Some("codex q"));
        assert_eq!(t(json!({ "type": "message", "message": { "role": "assistant", "content": [{ "type": "text", "text": "pi a" }] } })).as_deref(), Some("pi a"));
        assert_eq!(t(json!({ "step_index": 0, "type": "USER_INPUT", "content": "<USER_REQUEST>\nagy q\n</USER_REQUEST>" })).as_deref(), Some("agy q"));
        assert_eq!(t(json!({ "type": "response_item", "payload": { "type": "function_call" } })), None);
        assert_eq!(line_text("not json"), None);
    }

    #[test]
    fn snippet_around_the_hit() {
        assert_eq!(snippet("The Gradle build fails\non ARM", "gradle", 90).as_deref(), Some("The Gradle build fails on ARM"));
        let long = format!("{} needle {}", "a".repeat(200), "b".repeat(200));
        let s = snippet(&long, "NEEDLE", 40).unwrap();
        assert!(s.starts_with('…') && s.ends_with('…') && s.contains("needle"));
        assert_eq!(snippet("nothing here", "x1", 90), None);
    }

    #[test]
    fn search_lines_counts_text_hits_only() {
        let lines = [
            json!({ "type": "user", "message": { "content": "please fix fastroot" } }).to_string(),
            json!({ "type": "assistant", "message": { "content": [{ "type": "tool_use", "input": { "command": "fastroot test" } }] } }).to_string(),
            json!({ "type": "assistant", "message": { "content": "fastroot is fixed" } }).to_string(),
        ];
        assert_eq!(search_lines(lines.iter().map(String::as_str), "FastRoot"), Some(("please fix fastroot".into(), 2)));
        assert_eq!(search_lines(lines.iter().map(String::as_str), "missing"), None);
    }

    #[test]
    fn an_ascii_query_matches_any_case_with_no_copy() {
        assert!(contains_ascii_ci("Ünïcode FastRoot here".as_bytes(), b"fastroot"));
        assert!(!contains_ascii_ci(b"fast root", b"fastroot"));
        assert!(contains_ascii_ci(b"x", b""));
        assert!(!contains_ascii_ci(b"ab", b"abc"));
    }

    #[test]
    fn line_message_roles() {
        let m = |v: Value| line_message(&v.to_string());
        assert_eq!(m(json!({ "type": "user", "message": { "content": "hi" } })), Some(("user", "hi".into())));
        assert_eq!(m(json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "ok" }, { "type": "tool_use" }] } })), Some(("assistant", "ok".into())));
        assert_eq!(m(json!({ "type": "response_item", "payload": { "type": "message", "role": "assistant", "content": [{ "type": "output_text", "text": "done" }] } })), Some(("assistant", "done".into())));
        assert_eq!(m(json!({ "type": "response_item", "payload": { "type": "message", "role": "developer", "content": "rules" } })), None);
        assert_eq!(m(json!({ "type": "assistant", "message": { "content": [{ "type": "tool_use" }] } })), None);
        assert_eq!(m(json!({ "type": "USER_INPUT", "content": "<USER_REQUEST>go</USER_REQUEST>" })), Some(("user", "go".into())));
    }
}
