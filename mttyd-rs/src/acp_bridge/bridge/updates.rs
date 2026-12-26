//! The updates of the agent (session/update): messages, thoughts, plans and the tool calls.

use super::*;

impl B {
    // ---- the updates of the agent --------------------------------------------------------------------------------------

    pub(super) fn on_update(self: &Rc<Self>, u: &Value) {
        let kind = u["sessionUpdate"].as_str().unwrap_or("");
        if self.st(|s| s.loading) {
            // the replay of a resumed chat
            self.st(|s| if let Some(r) = s.replay.as_mut() { r.push(u.clone()) });
            // The list of commands can come long before the replay: only a line of the chat starts the idle clock.
            if kind.ends_with("_chunk") || kind.starts_with("tool_call") || kind == "plan" {
                self.replay_seq.send_modify(|n| *n += 1);
            }
            return;
        }
        match kind {
            "agent_message_chunk" => {
                let t = jstr0(&u["content"]["text"]);
                if self.st(|s| !s.thought.is_empty()) { self.flush_thought(); }
                let first = self.st(|s| { s.text.push_str(&t); !std::mem::replace(&mut s.live_block, true) });
                if first { self.out(json!({ "type": "stream_event", "event": { "type": "content_block_start", "content_block": { "type": "text" } } })); }
                self.out(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "text_delta", "text": t } } }));
            }
            "agent_thought_chunk" => {
                let t = jstr0(&u["content"]["text"]);
                self.st(|s| s.thought.push_str(&t));
                self.out(json!({ "type": "stream_event", "event": { "type": "content_block_delta", "delta": { "type": "thinking_delta", "thinking": t } } }));
            }
            "tool_call" | "tool_call_update" => self.on_tool(u),
            // The checklist of the agent (Grok sends it as a plan, Antigravity as the tool `update_steps`, Cursor does not). The app shows TodoWrite as a checklist
            // card: one card for each turn, updated in place by the same id. Its result marks it as no longer pending.
            "plan" => self.on_plan(&u["entries"]),
            // The slash commands of the agent: the hints of the app (the parser of mttyd keeps them).
            "available_commands_update" => self.out(json!({ "type": "system", "subtype": "commands", "slash_commands": command_hints(&u["availableCommands"]) })),
            // Switching model can change available/active thinking levels (or remove thought_level for Orchestrator).
            "config_option_update" => { if self.apply_config_options(&u["configOptions"]) { self.status(); } }
            // The agent changed its mode itself (plan mode ends): the pill of the app follows.
            "current_mode_update" => {
                if truthy(&u["currentModeId"]) && self.st(|s| s.modes.is_some()) {
                    let id = jstr(&u["currentModeId"]);
                    self.st(|s| if let Some(m) = s.modes.as_mut() { m.current = Some(id) });
                    self.status();
                }
            }
            "usage_update" => {
                if let (Some(used), Some(size)) = (u["used"].as_f64(), u["size"].as_f64()) {
                    if used >= 0.0 && size > 0.0 {
                        let (new, model) = self.st(|s| {
                            s.ctx = Some((used, size));
                            let model = s.model.clone().filter(|m| !m.is_empty());
                            let new = model.clone().is_some_and(|m| s.windows.iter().find(|(k, _)| *k == m).map(|(_, w)| *w) != Some(size));
                            if let (true, Some(m)) = (new, model.clone()) { set_window(s, m, size); }
                            (new, model)
                        });
                        if new && model.is_some() { self.save_models(); }
                        self.context(used);
                    }
                }
            }
            // The agent names the chat (Antigravity): History reads the title line of the transcript (`claudeTitle`).
            "session_info_update" => {
                if let Some(t) = u["title"].as_str().filter(|t| !t.trim().is_empty()) {
                    if !self.notes_only {
                        let session = self.st(|s| s.session.clone());
                        self.append(&json!({ "type": "ai-title", "aiTitle": t.trim(), "sessionId": session }));
                    }
                }
            }
            _ => {}
        }
        // agy answers on its own when a subagent ends: text between turns, then a usage_update, and no turn end. The bridge
        // writes that text after a quiet IDLE_FLUSH_MS, or at the usage_update. In a turn a slow provider can pause mid-reply,
        // so only a usage_update (agy sends it when its message ends) arms the quiet flush: while a background command runs,
        // session/prompt stays open after the reply (a later chunk starts a new item). An agent with its own store writes
        // the reply itself, maybe only at the turn end: its live text stays until then.
        if self.st(|s| !s.text.is_empty() || !s.thought.is_empty()) {
            let (gn, busy) = self.st(|s| {
                s.idle_gen += 1;
                if let Some(h) = s.idle_task.take() {
                    h.abort();
                }
                (s.idle_gen, s.busy)
            });
            if kind == "usage_update" && !busy {
                self.flush();
            } else if !busy || (kind == "usage_update" && !self.notes_only) {
                let me = Rc::clone(self);
                let h = spawn_local(async move {
                    tokio::time::sleep(Duration::from_millis(IDLE_FLUSH_MS)).await;
                    if me.st(|s| s.idle_gen) == gn {
                        me.st(|s| { s.idle_task = None; });
                        me.flush();
                    }
                });
                self.st(|s| s.idle_task = Some(h));
            }
        }
    }

    /// The checklist card of the turn: a later one updates it in place.
    fn on_plan(self: &Rc<Self>, entries: &Value) {
        self.flush();
        let id = self.st(|s| s.plan_id.clone());
        self.assistant(json!([{ "type": "tool_use", "id": id, "name": "TodoWrite", "input": { "todos": plan_todos(entries) } }]));
        if self.st(|s| s.plan_shown.insert(id.clone())) {
            self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": "Plan updated" }] }));
        }
    }

    pub(super) fn on_tool(self: &Rc<Self>, u: &Value) {
        // An update can bring the input (rawInput, title, locations) after the first tool_call, and a tool_call can come done.
        // The call keeps all fields it got; a changed input writes the tool_use again with the same id (the chat item updates).
        // agy marks an answered question done at the next turn: its card has the answer already.
        let id = jstr0(&u["toolCallId"]);
        if self.st(|s| s.answered.contains(&id) || s.quiet.contains(&id)) { return; }
        // The checklist of agy is a tool of its own: it shows as the checklist card of every agent.
        if let Some(steps) = agy_steps(u) {
            self.st(|s| { s.quiet.insert(id.clone()); s.tools.remove(&id); });
            self.on_plan(&steps);
            return;
        }
        let prev = self.st(|s| s.tools.get(&id).cloned());
        let step = tool_step(prev.as_ref(), u, now_ms());
        if is_plan_toggle(&step.call) {
            self.st(|s| { s.quiet.insert(id.clone()); s.tools.remove(&id); });
            return;
        }
        self.flush();
        self.st(|s| s.tools.insert(id.clone(), step.call.clone()));
        // A call that shows a client terminal: its output goes live to this card.
        for c in u["content"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) {
            if c["type"] == "terminal" {
                if let Some(t) = self.term_get(&jstr0(&c["terminalId"])) {
                    t.borrow_mut().tool = Some(id.clone());
                    self.term_live(&t);
                }
            }
        }
        // A question that agy leaves pending: the form of the app opens when the turn ends (ask_open).
        let questions = agy_questions(&step.call);
        if let (Some(q), false) = (&questions, step.done) { self.st(|s| s.asks.insert(id.clone(), Ask { questions: Some(q.clone()), plan: None, shown: false })); }
        if step.done { self.st(|s| s.asks.remove(&id)); }
        // A plan to approve: the approval card of the app opens when the turn ends, as ExitPlanMode of Claude Code.
        let in_plan = self.st(|s| s.modes.as_ref().is_some_and(|m| m.current.as_deref() == Some("plan")));
        let plan = if step.done && step.call["status"] == "completed" && in_plan { agy_plan(&step.call) } else { None };
        if let Some(p) = plan { self.st(|s| s.asks.insert(id.clone(), Ask { questions: None, plan: Some(p), shown: false })); }
        if let Some(use_) = &step.use_ { self.assistant(json!([{ "type": "tool_use", "id": id, "name": use_.name, "input": use_.input }])); }
        // The tool calls go to the transcript only: the stream says that one runs, so mttyd does not take a long tool for a
        // silent service (headless.js, trackTools), and counts the steps of the turn. A call can also come done at once.
        if (!step.done || prev.is_none()) && self.st(|s| s.running.insert(id.clone())) { self.out(json!({ "type": "system", "subtype": "tool_started", "tool_use_id": id })); }
        if step.done {
            self.tool_ended(&id); // the final result follows: no live output may come after it
            let failed = step.call["status"] == "failed";
            // A started Antigravity subagent works on after its call: the result says so in the words of Claude Code, so mttyd
            // and the app mark the tab as running. The tab ends with the notice of watch_subagents.
            // A command that went on as a background task, or a timer: the frames of Claude Code, so mttyd and the app list them
            // in the background tasks (headless.js, trackShells and trackCrons).
            if let (false, Some((bg_id, _))) = (failed, bg_task(&step.call)) {
                if !self.st(|s| s.bg.has(&bg_id)) {
                    let command = jstr0(&tool_of(&step.call).input["command"]);
                    let at = step.call["at"].as_f64().filter(|a| *a != 0.0).map(|a| a as i64).unwrap_or_else(now_ms);
                    self.st(|s| s.bg.insert(bg_id.clone(), Task { tool: id.clone(), command, at, cron_id: None }));
                    self.out(json!({ "type": "system", "subtype": "task_started", "task_id": bg_id, "tool_use_id": id, "task_type": "local_bash", "is_backgrounded": true }));
                    self.watch_tasks();
                }
            }
            if let (false, Some(job)) = (failed, agy_job(&step.call)) {
                let task_id = bg_task_id(&raw_text(&step.call));
                let mut o = json!({ "type": "system", "subtype": "cron_scheduled", "id": job.id });
                if let Some(t) = &task_id { o["task_id"] = json!(t); }
                o["tool_use_id"] = json!(id);
                o["once"] = json!(job.cron.is_none());
                o["next"] = json!(job.next);
                self.out(o);
                if let Some(t) = task_id {
                    if !self.st(|s| s.bg.has(&t)) {
                        let at = step.call["at"].as_f64().filter(|a| *a != 0.0).map(|a| a as i64).unwrap_or_else(now_ms);
                        self.st(|s| s.bg.insert(t, Task { tool: id.clone(), command: String::new(), at, cron_id: Some(job.id.clone()) }));
                        self.watch_tasks();
                    }
                }
            }
            if !failed && is_agy_tool(&step.call, "manage_task") {
                let raw = or(or(&step.call["rawInput"], &step.call["args"]), &Value::Null).clone();
                if jstr0(&raw["Action"]).to_lowercase() == "kill" && truthy(&raw["TaskId"]) {
                    let tid = jstr(&raw["TaskId"]);
                    match self.st(|s| s.bg.get(&tid).cloned()) {
                        Some(task) => self.end_task(&tid, &task, "stopped", None),
                        None => self.out(json!({ "type": "system", "subtype": "cron_cancelled", "id": tid })),
                    }
                }
            }
            let sub = is_agy_subagent(&step.call) && !failed;
            if sub { self.st(|s| s.open.insert(id.clone())); self.watch_subagents(); }
            let content = if sub {
                format!("Async agent launched: {}", jstr0(&tool_of(&step.call).input["description"]))
            } else {
                let t = result_text(&step.call);
                if t.is_empty() { self.term_text(&step.call) } else { t }
            };
            self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": content, "is_error": failed }] }));
        }
        if step.use_.is_some() || step.done { self.end_live(); }
    }
}
