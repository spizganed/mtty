//! Headless Claude Code: `claude -p --input-format stream-json --output-format stream-json`. Pure functions, no I/O.
//! The process writes one JSON object for each line. A parser keeps the state of one session between lines.
//! Port of headless.js.

use super::text::{char_len, head};
use crate::util::now_ms;
use indexmap::{IndexMap, IndexSet};
use serde_json::{Map, Value, json};
use std::collections::{HashMap, HashSet};

fn s<'a>(v: &'a Value, k: &str) -> Option<&'a str> {
    v.get(k).and_then(Value::as_str)
}

/// A JavaScript-like string of a value: a string as it is, a number in its digits, null and undefined as "".
fn js_str(v: Option<&Value>) -> String {
    match v {
        None | Some(Value::Null) => String::new(),
        Some(Value::String(x)) => x.clone(),
        Some(x) => x.to_string(),
    }
}

/// A JavaScript `Number(x) || 0` of a value.
fn js_num(v: Option<&Value>) -> f64 {
    match v {
        Some(Value::Number(n)) => n.as_f64().unwrap_or(0.0),
        Some(Value::String(x)) => x.trim().parse().unwrap_or(0.0),
        Some(Value::Bool(true)) => 1.0,
        _ => 0.0,
    }
}

/// The readable part of a turn error. A provider error often comes as JSON after a prefix
/// ("Internal error: turn failed: 429: {"message":"Provider returned error","metadata":{"raw":"... is rate-limited ..."}}").
/// The chat shows the prefix and the most specific message of the JSON (metadata.raw, else error.message, else message).
/// Other text stays as it is.
pub fn plain_error(t: &str) -> String {
    let Some(at) = t.find('{') else { return t.to_string() };
    let Ok(j) = serde_json::from_str::<Value>(&t[at..]) else { return t.to_string() };
    let pick = |v: Option<&Value>| v.and_then(Value::as_str).map(str::trim).filter(|x| !x.is_empty()).map(str::to_string);
    let msg = pick(j.pointer("/metadata/raw"))
        .or_else(|| pick(j.pointer("/error/metadata/raw")))
        .or_else(|| pick(j.pointer("/error/message")))
        .or_else(|| pick(j.get("message")))
        .or_else(|| pick(j.get("error")));
    let Some(msg) = msg else { return t.to_string() };
    let h = t[..at].trim_end_matches(|c: char| c.is_whitespace() || c == ':');
    if h.is_empty() { msg } else { format!("{h}: {msg}") }
}

/// Why a request failed and goes again, in a few words. Claude Code sends error_status (null: no answer at all, the
/// network or the server is down) and a kind (rate_limit, server_error, ...). The bridges send a message.
pub fn retry_cause(e: &Value) -> Option<String> {
    let status = e.get("error_status").and_then(Value::as_f64);
    let err = e.get("error");
    let kind = err.and_then(Value::as_str);
    if status == Some(429.0) || kind == Some("rate_limit") {
        return Some("Rate limited".into());
    }
    if status == Some(529.0) {
        return Some("The service is overloaded".into());
    }
    if let Some(st) = status.filter(|x| *x >= 500.0) {
        return Some(format!("Server error {st}"));
    }
    if status == Some(401.0) || status == Some(403.0) || kind == Some("authentication_failed") {
        return Some("Sign-in refused".into());
    }
    let no_err = err.is_none_or(Value::is_null) || matches!(kind, Some("unknown" | "server_error"));
    if status.is_none() && no_err && e.get("error_status").is_some() {
        return Some("No connection to the service".into());
    }
    let raw = js_str(err);
    let text = plain_error(&raw).split_whitespace().collect::<Vec<_>>().join(" ");
    if text.is_empty() {
        return None;
    }
    Some(if char_len(&text) > 80 { format!("{}…", head(&text, 79)) } else { text })
}

/// One image of a user message: base64 bytes for `claude -p`, or a path for a bridge (it makes the agent's own input).
pub struct Image {
    pub mime: String,
    pub data: Option<String>,
    pub path: Option<String>,
}

/// One user message for the stdin of the process. `uuid` names the message: Claude Code reports its command_lifecycle by
/// it, and cancel_async_message withdraws it while it waits.
pub fn user_message(text: &str, images: &[Image], uuid: Option<&str>) -> Value {
    let mut content: Vec<Value> = images
        .iter()
        .map(|i| match &i.path {
            Some(p) => json!({ "type": "image", "source": { "type": "path", "path": p, "media_type": i.mime } }),
            None => json!({ "type": "image", "source": { "type": "base64", "media_type": i.mime, "data": i.data } }),
        })
        .collect();
    if !text.is_empty() {
        content.push(json!({ "type": "text", "text": text }));
    }
    let mut m = json!({ "type": "user", "message": { "role": "user", "content": content } });
    if let Some(u) = uuid {
        m["uuid"] = json!(u);
    }
    m
}

/// One JSON line for the input of an agent process. U+2028 and U+2029 are valid raw in JSON, but the line readers of the
/// bridges (Node readline) end a line there: they go escaped.
pub fn json_line(message: &Value) -> String {
    message.to_string().replace('\u{2028}', "\\u2028").replace('\u{2029}', "\\u2029") + "\n"
}

/// A control request: the SDK protocol of the process (interrupt, set_model, set_permission_mode).
pub fn control_request(id: &str, request: Value) -> Value {
    json!({ "type": "control_request", "request_id": id, "request": request })
}

/// The answer to a `can_use_tool` request of the process. `answer` is { behavior, updatedInput?, updatedPermissions?, message? }.
pub fn permission_answer(request_id: &str, answer: &Value) -> Value {
    let response = if s(answer, "behavior") == Some("allow") {
        let mut r = json!({ "behavior": "allow", "updatedInput": answer.get("updatedInput").filter(|v| !v.is_null()).cloned().unwrap_or(json!({})) });
        if let Some(p) = answer.get("updatedPermissions").filter(|v| !v.is_null() && *v != &Value::Bool(false)) {
            r["updatedPermissions"] = p.clone();
        }
        r
    } else {
        let msg = s(answer, "message").filter(|m| !m.is_empty()).unwrap_or("Denied in the app");
        json!({ "behavior": "deny", "message": msg })
    };
    json!({ "type": "control_response", "response": { "subtype": "success", "request_id": request_id, "response": response } })
}

/// A permission request of the process that waits for the app.
#[derive(Clone, Debug)]
pub struct Pending {
    pub id: String,
    pub tool: String,
    pub input: Value,
    pub suggestions: Vec<Value>,
    pub at: u64,
    /// The subagent that asks (its task id). None: the main turn.
    pub agent_id: Option<String>,
    pub tool_use_id: Option<String>,
    pub reason: Option<String>,
}

/// A scheduled job of the process (CronCreate, or a timer of an ACP bridge).
#[derive(Clone, Debug)]
pub struct Cron {
    pub tool: String,
    pub task_id: Option<String>,
    pub once: bool,
    pub next: f64,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Retry {
    pub attempt: f64,
    pub max: Option<f64>,
    pub error: String,
    pub cause: Option<String>,
    pub until: Option<u64>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct ToolLive {
    pub id: String,
    pub text: String,
}

/// The state of one headless session.
#[derive(Default, Debug, Clone)]
pub struct StreamState {
    pub busy: bool,
    pub since: u64,
    pub tokens: u64,
    pub session_id: Option<String>,
    pub model: Option<String>,
    pub permission_mode: Option<String>,
    /// The mode change that the agent has not answered yet: its request id and the mode before it.
    pub mode_before: Option<(String, Option<String>)>,
    pub live: String,
    pub think: String,
    pub tool_live: Option<ToolLive>,
    /// { fiveHour, sevenDay, extra } in the form of the status line.
    pub limits: Option<Value>,
    pub limits_at: u64,
    pub effort: Option<String>,
    pub usage: Option<Value>,
    pub last_usage: Option<Value>,
    pub last_usage_at: Option<u64>,
    pub model_usage: Option<Value>,
    pub cache_ttl: Option<String>,
    pub cost: Option<Value>,
    pub commands: Vec<Value>,
    pub pending: IndexMap<String, Pending>,
    pub error: Option<String>,
    pub errors: u64,
    pub error_at: u64,
    /// Frozen parsed reset timestamp (seconds) for the current `error`, so relative waits ("try again in 5m") don't drift.
    pub frozen_limit: Option<(String, Option<i64>)>,
    /// Successful turns (`result` with `is_error != true`), used to clear stale limit waits/dismissals.
    pub ok_turns: u64,
    /// The background shells that still run (task id -> tool use id), and every Bash task (see track_shells).
    pub bg: IndexMap<String, Value>,
    pub tasks: HashMap<String, Value>,
    /// Running background/local subagents (task id -> label).
    pub agents: HashMap<String, String>,
    /// The task of each running subagent by the id of the tool call that started it: a Stop in the app names the call.
    pub agent_calls: HashMap<String, String>,
    /// The scheduled jobs of this process (job id -> job), see track_crons.
    pub crons: IndexMap<String, Cron>,
    /// A reply of the agent came in this turn, after the last user message.
    pub turn_seen: bool,
    /// The process took a Stop, and the turns that began after one: such a turn is not the one that the user stopped.
    pub stop_taken: bool,
    pub after_stop: u64,
    pub retry: Option<Retry>,
    /// The turns that ended (a turn that the user stopped does not count), and the last text reply of the agent.
    pub turns: u64,
    pub reply: String,
    /// Message uuid -> its last command_lifecycle state: queued, started, completed or cancelled.
    pub cmd: HashMap<String, String>,
    /// The tool calls with no result yet, the time of the last line and of the last message that mttyd sent.
    pub running: IndexSet<String>,
    /// How many tool calls began (those of helpers too), and the ids of the calls of the agent itself in this turn.
    pub calls: u64,
    pub steps: HashSet<String>,
    /// The process took the Stop of the step limit (this many steps), and its turn has not ended yet.
    pub pausing: Option<u64>,
    /// The last turn ended by the step limit: see [StreamState::paused].
    pub paused: Option<u64>,
    pub last_at: u64,
    pub sent_at: u64,
    /// A bridge signs the agent in over ACP: the link of the sign-in page.
    pub auth: Option<(String, String)>,
}

/// The tool call ids of the scheduled jobs that are still due at `now`: a one-shot job that fired is gone.
pub fn cron_tools(st: &StreamState, now: u64) -> Vec<String> {
    st.crons.values().filter(|j| !j.once || j.next > now as f64).map(|j| j.tool.clone()).collect()
}

/// What one line changes: chat items (a block that grows has the id "live" or "live-think"), the end of a turn, a control request.
#[derive(Default, Debug)]
#[allow(dead_code)] // the reader takes only the new state; the tests check what a line gave
pub struct Fed {
    pub items: Vec<Value>,
    pub done: bool,
    pub control: Option<Value>,
}

/// The parser of one headless stream. `chat_items` turns an assistant or user line into items (the transcript parser:
/// both have the same shape).
pub struct Parser {
    pub state: StreamState,
}

impl Default for Parser {
    fn default() -> Self {
        Self::new()
    }
}

impl Parser {
    pub fn new() -> Self {
        Parser { state: StreamState::default() }
    }

    fn tool_began(&mut self, id: String, own: bool) {
        let st = &mut self.state;
        st.calls += 1;
        if own {
            st.steps.insert(id.clone());
        }
        st.running.insert(id);
    }

    /// The tool calls that run now: a long command sends no line, and that silence is no fault of the service.
    fn track_tools(&mut self, e: &Value) {
        let st = &mut self.state;
        let t = s(e, "type");
        if t == Some("result") {
            st.running.clear();
            st.steps.clear();
            return;
        }
        // An ACP bridge writes its tool calls to the transcript, not to the stream: it names the calls that run in system lines.
        if t == Some("system") && s(e, "subtype") == Some("tool_started") && e.get("tool_use_id").is_some_and(|v| !v.is_null() && v != "") {
            self.tool_began(js_str(e.get("tool_use_id")), true);
            return;
        }
        if t == Some("system") && s(e, "subtype") == Some("tool_ended") {
            st.running.shift_remove(&js_str(e.get("tool_use_id")));
            return;
        }
        let Some(c) = e.pointer("/message/content").and_then(Value::as_array) else { return };
        // The calls of a helper name the call that started it.
        let own = !truthy(e.get("parent_tool_use_id"));
        for b in c {
            if t == Some("assistant") && s(b, "type") == Some("tool_use") {
                if let Some(id) = s(b, "id").filter(|x| !x.is_empty()) {
                    self.tool_began(id.to_string(), own);
                }
            }
            if t == Some("user") && s(b, "type") == Some("tool_result") {
                self.state.running.shift_remove(&js_str(b.get("tool_use_id")));
            }
        }
    }

    /// Background shells (Bash with run_in_background). Claude Code counts them in its footer, which chat only has not: the
    /// stream says it with system frames. task_started names the shell (is_backgrounded), task_updated and task_notification
    /// end it. A shell outlives its turn.
    fn track_shells(&mut self, e: &Value) {
        let st = &mut self.state;
        if s(e, "type") != Some("system") {
            return;
        }
        let Some(task) = e.get("task_id").filter(|v| !v.is_null() && *v != "" && *v != &Value::Bool(false)).map(|v| js_str(Some(v))) else { return };
        let tool = e.get("tool_use_id").cloned().unwrap_or(Value::Null);
        match s(e, "subtype") {
            Some("task_started") if s(e, "task_type") == Some("local_bash") => {
                st.tasks.insert(task.clone(), tool.clone());
                if truthy(e.get("is_backgrounded")) {
                    st.bg.insert(task, tool);
                }
            }
            Some("task_started") if s(e, "task_type") == Some("local_agent") => {
                let label = s(e, "description")
                    .map(str::trim)
                    .filter(|x| !x.is_empty())
                    .or_else(|| s(e, "subagent_type").map(str::trim).filter(|x| !x.is_empty()))
                    .unwrap_or("subagent");
                if let Some(call) = tool.as_str().filter(|c| !c.is_empty()) {
                    st.agent_calls.insert(call.to_string(), task.clone());
                }
                st.agents.insert(task, label.to_string());
            }
            Some("task_updated") => {
                let status = e.pointer("/patch/status").and_then(Value::as_str).filter(|x| !x.is_empty());
                if let Some(x) = status.filter(|x| *x != "running" && *x != "pending") {
                    let _ = x;
                    st.bg.shift_remove(&task);
                    st.tasks.remove(&task);
                    st.agents.remove(&task);
                    st.agent_calls.retain(|_, t| *t != task);
                } else if truthy(e.pointer("/patch/is_backgrounded")) {
                    if let Some(t) = st.tasks.get(&task).cloned() {
                        st.bg.insert(task, t);
                    }
                }
            }
            Some("task_notification") => {
                st.bg.shift_remove(&task);
                st.tasks.remove(&task);
                st.agents.remove(&task);
                st.agent_calls.retain(|_, t| *t != task);
            }
            _ => {}
        }
    }

    /// A request ends with the result of its tool call, or with the subagent that asked. The answers go to the input pipe, not
    /// to the stream: a mttyd restart reads the stream from the start and must not show the answered requests again.
    /// Runs after `track_shells`, which drops an ended subagent from `agents`.
    fn track_pending(&mut self, e: &Value) {
        let st = &mut self.state;
        if st.pending.is_empty() {
            return;
        }
        if s(e, "type") == Some("system") {
            if let Some(task) = s(e, "task_id").filter(|t| matches!(s(e, "subtype"), Some("task_updated" | "task_notification")) && !st.agents.contains_key(*t)) {
                st.pending.retain(|_, p| p.agent_id.as_deref() != Some(task));
            }
        }
        if s(e, "type") == Some("user") {
            for b in e.pointer("/message/content").and_then(Value::as_array).into_iter().flatten().filter(|b| s(b, "type") == Some("tool_result")) {
                if let Some(id) = s(b, "tool_use_id") {
                    st.pending.retain(|_, p| p.tool_use_id.as_deref() != Some(id));
                }
            }
        }
    }

    fn delete_cron(&mut self, id: &str) {
        if id.is_empty() {
            return;
        }
        let crons = &mut self.state.crons;
        crons.shift_remove(id);
        let path_like = id.contains('/') || id.as_bytes().get(..4).is_some_and(|b| b.eq_ignore_ascii_case(b"task"));
        let digits: String = id.rsplit('/').next().unwrap_or("").chars().filter(char::is_ascii_digit).collect();
        let named = format!("task{digits}");
        crons.retain(|k, v| !(v.task_id.as_deref() == Some(id) || (v.task_id.is_none() && path_like && *k == named)));
    }

    /// Scheduled jobs (CronCreate). The stream has no frame for them: the result of CronCreate names the job, CronDelete
    /// ends it. A job lives only as long as this process; a one-shot job ends when it fired.
    fn track_crons(&mut self, e: &Value) {
        let t = s(e, "type");
        // An ACP bridge (Antigravity `schedule`) says it with a frame: a timer that fires once at `next` (ms), or recurring.
        if t == Some("system") && s(e, "subtype") == Some("cron_scheduled") && truthy(e.get("id")) {
            let task_id = e.get("task_id").filter(|v| truthy(Some(v))).map(|v| js_str(Some(v)));
            let job = Cron { tool: js_str(e.get("tool_use_id")), task_id, once: e.get("once") != Some(&Value::Bool(false)), next: js_num(e.get("next")) };
            self.state.crons.insert(js_str(e.get("id")), job);
            return;
        }
        if t == Some("system") && s(e, "subtype") == Some("cron_cancelled") {
            let id = e.get("id").filter(|v| truthy(Some(v))).or_else(|| e.get("task_id").filter(|v| truthy(Some(v))));
            self.delete_cron(&js_str(id));
            return;
        }
        let Some(c) = e.pointer("/message/content").and_then(Value::as_array) else { return };
        for b in c {
            if t == Some("assistant") && s(b, "type") == Some("tool_use") && s(b, "name") == Some("CronDelete") {
                self.delete_cron(&js_str(b.pointer("/input/id")));
            }
            if t == Some("assistant") && s(b, "type") == Some("tool_use") && s(b, "name") == Some("KillShell") {
                self.delete_cron(&js_str(b.pointer("/input/shell_id")));
            }
            let r = e.get("tool_use_result");
            if t == Some("user") && s(b, "type") == Some("tool_result") {
                if let Some(r) = r.filter(|r| truthy(r.get("id")) && truthy(r.get("humanSchedule"))) {
                    let job = Cron { tool: js_str(b.get("tool_use_id")), task_id: None, once: r.get("recurring") == Some(&Value::Bool(false)), next: js_num(r.get("nextFireAt")) };
                    self.state.crons.insert(js_str(r.get("id")), job);
                }
            }
        }
    }

    /// Takes a line of stdout and returns what it changes. `chat_items` parses an assistant or user line.
    pub fn feed(&mut self, line: &str, chat_items: &mut dyn FnMut(&str) -> Vec<Value>) -> Fed {
        let Ok(e) = serde_json::from_str::<Value>(line) else { return Fed::default() };
        if !e.is_object() {
            return Fed::default();
        }
        // The time of the last line: a turn with no line for a long time and no tool that runs shows how long the agent is silent.
        self.state.last_at = now_ms();
        self.track_shells(&e);
        self.track_crons(&e);
        self.track_tools(&e);
        self.track_pending(&e);
        let st = &mut self.state;
        match s(&e, "type").unwrap_or("") {
            "command_lifecycle" => {
                if let Some(u) = s(&e, "command_uuid").filter(|u| !u.is_empty()) {
                    if st.cmd.len() > 200 {
                        st.cmd.clear();
                    }
                    st.cmd.insert(u.to_string(), js_str(e.get("state")));
                }
                Fed::default()
            }
            "system" => {
                let sub = s(&e, "subtype").unwrap_or("");
                // A bridge signs the agent in over ACP: the link of the sign-in page (null: the sign-in ended).
                if sub == "auth" {
                    st.auth = e.get("url").filter(|v| truthy(Some(v))).map(|u| (js_str(Some(u)), js_str(e.get("method"))));
                }
                if sub == "init" {
                    st.auth = None;
                    st.session_id = s(&e, "session_id").map(str::to_string);
                    st.model = s(&e, "model").map(str::to_string);
                    st.permission_mode = s(&e, "permissionMode").map(str::to_string);
                    if let Some(x) = s(&e, "effort").filter(|x| !x.is_empty()) {
                        st.effort = Some(x.into());
                    }
                    st.commands = e.get("slash_commands").and_then(Value::as_array).cloned().unwrap_or_default();
                }
                // A request that failed and goes again (Claude Code api_retry; the bridges of Codex and pi send the same): the
                // working line says so. Any later output of the turn clears it.
                if sub == "api_retry" {
                    let attempt = js_num(e.get("attempt"));
                    let max = js_num(e.get("max_retries"));
                    let delay = js_num(e.get("retry_delay_ms"));
                    let err = js_str(e.get("error"));
                    st.retry = Some(Retry {
                        attempt: if attempt == 0.0 { 1.0 } else { attempt },
                        max: if max == 0.0 { None } else { Some(max) },
                        error: head(&err, 200).to_string(),
                        cause: retry_cause(&e),
                        until: if delay > 0.0 { Some(now_ms() + delay as u64) } else { None },
                    });
                }
                // A change of the mode, model or effort (a bridge says which ones hold after a request).
                if sub == "status" {
                    if let Some(x) = s(&e, "permissionMode") {
                        st.permission_mode = Some(x.into());
                    }
                    if let Some(x) = s(&e, "model") {
                        st.model = Some(x.into());
                    }
                    match e.get("effort") {
                        Some(Value::String(x)) => st.effort = Some(x.clone()),
                        Some(Value::Null) => st.effort = None,
                        _ => {}
                    }
                }
                // A bridge says the context at once (ACP usage_update), not only at the end of the turn.
                if sub == "context" {
                    if let (Some(used), Some(size), Some(model)) = (e.get("used").and_then(Value::as_f64), e.get("size").and_then(Value::as_f64), s(&e, "model")) {
                        st.last_usage = Some(json!({ "input_tokens": used }));
                        st.model_usage = Some(json!({ model: { "contextWindow": size } }));
                    }
                }
                // A bridge names the slash commands of its agent later (ACP available_commands_update): they join the hints.
                if sub == "commands" {
                    let more = e.get("slash_commands").and_then(Value::as_array).cloned().unwrap_or_default();
                    let named: Vec<String> = more.iter().map(|c| js_str(c.get("name"))).collect();
                    let name_of = |c: &Value| c.as_str().map(str::to_string).unwrap_or_else(|| js_str(c.get("name")));
                    st.commands.retain(|c| !named.contains(&name_of(c)));
                    st.commands.extend(more);
                }
                Fed::default()
            }
            // A bridge sends the output of a command that runs now (an ACP client terminal): the tool card shows it until the result.
            "tool_progress" => {
                st.tool_live = if truthy(e.get("done")) { None } else { Some(ToolLive { id: js_str(e.get("tool_use_id")), text: js_str(e.get("output")) }) };
                Fed::default()
            }
            "stream_event" => {
                st.retry = None;
                let ev = e.get("event").cloned().unwrap_or(json!({}));
                let et = s(&ev, "type").unwrap_or("");
                if et == "message_start" {
                    st.reply.clear();
                    st.busy = true;
                    st.turn_seen = true;
                    if std::mem::take(&mut st.stop_taken) {
                        st.after_stop += 1;
                        st.pausing = None;
                    }
                    st.paused = None;
                    if st.since == 0 {
                        st.since = now_ms();
                    }
                    st.live.clear();
                    st.think.clear();
                }
                if et == "content_block_start" {
                    st.live.clear();
                    st.think.clear();
                }
                let d = ev.get("delta");
                if et == "content_block_delta" && d.and_then(|d| s(d, "type")) == Some("text_delta") {
                    st.live.push_str(&js_str(d.and_then(|d| d.get("text"))));
                    return Fed { items: vec![json!({ "id": "live", "kind": "text", "text": st.live })], ..Default::default() };
                }
                if et == "content_block_delta" && d.and_then(|d| s(d, "type")) == Some("thinking_delta") {
                    st.think.push_str(&js_str(d.and_then(|d| d.get("thinking"))));
                    return Fed { items: vec![json!({ "id": "live-think", "kind": "thinking", "text": st.think })], ..Default::default() };
                }
                if et == "message_delta" {
                    if let Some(n) = ev.pointer("/usage/output_tokens").and_then(Value::as_u64).filter(|n| *n > 0) {
                        st.tokens = n;
                    }
                }
                Fed::default()
            }
            t @ ("assistant" | "user") => {
                let replay = truthy(e.get("isReplay"));
                let parent = truthy(e.get("parent_tool_use_id"));
                // A replayed user line (isReplay) echoes a local command, as the answer to set_model: no turn follows it.
                if t == "user" && !replay {
                    st.busy = true;
                    st.turn_seen = false;
                    if st.since == 0 {
                        st.since = now_ms();
                    }
                }
                if t == "assistant" {
                    st.turn_seen = true;
                    st.retry = None;
                }
                if t == "user" && !replay && !parent {
                    st.reply.clear();
                }
                if t == "assistant" && !parent {
                    let c = e.pointer("/message/content");
                    let text = match c {
                        Some(Value::String(x)) => x.clone(),
                        Some(Value::Array(a)) => a.iter().filter(|b| s(b, "type") == Some("text")).map(|b| js_str(b.get("text"))).collect::<Vec<_>>().join("\n"),
                        _ => String::new(),
                    };
                    let text = text.trim();
                    // A bridge that streams its text (OpenCode) sends an assistant line with no text: the streamed text is the reply.
                    if !text.is_empty() {
                        st.reply = text.to_string();
                    } else if !st.live.trim().is_empty() {
                        st.reply = st.live.trim().to_string();
                    }
                }
                // A subagent reply (parent_tool_use_id) has its own model, context and cache (Sonnet: 5 min): only main
                // replies set the usage.
                if t == "assistant" && !parent {
                    if let Some(u) = e.pointer("/message/usage").filter(|u| u.is_object()) {
                        // A reply that only reads the cache keeps the TTL of the last write.
                        let n = |k: &str| u.pointer(&format!("/cache_creation/{k}")).and_then(Value::as_f64).unwrap_or(0.0);
                        if n("ephemeral_1h_input_tokens") > 0.0 {
                            st.cache_ttl = Some("1h".into());
                        } else if n("ephemeral_5m_input_tokens") > 0.0 {
                            st.cache_ttl = Some("5m".into());
                        }
                        st.last_usage = Some(u.clone());
                        st.last_usage_at = Some(now_ms() / 1000);
                    }
                }
                st.live.clear();
                st.think.clear();
                Fed { items: chat_items(line), ..Default::default() }
            }
            "result" => {
                if st.busy || st.pausing.is_some() {
                    st.paused = st.pausing.take();
                }
                // A local command (a bridge slash command) ends with a result too, but no turn ran: busy is false then.
                if st.busy && s(&e, "stop_reason") != Some("cancelled") {
                    st.turns += 1;
                }
                let is_error = truthy(e.get("is_error"));
                // The text of the result is the last reply too, when no assistant line carried it (a bridge that only streams).
                let result_text = s(&e, "result").map(str::trim).filter(|x| !x.is_empty());
                let live_trimmed = st.live.trim().to_string();
                let candidate = if !live_trimmed.is_empty() { live_trimmed.clone() } else { st.reply.trim().to_string() };
                let stream_limit = !is_error
                    && candidate.starts_with('⚠')
                    && candidate.len() < 300
                    && crate::chat::notices::limit_info(&candidate, 0).is_some();
                if st.reply.is_empty() && !is_error && result_text.is_some() {
                    st.reply = result_text.unwrap_or("").to_string();
                } else if st.reply.is_empty() && !live_trimmed.is_empty() {
                    st.reply = live_trimmed.clone();
                }
                st.busy = false;
                // Claude Code does not echo a message of the user: the next turn starts with no line of its own.
                st.turn_seen = false;
                st.since = 0;
                st.tokens = 0;
                st.live.clear();
                st.think.clear();
                st.retry = None;
                st.tool_live = None;
                // A turn that ended asks nothing more, but a background subagent still waits for its answer (see `track_pending`).
                st.pending.retain(|_, p| p.agent_id.is_some());
                if let Some(c) = e.get("total_cost_usd").filter(|v| !v.is_null()) {
                    st.cost = Some(c.clone());
                }
                if let Some(u) = e.get("usage").filter(|v| truthy(Some(v))) {
                    st.usage = Some(u.clone());
                }
                if let Some(u) = e.get("modelUsage").filter(|v| truthy(Some(v))) {
                    st.model_usage = Some(u.clone());
                }
                st.frozen_limit = None;
                st.error = if is_error {
                    let r = e.get("result").filter(|v| truthy(Some(v)));
                    Some(if r.is_some() { js_str(r) } else { "The turn failed".into() })
                } else if stream_limit {
                    Some(candidate)
                } else {
                    st.ok_turns += 1;
                    None
                };
                let mut items = vec![];
                if let Some(err) = &st.error {
                    if is_error {
                        // A count: the same error twice shows twice.
                        st.errors += 1;
                        st.error_at = now_ms();
                        let id = s(&e, "uuid").filter(|u| !u.is_empty()).map(str::to_string).unwrap_or_else(|| now_ms().to_string());
                        items.push(json!({ "id": format!("err-{id}"), "kind": "error", "text": plain_error(err) }));
                    }
                }
                Fed { items, done: true, control: None }
            }
            "rate_limit_event" => {
                // The plan limits, as the status line gives them: used_percentage (0 to 100) and resets_at (s since 1970).
                let w = e.pointer("/rate_limit_info/unifiedWindows").and_then(Value::as_object).cloned().unwrap_or_default();
                let conv = |x: Option<&Value>| -> Value {
                    match x.filter(|x| truthy(Some(x))) {
                        Some(x) => json!({ "used_percentage": (x.get("utilization").and_then(Value::as_f64).unwrap_or(0.0) * 100.0).round() as i64, "resets_at": x.get("resetsAt").cloned().unwrap_or(Value::Null) }),
                        None => Value::Null,
                    }
                };
                // A window of other length (Codex: 30 days on the free plan) keeps its own key and a label.
                let extra: Vec<Value> = w
                    .iter()
                    .filter(|(k, x)| *k != "five_hour" && *k != "seven_day" && truthy(x.get("label")))
                    .map(|(_, x)| {
                        let mut m = Map::new();
                        m.insert("label".into(), x["label"].clone());
                        if let Value::Object(c) = conv(Some(x)) {
                            m.extend(c);
                        }
                        Value::Object(m)
                    })
                    .collect();
                st.limits = Some(json!({ "fiveHour": conv(w.get("five_hour")), "sevenDay": conv(w.get("seven_day")), "extra": extra }));
                // The time of the numbers: the event comes live with the reply.
                st.limits_at = now_ms();
                Fed::default()
            }
            "control_request" => {
                if e.pointer("/request/subtype").and_then(Value::as_str) == Some("can_use_tool") {
                    let id = js_str(e.get("request_id"));
                    let r = &e["request"];
                    let agent_id = s(r, "agent_id").map(str::trim).filter(|x| !x.is_empty()).map(str::to_string);
                    let reason = s(r, "decision_reason").map(str::trim).filter(|x| !x.is_empty()).map(str::to_string);
                    st.pending.insert(
                        id.clone(),
                        Pending {
                            id,
                            tool: js_str(r.get("tool_name")),
                            input: r.get("input").filter(|v| truthy(Some(v))).cloned().unwrap_or(json!({})),
                            suggestions: r.get("permission_suggestions").and_then(Value::as_array).cloned().unwrap_or_default(),
                            at: now_ms(),
                            agent_id,
                            tool_use_id: s(r, "tool_use_id").filter(|x| !x.is_empty()).map(str::to_string),
                            reason,
                        },
                    );
                }
                Fed { control: Some(e), ..Default::default() }
            }
            "control_response" => {
                let rid = js_str(e.pointer("/response/request_id"));
                st.stop_taken |= rid.starts_with("stop-");
                if st.busy {
                    if let Some(n) = rid.strip_prefix(STOP_STEPS).and_then(|r| r.split('-').next()?.parse().ok()) {
                        st.pausing = Some(n);
                        // With no reply started the turn ends here (see below).
                        st.paused = Some(n);
                    }
                }
                // The answer to a Stop (mttyd names it stop-<time>). With no reply started there is no turn to end, so no result comes.
                if rid.starts_with("stop-") && st.busy && !st.turn_seen {
                    st.busy = false;
                    st.since = 0;
                    st.tokens = 0;
                }
                // The pill changed with the request (mode-<time>): a refused change takes it back.
                if self.state.mode_before.as_ref().is_some_and(|(r, _)| *r == rid) {
                    let before = self.state.mode_before.take().and_then(|(_, m)| m);
                    if e.pointer("/response/subtype").and_then(Value::as_str) == Some("error") {
                        self.state.permission_mode = before;
                    }
                }
                let st = &mut self.state;
                // The answer to a change of the model (model-<time>): the model holds from now on. The init frame names only the
                // first one, so a stream that mttyd reads again after a restart ends on the right model.
                if rid.starts_with("model-") && e.pointer("/response/subtype").and_then(Value::as_str) == Some("success") {
                    if let Some(m) = e.pointer("/response/response/model").filter(|v| truthy(Some(v))) {
                        st.model = Some(js_str(Some(m)));
                    }
                }
                Fed::default()
            }
            "control_cancel_request" => {
                st.pending.shift_remove(&js_str(e.get("request_id")));
                Fed::default()
            }
            _ => Fed::default(),
        }
    }
}

/// The id of the Stop of the step limit: "stop-steps-<steps>-<time>". The stream keeps it, so a restart of mttyd still knows why the
/// turn ended.
pub const STOP_STEPS: &str = "stop-steps-";

impl StreamState {
    /// The step limit ended the last turn, after this many steps. None while a turn runs.
    pub fn paused(&self) -> Option<u64> {
        self.paused.filter(|_| !self.busy)
    }

    /// The app asked for another permission mode with the request `rid`: it shows at once.
    pub fn set_mode(&mut self, rid: String, mode: &str) {
        // A second change before the first answer goes back to the last mode that the agent agreed to.
        let before = self.mode_before.take().map_or_else(|| self.permission_mode.clone(), |(_, m)| m);
        self.mode_before = Some((rid, before));
        self.permission_mode = Some(mode.into());
    }

    /// All that it holds came from a stream that was last written at `ms`.
    pub fn written_by(&mut self, ms: u64) {
        self.limits_at = self.limits_at.min(ms);
        self.last_usage_at = self.last_usage_at.map(|at| at.min(ms / 1000));
    }
}

/// JavaScript truthiness of a JSON value.
pub fn truthy(v: Option<&Value>) -> bool {
    v.is_some_and(crate::util::is_truthy)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn line(v: Value) -> String {
        v.to_string()
    }
    fn items(l: &str) -> Vec<Value> {
        let v: Value = serde_json::from_str(l).unwrap();
        if v["type"] == "assistant" { vec![json!({ "id": "a1", "kind": "text", "text": v["message"]["content"][0]["text"] })] } else { vec![] }
    }
    fn none(_: &str) -> Vec<Value> {
        vec![]
    }

    #[test]
    fn a_turn_goes_busy_on_the_first_delta_and_idle_on_the_result() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "system", "subtype": "init", "session_id": "s1", "model": "claude-haiku-5-5", "permissionMode": "default", "slash_commands": ["compact"] })), &mut items);
        assert_eq!(p.state.model.as_deref(), Some("claude-haiku-5-5"));
        assert!(!p.state.busy);
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "message_start" } })), &mut items);
        assert!(p.state.busy);
        let r = p.feed(&line(json!({ "type": "result", "total_cost_usd": 0.004, "usage": { "input_tokens": 5 } })), &mut items);
        assert!(!p.state.busy);
        assert!(r.done);
        assert_eq!(p.state.cost, Some(json!(0.004)));
    }

    #[test]
    fn a_stop_before_the_first_reply_of_a_later_turn_ends_it() {
        let mut p = Parser::new();
        let start = line(json!({ "type": "stream_event", "event": { "type": "message_start" } }));
        let stopped = line(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": "stop-1" } }));
        for l in [&start, &line(json!({ "type": "assistant", "message": { "content": [] } })), &line(json!({ "type": "result" }))] {
            p.feed(l, &mut none);
        }
        p.state.busy = true; // Run::mark_sent: the next message went in
        p.feed(&stopped, &mut none);
        assert!(!p.state.busy);
        // A message that waited in Claude Code starts now: a new turn, not the stopped one.
        p.feed(&start, &mut none);
        assert_eq!((p.state.busy, p.state.after_stop), (true, 1));
        // A Stop in the middle of a reply waits for its result.
        p.feed(&stopped, &mut none);
        assert!(p.state.busy);
    }

    #[test]
    fn text_deltas_grow_one_live_item_and_the_assistant_line_replaces_it() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "content_block_start", "content_block": { "type": "text" } } })), &mut items);
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "text_delta", "text": "Hel" } } })), &mut items);
        let second = p.feed(&line(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "text_delta", "text": "lo" } } })), &mut items);
        assert_eq!(second.items, vec![json!({ "id": "live", "kind": "text", "text": "Hello" })]);
        let done = p.feed(&line(json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": "Hello" }], "usage": { "input_tokens": 9 } } })), &mut items);
        assert_eq!(done.items[0]["id"], "a1");
        assert_eq!(p.state.last_usage, Some(json!({ "input_tokens": 9 })));
    }

    #[test]
    fn a_can_use_tool_request_waits_until_it_is_cancelled() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "control_request", "request_id": "r1", "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": { "command": "ls" }, "permission_suggestions": [] } })), &mut items);
        assert_eq!(p.state.pending["r1"].tool, "Bash");
        p.feed(&line(json!({ "type": "control_cancel_request", "request_id": "r1" })), &mut items);
        assert!(p.state.pending.is_empty());
    }

    #[test]
    fn a_failed_result_is_an_error_item() {
        let mut p = Parser::new();
        let r = p.feed(&line(json!({ "type": "result", "is_error": true, "result": "Credit balance is too low", "uuid": "u9" })), &mut items);
        assert_eq!(r.items, vec![json!({ "id": "err-u9", "kind": "error", "text": "Credit balance is too low" })]);
    }

    #[test]
    fn messages_for_the_process() {
        assert_eq!(user_message("hi", &[], None)["message"]["content"], json!([{ "type": "text", "text": "hi" }]));
        let img = Image { mime: "image/png".into(), data: Some("AA".into()), path: None };
        assert_eq!(user_message("", &[img], None)["message"]["content"][0]["source"]["media_type"], "image/png");
        assert_eq!(control_request("x", json!({ "subtype": "interrupt" }))["request"]["subtype"], "interrupt");
        let allow = permission_answer("r1", &json!({ "behavior": "allow", "updatedInput": { "a": 1 } }));
        assert_eq!(allow["response"]["response"], json!({ "behavior": "allow", "updatedInput": { "a": 1 } }));
        assert_eq!(allow["response"]["request_id"], "r1");
        assert_eq!(permission_answer("r1", &json!({ "behavior": "deny" }))["response"]["response"]["message"], "Denied in the app");
        assert_eq!(user_message("hi", &[], Some("u2"))["uuid"], "u2");
    }

    #[test]
    fn garbage_does_not_throw() {
        let mut p = Parser::new();
        let f = p.feed("not json", &mut items);
        assert!(f.items.is_empty() && !f.done);
    }

    #[test]
    fn a_refused_mode_change_takes_the_pill_back() {
        let mut p = Parser::new();
        let mut none = |_: &str| vec![];
        let answer = |rid: &str, sub: &str| line(json!({ "type": "control_response", "response": { "subtype": sub, "request_id": rid } }));
        p.state.permission_mode = Some("default".into());
        p.state.set_mode("mode-1".into(), "plan");
        p.state.set_mode("mode-2".into(), "bypassPermissions");
        p.feed(&answer("mode-1", "error"), &mut none); // an older request: the newer one decides
        assert_eq!(p.state.permission_mode.as_deref(), Some("bypassPermissions"));
        p.feed(&answer("mode-2", "error"), &mut none);
        assert_eq!(p.state.permission_mode.as_deref(), Some("default"));
        p.state.set_mode("mode-3".into(), "plan");
        p.feed(&answer("mode-3", "success"), &mut none);
        assert_eq!(p.state.permission_mode.as_deref(), Some("plan"));
    }

    #[test]
    fn a_replay_is_as_old_as_its_stream() {
        let mut p = Parser::new();
        (p.state.limits_at, p.state.last_usage_at) = (now_ms(), Some(now_ms() / 1000));
        p.state.written_by(5_000);
        assert_eq!((p.state.limits_at, p.state.last_usage_at), (5_000, Some(5)));
    }

    #[test]
    fn a_rate_limit_event_gives_the_plan_limits() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "rate_limit_event", "rate_limit_info": { "unifiedWindows": { "five_hour": { "utilization": 0.16, "resetsAt": 100 }, "seven_day": { "utilization": 0.664, "resetsAt": 200 } } } })), &mut items);
        assert_eq!(p.state.limits, Some(json!({ "fiveHour": { "used_percentage": 16, "resets_at": 100 }, "sevenDay": { "used_percentage": 66, "resets_at": 200 }, "extra": [] })));
        assert!(now_ms() - p.state.limits_at < 1000);
        p.feed(&line(json!({ "type": "rate_limit_event", "rate_limit_info": { "unifiedWindows": { "window_43200": { "utilization": 0.04, "resetsAt": 9, "label": "30 days" } } } })), &mut items);
        assert_eq!(p.state.limits.as_ref().unwrap()["extra"], json!([{ "label": "30 days", "used_percentage": 4, "resets_at": 9 }]));
    }

    #[test]
    fn a_background_shell_counts_until_it_ends() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "system", "subtype": "task_started", "task_id": "b1", "tool_use_id": "t1", "task_type": "local_bash", "is_backgrounded": true })), &mut items);
        p.feed(&line(json!({ "type": "system", "subtype": "task_started", "task_id": "f1", "tool_use_id": "t2", "task_type": "local_bash", "is_backgrounded": false })), &mut items);
        assert_eq!(p.state.bg.iter().map(|(k, v)| (k.clone(), v.clone())).collect::<Vec<_>>(), vec![("b1".to_string(), json!("t1"))]);
        p.feed(&line(json!({ "type": "result", "total_cost_usd": 0 })), &mut items);
        assert_eq!(p.state.bg.len(), 1);
        p.feed(&line(json!({ "type": "system", "subtype": "task_updated", "task_id": "f1", "patch": { "is_backgrounded": true } })), &mut items);
        assert_eq!(p.state.bg.len(), 2);
        p.feed(&line(json!({ "type": "system", "subtype": "task_updated", "task_id": "b1", "patch": { "status": "completed" } })), &mut items);
        p.feed(&line(json!({ "type": "system", "subtype": "task_notification", "task_id": "f1", "status": "killed" })), &mut items);
        assert_eq!(p.state.bg.len(), 0);
    }

    #[test]
    fn the_lifecycle_of_a_message_is_kept_by_its_uuid() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "command_lifecycle", "command_uuid": "u1", "state": "queued" })), &mut items);
        assert_eq!(p.state.cmd["u1"], "queued");
        p.feed(&line(json!({ "type": "command_lifecycle", "command_uuid": "u1", "state": "cancelled" })), &mut items);
        assert_eq!(p.state.cmd["u1"], "cancelled");
    }

    #[test]
    fn a_subagent_reply_does_not_change_the_usage_or_the_cache_ttl() {
        let mut p = Parser::new();
        let reply = |usage: Value, parent: Value| line(json!({ "type": "assistant", "parent_tool_use_id": parent, "message": { "content": [{ "type": "text", "text": "x" }], "usage": usage } }));
        p.feed(&reply(json!({ "input_tokens": 9, "cache_creation": { "ephemeral_1h_input_tokens": 4 } }), Value::Null), &mut items);
        p.feed(&reply(json!({ "input_tokens": 99, "cache_creation": { "ephemeral_5m_input_tokens": 40 } }), json!("toolu_1")), &mut items);
        assert_eq!(p.state.last_usage.as_ref().unwrap()["input_tokens"], 9);
        assert_eq!(p.state.cache_ttl.as_deref(), Some("1h"));
    }

    #[test]
    fn a_replayed_local_command_does_not_start_a_turn() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "user", "message": { "role": "user", "content": "<local-command-stdout>Set model to `claude-sonnet-5-5`</local-command-stdout>" }, "isReplay": true })), &mut items);
        p.feed(&line(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": "model-1" } })), &mut items);
        assert!(!p.state.busy);
    }

    #[test]
    fn stop_with_no_reply_clears_busy_and_stop_during_a_reply_waits() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "user", "message": { "role": "user", "content": "hi" } })), &mut items);
        assert!(p.state.busy);
        p.feed(&line(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": "stop-1", "response": { "still_queued": [] } } })), &mut items);
        assert!(!p.state.busy);
        p.feed(&line(json!({ "type": "user", "message": { "role": "user", "content": "again" } })), &mut items);
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "message_start" } })), &mut items);
        p.feed(&line(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": "stop-2" } })), &mut items);
        assert!(p.state.busy);
        p.feed(&line(json!({ "type": "result", "subtype": "error_during_execution", "is_error": false })), &mut items);
        assert!(!p.state.busy);
    }

    /// Each agent kind names its calls in its own way: `claude -p` in assistant lines, the bridges (ACP, pi) in system lines.
    #[test]
    fn the_steps_of_a_turn_count_for_every_agent_and_not_those_of_helpers() {
        let start = line(json!({ "type": "stream_event", "event": { "type": "message_start" } }));
        let claude = |id: &str, parent: Value| line(json!({ "type": "assistant", "parent_tool_use_id": parent, "message": { "content": [{ "type": "tool_use", "id": id, "name": "Bash", "input": {} }] } }));
        let bridge = |id: &str| line(json!({ "type": "system", "subtype": "tool_started", "tool_use_id": id }));
        for call in [&|id: &str| claude(id, Value::Null), &bridge as &dyn Fn(&str) -> String] {
            let mut p = Parser::new();
            for l in [&start, &call("a"), &call("b"), &call("b"), &claude("h", json!("a"))] {
                p.feed(l, &mut none);
            }
            assert_eq!(p.state.steps.len(), 2);
            p.feed(&line(json!({ "type": "result" })), &mut none);
            assert_eq!((p.state.steps.len(), p.state.paused()), (0, None));
        }
    }

    #[test]
    fn a_turn_that_the_step_limit_stopped_is_paused_until_the_next_one() {
        let start = line(json!({ "type": "stream_event", "event": { "type": "message_start" } }));
        let took = |id: &str| line(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": id } }));
        let end = line(json!({ "type": "result", "stop_reason": "cancelled" }));
        let mut p = Parser::new();
        for l in [&start, &line(json!({ "type": "assistant", "message": { "content": [] } })), &took("stop-steps-50-123")] {
            p.feed(l, &mut none);
        }
        assert_eq!(p.state.paused(), None, "the turn still ends");
        p.feed(&end, &mut none);
        assert_eq!(p.state.paused(), Some(50));
        p.feed(&start, &mut none);
        p.feed(&end, &mut none);
        assert_eq!(p.state.paused(), None);
        // The Stop came between a tool result and the next reply: Claude Code writes a last user line, then the result.
        let user = line(json!({ "type": "user", "message": { "content": "x" } }));
        for l in [&start, &user, &took("stop-steps-50-124")] {
            p.feed(l, &mut none);
        }
        assert_eq!((p.state.busy, p.state.paused()), (false, Some(50)));
        for l in [&user, &end] {
            p.feed(l, &mut none);
        }
        assert_eq!(p.state.paused(), Some(50));
        // The Stop button is no pause, and a Stop that came after the end of the turn is none too.
        for l in [&start, &took("stop-5"), &end, &took("stop-steps-50-125"), &start, &end] {
            p.feed(l, &mut none);
        }
        assert_eq!(p.state.paused(), None);
    }

    #[test]
    fn each_failed_result_counts() {
        let mut p = Parser::new();
        let fail = line(json!({ "type": "result", "subtype": "error", "is_error": true, "result": "Internal error: turn failed: 429" }));
        p.feed(&fail, &mut items);
        assert_eq!(p.state.errors, 1);
        p.feed(&fail, &mut items);
        assert_eq!(p.state.errors, 2);
        assert!(p.state.error_at > 0);
    }

    #[test]
    fn a_result_ends_the_questions_of_its_turn() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "control_request", "request_id": "7", "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": { "command": "date" } } })), &mut items);
        assert_eq!(p.state.pending.len(), 1);
        p.feed(&line(json!({ "type": "result", "subtype": "success", "is_error": false, "result": "" })), &mut items);
        assert!(p.state.pending.is_empty());
    }

    #[test]
    fn a_request_of_a_background_subagent_outlives_the_main_turn() {
        let mut p = Parser::new();
        let mut q = Parser::new();
        q.feed(&line(json!({ "type": "system", "subtype": "task_started", "task_id": "ag9", "tool_use_id": "call9", "task_type": "local_agent" })), &mut |_: &str| vec![]);
        assert_eq!(q.state.agent_calls.get("call9").map(String::as_str), Some("ag9"));
        q.feed(&line(json!({ "type": "system", "subtype": "task_notification", "task_id": "ag9", "status": "killed" })), &mut |_: &str| vec![]);
        assert!(q.state.agent_calls.is_empty());
        let start = line(json!({ "type": "system", "subtype": "task_started", "task_id": "ag1", "task_type": "local_agent" }));
        let ask = |id: &str, tool: &str| line(json!({ "type": "control_request", "request_id": id, "request": { "subtype": "can_use_tool", "tool_name": "Bash", "input": {}, "tool_use_id": tool, "agent_id": "ag1" } }));
        let end = line(json!({ "type": "result", "subtype": "success", "is_error": false, "result": "" }));
        for l in [&start, &ask("r1", "t1"), &ask("r2", "t2"), &end] {
            p.feed(l, &mut items);
        }
        assert_eq!(p.state.pending.len(), 2);
        // The result of the call: the request was answered (a stream that is read again has no answers).
        p.feed(&line(json!({ "type": "user", "parent_tool_use_id": "a", "message": { "content": [{ "type": "tool_result", "tool_use_id": "t1", "content": "" }] } })), &mut items);
        assert_eq!(p.state.pending.keys().collect::<Vec<_>>(), ["r2"]);
        // The subagent goes on, then ends.
        p.feed(&line(json!({ "type": "system", "subtype": "task_updated", "task_id": "ag1", "patch": { "is_backgrounded": true } })), &mut items);
        assert_eq!(p.state.pending.len(), 1);
        p.feed(&line(json!({ "type": "system", "subtype": "task_updated", "task_id": "ag1", "patch": { "status": "killed" } })), &mut items);
        assert!(p.state.pending.is_empty());
    }

    #[test]
    fn turns_count_only_real_turns_and_the_reply_is_the_last_main_text() {
        let mut p = Parser::new();
        let start = json!({ "type": "stream_event", "event": { "type": "message_start" } }).to_string();
        let say = |text: &str, parent: Option<&str>| line(json!({ "type": "assistant", "parent_tool_use_id": parent, "message": { "role": "assistant", "content": [{ "type": "text", "text": text }] } }));
        let ok = json!({ "type": "result", "subtype": "success" }).to_string();
        p.feed(&line(json!({ "type": "result", "subtype": "success", "result": "" })), &mut none);
        assert_eq!(p.state.turns, 0);
        p.feed(&start, &mut none);
        p.feed(&say("First answer", None), &mut none);
        p.feed(&say("from the subagent", Some("t1")), &mut none);
        p.feed(&line(json!({ "type": "assistant", "message": { "role": "assistant", "content": [{ "type": "tool_use", "id": "t2", "name": "Bash", "input": {} }] } })), &mut none);
        p.feed(&ok, &mut none);
        assert_eq!(p.state.turns, 1);
        assert_eq!(p.state.reply, "First answer");
        p.feed(&start, &mut none);
        p.feed(&line(json!({ "type": "result", "subtype": "success", "stop_reason": "cancelled" })), &mut none);
        assert_eq!(p.state.turns, 1);
        p.feed(&line(json!({ "type": "user", "message": { "role": "user", "content": "next" } })), &mut none);
        assert_eq!(p.state.reply, "");
        p.feed(&say("old", None), &mut none);
        p.feed(&ok, &mut none);
        p.feed(&start, &mut none);
        p.feed(&ok, &mut none);
        assert_eq!(p.state.reply, "");
    }

    #[test]
    fn json_line_escapes_the_line_separators() {
        let l = json_line(&json!({ "text": "a\u{2028}b\u{2029}c" }));
        assert!(!l.contains('\u{2028}') && !l.contains('\u{2029}'));
        assert!(l.ends_with('\n') && l.find('\n') == Some(l.len() - 1));
        assert_eq!(serde_json::from_str::<Value>(&l).unwrap()["text"], "a\u{2028}b\u{2029}c");
    }

    #[test]
    fn api_retry_holds_until_the_next_output_of_the_turn() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "message_start" } })), &mut none);
        p.feed(&line(json!({ "type": "system", "subtype": "api_retry", "attempt": 2, "max_retries": 3, "error": "529" })), &mut none);
        assert_eq!(p.state.retry, Some(Retry { attempt: 2.0, max: Some(3.0), error: "529".into(), cause: Some("529".into()), until: None }));
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "text_delta", "text": "x" } } })), &mut none);
        assert_eq!(p.state.retry, None);
        p.feed(&line(json!({ "type": "system", "subtype": "api_retry", "attempt": 1 })), &mut none);
        p.feed(&line(json!({ "type": "result", "subtype": "error", "is_error": true, "result": "gave up" })), &mut none);
        assert_eq!(p.state.retry, None);
    }

    #[test]
    fn tool_progress_is_the_live_output_of_a_running_command() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "tool_progress", "tool_use_id": "t1", "output": "one\n" })), &mut none);
        assert_eq!(p.state.tool_live, Some(ToolLive { id: "t1".into(), text: "one\n".into() }));
        p.feed(&line(json!({ "type": "tool_progress", "tool_use_id": "t1", "done": true })), &mut none);
        assert_eq!(p.state.tool_live, None);
        p.feed(&line(json!({ "type": "tool_progress", "tool_use_id": "t2", "output": "x" })), &mut none);
        p.feed(&line(json!({ "type": "result", "subtype": "success" })), &mut none);
        assert_eq!(p.state.tool_live, None);
    }

    #[test]
    fn plain_error_keeps_the_prefix_and_the_most_specific_message() {
        let raw = r#"Internal error: turn failed: 429: {"message":"Provider returned error","code":429,"metadata":{"raw":"m:free is temporarily rate-limited upstream.","provider_name":"X"}}"#;
        assert_eq!(plain_error(raw), "Internal error: turn failed: 429: m:free is temporarily rate-limited upstream.");
        assert_eq!(plain_error(r#"{"error":{"message":"Bad key"}}"#), "Bad key");
        assert_eq!(plain_error("The turn failed"), "The turn failed");
        assert_eq!(plain_error("see {not json"), "see {not json");
    }

    #[test]
    fn retry_cause_names_why_a_request_goes_again() {
        assert_eq!(retry_cause(&json!({ "error_status": null, "error": "unknown" })).as_deref(), Some("No connection to the service"));
        assert_eq!(retry_cause(&json!({ "error_status": 429, "error": "rate_limit" })).as_deref(), Some("Rate limited"));
        assert_eq!(retry_cause(&json!({ "error_status": 529, "error": "server_error" })).as_deref(), Some("The service is overloaded"));
        assert_eq!(retry_cause(&json!({ "error_status": 502, "error": "server_error" })).as_deref(), Some("Server error 502"));
        assert_eq!(retry_cause(&json!({ "attempt": 2, "error": "fetch failed: ECONNRESET" })).as_deref(), Some("fetch failed: ECONNRESET"));
        assert_eq!(retry_cause(&json!({ "attempt": 2 })), None);
    }

    #[test]
    fn the_parser_keeps_the_tool_calls_that_run() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "assistant", "message": { "role": "assistant", "content": [{ "type": "tool_use", "id": "t1", "name": "Bash", "input": {} }] } })), &mut none);
        assert_eq!(p.state.running.iter().cloned().collect::<Vec<_>>(), vec!["t1"]);
        assert!(p.state.last_at > 0);
        p.feed(&line(json!({ "type": "user", "message": { "role": "user", "content": [{ "type": "tool_result", "tool_use_id": "t1", "content": "ok" }] } })), &mut none);
        assert!(p.state.running.is_empty());
    }

    #[test]
    fn a_monitor_is_a_background_task_and_a_job_lasts_until_cron_delete_or_its_one_fire() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "system", "subtype": "task_started", "task_id": "m1", "tool_use_id": "tm", "task_type": "local_bash", "is_backgrounded": true, "description": "watch log" })), &mut items);
        assert_eq!(p.state.bg.values().cloned().collect::<Vec<_>>(), vec![json!("tm")]);
        let made = |tool: &str, r: Value| line(json!({ "type": "user", "message": { "role": "user", "content": [{ "type": "tool_result", "tool_use_id": tool, "content": "Scheduled" }] }, "tool_use_result": r }));
        p.feed(&made("tc1", json!({ "id": "j1", "humanSchedule": "4,19,34,49 * * * *", "recurring": true, "nextFireAt": 10 })), &mut items);
        p.feed(&made("tc2", json!({ "id": "j2", "humanSchedule": "once", "recurring": false, "nextFireAt": 100 })), &mut items);
        assert_eq!(cron_tools(&p.state, 50), vec!["tc1", "tc2"]);
        assert_eq!(cron_tools(&p.state, 150), vec!["tc1"]);
        p.feed(&line(json!({ "type": "assistant", "message": { "role": "assistant", "content": [{ "type": "tool_use", "id": "td", "name": "CronDelete", "input": { "id": "j1" } }] } })), &mut items);
        assert_eq!(cron_tools(&p.state, 50), vec!["tc2"]);
    }

    #[test]
    fn the_answer_to_a_model_change_sets_the_model() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "system", "subtype": "init", "session_id": "s1", "model": "claude-sonnet-5-5" })), &mut items);
        p.feed(&line(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": "model-1", "response": { "model": "claude-opus-5-5" } } })), &mut items);
        assert_eq!(p.state.model.as_deref(), Some("claude-opus-5-5"));
        p.feed(&line(json!({ "type": "control_response", "response": { "subtype": "error", "request_id": "model-2", "error": "no" } })), &mut items);
        assert_eq!(p.state.model.as_deref(), Some("claude-opus-5-5"));
    }

    #[test]
    fn a_context_line_gives_the_context_before_the_turn_ends() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "system", "subtype": "init", "session_id": "s1", "model": "m1" })), &mut items);
        p.feed(&line(json!({ "type": "system", "subtype": "context", "model": "m1", "used": 25.0, "size": 100.0 })), &mut items);
        let c = crate::chat::usage::headless_usage(&p.state)["context"].clone();
        assert_eq!((c["used_percentage"].as_f64(), c["context_window_size"].as_f64()), (Some(25.0), Some(100.0)));
    }

    #[test]
    fn a_bridge_that_only_streams_still_gives_the_last_reply() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "message_start" } })), &mut items);
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "text_delta", "text": "pear" } } })), &mut items);
        p.feed(&line(json!({ "type": "result", "result": "" })), &mut items);
        assert_eq!(p.state.reply, "pear");
    }

    #[test]
    fn a_bridge_frame_names_a_background_shell_and_a_timer() {
        let mut p = Parser::new();
        let now = now_ms();
        p.feed(&line(json!({ "type": "system", "subtype": "task_started", "task_id": "c/task-1", "tool_use_id": "t1", "task_type": "local_bash", "is_backgrounded": true })), &mut none);
        p.feed(&line(json!({ "type": "system", "subtype": "cron_scheduled", "id": "task2", "task_id": "c/task-2", "tool_use_id": "t2", "once": true, "next": now + 60_000 })), &mut none);
        p.feed(&line(json!({ "type": "system", "subtype": "cron_scheduled", "id": "task3", "task_id": "c/task-3", "tool_use_id": "t3", "once": false, "next": 0 })), &mut none);
        assert_eq!(p.state.bg.values().cloned().collect::<Vec<_>>(), vec![json!("t1")]);
        assert_eq!(cron_tools(&p.state, now_ms()), vec!["t2", "t3"]);
        p.feed(&line(json!({ "type": "system", "subtype": "task_notification", "task_id": "c/task-1", "status": "stopped" })), &mut none);
        assert!(p.state.bg.is_empty());
        p.feed(&line(json!({ "type": "system", "subtype": "cron_cancelled", "id": "c/task-3" })), &mut none);
        assert_eq!(cron_tools(&p.state, now_ms()), vec!["t2"]);
        p.feed(&line(json!({ "type": "assistant", "message": { "role": "assistant", "content": [{ "type": "tool_use", "id": "tk", "name": "KillShell", "input": { "shell_id": "c/task-2" } }] } })), &mut none);
        assert!(cron_tools(&p.state, now_ms()).is_empty());
    }

    #[test]
    fn local_agent_tasks_and_subagent_control_requests_track_metadata() {
        let mut p = Parser::new();
        p.feed(&line(json!({ "type": "system", "subtype": "task_started", "task_id": "ag1", "task_type": "local_agent", "description": "Audit tests", "subagent_type": "Explore" })), &mut none);
        p.feed(&line(json!({ "type": "system", "subtype": "task_started", "task_id": "ag2", "task_type": "local_agent", "description": "", "subagent_type": "Plan" })), &mut none);
        p.feed(&line(json!({ "type": "system", "subtype": "task_started", "task_id": "ag3", "task_type": "local_agent" })), &mut none);
        assert_eq!(p.state.agents.get("ag1").map(String::as_str), Some("Audit tests"));
        assert_eq!(p.state.agents.get("ag2").map(String::as_str), Some("Plan"));
        assert_eq!(p.state.agents.get("ag3").map(String::as_str), Some("subagent"));

        p.feed(&line(json!({
            "type": "control_request",
            "request_id": "req-sub-1",
            "request": {
                "subtype": "can_use_tool",
                "tool_name": "Bash",
                "input": { "command": "cargo test" },
                "agent_id": "ag1",
                "decision_reason": "Command is not in allowlist"
            }
        })), &mut none);
        let pend = &p.state.pending["req-sub-1"];
        assert_eq!(pend.agent_id.as_deref(), Some("ag1"));
        assert_eq!(pend.reason.as_deref(), Some("Command is not in allowlist"));

        p.feed(&line(json!({ "type": "system", "subtype": "task_updated", "task_id": "ag1", "patch": { "status": "completed" } })), &mut none);
        p.feed(&line(json!({ "type": "system", "subtype": "task_notification", "task_id": "ag2", "status": "completed" })), &mut none);
        assert!(!p.state.agents.contains_key("ag1"));
        assert!(!p.state.agents.contains_key("ag2"));
        assert!(p.state.agents.contains_key("ag3"));
    }

    #[test]
    fn agy_streamed_quota_warning_triggers_limit_with_compact_duration() {
        let mut p = Parser::new();
        let warning = "\n⚠ Individual quota reached. Please upgrade your subscription to increase your limits. Resets in 32m41s.\n";
        // Simulate real acp_bridge sequence: mark_sent sets busy=true, then message_start -> text_delta -> assistant -> result.
        p.state.busy = true;
        p.state.reply = "stale previous reply".into();
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "message_start" } })), &mut none);
        assert!(p.state.reply.is_empty(), "message_start should clear stale st.reply even when busy");
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "text_delta", "text": warning } } })), &mut none);
        p.feed(&line(json!({ "type": "assistant", "message": { "role": "assistant", "content": [{ "type": "text", "text": warning }] } })), &mut none);
        assert!(p.state.live.is_empty(), "assistant flushes st.live into st.reply");
        let fed = p.feed(&line(json!({ "type": "result", "subtype": "success", "is_error": false, "result": "" })), &mut none);
        assert!(fed.items.is_empty(), "should not emit duplicate error item");
        let err = p.state.error.as_deref().expect("streamed quota warning should populate st.error");
        let now_ms = 1_700_000_000_000i64;
        assert_eq!(crate::chat::notices::limit_info(err, now_ms), Some(Some(1_700_000_000 + 32 * 60 + 41)));

        // Next turn starting while busy=true clears st.reply on message_start so the old warning does not re-trigger.
        p.state.busy = true;
        p.feed(&line(json!({ "type": "stream_event", "event": { "type": "message_start" } })), &mut none);
        p.feed(&line(json!({ "type": "result", "subtype": "success", "is_error": false, "result": "ok" })), &mut none);
        assert!(p.state.error.is_none());
    }
}
