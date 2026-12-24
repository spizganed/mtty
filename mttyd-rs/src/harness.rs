//! The harnesses: the window name of each agent and the command it runs. `harness.json` in the config folder adds or
//! overrides commands. Claude Code accounts add `claude_<id>` harnesses.

use crate::util::LockExt;
use serde_json::Value;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};

/// The order of the app's chips: the shell is last, a name from harness.json goes before it.
const ORDER: &[&str] = &["claude", "opencode", "openrouter", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek"];

fn read_json(path: &Path) -> Value {
    std::fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or(Value::Null)
}

/// The table of harness name to command, in the order of definition. A name with a value that is no text is listed with
/// an empty command (a name without a command is no harness for a start, as in `HARNESS[h]` being falsy).
/// Order of layers: the built-in commands, harness.json (it overrides), the Claude Code accounts, then the defaults of the
/// agents that mtty runs through a script (`??=`: only when harness.json set none).
pub fn table(conf: &Path) -> Vec<(String, String)> {
    type CacheEntry = (PathBuf, crate::util::FileStamp, crate::util::FileStamp, Vec<(String, String)>);
    static CACHE: OnceLock<Mutex<Option<CacheEntry>>> = OnceLock::new();
    let harness_path = conf.join("harness.json");
    let accounts_path = conf.join("claude-accounts.json");
    let h_stamp = crate::util::file_stamp(&harness_path);
    let a_stamp = crate::util::file_stamp(&accounts_path);
    let cache = CACHE.get_or_init(|| Mutex::new(None));
    {
        let g = cache.lock_ok();
        if let Some((p, hs, as_, t)) = g.as_ref() {
            if p == conf && *hs == h_stamp && *as_ == a_stamp {
                return t.clone();
            }
        }
    }
    let mut t: Vec<(String, String)> = Vec::new();
    fn put(t: &mut Vec<(String, String)>, k: &str, v: String) {
        match t.iter_mut().find(|(n, _)| n == k) {
            Some(e) => e.1 = v,
            None => t.push((k.to_string(), v)),
        }
    }
    let c = conf.display();
    for (k, v) in [
        ("claude", "claude".to_string()),
        // Claude Code on OpenRouter models (its Anthropic-compatible API)
        ("openrouter", "CLAUDE_CONFIG_DIR=$HOME/.claude-or claude".to_string()),
        // a placeholder: the shell command is built with user_shell()
        ("shell", "shell".to_string()),
        ("hermes", "hermes".to_string()),
        ("cursor", "cursor-agent".to_string()),
        ("grok", "grok".to_string()),
        ("deepseek", "dsh".to_string()),
        // agy.sh uses the Google Gemini key of Oh My Pi, if any.
        ("antigravity", "sh \"$HOME/.config/mtty/agy.sh\"".to_string()),
    ] {
        put(&mut t, k, v);
    }
    if let Value::Object(m) = read_json(&harness_path) {
        for (k, v) in m {
            put(&mut t, &k, v.as_str().unwrap_or("").to_string());
        }
    }
    // Claude Code accounts. The main one is ~/.claude. Each other one has its own config folder and runs as claude_<id>.
    if let Some(a) = read_json(&accounts_path).get("accounts").and_then(Value::as_array) {
        for x in a {
            if let (Some(id), Some(dir)) = (x.get("id").and_then(Value::as_str), x.get("dir").and_then(Value::as_str)) {
                // `dir` is a shell word on purpose (`$HOME/.claude-<id>`): the shell expands it, so it is not quoted.
                put(&mut t, &format!("claude_{id}"), format!("CLAUDE_CONFIG_DIR={dir} claude"));
            }
        }
    }
    for (k, v) in [
        ("opencode", format!("sh {}", crate::util::sh_quote(&format!("{c}/opencode.sh")))),
        ("codex", format!("sh {}", crate::util::sh_quote(&format!("{c}/codex.sh")))),
        ("pi", format!("sh {} --allow-home --session-dir \"$MTTY_STATUS.pi\"", crate::util::sh_quote(&format!("{c}/omp.sh")))),
        ("pimono", format!("sh {} --session-dir \"$MTTY_STATUS.pi\"", crate::util::sh_quote(&format!("{c}/pimono.sh")))),
    ] {
        if !t.iter().any(|(n, _)| n == k) {
            t.push((k.to_string(), v));
        }
    }
    *cache.lock_ok() = Some((conf.to_path_buf(), h_stamp, a_stamp, t.clone()));
    t
}

/// Every harness name, in the order of the app's chips.
pub fn list(conf: &Path) -> Vec<String> {
    let mut names: Vec<String> = table(conf).into_iter().map(|(k, _)| k).collect();
    let rank = |h: &str| if h == "shell" { 99 } else { ORDER.iter().position(|x| *x == h).unwrap_or(50) };
    names.sort_by_key(|h| rank(h));
    names
}

/// The command of a harness in the table, none for an unknown name or an empty command.
pub fn command_of(conf: &Path, name: &str) -> Option<String> {
    table(conf).into_iter().find(|(k, _)| k == name).map(|(_, v)| v).filter(|v| !v.is_empty())
}

/// The command of a harness from harness.json, if the user set one.
pub fn custom_command(conf: &Path, name: &str) -> Option<String> {
    read_json(&conf.join("harness.json")).get(name).and_then(Value::as_str).map(str::to_string)
}

/// A word boundary match like `\bword\b`.
fn has_word(text: &str, word: &str) -> bool {
    let w = |c: char| c.is_alphanumeric() || c == '_';
    text.match_indices(word).any(|(i, m)| {
        let before = text[..i].chars().next_back();
        let after = text[i + m.len()..].chars().next();
        !before.is_some_and(w) && !after.is_some_and(w)
    })
}

/// Oh My Pi (omp.sh) and pi (pimono.sh) share the RPC bridge, the session files and the chat reader.
pub fn command_is_pi(command: &str) -> bool {
    has_word(command, "omp.sh") || has_word(command, "pimono.sh")
}

pub fn command_is_claude(command: &str) -> bool {
    has_word(command, "claude")
}

/// The kind of a harness: a key of the feature table. A name that mttyd does not know is "custom", never Claude Code.
pub fn kind_of(conf: &Path, name: &str) -> &'static str {
    if let Some(k) = crate::agents::table::NAMED_KINDS.iter().find(|k| **k == name) {
        return k;
    }
    let cmd = command_of(conf, name).unwrap_or_default();
    if command_is_claude(&cmd) {
        "claude"
    } else if command_is_pi(&cmd) {
        "pi"
    } else {
        "custom"
    }
}

pub fn is_claude(conf: &Path, name: &str) -> bool {
    command_is_claude(&command_of(conf, name).unwrap_or_default())
}

pub fn is_pi(conf: &Path, name: &str) -> bool {
    command_is_pi(&command_of(conf, name).unwrap_or_default())
}

/// Chat only (headless): Claude Code runs `claude -p`, pi and Oh My Pi run `mttyd pi-bridge`, the others the ACP bridge.
pub fn headless_capable(conf: &Path, name: &str) -> bool {
    let kind = kind_of(conf, name);
    crate::agents::table::part_of(kind, "chat", None).is_ok_and(|v| !v.is_unsupported())
}

/// The agents that have a chat-only mode, for error texts.
pub fn headless_note() -> String {
    const CHAT_NAMES: [(&str, &str); 9] = [
        ("claude", "Claude Code"), ("codex", "Codex"), ("opencode", "OpenCode"), ("pi", "pi, Oh My Pi"), ("antigravity", "Antigravity"),
        ("hermes", "Hermes"), ("cursor", "Cursor"), ("grok", "Grok"), ("deepseek", "DeepSeek"),
    ];
    let names: Vec<&str> = CHAT_NAMES.iter().filter(|(k, _)| crate::agents::table::part_of(k, "chat", None).is_ok_and(|v| !v.is_unsupported())).map(|(_, n)| *n).collect();
    format!("Only {} have a chat-only mode", names.join(", "))
}

/// The command of a terminal Antigravity window: [base] (agy.sh) with `--conversation <id>` (a conversation of the terminal
/// or an ACP session id: the same store) and the mode and the thinking level of the app. Fails on a bad id.
pub fn agy_terminal_command(base: &str, resume: Option<&str>, model: Option<&str>, mode: Option<&str>, effort: Option<&str>) -> Result<String, String> {
    let word = |s: &str, extra: &str, max: usize| !s.is_empty() && s.chars().count() <= max && s.chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || extra.contains(c));
    let resume = resume.filter(|s| !s.is_empty());
    let model = model.filter(|s| !s.is_empty());
    if let Some(r) = resume {
        if !word(r, "-", 80) {
            return Err("bad session id".into());
        }
    }
    if let Some(m) = model {
        if !word(m, ".:/-", 80) {
            return Err("bad model".into());
        }
    }
    let mut flags: Vec<String> = Vec::new();
    if let Some(r) = resume {
        flags.push(format!("--conversation {r}"));
    }
    if let Some(m) = model {
        flags.push(format!("--model {m}"));
    }
    match mode {
        Some("bypassPermissions") => flags.push("--dangerously-skip-permissions".into()),
        Some("acceptEdits") => flags.push("--mode accept-edits".into()),
        Some("plan") => flags.push("--mode plan".into()),
        Some("auto") => flags.push("--mode auto".into()),
        _ => {}
    }
    if let Some(e) = effort.filter(|e| ["low", "medium", "high", "xhigh", "max"].contains(e)) {
        flags.push(format!("--effort {e}"));
    }
    // A resumed conversation ran in this folder before (chat only trusts the folder at its start): agy.sh trusts it, so
    // the terminal does not stop at the trust question of agy.
    let cmd = if resume.is_some() { format!("MTTY_AGY_TRUST=1 {base}") } else { base.to_string() };
    Ok(if flags.is_empty() { cmd } else { format!("{cmd} {}", flags.join(" ")) })
}

/// The shells of the user's windows: fish (default) or bash.
const SHELLS: &[&str] = &["fish", "bash"];

/// Root in fastroot is a sandbox (IS_SANDBOX=1). uv and pnpm copy files: a hard link here is an absolute symlink.
fn shell_env() -> String {
    let root = unsafe { libc::getuid() } == 0;
    format!("{}UV_LINK_MODE=copy pnpm_config_package_import_method=copy ", if root { "IS_SANDBOX=1 " } else { "" })
}

fn shell_path() -> String {
    format!("{}PATH=\"/usr/games:$HOME/.local/share/mtty/lfm3/node/bin:$HOME/.opencode/bin:$HOME/.local/bin:$PATH\"", shell_env())
}

/// The command that starts a shell with the mtty hooks (OSC 133 marks, the command log).
fn with_integration(shell: &str, shell_dir: &Path) -> String {
    let d = shell_dir.display();
    match shell {
        "bash" => format!("bash --rcfile '{d}/bashrc'"),
        "zsh" => format!("ZDOTDIR='{d}/zsh' zsh"),
        "fish" => format!("fish -C \"source '{d}/integration.fish'\""),
        other => other.to_string(),
    }
}

/// The command of the user's shell: fish by default, bash when fish is not installed.
pub fn user_shell(shell: Option<&str>, with_path: bool, exec: bool, shell_dir: &Path) -> String {
    let want = shell.filter(|s| SHELLS.contains(s)).unwrap_or(SHELLS[0]);
    let pre = format!("{}{}", if with_path { format!("{} ", shell_path()) } else { shell_env() }, if exec { "exec " } else { "" });
    if want == "bash" {
        return format!("{pre}{}", with_integration("bash", shell_dir));
    }
    format!(
        "if command -v fish >/dev/null 2>&1; then {pre}{}; else {pre}{}; fi",
        with_integration("fish", shell_dir),
        with_integration("bash", shell_dir)
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_bash_log_never_names_another_command_for_a_hidden_one() {
        use std::io::Write;
        let d = crate::settings::common::temp_dir("bash-log");
        let hook = Path::new(env!("CARGO_MANIFEST_DIR")).join("../mttyd/shell/integration.bash");
        let log = |control: &str| -> Vec<String> {
            let sf = d.join(format!("s-{control}"));
            let mut c = std::process::Command::new("bash")
                .arg("--rcfile").arg(&hook).arg("-i")
                .env("HISTFILE", "/dev/null").env("HISTCONTROL", control).env("MTTY_STATUS", &sf).env_remove("TMUX").env_remove("__MTTY_SI")
                .stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null())
                .spawn().unwrap();
            c.stdin.take().unwrap().write_all(b"echo one\n echo secret\necho two\necho two\n").unwrap();
            c.wait().unwrap();
            let text = std::fs::read_to_string(format!("{}.cmds", sf.display())).unwrap();
            text.lines().filter_map(|l| serde_json::from_str::<Value>(l).unwrap()["cmd"].as_str().map(str::to_string)).collect()
        };
        assert_eq!(log("ignoreboth"), ["echo one", "(repeated or hidden)", "echo two", "(repeated or hidden)"]);
        assert_eq!(log("ignorespace"), ["echo one", "(hidden)", "echo two", "echo two"]);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn the_shell_is_last_and_claude_first() {
        let l = list(Path::new("/nonexistent"));
        assert_eq!(l.first().map(String::as_str), Some("claude"));
        assert_eq!(l.last().map(String::as_str), Some("shell"));
        assert!(l.contains(&"codex".to_string()));
    }

    fn with(table: &[(&str, &str)]) -> std::path::PathBuf {
        static N: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
        let d = std::env::temp_dir().join(format!("mtty-harness-{}-{}", std::process::id(), N.fetch_add(1, std::sync::atomic::Ordering::SeqCst)));
        std::fs::create_dir_all(&d).unwrap();
        let m: serde_json::Map<String, Value> = table.iter().map(|(k, v)| (k.to_string(), Value::from(*v))).collect();
        std::fs::write(d.join("harness.json"), Value::Object(m).to_string()).unwrap();
        d
    }

    #[test]
    fn claude_code_is_known_by_its_command_also_for_accounts_and_openrouter() {
        let d = with(&[("claude_2", "CLAUDE_CONFIG_DIR=/x claude"), ("local", "omp.sh --local"), ("other", "codex")]);
        for n in ["claude", "openrouter", "claude_2"] {
            assert!(is_claude(&d, n), "{n}");
        }
        for n in ["pi", "codex", "opencode", "shell", "unknown", "other"] {
            assert!(!is_claude(&d, n), "{n}");
        }
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn pi_is_known_by_omp_sh() {
        let d = with(&[("local", "omp.sh --local")]);
        assert!(is_pi(&d, "pi") && is_pi(&d, "pimono") && is_pi(&d, "local"));
        assert!(!is_pi(&d, "claude"));
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn the_chat_only_mode_every_agent_but_the_shell() {
        let d = with(&[]);
        for n in ["claude", "openrouter", "codex", "opencode", "antigravity", "hermes", "pi", "pimono", "deepseek"] {
            assert!(headless_capable(&d, n), "{n}");
        }
        for n in ["shell", "unknown"] {
            assert!(!headless_capable(&d, n), "{n}");
        }
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn the_kind_by_name_then_by_command_an_unknown_harness_is_custom_never_claude_code() {
        let d = with(&[("claude_2", "CLAUDE_CONFIG_DIR=/x claude")]);
        assert_eq!(kind_of(&d, "codex"), "codex");
        assert_eq!(kind_of(&d, "claude_2"), "claude");
        assert_eq!(kind_of(&d, "unknown"), "custom");
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn the_table_is_read_at_each_call_a_harness_added_later_counts() {
        let d = with(&[]);
        assert!(!is_claude(&d, "late"));
        std::fs::write(d.join("harness.json"), r#"{"late":"claude"}"#).unwrap();
        assert!(is_claude(&d, "late"));
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn harness_json_wins_over_the_defaults_and_the_script_defaults_fill_the_rest() {
        let d = with(&[("codex", "my-codex")]);
        assert_eq!(command_of(&d, "codex").as_deref(), Some("my-codex"));
        assert!(command_of(&d, "opencode").unwrap().ends_with("opencode.sh"));
        assert!(command_of(&d, "pi").unwrap().contains("omp.sh --allow-home --session-dir"));
        assert!(command_of(&d, "nope").is_none());
        let _ = std::fs::remove_dir_all(d);
    }

    #[test]
    fn the_headless_note_names_every_agent_with_a_chat() {
        assert_eq!(headless_note(), "Only Claude Code, Codex, OpenCode, pi, Oh My Pi, Antigravity, Hermes, Cursor, Grok, DeepSeek have a chat-only mode");
    }

    #[test]
    fn agy_terminal_command_the_conversation_the_mode_and_the_thinking_level() {
        let base = "sh \"$HOME/.config/mtty/agy.sh\"";
        assert_eq!(agy_terminal_command(base, None, None, None, None).unwrap(), base);
        assert_eq!(agy_terminal_command(base, None, None, Some("manual"), Some("default")).unwrap(), base);
        assert_eq!(
            agy_terminal_command(base, Some("c6ef753a-d824"), None, Some("acceptEdits"), Some("low")).unwrap(),
            format!("MTTY_AGY_TRUST=1 {base} --conversation c6ef753a-d824 --mode accept-edits --effort low")
        );
        assert_eq!(agy_terminal_command(base, None, None, Some("bypassPermissions"), None).unwrap(), format!("{base} --dangerously-skip-permissions"));
        assert_eq!(agy_terminal_command(base, Some("x; rm -rf /"), None, None, None).unwrap_err(), "bad session id");
    }
}
