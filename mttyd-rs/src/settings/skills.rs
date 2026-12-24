//! The skills and commands of Claude Code (~/.claude/skills/<name>/SKILL.md, ~/.claude/commands/<name>.md) for the other
//! agents, and the skills page of each agent (Settings, Agents, an agent, Skills). Port of skills.mjs.
//! Codex and OpenCode have their own skill loaders and do not see the Claude ones. The bridges list them as slash hints, and a
//! "/name args" goes to the agent as the text of the skill. The chat shows what the user typed.

use super::common::{head, num};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::path::{Path, PathBuf};

fn list(d: &Path) -> Vec<String> {
    crate::util::safe_list(d)
}

#[derive(Clone, Debug, PartialEq)]
pub struct Entry {
    pub file: PathBuf,
    pub kind: &'static str,
}

/// Name to entry for the skills and commands in the config folders and the project. A later folder wins.
pub fn personal_skills(cwd: Option<&str>, config_dir: Option<&str>, home: &Path) -> Vec<(String, Entry)> {
    let mut out: Vec<(String, Entry)> = Vec::new();
    let mut put = |name: String, e: Entry| match out.iter_mut().find(|(n, _)| *n == name) {
        Some(x) => x.1 = e,
        None => out.push((name, e)),
    };
    let mut dirs: Vec<PathBuf> = Vec::new();
    if let Some(d) = config_dir.filter(|d| !d.is_empty()) {
        dirs.push(PathBuf::from(d));
    }
    dirs.push(home.join(".claude"));
    if let Some(c) = cwd.filter(|c| !c.is_empty()) {
        dirs.push(Path::new(c).join(".claude"));
    }
    for d in dirs {
        for name in list(&d.join("skills")) {
            let file = d.join("skills").join(&name).join("SKILL.md");
            if file.exists() {
                put(name, Entry { file, kind: "skill" });
            }
        }
        for f in list(&d.join("commands")).into_iter().filter(|f| f.ends_with(".md")) {
            put(f[..f.len() - 3].to_string(), Entry { file: d.join("commands").join(&f), kind: "command" });
        }
    }
    out
}

/// The text between the first two `---` lines of a file, when the file starts with `---\n`.
fn raw_front(text: &str) -> Option<&str> {
    let rest = text.strip_prefix("---\n")?;
    let at = rest.find("\n---")?;
    Some(&rest[..at])
}

fn unquote(s: &str) -> String {
    let s = s.strip_prefix(['"', '\'']).unwrap_or(s);
    s.strip_suffix(['"', '\'']).unwrap_or(s).to_string()
}

/// The description line of the front matter of a skill file.
pub fn describe(file: &Path) -> String {
    let Ok(text) = std::fs::read_to_string(file) else { return String::new() };
    let Some(front) = raw_front(&text) else { return String::new() };
    let mut pos = 0;
    let mut found = None;
    for line in front.split('\n') {
        if line.starts_with("description:") {
            // `\s*` of the pattern also takes line breaks: the text may start on the next line.
            let after = front[pos + "description:".len()..].trim_start();
            found = Some(after.split('\n').next().unwrap_or("").to_string());
            break;
        }
        pos += line.len() + 1;
    }
    let d = unquote(&found.unwrap_or_default());
    head(&d.split_whitespace().collect::<Vec<_>>().join(" "), 160)
}

/// The text that the agent gets for a skill or a command file.
pub fn skill_prompt(name: &str, entry: &Entry, body: &str, args: &str) -> String {
    let mut text = body;
    if let Some(rest) = body.strip_prefix("---\n") {
        if let Some(i) = rest.find("\n---") {
            text = &rest[i + 4..];
            text = text.strip_prefix('\n').unwrap_or(text);
        }
    }
    let text = text.trim();
    if entry.kind == "command" {
        return if text.contains("$ARGUMENTS") { text.replace("$ARGUMENTS", args) } else { format!("{text}{}", if args.is_empty() { String::new() } else { format!("\n\n{args}") }) };
    }
    let dir = entry.file.parent().map(|p| p.display().to_string()).unwrap_or_default();
    format!(
        "Follow the skill \"{name}\" below. Its folder is {dir}: the scripts and files that it names are there.{}\n\n{text}",
        if args.is_empty() { String::new() } else { format!("\n\nArguments: {args}") }
    )
}

/// "/name args" for a personal skill that the agent does not have itself: the text for the agent, else None.
/// `own` holds the names of the agent.
pub fn expand_slash(text: &str, skills: &[(String, Entry)], own: &[String]) -> Option<String> {
    let t = text.trim();
    let rest = t.strip_prefix('/')?;
    let n = rest.chars().take_while(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | ':' | '.' | '-')).count();
    if n == 0 {
        return None;
    }
    let name = &rest[..n];
    let after = &rest[n..];
    if !after.is_empty() && !after.starts_with(char::is_whitespace) {
        return None;
    }
    if own.iter().any(|o| o == name) {
        return None;
    }
    let entry = &skills.iter().find(|(k, _)| k == name)?.1;
    let body = std::fs::read_to_string(&entry.file).ok()?;
    Some(skill_prompt(name, entry, &body, after.trim()))
}

/// The hints for the personal skills: { name, description }, without the names in `skip`.
pub fn personal_hints(skills: &[(String, Entry)], skip: &[String]) -> Vec<Value> {
    skills.iter().filter(|(n, _)| !skip.contains(n)).map(|(n, e)| json!({ "name": n, "description": describe(&e.file) })).collect()
}

/// The skill folders of each agent, under HOME. Hermes keeps skills in category folders (one level more).
pub fn skill_dirs(harness: &str) -> &'static [&'static str] {
    match harness {
        "claude" => &[".claude/skills"],
        "codex" => &[".codex/skills", ".agents/skills"],
        "opencode" => &[".config/opencode/skills", ".config/opencode/skill"],
        // "pi" is Oh My Pi. mtty starts both with its own agent folder (PI_CODING_AGENT_DIR).
        "pi" => &[".config/mtty/omp-agent/skills"],
        "pimono" => &[".config/mtty/pi-agent/skills"],
        "hermes" => &[".hermes/skills"],
        "antigravity" => &[".gemini/config/skills", ".agents/skills", ".gemini/antigravity-cli/skills", ".gemini/skills"],
        _ => &[],
    }
}
const ALL_AGENTS: &[&str] = &["claude", "codex", "opencode", "pi", "pimono", "hermes", "antigravity"];
/// The agents that read the "only by /name" key.
pub fn command_only_agent(base: &str) -> bool {
    base == "claude"
}
const KEY: &str = "disable-model-invocation";

pub struct FrontMatter {
    pub fields: HashMap<String, String>,
    pub lines: Vec<String>,
    pub end: usize,
}

/// The front matter of a SKILL.md, or None.
pub fn front_matter(text: &str) -> Option<FrontMatter> {
    let lines: Vec<String> = text.split('\n').map(str::to_string).collect();
    if lines[0].trim() != "---" {
        return None;
    }
    let end = lines.iter().enumerate().position(|(i, l)| i > 0 && l.trim() == "---")?;
    let mut fields = HashMap::new();
    for l in &lines[1..end] {
        let Some((k, v)) = l.split_once(':') else { continue };
        let mut kc = k.chars();
        if !kc.next().is_some_and(|c| c.is_ascii_alphabetic()) || !kc.all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-') {
            continue;
        }
        fields.insert(k.to_string(), unquote(v.trim_start()).trim().to_string());
    }
    Some(FrontMatter { fields, lines, end })
}

/// The text with the "only by /name" key set (`on`) or removed. None when the file has no front matter.
pub fn with_command_only(text: &str, on: bool) -> Option<String> {
    let fm = front_matter(text)?;
    let mut head_lines: Vec<String> = fm.lines[1..fm.end].iter().filter(|l| !l.starts_with(&format!("{KEY}:"))).cloned().collect();
    if on {
        head_lines.push(format!("{KEY}: true"));
    }
    let mut all = vec!["---".to_string()];
    all.extend(head_lines);
    all.extend(fm.lines[fm.end..].iter().cloned());
    Some(all.join("\n"))
}

fn skill_of(dir: &Path, group: Option<&str>) -> Option<Value> {
    let file = dir.join("SKILL.md");
    let text = std::fs::read_to_string(&file).ok()?;
    let f = front_matter(&text).map(|x| x.fields).unwrap_or_default();
    let get = |k: &str| f.get(k).cloned().unwrap_or_default();
    let name = Some(get("name")).filter(|n| !n.is_empty()).unwrap_or_else(|| dir.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default());
    let modified = std::fs::metadata(&file).and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs_f64() * 1000.0).unwrap_or(0.0);
    Some(json!({
        "name": name, "description": get("description"), "path": file.display().to_string(), "group": group,
        "commandOnly": get(KEY).eq_ignore_ascii_case("true"), "modified": num(modified),
    }))
}

fn subdirs(d: &Path) -> Vec<PathBuf> {
    let Ok(rd) = std::fs::read_dir(d) else { return vec![] };
    rd.filter_map(|e| e.ok())
        .filter(|e| {
            let n = e.file_name().to_string_lossy().into_owned();
            !n.starts_with('.') && std::fs::metadata(e.path()).map(|m| m.is_dir()).unwrap_or(false)
        })
        .map(|e| e.path())
        .collect()
}

/// The skills of `harness` (a Claude account harness "claude_x" counts as claude), sorted by name. Each skill once.
pub fn list_skills(home: &Path, harness: &str) -> Vec<Value> {
    let key = if harness.starts_with("claude") { "claude" } else { harness };
    let mut out: Vec<Value> = Vec::new();
    let has = |out: &[Value], n: &str| out.iter().any(|s| s["name"] == n);
    for rel in skill_dirs(key) {
        for d in subdirs(&home.join(rel)) {
            if let Some(s) = skill_of(&d, None) {
                if !has(&out, s["name"].as_str().unwrap_or("")) {
                    out.push(s);
                }
                continue;
            }
            // A category folder (Hermes): its folders hold the skills.
            let group = d.file_name().map(|n| n.to_string_lossy().into_owned());
            for inner in subdirs(&d) {
                if let Some(t) = skill_of(&inner, group.as_deref()) {
                    if !has(&out, t["name"].as_str().unwrap_or("")) {
                        out.push(t);
                    }
                }
            }
        }
    }
    out.sort_by(|a, b| a["name"].as_str().unwrap_or("").to_lowercase().cmp(&b["name"].as_str().unwrap_or("").to_lowercase()));
    out
}

/// True when `file` is a SKILL.md inside a skill folder of any agent: the only files the switch may write.
pub fn is_skill_file(home: &Path, file: &str) -> bool {
    let abs = normalize(file);
    abs.ends_with("/SKILL.md") && ALL_AGENTS.iter().flat_map(|a| skill_dirs(a)).any(|rel| abs.starts_with(&format!("{}/", home.join(rel).display())))
}

/// `path.resolve` for an absolute or relative path: "." and ".." folded, no link followed.
pub fn normalize(file: &str) -> String {
    let base = if file.starts_with('/') { PathBuf::from("/") } else { std::env::current_dir().unwrap_or_default() };
    let mut parts: Vec<String> = base.components().filter_map(|c| match c {
        std::path::Component::Normal(x) => Some(x.to_string_lossy().into_owned()),
        _ => None,
    }).collect();
    for p in file.split('/') {
        match p {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            x => parts.push(x.to_string()),
        }
    }
    format!("/{}", parts.join("/"))
}

/// Sets "only by /name" on the SKILL.md `file`. Errors when the file has no front matter.
pub fn set_command_only(file: &Path, on: bool) -> anyhow::Result<()> {
    let text = std::fs::read_to_string(file)?;
    let Some(next) = with_command_only(&text, on) else { anyhow::bail!("The SKILL.md has no front matter (the lines between two ---).") };
    if next != text {
        crate::util::write_user_file(file, next.as_bytes())?;
    }
    Ok(())
}

/// The `skills` reply for `harness`.
pub fn skills_reply(home: &Path, harness: &str) -> Value {
    let base = if harness.starts_with("claude") { "claude" } else { harness };
    json!({ "t": "skills", "harness": harness, "list": list_skills(home, harness), "commandOnly": command_only_agent(base), "shared": base == "codex" || base == "opencode" })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_switch_writes_through_a_link_and_keeps_the_mode() {
        use std::os::unix::fs::PermissionsExt;
        let d = crate::settings::common::temp_dir("skill-link");
        let (real, link) = (d.join("real.md"), d.join("SKILL.md"));
        std::fs::write(&real, "---\nname: a\n---\nx\n").unwrap();
        std::fs::set_permissions(&real, std::fs::Permissions::from_mode(0o640)).unwrap();
        std::os::unix::fs::symlink(&real, &link).unwrap();
        set_command_only(&link, true).unwrap();
        assert!(link.symlink_metadata().unwrap().is_symlink());
        assert!(std::fs::read_to_string(&real).unwrap().contains("disable-model-invocation: true"));
        assert_eq!(std::fs::metadata(&real).unwrap().permissions().mode() & 0o777, 0o640);
        let _ = std::fs::remove_dir_all(&d);
    }
    use crate::settings::common::temp_dir;
    use std::fs;

    fn md(name: &str, extra: &str) -> String {
        format!("---\nname: {name}\ndescription: Does {name}.\n{extra}---\n\n# {name}\n")
    }
    fn home_with_skills() -> PathBuf {
        let home = temp_dir("skills");
        fs::create_dir_all(home.join(".claude/skills/session-end")).unwrap();
        fs::write(home.join(".claude/skills/session-end/SKILL.md"), "---\nname: session-end\ndescription: Close a work session\n---\nUpdate the handoff.\n").unwrap();
        fs::create_dir_all(home.join(".claude/commands")).unwrap();
        fs::write(home.join(".claude/commands/greet.md"), "---\ndescription: Greet\n---\nSay hello to $ARGUMENTS.\n").unwrap();
        home
    }

    #[test]
    fn skills_and_commands_are_found_with_their_kind() {
        let home = home_with_skills();
        let skills = personal_skills(None, None, &home);
        let mut keys: Vec<_> = skills.iter().map(|(k, _)| k.clone()).collect();
        keys.sort();
        assert_eq!(keys, ["greet", "session-end"]);
        let get = |n: &str| skills.iter().find(|(k, _)| k == n).unwrap().1.clone();
        assert_eq!(get("session-end").kind, "skill");
        assert_eq!(get("greet").kind, "command");
        assert_eq!(describe(&get("session-end").file), "Close a work session");
        assert_eq!(personal_hints(&skills, &["greet".to_string()]), vec![json!({ "name": "session-end", "description": "Close a work session" })]);
    }

    #[test]
    fn a_slash_name_becomes_the_text_of_the_skill_or_the_command() {
        let home = home_with_skills();
        let skills = personal_skills(None, None, &home);
        let s = expand_slash("/session-end now", &skills, &[]).unwrap();
        assert!(s.contains("Follow the skill \"session-end\""));
        assert!(s.contains("Arguments: now"));
        assert!(s.contains("Update the handoff."));
        assert!(!s.contains("description:"));
        assert_eq!(expand_slash("/greet Bob", &skills, &[]).unwrap(), "Say hello to Bob.");
        assert_eq!(skill_prompt("x", &Entry { kind: "command", file: "/a".into() }, "Do it", "now"), "Do it\n\nnow");
    }

    #[test]
    fn a_name_the_agent_has_an_unknown_name_and_plain_text_are_not_expanded() {
        let home = home_with_skills();
        let skills = personal_skills(None, None, &home);
        assert_eq!(expand_slash("/session-end", &skills, &["session-end".to_string()]), None);
        assert_eq!(expand_slash("/nope", &skills, &[]), None);
        assert_eq!(expand_slash("session-end", &skills, &[]), None);
    }

    #[test]
    fn front_matter_fields_quotes_and_none() {
        let f = front_matter("---\nname: \"a b\"\ndescription: x: y\n---\nbody").unwrap().fields;
        assert_eq!(f.get("name").unwrap(), "a b");
        assert_eq!(f.get("description").unwrap(), "x: y");
        assert!(front_matter("# no front matter").is_none());
    }

    #[test]
    fn only_by_name_is_set_set_again_removed() {
        let on = with_command_only(&md("a", ""), true).unwrap();
        assert!(on.contains("disable-model-invocation: true\n---"));
        assert_eq!(with_command_only(&on, true).unwrap(), on);
        assert_eq!(with_command_only(&on, false).unwrap(), md("a", ""));
        assert!(with_command_only("# x", true).is_none());
    }

    #[test]
    fn the_skills_of_an_agent_in_category_folders_and_the_switch_writes_only_skill_files() {
        let h = temp_dir("skills-page");
        for n in ["b", "a", "empty"] {
            fs::create_dir_all(h.join(".claude/skills").join(n)).unwrap();
        }
        fs::write(h.join(".claude/skills/b/SKILL.md"), md("b", "disable-model-invocation: true\n")).unwrap();
        fs::write(h.join(".claude/skills/a/SKILL.md"), md("a", "")).unwrap();
        fs::create_dir_all(h.join(".hermes/skills/apple/notes")).unwrap();
        fs::write(h.join(".hermes/skills/apple/notes/SKILL.md"), md("notes", "")).unwrap();
        let pairs = |v: Vec<Value>, k: &str| v.iter().map(|s| (s["name"].as_str().unwrap().to_string(), s[k].clone())).collect::<Vec<_>>();
        assert_eq!(pairs(list_skills(&h, "claude_b"), "commandOnly"), vec![("a".to_string(), json!(false)), ("b".to_string(), json!(true))]);
        assert_eq!(pairs(list_skills(&h, "hermes"), "group"), vec![("notes".to_string(), json!("apple"))]);
        assert!(list_skills(&h, "grok").is_empty());
        let file = h.join(".claude/skills/a/SKILL.md");
        assert!(is_skill_file(&h, &file.display().to_string()));
        assert!(!is_skill_file(&h, &h.join(".claude/settings.json").display().to_string()));
        assert!(!is_skill_file(&h, &format!("{}/.claude/skills/../x/SKILL.md", h.display())));
        set_command_only(&file, true).unwrap();
        assert!(fs::read_to_string(&file).unwrap().contains("disable-model-invocation: true"));
    }
}
