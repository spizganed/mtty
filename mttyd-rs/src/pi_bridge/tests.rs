//! The bridge for chat-only pi and Oh My Pi: the pure parts, and the bridge in this process against the fake `pi --mode rpc` of
//! mttyd/fixtures/fake-pi.mjs (run through node).

use super::*;
use std::future::Future;

fn fixtures() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../mttyd/fixtures")
}

fn tmp(prefix: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("{prefix}{}", &crate::agents::uuid()[..8]));
    std::fs::create_dir_all(&d).unwrap();
    d
}

fn block<F: Future>(f: F) -> F::Output {
    let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
    tokio::task::LocalSet::new().block_on(&rt, f)
}

#[test]
fn model_ref_images_of_and_lf_records() {
    assert_eq!(model_ref("opencode/deepseek/v4"), Some(("opencode".into(), "deepseek/v4".into())));
    assert_eq!(model_ref("nomodel"), None);
    assert_eq!(model_ref("/x"), None);
    assert_eq!(model_ref("x/"), None);
    let content = json!([{ "type": "text", "text": "hi" }, { "type": "image", "source": { "type": "path", "path": "/a.jpg", "media_type": "image/jpeg" } }, { "type": "image", "source": { "type": "path", "path": "/gone" } }]);
    let read = |p: &str| if p == "/gone" { Err(std::io::Error::other("gone")) } else { Ok(b"ABC".to_vec()) };
    assert_eq!(images_of(&content, &read), vec![json!({ "type": "image", "data": "QUJD", "mimeType": "image/jpeg" })]);
    assert_eq!(text_of(&content), "hi");
    let mut lf = LfRecords::default();
    let mut got = lf.feed("{\"a\":\"x\u{2028}y\"}\r\n{\"b\"".as_bytes());
    got.extend(lf.feed(b":1}\n\n"));
    assert_eq!(got, vec!["{\"a\":\"x\u{2028}y\"}", "{\"b\":1}"], "only LF ends a record");
}

#[test]
fn ui_questions_and_ui_answer_the_dialogs_of_pi_extensions_as_the_question_form() {
    let sel = json!({ "id": "u1", "method": "select", "title": "Pick", "options": ["A", "B"] });
    let labels: Vec<Value> = ui_questions(&sel).unwrap()[0]["options"].as_array().unwrap().iter().map(|o| o["label"].clone()).collect();
    assert_eq!(labels, vec![json!("A"), json!("B")]);
    assert_eq!(ui_answer(&sel, &json!({ "behavior": "allow", "updatedInput": { "answers": { "Pick": "B" } } })), json!({ "type": "extension_ui_response", "id": "u1", "value": "B" }));
    assert_eq!(ui_answer(&sel, &json!({ "behavior": "deny" })), json!({ "type": "extension_ui_response", "id": "u1", "cancelled": true }));
    let conf = json!({ "id": "u2", "method": "confirm", "title": "Clear?", "message": "All goes." });
    assert_eq!(ui_questions(&conf).unwrap()[0]["question"], "Clear?\nAll goes.");
    assert_eq!(ui_answer(&conf, &json!({ "behavior": "allow", "updatedInput": { "answers": { "Clear?\nAll goes.": "No" } } })), json!({ "type": "extension_ui_response", "id": "u2", "confirmed": false }));
    let input = json!({ "id": "u3", "method": "input", "title": "Name" });
    assert_eq!(ui_questions(&input).unwrap()[0]["options"], json!([]));
    assert_eq!(ui_answer(&input, &json!({ "behavior": "allow", "updatedInput": { "answers": { "Name": "Kot" } } })), json!({ "type": "extension_ui_response", "id": "u3", "value": "Kot" }));
    assert_eq!(ui_questions(&json!({ "method": "notify" })), None);
}

#[test]
fn stream_of_a_run_is_one_turn_a_message_ends_the_live_block_the_cost_adds_up_an_error_and_an_abort_end_the_turn() {
    let mut st = St { context_window: Some(json!(1000)), model: Some("p/m".into()), who: "pi".into(), ..Default::default() };
    let types = |evs: Vec<Value>, st: &mut St| -> Vec<String> {
        evs.iter().flat_map(|e| stream_of(e, st)).map(|o| if o["type"] == "stream_event" { jstr(&o["event"]["type"]) } else { jstr(&o["type"]) }).collect()
    };
    assert_eq!(types(vec![json!({ "type": "agent_start" }), json!({ "type": "agent_start" })], &mut st), vec!["message_start"], "a retry is no new turn");
    assert_eq!(
        types(vec![
            json!({ "type": "message_update", "assistantMessageEvent": { "type": "text_delta", "delta": "x" } }),
            json!({ "type": "message_end", "message": { "role": "user" } }),
            json!({ "type": "message_end", "message": { "role": "assistant", "usage": { "input": 3, "cost": { "total": 0.5 } } } }),
        ], &mut st),
        vec!["content_block_delta", "assistant"]
    );
    let call = json!({ "type": "message_end", "message": { "role": "assistant", "content": [{ "type": "toolCall", "id": "c1", "name": "bash", "arguments": {} }] } });
    assert_eq!(stream_of(&call, &mut st)[1], json!({ "type": "system", "subtype": "tool_started", "tool_use_id": "c1" }));
    let done = json!({ "type": "message_end", "message": { "role": "toolResult", "toolCallId": "c1" } });
    assert_eq!(stream_of(&done, &mut st), [json!({ "type": "system", "subtype": "tool_ended", "tool_use_id": "c1" })]);
    let end = &stream_of(&json!({ "type": "agent_settled", "aborted": false }), &mut st)[0];
    assert_eq!((end["total_cost_usd"].as_f64(), end["is_error"].clone(), end["modelUsage"]["p/m"]["contextWindow"].clone()), (Some(0.5), json!(false), json!(1000)));
    assert!(end.get("stop_reason").is_none());
    assert_eq!(stream_of(&json!({ "type": "agent_settled" }), &mut st), Vec::<Value>::new(), "no turn runs: no result");
    stream_of(&json!({ "type": "agent_start" }), &mut st);
    stream_of(&json!({ "type": "message_end", "message": { "role": "assistant", "stopReason": "error", "errorMessage": "429" } }), &mut st);
    let err = &stream_of(&json!({ "type": "agent_settled", "aborted": true }), &mut st)[0];
    assert_eq!((err["is_error"].clone(), err["result"].clone(), err["stop_reason"].clone()), (json!(true), json!("429"), json!("cancelled")));
}

#[test]
fn oh_my_pi_ends_a_turn_with_prompt_result_and_a_run_of_a_background_job_with_session_settled() {
    let mut st = St { who: "Oh My Pi".into(), ..Default::default() };
    let failed = |m: &str| json!({ "type": "message_end", "message": { "role": "assistant", "stopReason": "error", "errorMessage": m } });
    let result = |status: &str, invoked: bool| json!({ "type": "prompt_result", "id": "b1", "agentInvoked": invoked, "status": status });
    stream_of(&json!({ "type": "agent_start" }), &mut st);
    stream_of(&failed("overloaded"), &mut st);
    stream_of(&json!({ "type": "message_end", "message": { "role": "assistant" } }), &mut st);
    assert_eq!(stream_of(&json!({ "type": "agent_end" }), &mut st), Vec::<Value>::new(), "a retry or a queued message can follow");
    assert_eq!(stream_of(&result("completed", false), &mut st), Vec::<Value>::new(), "a command beside the run ends no turn");
    let end = stream_of(&result("completed", true), &mut st);
    assert_eq!((end.len(), end[0]["is_error"].clone()), (1, json!(false)), "the retry worked");
    assert_eq!(stream_of(&json!({ "type": "session_settled" }), &mut st), Vec::<Value>::new());
    stream_of(&json!({ "type": "agent_start" }), &mut st);
    assert_eq!(stream_of(&result("aborted", true), &mut st)[0]["stop_reason"], "cancelled");
    stream_of(&json!({ "type": "agent_start" }), &mut st);
    assert_eq!(stream_of(&json!({ "type": "session_settled" }), &mut st).len(), 1);
    let mut early = result("error", false);
    early["error"] = json!({ "message": "No model" });
    assert_eq!(stream_of(&early, &mut st)[0]["result"], "No model", "a message that never reached the agent still gets an answer");
}

#[test]
fn sign_in_error_a_login_error_gets_the_sign_in_text_another_error_stays() {
    assert_eq!(sign_in_error("No API key found for anthropic", "pi"), "pi is not signed in. Tap Sign In.\nNo API key found for anthropic");
    assert!(sign_in_error("401 Unauthorized", "Oh My Pi").starts_with("Oh My Pi is not signed in."));
    assert_eq!(sign_in_error("Model not found", "pi"), "Model not found");
}

struct Bridge {
    tx: mpsc::UnboundedSender<String>,
    seen: Rc<RefCell<Vec<Value>>>,
    err: Rc<RefCell<String>>,
    dir: PathBuf,
    code: Rc<Cell<Option<i32>>>,
}

fn start(extra: &[(&str, &str)]) -> Bridge {
    let dir = tmp("pirpc-");
    let mut vars: HashMap<String, String> = std::env::vars().collect();
    vars.insert("MTTY_PI_SCRIPT".into(), fixtures().join("fake-pi.mjs").display().to_string());
    vars.insert("MTTY_PI_SESSIONS".into(), dir.join("sess").display().to_string());
    vars.insert("MTTY_TRANSCRIPT_DIR".into(), dir.display().to_string());
    for (k, v) in extra {
        vars.insert((*k).into(), (*v).into());
    }
    let (tx, input) = mpsc::unbounded_channel();
    let (out, mut out_rx) = mpsc::unbounded_channel::<String>();
    let seen = Rc::new(RefCell::new(Vec::new()));
    let err = Rc::new(RefCell::new(String::new()));
    let code = Rc::new(Cell::new(None));
    let s = Rc::clone(&seen);
    spawn_local(async move {
        while let Some(l) = out_rx.recv().await {
            s.borrow_mut().push(serde_json::from_str(&l).unwrap());
        }
    });
    let e = Rc::clone(&err);
    let c = Rc::clone(&code);
    spawn_local(async move { c.set(Some(main(vars, Io { input, out, err: Rc::new(move |t: &str| e.borrow_mut().push_str(t)) }).await)) });
    Bridge { tx, seen, err, dir, code }
}

impl Bridge {
    fn put(&self, v: Value) {
        self.tx.send(v.to_string()).unwrap();
    }
    fn user(&self, text: &str, extra: Vec<Value>) {
        let mut content = vec![json!({ "type": "text", "text": text })];
        content.extend(extra);
        self.put(json!({ "type": "user", "message": { "role": "user", "content": content } }));
    }
    fn err(&self) -> String {
        self.err.borrow().clone()
    }
    fn len(&self) -> usize {
        self.seen.borrow().len()
    }
    async fn wait_from(&self, from: usize, f: impl Fn(&Value) -> bool) -> Value {
        for _ in 0..400 {
            if let Some(m) = self.seen.borrow().iter().skip(from).find(|m| f(m)) {
                return m.clone();
            }
            tokio::time::sleep(Duration::from_millis(15)).await;
        }
        panic!("timeout; seen {}; err {}", serde_json::to_string(&*self.seen.borrow()).unwrap().chars().take(800).collect::<String>(), self.err());
    }
    async fn wait(&self, f: impl Fn(&Value) -> bool) -> Value {
        self.wait_from(0, f).await
    }
}

fn kind(o: &Value) -> String {
    let e = &o["event"];
    if o["type"] != "stream_event" { jstr(&o["type"]) } else if e["delta"]["type"].is_string() { jstr(&e["delta"]["type"]) } else { jstr(&e["type"]) }
}

#[test]
fn the_pi_bridge_init_a_turn_with_live_text_and_an_image_the_model_the_thinking_level_and_the_slash_commands() {
    block(async {
        let b = start(&[("MTTY_PI_MODEL", "prov/m1"), ("MTTY_PI_THINKING", "high"), ("MTTY_PI_CONTINUE", "1")]);
        let init = b.wait(|m| m["subtype"] == "init").await;
        assert_eq!((init["session_id"].clone(), init["model"].clone(), init["effort"].clone()), (json!("s1.jsonl"), json!("prov/m1"), json!("medium")));
        let cmds = init["slash_commands"].as_array().unwrap();
        assert!(cmds.iter().any(|c| c["name"] == "skill:review"));
        assert_eq!(cmds.iter().filter(|c| c["name"] == "model").count(), 1, "the own command wins");
        assert!(Regex::new(r#"ARGS \["--mode","rpc","--session-dir",".*sess","--model","prov/m1","--thinking","high","-c"\]"#).unwrap().is_match(&b.err()), "{}", b.err());
        let img = b.dir.join("a.png");
        std::fs::write(&img, "PNG").unwrap();
        b.user("hello", vec![json!({ "type": "image", "source": { "type": "path", "path": img, "media_type": "image/png" } })]);
        let res = b.wait(|m| m["type"] == "result").await;
        let seen = b.seen.borrow().clone();
        let upto = seen.iter().position(|m| *m == res).unwrap();
        let kinds: Vec<String> = seen[..upto].iter().map(kind).filter(|k| k != "system" && k != "control_response").collect();
        assert_eq!(kinds, vec!["message_start", "thinking_delta", "content_block_start", "text_delta", "assistant"]);
        let text = seen.iter().find(|o| o["event"]["delta"]["type"] == "text_delta").unwrap()["event"]["delta"]["text"].clone();
        assert_eq!(text, "echo hello 1 image\u{2028}end");
        assert_eq!(res["total_cost_usd"].as_f64(), Some(0.25));
        // The pills of the app.
        b.put(json!({ "type": "control_request", "request_id": "r1", "request": { "subtype": "set_model", "model": "prov2/m9" } }));
        b.put(json!({ "type": "control_request", "request_id": "r2", "request": { "subtype": "set_effort", "effort": "low" } }));
        b.wait(|m| m["subtype"] == "status" && m["effort"] == "low").await;
        assert!(Regex::new(r#"CMD .*"type":"set_model","provider":"prov2","modelId":"m9""#).unwrap().is_match(&b.err()), "{}", b.err());
        // A slash command of the bridge writes its reply to the notes and ends with a result that counts no turn.
        let before = b.len();
        b.user("/status", vec![]);
        b.wait_from(before, |m| m["type"] == "result").await;
        let notes: Vec<Value> = std::fs::read_to_string(b.dir.join("s1.jsonl.jsonl")).unwrap().lines().map(|l| serde_json::from_str(l).unwrap()).collect();
        assert_eq!(notes[0]["message"]["content"], "/status");
        assert!(jstr(&notes[1]["message"]["content"][0]["text"]).contains("Model: prov2/m9"));
        assert!(!b.seen.borrow()[before..].iter().any(|m| m["event"]["type"] == "message_start"));
        b.user("/new", vec![]);
        b.wait(|m| m["subtype"] == "init" && m["session_id"] == "s2.jsonl").await;
    });
}

#[test]
fn the_pi_bridge_a_dialog_of_an_extension_a_stop_a_steer_and_a_failed_turn() {
    block(async {
        let b = start(&[]);
        b.wait(|m| m["subtype"] == "init").await;
        b.user("ask me", vec![]);
        let req = b.wait(|m| m["type"] == "control_request").await;
        assert_eq!(req["request"]["tool_name"], "AskUserQuestion");
        let mut input = req["request"]["input"].clone();
        input["answers"] = json!({ "Pick one": "B" });
        b.put(json!({ "type": "control_response", "response": { "request_id": req["request_id"], "response": { "behavior": "allow", "updatedInput": input } } }));
        b.wait(|m| m["event"]["delta"]["text"] == "picked B").await;
        b.wait(|m| m["type"] == "result").await;
        let n = b.len();
        b.user("wait here", vec![]);
        b.user("and also this", vec![]); // at once, before pi reports agent_start: still a steer
        tokio::time::sleep(Duration::from_millis(200)).await;
        assert!(Regex::new(r#"CMD .*"message":"and also this","streamingBehavior":"steer""#).unwrap().is_match(&b.err()), "{}", b.err());
        b.put(json!({ "type": "control_request", "request_id": "stop", "request": { "subtype": "interrupt" } }));
        let stopped = b.wait_from(n, |m| m["type"] == "result").await;
        assert_eq!(stopped["stop_reason"], "cancelled");
        let n = b.len();
        b.user("fail now", vec![]);
        let failed = b.wait_from(n, |m| m["type"] == "result").await;
        assert_eq!((failed["is_error"].clone(), failed["result"].clone()), (json!(true), json!("429: limit")));
    });
}

#[test]
fn a_fast_turn_is_over_and_a_stop_answers_dialogs_and_ends_a_deaf_pi() {
    block(async {
        let b = start(&[("MTTY_PI_STOP_MS", "300")]);
        b.wait(|m| m["subtype"] == "init").await;
        b.user("one", vec![]);
        b.wait(|m| m["type"] == "result").await;
        tokio::time::sleep(Duration::from_millis(100)).await;
        let n = b.len();
        b.user("two", vec![]);
        b.wait_from(n, |m| m["type"] == "result").await;
        assert!(!b.err().contains("steer"), "a message to an idle pi is no steer: {}", b.err());
        let n = b.len();
        b.user("ask me", vec![]);
        b.wait_from(n, |m| m["type"] == "control_request").await;
        b.put(json!({ "type": "control_request", "request_id": "s1", "request": { "subtype": "interrupt" } }));
        b.wait_from(n, |m| m["type"] == "result").await;
        assert!(b.err().contains(r#""cancelled":true"#), "{}", b.err());
        let n = b.len();
        b.user("wait, deaf one", vec![]);
        tokio::time::sleep(Duration::from_millis(100)).await;
        b.put(json!({ "type": "control_request", "request_id": "s2", "request": { "subtype": "interrupt" } }));
        let r = b.wait_from(n, |m| m["type"] == "result").await;
        assert!(jstr(&r["result"]).contains("did not stop"), "{r}");
    });
}

#[test]
fn the_pi_bridge_a_pi_that_hangs_at_the_start_ends_with_its_error_text() {
    block(async {
        // The start window must hold a node start of the fake pi under a full parallel test run on a phone.
        let b = start(&[("FAKE_PI_HANG", "1"), ("MTTY_PI_START_MS", "2500")]);
        let r = b.wait(|m| m["type"] == "result").await;
        assert_eq!(r["is_error"], true);
        assert!(Regex::new(r"^pi did not start: (?s:.*)not found(?s:.*)zen/y").unwrap().is_match(&jstr(&r["result"])), "{r}");
        for _ in 0..200 {
            if b.code.get().is_some() {
                break;
            }
            tokio::time::sleep(Duration::from_millis(15)).await;
        }
        assert_eq!(b.code.get(), Some(1));
        assert_eq!(b.seen.borrow().iter().filter(|m| m["type"] == "result").count(), 1, "one failure, one result");
    });
}

#[test]
fn the_pi_bridge_without_its_env_says_so() {
    block(async {
        let (_tx, input) = mpsc::unbounded_channel();
        let (out, mut rx) = mpsc::unbounded_channel();
        let code = main(HashMap::new(), Io { input, out, err: Rc::new(|_: &str| {}) }).await;
        assert_eq!(code, 1);
        assert!(rx.recv().await.unwrap().contains("needs MTTY_PI_SCRIPT and MTTY_PI_SESSIONS"));
    });
}
