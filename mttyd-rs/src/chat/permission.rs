//! The card of a permission request of a chat-only agent (`can_use_tool` of claude -p and of the bridges). Pure functions:
//! tests run them on recorded payloads. Port of permission.js.

use super::text::{char_len, head};
use serde_json::{Value, json};

fn suggestion_label(u: &Value) -> String {
    let t = u.get("type").and_then(Value::as_str).unwrap_or("");
    match t {
        "addRules" => {
            let rules: Vec<String> = u
                .get("rules")
                .and_then(Value::as_array)
                .map(|a| {
                    a.iter()
                        .map(|r| {
                            let name = r.get("toolName").and_then(Value::as_str).unwrap_or("");
                            match r.get("ruleContent").and_then(Value::as_str).filter(|c| !c.is_empty()) {
                                Some(c) => format!("{name}({c})"),
                                None => name.to_string(),
                            }
                        })
                        .collect()
                })
                .unwrap_or_default();
            format!("always allow {}", rules.join(", "))
        }
        "addDirectories" => {
            let d: Vec<&str> = u.get("directories").and_then(Value::as_array).map(|a| a.iter().filter_map(Value::as_str).collect()).unwrap_or_default();
            format!("always allow access to {}", d.join(", "))
        }
        "setMode" => format!("switch to {} mode", u.get("mode").and_then(Value::as_str).unwrap_or("")),
        _ => t.to_string(),
    }
}

/// One option of a card and the answer it gives.
pub struct Choice {
    pub label: String,
    pub answer: Value,
}

pub struct Card {
    pub prompt: Value,
    pub choices: Vec<Choice>,
}

fn options(choices: &[Choice]) -> Vec<String> {
    choices.iter().map(|c| c.label.clone()).collect()
}

fn str_of(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Null => String::new(),
        x => x.to_string(),
    }
}

/// The most characters of a command or plan that a card shows. The card scrolls.
const MAX_DETAIL: usize = 20_000;

/// The text that the user approves: all of it. A longer one keeps its start and its end, and says first how much is hidden.
fn detail_text(s: &str) -> String {
    let n = char_len(s);
    if n <= MAX_DETAIL {
        return s.to_string();
    }
    let hidden = n - MAX_DETAIL;
    let start = head(s, MAX_DETAIL / 2);
    let end = &s[head(s, n - MAX_DETAIL / 2).len()..];
    format!("[Too long: {hidden} characters in the middle are hidden]\n{start}\n[… {hidden} characters hidden …]\n{end}")
}

/// The card of a request: the question, what the tool will do, and the options. `choices` maps an option to its answer.
pub fn permission_card(tool: &str, input: &Value, suggestions: &[Value]) -> Card {
    // The questions of Claude Code: the app shows a form and sends the answers back as `answers` (question -> label,
    // labels joined by a comma, or typed text).
    if tool == "AskUserQuestion" {
        if let Some(qs) = input.get("questions").and_then(Value::as_array) {
            let form: Vec<Value> = qs
                .iter()
                .map(|q| {
                    let opts: Vec<Value> = q
                        .get("options")
                        .and_then(Value::as_array)
                        .map(|a| a.iter().map(|o| json!({ "label": str_of(o.get("label").unwrap_or(&Value::Null)), "description": str_of(o.get("description").unwrap_or(&Value::Null)) })).collect())
                        .unwrap_or_default();
                    json!({
                        "question": str_of(q.get("question").unwrap_or(&Value::Null)), "header": str_of(q.get("header").unwrap_or(&Value::Null)),
                        "multi": q.get("multiSelect").and_then(Value::as_bool).unwrap_or(false), "options": opts,
                    })
                })
                .collect();
            return Card { prompt: json!({ "kind": "form", "question": "", "detail": "", "options": [], "selected": 0, "form": form }), choices: vec![] };
        }
    }
    let with_suggestions = |yes: &str, no: &str| {
        let mut c = vec![Choice { label: yes.into(), answer: json!({ "behavior": "allow" }) }];
        for u in suggestions {
            c.push(Choice { label: format!("Yes, {}", suggestion_label(u)), answer: json!({ "behavior": "allow", "updatedPermissions": [u] }) });
        }
        c.push(Choice { label: no.into(), answer: json!({ "behavior": "deny" }) });
        c
    };
    // A plan to approve (ExitPlanMode of Claude Code, the plan of Antigravity): the card shows the text of the plan, not its JSON.
    if tool == "ExitPlanMode" {
        if let Some(plan) = input.get("plan").and_then(Value::as_str) {
            let choices = with_suggestions("Yes", "No, keep planning");
            let lines: Vec<String> = plan.split('\n').map(|l| l.trim_start_matches('#').trim().to_string()).filter(|l| !l.is_empty()).collect();
            let detail = detail_text(&lines.join("\n"));
            return Card { prompt: json!({ "kind": "permission", "question": "Start with this plan?", "detail": detail, "options": options(&choices), "selected": 0 }), choices };
        }
    }
    let pick = ["command", "file_path", "url", "pattern"].iter().find_map(|k| input.get(*k).filter(|v| !v.is_null()));
    let detail_full = match pick {
        Some(v) => str_of(v),
        None => input.to_string(),
    };
    let detail = detail_text(&detail_full);
    let choices = with_suggestions("Yes", "No");
    // An ACP agent names the call by its command (Antigravity): the description then repeats the command.
    let about = input.get("description").filter(|d| crate::chat::headless::truthy(Some(d))).map(str_of).filter(|d| d.trim() != detail.trim());
    let text = [about, Some(detail)].into_iter().flatten().filter(|x| !x.is_empty()).collect::<Vec<_>>().join("\n");
    Card { prompt: json!({ "kind": "permission", "question": format!("Allow {tool}?"), "detail": text, "options": options(&choices), "selected": 0 }), choices }
}

/// Enriches a permission card with request metadata (id, tool, subagent label, decision reason, expiry).
pub fn permission_card_for(p: &super::headless::Pending, agent: Option<&str>, expires_at: Option<u64>) -> Card {
    let mut card = permission_card(&p.tool, &p.input, &p.suggestions);
    if let Value::Object(m) = &mut card.prompt {
        m.insert("id".into(), json!(p.id));
        m.insert("tool".into(), json!(p.tool));
        if let Some(label) = agent {
            m.insert("agent".into(), json!(label));
            if let Some(q) = m.get("question").and_then(Value::as_str).filter(|q| !q.is_empty()).map(str::to_string) {
                let prefixed = if label.eq_ignore_ascii_case("subagent") {
                    format!("Subagent: {q}")
                } else {
                    format!("Subagent ({label}): {q}")
                };
                m.insert("question".into(), json!(prefixed));
            }
        }
        if let Some(reason) = &p.reason {
            m.insert("reason".into(), json!(reason));
        }
        if let Some(exp) = expires_at {
            m.insert("expiresAt".into(), json!(exp));
        }
    }
    card
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_command_shows_once_when_the_description_repeats_it() {
        let card = permission_card("Bash", &json!({ "command": "date", "description": "date" }), &[]);
        assert_eq!(card.prompt["detail"], "date");
        let other = permission_card("Bash", &json!({ "command": "ls", "description": "List the files" }), &[]);
        assert_eq!(other.prompt["detail"], "List the files\nls");
    }

    #[test]
    fn a_long_command_shows_its_end_and_what_is_hidden() {
        let detail = |cmd: &str| permission_card("Bash", &json!({ "command": cmd }), &[]).prompt["detail"].as_str().unwrap().to_string();
        let cmd = format!("echo {}; rm -rf ~/x", "é".repeat(5000));
        assert_eq!(detail(&cmd), cmd);
        let huge = detail(&format!("{}; rm -rf ~/x", "é".repeat(MAX_DETAIL + 88)));
        assert!(huge.starts_with("[Too long: 100 characters in the middle are hidden]\né"), "{}", head(&huge, 80));
        assert!(huge.contains("\n[… 100 characters hidden …]\n") && huge.ends_with("é; rm -rf ~/x"));
    }

    #[test]
    fn a_plan_shows_its_text_and_keep_planning() {
        let card = permission_card("ExitPlanMode", &json!({ "plan": "# Plan\n\n## Steps\n- Make hello.txt" }), &[]);
        assert_eq!(card.prompt["question"], "Start with this plan?");
        assert_eq!(card.prompt["detail"], "Plan\nSteps\n- Make hello.txt");
        assert_eq!(card.prompt["options"], json!(["Yes", "No, keep planning"]));
        assert_eq!(card.choices[1].answer["behavior"], "deny");
    }

    #[test]
    fn suggestions_are_options() {
        let card = permission_card("Bash", &json!({ "command": "ls" }), &[json!({ "type": "addRules", "rules": [{ "toolName": "Bash", "ruleContent": "ls:*" }] })]);
        assert_eq!(card.prompt["options"], json!(["Yes", "Yes, always allow Bash(ls:*)", "No"]));
    }

    #[test]
    fn subagent_control_request_builds_enriched_permission_card() {
        let mut parser = super::super::headless::Parser::new();
        let mut none = |_: &str| vec![];
        parser.feed(
            &json!({ "type": "system", "subtype": "task_started", "task_id": "ag-9", "task_type": "local_agent", "description": "Build verifier" }).to_string(),
            &mut none,
        );
        parser.feed(
            &json!({
                "type": "control_request",
                "request_id": "r-sub",
                "request": {
                    "subtype": "can_use_tool",
                    "tool_name": "Bash",
                    "input": { "command": "cargo test --quiet" },
                    "agent_id": "ag-9",
                    "decision_reason": "Requires approval for shell execution"
                }
            })
            .to_string(),
            &mut none,
        );
        let p = &parser.state.pending["r-sub"];
        let agent = p.agent_id.as_deref().map(|id| parser.state.agents.get(id).map(String::as_str).unwrap_or("Subagent"));
        let card = permission_card_for(p, agent, Some(p.at + 300_000));
        assert_eq!(card.prompt["id"], "r-sub");
        assert_eq!(card.prompt["agent"], "Build verifier");
        assert_eq!(card.prompt["tool"], "Bash");
        assert_eq!(card.prompt["reason"], "Requires approval for shell execution");
        assert_eq!(card.prompt["detail"], "cargo test --quiet");
        assert_eq!(card.prompt["expiresAt"], p.at + 300_000);
        assert_eq!(card.prompt["question"], "Subagent (Build verifier): Allow Bash?");
        assert_eq!(card.prompt["options"], json!(["Yes", "No"]));
    }
}
