//! The keys of the agents: the pi agent folders, omp.env, and the keys of agents with no sign-in of their own (DeepSeek). A key goes into a file that the agent reads, never back to the app.

use crate::util::LockExt;
use super::claude::write_private;
use super::install::{agent_key_info};
use super::{conf, home};
use super::State;
use crate::util::{read_json, read_user_file};
use anyhow::{Result, bail};
use serde_json::Value;
use std::path::PathBuf;

/// The agent folder of pi: its settings, and the keys (auth.json) of pi and Oh My Pi.
pub fn pi_dir(cfg: &crate::Config) -> PathBuf {
    conf(cfg).join("pi-agent")
}
/// The agent folder of Oh My Pi. pi and Oh My Pi run side by side: each writes its own settings into its own folder.
pub fn omp_dir(cfg: &crate::Config) -> PathBuf {
    conf(cfg).join("omp-agent")
}

/// Writes auth.json into the agent folders of pi and Oh My Pi.
pub fn auth_to_pi_dirs(cfg: &crate::Config, text: &str) -> std::io::Result<()> {
    for d in [pi_dir(cfg), omp_dir(cfg)] {
        std::fs::create_dir_all(&d)?;
        write_private(&d.join("auth.json"), text.as_bytes())?;
    }
    Ok(())
}

/// models.json of pi and Oh My Pi, with no provider. The user adds custom providers to it: only a missing file is written.
pub fn add_pi_models(cfg: &crate::Config) {
    for f in [pi_dir(cfg), omp_dir(cfg)].map(|d| d.join("models.json")) {
        if f.symlink_metadata().is_err() {
            let _ = write_private(&f, b"{\n  \"$schema\": \"https://pi.dev/schemas/models.schema.json\",\n  \"providers\": {}\n}\n");
        }
    }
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
    st.caches.lock_ok().clear_memo(); // a new key can add models
    Ok(())
}

/// The API key of an agent with no sign-in: it goes into the env file that the agent reads.
pub fn save_agent_key(cfg: &crate::Config, _st: &State, id: &str, key: &str) -> Result<()> {
    let Some((name, file)) = agent_key_info(id) else { bail!("This agent takes no key here") };
    if !((8..=300).contains(&key.len()) && key.bytes().all(|b| (0x21..=0x7e).contains(&b))) {
        bail!("That does not look like a key");
    }
    let path = home(cfg).join(file);
    let old = String::from_utf8(read_user_file(&path)?.unwrap_or_default())?;
    let mut lines: Vec<String> = old.split('\n').filter(|l| !l.is_empty() && !l.starts_with(&format!("{name}="))).map(str::to_string).collect();
    lines.push(format!("{name}={key}"));
    // Through a link to the file that it names. A file with a key is for the owner only, whatever its mode was.
    let path = std::fs::canonicalize(&path).unwrap_or(path);
    write_private(&path, (lines.join("\n") + "\n").as_bytes())?;
    Ok(())
}

/// The key that `set_env_key` wrote under `name` into opencode.env, the file that the start scripts of OpenCode, pi and
/// Oh My Pi load.
pub fn env_key(cfg: &crate::Config, name: &str) -> Option<String> {
    let text = std::fs::read_to_string(conf(cfg).join("opencode.env")).ok()?;
    let v = text.lines().find_map(|l| l.strip_prefix(name)?.strip_prefix('='))?.trim_matches('\'');
    (!v.is_empty()).then(|| v.to_string())
}

/// Sets (or with None removes) one variable of opencode.env. The other lines stay. `key` holds no quote.
pub fn set_env_key(cfg: &crate::Config, name: &str, key: Option<&str>) -> Result<()> {
    let path = conf(cfg).join("opencode.env");
    let Some(old) = read_user_file(&path)?.map(String::from_utf8).transpose()?.or_else(|| key.map(|_| String::new())) else { return Ok(()) };
    let mut lines: Vec<String> = old.split('\n').filter(|l| !l.is_empty() && !l.starts_with(&format!("{name}="))).map(str::to_string).collect();
    lines.extend(key.map(|k| format!("{name}='{k}'")));
    let path = std::fs::canonicalize(&path).unwrap_or(path);
    write_private(&path, lines.iter().map(|l| format!("{l}\n")).collect::<String>().as_bytes())?;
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
    fn a_start_keeps_the_custom_providers_of_pi() {
        let (c, _) = hub("models");
        let pi = pi_dir(&c).join("models.json");
        std::fs::create_dir_all(pi_dir(&c)).unwrap();
        std::fs::write(&pi, r#"{"providers":{"ollama":{}}}"#).unwrap();
        add_pi_models(&c);
        assert_eq!(std::fs::read_to_string(&pi).unwrap(), r#"{"providers":{"ollama":{}}}"#);
        assert_eq!(read_json(&omp_dir(&c).join("models.json"))["providers"], serde_json::json!({}));
        let _ = std::fs::remove_dir_all(&c.home);
    }

    #[test]
    fn an_agent_key_is_checked_and_kept_private() {
        let (c, h) = hub("key");
        let c = &c;
        assert_eq!(save_agent_key(c, &h, "claude", "abcdefghij").unwrap_err().to_string(), "This agent takes no key here");
        assert_eq!(save_agent_key(c, &h, "deepseek", "short").unwrap_err().to_string(), "That does not look like a key");
        std::fs::create_dir_all(c.home.join(".dsh")).unwrap();
        std::fs::write(c.home.join(".dsh/.env"), "OTHER=1\nDEEPSEEK_API_KEY=old\n").unwrap();
        save_agent_key(c, &h, "deepseek", "sk-deepseek-123").unwrap();
        assert_eq!(std::fs::read_to_string(c.home.join(".dsh/.env")).unwrap(), "OTHER=1\nDEEPSEEK_API_KEY=sk-deepseek-123\n");
        assert!(super::super::install::agent_key_set(c, "deepseek"));
        // A link stays a link, and the file it names is for the owner only.
        use std::os::unix::fs::PermissionsExt;
        let (env, real) = (c.home.join(".dsh/.env"), c.home.join("real.env"));
        std::fs::rename(&env, &real).unwrap();
        std::fs::set_permissions(&real, std::fs::Permissions::from_mode(0o644)).unwrap();
        std::os::unix::fs::symlink(&real, &env).unwrap();
        save_agent_key(c, &h, "deepseek", "sk-deepseek-456").unwrap();
        assert!(env.symlink_metadata().unwrap().is_symlink());
        assert_eq!(std::fs::read_to_string(&real).unwrap(), "OTHER=1\nDEEPSEEK_API_KEY=sk-deepseek-456\n");
        assert_eq!(std::fs::metadata(&real).unwrap().permissions().mode() & 0o777, 0o600);
    }
}
