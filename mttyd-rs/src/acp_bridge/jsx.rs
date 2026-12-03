//! Small helpers that give Rust the exact behavior of the JavaScript the bridge was written in: truthiness, `String(v)`,
//! `encodeURI`, `Date.parse`, shell word splitting, a base64 encoder. Pure, no I/O except `resolve` (none) and the clock.

use serde_json::Value;
use std::path::{Component, Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

/// JavaScript truthiness of a JSON value (`undefined` is `Null` here).
pub fn truthy(v: &Value) -> bool {
    match v {
        Value::Null => false,
        Value::Bool(b) => *b,
        Value::Number(n) => n.as_f64().map(|f| f != 0.0 && !f.is_nan()).unwrap_or(true),
        Value::String(s) => !s.is_empty(),
        _ => true,
    }
}

/// `a || b`.
pub fn or<'a>(a: &'a Value, b: &'a Value) -> &'a Value {
    if truthy(a) { a } else { b }
}

/// A number the way JavaScript writes it: an integer has no ".0".
pub fn fmt_num(f: f64) -> String {
    if f.is_finite() && f.fract() == 0.0 && f.abs() < 1e15 { format!("{}", f as i64) } else { format!("{f}") }
}

/// `String(v)`.
pub fn jstr(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.as_f64().map(fmt_num).unwrap_or_else(|| n.to_string()),
        Value::Bool(b) => b.to_string(),
        Value::Null => "null".into(),
        Value::Array(a) => a.iter().map(|x| if x.is_null() { String::new() } else { jstr(x) }).collect::<Vec<_>>().join(","),
        Value::Object(_) => "[object Object]".into(),
    }
}

/// `String(v ?? '')`.
pub fn jstr0(v: &Value) -> String {
    if v.is_null() { String::new() } else { jstr(v) }
}

/// `Number(v)` of a JSON value; NaN where JavaScript gives NaN.
pub fn jnum(v: &Value) -> f64 {
    match v {
        Value::Number(n) => n.as_f64().unwrap_or(f64::NAN),
        Value::String(s) => {
            let t = s.trim();
            if t.is_empty() { 0.0 } else { t.parse::<f64>().unwrap_or(f64::NAN) }
        }
        Value::Bool(b) => f64::from(*b),
        Value::Null => 0.0,
        _ => f64::NAN,
    }
}

/// `Number(v) || 0`.
pub fn jnum0(v: &Value) -> f64 {
    let n = jnum(v);
    if n.is_nan() { 0.0 } else { n }
}

/// The length of a string in UTF-16 units, as JavaScript counts it.
pub fn utf16_len(s: &str) -> usize {
    s.chars().map(char::len_utf16).sum()
}

const UNRESERVED: &str = "-_.!~*'()";
const RESERVED: &str = ";/?:@&=+$,#";

/// `encodeURI`.
pub fn encode_uri(s: &str) -> String {
    let mut out = String::new();
    for c in s.chars() {
        if c.is_ascii_alphanumeric() || UNRESERVED.contains(c) || RESERVED.contains(c) {
            out.push(c);
        } else {
            let mut b = [0u8; 4];
            for byte in c.encode_utf8(&mut b).bytes() {
                out.push_str(&format!("%{byte:02X}"));
            }
        }
    }
    out
}

fn decode(s: &str, keep_reserved: bool) -> String {
    let b = s.as_bytes();
    let mut out: Vec<u8> = Vec::new();
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Some(v) = std::str::from_utf8(&b[i + 1..i + 3]).ok().and_then(|h| u8::from_str_radix(h, 16).ok()) {
                // decodeURI leaves an escaped reserved character escaped.
                if keep_reserved && v < 128 && RESERVED.contains(v as char) {
                    out.extend_from_slice(&b[i..i + 3]);
                } else {
                    out.push(v);
                }
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// `decodeURI`.
pub fn decode_uri(s: &str) -> String {
    decode(s, true)
}

/// `decodeURIComponent`.
pub fn decode_uri_component(s: &str) -> String {
    decode(s, false)
}

/// Milliseconds since 1970.
pub fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

/// Days since 1970 of a civil date (proleptic Gregorian).
fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146097 + doe - 719468
}

fn civil_from_days(z: i64) -> (i64, i64, i64) {
    let z = z + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// `new Date().toISOString()`.
pub fn iso_now() -> String {
    let ms = now_ms();
    let (days, rem) = (ms.div_euclid(86_400_000), ms.rem_euclid(86_400_000));
    let (y, m, d) = civil_from_days(days);
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}.{:03}Z", rem / 3_600_000, rem / 60_000 % 60, rem / 1000 % 60, rem % 1000)
}

/// `Date.parse` of an ISO 8601 text (`2026-11-20T20:53:16Z`, with fraction or offset); None when it does not parse.
pub fn parse_date(s: &str) -> Option<i64> {
    let b = s.trim().as_bytes();
    let num = |from: usize, len: usize| -> Option<i64> {
        let part = b.get(from..from + len)?;
        if !part.iter().all(u8::is_ascii_digit) { return None; }
        std::str::from_utf8(part).ok()?.parse().ok()
    };
    let (y, mo, d) = (num(0, 4)?, num(5, 2)?, num(8, 2)?);
    if b.get(4) != Some(&b'-') || b.get(7) != Some(&b'-') { return None; }
    let mut ms = days_from_civil(y, mo, d) * 86_400_000;
    let mut i = 10;
    if b.len() > 10 {
        if b[10] != b'T' && b[10] != b' ' { return None; }
        let (h, mi) = (num(11, 2)?, num(14, 2)?);
        ms += h * 3_600_000 + mi * 60_000;
        i = 16;
        if b.get(i) == Some(&b':') {
            ms += num(i + 1, 2)? * 1000;
            i += 3;
            if b.get(i) == Some(&b'.') {
                let digits: String = b[i + 1..].iter().take_while(|c| c.is_ascii_digit()).map(|c| *c as char).collect();
                let frac = format!("{digits:0<3}");
                ms += frac[..3].parse::<i64>().ok()?;
                i += 1 + digits.len();
            }
        }
        match b.get(i) {
            None | Some(b'Z') => {}
            Some(&sign @ (b'+' | b'-')) => {
                let (oh, om) = (num(i + 1, 2)?, num(i + 4, 2).or_else(|| num(i + 3, 2))?);
                let off = (oh * 60 + om) * 60_000;
                ms -= if sign == b'+' { off } else { -off };
            }
            _ => return None,
        }
    }
    Some(ms)
}

/// A random version 4 UUID.
pub fn uuid4() -> String {
    let b: [u8; 16] = rand::random();
    let h: Vec<String> = b.iter().map(|x| format!("{x:02x}")).collect();
    let (a, b2, c, d, e) = (h[0..4].concat(), h[4..6].concat(), h[6..8].concat(), h[8..10].concat(), h[10..16].concat());
    format!("{a}-{b2}-4{}-{:x}{}-{e}", &c[1..], 8 + (b[8] & 3), &d[1..])
}

/// A word list split as a POSIX shell splits it, with no expansion. Err on an open quote.
pub fn shell_words(line: &str) -> Result<Vec<String>, String> {
    let (mut words, mut cur, mut has, mut q) = (Vec::new(), String::new(), false, None::<char>);
    let c: Vec<char> = line.chars().collect();
    let mut i = 0;
    while i < c.len() {
        let ch = c[i];
        match q {
            Some('\'') => {
                if ch == '\'' { q = None } else { cur.push(ch) }
            }
            Some(_) => {
                if ch == '"' {
                    q = None;
                } else if ch == '\\' && i + 1 < c.len() && "\"\\$`".contains(c[i + 1]) {
                    i += 1;
                    cur.push(c[i]);
                } else {
                    cur.push(ch);
                }
            }
            None => {
                if ch == '\'' || ch == '"' {
                    q = Some(ch);
                    has = true;
                } else if ch == '\\' && i + 1 < c.len() {
                    i += 1;
                    cur.push(c[i]);
                    has = true;
                } else if ch.is_whitespace() {
                    if has || !cur.is_empty() { words.push(std::mem::take(&mut cur)); }
                    has = false;
                } else {
                    cur.push(ch);
                }
            }
        }
        i += 1;
    }
    if let Some(q) = q { return Err(format!("open {q} quote in: {line}")); }
    if has || !cur.is_empty() { words.push(cur); }
    Ok(words)
}

/// The KEY=VALUE pairs of a shell env file, in file order.
pub fn env_file(text: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for raw in text.split('\n') {
        let t = raw.trim_start();
        let t = t.strip_prefix("export").filter(|r| r.starts_with(char::is_whitespace)).map(str::trim_start).unwrap_or(t);
        let Some((k, v)) = t.split_once('=') else { continue };
        let mut cs = k.chars();
        if !cs.next().is_some_and(|c| c.is_ascii_alphabetic() || c == '_') || !cs.all(|c| c.is_ascii_alphanumeric() || c == '_') { continue; }
        let mut v = v.trim();
        if v.len() >= 2 && ((v.starts_with('"') && v.ends_with('"')) || (v.starts_with('\'') && v.ends_with('\''))) { v = &v[1..v.len() - 1]; }
        out.push((k.to_string(), v.to_string()));
    }
    out
}

const MAX_FIELD: usize = 4000;

/// `s` cut to 4000 characters, with an ellipsis line when it was longer.
pub fn cut(s: &str) -> String {
    if utf16_len(s) <= MAX_FIELD { return s.to_string(); }
    let mut units = 0;
    let mut out = String::new();
    for c in s.chars() {
        units += c.len_utf16();
        if units > MAX_FIELD { break; }
        out.push(c);
    }
    out.push_str("\n…");
    out
}

/// Standard base64 with padding.
pub fn base64(data: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(data.len().div_ceil(3) * 4);
    for ch in data.chunks(3) {
        let n = (u32::from(ch[0]) << 16) | (u32::from(*ch.get(1).unwrap_or(&0)) << 8) | u32::from(*ch.get(2).unwrap_or(&0));
        out.push(T[(n >> 18) as usize & 63] as char);
        out.push(T[(n >> 12) as usize & 63] as char);
        out.push(if ch.len() > 1 { T[(n >> 6) as usize & 63] as char } else { '=' });
        out.push(if ch.len() > 2 { T[n as usize & 63] as char } else { '=' });
    }
    out
}

/// `path.resolve(base, p)`: an absolute path from `p`, with `.` and `..` folded.
pub fn resolve(base: &Path, p: &str) -> PathBuf {
    let joined = if p.starts_with('/') { PathBuf::from(p) } else { base.join(p) };
    let mut out = PathBuf::from("/");
    for c in joined.components() {
        match c {
            Component::ParentDir => { out.pop(); }
            Component::Normal(n) => out.push(n),
            _ => {}
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn js_like_helpers() {
        assert_eq!(encode_uri("/a b/é.png"), "/a%20b/%C3%A9.png");
        assert_eq!(decode_uri("/a%20b%2Fc"), "/a b%2Fc");
        assert_eq!(decode_uri_component("/a%20b.png"), "/a b.png");
        assert_eq!(parse_date("2026-12-02T14:00:00.000Z"), Some(1_796_220_000_000));
        assert_eq!(parse_date("2026-11-20T21:53:16+01:00"), parse_date("2026-11-20T20:53:16Z"));
        assert_eq!(parse_date("nope"), None);
        assert_eq!(fmt_num(3.0), "3");
        assert_eq!(base64(b"hello"), "aGVsbG8=");
        assert_eq!(shell_words("a 'b c' d\\ e \"f\\\"g\"").unwrap(), ["a", "b c", "d e", "f\"g"]);
        assert!(shell_words("'open").is_err());
        assert_eq!(resolve(Path::new("/w"), "../x/./y"), PathBuf::from("/x/y"));
        assert_eq!(iso_now().len(), 24);
        assert_eq!(uuid4().len(), 36);
    }
}
