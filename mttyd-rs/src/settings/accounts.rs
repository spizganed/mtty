//! Accounts for the git hosts: GitHub through gh, GitLab through glab. Both CLIs come with the userland packages.
//! Port of the accounts part of server.js.

use super::common::capture;
use crate::Hub;
use anyhow::{Result, bail};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::process::Stdio;
use std::sync::{Arc, Mutex};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::process::Command;

struct Host {
    id: &'static str,
    name: &'static str,
    host: &'static str,
    cli: &'static str,
}

const HOSTS: &[Host] = &[
    Host { id: "github", name: "GitHub", host: "github.com", cli: "gh" },
    Host { id: "gitlab", name: "GitLab", host: "gitlab.com", cli: "glab" },
];
/// The login of each git host is read again after this long, or after a change of a sign-in.
const ACCOUNT_TTL: u64 = 60_000;

fn host(id: &str) -> Option<&'static Host> {
    HOSTS.iter().find(|h| h.id == id)
}

/// state: idle, waiting (device code), working, installing
#[derive(Clone, Default)]
struct Acct {
    state: String,
    code: Option<String>,
    url: Option<String>,
    error: Option<String>,
}

#[derive(Default)]
pub struct Accts {
    st: Mutex<HashMap<String, Acct>>,
    procs: Mutex<HashMap<String, u32>>,
    logins: Mutex<HashMap<String, (u64, bool, Option<String>)>>,
}

impl Accts {
    fn get(&self, id: &str) -> Acct {
        let mut a = self.st.lock().unwrap().get(id).cloned().unwrap_or_default();
        if a.state.is_empty() {
            a.state = "idle".into();
        }
        a
    }
    fn set(&self, id: &str, f: impl FnOnce(&mut Acct)) {
        let mut g = self.st.lock().unwrap();
        let a = g.entry(id.to_string()).or_default();
        if a.state.is_empty() {
            a.state = "idle".into();
        }
        f(a);
    }
}

/// `Logged in to <host> account <user>` or `... as <user>`: the user.
fn parse_user(text: &str) -> Option<String> {
    let at = text.find("Logged in to ")?;
    let mut w = text[at + 13..].split_whitespace();
    w.next()?;
    let kw = w.next()?;
    if kw != "account" && kw != "as" {
        return None;
    }
    w.next().map(str::to_string)
}

/// The one-time code of the device flow: ABCD-1234.
fn parse_code(text: &str) -> Option<String> {
    let low = text.to_lowercase();
    let at = low.find("one-time code: ")? + 15;
    let c: String = text.get(at..at + 9)?.to_string();
    let b = c.as_bytes();
    let part = |s: &[u8]| s.iter().all(|x| x.is_ascii_alphanumeric());
    (b[4] == b'-' && part(&b[..4]) && part(&b[5..])).then(|| c)
}

async fn account_login(hub: &Arc<Hub>, h: &Host, fresh: bool) -> (bool, Option<String>) {
    let a = &hub.settings.accts;
    if let Some((at, i, u)) = a.logins.lock().unwrap().get(h.id).cloned() {
        if !fresh && crate::util::now_ms() - at < ACCOUNT_TTL {
            return (i, u);
        }
    }
    let installed = capture("sh", &["-c", &format!("command -v {}", h.cli)], None, &[]).await.code == 0;
    let mut user = None;
    if installed {
        let r = capture(h.cli, &["auth", "status", "--hostname", h.host], None, &[]).await;
        if r.code == 0 {
            user = Some(parse_user(&r.text).unwrap_or_else(|| "connected".into()));
        }
        if h.id == "gitlab" && user.is_some() {
            gitlab_https().await;
        }
    }
    a.logins.lock().unwrap().insert(h.id.to_string(), (crate::util::now_ms(), installed, user.clone()));
    (installed, user)
}

pub async fn account_list(hub: &Arc<Hub>, fresh: bool) -> Vec<Value> {
    let mut out = Vec::new();
    for h in HOSTS {
        let (installed, user) = account_login(hub, h, fresh).await;
        let a = hub.settings.accts.get(h.id);
        let state = if installed || a.state == "installing" { a.state.clone() } else { "idle".into() };
        out.push(json!({ "id": h.id, "name": h.name, "host": h.host, "installed": installed, "user": user, "state": state, "code": a.code, "url": a.url, "error": a.error }));
    }
    out
}

pub async fn tell_accounts(hub: &Arc<Hub>) {
    let list = account_list(hub, true).await;
    hub.broadcast(json!({ "t": "accounts", "list": list })).await;
}

/// After a login: git uses the CLI as its credential helper, and a new install gets a git identity.
async fn after_login(id: &str) {
    if id == "github" {
        capture("gh", &["auth", "setup-git", "--hostname", "github.com"], None, &[]).await;
        let have = |key: &'static str| async move { capture("git", &["config", "--global", key], None, &[]).await.text };
        if have("user.name").await.is_empty() {
            let n = capture("gh", &["api", "user", "--jq", ".name // .login"], None, &[]).await;
            if n.code == 0 && !n.text.is_empty() {
                capture("git", &["config", "--global", "user.name", &n.text], None, &[]).await;
            }
        }
        if have("user.email").await.is_empty() {
            let e = capture("gh", &["api", "user", "--jq", "\"\\(.id)+\\(.login)@users.noreply.github.com\""], None, &[]).await;
            if e.code == 0 && !e.text.is_empty() {
                capture("git", &["config", "--global", "user.email", &e.text], None, &[]).await;
            }
        }
    } else {
        capture("git", &["config", "--global", "--replace-all", "credential.https://gitlab.com.helper", "!glab auth git-credential"], None, &[]).await;
        gitlab_https().await;
    }
}

/// glab clones with ssh unless told otherwise. A phone has no ssh key and many networks block port 22: use https.
async fn gitlab_https() {
    let now = capture("glab", &["config", "get", "git_protocol", "--host", "gitlab.com"], None, &[]).await;
    if now.text.trim() != "https" {
        capture("glab", &["config", "set", "git_protocol", "https", "--host", "gitlab.com"], None, &[]).await;
    }
}

/// GitHub: the device flow. gh prints a one-time code; the user types it at github.com/login/device. The code reaches the app at once.
pub async fn github_login(hub: &Arc<Hub>) {
    let a = &hub.settings.accts;
    let cur = a.get("github");
    if cur.state == "waiting" || cur.state == "working" {
        return;
    }
    a.set("github", |s| *s = Acct { state: "waiting".into(), code: None, url: Some("https://github.com/login/device".into()), error: None });
    let spawned = Command::new("gh")
        .args(["auth", "login", "--hostname", "github.com", "--git-protocol", "https", "--web", "--insecure-storage", "--scopes", "repo,read:org,workflow,gist"])
        .env("BROWSER", "true").env("NO_COLOR", "1").env("GH_NO_UPDATE_NOTIFIER", "1")
        .stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped()).kill_on_drop(true)
        .spawn();
    let mut child = match spawned {
        Ok(c) => c,
        Err(e) => {
            a.set("github", |s| { s.state = "idle".into(); s.code = None; s.error = Some(e.to_string()); });
            tell_accounts(hub).await;
            return;
        }
    };
    let pid = child.id().unwrap_or(0);
    a.procs.lock().unwrap().insert("github".into(), pid);
    if let Some(mut i) = child.stdin.take() {
        // "Press Enter to open github.com in your browser"
        let _ = i.write_all(b"\n").await;
        // Keep the pipe open: gh may read more.
        tokio::spawn(async move {
            let _keep = i;
            tokio::time::sleep(std::time::Duration::from_secs(3600)).await;
        });
    }
    let text = Arc::new(Mutex::new(String::new()));
    let mut readers = Vec::new();
    for mut out in [child.stdout.take().map(|o| Box::new(o) as Box<dyn tokio::io::AsyncRead + Unpin + Send>), child.stderr.take().map(|o| Box::new(o) as Box<dyn tokio::io::AsyncRead + Unpin + Send>)].into_iter().flatten() {
        let (text, hub) = (text.clone(), hub.clone());
        readers.push(tokio::spawn(async move {
            let mut b = [0u8; 2048];
            while let Ok(n) = out.read(&mut b).await {
                if n == 0 {
                    break;
                }
                let code = {
                    let mut t = text.lock().unwrap();
                    t.push_str(&String::from_utf8_lossy(&b[..n]));
                    parse_code(&t)
                };
                if let Some(c) = code {
                    if hub.settings.accts.get("github").code.as_deref() != Some(c.as_str()) {
                        hub.settings.accts.set("github", |s| s.code = Some(c));
                        tell_accounts(&hub).await;
                    }
                }
            }
        }));
    }
    let hub2 = hub.clone();
    tokio::spawn(async move {
        let status = child.wait().await;
        for r in readers {
            let _ = r.await;
        }
        let a = &hub2.settings.accts;
        {
            let mut p = a.procs.lock().unwrap();
            if p.get("github") == Some(&pid) {
                p.remove("github");
            }
        }
        let was_cancelled = a.get("github").state == "idle";
        if status.ok().and_then(|s| s.code()) == Some(0) {
            after_login("github").await;
            a.set("github", |s| { s.state = "idle".into(); s.code = None; s.error = None; });
        } else if !was_cancelled {
            let last = text.lock().unwrap().trim().lines().last().unwrap_or("").to_string();
            a.set("github", |s| { s.state = "idle".into(); s.code = None; s.error = Some(if last.is_empty() { "Sign-in failed".into() } else { last }); });
        }
        tell_accounts(&hub2).await;
    });
    tell_accounts(hub).await;
}

/// A token login: both hosts. The token goes to the CLI on stdin, never on a command line.
pub async fn token_login(hub: &Arc<Hub>, id: &str, token: &Value) -> Result<()> {
    let Some(h) = host(id) else { bail!("unknown host: {id}") };
    let Some(token) = token.as_str().filter(|t| t.chars().count() >= 8 && !t.chars().any(char::is_whitespace)) else { bail!("That is not a token") };
    let a = &hub.settings.accts;
    a.set(id, |s| { s.state = "working".into(); s.code = None; s.error = None; });
    tell_accounts(hub).await;
    let args: Vec<&str> = if id == "github" {
        vec!["auth", "login", "--hostname", h.host, "--git-protocol", "https", "--with-token", "--insecure-storage"]
    } else {
        vec!["auth", "login", "--hostname", h.host, "--stdin"]
    };
    let r = capture(h.cli, &args, Some(&format!("{token}\n")), &[]).await;
    // glab keeps a token without a check: ask the host, and remove a token that does not work.
    let ok = r.code == 0 && capture(h.cli, &["auth", "status", "--hostname", h.host], None, &[]).await.code == 0;
    if ok {
        after_login(id).await;
        a.set(id, |s| { s.state = "idle".into(); s.error = None; });
    } else {
        if r.code == 0 {
            capture(h.cli, &["auth", "logout", "--hostname", h.host], Some("y\n"), &[]).await;
        }
        let err = if r.code == 0 { "That token did not work. Check the token and its scopes.".to_string() } else { Some(r.text.lines().last().unwrap_or("").to_string()).filter(|l| !l.is_empty()).unwrap_or_else(|| "Sign-in failed".into()) };
        a.set(id, |s| { s.state = "idle".into(); s.error = Some(err); });
    }
    tell_accounts(hub).await;
    Ok(())
}

pub async fn account_logout(hub: &Arc<Hub>, id: &str) -> Result<()> {
    let Some(h) = host(id) else { bail!("unknown host: {id}") };
    let a = &hub.settings.accts;
    if let Some(pid) = a.procs.lock().unwrap().get(id).copied() {
        a.set(id, |s| s.state = "idle".into());
        unsafe { libc::kill(pid as i32, libc::SIGTERM) };
    }
    a.set(id, |s| { s.state = "idle".into(); s.code = None; s.error = None; });
    let signed_in = || async { capture(h.cli, &["auth", "status", "--hostname", h.host], None, &[]).await.code == 0 };
    let out = capture(h.cli, &["auth", "logout", "--hostname", h.host], Some("y\n"), &[]).await;
    // glab can keep a token that its logout did not remove: clear it in the config, then ask again.
    if signed_in().await && id == "gitlab" {
        capture("glab", &["config", "set", "token", "", "--host", h.host], None, &[]).await;
    }
    if signed_in().await {
        let e = Some(out.text.lines().last().unwrap_or("").to_string()).filter(|l| !l.is_empty()).unwrap_or_else(|| "Could not sign out".into());
        a.set(id, |s| s.error = Some(e));
    }
    tell_accounts(hub).await;
    Ok(())
}

pub async fn account_cancel(hub: &Arc<Hub>, id: &str) -> Result<()> {
    if host(id).is_none() {
        bail!("unknown host: {id}");
    }
    let a = &hub.settings.accts;
    a.set(id, |s| { s.state = "idle".into(); s.code = None; });
    if let Some(pid) = a.procs.lock().unwrap().get(id).copied() {
        unsafe { libc::kill(pid as i32, libc::SIGTERM) };
    }
    tell_accounts(hub).await;
    Ok(())
}

/// gh and glab come with the packages of a new userland. An older userland gets them from here.
pub async fn install_git_cli(hub: &Arc<Hub>) {
    let a = &hub.settings.accts;
    for h in HOSTS {
        a.set(h.id, |s| { s.state = "installing".into(); s.error = None; });
    }
    tell_accounts(hub).await;
    let script = "if command -v pacman >/dev/null; then pacman -S --noconfirm --needed github-cli glab\n    elif command -v dnf >/dev/null; then dnf -y install gh glab\n    else apt-get update && apt-get -y install --no-install-recommends gh glab; fi";
    let r = capture("sh", &["-c", script], None, &[]).await;
    for h in HOSTS {
        let e = if r.code == 0 { None } else { Some(r.text.lines().last().unwrap_or("").to_string()).filter(|l| !l.is_empty()).or(Some("Install failed".into())) };
        a.set(h.id, |s| { s.state = "idle".into(); s.error = e });
    }
    tell_accounts(hub).await;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_user_and_the_device_code_are_read_from_the_cli_text() {
        assert_eq!(parse_user("github.com\n  Logged in to github.com account octo (keyring)").as_deref(), Some("octo"));
        assert_eq!(parse_user("Logged in to gitlab.com as me").as_deref(), Some("me"));
        assert_eq!(parse_user("not logged in"), None);
        assert_eq!(parse_code("! First copy your one-time code: ab12-CD34\n").as_deref(), Some("ab12-CD34"));
        assert_eq!(parse_code("no code"), None);
    }
}
