//! The tool names of each agent in the names that the app draws cards for (Claude Code names: Bash, Read, Edit, ...).
//! One table for each agent, one place for all parsers and bridges. A tool that no table names keeps its real name.
//! Port of tools.js.

use regex::Regex;
use serde_json::{Map, Value, json};
use std::sync::LazyLock;

pub fn table(agent: &str) -> &'static [(&'static str, &'static str)] {
    match agent {
        "opencode" => &[("write", "Write"), ("bash", "Bash"), ("shell", "Bash"), ("read", "Read"), ("edit", "Edit"), ("glob", "Glob"), ("grep", "Grep"), ("webfetch", "WebFetch"), ("websearch", "WebSearch"), ("task", "Task"), ("subagent", "Task"), ("todowrite", "TodoWrite")],
        "hermes" => &[("terminal", "Bash"), ("read_file", "Read"), ("write_file", "Write"), ("patch", "Edit"), ("search_files", "Grep"), ("delegate_task", "Task")],
        "pi" => &[("bash", "Bash"), ("read", "Read"), ("write", "Write"), ("edit", "Edit"), ("find", "Glob"), ("grep", "Grep"), ("ls", "LS"), ("task", "Task")],
        // Codex: the function names of its rollout and of its app-server items.
        "codex" => &[("exec_command", "Bash"), ("shell", "Bash"), ("local_shell", "Bash"), ("container_exec", "Bash"), ("shell_command", "Bash"), ("view_image", "Read"), ("apply_patch", "Edit"), ("web_search", "WebSearch"), ("spawn_agent", "Task")],
        // ACP: the tool kind of the protocol. DeepSeek Harness sends kind "other" and the tool name as the title: acpTitle.
        "acp" => &[("execute", "Bash"), ("edit", "Edit"), ("read", "Read"), ("search", "Grep"), ("fetch", "WebFetch"), ("delete", "Bash"), ("move", "Bash")],
        // Antigravity: the tool names of its own transcript.
        "agy" => &[("run_command", "Bash"), ("read_file", "Read"), ("write_file", "Write"), ("search_web", "WebSearch"), ("invoke_subagent", "Task"), ("ask_question", "AskUserQuestion"), ("schedule", "CronCreate"), ("manage_task", "BashOutput")],
        "acpTitle" => &[("bash", "Bash"), ("read", "Read"), ("write", "Write"), ("edit", "Edit"), ("glob", "Glob"), ("grep", "Grep")],
        _ => &[],
    }
}

pub const AGENTS: &[&str] = &["opencode", "hermes", "pi", "codex", "acp", "agy", "acpTitle"];

/// The app name of tool `name` of `agent`, or the real name when the table has none.
pub fn tool_name(agent: &str, name: &str) -> String {
    let low = name.to_lowercase();
    table(agent).iter().find(|(k, _)| *k == low).map(|(_, v)| v.to_string()).unwrap_or_else(|| name.to_string())
}

/// True when the table of `agent` names `name`.
pub fn known_tool(agent: &str, name: &str) -> bool {
    let low = name.to_lowercase();
    table(agent).iter().any(|(k, _)| *k == low)
}

/// The input of a tool in the field names of the app cards (the Claude Code names): file_path, old_string, new_string.
pub fn tool_input(app_name: &str, input: &Map<String, Value>) -> Map<String, Value> {
    let mut out = input.clone();
    let mut rename = |from: &str, to: &str| {
        if !out.contains_key(to) {
            if let Some(v) = out.remove(from) {
                out.insert(to.into(), v);
            }
        }
    };
    if ["Read", "Write", "Edit"].contains(&app_name) {
        rename("path", "file_path");
    }
    rename("oldString", "old_string");
    rename("newString", "new_string");
    out
}

fn span_text(s: u64) -> String {
    if s < 60 {
        format!("{s} s")
    } else if s < 3600 {
        format!("{} min", (s as f64 / 60.0).round() as u64)
    } else {
        format!("{} h {:02} min", s / 3600, ((s % 3600) as f64 / 60.0).round() as u64)
    }
}

/// The CronCreate input of an Antigravity `schedule` call, for both the ACP bridge and the terminal transcript parser.
pub fn agy_schedule_input(raw: &Value, at: u64) -> Value {
    let prompt = raw.get("Prompt").and_then(Value::as_str).unwrap_or("");
    if let Some(c) = raw.get("CronExpression").filter(|v| super::headless::truthy(Some(v))) {
        return json!({ "prompt": prompt, "cron": c.as_str().map(str::to_string).unwrap_or_else(|| c.to_string()), "recurring": true });
    }
    let s = raw.get("DurationSeconds").and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|x| x.parse().ok()))).unwrap_or(0.0).max(0.0) as u64;
    let mut out = json!({ "prompt": prompt, "recurring": false, "after": span_text(s) });
    if at > 0 {
        let next = at + s * 1000;
        if next > 0 {
            out["next"] = json!(next.to_string());
        }
    }
    out
}

const DELEGATE_HARNESSES: &[&str] = &["claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes"];

struct Delegate {
    harness: String,
    role: Option<String>,
    model: Option<String>,
    effort: Option<String>,
}

fn parse_delegate_cmd(command: &str) -> Option<Delegate> {
    static HIT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?s)(?:^|[;&|(\s])mtty-delegate\s+([a-z_]+)\b(.*)").unwrap());
    let c = HIT.captures(command)?;
    let harness = c[1].to_lowercase();
    if !DELEGATE_HARNESSES.contains(&harness.as_str()) {
        return None;
    }
    let rest = c.get(2).map(|m| m.as_str()).unwrap_or("");
    let flag = |name: &str| -> Option<String> {
        let re = Regex::new(&format!(r#"--{name}(?:=|\s+)(?:"([^"]+)"|'([^']+)'|([^\s;|&]+))"#)).ok()?;
        let m = re.captures(rest)?;
        Some(m.get(1).or(m.get(2)).or(m.get(3)).map(|x| x.as_str().trim().to_string()).unwrap_or_default())
    };
    Some(Delegate { harness, role: flag("role"), model: flag("model"), effort: flag("effort") })
}

fn is_delegate_tool(name: &str) -> bool {
    name == "delegate" || name == "mcp_phone_delegate" || name.ends_with("__delegate")
}

fn set_if(o: &mut Map<String, Value>, k: &str, v: Option<String>) {
    if let Some(v) = v.filter(|v| !v.is_empty()) {
        o.insert(k.into(), json!(v));
    }
}

/// Marks each tool item that starts a subagent (`subagent: true`) and attaches its harness, model and effort when known
/// (native subagents inherit `parent_harness`; cross-harness `mtty-delegate` and MCP `delegate` carry their target harness).
/// Also links delegate result markers (`[mtty-delegate:<id>:<harness>]`).
pub fn with_subagent_marks(items: Vec<Value>, parent_harness: Option<&str>) -> Vec<Value> {
    static MARK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\[mtty-delegate:(del-[\w-]+):([a-z_]+)\]").unwrap());
    items
        .into_iter()
        .map(|mut i| {
            let Some(o) = i.as_object_mut() else { return i };
            let kind = o.get("kind").and_then(Value::as_str).unwrap_or("").to_string();
            if kind == "result" {
                if let Some(t) = o.get("text").and_then(Value::as_str) {
                    if let Some(m) = MARK.captures(t) {
                        let (id, h) = (m[1].to_string(), m[2].to_string());
                        o.insert("subagent".into(), json!(true));
                        o.insert("delegateId".into(), json!(id));
                        o.insert("harness".into(), json!(h));
                    }
                }
                return i;
            }
            if kind != "tool" {
                return i;
            }
            let name = o.get("name").and_then(Value::as_str).unwrap_or("").to_string();
            let inp = o.get("input").cloned().unwrap_or(json!({}));
            let sv = |v: &Value, k: &str| v.get(k).and_then(Value::as_str).filter(|x| !x.is_empty()).map(str::to_string);
            if is_delegate_tool(&name) {
                o.insert("subagent".into(), json!(true));
                set_if(o, "harness", sv(&inp, "harness").map(|h| h.to_lowercase()));
                set_if(o, "model", inp.get("model").filter(|v| super::headless::truthy(Some(v))).map(|v| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string())));
                set_if(o, "effort", inp.get("effort").filter(|v| super::headless::truthy(Some(v))).map(|v| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string())));
                return i;
            }
            if name == "Bash" {
                if let Some(cmd) = sv(&inp, "command") {
                    if let Some(d) = parse_delegate_cmd(&cmd) {
                        o.insert("subagent".into(), json!(true));
                        o.insert("harness".into(), json!(d.harness));
                        set_if(o, "model", d.model);
                        set_if(o, "effort", d.effort);
                        if let Some(role) = d.role.filter(|r| !r.is_empty()) {
                            if !super::headless::truthy(inp.get("description")) {
                                let mut ni = inp.clone();
                                ni["description"] = json!(role);
                                o.insert("input".into(), ni);
                            }
                        }
                        return i;
                    }
                }
            }
            if name == "Agent" || name == "Task" || super::headless::truthy(o.get("subagent")) {
                let model = sv(&Value::Object(o.clone()), "model").or_else(|| sv(&inp, "model")).or_else(|| sv(&inp, "Model"));
                let effort = sv(&Value::Object(o.clone()), "effort").or_else(|| sv(&inp, "effort"));
                let harness = sv(&Value::Object(o.clone()), "harness").or_else(|| parent_harness.filter(|h| !h.is_empty()).map(str::to_string));
                o.insert("subagent".into(), json!(true));
                set_if(o, "harness", harness);
                set_if(o, "model", model);
                set_if(o, "effort", effort);
            }
            i
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_known_tool_gets_the_app_name_in_any_case() {
        assert_eq!(tool_name("opencode", "Bash"), "Bash");
        assert_eq!(tool_name("hermes", "terminal"), "Bash");
        assert_eq!(tool_name("pi", "find"), "Glob");
        assert_eq!(tool_name("codex", "exec_command"), "Bash");
        assert_eq!(tool_name("agy", "schedule"), "CronCreate");
        assert_eq!(tool_name("agy", "manage_task"), "BashOutput");
        assert!(known_tool("acp", "execute"));
    }

    #[test]
    fn an_unknown_tool_keeps_its_real_name() {
        for a in AGENTS {
            assert_eq!(tool_name(a, "frobnicate"), "frobnicate");
        }
    }

    #[test]
    fn subagent_marks_go_on_agent_and_task_tools_only() {
        let out = with_subagent_marks(
            vec![json!({ "id": "1", "kind": "tool", "name": "Agent" }), json!({ "id": "2", "kind": "tool", "name": "Task" }), json!({ "id": "3", "kind": "tool", "name": "Bash" }), json!({ "id": "4", "kind": "text", "name": "Task" })],
            None,
        );
        assert_eq!(out.iter().map(|i| i.get("subagent") == Some(&json!(true))).collect::<Vec<_>>(), vec![true, true, false, false]);
    }

    #[test]
    fn a_delegate_command_names_its_harness() {
        let out = with_subagent_marks(vec![json!({ "id": "1", "kind": "tool", "name": "Bash", "input": { "command": "mtty-delegate codex --role \"Fix it\" --model gpt-5 do" } })], Some("claude"));
        assert_eq!(out[0]["harness"], "codex");
        assert_eq!(out[0]["model"], "gpt-5");
        assert_eq!(out[0]["input"]["description"], "Fix it");
        let r = with_subagent_marks(vec![json!({ "id": "r", "kind": "result", "text": "done [mtty-delegate:del-1a:pi]" })], None);
        assert_eq!(r[0]["delegateId"], "del-1a");
    }

    #[test]
    fn tool_input_uses_the_card_names() {
        let m = |v: Value| v.as_object().unwrap().clone();
        assert_eq!(Value::Object(tool_input("Read", &m(json!({ "path": "/a" })))), json!({ "file_path": "/a" }));
        assert_eq!(Value::Object(tool_input("Edit", &m(json!({ "path": "/a", "oldString": "x", "newString": "y" })))), json!({ "file_path": "/a", "old_string": "x", "new_string": "y" }));
        assert_eq!(Value::Object(tool_input("Bash", &m(json!({ "path": "/a" })))), json!({ "path": "/a" }));
        assert_eq!(Value::Object(tool_input("Read", &m(json!({ "file_path": "/b", "path": "/a" })))), json!({ "file_path": "/b", "path": "/a" }));
    }
}
