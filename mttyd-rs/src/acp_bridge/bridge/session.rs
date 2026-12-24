//! The session of the agent: servers, models, mode, effort, session/new or load, status, context and sign-in.

use super::*;

/// The answer of a request that is still open.
type Answer = oneshot::Receiver<Result<Value, RpcErr>>;

impl B {
    // ---- the session ---------------------------------------------------------------------------------------------------

    pub(super) fn servers(&self) -> Vec<Value> {
        let http = self.st(|s| s.caps.mcp_http);
        with_http_phone(&self.mcp_servers, http, self.phone.as_ref())
    }

    /// The model list goes to a file: mttyd reads it for the model list of the app (there is no other way to ask agy for it).
    pub(super) fn save_models(&self) {
        let Some(file) = self.var("MTTY_AGY_MODELS").filter(|f| !f.is_empty()) else { return };
        let (models, effort, windows) = self.st(|s| (s.models.clone(), s.effort_opt.clone(), s.windows.clone()));
        if models.is_empty() { return; }
        let list: Vec<Value> = models.iter().map(|m| {
            let mut o = json!({ "id": m["modelId"], "name": if truthy(&m["name"]) { m["name"].clone() } else { m["modelId"].clone() } });
            if m["efforts"].is_array() { o["efforts"] = m["efforts"].clone(); } else if let Some(e) = &effort { o["efforts"] = json!(e.values); }
            // The window size last seen: the next start knows it before a turn runs.
            if let Some((_, w)) = windows.iter().find(|(k, _)| m["modelId"].as_str() == Some(k.as_str())) { o["contextWindow"] = json!(w); }
            o
        }).collect();
        let file = Path::new(file);
        // Two chats write it and mttyd reads it: never half a file.
        let _ = crate::util::write_atomic(file, Value::Array(list).to_string().as_bytes());
    }

    pub(super) fn apply_config_options(&self, opts: &Value) -> bool {
        if !opts.is_array() { return false; }
        let m_opt = model_option(opts);
        let e_opt = effort_option(opts);
        let md = modes_of(&json!({ "configOptions": opts }));
        let plan = plan_option_of(opts, self.row.plan_option);
        self.st(|s| {
            if let Some(m) = &m_opt { if !m.current.is_empty() { s.model = Some(m.current.clone()); } }
            s.effort_opt = e_opt;
            if let (Some(md), Some(modes)) = (&md, s.modes.as_mut()) { if modes.config.is_some() { modes.current = md.current.clone(); } }
            if let Some(p) = plan { s.plan_opt = Some(p); }
        });
        true
    }

    pub(super) async fn set_model(self: &Rc<Self>, id: &str) -> Result<Value, RpcErr> {
        let (models, model_config, session) = self.st(|s| (s.models.clone(), s.model_config.clone(), s.session.clone()));
        let (base, effort) = split_model_effort(id, &models);
        let target = base.filter(|b| !b.is_empty()).unwrap_or_else(|| id.to_string());
        let res = match &model_config {
            Some(cfg) => {
                let value = models.iter().find(|m| m["modelId"] == target.as_str()).map(|m| m["value"].clone()).filter(|v| !v.is_null()).unwrap_or_else(|| json!(target));
                self.call_rpc("session/set_config_option", json!({ "sessionId": session, "configId": cfg, "value": value })).await?
            }
            None => self.call_rpc("session/set_model", json!({ "sessionId": session, "modelId": target })).await?,
        };
        self.st(|s| s.model = Some(target.clone()));
        if res.get("configOptions").is_some_and(truthy) { self.apply_config_options(&res["configOptions"]); }
        if let Some(e) = effort {
            if self.st(|s| s.effort_opt.is_some()) { let _ = self.set_effort(&e).await; }
        }
        Ok(res)
    }

    /// The permission mode that the app shows: bypass is the bridge's own (it allows every request), the others are modes of the agent.
    pub(super) fn shown_mode(&self) -> String {
        self.st(|s| {
            if s.bypass { "bypassPermissions".into() }
            else if s.plan_opt.as_ref().is_some_and(|p| p.current.as_deref() == Some("plan")) { "plan".into() }
            else if let Some(m) = &s.modes { app_mode(m.current.as_deref().unwrap_or("")).into() }
            else { "default".into() }
        })
    }

    pub(super) fn write_meta(&self) {
        if self.notes_only { return; }
        let (has, model, effort) = self.st(|s| (s.transcript.is_some(), s.model.clone(), s.effort_opt.as_ref().and_then(|e| e.current.clone())));
        if let (true, Some(model)) = (has, model.filter(|m| !m.is_empty())) {
            self.append(&json!({ "type": "mtty-meta", "model": model, "effort": effort }));
        }
    }

    pub(super) fn status(&self) {
        self.write_meta();
        let (model, effort) = self.st(|s| (s.model.clone(), s.effort_opt.as_ref().and_then(|e| e.current.clone())));
        let mut o = json!({ "type": "system", "subtype": "status", "permissionMode": self.shown_mode() });
        if let Some(m) = model.filter(|m| !m.is_empty()) { o["model"] = json!(m); }
        o["effort"] = json!(effort);
        self.out(o);
    }

    /// A mode the agent does not have changes nothing: the status line tells the app the mode that holds. When switching to
    /// Bypass, the underlying ACP mode goes back to default so auto (sandbox) or plan does not stay stuck.
    pub(super) async fn set_mode(self: &Rc<Self>, mode: &str) -> Result<(), RpcErr> {
        let bypass = mode == "bypassPermissions";
        let (plan, session) = self.st(|s| { s.want_mode = Some(mode.to_string()); s.bypass = bypass; (s.plan_opt.clone(), s.session.clone()) });
        // Plan mode as a config option (Codex): on for plan, off for every other mode.
        let plan_value = if mode == "plan" { "plan" } else { "default" };
        if let Some(p) = &plan {
            if p.current.as_deref() != Some(plan_value) && p.values.iter().any(|v| v == plan_value) {
                self.call_rpc("session/set_config_option", json!({ "sessionId": session, "configId": p.id, "value": plan_value })).await?;
                self.st(|s| if let Some(po) = s.plan_opt.as_mut() { po.current = Some(plan_value.into()); });
            }
        }
        let want = if bypass || (mode == "plan" && plan.is_some()) { "default" } else { mode };
        let modes = self.st(|s| s.modes.clone());
        let Some(id) = row_mode(want, modes.as_ref(), self.row.mode_alias) else { return Ok(()) };
        let Some(modes) = modes else { return Ok(()) };
        if modes.current.as_deref() == Some(id.as_str()) { return Ok(()); }
        match &modes.config {
            Some(cfg) => self.call_rpc("session/set_config_option", json!({ "sessionId": session, "configId": cfg, "value": id })).await?,
            None => self.call_rpc("session/set_mode", json!({ "sessionId": session, "modeId": id })).await?,
        };
        self.st(|s| if let Some(m) = s.modes.as_mut() { m.current = Some(id); });
        Ok(())
    }

    pub(super) async fn set_effort(self: &Rc<Self>, level: &str) -> Result<(), RpcErr> {
        let (opt, session) = self.st(|s| { s.want_effort = Some(level.to_string()); (s.effort_opt.clone(), s.session.clone()) });
        let Some(v) = effort_value(level, opt.as_ref()) else { return Ok(()) };
        let Some(opt) = opt else { return Ok(()) };
        if opt.current.as_deref() == Some(v.as_str()) { return Ok(()); }
        let res = self.call_rpc("session/set_config_option", json!({ "sessionId": session, "configId": opt.id, "value": v })).await?;
        if res.get("configOptions").is_some_and(truthy) {
            self.apply_config_options(&res["configOptions"]);
        } else {
            self.st(|s| if let Some(e) = s.effort_opt.as_mut() { e.current = Some(v); });
        }
        Ok(())
    }

    pub(super) fn dir_params(&self) -> Value {
        let d = self.st(|s| s.extra_dirs.clone());
        if d.is_empty() { json!({}) } else { json!({ "additionalDirectories": d }) }
    }

    pub(super) fn session_params(&self, session: Option<&str>) -> Value {
        let mut p = Map::new();
        if let Some(s) = session { p.insert("sessionId".into(), json!(s)); }
        p.insert("cwd".into(), json!(self.cwd.to_string_lossy()));
        p.insert("mcpServers".into(), json!(self.servers()));
        if let Value::Object(d) = self.dir_params() { p.extend(d); }
        Value::Object(p)
    }

    /// Calls `session/load` with both the overall RPC timeout and a replay-idle fallback: if the agent streams replay
    /// updates and then stalls without sending the JSON-RPC response, open the chat once replay goes idle. A replay that still runs has
    /// no other limit: a long chat takes its time. The request stays open then, and the second value waits for its answer.
    async fn call_load_session(&self, params: Value) -> Result<(Value, Option<Answer>), RpcErr> {
        let id = self.seq.get() + 1;
        self.seq.set(id);
        let (tx, mut rx) = oneshot::channel();
        if self.stdout_closed.get() {
            return Err(err_of("the agent closed its output"));
        }
        let start_seq = *self.replay_seq.borrow();
        let mut replay_rx = self.replay_seq.subscribe();
        self.pending.borrow_mut().insert(id, tx);
        self.write(json!({ "id": id, "method": "session/load", "params": params }));
        let rpc_limit = self.timeout_ms("MTTY_ACP_RPC_TIMEOUT_MS", SESSION_TIMEOUT_MS);
        let idle_limit = self.timeout_ms("MTTY_ACP_LOAD_IDLE_MS", LOAD_IDLE_TIMEOUT_MS);
        let rpc_deadline = tokio::time::sleep(rpc_limit);
        tokio::pin!(rpc_deadline);
        let mut replayed = false;
        let idle_sleep = tokio::time::sleep(idle_limit);
        tokio::pin!(idle_sleep);
        loop {
            tokio::select! {
                res = &mut rx => return res.unwrap_or_else(|_| Err(err_of("the agent ended"))).map(|r| (r, None)),
                _ = &mut rpc_deadline, if !replayed => {
                    self.pending.borrow_mut().remove(&id);
                    return Err(err_of(format!("session/load timed out after {}ms", rpc_limit.as_millis())));
                }
                changed = replay_rx.changed() => {
                    if changed.is_ok() && *replay_rx.borrow() > start_seq {
                        replayed = true;
                        idle_sleep.as_mut().reset(tokio::time::Instant::now() + idle_limit);
                    }
                }
                _ = &mut idle_sleep, if replayed => return Ok((json!({}), Some(rx))),
            }
        }
    }

    /// Opens a session (`open_or_new`). The messages that came meanwhile go to it at its end, or to the old session when the start
    /// failed; with no session at all they stay.
    pub(super) async fn start_session(self: &Rc<Self>, resume: Option<String>) -> Result<(), RpcErr> {
        self.st(|s| s.ready = false);
        let r = self.open_or_new(resume).await;
        self.renewing.set(false);
        if self.st(|s| { s.ready = s.session.is_some(); s.ready }) {
            let backlog = std::mem::take(&mut *self.backlog.borrow_mut());
            for m in backlog { self.handle(&m); }
        }
        r
    }

    /// `resume`: session/load continues an earlier chat. The agent replays the old messages as updates first. A transcript that
    /// has the chat skips them; a missing or empty one gets them (a chat begun in another client, or a lost file).
    async fn open_or_new(self: &Rc<Self>, resume: Option<String>) -> Result<(), RpcErr> {
        let start = self.st(|s| { s.late = false; s.loading = resume.is_some(); s.starts += 1; s.starts });
        let mut late = None;
        let r = if let Some(resume) = &resume {
            self.st(|s| s.sent = true);
            let file = self.dir.join(format!("{resume}.jsonl"));
            let had = std::fs::read_to_string(&file).is_ok_and(|t| !t.trim().is_empty());
            // MTTY_AGY_REPLAY=1 (a switch from the terminal): the transcript misses the turns of the terminal, so the replay replaces it.
            // Only at the start of the bridge: a later load (/add-dir) would drop what the bridge wrote since.
            let replace = self.var("MTTY_AGY_REPLAY") == Some("1") && self.st(|s| s.session.is_none());
            self.st(|s| s.replay = if self.notes_only || (had && !replace) { None } else { Some(vec![]) });
            // session/resume (DeepSeek Harness) does not replay the chat; session/load does.
            let use_resume = self.st(|s| !s.caps.load_session && truthy(&s.caps.session_capabilities["resume"]));
            let params = self.session_params(Some(resume));
            let res = if use_resume { self.call_timeout("session/resume", params, self.timeout_ms("MTTY_ACP_RPC_TIMEOUT_MS", SESSION_TIMEOUT_MS)).await.map(|r| (r, None)) } else { self.call_load_session(params).await };
            self.st(|s| { s.late = matches!(res, Ok((_, Some(_)))); s.loading = s.late; });
            let r;
            (r, late) = res?;
            let replay = self.st(|s| {
                s.session = Some(resume.clone());
                let next = s.replay.as_ref().filter(|_| s.late).map(|_| vec![]);
                std::mem::replace(&mut s.replay, next)
            }).unwrap_or_default();
            if !replay.is_empty() {
                let text: String = replay_lines(&replay, &|t, m| self.line(t, m)).iter().map(|l| format!("{l}\n")).collect();
                let _ = std::fs::write(&file, text);
            }
            r
        } else {
            self.st(|s| s.open.clear()); // the tabs of the old conversation stay as they are
            // /new: the agent frees the old session (session/close, where the agent has it: Antigravity, DeepSeek Harness).
            // The old id goes at once: the messages that come meanwhile wait in the backlog for the new session, not go to
            // the old one. A failed start gives the old id back.
            let (old, can_close) = self.st(|s| (s.session.take(), truthy(&s.caps.session_capabilities["close"])));
            self.renewing.set(old.is_some());
            if let Some(old) = old.clone() { self.st(|s| s.closed.push(old)); }
            if let (Some(old), true) = (old.clone(), can_close) { let _ = self.call_rpc("session/close", json!({ "sessionId": old })).await; }
            let r = match self.call_timeout("session/new", self.session_params(None), self.timeout_ms("MTTY_ACP_RPC_TIMEOUT_MS", SESSION_TIMEOUT_MS)).await {
                Ok(r) => r,
                Err(e) => {
                    self.st(|s| { s.closed.retain(|c| Some(c) != old.as_ref()); if s.session.is_none() { s.session = old } });
                    return Err(e);
                }
            };
            // The background tasks belong to the old chat, and its files are not read any more. `transcript` is still the old one.
            for (id, task) in self.st(|s| s.bg.0.clone()) { self.end_task(&id, &task, "stopped", None); }
            let new = jstr0(&r["sessionId"]);
            self.st(|s| { s.closed.retain(|c| *c != new); s.session = Some(new); s.sent = false; });
            r
        };
        self.open_session(&r, resume.is_some()).await;
        if resume.is_some() && !self.notes_only { self.reopen_subagents(); }
        if let Some(answer) = late {
            let me = Rc::clone(self);
            spawn_local(async move {
                let Ok(Ok(r)) = answer.await else { return };
                if me.st(|s| s.starts != start) { return; }
                me.end_replay();
                me.open_session(&r, true).await; // the modes, the models and the levels come only with the answer
            });
        }
        Ok(())
    }

    /// The end of a replay that went on after the chat opened: its rest goes into the transcript, and updates are live again.
    pub(super) fn end_replay(&self) {
        if !self.st(|s| std::mem::take(&mut s.late)) { return; }
        let rest = self.st(|s| { s.loading = false; s.replay.take() }).unwrap_or_default();
        for l in replay_lines(&rest, &|t, m| self.line(t, m)) { self.append(&l); }
    }

    /// Takes what the answer of session/new or session/load says, sets the wanted model, mode and level, and tells the app.
    async fn open_session(self: &Rc<Self>, r: &Value, resume: bool) {
        let cat = acp_model_catalog(r);
        let modes = modes_of(r);
        let plan = plan_option_of(&r["configOptions"], self.row.plan_option);
        self.st(|s| {
            s.modes = modes;
            s.plan_opt = plan;
            s.effort_opt = cat.effort_opt.clone();
            s.model_config = cat.model_config.clone();
            if !cat.models.is_empty() { s.models = cat.models.clone(); }
            for (k, w) in windows_of(&r["models"]["availableModels"]) { set_window(s, k, w); }
        });
        // The sizes of the last run fill what the agent does not say (Antigravity gives a size only in usage_update).
        if let Some(file) = self.var("MTTY_AGY_MODELS").filter(|f| !f.is_empty()) {
            let saved = std::fs::read_to_string(file).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()).map(|v| saved_windows(&v)).unwrap_or_default();
            self.st(|s| for (k, w) in saved { if !s.windows.iter().any(|(x, _)| *x == k) { s.windows.push((k, w)); } });
        }
        self.save_models();
        let current = cat.current;
        let (model, models) = self.st(|s| (s.model.clone(), s.models.clone()));
        if let Some(model) = model.filter(|m| !m.is_empty()) {
            let (base, effort) = split_model_effort(&model, &models);
            if let Some(e) = effort { self.st(|s| if s.want_effort.is_none() { s.want_effort = Some(e) }); }
            match &base {
                Some(b) if Some(b) != current.as_ref() => { let _ = self.set_model(b).await; }
                _ => self.st(|s| s.model = current.clone().or(base)),
            }
        } else {
            self.st(|s| s.model = current.clone().or_else(|| s.model.take()));
        }
        let session = self.st(|s| s.session.clone()).unwrap_or_default();
        let transcript = self.dir.join(format!("{}.jsonl", Path::new(&session).file_name().map(|f| f.to_string_lossy().into_owned()).unwrap_or_default()));
        self.st(|s| s.transcript = Some(transcript.clone()));
        if !self.notes_only && (!resume || !transcript.exists()) { let _ = std::fs::write(&transcript, ""); }
        // The mode and the thinking level that the window was started with go to the new session too (a /new keeps them).
        let (want_mode, want_effort) = self.st(|s| (s.want_mode.clone(), s.want_effort.clone()));
        if let Some(m) = want_mode.filter(|m| !m.is_empty()) { let _ = self.set_mode(&m).await; }
        if let Some(e) = want_effort.filter(|e| !e.is_empty()) { let _ = self.set_effort(&e).await; }
        let (model, effort) = self.st(|s| (s.model.clone(), s.effort_opt.as_ref().and_then(|e| e.current.clone())));
        let mut init = json!({ "type": "system", "subtype": "init", "session_id": session, "model": model, "permissionMode": self.shown_mode() });
        if let Some(e) = effort.filter(|e| !e.is_empty()) { init["effort"] = json!(e); }
        init["slash_commands"] = json!(SLASH.iter().map(|(n, _)| *n).collect::<Vec<_>>());
        init["tools"] = json!([]);
        init["mcp_servers"] = json!(self.servers().iter().map(|s| json!({ "name": s["name"], "status": "connected" })).collect::<Vec<_>>());
        self.out(init);
        // A new chat with a known window shows 0 % at once.
        if !resume { self.context(0.0); }
    }

    /// The context of the chat for the app: used tokens of the window of the model, when its size is known.
    pub(super) fn context(&self, used: f64) {
        let (model, size) = self.st(|s| (s.model.clone(), s.model.as_ref().and_then(|m| s.windows.iter().find(|(k, _)| k == m)).map(|(_, w)| *w).filter(|w| *w > 0.0).or(s.ctx.map(|c| c.1).filter(|w| *w > 0.0))));
        let (Some(model), Some(size)) = (model, size) else { return };
        self.out(json!({ "type": "system", "subtype": "context", "model": model, "used": used, "size": size }));
    }

    /// The agent is not signed in: try its sign-in methods of `initialize` (authMethods) in their order, but not one that needs a
    /// terminal or an env var. A method that opens a page shows its link in the chat as live text. True: one method worked.
    pub(super) async fn sign_in(self: &Rc<Self>) -> bool {
        let methods: Vec<Value> = self.st(|s| s.auth_methods.clone()).into_iter().filter(|m| !truthy(&m["type"]) || m["type"] == "agent").collect();
        for m in methods {
            self.st(|s| { s.authing = true; s.auth_err.clear(); });
            let _ = std::fs::write(&self.auth_url_file, "");
            let shown = Rc::new(RefCell::new(String::new()));
            let me = Rc::clone(self);
            let (sh, label) = (Rc::clone(&shown), if truthy(&m["name"]) { jstr(&m["name"]) } else { jstr0(&m["id"]) });
            let poll = spawn_local(async move {
                loop {
                    tokio::time::sleep(Duration::from_millis(500)).await;
                    let mut url = std::fs::read_to_string(&me.auth_url_file).ok().and_then(|t| t.trim().rsplit('\n').next().map(str::to_string)).unwrap_or_default();
                    if url.is_empty() {
                        let e = me.st(|s| s.auth_err.clone());
                        url = auth_url_in(&e).unwrap_or_default();
                    }
                    if url.is_empty() || url == *sh.borrow() { continue; }
                    *sh.borrow_mut() = url.clone();
                    // The app opens its sign-in sheet with the link (mttyd puts it in `login` of the session).
                    me.out(json!({ "type": "system", "subtype": "auth", "url": url, "method": label }));
                }
            });
            let res = self.call("authenticate", json!({ "methodId": m["id"] })).await;
            poll.abort();
            self.st(|s| s.authing = false);
            if !shown.borrow().is_empty() { self.out(json!({ "type": "system", "subtype": "auth", "url": null })); }
            if res.is_ok() { return true; }
        }
        false
    }
}
