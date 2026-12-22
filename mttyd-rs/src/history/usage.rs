//! A number for the usage messages. The usage of a chat itself is built in `chat/usage.rs`.

use serde_json::{Value, json};

/// A number as JSON the way JavaScript prints it: an integer value has no fraction.
pub fn num(x: f64) -> Value {
    if x.is_finite() && x.fract() == 0.0 && x.abs() < 9e15 { json!(x as i64) } else { json!(x) }
}
