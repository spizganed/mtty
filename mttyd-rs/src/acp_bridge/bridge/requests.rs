//! Questions and plans, the requests of the agent, and the two input streams (agent and app).

use super::*;

impl B {
    // ---- questions and plans -------------------------------------------------------------------------------------------

    /// The questions of the turn that ended go to the app as the form of AskUserQuestion. After the result: a result clears the
    /// open cards of mttyd. The answer comes back as the next message of the user, since agy ended the turn already.
    pub(super) fn ask_open(&self) {
        let asks: Vec<(String, Ask)> = self.st(|s| s.asks.0.clone());
        for (id, a) in asks {
            if a.shown { continue; }
            self.st(|s| if let Some((_, x)) = s.asks.0.iter_mut().find(|(k, _)| *k == id) { x.shown = true });
            let request = match &a.plan {
                Some(p) => json!({ "subtype": "can_use_tool", "tool_name": "ExitPlanMode", "input": { "plan": p }, "permission_suggestions": [] }),
                None => json!({ "subtype": "can_use_tool", "tool_name": "AskUserQuestion", "input": { "questions": a.questions }, "permission_suggestions": [] }),
            };
            self.out(json!({ "type": "control_request", "request_id": format!("ask-{id}"), "request": request }));
        }
    }

    /// The card of a closed question ends too: a tool_use with no result spins for ever.
    pub(super) fn ask_close(&self) {
        let asks: Vec<(String, Ask)> = self.st(|s| s.asks.0.clone());
        if asks.is_empty() { return; }
        for (id, a) in asks {
            self.out(json!({ "type": "control_cancel_request", "request_id": format!("ask-{id}") }));
            if a.plan.is_some() { continue; } // the card of the plan file ended already
            self.st(|s| { s.tools.remove(&id); s.answered.insert(id.clone()); });
            self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": "Answered in the chat" }] }));
        }
        self.st(|s| s.asks.clear());
        self.end_live();
    }

    pub(super) fn ask_answer(self: &Rc<Self>, id: &str, response: &Value) {
        let Some(a) = self.st(|s| s.asks.remove(id)) else { return };
        // An approved plan: agy leaves plan mode (to default: it asks before edits and commands) and goes on. No: it keeps
        // planning, and the user says what to change in a message.
        if a.plan.is_some() {
            if response["behavior"] != "allow" { return; }
            let me = Rc::clone(self);
            spawn_local(async move {
                let _ = me.set_mode("manual").await;
                me.status();
                me.send(json!({ "role": "user", "content": [{ "type": "text", "text": "I approve the plan. Go ahead." }] }));
            });
            return;
        }
        self.st(|s| { s.tools.remove(id); s.answered.insert(id.to_string()); });
        let given = if response["behavior"] == "allow" { response["updatedInput"]["answers"].clone() } else { Value::Null };
        let text = if truthy(&given) { answer_text(a.questions.as_ref().unwrap_or(&Value::Null), &given) } else { String::new() };
        self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": if text.is_empty() { "The user closed the questions without an answer".to_string() } else { text.clone() }, "is_error": text.is_empty() }] }));
        self.end_live();
        if !text.is_empty() { self.send(json!({ "role": "user", "content": [{ "type": "text", "text": text }] })); }
    }
    // ---- requests of the agent ---------------------------------------------------------------------------------------

    pub(super) fn on_request(self: &Rc<Self>, id: &Value, method: &str, p: &Value) {
        // A request that crossed a Stop on its way: nothing of this turn may start any more.
        let stopping = self.st(|s| s.stopping());
        if stopping && method == "terminal/create" {
            return self.write(json!({ "id": id, "error": { "code": -32000, "message": "The user stopped the turn" } }));
        }
        if method.starts_with("terminal/") { return self.terminal(id, method, p); }
        if method != "session/request_permission" {
            return self.write(json!({ "id": id, "error": { "code": -32601, "message": format!("unsupported: {method}") } }));
        }
        if stopping { return self.write(json!({ "id": id, "result": { "outcome": { "outcome": "cancelled" } } })); }
        let options: Vec<Value> = p["options"].as_array().cloned().unwrap_or_default();
        if self.st(|s| s.bypass) {
            let outcome = match permission_pick(&options, &json!({ "behavior": "allow" })) {
                Some(a) if !a["optionId"].is_null() => json!({ "outcome": "selected", "optionId": a["optionId"] }),
                _ => json!({ "outcome": "cancelled" }),
            };
            return self.write(json!({ "id": id, "result": { "outcome": outcome } }));
        }
        // `toolCall` can hold only what changed: the card needs the whole call.
        let known = self.st(|s| s.tools.get(&jstr0(&p["toolCall"]["toolCallId"])).cloned());
        let call = tool_step(known.as_ref(), &p["toolCall"], 0).call;
        let t = tool_of(&call);
        let input = permission_input(&call, &options);
        let key = jstr(id);
        // An "always" option of the agent is the "always" button of the app: a suggestion that the answer sends back.
        let always = if options.iter().any(|o| o["kind"] == "allow_always") { json!([{ "type": "addRules", "behavior": "allow", "destination": "session", "rules": [{ "toolName": t.name }] }]) } else { json!([]) };
        self.st(|s| s.waiting.insert(key.clone(), (id.clone(), options)));
        self.out(json!({ "type": "control_request", "request_id": key, "request": { "subtype": "can_use_tool", "tool_name": t.name, "input": input, "permission_suggestions": always } }));
    }

    pub(super) fn answer(self: &Rc<Self>, m: &Value) {
        let id = if m["response"]["request_id"].is_null() { "undefined".to_string() } else { jstr(&m["response"]["request_id"]) };
        if let Some(rest) = id.strip_prefix("ask-") {
            self.ask_answer(rest, &m["response"]["response"]);
            return;
        }
        let Some((id, options)) = self.st(|s| s.waiting.remove(&id)) else { return };
        let pick = permission_pick(&options, &m["response"]["response"]);
        let outcome = match pick { Some(p) => json!({ "outcome": "selected", "optionId": p["optionId"] }), None => json!({ "outcome": "cancelled" }) };
        self.write(json!({ "id": id, "result": { "outcome": outcome } }));
    }

    // ---- the two input streams -----------------------------------------------------------------------------------------

    pub(super) fn on_agent_line(self: &Rc<Self>, line: &str) {
        let m = match parse_line(line) {
            Ok(m) => m,
            Err(e) => {
                // A plain log line of the agent on its stdout is no loss.
                if line.starts_with('{') { (self.err)(&format!("bad line of the agent ({e}): {}\n", line.chars().take(200).collect::<String>())); }
                return;
            }
        };
        if !m.is_object() { return; }
        let has_id = m.get("id").is_some();
        let method = m["method"].as_str().filter(|s| !s.is_empty());
        if let (true, Some(method)) = (has_id, method) {
            let p = if truthy(&m["params"]) { m["params"].clone() } else { json!({}) };
            self.on_request(&m["id"], method, &p);
        } else if has_id {
            let waiter = m["id"].as_i64().and_then(|i| self.pending.borrow_mut().remove(&i));
            if let Some(tx) = waiter {
                let _ = tx.send(if truthy(&m["error"]) { Err(RpcErr { message: acp_error_text(&m["error"]), code: m["error"]["code"].as_i64() }) } else { Ok(m["result"].clone()) });
            }
        } else if method == Some("session/update") {
            let old = m["params"]["sessionId"].as_str().is_some_and(|i| self.st(|s| s.closed.iter().any(|c| c == i)));
            if !old { self.on_update(&m["params"]["update"]); }
        } else if method == Some("_x.ai/session_notification") {
            // Grok: its usage and its retries come as its own notifications, its model list with the window sizes too.
            let u = &m["params"]["update"];
            let used = if u["sessionUpdate"] == "response_completed" { grok_context_used(u) } else { None };
            if let Some(used) = used {
                self.st(|s| {
                    let size = s.model.as_ref().and_then(|m| s.windows.iter().find(|(k, _)| k == m)).map(|(_, w)| *w).filter(|w| *w != 0.0).or(s.ctx.map(|c| c.1)).unwrap_or(0.0);
                    s.ctx = Some((used, size));
                });
            }
            if u["sessionUpdate"] == "retry_state" && u["type"] == "retrying" {
                self.out(json!({ "type": "system", "subtype": "api_retry", "attempt": u["attempt"], "max_retries": u["max_retries"], "retry_delay_ms": if truthy(&u["delay_ms"]) { u["delay_ms"].clone() } else { json!(0) }, "error": u["reason"] }));
            }
        } else if method == Some("_x.ai/models/update") {
            let w = windows_of(&m["params"]["availableModels"]);
            self.st(|s| for (k, v) in w { set_window(s, k, v) });
        }
    }

    pub(super) fn handle(self: &Rc<Self>, m: &Value) {
        // A message that the user typed answers the open questions too: their forms close.
        match m["type"].as_str() {
            Some("user") => { self.ask_close(); self.send(if truthy(&m["message"]) { m["message"].clone() } else { json!({}) }); }
            Some("control_request") => self.control(m),
            Some("control_response") => self.answer(m),
            _ => {}
        }
    }

    pub(super) fn on_input_line(self: &Rc<Self>, line: &str) {
        let Ok(m) = serde_json::from_str::<Value>(line) else { return };
        if !m.is_object() { return; }
        if self.st(|s| s.ready) { return self.handle(&m); }
        if self.renewing.get() {
            // The old turn is over: its permission answer has no request, and its interrupt has nothing to stop.
            match m["type"].as_str() {
                Some("control_response") => return,
                Some("control_request") if m["request"]["subtype"] == "interrupt" => {
                    self.out(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": m["request_id"], "response": {} } }));
                    return;
                }
                _ => {}
            }
        }
        self.backlog.borrow_mut().push(m);
    }

    /// The start: initialize, then the session (with a sign-in on the way when the agent asks).
    pub(super) async fn boot(self: &Rc<Self>) {
        let r = self.call_rpc("initialize", json!({ "protocolVersion": 1, "clientCapabilities": { "terminal": true } })).await;
        let res = match r {
            Err(e) => Err(e),
            // A newer protocol has other messages: the bridge would lose them with no word.
            Ok(r) if r["protocolVersion"].as_u64().is_some_and(|v| v > 1) => Err(err_of(format!("it speaks ACP version {}, mtty speaks version 1", r["protocolVersion"]))),
            Ok(r) => {
                let ac = &r["agentCapabilities"];
                self.st(|s| {
                    s.auth_methods = r["authMethods"].as_array().cloned().unwrap_or_default();
                    s.caps = Caps {
                        mcp_http: truthy(&ac["mcpCapabilities"]["http"]), load_session: truthy(&ac["loadSession"]),
                        session_capabilities: ac["sessionCapabilities"].clone(), prompt: if truthy(&ac["promptCapabilities"]) { ac["promptCapabilities"].clone() } else { json!({}) },
                    };
                });
                let resume = self.var("MTTY_AGY_RESUME").filter(|r| !r.is_empty()).map(str::to_string);
                match self.start_session(resume.clone()).await {
                    // ACP: -32000 is "authentication required". The agent signs in over ACP where it can, then the session starts.
                    Err(e) if (e.code == Some(-32000) || AUTH_ERR.is_match(&e.message)) && self.sign_in().await => self.start_session(resume).await,
                    other => other,
                }
            }
        };
        match res {
            Ok(()) => {}
            Err(e) => {
                let name = self.row.name;
                let signin = e.code == Some(-32000) || crate::pi_bridge::LOGIN_ERR.is_match(&e.message);
                let tail = if signin { String::new() } else { self.drain_stderr().await };
                // The next step of each agent: the Sign In button under this error opens its sign-in page (AgentSignIn).
                let msg = if signin {
                    format!("{}\n{}", acp_sign_in(&self.kind), e.message)
                } else if tail.is_empty() || e.message.contains(&tail) {
                    format!("{name} did not start: {}", e.message)
                } else {
                    format!("{name} did not start: {}\n\n{tail}", e.message)
                };
                self.out(json!({ "type": "result", "subtype": "error", "is_error": true, "result": msg }));
                tokio::time::sleep(Duration::from_millis(300)).await;
                self.exit(1);
            }
        }
    }
}
