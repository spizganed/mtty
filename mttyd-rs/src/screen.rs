//! The screen of a session as data: the styled lines of the PTY host (SGR escapes only) turned into rows of styled runs,
//! and the commands of a shell from its command log and the OSC 133 marks of the host.

use crate::Hub;
use anyhow::Result;
use serde_json::{Map, Value, json};
use std::sync::Arc;

/// The longest output of one command that `shell-commands` sends.
const MAX_OUTPUT: usize = 64 * 1024;

type Style = Map<String, Value>;

fn hex(r: i64, g: i64, b: i64) -> String {
    format!("#{:02x}{:02x}{:02x}", r.clamp(0, 255), g.clamp(0, 255), b.clamp(0, 255))
}

#[derive(Copy, Clone, PartialEq, Eq, Default)]
enum Color {
    #[default]
    None,
    Indexed(i64),
    Rgb(u8, u8, u8),
}

impl Color {
    fn to_value(self) -> Option<Value> {
        match self {
            Color::None => None,
            Color::Indexed(n) => Some(json!(n)),
            Color::Rgb(r, g, b) => Some(Value::String(format!("#{r:02x}{g:02x}{b:02x}"))),
        }
    }
}

const FLAG_BOLD: u8 = 1 << 0;
const FLAG_DIM: u8 = 1 << 1;
const FLAG_ITALIC: u8 = 1 << 2;
const FLAG_BLINK: u8 = 1 << 3;
const FLAG_INVERSE: u8 = 1 << 4;
const FLAG_HIDDEN: u8 = 1 << 5;
const FLAG_STRIKE: u8 = 1 << 6;
const FLAG_OVERLINE: u8 = 1 << 7;

#[derive(Copy, Clone, PartialEq, Eq, Default)]
struct FastStyle<'a> {
    flags: u8,
    underline: u8,
    fg: Color,
    bg: Color,
    underline_color: Color,
    link: Option<&'a str>,
}

impl<'a> FastStyle<'a> {
    fn clear(&mut self) {
        self.flags = 0;
        self.underline = 0;
        self.fg = Color::None;
        self.bg = Color::None;
        self.underline_color = Color::None;
        self.link = None;
    }

    fn apply_params(&mut self, params: &[&str]) {
        let fallback = ["0"];
        let list = if params.is_empty() { &fallback[..] } else { params };
        let num = |x: &str| x.parse::<i64>().unwrap_or(-1);
        let mut i = 0;
        while i < list.len() {
            let mut sub = [-1i64; 6];
            let mut sub_len = 0usize;
            for part in list[i].split(':') {
                if sub_len < sub.len() {
                    sub[sub_len] = if part.is_empty() { -1 } else { num(part) };
                }
                sub_len += 1;
            }
            let code = sub[0].max(0);
            let color = |i: &mut usize| -> Option<Color> {
                if sub_len > 1 {
                    return match sub[1] {
                        5 if sub_len >= 3 => Some(Color::Indexed(sub[2])),
                        2 if sub_len >= 6 => Some(Color::Rgb(sub[3].clamp(0, 255) as u8, sub[4].clamp(0, 255) as u8, sub[5].clamp(0, 255) as u8)),
                        2 if sub_len >= 5 => Some(Color::Rgb(sub[2].clamp(0, 255) as u8, sub[3].clamp(0, 255) as u8, sub[4].clamp(0, 255) as u8)),
                        _ => None,
                    };
                }
                let at = |k: usize| list.get(*i + k).map(|x| num(x)).unwrap_or(-1);
                match at(1) {
                    5 => {
                        let n = at(2);
                        *i += 2;
                        Some(Color::Indexed(n))
                    }
                    2 => {
                        let c = Color::Rgb(at(2).clamp(0, 255) as u8, at(3).clamp(0, 255) as u8, at(4).clamp(0, 255) as u8);
                        *i += 4;
                        Some(c)
                    }
                    _ => None,
                }
            };
            match code {
                0 => self.clear(),
                1 => self.flags |= FLAG_BOLD,
                2 => self.flags |= FLAG_DIM,
                3 => self.flags |= FLAG_ITALIC,
                4 => {
                    let kind = if sub_len > 1 { sub[1] } else { 1 };
                    if kind == 0 {
                        self.underline = 0;
                    } else if (1..=5).contains(&kind) {
                        self.underline = kind as u8;
                    } else {
                        self.underline = 1;
                    }
                }
                5 | 6 => self.flags |= FLAG_BLINK,
                7 => self.flags |= FLAG_INVERSE,
                8 => self.flags |= FLAG_HIDDEN,
                9 => self.flags |= FLAG_STRIKE,
                21 => self.underline = 2,
                22 => self.flags &= !(FLAG_BOLD | FLAG_DIM),
                23 => self.flags &= !FLAG_ITALIC,
                24 => self.underline = 0,
                25 => self.flags &= !FLAG_BLINK,
                27 => self.flags &= !FLAG_INVERSE,
                28 => self.flags &= !FLAG_HIDDEN,
                29 => self.flags &= !FLAG_STRIKE,
                30..=37 => self.fg = Color::Indexed(code - 30),
                38 => {
                    if let Some(c) = color(&mut i) {
                        self.fg = c;
                    }
                }
                39 => self.fg = Color::None,
                40..=47 => self.bg = Color::Indexed(code - 40),
                48 => {
                    if let Some(c) = color(&mut i) {
                        self.bg = c;
                    }
                }
                49 => self.bg = Color::None,
                53 => self.flags |= FLAG_OVERLINE,
                55 => self.flags &= !FLAG_OVERLINE,
                58 => {
                    if let Some(c) = color(&mut i) {
                        self.underline_color = c;
                    }
                }
                59 => self.underline_color = Color::None,
                90..=97 => self.fg = Color::Indexed(code - 90 + 8),
                100..=107 => self.bg = Color::Indexed(code - 100 + 8),
                _ => {}
            }
            i += 1;
        }
    }

    fn apply_sgr_str(&mut self, body: &str) {
        if body.is_empty() {
            self.clear();
            return;
        }
        // Fast stack buffer for up to 16 semicolon-separated params (covers 99.9% of SGR codes).
        let mut stack = [""; 16];
        let mut count = 0usize;
        let mut overflow: Option<Vec<&str>> = None;
        for p in body.split(';') {
            if let Some(v) = overflow.as_mut() {
                v.push(p);
            } else if count < stack.len() {
                stack[count] = p;
                count += 1;
            } else {
                let mut v = Vec::with_capacity(32);
                v.extend_from_slice(&stack);
                v.push(p);
                overflow = Some(v);
            }
        }
        match overflow {
            Some(v) => self.apply_params(&v),
            None => self.apply_params(&stack[..count]),
        }
    }

    fn to_run_value(self, text: String) -> Value {
        let mut o = Map::new();
        o.insert("text".into(), Value::String(text));
        if self.flags & FLAG_BOLD != 0 { o.insert("bold".into(), Value::Bool(true)); }
        if self.flags & FLAG_DIM != 0 { o.insert("dim".into(), Value::Bool(true)); }
        if self.flags & FLAG_ITALIC != 0 { o.insert("italic".into(), Value::Bool(true)); }
        if self.underline != 0 {
            const NAMES: [&str; 6] = ["", "single", "double", "curly", "dotted", "dashed"];
            o.insert("underline".into(), Value::String(NAMES.get(self.underline as usize).copied().unwrap_or("single").into()));
        }
        if self.flags & FLAG_BLINK != 0 { o.insert("blink".into(), Value::Bool(true)); }
        if self.flags & FLAG_INVERSE != 0 { o.insert("inverse".into(), Value::Bool(true)); }
        if self.flags & FLAG_HIDDEN != 0 { o.insert("hidden".into(), Value::Bool(true)); }
        if self.flags & FLAG_STRIKE != 0 { o.insert("strike".into(), Value::Bool(true)); }
        if let Some(c) = self.fg.to_value() { o.insert("fg".into(), c); }
        if let Some(c) = self.bg.to_value() { o.insert("bg".into(), c); }
        if self.flags & FLAG_OVERLINE != 0 { o.insert("overline".into(), Value::Bool(true)); }
        if let Some(c) = self.underline_color.to_value() { o.insert("underlineColor".into(), c); }
        if let Some(url) = self.link { o.insert("link".into(), Value::String(url.into())); }
        Value::Object(o)
    }
}

/// Applies the SGR parameters to a style. The parameters keep ':' inside one parameter ("38:2::255:0:0", "4:3").
pub fn apply_sgr(style: &Style, params: &[&str]) -> Style {
    let mut s = style.clone();
    let list: Vec<&str> = if params.is_empty() { vec!["0"] } else { params.to_vec() };
    let num = |x: &str| x.parse::<i64>().unwrap_or(-1);
    let mut i = 0;
    while i < list.len() {
        let sub: Vec<i64> = list[i].split(':').map(|x| if x.is_empty() { -1 } else { num(x) }).collect();
        let code = sub[0].max(0);
        // An extended color: 38/48/58 with ';5;n', ';2;r;g;b', ':5:n', ':2:r:g:b' or ':2:cs:r:g:b'.
        let color = |i: &mut usize| -> Option<Value> {
            if sub.len() > 1 {
                return match sub[1] {
                    5 => sub.get(2).map(|n| json!(n)),
                    2 if sub.len() >= 6 => Some(json!(hex(sub[3], sub[4], sub[5]))),
                    2 if sub.len() >= 5 => Some(json!(hex(sub[2], sub[3], sub[4]))),
                    _ => None,
                };
            }
            let at = |k: usize| list.get(*i + k).map(|x| num(x)).unwrap_or(-1);
            match at(1) {
                5 => {
                    let n = at(2);
                    *i += 2;
                    Some(json!(n))
                }
                2 => {
                    let c = hex(at(2), at(3), at(4));
                    *i += 4;
                    Some(json!(c))
                }
                _ => None,
            }
        };
        let set = |s: &mut Style, k: &str, v: Value| {
            s.insert(k.into(), v);
        };
        match code {
            0 => s.clear(),
            1 => set(&mut s, "bold", json!(true)),
            2 => set(&mut s, "dim", json!(true)),
            3 => set(&mut s, "italic", json!(true)),
            4 => {
                let kind = if sub.len() > 1 { sub[1] } else { 1 };
                let names = ["", "single", "double", "curly", "dotted", "dashed"];
                if kind == 0 {
                    s.remove("underline");
                } else {
                    set(&mut s, "underline", json!(names.get(kind as usize).filter(|n| !n.is_empty()).copied().unwrap_or("single")));
                }
            }
            5 | 6 => set(&mut s, "blink", json!(true)),
            7 => set(&mut s, "inverse", json!(true)),
            8 => set(&mut s, "hidden", json!(true)),
            9 => set(&mut s, "strike", json!(true)),
            21 => set(&mut s, "underline", json!("double")),
            22 => {
                s.remove("bold");
                s.remove("dim");
            }
            23 => drop(s.remove("italic")),
            24 => drop(s.remove("underline")),
            25 => drop(s.remove("blink")),
            27 => drop(s.remove("inverse")),
            28 => drop(s.remove("hidden")),
            29 => drop(s.remove("strike")),
            30..=37 => set(&mut s, "fg", json!(code - 30)),
            38 => {
                if let Some(c) = color(&mut i) {
                    set(&mut s, "fg", c)
                }
            }
            39 => drop(s.remove("fg")),
            40..=47 => set(&mut s, "bg", json!(code - 40)),
            48 => {
                if let Some(c) = color(&mut i) {
                    set(&mut s, "bg", c)
                }
            }
            49 => drop(s.remove("bg")),
            53 => set(&mut s, "overline", json!(true)),
            55 => drop(s.remove("overline")),
            58 => {
                if let Some(c) = color(&mut i) {
                    set(&mut s, "underlineColor", c)
                }
            }
            59 => drop(s.remove("underlineColor")),
            90..=97 => set(&mut s, "fg", json!(code - 90 + 8)),
            100..=107 => set(&mut s, "bg", json!(code - 100 + 8)),
            _ => {}
        }
        i += 1;
    }
    s
}

/// Parses styled text: one row for each line, each row a list of runs `{text, ...style}`. The style holds only what is
/// not default. It carries over from one line to the next. OSC 8 links become a `link` field.
pub fn parse_styled(text: &str) -> Vec<Vec<Value>> {
    fn flush<'a>(buf: &mut String, runs: &mut Vec<(String, FastStyle<'a>)>, style: FastStyle<'a>) {
        if buf.is_empty() {
            return;
        }
        match runs.last_mut() {
            Some(last) if last.1 == style => {
                last.0.push_str(buf);
                buf.clear();
            }
            _ => runs.push((std::mem::take(buf), style)),
        }
    }
    let mut rows = Vec::new();
    let mut style = FastStyle::default();
    let text = text.strip_suffix('\n').unwrap_or(text);
    for line in text.split('\n') {
        let mut runs: Vec<(String, FastStyle)> = Vec::new();
        let mut buf = String::new();
        let bytes = line.as_bytes();
        let mut i = 0;
        while i < bytes.len() {
            if bytes[i] != 0x1b {
                let start = i;
                match bytes[i..].iter().position(|&b| b == 0x1b) {
                    Some(off) => {
                        buf.push_str(&line[start..start + off]);
                        i = start + off;
                    }
                    None => {
                        buf.push_str(&line[start..]);
                        break;
                    }
                }
                continue;
            }
            match bytes.get(i + 1) {
                Some(b'[') => {
                    // CSI: only SGR (final 'm') matters; others are skipped.
                    let mut j = i + 2;
                    while j < bytes.len() && !(0x40..=0x7e).contains(&bytes[j]) {
                        j += 1;
                    }
                    let body = &line[(i + 2).min(bytes.len())..j.min(bytes.len())];
                    match bytes.get(j) {
                        Some(b'm') => {
                            flush(&mut buf, &mut runs, style);
                            style.apply_sgr_str(body);
                        }
                        // Cursor forward: the PTY host writes a gap of empty cells this way, as spaces in the current style.
                        Some(b'C') => {
                            let count = body.parse::<usize>().unwrap_or(1).clamp(1, 1000);
                            buf.reserve(count);
                            for _ in 0..count {
                                buf.push(' ');
                            }
                        }
                        _ => {}
                    }
                    i = (j + 1).min(bytes.len());
                }
                Some(b']') => {
                    // OSC, to BEL or ST. OSC 8 sets or ends a link.
                    let mut j = i + 2;
                    while j < bytes.len() && bytes[j] != 0x07 && !(bytes[j] == 0x1b && bytes.get(j + 1) == Some(&b'\\')) {
                        j += 1;
                    }
                    let body = &line[(i + 2).min(bytes.len())..j.min(bytes.len())];
                    if let Some(rest) = body.strip_prefix("8;") {
                        flush(&mut buf, &mut runs, style);
                        let url = rest.split_once(';').map(|x| x.1).unwrap_or("");
                        style.link = if url.is_empty() { None } else { Some(url) };
                    }
                    i = (if bytes.get(j) == Some(&0x07) { j + 1 } else { j + 2 }).min(bytes.len());
                }
                _ => {
                    // Another escape: ESC, any intermediates (0x20 to 0x2F), the final char.
                    let mut j = i + 1;
                    while j < bytes.len() && (0x20..=0x2f).contains(&bytes[j]) {
                        j += 1;
                    }
                    j = (j + 1).min(bytes.len());
                    while j < bytes.len() && !line.is_char_boundary(j) {
                        j += 1;
                    }
                    i = j;
                }
            }
        }
        flush(&mut buf, &mut runs, style);
        rows.push(runs.into_iter().map(|(t, st)| st.to_run_value(t)).collect());
    }
    rows
}

/// The plain text of a parsed row.
pub fn row_text(row: &[Value]) -> String {
    row.iter().filter_map(|r| r.get("text").and_then(Value::as_str)).collect()
}

/// The `screen` message: size, cursor, title and the styled lines, with up to `history` lines of history.
pub async fn pane_screen(hub: &Arc<Hub>, session: &str, history: i64) -> Result<Value> {
    let n = history.clamp(0, 10000);
    let r = hub.host().await?.request("screen", json!({ "id": session, "from": -n, "styled": true })).await?;
    let lines: Vec<&str> = r.get("lines").and_then(Value::as_array).map(|l| l.iter().filter_map(Value::as_str).collect()).unwrap_or_default();
    let rows = parse_styled(&lines.join("\n"));
    let hist = r.get("history").and_then(Value::as_i64).unwrap_or(0);
    Ok(json!({
        "session": session, "cols": r.get("cols"), "rows": r.get("rows"), "history": n.min(hist), "cursor": r.get("cursor"),
        "alternate": r.get("alternate"), "copyMode": false, "command": "", "title": r.get("title"),
        "lines": rows.iter().map(|row| json!({ "text": row_text(row).trim_end(), "runs": row })).collect::<Vec<_>>(),
    }))
}

/// The first and the last row of the output of a command, from its mark of the host. None: the rows cannot be read now. A row is
/// null when it left the history or lies on the screen that does not show (vim runs); only a command that still runs has no end.
fn output_rows(mark: &Value) -> Option<(i64, i64)> {
    let start = mark["start"].as_i64()?;
    match mark["end"].as_i64() {
        Some(end) => Some((start, end - 1)),
        None => (mark["running"] == json!(true)).then_some((start, 100_000)),
    }
}

/// The commands of a shell session from its command log (mttyd/shell writes it), newest last: cmd, exit, time, seconds,
/// running, and for the last `outputs` commands the output (cut at 64 KB). The OSC 133 marks of the host give the lines.
pub async fn pane_commands(hub: &Arc<Hub>, session: &str, count: i64, outputs: i64) -> Result<Value> {
    let log = std::fs::read_to_string(format!("{}.cmds", hub.cfg.status.join(format!("{session}.shell.json")).display())).unwrap_or_default();
    let mut list: Vec<Map<String, Value>> = Vec::new();
    for line in log.lines() {
        let Ok(Value::Object(e)) = serde_json::from_str::<Value>(line) else { continue };
        if e.contains_key("start") {
            let mut c = Map::new();
            for k in ["cmd", "start", "time"] {
                c.insert(k.into(), e.get(k).cloned().unwrap_or(Value::Null));
            }
            list.push(c);
        } else if e.contains_key("end") {
            if let Some(last) = list.last_mut().filter(|l| !l.contains_key("end")) {
                let secs = e.get("time").and_then(Value::as_f64).unwrap_or(0.0) - last.get("time").and_then(Value::as_f64).unwrap_or(0.0);
                last.insert("end".into(), e.get("end").cloned().unwrap_or(Value::Null));
                last.insert("exit".into(), e.get("exit").cloned().unwrap_or(Value::Null));
                last.insert("seconds".into(), json!(secs));
            }
        }
    }
    let keep = count.clamp(1, 500) as usize;
    let last: Vec<_> = list.split_off(list.len().saturating_sub(keep));
    let c = hub.host().await?;
    let marks = c.request("commands", json!({ "id": session })).await.ok().and_then(|r| r.get("list").and_then(Value::as_array).cloned()).unwrap_or_default();
    let with_output = (outputs.max(0) as usize).min(last.len());
    let mut out = Vec::new();
    for (i, mut e) in last.iter().cloned().enumerate() {
        let running = !e.contains_key("end");
        e.remove("start");
        e.remove("end");
        e.insert("running".into(), json!(running));
        if i >= last.len() - with_output {
            let m = (marks.len() + i).checked_sub(last.len()).and_then(|k| marks.get(k));
            match m.and_then(output_rows) {
                None => drop(e.insert("output".into(), Value::Null)),
                Some((start, to)) => {
                    let r = c.request("screen", json!({ "id": session, "from": start, "to": to, "joined": true })).await?;
                    let text = r.get("lines").and_then(Value::as_array).map(|l| l.iter().filter_map(Value::as_str).collect::<Vec<_>>().join("\n")).unwrap_or_default();
                    let text = text.trim_end();
                    if text.len() > MAX_OUTPUT {
                        let mut cut = text.len() - MAX_OUTPUT;
                        while !text.is_char_boundary(cut) {
                            cut += 1;
                        }
                        e.insert("output".into(), json!(&text[cut..]));
                        e.insert("cut".into(), json!(true));
                    } else {
                        e.insert("output".into(), json!(text));
                    }
                }
            }
        }
        out.push(Value::Object(e));
    }
    Ok(Value::Array(out))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn styles_colors_and_links() {
        let rows = parse_styled("\x1b[1;31mred\x1b[0m plain\n\x1b]8;;https://x.y\x07link\x1b]8;;\x07 \x1b[38;2;255;0;0mrgb\x1b[4:3mcurly");
        assert_eq!(rows[0][0], json!({ "text": "red", "bold": true, "fg": 1 }));
        assert_eq!(rows[0][1], json!({ "text": " plain" }));
        assert_eq!(rows[1][0], json!({ "text": "link", "link": "https://x.y" }));
        assert_eq!(rows[1][2], json!({ "text": "rgb", "fg": "#ff0000" }));
        assert_eq!(rows[1][3], json!({ "text": "curly", "fg": "#ff0000", "underline": "curly" }));
    }

    #[test]
    fn a_mark_with_no_row_gives_no_output() {
        let rows = |start: Value, end: Value, running: bool| output_rows(&json!({ "start": start, "end": end, "running": running, "exit": 0 }));
        assert_eq!(rows(json!(-4), json!(2), false), Some((-4, 1)));
        assert_eq!(rows(json!(-4), Value::Null, true), Some((-4, 100_000)));
        assert_eq!(rows(Value::Null, json!(2), false), None);
        assert_eq!(rows(json!(-4), Value::Null, false), None, "it ended on the other screen");
    }

    #[test]
    fn a_gap_becomes_spaces_and_style_carries_over_lines() {
        let rows = parse_styled("a\x1b[3Cb\x1b[32m\nc");
        assert_eq!(row_text(&rows[0]), "a   b");
        assert_eq!(rows[1][0], json!({ "text": "c", "fg": 2 }));
    }

    #[test]
    fn colon_colors_and_bright() {
        let s = apply_sgr(&Style::new(), &["38:5:200", "101"]);
        assert_eq!(Value::Object(s), json!({ "fg": 200, "bg": 9 }));
    }
}
