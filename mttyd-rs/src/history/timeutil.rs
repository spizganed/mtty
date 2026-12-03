//! Time helpers with the rules of JavaScript: `Date.parse` and the local day and hour.

use chrono::{DateTime, Local, NaiveDate, NaiveDateTime, TimeZone, Timelike};

/// Epoch milliseconds of a time text (ISO 8601, with a `T` or a space, with or without a zone), or None.
/// A date with no time counts as UTC, a time with no zone as local time: as `Date.parse` does.
pub fn parse_ts(t: &str) -> Option<i64> {
    let t = t.trim();
    if t.is_empty() {
        return None;
    }
    if let Ok(d) = DateTime::parse_from_rfc3339(t) {
        return Some(d.timestamp_millis());
    }
    let spaced = t.replacen(' ', "T", 1);
    if let Ok(d) = DateTime::parse_from_rfc3339(&spaced) {
        return Some(d.timestamp_millis());
    }
    // A zone as +0100 (no colon).
    if let Ok(d) = DateTime::parse_from_str(&spaced, "%Y-%m-%dT%H:%M:%S%.f%z") {
        return Some(d.timestamp_millis());
    }
    if let Ok(n) = NaiveDateTime::parse_from_str(&spaced, "%Y-%m-%dT%H:%M:%S%.f") {
        return Local.from_local_datetime(&n).earliest().map(|d| d.timestamp_millis());
    }
    if let Ok(n) = NaiveDateTime::parse_from_str(&spaced, "%Y-%m-%dT%H:%M") {
        return Local.from_local_datetime(&n).earliest().map(|d| d.timestamp_millis());
    }
    NaiveDate::parse_from_str(t, "%Y-%m-%d").ok().and_then(|d| d.and_hms_opt(0, 0, 0)).map(|n| n.and_utc().timestamp_millis())
}

/// Milliseconds since 1970 as a signed number.
pub fn now_ms_i64() -> i64 {
    crate::util::now_ms() as i64
}

/// The local date (YYYY-MM-DD) of a time in ms.
pub fn day_of(ms: i64) -> String {
    Local.timestamp_millis_opt(ms).earliest().map(|d| d.format("%Y-%m-%d").to_string()).unwrap_or_default()
}

/// The local hour (0 to 23) of a time in ms.
pub fn hour_of(ms: i64) -> i64 {
    Local.timestamp_millis_opt(ms).earliest().map(|d| d.hour() as i64).unwrap_or(0)
}

/// Noon of a local date, in ms (the base of the day walk of `last_days`).
pub fn noon_of(day: &str) -> Option<i64> {
    let d = NaiveDate::parse_from_str(day, "%Y-%m-%d").ok()?.and_hms_opt(12, 0, 0)?;
    Local.from_local_datetime(&d).earliest().map(|d| d.timestamp_millis())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_the_forms_of_the_agents() {
        assert_eq!(parse_ts("2026-11-20T20:50:34Z"), Some(1795207834000));
        assert_eq!(parse_ts("2026-11-20 21:50:34+01:00"), Some(1795207834000));
        assert_eq!(parse_ts("2026-11-20T03:51:01.227Z"), Some(1795146661227));
        assert_eq!(parse_ts("2026-11-20"), Some(1795132800000));
        assert_eq!(parse_ts("nope"), None);
        assert_eq!(parse_ts(""), None);
    }
}
