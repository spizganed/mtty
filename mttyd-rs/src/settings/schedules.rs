//! Scheduled chats: a prompt that starts a chat with an agent at set times. Times are local.
//! A schedule: { id, name, cwd, harness, model, prompt, repeat: once | daily | weekdays | hours, at: "HH:MM"
//! (once: "YYYY-MM-DDTHH:MM"), every: hours (repeat hours), on, last: ms of the last run,
//! since: ms of the save that set its time or switched it on }.
//! Port of schedules.js. The file, the tick and the run are in mod.rs.

use super::common::{head, is_word, jstr};
use chrono::{Datelike, Local, NaiveDate, NaiveDateTime, TimeDelta, TimeZone, Weekday};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::path::Path;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Schedule {
    pub id: String,
    pub name: String,
    pub cwd: String,
    pub harness: String,
    pub model: Option<String>,
    pub prompt: String,
    pub repeat: String,
    pub at: String,
    pub every: Option<i64>,
    pub on: bool,
    pub last: i64,
    pub since: i64,
}

fn word_id(s: &str, max: usize) -> bool {
    let n = s.chars().count();
    n >= 1 && n <= max && s.chars().all(|c| is_word(c) || c == '-')
}

fn hhmm(at: &str) -> Option<(u32, u32)> {
    let b = at.as_bytes();
    if b.len() != 5 || b[2] != b':' || !b.iter().enumerate().all(|(i, c)| i == 2 || c.is_ascii_digit()) {
        return None;
    }
    let h: u32 = at[..2].parse().ok()?;
    let m: u32 = at[3..].parse().ok()?;
    (h < 24 && m < 60).then_some((h, m))
}

/// Milliseconds of a local time, or None before 1970. chrono reads /etc/localtime again when the phone changes its zone;
/// the `mktime` of static musl does not.
fn local_of(t: NaiveDateTime) -> Option<i64> {
    // A time that the clocks skip runs an hour later.
    let at = |t| Local.from_local_datetime(&t).earliest();
    let ms = at(t).or_else(|| at(t + TimeDelta::hours(1)))?.timestamp_millis();
    (ms >= 0).then_some(ms)
}

/// Milliseconds of a local date and time. A day after the end of a month and the hour 24 go into the next one.
fn local_ms(y: i32, mo: i32, d: i32, h: i32, mi: i32, s: i32) -> Option<i64> {
    let first = NaiveDate::from_ymd_opt(y, mo as u32, 1)?.and_hms_opt(0, 0, 0)?;
    local_of(first + TimeDelta::days(d as i64 - 1) + TimeDelta::seconds(h as i64 * 3600 + mi as i64 * 60 + s as i64))
}

/// `Date.parse` for the forms that the app and the schedule file hold: `YYYY-MM-DD` (UTC), `YYYY-MM-DDTHH:MM[:SS[.mmm]]`
/// (local, or with Z or an offset). None: not a date.
pub fn parse_date(s: &str) -> Option<i64> {
    let s = s.trim();
    let num = |a: usize, b: usize| -> Option<i32> { s.get(a..b).filter(|x| x.chars().all(|c| c.is_ascii_digit())).and_then(|x| x.parse().ok()) };
    if s.len() < 10 || s.as_bytes()[4] != b'-' || s.as_bytes()[7] != b'-' {
        return None;
    }
    let (y, mo, d) = (num(0, 4)?, num(5, 7)?, num(8, 10)?);
    if !(1..=12).contains(&mo) || !(1..=31).contains(&d) {
        return None;
    }
    let days = |y: i32, mo: i32, d: i32| -> i64 {
        // Days since 1970-01-01 (civil from days).
        let y = if mo <= 2 { y - 1 } else { y } as i64;
        let era = y.div_euclid(400);
        let yoe = y - era * 400;
        let mp = (mo as i64 + 9) % 12;
        let doy = (153 * mp + 2) / 5 + d as i64 - 1;
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        era * 146097 + doe - 719468
    };
    if s.len() == 10 {
        return Some(days(y, mo, d) * 86_400_000);
    }
    if !matches!(s.as_bytes()[10], b'T' | b't' | b' ') || s.as_bytes().get(13) != Some(&b':') {
        return None;
    }
    let (h, mi) = (num(11, 13)?, num(14, 16)?);
    if h > 24 || mi > 59 {
        return None;
    }
    let mut rest = &s[16..];
    let mut sec = 0;
    let mut ms = 0;
    if let Some(r) = rest.strip_prefix(':') {
        sec = r.get(..2).filter(|x| x.chars().all(|c| c.is_ascii_digit())).and_then(|x| x.parse().ok())?;
        rest = &r[2..];
        if let Some(r) = rest.strip_prefix('.') {
            let digits: String = r.chars().take_while(|c| c.is_ascii_digit()).collect();
            if digits.is_empty() {
                return None;
            }
            ms = format!("{:0<3}", &digits[..digits.len().min(3)]).parse().unwrap_or(0);
            rest = &r[digits.len()..];
        }
    }
    if sec > 59 {
        return None;
    }
    let offset = match rest {
        "" => None,
        "Z" | "z" => Some(0i64),
        o if (o.starts_with('+') || o.starts_with('-')) && o.len() == 6 && o.as_bytes()[3] == b':' => {
            let oh: i64 = o[1..3].parse().ok()?;
            let om: i64 = o[4..6].parse().ok()?;
            let v = oh * 60 + om;
            Some(if o.starts_with('-') { -v } else { v })
        }
        _ => return None,
    };
    Some(match offset {
        None => local_ms(y, mo, d, h, mi, sec)? + ms,
        Some(off) => (days(y, mo, d) * 86_400 + h as i64 * 3600 + mi as i64 * 60 + sec as i64 - off * 60) * 1000 + ms,
    })
}

/// The schedule in a safe shape, or None when it cannot run (the app sends it; mttyd keeps it).
pub fn clean_schedule(s: &Value) -> Option<Schedule> {
    let o = s.as_object()?;
    let f = |k: &str| o.get(k).map(jstr).unwrap_or_default();
    let repeat = o.get("repeat").and_then(Value::as_str)?;
    if !["once", "daily", "weekdays", "hours"].contains(&repeat) {
        return None;
    }
    let (prompt, cwd, harness) = (f("prompt").trim().to_string(), f("cwd").trim().to_string(), f("harness").trim().to_string());
    if prompt.is_empty() || !cwd.starts_with('/') || !word_id(&harness, 40) {
        return None;
    }
    let at = f("at");
    if repeat == "once" {
        parse_date(&at)?;
    } else if repeat != "hours" && hhmm(&at).is_none() {
        return None;
    }
    let every = o.get("every").and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|x| x.trim().parse().ok()))).filter(|x| x.is_finite()).map(|x| (x + 0.5).floor() as i64).unwrap_or(0);
    if repeat == "hours" && !(1..=168).contains(&every) {
        return None;
    }
    let ms = |k: &str| o.get(k).and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|x| x.trim().parse().ok()))).filter(|x| x.is_finite()).unwrap_or(0.0) as i64;
    let id = o.get("id").and_then(Value::as_str).filter(|x| word_id(x, 40)).map(str::to_string).unwrap_or_else(|| format!("s{}", to_base36(crate::util::now_ms())));
    let name = { let n = f("name"); head((if n.is_empty() { prompt.as_str() } else { n.as_str() }).trim(), 80) };
    Some(Schedule {
        id,
        name,
        cwd,
        harness,
        model: o.get("model").map(jstr).filter(|m| !m.is_empty()).map(|m| head(&m, 120)),
        prompt: head(&prompt, 20_000),
        repeat: repeat.to_string(),
        at,
        every: (repeat == "hours").then_some(every),
        on: o.get("on") != Some(&Value::Bool(false)),
        last: ms("last"),
        since: ms("since"),
    })
}

fn to_base36(mut n: u64) -> String {
    if n == 0 {
        return "0".into();
    }
    let mut out = Vec::new();
    while n > 0 {
        out.push(b"0123456789abcdefghijklmnopqrstuvwxyz"[(n % 36) as usize]);
        n /= 36;
    }
    out.reverse();
    String::from_utf8(out).unwrap()
}

/// Puts `s` from a client into the list at `now`. A new time, a new schedule and a switch to on count from now: a time that
/// passed before is not a missed run.
pub fn save(list: &mut Vec<Schedule>, s: Schedule, now: i64) {
    let Some(old) = list.iter_mut().find(|x| x.id == s.id) else {
        list.push(Schedule { last: 0, since: now, ..s });
        return;
    };
    let moved = (&old.repeat, &old.at, old.every) != (&s.repeat, &s.at, s.every);
    let since = if moved || (s.on && !old.on) { now } else { old.since };
    // "once" with a new time runs once more.
    let last = if moved && s.repeat == "once" { 0 } else { old.last };
    *old = Schedule { last, since, ..s };
}

/// Marks each schedule that is due at `now` as run and returns it.
pub fn claim(list: &mut [Schedule], now: i64) -> Vec<Schedule> {
    let mut due = Vec::new();
    for x in list {
        if is_due(x, now) {
            due.push(x.clone());
            x.last = now;
        } else if x.last.max(x.since) == 0 {
            x.since = now; // an entry that an agent wrote into the file
        }
    }
    due
}

/// Marks the schedule `id` as run by hand (Run Now). A "once" keeps its planned run.
pub fn ran(list: &mut [Schedule], id: &str, now: i64) {
    list.iter_mut().filter(|x| x.id == id && x.repeat != "once").for_each(|x| x.last = now);
}

/// The next run of `s` after its last run or its `since`, or None when it will not run again. It is in the past for a missed run.
pub fn next_run(s: &Schedule, now: i64) -> Option<i64> {
    if !s.on {
        return None;
    }
    let from = Some(s.last.max(s.since)).filter(|t| *t != 0).unwrap_or(now);
    match s.repeat.as_str() {
        "once" => {
            let t = parse_date(&s.at)?;
            if s.last != 0 { None } else { Some(t) }
        }
        "hours" => Some(from + s.every.unwrap_or(0) * 3_600_000),
        _ => {
            let (h, m) = hhmm(&s.at)?;
            let mut day = Local.timestamp_millis_opt(from).single()?.date_naive();
            loop {
                let t = local_of(day.and_hms_opt(h, m, 0)?)?;
                if t > from && !(s.repeat == "weekdays" && matches!(day.weekday(), Weekday::Sat | Weekday::Sun)) {
                    return Some(t);
                }
                day = day.succ_opt()?;
            }
        }
    }
}

/// True when `s` must run at `now`.
pub fn is_due(s: &Schedule, now: i64) -> bool {
    next_run(s, now).is_some_and(|t| t <= now)
}

/// Reads the list of `file`, lets `f` change it, and writes it only when it changed. The user and agents edit the file too: one
/// that does not parse is an error and stays, and an entry that cannot run stays in the file as it is.
pub fn edit_file<T>(file: &Path, f: impl FnOnce(&mut Vec<Schedule>) -> T) -> anyhow::Result<T> {
    let mut doc = crate::util::read_object(file)?;
    let raw = match doc.get("list") {
        None => vec![],
        Some(Value::Array(l)) => l.clone(),
        Some(_) => anyhow::bail!("{}: \"list\" is not a list", file.display()),
    };
    let mut list: Vec<Schedule> = raw.iter().filter_map(clean_schedule).collect();
    let out = f(&mut list);
    let mut next: Vec<Value> = list.iter().map(|s| json!(s)).collect();
    next.extend(raw.iter().filter(|x| clean_schedule(x).is_none()).cloned());
    if next != raw {
        doc.insert("list".into(), next.into());
        crate::util::write_user_file(file, super::common::to_json_indent(&doc, 1).as_bytes())?;
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn base() -> serde_json::Map<String, Value> {
        json!({ "cwd": "/root/projects/x", "harness": "claude", "prompt": "Check the build" }).as_object().unwrap().clone()
    }
    fn mk(extra: Value) -> Option<Schedule> {
        let mut m = base();
        m.extend(extra.as_object().unwrap().clone());
        clean_schedule(&Value::Object(m))
    }
    fn at(y: i32, mo: i32, d: i32, h: i32, mi: i32) -> i64 {
        local_ms(y, mo, d, h, mi, 0).unwrap()
    }

    #[test]
    fn a_time_before_1970_is_none_and_a_day_past_the_month_goes_on() {
        assert_eq!(local_ms(1960, 1, 1, 0, 0, 0), None);
        assert_eq!(local_ms(2026, 2, 31, 24, 0, 0), local_ms(2026, 3, 4, 0, 0, 0));
    }

    #[test]
    fn run_now_keeps_the_planned_run_of_a_once_schedule() {
        let mut list = vec![mk(json!({ "id": "o", "repeat": "once", "at": "2030-01-01T08:00" })).unwrap(), mk(json!({ "id": "d", "repeat": "daily", "at": "08:00" })).unwrap()];
        ran(&mut list, "o", 1000);
        ran(&mut list, "d", 1000);
        assert_eq!((list[0].last, list[1].last), (0, 1000));
    }

    #[test]
    fn clean_schedule_keeps_a_good_schedule_and_refuses_a_bad_one() {
        let s = mk(json!({ "repeat": "daily", "at": "07:30" })).unwrap();
        assert!(s.on);
        assert_eq!(s.name, "Check the build");
        assert!(mk(json!({ "repeat": "daily", "at": "7:30" })).is_none());
        assert!(mk(json!({ "repeat": "hours", "every": 0 })).is_none());
        assert!(mk(json!({ "cwd": "rel", "repeat": "daily", "at": "07:30" })).is_none());
        assert!(mk(json!({ "repeat": "yearly", "at": "07:30" })).is_none());
    }

    #[test]
    fn next_run_daily_weekdays_hours_once() {
        let daily = mk(json!({ "repeat": "daily", "at": "07:30" })).unwrap();
        assert_eq!(next_run(&daily, at(2026, 11, 21, 6, 0)), Some(at(2026, 11, 21, 7, 30)));
        assert_eq!(next_run(&daily, at(2026, 11, 21, 8, 0)), Some(at(2026, 11, 22, 7, 30)));
        let work = mk(json!({ "repeat": "weekdays", "at": "07:30" })).unwrap();
        // Saturday: on to Monday.
        assert_eq!(next_run(&work, at(2026, 11, 21, 8, 0)), Some(at(2026, 11, 23, 7, 30)));
        let hours = mk(json!({ "repeat": "hours", "every": 3 })).unwrap();
        assert_eq!(next_run(&Schedule { last: at(2026, 11, 21, 6, 0), ..hours }, at(2026, 11, 21, 7, 0)), Some(at(2026, 11, 21, 9, 0)));
        let once = mk(json!({ "repeat": "once", "at": "2026-11-22T10:00" })).unwrap();
        assert_eq!(next_run(&once, at(2026, 11, 21, 0, 0)), Some(at(2026, 11, 22, 10, 0)));
        assert_eq!(next_run(&Schedule { last: 1, ..once }, at(2026, 11, 21, 0, 0)), None);
        assert_eq!(next_run(&Schedule { on: false, ..daily }, 0), None);
    }

    #[test]
    fn is_due_a_missed_daily_run_catches_up_once_and_a_new_schedule_waits() {
        let daily = mk(json!({ "repeat": "daily", "at": "07:30" })).unwrap();
        let start = at(2026, 11, 21, 9, 0);
        assert!(!is_due(&daily, start));
        assert!(is_due(&Schedule { last: at(2026, 11, 20, 7, 30), ..daily.clone() }, start));
        assert!(!is_due(&Schedule { last: at(2026, 11, 21, 9, 0), ..daily }, start));
    }

    #[test]
    fn a_new_an_edited_and_a_switched_on_schedule_wait_for_their_next_time() {
        let (d21, d22) = (|h, m| at(2026, 11, 21, h, m), |h, m| at(2026, 11, 22, h, m));
        let s = mk(json!({ "id": "a", "repeat": "daily", "at": "08:00" })).unwrap();
        let mut l = vec![];
        save(&mut l, s.clone(), d21(10, 0));
        assert!(claim(&mut l, d21(10, 1)).is_empty());
        assert_eq!(next_run(&l[0], d21(10, 1)), Some(d22(8, 0)));
        assert_eq!(claim(&mut l, d22(8, 0)).len(), 1);
        // 09:00, saved at 10:00: tomorrow. A new prompt alone changes no time.
        save(&mut l, Schedule { at: "09:00".into(), ..s.clone() }, d22(10, 0));
        assert!(claim(&mut l, d22(10, 1)).is_empty());
        save(&mut l, Schedule { at: "09:00".into(), prompt: "new".into(), ..s.clone() }, at(2026, 11, 23, 10, 0));
        assert_eq!(claim(&mut l, at(2026, 11, 23, 10, 1)).len(), 1, "a missed run still runs");
        save(&mut l, Schedule { at: "09:00".into(), on: false, ..s.clone() }, at(2026, 11, 23, 11, 0));
        save(&mut l, Schedule { at: "09:00".into(), ..s }, at(2026, 12, 5, 11, 0));
        assert!(claim(&mut l, at(2026, 12, 5, 11, 1)).is_empty());
        // "once" that ran, with a new date.
        let once = mk(json!({ "id": "o", "repeat": "once", "at": "2026-11-21T08:00" })).unwrap();
        let mut l = vec![Schedule { last: d21(8, 0), ..once.clone() }];
        save(&mut l, Schedule { at: "2026-11-22T08:00".into(), ..once }, d21(9, 0));
        assert!(claim(&mut l, d21(10, 0)).is_empty());
        assert_eq!(claim(&mut l, d22(8, 0)).len(), 1);
    }

    #[test]
    fn every_n_hours_runs_when_the_alarm_starts_mttyd() {
        let t = at(2026, 11, 25, 8, 0);
        let mut l = vec![];
        save(&mut l, mk(json!({ "id": "a", "repeat": "hours", "every": 24 })).unwrap(), t);
        // mttyd ended, and the alarm at `next` starts a new one: only the file knows the time of the save.
        let mut l: Vec<Schedule> = l.iter().map(|s| clean_schedule(&json!(s)).unwrap()).collect();
        let next = next_run(&l[0], t + 1).unwrap();
        assert_eq!(next, t + 24 * 3_600_000);
        assert_eq!(claim(&mut l, next).len(), 1);
        // An entry with no time in the file counts from the first look.
        let mut l = vec![mk(json!({ "repeat": "hours", "every": 2 })).unwrap()];
        assert!(claim(&mut l, t).is_empty());
        assert_eq!(claim(&mut l, t + 2 * 3_600_000).len(), 1);
    }

    #[test]
    fn an_edit_keeps_a_broken_file_and_refused_entries_and_writes_only_a_change() {
        let d = crate::settings::common::temp_dir("schedules");
        let f = d.join("schedules.json");
        std::fs::write(&f, r#"{"list": [{"id": "a"},]}"#).unwrap();
        assert!(edit_file(&f, |l| l.clear()).is_err());
        assert_eq!(std::fs::read_to_string(&f).unwrap(), r#"{"list": [{"id": "a"},]}"#);

        let refused = json!({ "id": "bad", "repeat": "yearly", "note": 1 });
        let good = mk(json!({ "id": "a", "repeat": "daily", "at": "07:30" })).unwrap();
        std::fs::write(&f, json!({ "list": [good, refused] }).to_string()).unwrap();
        let stamp = crate::util::file_stamp(&f);
        assert_eq!(edit_file(&f, |l| l.len()).unwrap(), 1);
        assert_eq!(crate::util::file_stamp(&f), stamp, "no change, no write");
        edit_file(&f, |l| l.clear()).unwrap();
        assert_eq!(crate::util::read_json(&f), json!({ "list": [refused] }));

        // An entry with no id gets one, and keeps it.
        std::fs::write(&f, json!({ "list": [{ "cwd": "/x", "harness": "pi", "prompt": "p", "repeat": "hours", "every": 2 }] }).to_string()).unwrap();
        let id = edit_file(&f, |l| l[0].id.clone()).unwrap();
        std::thread::sleep(std::time::Duration::from_millis(3));
        assert_eq!(edit_file(&f, |l| l[0].id.clone()).unwrap(), id);
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn dates_parse_as_javascript_does() {
        assert_eq!(parse_date("1970-01-02"), Some(86_400_000));
        assert_eq!(parse_date("1970-01-01T00:00Z"), Some(0));
        assert_eq!(parse_date("1970-01-01T01:00+01:00"), Some(0));
        assert_eq!(parse_date("nope"), None);
    }
}
