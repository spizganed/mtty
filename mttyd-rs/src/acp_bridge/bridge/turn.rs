//! A turn: a message of the app to the agent, the slash commands of the bridge and the control requests.

use super::*;

impl B {
    // ---- a turn --------------------------------------------------------------------------------------------------------

    /// Antigravity ACP supports mid-turn steering: sending session/prompt while a turn runs injects the message after the
    /// active step instead of holding until turn end. Other ACP agents queue locally until the turn finishes.
    pub(super) fn can_steer(&self) -> bool {
        self.row.steer
    }

    pub(super) fn send(self: &Rc<Self>, message: Value) {
        let me = Rc::clone(self);
        let f: std::pin::Pin<Box<dyn Future<Output = ()>>> = Box::pin(async move { me.send_inner(message).await });
        spawn_local(f);
    }

    pub(super) async fn send_inner(self: &Rc<Self>, message: Value) {
        // The session can go between the line of the app and this task (a `/new` just before it).
        if !self.st(|s| s.ready) {
            self.backlog.borrow_mut().push(json!({ "type": "user", "message": message }));
            return;
        }
        let caps = self.st(|s| s.caps.prompt.clone());
        let prompt = prompt_of(&message["content"], &caps, &|p| std::fs::read(p).ok().map(|b| base64(&b)), &file_text);
        let session = self.st(|s| s.session.clone());
        if prompt.is_empty() { return self.no_turn_result(); }
        self.end_replay(); // what comes from here on can be the reply
        // After a Stop the message waits for the end of the stopped turn: as a part of it, it would be cancelled too.
        if self.st(|s| s.busy && s.stopping()) || (self.st(|s| s.busy) && !self.can_steer()) {
            self.st(|s| s.queue.push_back(message));
            return;
        }
        let (steering, turn_gen) = self.st(|s| {
            let b = s.busy;
            s.busy = true;
            s.in_flight += 1;
            s.sent = true;
            if !b { s.turn_gen += 1; }
            (b, s.turn_gen)
        });
        if !steering { self.st(|s| s.plan_id = format!("plan-{}", now_ms())); } // a plan of this turn gets its own card (unique after a resume too)
        self.st(|s| s.idle_gen += 1);
        self.flush(); // flush any buffered text before the user message in transcript order
        // The message of the user goes into the transcript too: the chat shows it after a reload, and History takes its title from it.
        let said: Vec<&str> = prompt.iter().filter(|b| b["type"] == "text").filter_map(|b| b["text"].as_str()).collect();
        if !said.is_empty() { self.log("user", json!({ "role": "user", "content": said.join("\n") })); }
        if !steering { self.out(json!({ "type": "stream_event", "event": { "type": "message_start" } })); }
        let res = self.call("session/prompt", json!({ "sessionId": session, "prompt": prompt })).await;
        if self.st(|s| s.turn_gen != turn_gen) { return; } // cancel-confirm timer already resolved this turn
        let left = self.st(|s| { s.in_flight = (s.in_flight - 1).max(0); s.in_flight });
        if left > 0 {
            // Another prompt owns the active turn and will emit the final result. A refused one must still be seen.
            if let (Err(e), false) = (&res, self.st(|s| s.stopping())) {
                self.flush();
                self.note("assistant", json!({ "role": "assistant", "content": [{ "type": "text", "text": format!("The agent refused a message: {}", e.message) }] }));
                self.end_live();
            }
            return;
        }
        let watch = self.st(|s| s.cancel_watch.take());
        let stopped = watch.is_some();
        if let Some(h) = watch { h.abort(); }
        let last_text = self.st(|s| s.text.clone());
        self.flush();
        match &res {
            Err(_) => self.close_tools("The turn failed before this ended"),
            Ok(r) if r["stopReason"] == "cancelled" => self.close_tools("Stopped"),
            Ok(_) => {}
        }
        let session = self.st(|s| s.session.clone());
        match res {
            Err(e) => {
                let mut msg = failed_turn_text(&e.message, &last_text);
                if self.stdout_closed.get() {
                    let tail = self.drain_stderr().await;
                    if !tail.is_empty() && !msg.contains(&tail) {
                        msg = format!("{msg}\n\n{tail}");
                    }
                }
                self.out(json!({ "type": "result", "subtype": "error", "is_error": true, "result": msg, "session_id": session }));
            }
            Ok(res) => {
                // The context is what the last model call read: usage_update (Antigravity, DeepSeek Harness) or the last
                // response_completed (Grok) give it. The usage of a turn sums every call of it, so a turn with tool calls would
                // count the context many times. Grok puts the usage of the turn in _meta. DeepSeek Harness reports no usage here.
                let u = [&res["usage"], &res["_meta"]["usage"]].into_iter().find(|v| truthy(v)).cloned().unwrap_or_else(|| json!({}));
                let n = |k: &str| if truthy(&u[k]) { u[k].clone() } else { json!(0) };
                let (ctx, windows, model) = self.st(|s| (s.ctx, s.windows.clone(), s.model.clone()));
                let usage = match ctx {
                    Some((used, _)) => json!({ "input_tokens": used, "cache_read_input_tokens": 0, "cache_creation_input_tokens": 0, "output_tokens": n("outputTokens") }),
                    None => json!({
                        "input_tokens": n("inputTokens"), "cache_read_input_tokens": n("cachedReadTokens"),
                        "cache_creation_input_tokens": if truthy(&u["cachedWriteTokens"]) { n("cachedWriteTokens") } else { n("cacheCreationTokens") },
                        "output_tokens": n("outputTokens"),
                    }),
                };
                self.out(json!({ "type": "assistant", "message": { "role": "assistant", "content": [], "usage": usage } }));
                let mut r = json!({ "type": "result", "subtype": "success", "is_error": false, "result": "", "session_id": session, "total_cost_usd": 0, "usage": {} });
                if truthy(&res["stopReason"]) { r["stop_reason"] = res["stopReason"].clone(); }
                let size = ctx.map(|c| c.1).filter(|s| *s != 0.0).or_else(|| model.as_ref().and_then(|m| windows.iter().find(|(k, _)| k == m)).map(|(_, w)| *w));
                if let Some(size) = size {
                    r["modelUsage"] = json!({ model.clone().unwrap_or_else(|| "null".into()): { "contextWindow": size } });
                }
                self.out(r);
                // A stopped turn asks nothing any more.
                if stopped || res["stopReason"] == "cancelled" { self.st(|s| s.asks.clear()); } else { self.ask_open(); }
            }
        }
        self.st(|s| { s.busy = false; s.running.clear(); });
        if let Some(next) = self.st(|s| s.queue.pop_front()) { self.send(next); } // no gap: send sets busy at once, so a new message cannot pass the queue
    }

    pub(super) async fn slash(self: &Rc<Self>, name: &str, args: &str) {
        let echo = format!("/{name}{}", if args.is_empty() { String::new() } else { format!(" {args}") });
        let r: Result<(), RpcErr> = async {
            match name {
                "new" => {
                    self.ask_close();
                    self.start_session(None).await?;
                    self.say(&echo, "A new conversation started.");
                }
                "model" if !args.is_empty() => {
                    let a = args.trim();
                    let models = self.st(|s| s.models.clone());
                    let id = models.iter().find(|m| m["modelId"] == a || m["name"] == a).map(|m| jstr0(&m["modelId"])).filter(|s| !s.is_empty()).unwrap_or_else(|| a.to_string());
                    // set_model keeps the base model of a flattened id ("gemini-4-neon-high" sets gemini-4-neon and the level high).
                    self.set_model(&id).await?;
                    self.status();
                    self.say(&echo, &format!("Model: {}", self.st(|s| s.model.clone()).unwrap_or_else(|| "null".into())));
                }
                "model" => {
                    let (models, model) = self.st(|s| (s.models.clone(), s.model.clone()));
                    let list: Vec<String> = models.iter().map(|m| format!("- `{}`: {}", jstr0(&m["modelId"]), jstr0(&m["name"]))).collect();
                    self.say(&echo, &format!("**Models** (now {})\n\n{}", model.unwrap_or_else(|| "null".into()), list.join("\n")));
                }
                "status" => {
                    let (model, session) = self.st(|s| (s.model.clone(), s.session.clone()));
                    self.say(&echo, &["**Status**".to_string(), String::new(), format!("- Model: {}", model.unwrap_or_else(|| "null".into())), format!("- Session: `{}`", session.unwrap_or_default()), format!("- Folder: `{}`", self.cwd.display())].join("\n"));
                }
                "add-dir" => {
                    let a = args.trim();
                    let expanded = if a == "~" || a.starts_with("~/") { format!("{}{}", self.home.display(), &a[1..]) } else { a.to_string() };
                    let dir = resolve(&self.cwd, &expanded);
                    let (can, busy, sent, extra) = self.st(|s| (truthy(&s.caps.session_capabilities["additionalDirectories"]), s.busy, s.sent, s.extra_dirs.clone()));
                    if !can { self.say(&echo, "This agent cannot use more folders."); }
                    else if a.is_empty() {
                        let now = if extra.is_empty() { String::new() } else { format!("\n\nNow: {}", extra.iter().map(|d| format!("`{d}`")).collect::<Vec<_>>().join(", ")) };
                        self.say(&echo, &format!("Give a folder: `/add-dir ~/projects/other`.{now}"));
                    }
                    else if !dir.is_dir() { self.say(&echo, &format!("No such folder: `{}`", dir.display())); }
                    else if busy { self.say(&echo, "Wait for the reply to end, then add the folder."); }
                    else {
                        let d = dir.to_string_lossy().into_owned();
                        self.st(|s| if !s.extra_dirs.contains(&d) { s.extra_dirs.push(d.clone()) });
                        // A chat with no turn yet has nothing to load: it starts new. Otherwise load the same session with the new list.
                        if sent { let s = self.st(|s| s.session.clone()); self.start_session(s).await?; } else { self.start_session(None).await?; }
                        self.say(&echo, &format!("Folder added: `{d}`"));
                    }
                }
                "help" => {
                    let list: Vec<String> = SLASH.iter().map(|(n, d)| format!("- `/{n}`: {d}")).collect();
                    self.say(&echo, &format!("**Commands**\n\n{}", list.join("\n")));
                }
                _ => {}
            }
            Ok(())
        }.await;
        if let Err(e) = r { self.say(&echo, &format!("The command failed: {}", e.message)); }
        self.no_turn_result();
    }

    /// Ends what was no turn of the agent. A turn that runs beside it ends with its own result: a `result` now would take its
    /// permission card away.
    fn no_turn_result(&self) {
        let (busy, session) = self.st(|s| (s.busy, s.session.clone()));
        if !busy { self.out(json!({ "type": "result", "subtype": "success", "is_error": false, "result": "", "session_id": session })); }
    }

    pub(super) fn control(self: &Rc<Self>, m: &Value) {
        let r = &m["request"];
        let sub = r["subtype"].as_str().unwrap_or("");
        if sub == "slash" {
            let me = Rc::clone(self);
            let (c, a) = (jstr0(&r["command"]), if truthy(&r["args"]) { jstr(&r["args"]) } else { String::new() });
            spawn_local(async move { me.slash(&c, &a).await });
        }
        if sub == "interrupt" && self.st(|s| s.busy) {
            let (session, turn_gen) = self.st(|s| (s.session.clone(), s.turn_gen));
            self.write(json!({ "method": "session/cancel", "params": { "sessionId": session } }));
            for (_, t) in self.terms.borrow().iter() { self.term_kill(t); } // a Stop ends the commands that the agent runs here too
            // ACP: every pending permission request gets the outcome "cancelled". The app card goes away too.
            for (key, (id, _)) in self.st(|s| std::mem::take(&mut s.waiting.0)) {
                self.write(json!({ "id": id, "result": { "outcome": { "outcome": "cancelled" } } }));
                self.out(json!({ "type": "control_cancel_request", "request_id": key }));
            }
            // If session/prompt does not finish within 10s of session/cancel, clear busy, emit error, and terminate the wedged agent.
            let timeout = self.timeout_ms("MTTY_ACP_CANCEL_TIMEOUT_MS", CANCEL_TIMEOUT_MS);
            let me = Rc::clone(self);
            let h = spawn_local(async move {
                tokio::time::sleep(timeout).await;
                if !me.st(|s| s.busy && s.turn_gen == turn_gen) { return; }
                let session = me.st(|s| {
                    s.turn_gen += 1;
                    s.busy = false;
                    s.in_flight = 0;
                    s.running.clear();
                    s.cancel_watch = None;
                    s.session.clone()
                });
                me.flush();
                me.close_tools("Stopped");
                me.out(json!({
                    "type": "result",
                    "subtype": "error",
                    "is_error": true,
                    "result": "Interrupted (agent did not respond to cancel)",
                    "stop_reason": "cancelled",
                    "session_id": session
                }));
                me.kill_agent_group().await;
                me.exit(1);
            });
            self.st(|s| if let Some(old) = s.cancel_watch.replace(h) { old.abort(); });
        }
        if sub == "set_model" && truthy(&r["model"]) {
            let (me, model) = (Rc::clone(self), jstr(&r["model"]));
            spawn_local(async move { let _ = me.set_model(&model).await; me.status(); });
        }
        if sub == "set_permission_mode" {
            let (me, mode) = (Rc::clone(self), jstr0(&r["mode"]));
            spawn_local(async move { let _ = me.set_mode(&mode).await; me.status(); });
        }
        if sub == "set_effort" && truthy(&r["effort"]) {
            let (me, effort) = (Rc::clone(self), jstr(&r["effort"]));
            spawn_local(async move { let _ = me.set_effort(&effort).await; me.status(); });
        }
        self.out(json!({ "type": "control_response", "response": { "subtype": "success", "request_id": m["request_id"], "response": {} } }));
    }
}
