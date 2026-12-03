//! One chat reader for each session, shared by every link that shows it (the app, a bubble, a second device).
//! A link that joins a reader that already runs gets the chat items that the reader sent since its last chat reset, in
//! one reset message (the replay), then the live messages. The app merges chat items by id, so the replay gives it the
//! same chat as the other links. Port of chatfeed.js; the reader itself is in reader.rs.

use crate::Sender;
use indexmap::IndexMap;
use serde_json::{Value, json};

/// The ids of a chat message whose items are all live text (the live reply, the live thinking, the output of a running
/// tool), or None.
fn live_ids(m: &Value) -> Option<String> {
    let items = m.get("items")?.as_array()?;
    if items.is_empty() || !items.iter().all(|i| matches!(i.get("id").and_then(Value::as_str), Some("live" | "live-think")) || i.get("running") == Some(&json!(true))) {
        return None;
    }
    Some(items.iter().map(|i| i.get("id").map(|v| v.to_string()).unwrap_or_default()).collect::<Vec<_>>().join("\n"))
}

fn items_len(m: &Value) -> usize {
    m.get("items").and_then(Value::as_array).map(Vec::len).unwrap_or(0)
}

/// The replay log of one feed: the chat messages since the last reset (None: too many items, the next join reads the
/// chat again), and the newest message of each other type (usage, working, delegates).
pub struct Log {
    log: Option<Vec<Value>>,
    items: usize,
    latest: IndexMap<String, Value>,
    max_items: usize,
}

impl Default for Log {
    fn default() -> Self {
        Self::new(2000)
    }
}

impl Log {
    pub fn new(max_items: usize) -> Self {
        Log { log: Some(vec![]), items: 0, latest: IndexMap::new(), max_items }
    }

    /// Keeps one message that went out to the links.
    pub fn record(&mut self, m: &Value) {
        let t = m.get("t").and_then(Value::as_str).unwrap_or("");
        if t != "chat" {
            self.latest.insert(t.to_string(), m.clone());
            return;
        }
        if m.get("reset") == Some(&json!(true)) {
            self.log = Some(vec![m.clone()]);
            self.items = 0;
            return;
        }
        let Some(log) = self.log.as_mut() else { return };
        // A new live text replaces the one before it in the replay: the live reply changes 5 times a second.
        if let Some(ids) = live_ids(m) {
            let mut i = log.len();
            while i > 1 {
                i -= 1;
                let Some(old) = live_ids(&log[i]) else { break };
                if old == ids {
                    self.items -= items_len(&log[i]);
                    log.remove(i);
                    break;
                }
            }
        }
        self.items += items_len(m);
        log.push(m.clone());
        if self.items > self.max_items {
            self.log = None;
            self.items = 0;
        }
    }

    /// The messages for a link that joins a feed that already runs: one reset with every item of the log, then the
    /// newest other messages. None: the replay is too long, the reader must send the whole chat again.
    pub fn replay(&self) -> Option<Vec<Value>> {
        let log = self.log.as_ref()?;
        let mut out = vec![];
        if let Some(first) = log.first() {
            let mut r = first.clone();
            r["items"] = Value::Array(log.iter().flat_map(|m| m.get("items").and_then(Value::as_array).cloned().unwrap_or_default()).collect());
            out.push(r);
        }
        out.extend(self.latest.values().cloned());
        Some(out)
    }
}

/// The links of one feed and whether a screen shows each.
#[derive(Default)]
pub struct Links {
    pub list: Vec<(Sender, bool)>,
}

impl Links {
    pub fn send(&self, m: &Value) {
        let text = m.to_string();
        for (tx, _) in &self.list {
            let _ = tx.send(crate::Out::Text(text.clone()));
        }
    }
    pub fn add(&mut self, tx: Sender, visible: bool) {
        self.list.retain(|(t, _)| !t.same_channel(&tx));
        self.list.push((tx, visible));
    }
    /// Returns true when no link is left.
    pub fn remove(&mut self, tx: &Sender) -> bool {
        self.list.retain(|(t, _)| !t.same_channel(tx));
        self.list.is_empty()
    }
    pub fn set_visible(&mut self, tx: &Sender, on: bool) {
        for (t, v) in &mut self.list {
            if t.same_channel(tx) {
                *v = on;
            }
        }
    }
    pub fn visible(&self) -> bool {
        self.list.iter().any(|(_, v)| *v)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn chat(items: Value, reset: bool) -> Value {
        let mut m = json!({ "t": "chat", "items": items });
        if reset {
            m["reset"] = json!(true);
            m["available"] = json!(true);
        }
        m
    }
    fn texts(m: &Value) -> String {
        m["items"].as_array().unwrap().iter().map(|i| i.get("text").and_then(Value::as_str).unwrap_or_else(|| i["id"].as_str().unwrap()).to_string()).collect::<Vec<_>>().join(",")
    }

    #[test]
    fn a_late_link_gets_the_replay_with_the_newest_live_text() {
        let mut l = Log::default();
        for m in [
            chat(json!([{ "id": "u1", "kind": "user", "text": "hi" }]), true),
            json!({ "t": "usage", "usage": { "model": "a" } }),
            chat(json!([{ "id": "live", "kind": "text", "text": "h" }]), false),
            chat(json!([{ "id": "live", "kind": "text", "text": "hel" }]), false),
            chat(json!([{ "id": "t1", "kind": "tool", "name": "Bash" }]), false),
            json!({ "t": "working", "working": { "detail": null } }),
        ] {
            l.record(&m);
        }
        let b = l.replay().unwrap();
        assert_eq!(b.iter().map(|m| if m["t"] == "chat" { texts(m) } else { m["t"].as_str().unwrap().to_string() }).collect::<Vec<_>>(), vec!["hi,hel,t1", "usage", "working"]);
        assert_eq!(b[0]["reset"], true);
    }

    #[test]
    fn a_live_text_before_a_tool_call_stays() {
        let mut l = Log::default();
        for m in [chat(json!([]), true), chat(json!([{ "id": "live", "kind": "text", "text": "a" }]), false), chat(json!([{ "id": "t1", "kind": "tool" }]), false), chat(json!([{ "id": "live", "kind": "text", "text": "b" }]), false)] {
            l.record(&m);
        }
        assert_eq!(l.replay().unwrap().iter().map(texts).collect::<Vec<_>>(), vec!["a,t1,b"]);
    }

    #[test]
    fn a_replay_that_is_too_long_reads_the_chat_again() {
        let mut l = Log::new(2);
        l.record(&chat(json!([{ "id": "0" }]), true));
        l.record(&chat(json!([{ "id": "1" }, { "id": "2" }]), false));
        let b = l.replay().unwrap();
        assert_eq!(b.len(), 1);
        assert_eq!(texts(&b[0]), "0,1,2");
        l.record(&chat(json!([{ "id": "3" }]), false));
        assert!(l.replay().is_none());
    }

    #[test]
    fn the_replay_is_one_reset_message() {
        let mut l = Log::default();
        let mut first = chat(json!([{ "id": "u1" }]), true);
        first["session"] = json!("s");
        l.record(&first);
        l.record(&chat(json!([{ "id": "r1" }]), false));
        l.record(&chat(json!([{ "id": "t1" }, { "id": "t1r" }]), false));
        let b = l.replay().unwrap();
        let chats: Vec<&Value> = b.iter().filter(|m| m["t"] == "chat").collect();
        assert_eq!(chats.len(), 1);
        let mut c = chats[0].clone();
        c["items"] = json!(["u1", "r1", "t1", "t1r"]);
        assert_eq!(c, json!({ "t": "chat", "reset": true, "available": true, "session": "s", "items": ["u1", "r1", "t1", "t1r"] }));
    }
}
