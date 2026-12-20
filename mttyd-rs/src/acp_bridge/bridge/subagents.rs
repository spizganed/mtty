//! Subagents and background tasks of agy: the watchers on the files of agy.

use super::*;

impl B {
    // ---- subagents and background tasks of agy --------------------------------------------------------------------------

    pub(super) fn brain(&self) -> PathBuf {
        agy_brain(&self.home)
    }

    /// The open Antigravity subagents (their tool call ids). agy ends a turn before its subagents end and tells the chat nothing
    /// over ACP: the bridge reads the files of agy every 3 s and writes a notice for each subagent that ended. No new turn
    /// starts: the results come with the next message of the user (a turn of its own would spend quota).
    pub(super) fn watch_subagents(self: &Rc<Self>) {
        if self.st(|s| s.watch.is_some() || s.open.is_empty()) { return; }
        let me = Rc::clone(self);
        let h = spawn_local(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(SUBAGENT_POLL_MS)).await;
                let session = me.st(|s| s.session.clone()).unwrap_or_default();
                for s in agy_subagents(&session, &me.brain()) {
                    let Some(tool) = s.tool.clone().filter(|_| s.done) else { continue };
                    if !me.st(|st| st.open.remove(&tool)) { continue; }
                    me.note("user", json!({ "role": "user", "content": agy_end_notice(&tool, &s.role, s.result.as_deref()) }));
                }
                if me.st(|s| s.open.is_empty()) {
                    me.st(|s| s.watch = None);
                    break;
                }
            }
        });
        self.st(|s| s.watch = Some(h));
    }

    /// The background tasks of agy (a command past WaitMsBeforeAsync). agy tells the chat nothing over ACP when one ends: it
    /// writes a message "Task id <id> finished|was canceled with result" to the files of the chat. A Stop ends them all
    /// ("user force cancellation"): agy cancels every task of the chat with its turn.
    pub(super) fn end_task(&self, id: &str, task: &Task, status: &'static str, e: Option<&TaskEnd>) {
        self.st(|s| s.bg.remove(id));
        if let Some(c) = &task.cron_id {
            self.out(json!({ "type": "system", "subtype": "cron_cancelled", "id": c }));
            return;
        }
        self.out(json!({ "type": "system", "subtype": "task_notification", "task_id": id, "tool_use_id": task.tool, "status": status }));
        let end = e.cloned().unwrap_or(TaskEnd { id: id.into(), status, code: None, result: String::new(), at: None });
        self.note("user", json!({ "role": "user", "content": agy_task_notice(&task.tool, &task.command, &end) }));
    }

    pub(super) fn watch_tasks(self: &Rc<Self>) {
        if self.st(|s| s.bg_watch.is_some() || s.bg.len() == 0) { return; }
        let me = Rc::clone(self);
        let h = spawn_local(async move {
            loop {
                tokio::time::sleep(Duration::from_millis(SUBAGENT_POLL_MS)).await;
                let session = me.st(|s| s.session.clone()).unwrap_or_default();
                for e in agy_task_ends(&session, &me.brain()) {
                    if e.id == "*" {
                        let all: Vec<(String, Task)> = me.st(|s| s.bg.0.clone());
                        for (id, task) in all {
                            let at = e.at.unwrap_or(0);
                            if at == 0 || task.at == 0 || at + 1000 >= task.at { me.end_task(&id, &task, e.status, Some(&e)); }
                        }
                        continue;
                    }
                    if let Some(task) = me.st(|s| s.bg.get(&e.id).cloned()) { me.end_task(&e.id, &task, e.status, Some(&e)); }
                }
                if me.st(|s| s.bg.len() == 0) {
                    me.st(|s| s.bg_watch = None);
                    break;
                }
            }
        });
        self.st(|s| s.bg_watch = Some(h));
    }

    /// A resumed chat: the subagents that it started and that have no notice yet are open again.
    pub(super) fn reopen_subagents(self: &Rc<Self>) {
        let Some(path) = self.st(|s| s.transcript.clone()) else { return };
        let Ok(text) = std::fs::read_to_string(path) else { return };
        let session = self.st(|s| s.session.clone()).unwrap_or_default();
        for s in agy_subagents(&session, &self.brain()) {
            if let Some(t) = &s.tool {
                if text.contains(&format!("\"tool_use_id\":\"{t}\"")) && !text.contains(&format!("<tool-use-id>{t}</tool-use-id>")) {
                    self.st(|st| st.open.insert(t.clone()));
                }
            }
        }
        self.watch_subagents();
    }
}
