//! The harnesses: the window name of each agent and the command it runs. `harness.json` in the config folder adds or
//! overrides commands. Claude Code accounts add `claude_<id>` harnesses.

use serde_json::Value;
use std::path::Path;

/// The built-in harness names. Their commands come with the agent drivers; `shell` is built here.
const BUILT_IN: &[&str] = &["claude", "openrouter", "shell", "hermes", "cursor", "grok", "deepseek", "antigravity", "opencode", "codex", "pi", "pimono"];
/// The order of the app's chips: the shell is last, a name from harness.json goes before it.
const ORDER: &[&str] = &["claude", "opencode", "openrouter", "pi", "pimono", "codex", "hermes", "antigravity", "cursor", "grok", "deepseek"];

fn read_json(path: &Path) -> Value {
    std::fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or(Value::Null)
}

/// Every harness name, in the order of the app's chips.
pub fn list(conf: &Path) -> Vec<String> {
    let mut names: Vec<String> = BUILT_IN.iter().map(|s| s.to_string()).collect();
    if let Value::Object(m) = read_json(&conf.join("harness.json")) {
        for k in m.keys() {
            if !names.contains(k) {
                names.push(k.clone());
            }
        }
    }
    if let Some(a) = read_json(&conf.join("claude-accounts.json")).get("accounts").and_then(Value::as_array) {
        for x in a {
            if let Some(id) = x.get("id").and_then(Value::as_str) {
                names.push(format!("claude_{id}"));
            }
        }
    }
    let rank = |h: &str| if h == "shell" { 99 } else { ORDER.iter().position(|x| *x == h).unwrap_or(50) };
    names.sort_by_key(|h| rank(h));
    names
}

pub fn is_harness(conf: &Path, name: &str) -> bool {
    list(conf).iter().any(|h| h == name)
}

/// The command of a harness from harness.json, if the user set one.
pub fn custom_command(conf: &Path, name: &str) -> Option<String> {
    read_json(&conf.join("harness.json")).get(name).and_then(Value::as_str).map(str::to_string)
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
    fn the_shell_is_last_and_claude_first() {
        let l = list(Path::new("/nonexistent"));
        assert_eq!(l.first().map(String::as_str), Some("claude"));
        assert_eq!(l.last().map(String::as_str), Some("shell"));
        assert!(l.contains(&"codex".to_string()));
    }
}
