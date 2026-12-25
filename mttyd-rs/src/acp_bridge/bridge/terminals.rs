//! Client terminals (ACP terminal/*) that the agent asked the bridge to run.

use super::*;

impl B {
    // ---- client terminals (ACP terminal/*) -----------------------------------------------------------------------------
    // The agent asks the bridge to run a command (Grok does; Antigravity and Cursor run their own). The bridge runs it in the
    // folder of the chat, keeps the newest output up to outputByteLimit, and sends the output live to the tool card of the call
    // that shows the terminal (tool_progress; mttyd makes it a running result item).

    pub(super) fn term_get(&self, id: &str) -> Option<TermRef> {
        self.terms.borrow().iter().find(|(k, _)| k == id).map(|(_, t)| Rc::clone(t))
    }

    pub(super) fn term_live(self: &Rc<Self>, t: &TermRef) {
        let gn = {
            let mut g = t.borrow_mut();
            if g.tool.is_none() || g.timer_on { return; }
            g.timer_on = true;
            g.timer_gen += 1;
            g.timer_gen
        };
        let (me, t) = (Rc::clone(self), Rc::clone(t));
        spawn_local(async move {
            tokio::time::sleep(Duration::from_millis(250)).await;
            let (tool, text) = {
                let mut g = t.borrow_mut();
                if g.timer_gen != gn || !g.timer_on { return; }
                g.timer_on = false;
                let Some(tool) = g.tool.clone() else { return };
                (tool, g.out.text(Some(4000)))
            };
            me.live_tools.borrow_mut().insert(tool.clone());
            me.out(json!({ "type": "tool_progress", "tool_use_id": tool, "output": text }));
        });
    }

    pub(super) fn term_end(self: &Rc<Self>, t: &TermRef, exit: Value) {
        let waits = {
            let mut g = t.borrow_mut();
            if g.exit.is_some() { return; }
            g.exit = Some(exit.clone());
            std::mem::take(&mut g.waits)
        };
        self.term_live(t);
        for id in waits { self.write(json!({ "id": id, "result": exit })); }
    }

    pub(super) fn term_create(self: &Rc<Self>, p: &Value) -> Value {
        let command = jstr0(&p["command"]);
        let args: Vec<String> = p["args"].as_array().map(|a| a.iter().map(jstr).collect()).unwrap_or_default();
        let mut cmd = if args.is_empty() { let mut c = Command::new("/bin/sh"); c.arg("-c").arg(&command); c } else { let mut c = Command::new(&command); c.args(&args); c };
        cmd.current_dir(if truthy(&p["cwd"]) { PathBuf::from(jstr(&p["cwd"])) } else { self.cwd.clone() });
        cmd.env_clear().envs(&self.env.vars);
        for e in p["env"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) { cmd.env(jstr0(&e["name"]), jstr0(&e["value"])); }
        // ACP has no way to write to it: a program that reads its stdin must see the end, not wait.
        cmd.stdin(std::process::Stdio::null()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::piped());
        // Its own process group: a kill ends the command and the programs it started, not only the shell.
        cmd.process_group(0);
        // The agent names the limit; a huge one would keep all the output in memory.
        const MAX_TERM_OUTPUT: usize = 16 * 1024 * 1024;
        let limit = if truthy(&p["outputByteLimit"]) { p["outputByteLimit"].as_f64().filter(|v| v.is_finite() && *v > 0.0).map_or(1_000_000, |v| (v as usize).min(MAX_TERM_OUTPUT)) } else { 1_000_000 };
        let t: TermRef = Rc::new(RefCell::new(Term { pid: None, out: TailBuffer::new(limit), exit: None, waits: vec![], tool: None, timer_on: false, timer_gen: 0 }));
        let spawned = cmd.spawn();
        let me = Rc::clone(self);
        let tt = Rc::clone(&t);
        match spawned {
            Ok(mut child) => {
                t.borrow_mut().pid = child.id();
                spawn_local(async move {
                    let (so, se) = (child.stdout.take(), child.stderr.take());
                    let (m2, t2) = (Rc::clone(&me), Rc::clone(&tt));
                    let mut pumps = spawn_local(async move { tokio::join!(m2.pump(so, &t2), m2.pump(se, &t2)); });
                    let exit = match child.wait().await {
                        Ok(st) => json!({ "exitCode": st.code(), "signal": signal_name(&st) }),
                        Err(_) => json!({ "exitCode": 127, "signal": null }),
                    };
                    let _ = tokio::time::timeout(Duration::from_millis(TERM_DRAIN_MS), &mut pumps).await;
                    me.term_end(&tt, exit);
                });
            }
            Err(e) => {
                let msg = if e.kind() == std::io::ErrorKind::NotFound { format!("spawn {command} ENOENT") } else { e.to_string() };
                spawn_local(async move {
                    tokio::task::yield_now().await;
                    tt.borrow_mut().out.push(format!("{msg}\n").as_bytes());
                    me.term_live(&tt);
                    me.term_end(&tt, json!({ "exitCode": 127, "signal": null }));
                });
            }
        }
        let id = format!("term-{}", self.term_seq.get() + 1);
        self.term_seq.set(self.term_seq.get() + 1);
        self.terms.borrow_mut().push((id.clone(), Rc::clone(&t)));
        // Grok names no terminal in its tool call: the open command call whose command is in this one (else the newest) shows it.
        let tool = self.term_tool_for(&command, &args);
        t.borrow_mut().tool = tool;
        json!({ "terminalId": id })
    }

    pub(super) async fn pump<R: tokio::io::AsyncRead + Unpin>(self: &Rc<Self>, r: Option<R>, t: &TermRef) {
        let Some(mut r) = r else { return };
        let mut buf = vec![0u8; 8192];
        loop {
            match r.read(&mut buf).await {
                Ok(0) | Err(_) => break,
                Ok(n) => {
                    t.borrow_mut().out.push(&buf[..n]);
                    // The card of a command that ended shows its result: a background child writes on without it.
                    if t.borrow().exit.is_none() { self.term_live(t); }
                }
            }
        }
    }

    pub(super) fn term_tool_for(&self, command: &str, args: &[String]) -> Option<String> {
        let line = std::iter::once(command.to_string()).chain(args.iter().cloned()).collect::<Vec<_>>().join(" ");
        let open: Vec<(String, Value)> = self.st(|s| s.tools.0.iter().filter(|(_, c)| c["kind"] == "execute" || tool_of(c).name == "Bash").map(|(k, v)| (k.clone(), v.clone())).collect());
        let cmd_of = |c: &Value| -> String {
            let t = tool_of(c);
            let v = [&t.input["command"], &c["_meta"]["x.ai/tool"]["input"]["command"]].into_iter().find(|v| truthy(v)).cloned().unwrap_or(Value::Null);
            jstr0(&v)
        };
        open.iter().rev().find(|(_, c)| { let x = cmd_of(c); !x.is_empty() && line.contains(&x) }).or(open.last()).map(|(k, _)| k.clone())
    }

    /// The tool call ended: its card gets no live output any more.
    pub(super) fn tool_ended(&self, id: &str) {
        if self.st(|s| s.running.remove(id)) { self.out(json!({ "type": "system", "subtype": "tool_ended", "tool_use_id": id })); }
        self.st(|s| s.tools.remove(id));
        for (_, t) in self.terms.borrow().iter() {
            let mut t = t.borrow_mut();
            if t.tool.as_deref() == Some(id) { t.timer_on = false; t.timer_gen += 1; t.tool = None; }
        }
        if self.live_tools.borrow_mut().remove(id) { self.out(json!({ "type": "tool_progress", "tool_use_id": id, "done": true })); }
    }

    /// A turn that was stopped or that failed: the agent says nothing more about its open calls, and a tool_use with no result
    /// spins for ever. An open question stays: its card ends with the answer.
    pub(super) fn close_tools(&self, why: &str) {
        let open: Vec<String> = self.st(|s| s.tools.keys().into_iter().filter(|id| !s.asks.has(id)).collect());
        if open.is_empty() { return; }
        for id in open {
            self.tool_ended(&id);
            self.log("user", json!({ "role": "user", "content": [{ "type": "tool_result", "tool_use_id": id, "content": why, "is_error": true }] }));
        }
        self.end_live();
    }

    pub(super) fn term_kill(&self, t: &TermRef) {
        let g = t.borrow();
        if g.exit.is_none() {
            let Some(pid) = g.pid.map(|p| p as i32) else { return };
            unsafe { libc::kill(-pid, libc::SIGTERM); }
            // A command that ignores TERM would hold the agent, which waits for its end.
            let t = t.clone();
            spawn_local(async move {
                tokio::time::sleep(Duration::from_millis(TERM_KILL_MS)).await;
                // Ended: its number can belong to another program by now.
                if t.borrow().exit.is_none() { unsafe { libc::kill(-pid, libc::SIGKILL); } }
            });
        }
    }

    pub(super) fn terminal(self: &Rc<Self>, id: &Value, method: &str, p: &Value) {
        if method == "terminal/create" {
            let r = self.term_create(p);
            return self.write(json!({ "id": id, "result": r }));
        }
        let tid = if p["terminalId"].is_null() { "undefined".to_string() } else { jstr(&p["terminalId"]) };
        let Some(t) = self.term_get(&tid) else {
            return self.write(json!({ "id": id, "error": { "code": -32602, "message": format!("unknown terminal: {tid}") } }));
        };
        match method {
            "terminal/output" => {
                let g = t.borrow();
                let mut r = json!({ "output": g.out.text(None), "truncated": g.out.truncated() });
                if let Some(e) = &g.exit { r["exitStatus"] = e.clone(); }
                self.write(json!({ "id": id, "result": r }));
            }
            "terminal/wait_for_exit" => {
                let exit = t.borrow().exit.clone();
                match exit {
                    Some(e) => self.write(json!({ "id": id, "result": e })),
                    None => t.borrow_mut().waits.push(id.clone()),
                }
            }
            "terminal/kill" => { self.term_kill(&t); self.write(json!({ "id": id, "result": {} })); }
            "terminal/release" => {
                self.term_kill(&t);
                { let mut g = t.borrow_mut(); g.timer_on = false; g.timer_gen += 1; }
                self.terms.borrow_mut().retain(|(k, _)| *k != tid);
                self.write(json!({ "id": id, "result": {} }));
            }
            _ => self.write(json!({ "id": id, "error": { "code": -32601, "message": format!("unsupported: {method}") } })),
        }
    }

    /// The output of the terminal that a tool call shows: its result when the agent sends no text of its own.
    pub(super) fn term_text(&self, call: &Value) -> String {
        call["content"].as_array().map(|a| a.as_slice()).unwrap_or(&[]).iter().filter(|c| c["type"] == "terminal")
            .map(|c| self.term_get(&jstr0(&c["terminalId"])).map(|t| t.borrow().out.text(None)).unwrap_or_default()).collect::<String>().trim().to_string()
    }
}
