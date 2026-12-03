//! Usage history across chats: the tokens of each day for each agent, read from the stores of the agents. Port of
//! usagehistory.js. Pure: no I/O. Cost only where the agent writes it (pi and Oh My Pi, OpenCode, Hermes): a price table of
//! our own would go stale.

use super::timeutil::{day_of, hour_of, noon_of, parse_ts};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::BTreeMap;

/// The totals of one key (an agent, a model, a folder, an hour).
#[derive(Debug, Default, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Totals {
    pub input: i64,
    pub output: i64,
    pub cache_read: i64,
    pub cache_write: i64,
    pub cost: f64,
    pub turns: i64,
}

impl Totals {
    fn add(&mut self, r: &Rec) {
        self.input += r.input;
        self.output += r.output;
        self.cache_read += r.cache_read;
        self.cache_write += r.cache_write;
        self.cost += r.cost;
        self.turns += r.turns;
    }
    fn plus(&mut self, t: &Totals) {
        self.input += t.input;
        self.output += t.output;
        self.cache_read += t.cache_read;
        self.cache_write += t.cache_write;
        self.cost += t.cost;
        self.turns += t.turns;
    }
}

/// `{ day: { agent: totals } }`.
pub type Days = BTreeMap<String, BTreeMap<String, Totals>>;

/// The facets of one day: the totals by model (`m`), folder (`p`) and hour (`h`).
#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Facet {
    pub m: BTreeMap<String, Totals>,
    pub p: BTreeMap<String, Totals>,
    pub h: BTreeMap<String, Totals>,
}

pub type Facets = BTreeMap<String, Facet>;

/// One reply of an agent.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct Rec {
    pub day: String,
    pub hour: i64,
    pub model: String,
    pub project: String,
    pub input: i64,
    pub output: i64,
    pub cache_read: i64,
    pub cache_write: i64,
    pub cost: f64,
    pub turns: i64,
}

/// What a reader keeps between reads of one growing file. The keys are those of the cache file of the Node mttyd.
#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct ReaderState {
    #[serde(skip_serializing_if = "String::is_empty")]
    pub cwd: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub last_id: Option<String>,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub model: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub last_total: Option<Value>,
}

fn int(v: &Value) -> i64 {
    v.as_f64().map(|f| f as i64).unwrap_or(0)
}

/// The time of a line in ms: its ISO `timestamp`, or a number there.
fn at_of(e: &Value) -> Option<i64> {
    match &e["timestamp"] {
        Value::String(s) => parse_ts(s),
        Value::Number(n) => n.as_f64().map(|f| f as i64),
        _ => None,
    }
}

/// Reads the lines of one transcript file of the kind "claude", "codex", "pi" or "agy" (Antigravity). The state carries over
/// between reads of the same file (the file grows): the last message id (Claude Code writes one line for each content block
/// of a reply, all with the same usage), the last Codex total (Codex can repeat a token_count) and the folder of the chat.
pub struct UsageReader<'a> {
    pub kind: &'a str,
    pub state: &'a mut ReaderState,
}

impl UsageReader<'_> {
    fn rec(&self, when: i64, model: String, i: i64, o: i64, cr: i64, cw: i64, cost: f64) -> Rec {
        Rec { day: day_of(when), hour: hour_of(when), project: self.state.cwd.clone(), model, input: i, output: o, cache_read: cr, cache_write: cw, cost, turns: 1 }
    }

    pub fn feed(&mut self, line: &str) -> Option<Rec> {
        let kind = self.kind;
        if kind == "agy" {
            // Antigravity: a PLANNER_RESPONSE line of brain/<id>/.system_generated/logs/transcript.jsonl has the tokens of one reply.
            if !line.contains("\"PLANNER_RESPONSE\"") {
                return None;
            }
            let a: Value = serde_json::from_str(line).ok()?;
            let when = a["created_at"].as_str().and_then(parse_ts)?;
            if a["type"] != "PLANNER_RESPONSE" || a["input_tokens"].is_null() {
                return None;
            }
            return Some(self.rec(when, a["model"].as_str().unwrap_or("").into(), int(&a["input_tokens"]), int(&a["output_tokens"]), int(&a["cache_read_tokens"]), 0, 0.0));
        }
        if !line.contains(if kind == "codex" { "\"token_count\"" } else { "\"usage\"" }) && !(kind == "codex" && line.contains("\"turn_context\"")) && !(kind == "pi" && line.contains("\"type\":\"session\"")) {
            return None;
        }
        let e: Value = serde_json::from_str(line).ok()?;
        if !e.is_object() {
            return None;
        }
        let at = at_of(&e);
        if kind == "claude" {
            if let Some(c) = e["cwd"].as_str() {
                self.state.cwd = c.to_string();
            }
            let m = if e["type"] == "assistant" { &e["message"] } else { &Value::Null };
            let u = &m["usage"];
            let id = m["id"].as_str().filter(|s| !s.is_empty());
            if !u.is_object() || at.is_none() || (id.is_some() && id == self.state.last_id.as_deref()) || m["model"] == "<synthetic>" {
                return None;
            }
            self.state.last_id = m["id"].as_str().map(str::to_string);
            return Some(self.rec(at?, m["model"].as_str().unwrap_or("").into(), int(&u["input_tokens"]), int(&u["output_tokens"]), int(&u["cache_read_input_tokens"]), int(&u["cache_creation_input_tokens"]), 0.0));
        }
        if kind == "codex" {
            if e["type"] == "turn_context" {
                if let Some(m) = e["payload"]["model"].as_str().filter(|s| !s.is_empty()) {
                    self.state.model = m.to_string();
                }
                if let Some(c) = e["payload"]["cwd"].as_str().filter(|s| !s.is_empty()) {
                    self.state.cwd = c.to_string();
                }
                return None;
            }
            let info = if e["type"] == "event_msg" && e["payload"]["type"] == "token_count" { &e["payload"]["info"] } else { &Value::Null };
            let last = &info["last_token_usage"];
            let total = info["total_token_usage"].get("total_tokens").filter(|v| !v.is_null()).cloned();
            if !last.is_object() || at.is_none() || total == self.state.last_total {
                return None;
            }
            self.state.last_total = total;
            let cached = int(&last["cached_input_tokens"]);
            return Some(self.rec(at?, self.state.model.clone(), (int(&last["input_tokens"]) - cached).max(0), int(&last["output_tokens"]), cached, int(&last["cache_write_input_tokens"]), 0.0));
        }
        // pi and Oh My Pi: the header names the folder; an assistant message has its usage and cost.
        if e["type"] == "session" {
            if let Some(c) = e["cwd"].as_str() {
                self.state.cwd = c.to_string();
            }
            return None;
        }
        let m = if e["type"] == "message" { &e["message"] } else { &Value::Null };
        let u = if m["role"] == "assistant" { &m["usage"] } else { &Value::Null };
        if !u.is_object() {
            return None;
        }
        let when = at.or_else(|| m["timestamp"].as_f64().map(|f| f as i64))?;
        let cost = match &u["cost"] { Value::Number(n) => n.as_f64().unwrap_or(0.0), c => c["total"].as_f64().unwrap_or(0.0) };
        Some(self.rec(when, m["model"].as_str().unwrap_or("").into(), int(&u["input"]), int(&u["output"]), int(&u["cacheRead"]), int(&u["cacheWrite"]), cost))
    }
}

/// Adds the record `r` of the agent `agent` to `days` and, when given, to `facets`.
pub fn add_usage(days: &mut Days, agent: &str, r: &Rec, facets: Option<&mut Facets>) {
    days.entry(r.day.clone()).or_default().entry(agent.to_string()).or_default().add(r);
    let Some(facets) = facets else { return };
    let f = facets.entry(r.day.clone()).or_default();
    if !r.model.is_empty() {
        f.m.entry(r.model.clone()).or_default().add(r);
    }
    if !r.project.is_empty() {
        f.p.entry(r.project.clone()).or_default().add(r);
    }
    if (0..24).contains(&r.hour) {
        f.h.entry(r.hour.to_string()).or_default().add(r);
    }
}

/// The facets of the days from `first` (YYYY-MM-DD) on, summed over the days and over several facet maps:
/// `{ models: { model: totals }, projects: { folder: totals }, hours: { hour: totals } }`.
pub fn sum_facets(maps: &[&Facets], first: &str) -> Value {
    let (mut models, mut projects, mut hours) = (BTreeMap::new(), BTreeMap::new(), BTreeMap::new());
    for m in maps {
        for (day, f) in m.iter() {
            if day.as_str() < first {
                continue;
            }
            for (src, dst) in [(&f.m, &mut models), (&f.p, &mut projects), (&f.h, &mut hours)] {
                for (k, t) in src {
                    let e: &mut Totals = dst.entry(k.clone()).or_default();
                    e.plus(t);
                }
            }
        }
    }
    json!({ "models": models, "projects": projects, "hours": hours })
}

/// Joins several day maps into one.
pub fn merge_days(maps: &[&Days]) -> Days {
    let mut out = Days::new();
    for m in maps {
        for (day, agents) in m.iter() {
            for (agent, t) in agents {
                out.entry(day.clone()).or_default().entry(agent.clone()).or_default().plus(t);
            }
        }
    }
    out
}

/// The last `n` days up to `today` (oldest first), each `{ day, agents }`, with a day of no use as `{}`.
pub fn last_days(days: &Days, n: usize, today: &str) -> Vec<Value> {
    let end = noon_of(today).unwrap_or(0);
    (0..n).rev().map(|i| {
        let d = day_of(end - i as i64 * 86_400_000);
        let agents = days.get(&d).cloned().unwrap_or_default();
        json!({ "day": d, "agents": agents })
    }).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn claude_line(id: &str, at: &str, out: i64) -> String {
        json!({ "type": "assistant", "timestamp": at, "message": { "id": id, "model": "claude-opus-5-5", "usage": { "input_tokens": 2, "output_tokens": out, "cache_read_input_tokens": 100, "cache_creation_input_tokens": 10 } } }).to_string()
    }

    #[test]
    fn claude_one_record_for_each_reply() {
        let mut st = ReaderState::default();
        let at = "2026-11-21T10:00:00Z";
        let (a, b) = {
            let mut r = UsageReader { kind: "claude", state: &mut st };
            (r.feed(&claude_line("m1", at, 5)), r.feed(&claude_line("m1", at, 5)))
        };
        let a = a.unwrap();
        assert_eq!(a.output, 5);
        assert_eq!(a.day, day_of(parse_ts(at).unwrap()));
        assert!(b.is_none());
        // A later read of the same file keeps the state.
        let mut again = UsageReader { kind: "claude", state: &mut st };
        assert!(again.feed(&claude_line("m1", at, 5)).is_none());
        assert_eq!(again.feed(&claude_line("m2", at, 7)).unwrap().output, 7);
        assert!(again.feed("{\"type\":\"user\"}").is_none());
    }

    #[test]
    fn codex_turn_model_cached_input_and_repeated_total() {
        let mut st = ReaderState::default();
        let mut r = UsageReader { kind: "codex", state: &mut st };
        r.feed(&json!({ "type": "turn_context", "payload": { "model": "gpt-5.5" } }).to_string());
        let tc = |total: i64| json!({ "timestamp": "2026-11-05T15:22:51Z", "type": "event_msg", "payload": { "type": "token_count", "info": { "total_token_usage": { "total_tokens": total }, "last_token_usage": { "input_tokens": 100, "cached_input_tokens": 60, "output_tokens": 10 } } } }).to_string();
        let x = r.feed(&tc(110)).unwrap();
        assert_eq!((x.model.as_str(), x.input, x.cache_read, x.output), ("gpt-5.5", 40, 60, 10));
        assert!(r.feed(&tc(110)).is_none());
    }

    #[test]
    fn pi_usage_and_cost() {
        let mut st = ReaderState::default();
        let mut r = UsageReader { kind: "pi", state: &mut st };
        let x = r.feed(&json!({ "type": "message", "timestamp": "2026-11-20T08:00:00Z", "message": { "role": "assistant", "model": "m", "usage": { "input": 3, "output": 4, "cacheRead": 5, "cacheWrite": 6, "cost": { "total": 0.25 } } } }).to_string()).unwrap();
        assert_eq!((x.input, x.output, x.cache_read, x.cache_write, x.cost), (3, 4, 5, 6, 0.25));
    }

    #[test]
    fn add_merge_and_last_days() {
        let rec = |day: &str, i, o, cr, cw, cost| Rec { day: day.into(), input: i, output: o, cache_read: cr, cache_write: cw, cost, turns: 1, hour: -1, ..Default::default() };
        let (mut a, mut b) = (Days::new(), Days::new());
        add_usage(&mut a, "claude", &rec("2026-11-20", 1, 2, 3, 4, 0.0), None);
        add_usage(&mut b, "claude", &rec("2026-11-20", 1, 1, 0, 0, 0.0), None);
        add_usage(&mut b, "pi", &rec("2026-11-21", 1, 1, 0, 0, 0.5), None);
        let m = merge_days(&[&a, &b]);
        assert_eq!(m["2026-11-20"]["claude"].output, 3);
        assert_eq!(m["2026-11-20"]["claude"].turns, 2);
        let l = last_days(&m, 3, "2026-11-21");
        assert_eq!(l.iter().map(|d| d["day"].as_str().unwrap().to_string()).collect::<Vec<_>>(), vec!["2026-11-19", "2026-11-20", "2026-11-21"]);
        assert_eq!(l[0]["agents"], json!({}));
        assert_eq!(l[2]["agents"]["pi"]["cost"], json!(0.5));
    }

    #[test]
    fn facets_by_model_folder_and_hour() {
        let mut st = ReaderState::default();
        let mut r = UsageReader { kind: "codex", state: &mut st };
        r.feed(&json!({ "timestamp": "2026-11-20T09:00:00Z", "type": "turn_context", "payload": { "model": "gpt-x", "cwd": "/root/projects/a" } }).to_string());
        let rec = r.feed(&json!({ "timestamp": "2026-11-20T09:01:00Z", "type": "event_msg", "payload": { "type": "token_count", "info": { "last_token_usage": { "input_tokens": 10, "cached_input_tokens": 4, "output_tokens": 2 }, "total_token_usage": { "total_tokens": 12 } } } }).to_string()).unwrap();
        assert_eq!(rec.project, "/root/projects/a");
        assert_eq!(rec.hour, hour_of(parse_ts("2026-11-20T09:01:00Z").unwrap()));
        let (mut days, mut facets) = (Days::new(), Facets::new());
        add_usage(&mut days, "codex", &rec, Some(&mut facets));
        add_usage(&mut days, "codex", &Rec { day: "2026-11-10".into(), ..rec.clone() }, Some(&mut facets));
        let s = sum_facets(&[&facets], "2026-11-15");
        assert_eq!(s["models"]["gpt-x"]["input"], json!(6));
        assert_eq!(s["models"]["gpt-x"]["turns"], json!(1));
        assert_eq!(s["projects"]["/root/projects/a"]["cacheRead"], json!(4));
        assert_eq!(s["hours"].as_object().unwrap().len(), 1);
        let mut pst = ReaderState::default();
        let mut pi = UsageReader { kind: "pi", state: &mut pst };
        pi.feed(&json!({ "type": "session", "cwd": "/root/x", "timestamp": "2026-11-20T09:00:00Z" }).to_string());
        let x = pi.feed(&json!({ "type": "message", "timestamp": "2026-11-20T09:00:01Z", "message": { "role": "assistant", "model": "m", "usage": { "input": 1, "output": 1 } } }).to_string()).unwrap();
        assert_eq!(x.project, "/root/x");
    }

    #[test]
    fn agy_planner_response() {
        let mut st = ReaderState { cwd: "/root/p".into(), ..Default::default() };
        let mut r = UsageReader { kind: "agy", state: &mut st };
        let rec = r.feed(&json!({ "step_index": 3, "source": "MODEL", "type": "PLANNER_RESPONSE", "status": "DONE", "created_at": "2026-11-20T20:50:36Z", "model": "gemini-3.8-flash-low", "input_tokens": 2173, "cache_read_tokens": 8185, "output_tokens": 6 }).to_string()).unwrap();
        assert_eq!((rec.model.as_str(), rec.input, rec.output, rec.cache_read, rec.project.as_str()), ("gemini-3.8-flash-low", 2173, 6, 8185, "/root/p"));
        assert!(r.feed(&json!({ "type": "USER_INPUT", "created_at": "2026-11-20T20:50:36Z" }).to_string()).is_none());
    }
}
