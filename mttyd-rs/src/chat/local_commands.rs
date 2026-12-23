//! Slash commands for a chat-only (headless) Claude Code window. `claude -p` answers some of them as text (/context, /cost,
//! /usage, /model, /config, /mcp, /agents, /output-style, /effort) and says "isn't available in this environment" for the
//! rest. mttyd answers those here, from files and its own state, and shows the answer as a reply in the chat. The command
//! never reaches Claude Code. Port of local-commands.js.

use super::headless::StreamState;
use super::text::{char_len, head};
use crate::util::{read_json, safe_list};
use regex::Regex;
use serde_json::Value;
use std::path::{Path, PathBuf};
use std::time::Duration;

/// What a slash command needs: the folder, the config folder of the account, the version, the stream state, the command
/// hints and the chat items (for /export).
pub struct Ctx<'a> {
    pub cwd: PathBuf,
    pub config_dir: PathBuf,
    pub version: String,
    pub state: &'a StreamState,
    pub commands: Vec<(String, String)>,
    pub items: Vec<Value>,
    pub transcript: Option<PathBuf>,
}

/// The answer of a local command. `plan`: the caller sets the plan mode (the `/plan` command).
pub struct Answer {
    pub text: String,
    pub plan: bool,
}

fn json(f: &Path) -> Option<Value> {
    let v = read_json(f);
    if v.is_null() { None } else { Some(v) }
}
fn size(f: &Path) -> u64 {
    std::fs::metadata(f).map(|m| m.len()).unwrap_or(0)
}
fn kb(n: u64) -> String {
    if n < 1024 { format!("{n} B") } else { format!("{:.1} KB", n as f64 / 1024.0) }
}
fn clip(s: &str, n: usize) -> String {
    let len = char_len(s);
    if len > n { format!("{}\n… ({} more characters)", head(s, n), len - n) } else { s.to_string() }
}

async fn sh(cmd: &str, args: &[&str], cwd: &Path) -> String {
    let run = tokio::process::Command::new(cmd).args(args).current_dir(cwd).kill_on_drop(true).output();
    match tokio::time::timeout(Duration::from_secs(8), run).await {
        Ok(Ok(o)) => {
            let out = String::from_utf8_lossy(&o.stdout).trim().to_string();
            if out.is_empty() { String::from_utf8_lossy(&o.stderr).trim().to_string() } else { out }
        }
        Ok(Err(e)) => e.to_string(),
        Err(_) => "timed out".into(),
    }
}

/// The settings files that Claude Code merges, from the broadest to the narrowest.
fn settings_files(ctx: &Ctx) -> Vec<(&'static str, PathBuf)> {
    vec![("User", ctx.config_dir.join("settings.json")), ("Project", ctx.cwd.join(".claude").join("settings.json")), ("Local", ctx.cwd.join(".claude").join("settings.local.json"))]
}

/// The commands that only the terminal of Claude Code can do. The answer names the way: a button of the app, or the terminal.
const NOTE: &[(&str, &str)] = &[
    ("rewind", "Rewind of files needs the terminal. Tap the terminal button at the top, then use /rewind there. The chat stays."),
    ("theme", "The theme of the app is in Settings, Look. Chat only has no terminal colors."),
    ("ide", "No IDE runs on this phone, so there is nothing to connect."),
    ("terminal-setup", "The terminal keys of mtty need no setup."),
    ("remote-control", "Remote Control is not supported in mtty."),
    ("resume", "Open History in the drawer to resume an earlier chat."),
    ("add-dir", "A working folder is set when the session starts. Start a new session in the folder that you need."),
    ("exit", "Close the session from the drawer."),
    ("quit", "Close the session from the drawer."),
    ("logout", "Sign out in Settings, Claude Code accounts."),
    ("tasks", "Chat only has no background task panel. A task that Claude Code starts shows as a tool card in the chat."),
];

const HANDLERS: &[&str] = &["help", "status", "memory", "permissions", "hooks", "skills", "plugin", "diff", "export", "doctor"];

/// Every name that `local_command` answers, and `login` (the caller opens the sign-in).
pub fn local_commands() -> Vec<&'static str> {
    let mut v: Vec<&str> = HANDLERS.to_vec();
    v.extend(NOTE.iter().map(|(k, _)| *k));
    v.extend(["plan", "login"]);
    v
}

/// A key of the frontmatter of a markdown file.
pub fn frontmatter(path: &Path, key: &str) -> String {
    let Ok(text) = std::fs::read_to_string(path) else { return String::new() };
    let Some(rest) = text.strip_prefix("---\n") else { return String::new() };
    let Some(end) = rest.find("\n---") else { return String::new() };
    for l in rest[..end].lines() {
        if let Some(v) = l.strip_prefix(&format!("{key}:")) {
            let v = v.trim();
            let v = v.strip_prefix(['"', '\'']).unwrap_or(v);
            let v = v.strip_suffix(['"', '\'']).unwrap_or(v);
            return v.to_string();
        }
    }
    String::new()
}

fn help(ctx: &Ctx) -> String {
    let lines: Vec<String> = ctx.commands.iter().map(|(n, d)| format!("- `/{n}`{}", if d.is_empty() { String::new() } else { format!(": {d}") })).collect();
    format!("**Commands**\n\n{}", lines.join("\n"))
}

/// The file with the account of Claude Code. The main account has it in the home folder; a sign-in of an older mtty wrote it
/// into the config folder.
fn account_file(ctx: &Ctx) -> Option<Value> {
    let own = json(&ctx.config_dir.join(".claude.json"));
    let main = ctx.config_dir.file_name().is_some_and(|n| n == ".claude").then(|| ctx.config_dir.parent()).flatten().and_then(|h| json(&h.join(".claude.json")));
    main.filter(|v| v.get("oauthAccount").is_some_and(|a| !a.is_null())).or(own)
}

fn status(ctx: &Ctx) -> String {
    let s = ctx.state;
    let account = account_file(ctx).and_then(|v| v.pointer("/oauthAccount/emailAddress").and_then(Value::as_str).map(str::to_string));
    let have: Vec<&str> = settings_files(ctx).iter().filter(|(_, f)| f.exists()).map(|(n, _)| *n).collect();
    [
        "**Status**".to_string(),
        String::new(),
        format!("- Version: {}", if ctx.version.is_empty() { "unknown" } else { &ctx.version }),
        format!("- Model: {}{}", s.model.as_deref().unwrap_or("unknown"), s.effort.as_ref().map(|e| format!(", effort {e}")).unwrap_or_default()),
        format!("- Permission mode: {}", s.permission_mode.as_deref().unwrap_or("default")),
        format!("- Session: `{}`", s.session_id.as_deref().unwrap_or("none yet")),
        format!("- Folder: `{}`", ctx.cwd.display()),
        format!("- Account: {}", account.unwrap_or_else(|| ctx.config_dir.display().to_string())),
        format!("- Settings: {}", if have.is_empty() { "none".to_string() } else { have.join(", ") }),
    ]
    .join("\n")
}

fn slug(p: &Path) -> String {
    p.display().to_string().chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '-' }).collect()
}

fn memory(ctx: &Ctx) -> String {
    let files: Vec<(&str, PathBuf)> = [
        ("User", ctx.config_dir.join("CLAUDE.md")),
        ("Project", ctx.cwd.join("CLAUDE.md")),
        ("Project (in .claude)", ctx.cwd.join(".claude").join("CLAUDE.md")),
        ("Local", ctx.cwd.join("CLAUDE.local.md")),
    ]
    .into_iter()
    .filter(|(_, f)| f.exists())
    .collect();
    let dir = ctx.config_dir.join("projects").join(slug(&ctx.cwd)).join("memory");
    let notes: Vec<String> = safe_list(&dir).into_iter().filter(|f| f.ends_with(".md")).collect();
    let mut out = vec!["**Memory**".to_string(), String::new()];
    for (name, f) in &files {
        out.push(format!("- {name}: `{}` ({})", f.display(), kb(size(f))));
    }
    if files.is_empty() {
        out.push("- No CLAUDE.md file. `/init` writes one.".into());
    }
    if !notes.is_empty() {
        out.push(String::new());
        out.push(format!("Memory notes of this project (`{}`):", dir.display()));
        for f in &notes {
            out.push(format!("- {f} ({})", kb(size(&dir.join(f)))));
        }
    }
    out.push(String::new());
    out.push("Ask Claude to change a memory file, or open it in the file viewer.".into());
    out.join("\n")
}

fn permissions(ctx: &Ctx) -> String {
    let mut out = vec!["**Permissions**".to_string(), String::new(), format!("Mode now: **{}**. The mode pill changes it.", ctx.state.permission_mode.as_deref().unwrap_or("default"))];
    for (name, f) in settings_files(ctx) {
        let Some(p) = json(&f).and_then(|v| v.get("permissions").cloned()) else { continue };
        for kind in ["allow", "ask", "deny"] {
            if let Some(a) = p.get(kind).and_then(Value::as_array).filter(|a| !a.is_empty()) {
                out.push(String::new());
                out.push(format!("{name}, {kind}:"));
                out.extend(a.iter().map(|r| format!("- `{}`", r.as_str().map(str::to_string).unwrap_or_else(|| r.to_string()))));
            }
        }
    }
    if out.len() == 3 {
        out.push(String::new());
        out.push("No allow, ask or deny rules in the settings files.".into());
    }
    out.join("\n")
}

fn hooks(ctx: &Ctx) -> String {
    let mut out = vec!["**Hooks**".to_string(), String::new()];
    let mut n = 0;
    for (name, f) in settings_files(ctx) {
        let Some(h) = json(&f).and_then(|v| v.get("hooks").and_then(Value::as_object).cloned()) else { continue };
        for (event, groups) in h {
            for g in groups.as_array().into_iter().flatten() {
                for hk in g.get("hooks").and_then(Value::as_array).into_iter().flatten() {
                    n += 1;
                    let m = g.get("matcher").and_then(Value::as_str).filter(|m| !m.is_empty()).map(|m| format!(" ({m})")).unwrap_or_default();
                    let cmd = hk.get("command").and_then(Value::as_str).or_else(|| hk.get("type").and_then(Value::as_str)).unwrap_or("undefined");
                    out.push(format!("- {event}{m}, {name}: `{}`", clip(cmd, 120)));
                }
            }
        }
    }
    if n == 0 {
        out.push("No hooks in the settings files.".into());
    }
    out.join("\n")
}

fn skills(ctx: &Ctx) -> String {
    let mut out = vec!["**Skills**".to_string(), String::new()];
    for d in [ctx.config_dir.clone(), ctx.cwd.join(".claude")] {
        for name in safe_list(&d.join("skills")) {
            let f = d.join("skills").join(&name).join("SKILL.md");
            if f.exists() {
                let desc = frontmatter(&f, "description");
                out.push(format!("- `{name}`{}", if desc.is_empty() { String::new() } else { format!(": {}", clip(&desc, 140)) }));
            }
        }
    }
    if out.len() == 2 {
        out.push("No skills found.".into());
    }
    out.join("\n")
}

fn plugin(ctx: &Ctx) -> String {
    let names: Vec<String> = json(&ctx.config_dir.join("plugins").join("installed_plugins.json")).and_then(|v| v.get("plugins").and_then(Value::as_object).map(|o| o.keys().cloned().collect())).unwrap_or_default();
    let mut out = vec!["**Plugins**".to_string(), String::new()];
    if names.is_empty() {
        out.push("No plugins installed.".into());
    } else {
        out.extend(names.iter().map(|n| format!("- {n}")));
    }
    out.push(String::new());
    out.push("Install or remove plugins in the terminal: `claude plugin`.".into());
    out.join("\n")
}

async fn diff(ctx: &Ctx<'_>) -> String {
    let status = sh("git", &["status", "-sb"], &ctx.cwd).await;
    let stat = sh("git", &["diff", "--stat", "HEAD"], &ctx.cwd).await;
    if status.to_lowercase().contains("not a git repository") {
        return "This folder is not a git repository.".into();
    }
    format!("**Changes**\n\n```\n{}\n\n{}\n```", clip(&status, 4000), clip(if stat.is_empty() { "No change since the last commit." } else { &stat }, 4000))
}

fn export(ctx: &Ctx) -> String {
    if ctx.transcript.is_none() {
        return "Nothing to export yet: send a message first.".into();
    }
    let mut out = vec!["# Claude Code chat".to_string(), String::new()];
    for i in &ctx.items {
        let text = i.get("text").and_then(Value::as_str).unwrap_or("");
        match i.get("kind").and_then(Value::as_str) {
            Some("user") => out.extend(["## You".into(), String::new(), text.to_string(), String::new()]),
            Some("text") => out.extend(["## Claude".into(), String::new(), text.to_string(), String::new()]),
            _ => {}
        }
    }
    let stamp = iso_now().replace([':', '.'], "-");
    let file = ctx.cwd.join(format!("claude-export-{}.md", &stamp[..19.min(stamp.len())]));
    match std::fs::write(&file, out.join("\n")) {
        Ok(()) => format!("Exported to `{}`", file.display()),
        Err(e) => format!("Export failed: {e}"),
    }
}

/// The time now as ISO 8601 in UTC (2026-12-03T10:00:00.000Z).
pub fn iso_now() -> String {
    let ms = crate::util::now_ms() as i64;
    let (days, rem) = (ms.div_euclid(86_400_000), ms.rem_euclid(86_400_000));
    let z = days + 719468;
    let era = z.div_euclid(146097);
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + if m <= 2 { 1 } else { 0 };
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}.{:03}Z", rem / 3_600_000, rem / 60_000 % 60, rem / 1000 % 60, rem % 1000)
}

async fn doctor(ctx: &Ctx<'_>) -> String {
    let mut checks = vec![];
    let mut ok = |name: &str, good: bool, detail: &str| checks.push(format!("- {}: {name}{}", if good { "OK" } else { "Problem" }, if detail.is_empty() { String::new() } else { format!(", {detail}") }));
    ok("Claude Code", !ctx.version.is_empty(), if ctx.version.is_empty() { "no version found" } else { &ctx.version });
    ok("Config folder", ctx.config_dir.exists(), &ctx.config_dir.display().to_string());
    for (name, f) in settings_files(ctx) {
        if f.exists() {
            let good = json(&f).is_some();
            ok(&format!("{name} settings"), good, &if good { f.display().to_string() } else { "the JSON does not parse".into() });
        }
    }
    let signed = account_file(ctx).is_some_and(|v| v.get("oauthAccount").is_some_and(|a| !a.is_null()));
    ok("Sign-in", signed, "account file");
    ok("mttyd", true, "Rust");
    let git = sh("git", &["--version"], &ctx.cwd).await;
    static NF: std::sync::LazyLock<Regex> = std::sync::LazyLock::new(|| Regex::new(r"(?i)not found|ENOENT|No such file").unwrap());
    ok("Git", !NF.is_match(&git), &git);
    format!("**Doctor**\n\n{}", checks.join("\n"))
}

/// The answer for a slash command of a chat-only window, as markdown, or None when Claude Code takes the command.
/// `/plan` has no text of its own: the caller sets the plan mode (`plan: true`) and shows the text.
pub async fn local_command(text: &str, ctx: &Ctx<'_>) -> Option<Answer> {
    static CMD: std::sync::LazyLock<Regex> = std::sync::LazyLock::new(|| Regex::new(r"^/([0-9A-Za-z_:-]+)(?:\s+([\s\S]*))?$").unwrap());
    let c = CMD.captures(text.trim())?;
    let name = c[1].to_lowercase();
    let reply = |t: String| Some(Answer { text: t, plan: false });
    match name.as_str() {
        "plan" => Some(Answer { text: "Plan mode is on. Claude Code will plan and ask before it changes files.".into(), plan: true }),
        "help" => reply(help(ctx)),
        "status" => reply(status(ctx)),
        "memory" => reply(memory(ctx)),
        "permissions" => reply(permissions(ctx)),
        "hooks" => reply(hooks(ctx)),
        "skills" => reply(skills(ctx)),
        "plugin" => reply(plugin(ctx)),
        "diff" => reply(diff(ctx).await),
        "export" => reply(export(ctx)),
        "doctor" => reply(doctor(ctx).await),
        n => NOTE.iter().find(|(k, _)| *k == n).and_then(|(_, v)| reply(v.to_string())),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn setup() -> (PathBuf, PathBuf, PathBuf) {
        let dir = std::env::temp_dir().join(format!("lc-{}-{}", std::process::id(), rand::random::<u32>()));
        let (cfg, cwd) = (dir.join("cfg"), dir.join("proj"));
        std::fs::create_dir_all(cwd.join(".claude")).unwrap();
        std::fs::create_dir_all(&cfg).unwrap();
        std::fs::write(cwd.join("CLAUDE.md"), "rules").unwrap();
        std::fs::write(cwd.join(".claude").join("settings.json"), json!({ "permissions": { "allow": ["Bash(ls:*)"], "deny": ["Read(.env)"] }, "hooks": { "Stop": [{ "hooks": [{ "type": "command", "command": "echo done" }] }] } }).to_string()).unwrap();
        (dir, cfg, cwd)
    }

    #[tokio::test]
    async fn files_and_settings_show_up_and_plan_and_export_work() {
        let (dir, cfg, cwd) = setup();
        let st = StreamState { model: Some("m".into()), permission_mode: Some("default".into()), session_id: Some("s".into()), ..Default::default() };
        let ctx = Ctx {
            cwd: cwd.clone(), config_dir: cfg, version: "2.1.319".into(), state: &st, commands: vec![("a".into(), "b".into())],
            items: vec![json!({ "kind": "user", "text": "hi" }), json!({ "kind": "text", "text": "yo" })], transcript: Some("t".into()),
        };
        let t = |s: &str| s.to_string();
        assert!(local_command("/memory", &ctx).await.unwrap().text.contains("CLAUDE.md"));
        assert!(Regex::new(r"Bash\(ls:\*\)[\s\S]*Read\(\.env\)").unwrap().is_match(&local_command("/permissions", &ctx).await.unwrap().text));
        assert!(Regex::new(r"Stop.*echo done").unwrap().is_match(&local_command("/hooks", &ctx).await.unwrap().text));
        assert!(local_command("/help", &ctx).await.unwrap().text.contains("`/a`: b"));
        assert!(local_command("/plan", &ctx).await.unwrap().plan);
        assert!(Regex::new(r"claude-export-.*\.md").unwrap().is_match(&local_command("/export", &ctx).await.unwrap().text));
        for c in ["/context", "/cost", "/model sonnet", "/compact", "hello", "/constructor", "/valueof", "/__proto__"] {
            assert!(local_command(&t(c), &ctx).await.is_none(), "{c}");
        }
        assert!(local_commands().contains(&"status"));
        let _ = std::fs::remove_dir_all(dir);
    }
}
