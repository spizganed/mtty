//! The keys and sign-in files of the agents: the pi providers, OpenRouter, OpenCode Go and the keys of agents with no
//! sign-in of their own. A key goes into a file that the agent reads, never back to the app.

use super::claude::{config_dir, write_private};
use super::install::{agent_key_info};
use super::modellist::pi_provider_name;
use super::{conf, home};
use super::State;
use crate::util::read_json;
use anyhow::{Result, bail};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::path::PathBuf;
use std::sync::LazyLock;

/// The agent folder of pi: its settings, and the keys (auth.json) of pi and Oh My Pi.
pub fn pi_dir(cfg: &crate::Config) -> PathBuf {
    conf(cfg).join("pi-agent")
}
/// The agent folder of Oh My Pi. pi and Oh My Pi run side by side: each writes its own settings into its own folder.
pub fn omp_dir(cfg: &crate::Config) -> PathBuf {
    conf(cfg).join("omp-agent")
}

/// Writes one file of mtty (AGENTS.md, models.json, auth.json) into the agent folders of pi and Oh My Pi.
pub fn to_pi_dirs(cfg: &crate::Config, name: &str, text: &str, private: bool) -> std::io::Result<()> {
    for d in [pi_dir(cfg), omp_dir(cfg)] {
        std::fs::create_dir_all(&d)?;
        if private {
            write_private(&d.join(name), text.as_bytes())?;
        } else {
            std::fs::write(d.join(name), text)?;
        }
    }
    Ok(())
}

/// The keys of auth.json as the environment variables that omp reads.
const OMP_KEY_ENV: [(&str, &str); 5] = [("deepseek", "DEEPSEEK_API_KEY"), ("openrouter", "OPENROUTER_API_KEY"), ("anthropic", "ANTHROPIC_API_KEY"), ("openai", "OPENAI_API_KEY"), ("google", "GEMINI_API_KEY")];

/// Writes omp.env from auth.json: omp keeps its own logins in agent.db, not in auth.json, so it reads keys as variables.
pub fn write_omp_env(cfg: &crate::Config, st: &State) -> std::io::Result<()> {
    let keys = read_json(&pi_dir(cfg).join("auth.json"));
    let lines: Vec<String> = OMP_KEY_ENV
        .iter()
        .filter_map(|(id, v)| keys.get(id).and_then(|k| k.get("key")).and_then(Value::as_str).filter(|k| !k.is_empty()).map(|k| format!("{v}='{}'", k.replace('\'', "'\\''"))))
        .collect();
    write_private(&conf(cfg).join("omp.env"), (lines.join("\n") + if lines.is_empty() { "" } else { "\n" }).as_bytes())?;
    st.caches.lock().unwrap().clear_memo(); // a new key can add models
    Ok(())
}

static PI_KEY_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\S{8,300}$").unwrap());
static OR_KEY_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\S{10,300}$").unwrap());
static GO_KEY_OK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[A-Za-z0-9_.~+/=-]{10,300}$").unwrap());

/// Saves (or, for an empty key, removes) the key of a pi provider in the folders of pi and Oh My Pi.
pub fn save_pi_key(cfg: &crate::Config, st: &State, provider: &str, key: &str) -> Result<()> {
    if pi_provider_name(provider).is_none() {
        bail!("unknown provider: {provider}");
    }
    if !key.is_empty() && !PI_KEY_OK.is_match(key) {
        bail!("The key has no spaces and 8 to 300 characters");
    }
    std::fs::create_dir_all(pi_dir(cfg))?;
    let mut keys = match read_json(&pi_dir(cfg).join("auth.json")) {
        Value::Object(m) => m,
        _ => Map::new(),
    };
    if key.is_empty() {
        keys.remove(provider);
    } else {
        keys.insert(provider.to_string(), json!({ "type": "api_key", "key": key }));
    }
    to_pi_dirs(cfg, "auth.json", &(serde_json::to_string_pretty(&Value::Object(keys))? + "\n"), true)?;
    write_omp_env(cfg, st)?;
    Ok(())
}

/// OpenRouter: Claude Code talks to its Anthropic-compatible API. One key serves this and the pi provider `openrouter`.
pub fn save_or_key(cfg: &crate::Config, st: &State, key: &str) -> Result<()> {
    if !key.is_empty() && !OR_KEY_OK.is_match(key) {
        bail!("The key has no spaces and 10 to 300 characters");
    }
    let dir = config_dir(cfg, "openrouter");
    std::fs::create_dir_all(&dir)?;
    let path = dir.join("settings.json");
    let mut settings = match read_json(&path) {
        Value::Object(m) => m,
        _ => Map::new(),
    };
    if !key.is_empty() {
        let mut env = settings.get("env").and_then(Value::as_object).cloned().unwrap_or_default();
        env.insert("ANTHROPIC_BASE_URL".into(), json!("https://openrouter.ai/api"));
        env.insert("ANTHROPIC_AUTH_TOKEN".into(), json!(key));
        env.insert("ANTHROPIC_API_KEY".into(), json!("")); // OpenRouter asks for an empty API key next to the token
        env.insert("CLAUDE_CODE_DISABLE_EXPERIMENTAL_BETAS".into(), json!("1")); // other models refuse the Claude beta options
        settings.insert("env".into(), Value::Object(env));
    } else {
        settings.remove("env");
    }
    write_private(&path, (serde_json::to_string_pretty(&Value::Object(settings))? + "\n").as_bytes())?;
    save_pi_key(cfg, st, "openrouter", key)
}

/// The Go key goes into opencode.env, never to the app.
pub fn save_go_key(cfg: &crate::Config, st: &State, key: &str) -> Result<()> {
    // The shell sources opencode.env: a key with `$`, `;` or a quote would run or break there.
    if !GO_KEY_OK.is_match(key) {
        bail!("The key has 10 to 300 letters, digits and . _ ~ + / = -");
    }
    std::fs::create_dir_all(conf(cfg))?;
    write_private(&conf(cfg).join("opencode.env"), format!("OPENCODE_API_KEY={key}\n").as_bytes())?;
    st.caches.lock().unwrap().clear_memo(); // a new key can add models
    Ok(())
}

/// The API key of an agent with no sign-in: it goes into the env file that the agent reads.
pub fn save_agent_key(cfg: &crate::Config, _st: &State, id: &str, key: &str) -> Result<()> {
    let Some((name, file)) = agent_key_info(id) else { bail!("This agent takes no key here") };
    if !((8..=300).contains(&key.len()) && key.bytes().all(|b| (0x21..=0x7e).contains(&b))) {
        bail!("That does not look like a key");
    }
    let path = home(cfg).join(file);
    let old = std::fs::read_to_string(&path).unwrap_or_default();
    let mut lines: Vec<String> = old.split('\n').filter(|l| !l.is_empty() && !l.starts_with(&format!("{name}="))).map(str::to_string).collect();
    lines.push(format!("{name}={key}"));
    write_private(&path, (lines.join("\n") + "\n").as_bytes())?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::Config;

    fn hub(name: &str) -> (Config, State) {
        let home = std::env::temp_dir().join(format!("mtty-keys-{}-{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&home);
        let conf = home.join(".config/mtty");
        std::fs::create_dir_all(&conf).unwrap();
        (Config { status: home.join("st"), ptyhost_sock: conf.join("p.sock"), home, conf, port: 1, dir: PathBuf::from("/x"), token: "t".into() }, State::default())
    }

    #[test]
    fn a_pi_key_goes_to_both_agent_folders_and_to_omp_env() {
        let (c, h) = hub("pi");
        let c = &c;
        assert_eq!(save_pi_key(c, &h, "opencode-go", "test-key-0123456789").unwrap_err().to_string(), "unknown provider: opencode-go");
        assert_eq!(save_pi_key(c, &h, "openai", "short").unwrap_err().to_string(), "The key has no spaces and 8 to 300 characters");
        save_pi_key(c, &h, "openai", "sk-it's-a-key-123").unwrap();
        for d in [pi_dir(c), omp_dir(c)] {
            assert_eq!(read_json(&d.join("auth.json"))["openai"]["key"], json!("sk-it's-a-key-123"));
        }
        let env = std::fs::read_to_string(conf(c).join("omp.env")).unwrap();
        assert_eq!(env, "OPENAI_API_KEY='sk-it'\\''s-a-key-123'\n");
        save_pi_key(c, &h, "openai", "").unwrap();
        assert_eq!(read_json(&pi_dir(c).join("auth.json")), json!({}));
        assert_eq!(std::fs::read_to_string(conf(c).join("omp.env")).unwrap(), "");
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn the_openrouter_key_sets_the_claude_env_and_the_pi_provider() {
        let (c, h) = hub("or");
        let c = &c;
        save_or_key(c, &h, "or-key-1234567890").unwrap();
        let s = read_json(&c.home.join(".claude-or/settings.json"));
        assert_eq!(s["env"]["ANTHROPIC_AUTH_TOKEN"], json!("or-key-1234567890"));
        assert_eq!(s["env"]["ANTHROPIC_API_KEY"], json!(""));
        assert_eq!(read_json(&pi_dir(c).join("auth.json"))["openrouter"]["key"], json!("or-key-1234567890"));
        assert!(super::super::modellist::or_ready(c));
        save_or_key(c, &h, "").unwrap();
        assert!(!super::super::modellist::or_ready(c));
        assert!(save_or_key(c, &h, "a b c d e f g h i j").is_err());
    }

    #[test]
    fn the_go_key_and_an_agent_key_are_checked_and_kept_private() {
        let (c, h) = hub("go");
        let c = &c;
        assert!(save_go_key(c, &h, "bad;key$").is_err());
        save_go_key(c, &h, "good-key-0123456789").unwrap();
        assert_eq!(std::fs::read_to_string(conf(c).join("opencode.env")).unwrap(), "OPENCODE_API_KEY=good-key-0123456789\n");
        assert!(super::super::modellist::go_ready(c));
        assert_eq!(save_agent_key(c, &h, "claude", "abcdefghij").unwrap_err().to_string(), "This agent takes no key here");
        assert_eq!(save_agent_key(c, &h, "deepseek", "short").unwrap_err().to_string(), "That does not look like a key");
        std::fs::create_dir_all(c.home.join(".dsh")).unwrap();
        std::fs::write(c.home.join(".dsh/.env"), "OTHER=1\nDEEPSEEK_API_KEY=old\n").unwrap();
        save_agent_key(c, &h, "deepseek", "sk-deepseek-123").unwrap();
        assert_eq!(std::fs::read_to_string(c.home.join(".dsh/.env")).unwrap(), "OTHER=1\nDEEPSEEK_API_KEY=sk-deepseek-123\n");
        assert!(super::super::install::agent_key_set(c, "deepseek"));
    }
}
