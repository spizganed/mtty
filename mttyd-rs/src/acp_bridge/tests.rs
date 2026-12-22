//! The tests of acp-bridge.test.js that run the bridge: it runs in this process against the fake agent of
//! mttyd/fixtures/fake-acp.mjs (run through node), with its own env and folders.

use super::bridge::{Env, Io, main};
use serde_json::{Value, json};
use std::cell::RefCell;
use std::collections::HashMap;
use std::future::Future;
use std::path::PathBuf;
use std::rc::Rc;
use std::time::Duration;
use tokio::sync::mpsc;
use tokio::task::{LocalSet, spawn_local};

fn mttyd_dir() -> PathBuf {
    let rel = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../mttyd");
    if rel.join("fixtures/fake-acp.mjs").exists() { rel } else { PathBuf::from("/root/projects/mtty/mtty/mttyd") }
}

fn tmp(prefix: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("{prefix}{}", &super::jsx::uuid4()[..8]));
    std::fs::create_dir_all(&d).unwrap();
    d
}

fn block<F: Future>(f: F) -> F::Output {
    let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
    LocalSet::new().block_on(&rt, f)
}

struct Bridge {
    tx: mpsc::UnboundedSender<String>,
    seen: Rc<RefCell<Vec<Value>>>,
    err: Rc<RefCell<String>>,
    dir: PathBuf,
    home: PathBuf,
}

fn start(extra: &[(&str, &str)]) -> Bridge {
    let dir = tmp("acp-");
    let home = tmp("acp-home-");
    start_in(dir, home, extra)
}

fn start_in(dir: PathBuf, home: PathBuf, extra: &[(&str, &str)]) -> Bridge {
    let mut vars: HashMap<String, String> = HashMap::new();
    vars.insert("PATH".into(), std::env::var("PATH").unwrap_or_default());
    vars.insert("HOME".into(), home.to_string_lossy().into_owned());
    vars.insert("MTTY_TRANSCRIPT_DIR".into(), dir.to_string_lossy().into_owned());
    vars.insert("MTTY_AGY_COMMAND".into(), mttyd_dir().join("fixtures/fake-acp.mjs").to_string_lossy().into_owned());
    for (k, v) in extra { vars.insert((*k).into(), (*v).into()); }
    let (tx, input) = mpsc::unbounded_channel();
    let (out, mut out_rx) = mpsc::unbounded_channel::<String>();
    let seen = Rc::new(RefCell::new(Vec::new()));
    let err = Rc::new(RefCell::new(String::new()));
    let s = Rc::clone(&seen);
    spawn_local(async move { while let Some(l) = out_rx.recv().await { s.borrow_mut().push(serde_json::from_str(&l).unwrap()); } });
    let e = Rc::clone(&err);
    let env = Env { vars, cwd: dir.clone(), kill_agent_on_drop: true };
    let io = Io { input, out, err: Rc::new(move |t: &str| e.borrow_mut().push_str(t)) };
    spawn_local(async move { main(env, io).await });
    Bridge { tx, seen, err, dir, home }
}

impl Bridge {
    fn user(&self, text: &str) {
        self.tx.send(json!({ "type": "user", "message": { "role": "user", "content": [{ "type": "text", "text": text }] } }).to_string()).unwrap();
    }
    fn send(&self, v: Value) {
        self.tx.send(v.to_string()).unwrap();
    }
    fn ctl(&self, subtype: &str, extra: Value) {
        let mut r = json!({ "subtype": subtype });
        for (k, v) in extra.as_object().unwrap() { r[k] = v.clone(); }
        self.send(json!({ "type": "control_request", "request_id": subtype, "request": r }));
    }
    fn find(&self, f: &dyn Fn(&Value) -> bool) -> Option<(usize, Value)> {
        self.seen.borrow().iter().enumerate().find(|(_, m)| f(m)).map(|(i, m)| (i, m.clone()))
    }
    async fn wait(&self, f: impl Fn(&Value) -> bool) -> (usize, Value) {
        for _ in 0..750 {
            if let Some(r) = self.find(&f) { return r; }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        panic!("timeout; seen: {:#?}\nerr: {}", self.seen.borrow(), self.err.borrow());
    }
    async fn until(&self, f: impl Fn() -> bool) {
        for _ in 0..750 {
            if f() { return; }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        panic!("timeout; seen: {:#?}\nerr: {}", self.seen.borrow(), self.err.borrow());
    }
    fn lines(&self, id: &str) -> Vec<Value> {
        std::fs::read_to_string(self.dir.join(format!("{id}.jsonl"))).unwrap().trim().split('\n').map(|l| serde_json::from_str(l).unwrap()).collect()
    }
    fn count(&self, f: impl Fn(&Value) -> bool) -> usize {
        self.seen.borrow().iter().filter(|m| f(m)).count()
    }
}

fn kind(l: &Value) -> String {
    let c = &l["message"]["content"];
    if let Some(s) = c.as_str() { return s.to_string(); }
    c[0]["type"].as_str().unwrap_or("").to_string()
}

fn is_init(m: &Value) -> bool { m["subtype"] == "init" }
fn is_result(m: &Value) -> bool { m["type"] == "result" }

fn answer_perm(b: &Bridge, req: &Value, allow: bool) {
    b.send(json!({ "type": "control_response", "response": { "request_id": req["request_id"], "response": { "behavior": if allow { "allow" } else { "deny" } } } }));
}

#[test]
fn the_bridge_asks_for_an_action_and_runs_or_stops_it() {
    for allow in [true, false] {
        block(async move {
            let b = start(&[]);
            b.user("list");
            let (_, req) = b.wait(|m| m["type"] == "control_request").await;
            answer_perm(&b, &req, allow);
            b.wait(is_result).await;
            assert_eq!(req["request"]["tool_name"], "Bash");
            assert_eq!(req["request"]["input"]["command"], "ls");
            let lines = b.lines("s1");
            // The message of the user comes first: the chat shows it after a reload, and History takes its title from it.
            assert_eq!(lines.iter().map(kind).collect::<Vec<_>>(), ["list", "thinking", "tool_use", "tool_result", "text"]);
            assert_eq!(lines.last().unwrap()["message"]["content"][0]["text"], if allow { "Done." } else { "Denied." });
            assert_eq!(lines[3]["message"]["content"][0]["is_error"], !allow);
            assert!(lines.iter().all(|l| l["cwd"] == b.dir.to_string_lossy().as_ref()), "each line carries the folder");
            // The stream names the tool call that runs: mttyd shows no silence line while it runs.
            let marks: Vec<String> = b.seen.borrow().iter().filter(|m| m["type"] == "system" && matches!(m["subtype"].as_str(), Some("tool_started" | "tool_ended")))
                .map(|m| format!("{}:{}", m["subtype"].as_str().unwrap(), m["tool_use_id"].as_str().unwrap())).collect();
            assert_eq!(marks, ["tool_started:t1", "tool_ended:t1"]);
        });
    }
}

#[test]
fn a_refused_prompt_shows_the_reason_of_the_agent() {
    block(async {
        let b = start(&[]);
        b.user("lost turn");
        let (_, r) = b.wait(is_result).await;
        assert_eq!(r["is_error"], true);
        let t = r["result"].as_str().unwrap();
        assert!(t.starts_with("Internal error: unknown_execution: ") && t.contains("/discard abc"), "{t}");
    });
}

#[test]
fn the_bridge_resumes_a_chat_skips_the_replay_and_saves_the_model_list() {
    block(async {
        let dir = tmp("acp-");
        std::fs::write(dir.join("old1.jsonl"), "{\"type\":\"user\",\"message\":{\"role\":\"user\",\"content\":\"earlier\"}}\n").unwrap();
        let models = dir.join("models.json");
        let b = start_in(dir.clone(), tmp("acp-home-"), &[("MTTY_AGY_RESUME", "old1"), ("MTTY_AGY_MODELS", models.to_str().unwrap())]);
        let (_, init) = b.wait(is_init).await;
        assert_eq!(init["session_id"], "old1");
        assert_eq!(std::fs::read_to_string(dir.join("old1.jsonl")).unwrap().trim().split('\n').count(), 1, "the replay is not written again");
        let ids: Vec<String> = serde_json::from_str::<Vec<Value>>(&std::fs::read_to_string(models).unwrap()).unwrap().iter().map(|m| m["id"].as_str().unwrap().to_string()).collect();
        assert_eq!(ids, ["m-low", "m-high"]);
    });
}

#[test]
fn resume_with_no_transcript_writes_the_replay_and_notes_only_writes_nothing() {
    for notes in [false, true] {
        block(async move {
            let extra: Vec<(&str, &str)> = if notes { vec![("MTTY_AGY_RESUME", "old2"), ("MTTY_AGY_NOTES_ONLY", "1")] } else { vec![("MTTY_AGY_RESUME", "old2")] };
            let b = start(&extra);
            b.wait(is_init).await;
            if notes { assert!(!b.dir.join("old2.jsonl").exists()); return; }
            let texts: Vec<Value> = b.lines("old2").iter().map(|l| l["message"]["content"][0]["text"].clone()).collect();
            assert_eq!(texts, [json!("old reply")]);
        });
    }
}

#[test]
fn the_bridge_sets_mode_and_effort_and_follows_a_mode_change_of_the_agent() {
    block(async {
        let dir = tmp("acp-");
        let models = dir.join("models.json");
        let b = start_in(dir.clone(), tmp("acp-home-"), &[("FAKE_ACP_MODES", "1"), ("MTTY_AGY_MODELS", models.to_str().unwrap()), ("MTTY_AGY_MODE", "plan"), ("MTTY_AGY_EFFORT", "low")]);
        let (_, init) = b.wait(is_init).await;
        // The start mode and level are set before the init: the init says them.
        assert_eq!(init["permissionMode"], "plan");
        assert_eq!(init["effort"], "low");
        let m: Vec<Value> = serde_json::from_str(&std::fs::read_to_string(models).unwrap()).unwrap();
        assert_eq!(m[0]["efforts"], json!(["low", "medium", "high"]));
        b.ctl("set_permission_mode", json!({ "mode": "acceptEdits" }));
        let (_, s1) = b.wait(|m| m["subtype"] == "status" && m["permissionMode"] == "acceptEdits").await;
        assert_eq!(s1["effort"], "low");
        b.ctl("set_effort", json!({ "effort": "max" }));
        b.wait(|m| m["subtype"] == "status" && m["effort"] == "high").await;
        // Bypass is the bridge's own: the agent mode stays.
        b.ctl("set_permission_mode", json!({ "mode": "bypassPermissions" }));
        let (bi, _) = b.wait(|m| m["subtype"] == "status" && m["permissionMode"] == "bypassPermissions").await;
        b.ctl("set_permission_mode", json!({ "mode": "manual" }));
        b.until(|| b.seen.borrow().iter().enumerate().any(|(i, m)| i > bi && m["subtype"] == "status" && m["permissionMode"] == "default")).await;
        b.ctl("set_permission_mode", json!({ "mode": "plan" }));
        b.until(|| b.seen.borrow().iter().enumerate().any(|(i, m)| i > 2 && m["subtype"] == "status" && m["permissionMode"] == "plan")).await;
        b.user("leave plan");
        b.wait(is_result).await;
        let last = b.seen.borrow().iter().filter(|m| m["subtype"] == "status").last().cloned().unwrap();
        assert_eq!(last["permissionMode"], "default");
        let sets: Vec<Value> = b.err.borrow().lines().filter_map(|l| l.strip_prefix("SET ")).map(|l| serde_json::from_str::<Value>(l).unwrap()).collect();
        let vals: Vec<Value> = sets.iter().map(|s| if s["modeId"].is_null() { s["value"].clone() } else { s["modeId"].clone() }).collect();
        assert_eq!(vals, ["plan", "low", "accept-edits", "high", "default", "plan"]);
    });
}

#[test]
fn an_antigravity_question_opens_the_form_after_the_turn_and_closes_its_card() {
    for form in [true, false] {
        block(async move {
            let b = start(&[]);
            b.user("ask me");
            let (ri, req) = b.wait(|m| m["type"] == "control_request").await;
            // The form comes after the result: a result clears the open cards of mttyd.
            assert!(ri > b.find(&is_result).unwrap().0);
            assert_eq!(req["request"]["tool_name"], "AskUserQuestion");
            assert_eq!(req["request_id"], "ask-call_q");
            let labels: Vec<&str> = req["request"]["input"]["questions"][0]["options"].as_array().unwrap().iter().map(|o| o["label"].as_str().unwrap()).collect();
            assert_eq!(labels, ["(Recommended) Red", "Green"]);
            if form {
                b.send(json!({ "type": "control_response", "response": { "request_id": req["request_id"], "response": { "behavior": "allow", "updatedInput": { "questions": req["request"]["input"]["questions"], "answers": { "Which color?": "Green" } } } } }));
            } else {
                b.user("Which color? Blue, I type it");
            }
            b.until(|| b.seen.borrow().iter().enumerate().any(|(i, m)| i > ri && is_result(m))).await;
            tokio::time::sleep(Duration::from_millis(100)).await;
            if !form { assert!(b.find(&|m| m["type"] == "control_cancel_request" && m["request_id"] == "ask-call_q").is_some(), "the form closes"); }
            let err = b.err.borrow().clone();
            assert!(err.contains("ANSWER ") && err.contains(if form { "Which color? Green" } else { "I type it" }), "{err}");
            let lines = b.lines("s1");
            let uses: Vec<&Value> = lines.iter().filter(|l| l["message"]["content"][0]["type"] == "tool_use").collect();
            assert_eq!(uses.len(), 1, "the late done update writes nothing");
            assert_eq!(uses[0]["message"]["content"][0]["name"], "AskUserQuestion");
            let res: Vec<&Value> = lines.iter().filter(|l| l["message"]["content"][0]["type"] == "tool_result").collect();
            assert_eq!(res.len(), 1);
            assert_eq!(res[0]["message"]["content"][0]["tool_use_id"], "call_q", "the card ends");
            assert_eq!(res[0]["message"]["content"][0]["content"], if form { "Which color? Green" } else { "Answered in the chat" });
        });
    }
}

#[test]
fn an_antigravity_plan_opens_the_plan_card_and_yes_leaves_plan_mode() {
    for mode in ["plan", "manual"] {
        block(async move {
            let b = start(&[("FAKE_ACP_MODES", "1"), ("MTTY_AGY_MODE", mode)]);
            b.wait(is_init).await;
            b.user("make a plan");
            b.wait(is_result).await;
            tokio::time::sleep(Duration::from_millis(150)).await;
            let req = b.find(&|m| m["type"] == "control_request");
            if mode != "plan" { assert!(req.is_none(), "no plan card outside plan mode"); return; }
            let (ri, req) = req.unwrap();
            assert_eq!(req["request"]["tool_name"], "ExitPlanMode");
            assert_eq!(req["request"]["input"]["plan"], "# Plan\n\nCreate hello.txt.");
            b.send(json!({ "type": "control_response", "response": { "request_id": req["request_id"], "response": { "behavior": "allow", "updatedInput": req["request"]["input"] } } }));
            b.until(|| b.seen.borrow().iter().enumerate().any(|(i, m)| i > ri && is_result(m))).await;
            let err = b.err.borrow().clone();
            assert!(err.contains("\"modeId\":\"default\""), "{err}");
            assert!(err.contains("APPROVED ") && err.contains("I approve the plan"), "{err}");
            assert_eq!(b.seen.borrow().iter().filter(|m| m["subtype"] == "status").last().unwrap()["permissionMode"], "default");
        });
    }
}

#[test]
fn a_client_terminal_runs_the_command_sends_its_output_live_and_makes_it_the_result() {
    for grok in [false, true] {
        block(async move {
            let b = start(if grok { &[("FAKE_ACP_GROK", "1")] } else { &[] });
            b.wait(is_init).await;
            b.user("run it in a terminal");
            b.until(|| b.count(is_result) >= 1 && b.seen.borrow().iter().any(|m| m["type"] == "tool_progress" && m["done"] == true)).await;
            tokio::time::sleep(Duration::from_millis(300)).await;
            let seen = b.seen.borrow().clone();
            let last_done = seen.iter().rposition(|m| m["type"] == "tool_progress" && m["done"] == true).unwrap();
            let last_live = seen.iter().rposition(|m| m["type"] == "tool_progress" && m["done"] != true).unwrap();
            // The end of the live output comes after the last live line, so no stale output stays on the card.
            assert!(last_done > last_live);
            assert!(seen.iter().any(|m| m["type"] == "tool_progress" && m["done"] != true && m["tool_use_id"] == "tt" && m["output"].as_str().unwrap_or("").contains("one")), "the first line shows while the command runs");
            let err = b.err.borrow().clone();
            assert!(err.contains("EXIT {\"exitCode\":0,\"signal\":null}"), "{err}");
            assert!(err.contains("OUTPUT {\"output\":\"one\\ntwo\\n\",\"truncated\":false"), "{err}");
            let lines = b.lines("s1");
            let r = lines.iter().find(|l| l["message"]["content"][0]["type"] == "tool_result").unwrap();
            assert_eq!(r["message"]["content"][0]["content"], "one\ntwo");
        });
    }
}

#[test]
fn new_closes_the_old_session() {
    block(async {
        let b = start(&[]);
        b.wait(is_init).await;
        b.send(json!({ "type": "control_request", "request_id": "n1", "request": { "subtype": "slash", "command": "new", "args": "" } }));
        b.wait(is_result).await;
        assert!(b.err.borrow().contains("CLOSE s1"));
    });
}

#[test]
fn an_acp_plan_becomes_one_todowrite_card_updated_in_place() {
    block(async {
        let b = start(&[]);
        b.wait(is_init).await;
        b.user("plan it");
        b.wait(is_result).await;
        let lines = b.lines("s1");
        let uses: Vec<Value> = lines.iter().flat_map(|l| l["message"]["content"].as_array().cloned().unwrap_or_default()).filter(|c| c["type"] == "tool_use").collect();
        assert_eq!(uses.len(), 2);
        assert_eq!(uses[0]["id"], uses[1]["id"]);
        assert_eq!(uses[0]["name"], "TodoWrite");
        assert_eq!(uses[1]["input"]["todos"], json!([{ "content": "A", "status": "completed" }, { "content": "B", "status": "pending" }]));
        assert_eq!(lines.iter().filter(|l| l["message"]["content"][0]["type"] == "tool_result").count(), 1);
    });
}

#[test]
fn sign_in_over_acp_tries_the_methods_shows_the_link_then_starts_the_session() {
    block(async {
        let b = start(&[("FAKE_ACP_AUTH", "1")]);
        b.wait(is_init).await;
        let err = b.err.borrow().clone();
        let methods: Vec<&str> = err.lines().filter_map(|l| l.strip_prefix("AUTH ")).collect();
        assert_eq!(methods, ["cached", "web"], "the terminal method is skipped");
        let (li, _) = b.find(&|m| m["subtype"] == "auth" && m["url"] == "https://example.com/login?code=1").expect("the chat shows the link of the page");
        assert!(li < b.find(&is_init).unwrap().0);
    });
}

#[test]
fn add_dir_carries_additional_directories_and_loads_the_same_session_after_a_turn() {
    block(async {
        let extra = tmp("acp-extra-");
        let b = start(&[("FAKE_ACP_DIRS", "1")]);
        b.wait(is_init).await;
        let slash = |args: &str| b.send(json!({ "type": "control_request", "request_id": format!("a{}", super::jsx::uuid4()), "request": { "subtype": "slash", "command": "add-dir", "args": args } }));
        slash(extra.join("missing").to_str().unwrap());
        b.wait(is_result).await;
        assert!(!b.err.borrow().contains("NEW [\""), "a missing folder is not added");
        slash(extra.to_str().unwrap()); // no turn yet: a new session
        b.until(|| b.err.borrow().contains("NEW [\"")).await;
        assert!(b.err.borrow().contains(&format!("NEW {}", json!([extra]))));
        b.user("plan it");
        b.until(|| b.count(is_result) >= 3 && b.seen.borrow().iter().any(|x| x["type"] == "assistant")).await;
        tokio::time::sleep(Duration::from_millis(200)).await; // busy ends right after the result
        let extra2 = tmp("acp-extra-");
        slash(extra2.to_str().unwrap()); // a turn is done: session/load with both folders
        b.until(|| b.err.borrow().contains("LOAD")).await;
        assert!(b.err.borrow().contains(&format!("LOAD {}", json!([extra, extra2]))), "{}", b.err.borrow());
    });
}

#[test]
fn session_info_update_writes_an_ai_title_line() {
    block(async {
        let b = start(&[]);
        b.wait(is_init).await;
        b.user("name it");
        b.wait(is_result).await;
        assert_eq!(b.lines("s1").iter().find(|l| l["type"] == "ai-title").unwrap()["aiTitle"], "A fine name");
    });
}

#[test]
fn an_antigravity_subagent_is_a_task_tab_until_agy_writes_the_idle_message() {
    block(async {
        let b = start(&[]);
        b.user("use a subagent");
        b.wait(is_result).await;
        let lines = b.lines("s1");
        let use_ = lines.iter().find(|l| l["message"]["content"][0]["type"] == "tool_use").unwrap()["message"]["content"][0].clone();
        assert_eq!([use_["name"].clone(), use_["input"]["description"].clone()], [json!("Task"), json!("Counter")]);
        assert_eq!(lines.iter().find(|l| l["message"]["content"][0]["type"] == "tool_result").unwrap()["message"]["content"][0]["content"], "Async agent launched: Counter");
        // agy writes the subagent and, when it ends, the idle message to the parent.
        let gen_ = |id: &str| b.home.join(".gemini/antigravity-cli/brain").join(id).join(".system_generated");
        for d in [gen_("s1").join("subagents"), gen_("s1").join("messages"), gen_("sub1").join("messages")] { std::fs::create_dir_all(d).unwrap(); }
        std::fs::write(gen_("s1").join("subagents/sub1.json"), json!({ "conversationId": "sub1", "subagentDescriptor": { "role": "Counter" }, "state": "SUBAGENT_STATE_ALIVE" }).to_string()).unwrap();
        std::fs::write(gen_("sub1").join("messages/m1.json"), json!({ "sender": "s1", "sourceMetadata": { "tool": { "toolCall": { "id": "call_9" } } } }).to_string()).unwrap();
        std::fs::write(gen_("s1").join("messages/m2.json"), json!({ "sender": "system", "content": "Subagent sub1 has gone idle. This was the subagent's most recent response: 42 files" }).to_string()).unwrap();
        let mut notice = None;
        for _ in 0..80 {
            tokio::time::sleep(Duration::from_millis(100)).await;
            notice = b.lines("s1").into_iter().find(|l| l["message"]["content"].as_str().is_some_and(|s| s.starts_with("<task-notification>")));
            if notice.is_some() { break; }
        }
        assert!(b.lines("s1").iter().any(|l| l["message"]["content"][0]["text"] == "Sub done."), "the text between turns is in the transcript");
        assert_eq!(notice.unwrap()["message"]["content"], "<task-notification><tool-use-id>call_9</tool-use-id><summary>Counter ended: 42 files</summary></task-notification>");
    });
}

#[test]
fn a_recurring_schedule_emits_cron_scheduled_and_kill_or_force_stop_emits_cron_cancelled() {
    block(async {
        let b = start(&[]);
        b.wait(is_init).await;
        b.user("schedule recurring");
        let (_, sched) = b.wait(|m| m["subtype"] == "cron_scheduled").await;
        assert_eq!([sched["id"].clone(), sched["task_id"].clone(), sched["once"].clone()], [json!("task264"), json!("c1/task-264"), json!(false)]);
        b.user("kill task");
        let (ci, _) = b.wait(|m| m["subtype"] == "cron_cancelled" && m["id"] == "task264").await;
        // Also verify the Stop force-cancel notice clears a running recurring cron via watch_tasks().
        b.user("schedule recurring");
        b.until(|| b.seen.borrow().iter().enumerate().any(|(i, m)| i > ci && m["subtype"] == "cron_scheduled")).await;
        let dir = b.home.join(".gemini/antigravity-cli/brain/s1/.system_generated/messages");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("stop.json"), json!({ "sender": "system", "content": "[Notice] All your subagents and background tasks have been stopped due to user force cancellation." }).to_string()).unwrap();
        let (_, c) = b.wait(|m| m["subtype"] == "cron_cancelled").await;
        let _ = c;
        b.until(|| b.seen.borrow().iter().enumerate().any(|(i, m)| i > ci && m["subtype"] == "cron_cancelled" && m["id"] == "task264")).await;
    });
}

#[test]
fn mid_turn_steering_flushes_text_logs_the_second_message_and_emits_one_result() {
    block(async {
        let b = start(&[]);
        b.wait(is_init).await;
        b.user("slow turn");
        b.wait(|m| m["type"] == "stream_event" && m["event"]["delta"]["text"] == "first").await;
        b.user("steer me");
        b.wait(is_result).await;
        tokio::time::sleep(Duration::from_millis(80)).await;
        assert_eq!(b.count(is_result), 1);
        let summary: Vec<Value> = b.lines("s1").iter().map(|l| if l["message"]["content"].is_string() { l["message"]["content"].clone() } else { l["message"]["content"][0]["text"].clone() }).collect();
        assert_eq!(summary, ["slow turn", "first", "steer me", "steered"]);
    });
}

#[test]
fn model_with_a_flattened_id_keeps_the_base_model() {
    block(async {
        let dir = tmp("acp-");
        std::fs::write(dir.join("old1.jsonl"), "").unwrap();
        let b = start_in(dir.clone(), tmp("acp-home-"), &[("MTTY_AGY_RESUME", "old1")]);
        b.wait(is_init).await;
        b.send(json!({ "type": "control_request", "request_id": "m1", "request": { "subtype": "slash", "command": "model", "args": "m-high-high" } }));
        b.wait(is_result).await;
        assert_eq!(b.seen.borrow().iter().filter(|m| m["subtype"] == "status").last().unwrap()["model"], "m-high");
        assert!(std::fs::read_to_string(dir.join("old1.jsonl")).unwrap().contains("Model: m-high\""));
    });
}

#[test]
fn the_sign_in_opener_writes_the_link_to_the_file_of_its_env_var() {
    let dir = tmp("acp-open-");
    let script = dir.join("xdg-open");
    std::fs::write(&script, super::OPENER_SCRIPT).unwrap();
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&script, std::fs::Permissions::from_mode(0o755)).unwrap();
    }
    let file = dir.join("it's url");
    for u in ["https://example.com/a?b=1&c=2", "https://example.com/two"] {
        assert!(std::process::Command::new(&script).arg(u).env("MTTY_AUTH_URL_FILE", &file).status().unwrap().success());
    }
    assert_eq!(std::fs::read_to_string(&file).unwrap().trim().split('\n').collect::<Vec<_>>(), ["https://example.com/a?b=1&c=2", "https://example.com/two"]);
    assert!(!super::OPENER_SCRIPT.contains("/tmp") && !super::OPENER_SCRIPT.contains("mtty-acp-auth"));
}

#[test]
fn the_sign_in_link_loses_colors_and_closing_punctuation() {
    use super::bridge::auth_url_in;
    assert_eq!(auth_url_in("Open \x1b[1mhttps://x.dev/a?code=1\x1b[0m.").as_deref(), Some("https://x.dev/a?code=1"));
    assert_eq!(auth_url_in("(see https://x.dev/b)").as_deref(), Some("https://x.dev/b"));
    assert_eq!(auth_url_in("no link"), None);
}

/// agy keeps session/prompt open while a background command runs: the reply must reach the transcript after a quiet
/// IDLE_FLUSH_MS, not at the end of the turn. A later chunk of the same turn is a new item; nothing doubles.
#[test]
fn a_reply_in_a_turn_that_stays_open_reaches_the_transcript_when_quiet() {
    block(async {
        let agent = tmp("acp-agent-").join("held.mjs");
        std::fs::write(&agent, r#"import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
const upd = u => w({ method: 'session/update', params: { sessionId: 's1', update: u } });
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({ id: m.id, result: { protocolVersion: 1, agentInfo: { name: 'held' }, agentCapabilities: {} } });
  else if (m.method === 'session/new') w({ id: m.id, result: { sessionId: 's1' } });
  else if (m.method === 'session/prompt') {
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Started' } });
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: ' it.' } });
    setTimeout(() => upd({ sessionUpdate: 'usage_update', used: 5, size: 100 }), 100);
    setTimeout(() => upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Finished.' } }), 2600);
    setTimeout(() => w({ id: m.id, result: { stopReason: 'end_turn' } }), 2800);
  } else if (m.id !== undefined && m.method) w({ id: m.id, result: {} });
});
"#).unwrap();
        let b = start(&[("MTTY_AGY_COMMAND", &agent.to_string_lossy())]);
        b.wait(is_init).await;
        b.user("run it in the background");
        let texts = |b: &Bridge| -> Vec<Value> { b.lines("s1").iter().map(|l| if l["message"]["content"].is_string() { l["message"]["content"].clone() } else { l["message"]["content"][0]["text"].clone() }).collect() };
        // The turn is still open, and the reply is in the transcript once quiet; the live text ended.
        b.until(|| std::fs::read_to_string(b.dir.join("s1.jsonl")).is_ok_and(|s| s.contains("Started it."))).await;
        assert_eq!(b.count(is_result), 0);
        assert_eq!(texts(&b), ["run it in the background", "Started it."]);
        assert!(b.find(&|m: &Value| m["type"] == "assistant" && m["message"]["content"] == json!([])).is_some(), "the live item ends");
        b.wait(is_result).await;
        assert_eq!(texts(&b), ["run it in the background", "Started it.", "Finished."]);
        let starts = b.count(|m| m["type"] == "stream_event" && m["event"]["type"] == "content_block_start");
        assert_eq!(starts, 2, "the later chunk starts a new block");
    });
}

#[test]
fn a_slow_reply_in_a_turn_stays_one_item() {
    block(async {
        let agent = tmp("acp-agent-").join("slow.mjs");
        std::fs::write(&agent, r#"import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
const upd = u => w({ method: 'session/update', params: { sessionId: 's1', update: u } });
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({ id: m.id, result: { protocolVersion: 1, agentInfo: { name: 'slow' }, agentCapabilities: {} } });
  else if (m.method === 'session/new') w({ id: m.id, result: { sessionId: 's1' } });
  else if (m.method === 'session/prompt') {
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: '**Half' } });
    setTimeout(() => upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: ' and half.**' } }), 1900);
    setTimeout(() => w({ id: m.id, result: { stopReason: 'end_turn' } }), 2000);
  } else if (m.id !== undefined && m.method) w({ id: m.id, result: {} });
});
"#).unwrap();
        let b = start(&[("MTTY_AGY_COMMAND", &agent.to_string_lossy())]);
        b.wait(is_init).await;
        b.user("go slow");
        b.wait(is_result).await;
        let texts: Vec<Value> = b.lines("s1").iter().map(|l| if l["message"]["content"].is_string() { l["message"]["content"].clone() } else { l["message"]["content"][0]["text"].clone() }).collect();
        assert_eq!(texts, ["go slow", "**Half and half.**"]);
        let starts = b.count(|m| m["type"] == "stream_event" && m["event"]["type"] == "content_block_start");
        assert_eq!(starts, 1, "a pause mid-reply does not split it");
    });
}

#[test]
fn usage_update_shows_the_context_at_once_and_the_next_start_knows_the_window() {
    block(async {
        let agent = tmp("acp-agent-").join("ctx.mjs");
        std::fs::write(&agent, r#"import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
const upd = u => w({ method: 'session/update', params: { sessionId: 's1', update: u } });
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({ id: m.id, result: { protocolVersion: 1, agentInfo: { name: 'ctx' }, agentCapabilities: {} } });
  else if (m.method === 'session/new') w({ id: m.id, result: { sessionId: 's1', models: { currentModelId: 'm1', availableModels: [{ modelId: 'm1', name: 'M1' }] } } });
  else if (m.method === 'session/prompt') {
    upd({ sessionUpdate: 'usage_update', used: 5, size: 100 });
    setTimeout(() => w({ id: m.id, result: { stopReason: 'end_turn' } }), 1500);
  } else if (m.id !== undefined && m.method) w({ id: m.id, result: {} });
});
"#).unwrap();
        let dir = tmp("acp-");
        let models = dir.join("models.json");
        let cmd = agent.to_string_lossy().into_owned();
        let extra = [("MTTY_AGY_COMMAND", cmd.as_str()), ("MTTY_AGY_MODELS", models.to_str().unwrap())];
        let b = start_in(dir.clone(), tmp("acp-home-"), &extra);
        b.wait(is_init).await;
        assert_eq!(b.count(|m| m["subtype"] == "context"), 0, "no size known on the first start");
        b.user("hi");
        let (ci, c) = b.wait(|m| m["subtype"] == "context").await;
        assert_eq!((c["used"].clone(), c["size"].clone(), c["model"].clone()), (json!(5.0), json!(100.0), json!("m1")));
        assert!(b.find(&is_result).is_none_or(|(ri, _)| ri > ci), "before the end of the turn");
        b.until(|| std::fs::read_to_string(&models).is_ok_and(|s| s.contains("contextWindow"))).await;
        let saved: Vec<Value> = serde_json::from_str(&std::fs::read_to_string(&models).unwrap()).unwrap();
        assert_eq!(saved[0]["contextWindow"], json!(100.0));
        let b2 = start_in(dir, tmp("acp-home-"), &extra);
        let (_, c2) = b2.wait(|m| m["subtype"] == "context").await;
        assert_eq!((c2["used"].clone(), c2["size"].clone()), (json!(0.0), json!(100.0)));
    });
}

#[test]
fn interleaved_thought_does_not_split_reply() {
    block(async {
        let agent = tmp("acp-agent-").join("think-mid.mjs");
        std::fs::write(&agent, r#"import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
const upd = u => w({ method: 'session/update', params: { sessionId: 's1', update: u } });
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({ id: m.id, result: { protocolVersion: 1, agentInfo: { name: 'think' }, agentCapabilities: {} } });
  else if (m.method === 'session/new') w({ id: m.id, result: { sessionId: 's1' } });
  else if (m.method === 'session/prompt') {
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Part 1 `' } });
    upd({ sessionUpdate: 'agent_thought_chunk', content: { type: 'text', text: 'checking' } });
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'code` part 2.' } });
    w({ id: m.id, result: { stopReason: 'end_turn' } });
  } else if (m.id !== undefined && m.method) w({ id: m.id, result: {} });
});
"#).unwrap();
        let b = start(&[("MTTY_AGY_COMMAND", &agent.to_string_lossy())]);
        b.wait(is_init).await;
        b.user("hi");
        b.wait(is_result).await;
        let texts: Vec<String> = b.lines("s1").iter().filter_map(|l| {
            let c = &l["message"]["content"];
            if c.is_array() && c[0]["type"] == "text" { c[0]["text"].as_str().map(str::to_string) } else { None }
        }).collect();
        assert_eq!(texts, vec!["Part 1 `code` part 2.".to_string()]);
    });
}

#[test]
fn initialize_advertises_protocol_v2_and_rpc_timeout_bounds_wedged_boot() {
    block(async {
        let agent = tmp("acp-agent-").join("wedged-boot.mjs");
        std::fs::write(&agent, r#"import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') {
    process.stderr.write('PROTO=' + m.params.protocolVersion + '\n');
    w({ id: m.id, result: { protocolVersion: 1, agentInfo: { name: 'wedged' }, agentCapabilities: {} } });
  }
  // intentionally never answer session/new
});
"#).unwrap();
        let b = start(&[("MTTY_AGY_COMMAND", &agent.to_string_lossy()), ("MTTY_ACP_RPC_TIMEOUT_MS", "200")]);
        let (_, r) = b.wait(is_result).await;
        assert_eq!(r["is_error"], true);
        let msg = r["result"].as_str().unwrap();
        assert!(msg.contains("session/new timed out"), "{msg}");
        assert!(b.err.borrow().contains("PROTO=2"), "stderr: {}", b.err.borrow());
    });
}

#[test]
fn cancel_confirm_timeout_emits_error_and_reaps_agent_process_group() {
    block(async {
        let dir = tmp("acp-cancel-");
        let child_pid_file = dir.join("child.pid");
        let agent = dir.join("wedged-cancel.mjs");
        std::fs::write(&agent, format!(r#"import {{ createInterface }} from 'node:readline';
import {{ spawn }} from 'node:child_process';
import {{ writeFileSync }} from 'node:fs';
const w = o => process.stdout.write(JSON.stringify({{ jsonrpc: '2.0', ...o }}) + '\n');
const sub = spawn('sleep', ['60'], {{ stdio: 'ignore' }});
writeFileSync({:?}, String(sub.pid));
createInterface({{ input: process.stdin }}).on('line', l => {{
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({{ id: m.id, result: {{ protocolVersion: 1, agentInfo: {{ name: 'wedged' }}, agentCapabilities: {{}} }} }});
  else if (m.method === 'session/new') w({{ id: m.id, result: {{ sessionId: 's1' }} }});
  // intentionally hang session/prompt and ignore session/cancel
}});
"#, child_pid_file.to_string_lossy())).unwrap();
        let b = start_in(dir.clone(), tmp("acp-home-"), &[("MTTY_AGY_COMMAND", &agent.to_string_lossy()), ("MTTY_ACP_CANCEL_TIMEOUT_MS", "200")]);
        b.wait(is_init).await;
        b.until(|| child_pid_file.exists()).await;
        let child_pid: i32 = std::fs::read_to_string(&child_pid_file).unwrap().trim().parse().unwrap();
        assert_eq!(unsafe { libc::kill(child_pid, 0) }, 0, "child should be alive before cancel");
        b.user("hang forever");
        b.wait(|m| m["type"] == "stream_event" && m["event"]["type"] == "message_start").await;
        b.ctl("interrupt", json!({}));
        let (_, r) = b.wait(is_result).await;
        assert_eq!(r["is_error"], true);
        assert_eq!(r["stop_reason"], "cancelled");
        assert!(r["result"].as_str().unwrap().contains("did not respond to cancel"), "{r}");
        b.until(|| unsafe { libc::kill(child_pid, 0) } != 0).await;
    });
}

#[test]
fn stderr_tail_is_sanitized_and_included_in_boot_crash_error() {
    block(async {
        let agent = tmp("acp-agent-").join("crash-boot.mjs");
        std::fs::write(&agent, r#"
process.stderr.write('Crash: Bearer eyJhbGciOiJIUzI1NiJ9.supersecret and sk-ant-api03-abcdef1234567890\n');
process.exit(1);
"#).unwrap();
        let b = start(&[("MTTY_AGY_COMMAND", &agent.to_string_lossy())]);
        let (_, r) = b.wait(is_result).await;
        assert_eq!(r["is_error"], true);
        let msg = r["result"].as_str().unwrap();
        assert!(msg.contains("Crash: Bearer [REDACTED] and [REDACTED]"), "{msg}");
        assert!(!msg.contains("supersecret") && !msg.contains("abcdef1234567890"), "secrets leaked: {msg}");
    });
}

#[test]
fn session_load_replay_idle_fallback_completes_stalled_resume() {
    block(async {
        let agent = tmp("acp-agent-").join("stall-load.mjs");
        std::fs::write(&agent, r#"import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
const upd = u => w({ method: 'session/update', params: { sessionId: 'resumed-1', update: u } });
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({ id: m.id, result: { protocolVersion: 1, agentInfo: { name: 'stall' }, agentCapabilities: { loadSession: true } } });
  else if (m.method === 'session/load') {
    upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'replayed reply' } });
    // intentionally stall without sending session/load response
  }
});
"#).unwrap();
        let b = start(&[
            ("MTTY_AGY_COMMAND", &agent.to_string_lossy()),
            ("MTTY_AGY_RESUME", "resumed-1"),
            ("MTTY_ACP_LOAD_IDLE_MS", "200"),
            ("MTTY_ACP_RPC_TIMEOUT_MS", "5000"),
        ]);
        let (_, init) = b.wait(is_init).await;
        assert_eq!(init["session_id"], "resumed-1");
        let texts: Vec<Value> = b.lines("resumed-1").iter().map(|l| l["message"]["content"][0]["text"].clone()).collect();
        assert_eq!(texts, [json!("replayed reply")]);
    });
}

#[test]
fn a_late_answer_of_session_load_sets_the_mode_and_the_replay_never_shows_as_new() {
    for had in [true, false] {
        block(async move {
            let agent = tmp("acp-agent-").join("late-load.mjs");
            std::fs::write(&agent, r#"import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
const upd = u => w({ method: 'session/update', params: { sessionId: 'r1', update: u } });
const say = text => upd({ sessionUpdate: 'agent_message_chunk', content: { type: 'text', text } });
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({ id: m.id, result: { protocolVersion: 1, agentCapabilities: { loadSession: true } } });
  else if (m.method === 'session/load') {
    upd({ sessionUpdate: 'available_commands_update', availableCommands: [] });
    setTimeout(() => say('OLD ONE'), 500);
    setTimeout(() => { say('OLD TWO'); w({ id: m.id, result: { modes: { currentModeId: 'default', availableModes: [{ id: 'default', name: 'Default' }, { id: 'plan', name: 'Plan' }] } } }); }, 1200);
  }
  else if (m.method === 'session/set_mode') { process.stderr.write(`SET ${m.params.modeId}\n`); w({ id: m.id, result: {} }); }
  else if (m.method === 'session/prompt') { say('NEW'); w({ id: m.id, result: { stopReason: 'end_turn' } }); }
});
"#).unwrap();
            let dir = tmp("acp-");
            let file = dir.join("r1.jsonl");
            if had { std::fs::write(&file, "{\"type\":\"user\",\"message\":{\"content\":\"kept\"}}\n").unwrap(); }
            let b = start_in(dir, tmp("acp-home-"), &[("MTTY_AGY_COMMAND", &agent.to_string_lossy()), ("MTTY_AGY_RESUME", "r1"), ("MTTY_AGY_MODE", "plan"), ("MTTY_ACP_LOAD_IDLE_MS", "300")]);
            b.wait(is_init).await;
            assert!(had || std::fs::read_to_string(&file).unwrap().contains("OLD ONE"), "the list of commands alone does not open the chat");
            b.wait(|m| is_init(m) && m["permissionMode"] == "plan").await;
            assert!(b.err.borrow().contains("SET plan"));
            b.user("go");
            b.wait(is_result).await;
            let live = b.seen.borrow().iter().map(|m| m["event"]["delta"]["text"].as_str().unwrap_or("").to_string()).collect::<String>();
            assert_eq!(live, "NEW");
            let text = std::fs::read_to_string(&file).unwrap();
            for old in ["OLD ONE", "OLD TWO"] { assert_eq!(text.matches(old).count(), if had { 0 } else { 1 }); }
        });
    }
}

#[test]
fn a_client_terminal_has_no_stdin_and_a_background_child_does_not_hold_its_end() {
    block(async {
        let agent = tmp("acp-agent-").join("term.mjs");
        std::fs::write(&agent, r#"import { createInterface } from 'node:readline';
const w = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
let prompt;
createInterface({ input: process.stdin }).on('line', l => {
  const m = JSON.parse(l);
  if (m.method === 'initialize') w({ id: m.id, result: { protocolVersion: 1, agentCapabilities: {} } });
  else if (m.method === 'session/new') w({ id: m.id, result: { sessionId: 's1' } });
  else if (m.method === 'session/prompt') { prompt = m.id; w({ id: 'c', method: 'terminal/create', params: { command: 'cat; echo end; sleep 8 & echo started' } }); }
  else if (m.id === 'c') { globalThis.t = m.result.terminalId; w({ id: 'x', method: 'terminal/wait_for_exit', params: { terminalId: t } }); }
  else if (m.id === 'x') { process.stderr.write(`EXIT ${JSON.stringify(m.result)}\n`); w({ id: 'o', method: 'terminal/output', params: { terminalId: t } }); }
  else if (m.id === 'o') { process.stderr.write(`OUT ${JSON.stringify(m.result.output)}\n`); w({ id: prompt, result: { stopReason: 'end_turn' } }); }
});
"#).unwrap();
        let b = start(&[("MTTY_AGY_COMMAND", &agent.to_string_lossy())]);
        b.wait(is_init).await;
        let at = std::time::Instant::now();
        b.user("run");
        b.wait(is_result).await;
        assert!(at.elapsed() < Duration::from_secs(5));
        b.until(|| b.err.borrow().contains("OUT ")).await;
        let err = b.err.borrow().clone();
        assert!(err.contains(r#"EXIT {"exitCode":0"#) && err.contains(r#"OUT "end\nstarted\n""#), "{err}");
    });
}

#[test]
fn a_slash_command_during_a_turn_does_not_end_the_turn() {
    block(async {
        let b = start(&[]);
        b.user("list");
        let (_, req) = b.wait(|m| m["type"] == "control_request").await;
        b.ctl("slash", json!({ "command": "status", "args": "" }));
        b.until(|| b.lines("s1").iter().any(|l| l.to_string().contains("**Status**"))).await;
        tokio::time::sleep(Duration::from_millis(100)).await;
        assert_eq!(b.count(is_result), 0);
        answer_perm(&b, &req, true);
        b.wait(is_result).await;
        assert_eq!(b.count(is_result), 1);
        // With no turn the command ends itself.
        b.ctl("slash", json!({ "command": "status", "args": "" }));
        b.until(|| b.count(is_result) == 2).await;
    });
}
