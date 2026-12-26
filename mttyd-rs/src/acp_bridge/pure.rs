//! The pure parts of the ACP bridge: the tool of an ACP call, results, permissions, modes, models, prompts, the replay of a
//! chat. No I/O (the prompt reads files through functions that the caller gives). Port of the "Pure:" functions of
//! acp-bridge.mjs.

use super::jsx::{decode_uri, encode_uri, jstr, jstr0, or, truthy};
use super::presets::{agy_schedule_input, known_tool, tool_name};
use regex::Regex;
use serde_json::{Map, Value, json};
use std::sync::LazyLock;

static NULL: Value = Value::Null;

/// The Claude tool name and input of an ACP tool call.
#[derive(Debug, Clone, PartialEq)]
pub struct ToolUse {
    pub name: String,
    pub input: Value,
}

fn tu(name: &str, input: Value) -> ToolUse {
    ToolUse { name: name.into(), input }
}

fn empty_obj() -> &'static Value {
    static E: LazyLock<Value> = LazyLock::new(|| json!({}));
    &E
}

/// `call.rawInput || call.args || {}`.
fn raw_of(call: &Value) -> &Value {
    or(or(&call["rawInput"], &call["args"]), empty_obj())
}

/// True when `text` starts with `word` and a non-word character (or nothing) follows: `^word\b`.
fn starts_word(text: &str, word: &str) -> bool {
    text.strip_prefix(word).is_some_and(|rest| !rest.chars().next().is_some_and(|c| c.is_ascii_alphanumeric() || c == '_'))
}

fn title_of(call: &Value) -> String {
    jstr0(or(&call["title"], &NULL))
}

fn str_or_empty(v: &Value) -> String {
    v.as_str().unwrap_or("").to_string()
}

/// The first value of `vs` that is a string.
fn first_str<'a>(vs: &[&'a Value]) -> Option<&'a str> {
    vs.iter().find_map(|v| v.as_str())
}

/// The Claude tool name and input of an ACP tool call.
pub fn tool_of(call: &Value) -> ToolUse {
    let raw = raw_of(call);
    let kind = if truthy(&call["kind"]) { jstr(&call["kind"]) } else { "other".into() };
    let path = or(or(or(or(&call["locations"][0]["path"], &raw["Path"]), &raw["AbsolutePath"]), &raw["path"]), &Value::Null);
    let path = if truthy(path) { path.clone() } else { json!("") };
    // Hermes sends its subagent tool as a command titled "delegate_task: 1 tasks: <goal>". The app shows Show Steps for Task.
    let title = title_of(call);
    if starts_word(&title, "delegate_task") {
        let d = title.strip_prefix("delegate_task:").map(|r| r.trim_start().to_string()).unwrap_or_else(|| title.clone());
        return tu("Task", json!({ "description": d }));
    }
    // Antigravity starts a subagent with invoke_subagent ({ Role, Prompt }): the subagent runs on in the background.
    if let Some(questions) = agy_questions(call) {
        return tu("AskUserQuestion", json!({ "questions": questions }));
    }
    if is_agy_subagent(call) {
        let role = if truthy(&raw["Role"]) { jstr(&raw["Role"]) } else { "Subagent".into() };
        let prompt = if truthy(&raw["Prompt"]) { jstr(&raw["Prompt"]) } else { String::new() };
        return tu("Task", json!({ "description": role, "prompt": prompt }));
    }
    // DeepSeek Harness sends kind "other" and the tool name as the title ("bash").
    if kind == "other" && known_tool("acpTitle", &title) {
        let named = tool_name("acpTitle", &title);
        let input = if truthy(&raw["path"]) && !truthy(&raw["file_path"]) {
            let mut o = raw.as_object().cloned().unwrap_or_default();
            o.insert("file_path".into(), raw["path"].clone());
            Value::Object(o)
        } else {
            raw.clone()
        };
        return ToolUse { name: named, input };
    }
    // Antigravity: a command that runs past WaitMsBeforeAsync goes on as a background task. Its result names the task.
    if is_agy_tool(call, "schedule") {
        return tu("CronCreate", agy_schedule_input(raw, call["at"].as_f64().unwrap_or(0.0)));
    }
    if is_agy_tool(call, "manage_task") {
        let id = jstr0(&raw["TaskId"]);
        return if jstr0(&raw["Action"]).to_lowercase() == "kill" {
            tu("KillShell", json!({ "shell_id": id }))
        } else {
            tu("BashOutput", json!({ "bash_id": if id.is_empty() { "all".to_string() } else { id } }))
        };
    }
    // Antigravity sends its web search with the kind of a file search.
    if is_agy_tool(call, "search_web") || (kind == "search" && truthy(&raw["query"]) && title.to_lowercase().contains("web")) {
        return tu("WebSearch", json!({ "query": raw["query"] }));
    }
    if is_agy_tool(call, "send_message") {
        return tu("SendMessage", json!({ "to": raw["Recipient"], "message": raw["Message"] }));
    }
    if is_agy_tool(call, "define_subagent") {
        return tu("Set up a helper", json!({ "description": raw["Name"], "prompt": raw["Description"] }));
    }
    if is_agy_tool(call, "manage_subagents") {
        return tu("Look at the helpers", json!({ "description": raw["Action"] }));
    }
    if kind == "execute" {
        let background = bg_task(call).is_some();
        let command = or(or(or(&raw["CommandLine"], &raw["command"]), &call["title"]), &Value::Null);
        let mut o = Map::new();
        o.insert("command".into(), if truthy(command) { command.clone() } else { json!("") });
        if truthy(&raw["toolSummary"]) { o.insert("description".into(), json!(jstr(&raw["toolSummary"]))); }
        if background { o.insert("run_in_background".into(), json!(true)); }
        let timeout_ms = super::jsx::jnum0(&raw["NotificationTimeoutSeconds"]) * 1000.0;
        if timeout_ms > 0.0 { o.insert("timeout".into(), json!(timeout_ms as u64)); }
        return tu("Bash", Value::Object(o));
    }
    let has_diff = call["content"].as_array().is_some_and(|c| c.iter().any(|x| x["type"] == "diff"));
    if kind == "edit" || has_diff {
        return edit_of(call, raw, &path);
    }
    if kind == "read" {
        return tu("Read", json!({ "file_path": path }));
    }
    let name = if known_tool("acp", &kind) {
        tool_name("acp", &kind)
    } else if truthy(&call["name"]) {
        jstr(&call["name"])
    } else if truthy(&call["title"]) {
        jstr(&call["title"])
    } else {
        kind
    };
    ToolUse { name, input: raw.clone() }
}

/// An ACP edit call as Edit (old_string, new_string), Write (content: a new file, no old text) or MultiEdit (edits: one pair
/// for each diff block). The text comes from the diff blocks of the call, else from the raw input of the agent (Antigravity
/// TargetContent/ReplacementContent, OpenCode oldString/newString, Claude-style old_string/new_string).
fn edit_of(call: &Value, raw: &Value, path: &Value) -> ToolUse {
    let diffs: Vec<&Value> = call["content"].as_array().map(|c| c.iter().filter(|x| x["type"] == "diff").collect()).unwrap_or_default();
    let file_path = diffs.first().map(|d| &d["path"]).filter(|p| truthy(p)).unwrap_or(path).clone();
    if diffs.len() > 1 {
        let edits: Vec<Value> = diffs.iter().map(|d| json!({ "old_string": str_or_empty(&d["oldText"]), "new_string": str_or_empty(&d["newText"]) })).collect();
        return tu("MultiEdit", json!({ "file_path": file_path, "edits": edits }));
    }
    let d = diffs.first();
    let old = match d {
        Some(d) => d["oldText"].as_str(),
        None => first_str(&[&raw["TargetContent"], &raw["old_string"], &raw["OldString"], &raw["oldString"]]),
    };
    let dnew = d.map(|d| &d["newText"]).unwrap_or(&NULL);
    let next_raw = first_str(&[dnew, &raw["ReplacementContent"], &raw["new_string"], &raw["NewString"], &raw["newString"], &raw["Content"], &raw["content"]]);
    // The first event of an edit call can carry only the path: the diff comes in a later update with the same id.
    if next_raw.is_none() && old.is_none() {
        return tu("Edit", json!({ "file_path": file_path }));
    }
    let next = next_raw.unwrap_or("");
    match old {
        None | Some("") => tu("Write", json!({ "file_path": file_path, "content": next })),
        Some(o) => tu("Edit", json!({ "file_path": file_path, "old_string": o, "new_string": next })),
    }
}

/// The questions of an Antigravity ask_question call in the shape of AskUserQuestion, or None.
pub fn agy_questions(call: &Value) -> Option<Value> {
    if call["name"] != "ask_question" && !starts_word(&title_of(call), "Run ask_question") {
        return None;
    }
    let list = raw_of(call)["questions"].as_array()?;
    if list.is_empty() { return None; }
    let qs: Vec<Value> = list.iter().filter(|q| q["question"].as_str().is_some_and(|s| !s.trim().is_empty())).map(|q| {
        let multi = if q.get("is_multi_select").is_some_and(|v| !v.is_null()) { truthy(&q["is_multi_select"]) } else { truthy(&q["multiSelect"]) };
        let options: Vec<Value> = q["options"].as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter()
            .filter_map(|o| if o.is_string() { o.as_str() } else { o["label"].as_str() })
            .filter(|l| !l.trim().is_empty())
            .map(|l| json!({ "label": l.trim(), "description": "" })).collect();
        json!({ "question": q["question"].as_str().unwrap_or("").trim(), "header": "", "multiSelect": multi, "options": options })
    }).collect();
    if qs.is_empty() { None } else { Some(Value::Array(qs)) }
}

/// The plan text of an Antigravity plan artifact, or None. In plan mode agy writes plan.md with write_file and
/// ArtifactMetadata.RequestFeedback true, then asks in text for an approval.
pub fn agy_plan(call: &Value) -> Option<String> {
    let raw = raw_of(call);
    let c = raw["Content"].as_str()?;
    if raw["ArtifactMetadata"]["RequestFeedback"] == true && !c.trim().is_empty() { Some(c.to_string()) } else { None }
}

/// The text of the answers of the question form (question -> label or labels).
pub fn answer_text(questions: &Value, answers: &Value) -> String {
    questions.as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter().map(|q| {
        let qt = jstr0(&q["question"]);
        let a: Vec<String> = match &answers[qt.as_str()] {
            Value::Array(l) => l.iter().map(jstr).filter(|s| !s.is_empty()).collect(),
            Value::Null => vec![],
            v => Some(jstr(v)).filter(|s| !s.is_empty()).into_iter().collect(),
        };
        format!("{qt} {}", if a.is_empty() { "(no answer)".to_string() } else { a.join(", ") })
    }).collect::<Vec<_>>().join("\n")
}

/// The ACP call is the Antigravity tool `name` (the name of its own transcript, or the title "Run <name>").
pub fn is_agy_tool(call: &Value, name: &str) -> bool {
    call["name"] == name || starts_word(&title_of(call), &format!("Run {name}"))
}

/// The checklist of Antigravity (`update_steps`), as the entries of an ACP plan. None: another call, or its input did not come yet.
pub fn agy_steps(call: &Value) -> Option<Value> {
    let steps = raw_of(call)["steps"].as_array().filter(|_| is_agy_tool(call, "update_steps"))?;
    let state = |s: &str| match s {
        "done" | "complete" | "completed" => "completed",
        "in_progress" | "running" | "active" => "in_progress",
        // The card knows no such state: the step is over, and the chat says why.
        "failed" | "skipped" => "completed",
        _ => "pending",
    };
    Some(steps.iter().map(|s| json!({ "content": jstr0(&s["title"]), "status": state(&jstr0(&s["status"])) })).collect())
}

/// The ACP tool call starts an Antigravity subagent.
pub fn is_agy_subagent(call: &Value) -> bool {
    is_agy_tool(call, "invoke_subagent")
}

static BG_TASK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"running as a background task with task id: (\S+)").unwrap());
static BG_LOG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"Task logs are available at: file://(\S+)").unwrap());

/// The id of the background task in the output of a call.
pub fn bg_task_id(text: &str) -> Option<String> {
    BG_TASK.captures(text).map(|c| c[1].to_string())
}

/// The background task of a finished Antigravity command, (id, log file), or None. agy answers a command that is still running
/// after WaitMsBeforeAsync with "Tool is running as a background task with task id: <id>" and "Task logs are available at:
/// file://<path>". The same text starts the result of `schedule`.
pub fn bg_task(call: &Value) -> Option<(String, Option<String>)> {
    if is_agy_tool(call, "schedule") { return None; }
    let text = raw_text(call);
    let id = bg_task_id(&text)?;
    let log = BG_LOG.captures(&text).map(|c| decode_uri(&c[1]));
    Some((id, log))
}

/// The output text of a call: rawOutput.output, else its text content blocks.
pub fn raw_text(call: &Value) -> String {
    if let Some(s) = call["rawOutput"]["output"].as_str() { return s.to_string(); }
    call["content"].as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter()
        .filter(|c| c["type"] == "content" && c["content"]["type"] == "text").map(|c| jstr0(&c["content"]["text"])).collect()
}

/// A scheduled job of an Antigravity `schedule` call.
#[derive(Debug, Clone, PartialEq)]
pub struct Job {
    pub id: String,
    pub next: i64,
    pub cron: Option<String>,
    pub after: Option<String>,
}

/// The scheduled job of a `schedule` call, or None for any other call. The id is the number of the task without the
/// conversation part: "c1/task-263" gives "task263".
pub fn agy_job(call: &Value) -> Option<Job> {
    if !is_agy_tool(call, "schedule") { return None; }
    let input = agy_schedule_input(raw_of(call), call["at"].as_f64().unwrap_or(0.0));
    let id = bg_task_id(&raw_text(call)).unwrap_or_else(|| jstr0(&call["toolCallId"]));
    let digits: String = id.rsplit('/').next().unwrap_or("").chars().filter(char::is_ascii_digit).collect();
    let next = super::jsx::jnum0(&input["next"]) as i64;
    let id = format!("task{}", if digits.is_empty() { "0" } else { &digits });
    Some(if input["recurring"] == true {
        Job { id, next, cron: Some(jstr0(&input["cron"])), after: None }
    } else {
        Job { id, next, cron: None, after: Some(jstr0(&input["after"])) }
    })
}

/// One step of a tool call.
pub struct Step {
    /// The call with all fields that its updates brought.
    pub call: Value,
    /// The tool_use to write (the name or the input changed), else None.
    pub use_: Option<ToolUse>,
    /// The call ended.
    pub done: bool,
}

/// One tool_call or tool_call_update `u` on the call `prev` that the bridge has (None: none yet).
pub fn tool_step(prev: Option<&Value>, u: &Value, now: i64) -> Step {
    let mut call = prev.and_then(Value::as_object).cloned().unwrap_or_default();
    for (k, v) in u.as_object().into_iter().flatten() {
        if !v.is_null() { call.insert(k.clone(), v.clone()); }
    }
    let mut call = Value::Object(call);
    if !truthy(&call["at"]) && now != 0 { call["at"] = json!(now); } // the time of the first update: a timer (schedule) counts from it
    let use_ = tool_of(&call);
    let before = prev.map(tool_of);
    let changed = before.as_ref().is_none_or(|b| *b != use_);
    let done = call["status"] == "completed" || call["status"] == "failed";
    Step { call, use_: changed.then_some(use_), done }
}

static PLAN_VARIANT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(Enter|Exit)PlanMode$").unwrap());
static PLAN_NAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(enter|exit)_plan_mode$").unwrap());
static PLAN_TITLE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^Plan mode (entered|exited)$").unwrap());

/// A tool call that only enters or leaves plan mode (Grok). The mode pill shows it; a card adds nothing.
pub fn is_plan_toggle(call: &Value) -> bool {
    let name = if truthy(&call["name"]) { jstr(&call["name"]) } else { jstr0(&call["rawInput"]["name"]) };
    PLAN_VARIANT.is_match(&jstr0(&call["rawInput"]["variant"])) || PLAN_NAME.is_match(&name) || PLAN_TITLE.is_match(&title_of(call))
}

/// The ACP option for an answer of the app. "always" (the app sends updatedPermissions) picks allow_always when the agent has it.
/// Filters strictly by polarity (`allow_*` vs `reject_*`); returns None (`cancelled`) if no same-polarity option exists.
pub fn permission_pick(options: &[Value], answer: &Value) -> Option<Value> {
    let allow = answer["behavior"] == "allow";
    let always = allow && answer["updatedPermissions"].as_array().is_some_and(|a| !a.is_empty());
    let kinds: &[&str] = if allow {
        if always { &["allow_always", "allow_once"] } else { &["allow_once", "allow_always"] }
    } else {
        &["reject_once", "reject_always"]
    };
    for k in kinds {
        if let Some(o) = options.iter().find(|x| x["kind"] == *k) { return Some(o.clone()); }
    }
    let prefix = if allow { "allow_" } else { "reject_" };
    options.iter().find(|x| x["kind"].as_str().is_some_and(|k| k.starts_with(prefix))).cloned()
}

/// The input of a permission card for the call. The card shows only the command or the path when there is one, so a blank one
/// gives way to the raw input of the agent. The title, and what a plain Yes or No does when the agent has only a standing answer
/// for it, go into the description, next to a description that the tool has itself.
pub fn permission_input(call: &Value, options: &[Value]) -> Value {
    let mut input = tool_of(call).input.as_object().cloned().unwrap_or_default();
    if ["command", "file_path"].iter().any(|k| input.get(*k).is_some_and(|v| v == "")) {
        input = raw_of(call).as_object().cloned().unwrap_or_default();
    }
    if input.get("description").is_some_and(|d| !d.is_string() && !d.is_null()) { return Value::Object(input); }
    let only_always = |kind: &str| !options.iter().any(|o| o["kind"] == format!("{kind}_once")) && options.iter().any(|o| o["kind"] == format!("{kind}_always"));
    let mut about = vec![title_of(call)];
    if input.get("command").and_then(Value::as_str) == Some(about[0].as_str()) { about.clear(); }
    if let Some(d) = input.get("description").and_then(Value::as_str) { about.push(d.to_string()); }
    if only_always("allow") { about.push("Yes allows this from now on: the agent offers no Yes for one time.".into()); }
    if only_always("reject") { about.push("No refuses this from now on: the agent offers no No for one time.".into()); }
    about.retain(|t| !t.trim().is_empty());
    about.dedup();
    if !about.is_empty() { input.insert("description".into(), json!(about.join("\n"))); }
    Value::Object(input)
}

static REDACT_BEARER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\b(Bearer\s+)[A-Za-z0-9._~+/=-]{8,}").unwrap());
static REDACT_KEYS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\b(?:sk-ant-|sk-|xai-|AIza|ghp_|gho_)[A-Za-z0-9_-]{12,}").unwrap());
static REDACT_KV: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"(?i)\b((?:api[_-]?key|access[_-]?token|auth[_-]?token|secret[_-]?key)\s*[=:]\s*["']?)([^\s"']{8,})"#).unwrap());

/// Redacts obvious bearer tokens and API keys from stderr tails before surfacing them in error messages.
pub fn redact_tokens(text: &str) -> String {
    let s = REDACT_BEARER.replace_all(text, "${1}[REDACTED]");
    let s = REDACT_KEYS.replace_all(&s, "[REDACTED]");
    REDACT_KV.replace_all(&s, "${1}[REDACTED]").into_owned()
}

/// The slash hints of an available_commands_update.
pub fn command_hints(list: &Value) -> Vec<Value> {
    list.as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter().filter(|c| truthy(&c["name"])).map(|c| {
        let n = jstr(&c["name"]);
        json!({ "name": n.strip_prefix('/').unwrap_or(&n), "description": if truthy(&c["description"]) { jstr(&c["description"]) } else { String::new() } })
    }).collect()
}

/// The text of a JSON-RPC error of an ACP agent. "Internal error" alone says nothing: the reason is in data (Hermes:
/// data.details names a lost turn and the /discard command that frees the session).
pub fn acp_error_text(err: &Value) -> String {
    let d = &err["data"];
    let why = match d {
        Value::String(s) => Some(s.clone()),
        Value::Object(_) => or(or(&d["details"], &d["message"]), &d["error"]).as_str().map(str::to_string),
        _ => None,
    };
    let msg = if truthy(&err["message"]) { jstr(&err["message"]) } else { "Error".into() };
    match why {
        Some(w) if !w.trim().is_empty() && !msg.contains(w.trim()) => format!("{msg}: {}", w.trim()),
        _ => msg,
    }
}

/// The error of a failed turn. Hermes answers only "admitted_turn_failed": the reason is the text that it streamed last, and
/// its store does not keep that text.
pub fn failed_turn_text(error: &str, last_text: &str) -> String {
    if !error.contains("admitted_turn_failed") {
        return error.to_string();
    }
    let why = last_text.trim().split("\n\n").next().unwrap_or("");
    if why.is_empty() {
        return "Hermes could not finish this turn. The reason is in ~/.hermes/logs/errors.log.".into();
    }
    if why.contains("HTTP 402") {
        return format!("This model costs more than the credit on your key allows. Pick a cheaper model, or add credit.\n{why}");
    }
    why.to_string()
}

static EXIT_FRAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^Command exited with code [0-9]+\.\s*(?:Command output:\s*)?").unwrap());

/// The output of a command without the frame of agy ("Command exited with code 0. Command output:").
pub fn strip_exit_frame(s: &str) -> String {
    EXIT_FRAME.replace(s, "").trim().to_string()
}

/// The text of the result of a finished ACP tool call.
pub fn result_text(call: &Value) -> String {
    if let Some(job) = agy_job(call) {
        return match job.cron {
            Some(c) => format!("Scheduled recurring job {} ({c})", job.id),
            None => format!("Scheduled one-shot job {} (After {})", job.id, job.after.unwrap_or_default()),
        };
    }
    if let Some((id, log)) = bg_task(call) {
        return format!("Command running in background with ID: {id}.{}", log.map(|l| format!(" Output is being written to: {l}")).unwrap_or_default());
    }
    if let Some(out) = call["rawOutput"]["output"].as_str() { return strip_exit_frame(out); }
    if call["content"].as_array().is_some_and(|c| c.iter().any(|x| x["type"] == "diff")) { return "Applied".into(); }
    // DeepSeek Harness: the output as text content blocks.
    let text = raw_text(call);
    if !text.is_empty() { return text.trim().to_string(); }
    if call["status"] == "failed" { "Failed".into() } else { String::new() }
}

/// The ACP mcpServers list (stdio servers) of a Claude-style MCP config. `which` finds the full path of a bare command.
pub fn acp_mcp_servers(config: &Value, which: &dyn Fn(&str) -> String) -> Vec<Value> {
    config["mcpServers"].as_object().into_iter().flatten().filter(|(_, s)| s["command"].is_string()).map(|(name, s)| {
        let args: Vec<Value> = s["args"].as_array().map(|a| a.iter().map(|x| json!(jstr(x))).collect()).unwrap_or_default();
        let env: Vec<Value> = s["env"].as_object().into_iter().flatten().map(|(k, v)| json!({ "name": k, "value": jstr(v) })).collect();
        json!({ "name": name, "command": which(s["command"].as_str().unwrap_or("")), "args": args, "env": env })
    }).collect()
}

/// `list` with the phone server over HTTP from mttyd (`phone`: { url, headers }) when the agent takes HTTP MCP servers.
/// Else the list stays: the phone runs as a stdio server.
pub fn with_http_phone(list: &[Value], http: bool, phone: Option<&Value>) -> Vec<Value> {
    let Some(phone) = phone.filter(|_| http) else { return list.to_vec() };
    list.iter().map(|s| {
        if s["name"] == "phone" {
            let headers: Vec<Value> = phone["headers"].as_object().into_iter().flatten().map(|(k, v)| json!({ "name": k, "value": v })).collect();
            json!({ "type": "http", "name": "phone", "url": phone["url"], "headers": headers })
        } else {
            s.clone()
        }
    }).collect()
}

/// The todos of TodoWrite (Claude Code) from the entries of an ACP plan update.
pub fn plan_todos(entries: &Value) -> Vec<Value> {
    entries.as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter().filter(|e| e["content"].is_string()).map(|e| {
        let s = e["status"].as_str().filter(|s| ["pending", "in_progress", "completed"].contains(s)).unwrap_or("pending");
        json!({ "content": e["content"], "status": s })
    }).collect()
}

/// The last `limit` bytes of `b` as text, cut at a character boundary.
fn tail_text(b: &[u8], limit: usize) -> String {
    let mut i = b.len().saturating_sub(limit);
    while i < b.len() && (b[i] & 0xc0) == 0x80 { i += 1; }
    String::from_utf8_lossy(&b[i..]).into_owned()
}

/// The output of a client terminal: the newest `limit` bytes. A chunk is kept as it came (no copy of the whole output for each
/// chunk), and old chunks go once the newer ones hold `limit` bytes. `text(max)` joins only the chunks that the newest `max`
/// bytes need. Bytes go in as they came, so a character that two chunks split is whole in the text.
pub struct TailBuffer {
    limit: usize,
    parts: std::collections::VecDeque<Vec<u8>>,
    bytes: usize,
    dropped: bool,
}

impl TailBuffer {
    pub fn new(limit: usize) -> Self {
        TailBuffer { limit, parts: Default::default(), bytes: 0, dropped: false }
    }

    pub fn push(&mut self, d: &[u8]) {
        if d.is_empty() { return; }
        let b = if d.len() > self.limit {
            self.dropped = true;
            d[d.len() - self.limit..].to_vec()
        } else {
            d.to_vec()
        };
        self.bytes += b.len();
        self.parts.push_back(b);
        while self.parts.len() > 1 && self.bytes - self.parts[0].len() >= self.limit {
            self.bytes -= self.parts.pop_front().map(|p| p.len()).unwrap_or(0);
            self.dropped = true;
        }
    }

    /// The newest `max` bytes (at most the limit) as text.
    pub fn text(&self, max: Option<usize>) -> String {
        let want = max.unwrap_or(self.limit).min(self.limit);
        let (mut n, mut take) = (0, Vec::new());
        for p in self.parts.iter().rev() {
            if n >= want { break; }
            take.push(p);
            n += p.len();
        }
        take.reverse();
        let b: Vec<u8> = take.iter().flat_map(|p| p.iter().copied()).collect();
        if b.len() > want { tail_text(&b, want) } else { String::from_utf8_lossy(&b).into_owned() }
    }

    /// Output went: more came than the limit.
    pub fn truncated(&self) -> bool {
        self.dropped || self.bytes > self.limit
    }
}

/// The ACP session `modes`, or the configOptions select of the category 'mode'.
#[derive(Debug, Clone, PartialEq)]
pub struct Modes {
    pub config: Option<String>,
    pub current: Option<String>,
    pub ids: Vec<String>,
}

/// The `currentValue` of an option as text (None when it is no string).
fn cur(v: &Value) -> Option<String> {
    v.as_str().map(str::to_string)
}

/// The modes of an ACP session (session/new or session/load result), or None. The agent names them in `modes`
/// (session/set_mode) or as a configOptions select of the category 'mode' (session/set_config_option).
pub fn modes_of(r: &Value) -> Option<Modes> {
    let m = &r["modes"];
    if let Some(a) = m["availableModes"].as_array().filter(|a| !a.is_empty()) {
        return Some(Modes { config: None, current: cur(&m["currentModeId"]), ids: a.iter().map(|x| jstr(&x["id"])).collect() });
    }
    let o = r["configOptions"].as_array()?.iter().find(|x| x["category"] == "mode" && x["type"] == "select")?;
    let list = o["options"].as_array().filter(|a| !a.is_empty())?;
    Some(Modes { config: Some(jstr0(&o["id"])), current: cur(&o["currentValue"]), ids: list.iter().map(|x| jstr(&x["value"])).collect() })
}

/// `String(v ?? '')` lower-cased with everything but a-z and 0-9 dropped.
pub fn norm(v: &str) -> String {
    v.to_lowercase().chars().filter(|c| c.is_ascii_lowercase() || c.is_ascii_digit()).collect()
}

/// The ACP mode id for a permission mode of the app (default, acceptEdits, plan, auto), or None when the agent has no such mode.
pub fn acp_mode(mode: &str, modes: Option<&Modes>) -> Option<String> {
    let modes = modes?;
    let want = norm(if mode == "manual" { "default" } else { mode });
    modes.ids.iter().find(|id| norm(id) == want).cloned()
}

/// The plan switch of an agent that keeps plan mode in a configOptions select of `category` (Codex: collaboration_mode).
#[derive(Debug, Clone, PartialEq)]
pub struct PlanOpt {
    pub id: String,
    pub current: Option<String>,
    pub values: Vec<String>,
}

pub fn plan_option_of(options: &Value, category: Option<&str>) -> Option<PlanOpt> {
    let category = category?;
    let o = options.as_array()?.iter().find(|x| x["category"] == category && x["type"] == "select")?;
    let values: Vec<String> = o["options"].as_array()?.iter().map(|x| jstr(&x["value"])).collect();
    values.iter().any(|v| v == "plan").then(|| PlanOpt { id: jstr0(&o["id"]), current: cur(&o["currentValue"]), values })
}

/// The ACP mode id for an app permission mode, through the mode names of the row of the agent (`alias`: OpenCode build).
pub fn row_mode(mode: &str, modes: Option<&Modes>, alias: &[(&str, &str)]) -> Option<String> {
    let m = alias.iter().find(|(k, _)| *k == mode).map(|(_, v)| *v).unwrap_or(mode);
    acp_mode(m, modes)
}

/// The permission mode of the app for an ACP mode id (the reverse of acp_mode). An unknown id is 'default'.
pub fn app_mode(id: &str) -> &'static str {
    match norm(id).as_str() { "acceptedits" => "acceptEdits", "plan" => "plan", "auto" => "auto", _ => "default" }
}

/// The context window of each model, from an ACP model list whose models carry it in _meta (Grok: totalContextTokens).
pub fn windows_of(models: &Value) -> Vec<(String, f64)> {
    models.as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter().filter_map(|m| {
        let id = m["modelId"].as_str().filter(|s| !s.is_empty())?;
        let w = m["_meta"]["totalContextTokens"].as_f64().filter(|w| *w > 0.0)?;
        Some((id.to_string(), w))
    }).collect()
}

/// The window sizes of the models file that the bridge saved (`contextWindow` of each entry).
pub fn saved_windows(models: &Value) -> Vec<(String, f64)> {
    models.as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter().filter_map(|m| {
        Some((m["id"].as_str().filter(|s| !s.is_empty())?.to_string(), m["contextWindow"].as_f64().filter(|w| *w > 0.0)?))
    }).collect()
}

/// The tokens in the context after one model call of Grok (its response_completed): the prompt of that call, cached or not.
pub fn grok_context_used(update: &Value) -> Option<f64> {
    let u = update.get("usage").filter(|u| truthy(u))?;
    let n = |k: &str| super::jsx::jnum0(&u[k]);
    Some(n("input_tokens") + n("cache_read_input_tokens") + n("cache_creation_input_tokens"))
}

const EFFORT_ORDER: [&str; 5] = ["low", "medium", "high", "xhigh", "max"];

/// The model choice of an ACP configOptions list (DeepSeek Harness).
#[derive(Debug, Clone, PartialEq)]
pub struct ModelOpt {
    pub id: String,
    pub current: String,
    /// `{ modelId, value, name }` each.
    pub models: Vec<Value>,
}

/// The model choice of an ACP configOptions list, or None. A value can be a JSON list ('["provider","model"]'): its id for the
/// app is "provider/model", which mttyd accepts as a model name.
pub fn model_option(options: &Value) -> Option<ModelOpt> {
    let o = options.as_array()?.iter().find(|x| x["category"] == "model" && x["type"] == "select")?;
    let id_of = |v: &Value| -> String {
        let s = jstr(v);
        match serde_json::from_str::<Value>(&s) {
            Ok(Value::Array(a)) => a.iter().map(|x| if x.is_null() { String::new() } else { jstr(x) }).collect::<Vec<_>>().join("/"),
            _ => s,
        }
    };
    let mut flat: Vec<(Value, Option<String>)> = Vec::new();
    for x in o["options"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) {
        match x["options"].as_array() {
            Some(inner) if truthy(&x["options"]) => flat.extend(inner.iter().map(|y| (y.clone(), Some(jstr0(&x["name"]))))),
            _ => flat.push((x.clone(), None)),
        }
    }
    let models = flat.iter().map(|(x, group)| {
        let name = match group { Some(g) => json!(format!("{g} · {}", jstr0(&x["name"]))), None => x["name"].clone() };
        json!({ "modelId": id_of(&x["value"]), "value": x["value"], "name": name })
    }).collect();
    Some(ModelOpt { id: jstr0(&o["id"]), current: id_of(&o["currentValue"]), models })
}

/// The thinking level choice of an ACP configOptions list (the category 'thought_level').
#[derive(Debug, Clone, PartialEq)]
pub struct EffortOpt {
    pub id: String,
    pub current: Option<String>,
    pub values: Vec<String>,
}

pub fn effort_option(options: &Value) -> Option<EffortOpt> {
    let o = options.as_array()?.iter().find(|x| x["category"] == "thought_level" && x["type"] == "select")?;
    let list = o["options"].as_array().filter(|a| !a.is_empty())?;
    Some(EffortOpt { id: jstr0(&o["id"]), current: cur(&o["currentValue"]), values: list.iter().map(|x| jstr(&x["value"])).collect() })
}

/// The value of `opt` for an effort level of the app, or None. A level above the top value (xhigh, max) takes the top value,
/// a level below the lowest (minimal) takes the lowest. The values are in order, low to high.
pub fn effort_value(level: &str, opt: Option<&EffortOpt>) -> Option<String> {
    let opt = opt?;
    if let Some(v) = opt.values.iter().find(|v| norm(v) == norm(level)) { return Some(v.clone()); }
    if ["xhigh", "max", "ultra"].contains(&level) { return opt.values.last().cloned(); }
    if ["minimal", "off"].contains(&level) { return opt.values.first().cloned(); }
    None
}

static EFFORT_SUFFIX: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(.+)-(low|medium|high|xhigh|max)$").unwrap());

/// Splits a legacy flattened Antigravity model id ("gemini-4-neon-high") into (base, effort) when `models` contains the base
/// id ("gemini-4-neon"). Otherwise (id, None).
pub fn split_model_effort(id: &str, models: &[Value]) -> (Option<String>, Option<String>) {
    if id.is_empty() { return (None, None); }
    if models.iter().any(|m| m["modelId"] == id) { return (Some(id.into()), None); }
    if let Some(c) = EFFORT_SUFFIX.captures(id) {
        if models.iter().any(|x| x["modelId"] == &c[1]) { return (Some(c[1].into()), Some(c[2].into())); }
    }
    (Some(id.into()), None)
}

/// The canonical model catalog of an ACP session/new or session/load response.
pub struct Catalog {
    pub model_config: Option<String>,
    pub models: Vec<Value>,
    pub current: Option<String>,
    pub effort_opt: Option<EffortOpt>,
}

/// When configOptions has a model select (Antigravity 1.5+, DeepSeek), prefer its clean base models and derive exact per-model
/// efforts from availableModels variants when present. Orchestrator models have no effort suffix variants -> efforts: [].
pub fn acp_model_catalog(r: &Value) -> Catalog {
    let opt = model_option(&r["configOptions"]);
    let eff = effort_option(&r["configOptions"]);
    let avail = r["models"]["availableModels"].as_array();
    let eff_values = |e: &EffortOpt| json!(e.values);
    if let Some(opt) = opt.filter(|o| !o.models.is_empty()) {
        let has = |id: &str| avail.is_some_and(|a| a.iter().any(|x| x["modelId"] == id));
        let any_variant = avail.is_some() && opt.models.iter().any(|m| EFFORT_ORDER.iter().any(|lv| has(&format!("{}-{lv}", jstr0(&m["modelId"])))));
        let models = opt.models.iter().map(|m| {
            let mut m = m.clone();
            if any_variant {
                let matched: Vec<&str> = EFFORT_ORDER.iter().copied().filter(|lv| has(&format!("{}-{lv}", jstr0(&m["modelId"])))).collect();
                m["efforts"] = json!(matched);
            } else if let Some(e) = &eff {
                m["efforts"] = eff_values(e);
            }
            m
        }).collect();
        return Catalog { model_config: Some(opt.id), models, current: Some(opt.current).filter(|c| !c.is_empty()), effort_opt: eff };
    }
    let models = avail.map(|a| a.as_slice()).unwrap_or(&[]).iter().map(|m| {
        let mut o = json!({ "modelId": m["modelId"], "name": if truthy(&m["name"]) { m["name"].clone() } else { m["modelId"].clone() } });
        if let Some(e) = &eff { o["efforts"] = eff_values(e); }
        o
    }).collect();
    Catalog { model_config: None, models, current: r["models"]["currentModelId"].as_str().filter(|s| !s.is_empty()).map(str::to_string), effort_opt: eff }
}

/// The text of a file for embedded context.
#[derive(Debug, Clone, PartialEq)]
pub enum FileText {
    /// No such file (JavaScript: undefined).
    Missing,
    /// Binary, or over 256 KB (JavaScript: null).
    Skip,
    Text(String),
}

/// The text of a file: Missing when it is no file, Skip when it is binary or over 256 KB.
pub fn file_text(path: &str) -> FileText {
    let Ok(st) = std::fs::metadata(path) else { return FileText::Missing };
    if !st.is_file() { return FileText::Missing; }
    if st.len() > 256 * 1024 { return FileText::Skip; }
    match std::fs::read(path) {
        Ok(b) if b.contains(&0) => FileText::Skip,
        Ok(b) => FileText::Text(String::from_utf8_lossy(&b).into_owned()),
        Err(_) => FileText::Missing,
    }
}

static ATTACH: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?:^|\s)@(/[^\s]+)").unwrap());

/// The ACP prompt of a message. An image goes as an image block only when the agent says it takes images
/// (promptCapabilities.image); else as a resource_link to the file, which every ACP agent takes. mttyd sends the path of its
/// kept copy. `read` gives the base64 of an image, `read_text` the text of an attached file.
pub fn prompt_of(content: &Value, caps: &Value, read: &dyn Fn(&str) -> Option<String>, read_text: &dyn Fn(&str) -> FileText) -> Vec<Value> {
    let mut prompt = Vec::new();
    for b in content.as_array().map(|a| a.as_slice()).unwrap_or(&[]) {
        if b["type"] == "text" && truthy(&b["text"]) {
            let text = jstr(&b["text"]);
            prompt.push(json!({ "type": "text", "text": text }));
            // An attached file is an "@/path" word (PROTOCOL-CHAT.md, Attachments). An agent with embeddedContext gets its text
            // too; the others get a link. A word that names no file stays only a word.
            for c in ATTACH.captures_iter(&text) {
                let path = &c[1];
                let t = read_text(path);
                if t == FileText::Missing { continue; }
                let uri = format!("file://{}", encode_uri(path));
                let name = path.rsplit('/').next().unwrap_or("");
                match t {
                    FileText::Text(t) if truthy(&caps["embeddedContext"]) => prompt.push(json!({ "type": "resource", "resource": { "uri": uri, "mimeType": "text/plain", "text": t } })),
                    _ => prompt.push(json!({ "type": "resource_link", "uri": uri, "name": name })),
                }
            }
        }
        if b["type"] != "image" || b["source"]["type"] != "path" || !truthy(&b["source"]["path"]) { continue; }
        let mime = if truthy(&b["source"]["media_type"]) { jstr(&b["source"]["media_type"]) } else { "image/png".into() };
        let path = jstr(&b["source"]["path"]);
        let data = if truthy(&caps["image"]) { read(&path) } else { None };
        match data {
            Some(d) if !d.is_empty() => prompt.push(json!({ "type": "image", "mimeType": mime, "data": d })),
            _ => prompt.push(json!({ "type": "resource_link", "uri": format!("file://{}", encode_uri(&path)), "name": path.rsplit('/').next().unwrap_or(""), "mimeType": mime })),
        }
    }
    prompt
}

/// The transcript lines (Claude format) of the replay of a resumed chat (the session/update messages that session/load sends
/// first). `line(type, message)` makes one line. Chunks of one kind in a row are one message.
pub fn replay_lines(updates: &[Value], line: &dyn Fn(&str, Value) -> Value) -> Vec<Value> {
    let mut lines = Vec::new();
    let mut cur: Option<(&'static str, String)> = None; // (user | text | thought, text)
    fn end(cur: &mut Option<(&'static str, String)>, lines: &mut Vec<Value>, line: &dyn Fn(&str, Value) -> Value) {
        if let Some((kind, text)) = cur.take() {
            let t = text.trim();
            if t.is_empty() { return; }
            lines.push(match kind {
                "user" => line("user", json!({ "role": "user", "content": t })),
                "text" => line("assistant", json!({ "role": "assistant", "content": [{ "type": "text", "text": text }] })),
                _ => line("assistant", json!({ "role": "assistant", "content": [{ "type": "thinking", "thinking": t }] })),
            });
        }
    }
    let mut tools: Vec<(String, Value)> = Vec::new();
    for u in updates {
        let kind = match u["sessionUpdate"].as_str() {
            Some("user_message_chunk") => Some("user"),
            Some("agent_message_chunk") => Some("text"),
            Some("agent_thought_chunk") => Some("thought"),
            _ => None,
        };
        if let Some(kind) = kind {
            if cur.as_ref().map(|c| c.0) != Some(kind) {
                end(&mut cur, &mut lines, line);
                cur = Some((kind, String::new()));
            }
            if let Some(c) = cur.as_mut() { c.1.push_str(&jstr0(&u["content"]["text"])); }
        } else if u["sessionUpdate"] == "tool_call" || u["sessionUpdate"] == "tool_call_update" {
            end(&mut cur, &mut lines, line);
            let id = jstr0(&u["toolCallId"]);
            let pos = tools.iter().position(|(k, _)| *k == id);
            let step = tool_step(pos.map(|p| &tools[p].1), u, 0);
            match pos { Some(p) => tools[p].1 = step.call.clone(), None => tools.push((id.clone(), step.call.clone())) }
            if let Some(use_) = &step.use_ {
                lines.push(line("assistant", json!({ "role": "assistant", "content": [{ "type": "tool_use", "id": u["toolCallId"], "name": use_.name, "input": use_.input }] })));
            }
            if step.done {
                tools.retain(|(k, _)| *k != id);
                lines.push(line("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": u["toolCallId"], "content": result_text(&step.call), "is_error": step.call["status"] == "failed" }] })));
            }
        }
    }
    end(&mut cur, &mut lines, line);
    lines
}

#[cfg(test)]
mod tests;
