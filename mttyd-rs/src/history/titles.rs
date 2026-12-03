//! Made chat titles. A chat of an agent with no title of its own (Codex, pi, Oh My Pi, Cursor, Grok, DeepSeek), whose first
//! message is long, gets a short title from Haiku through a signed-in Claude Code (its own login; no tools, no saved session).
//! Port of titles.js and `queueTitles` of server.js. The title goes to session-titles.json (chat id to title), which
//! History, Recent and the window read.

use super::env::Env;
use crate::Hub;
use regex::Regex;
use serde_json::{Value, json};
use std::collections::HashSet;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::Duration;

/// The harness kinds whose chats get a made title.
pub const TITLE_KINDS: &[&str] = &["codex", "pi", "pimono", "omp", "cursor", "grok", "deepseek"];

/// A first message this short is a title already: no model call.
pub fn needs_title(first: &str) -> bool {
    first.split_whitespace().count() > 6
}

/// The prompt for the model: the first message of the chat, cut to 2000 characters.
pub fn title_prompt(first: &str) -> String {
    let head: String = first.chars().take(2000).collect();
    format!("Write a title of 2 to 6 words for a chat with a coding agent that starts with the message below. Answer with the title only: no quotes, no period, no markdown.\n\n<message>\n{head}\n</message>")
}

fn truthy(v: &Value) -> bool {
    match v {
        Value::Null => false,
        Value::Bool(b) => *b,
        Value::Number(n) => n.as_f64().is_some_and(|x| x != 0.0),
        Value::String(s) => !s.is_empty(),
        _ => true,
    }
}

/// The title from the JSON output of `claude -p --output-format json`, or None when it is not a usable title.
pub fn parse_title(stdout: &str) -> Option<String> {
    static EDGE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"^["'`*#\s]+|["'`*.\s]+$"#).unwrap());
    static LABEL: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^title:\s*").unwrap());
    let r: Value = serde_json::from_str(stdout).ok()?;
    if truthy(&r["is_error"]) {
        return None;
    }
    let line = r["result"].as_str()?.split('\n').map(str::trim).find(|l| !l.is_empty())?;
    let t = LABEL.replace(&EDGE.replace_all(line, ""), "").to_string();
    (!t.is_empty() && t.chars().count() <= 80 && t.split_whitespace().count() <= 10).then_some(t)
}

/// The titles already made or kept: chat id to title.
fn kept(env: &Env) -> Value {
    super::chats::saved_titles(env)
}

/// One writer of session-titles.json in this process: a made title never loses a title that the window wrote at the same time.
static WRITE: Mutex<()> = Mutex::new(());

fn save_title(env: &Env, id: &str, title: &str) {
    let _g = WRITE.lock().unwrap_or_else(|e| e.into_inner());
    let mut all = kept(env);
    all[id] = json!(title);
    let _ = crate::util::write_atomic(&env.cache_dir().join("session-titles.json"), all.to_string().as_bytes());
}

#[derive(Default)]
pub struct Titles {
    /// A chat that failed is not tried again until mttyd restarts.
    tried: Mutex<HashSet<String>>,
    /// One call at a time.
    busy: Mutex<bool>,
}

/// Asks Haiku for a title of each chat of `list` (`{ id, harness, title }`, the title being the first message) that has none,
/// at most 5 at a time, one call after the other, in the background. The file `no-model-titles` in the config folder turns
/// the titles off: a test system that must call no paid or plan model sets it.
pub fn queue_titles(hub: &Arc<Hub>, list: &[Value]) {
    let env = Env::of(hub);
    if env.conf.join("no-model-titles").exists() {
        return;
    }
    let st = &hub.history.titles;
    let saved = kept(&env);
    let mut todo: Vec<(String, String)> = {
        let tried = st.tried.lock().unwrap();
        list.iter()
            .filter(|h| h["harness"].as_str().is_some_and(|k| TITLE_KINDS.contains(&k)))
            .filter(|h| h["id"].as_str().is_some_and(|id| !truthy(&saved[id]) && !tried.contains(id)))
            .filter(|h| h["title"].as_str().is_some_and(needs_title))
            .take(5)
            .map(|h| (h["id"].as_str().unwrap().to_string(), h["title"].as_str().unwrap().to_string()))
            .collect()
    };
    if todo.is_empty() {
        return;
    }
    {
        let mut busy = st.busy.lock().unwrap();
        if *busy {
            return;
        }
        // An account that can run: its own login, not a key of mtty.
        if !env.claude_accounts().iter().any(|a| a.signed_in) {
            return;
        }
        *busy = true;
    }
    let hub = hub.clone();
    tokio::spawn(async move {
        let env = Env::of(&hub);
        let account = env.claude_accounts().into_iter().find(|a| a.signed_in);
        if let Some(account) = account {
            for (id, first) in todo.drain(..) {
                hub.history.titles.tried.lock().unwrap().insert(id.clone());
                if let Some(t) = ask(&env, &account.harness, &first).await {
                    save_title(&env, &id, &t);
                }
            }
        }
        *hub.history.titles.busy.lock().unwrap() = false;
    });
}

/// One `claude -p` call; None when it fails, runs past 60 s or gives no usable title.
async fn ask(env: &Env, harness: &str, first: &str) -> Option<String> {
    let child = tokio::process::Command::new("claude")
        .args(["-p", &title_prompt(first), "--model", "haiku", "--output-format", "json", "--no-session-persistence", "--tools", "", "--disable-slash-commands", "--strict-mcp-config"])
        .current_dir(&env.home)
        .env("CLAUDE_CONFIG_DIR", env.config_dir(harness))
        .env("IS_SANDBOX", "1")
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::null())
        .kill_on_drop(true)
        .spawn()
        .ok()?;
    let out = tokio::time::timeout(Duration::from_secs(60), child.wait_with_output()).await.ok()?.ok()?;
    parse_title(&String::from_utf8_lossy(&out.stdout))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn needs_title_only_for_a_first_message_longer_than_6_words() {
        assert!(!needs_title("Fix the build"));
        assert!(needs_title("please look at why the gradle build fails on this phone today"));
        assert!(!needs_title(""));
    }

    #[test]
    fn the_prompt_holds_the_message_cut_to_2000_characters() {
        let p = title_prompt(&"x".repeat(3000));
        assert!(p.contains("<message>") && p.chars().count() < 2400);
    }

    #[test]
    fn parse_title_takes_the_first_line_with_no_quotes_period_or_label() {
        let r = |s: &str| parse_title(&json!({ "result": s }).to_string());
        assert_eq!(r("\"Fix Gradle Build on ARM.\"").as_deref(), Some("Fix Gradle Build on ARM"));
        assert_eq!(r("Title: Phone Storage Access\n").as_deref(), Some("Phone Storage Access"));
        assert_eq!(parse_title(&json!({ "is_error": true, "result": "x" }).to_string()), None);
        assert_eq!(r(&"word ".repeat(20)), None);
        assert_eq!(parse_title("not json"), None);
    }

    #[test]
    fn a_title_is_saved_next_to_the_kept_ones() {
        let home = std::env::temp_dir().join(format!("mtty-titles-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        let env = Env { home: home.clone(), conf: home.join("c"), status: home.join("s") };
        save_title(&env, "a", "One");
        save_title(&env, "b", "Two");
        assert_eq!(kept(&env), json!({ "a": "One", "b": "Two" }));
        let _ = std::fs::remove_dir_all(&home);
    }
}
