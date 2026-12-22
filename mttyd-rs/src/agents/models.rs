//! The model lists of the agents as the app shows them: the pure parts (port of models.js) and the names of models.

use regex::Regex;
use serde_json::{Value, json};
use std::sync::LazyLock;

/// One row of the table of `pi --list-models`.
#[derive(Debug, PartialEq)]
pub struct PiModel {
    pub provider: String,
    pub model: String,
    pub context: String,
}

/// The table of `pi --list-models`: a header line, then provider, model, context and more, split by spaces.
pub fn parse_pi_model_table(text: &str) -> Vec<PiModel> {
    let rows: Vec<Vec<&str>> = text.split('\n').map(|l| l.split_whitespace().collect::<Vec<_>>()).filter(|r| r.len() >= 3).collect();
    let Some(start) = rows.iter().position(|r| r[0] == "provider" && r[1] == "model") else { return vec![] };
    rows[start + 1..].iter().map(|r| PiModel { provider: r[0].into(), model: r[1].into(), context: r[2].into() }).collect()
}

static WIDE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\[1m\]$").unwrap());
static DATED: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"-[0-9]{8}$").unwrap());
static CLAUDE_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(claude-)?(opus|sonnet|haiku|fable)\b").unwrap());
static VER2: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"-([0-9]+)[-.]([0-9]+)$").unwrap());
static VER1: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"-([0-9]+)$").unwrap());

fn upper_first(s: &str) -> String {
    let mut c = s.chars();
    match c.next() {
        Some(f) => f.to_uppercase().collect::<String>() + c.as_str(),
        None => String::new(),
    }
}

/// The model list of an ACP agent names a model "Provider · id" (Hermes). For the app: the id as people say it
/// ("Fable 5.2"), the provider as the group, and "1M context" for a [1m] id. Other names stay as they are, in the group [agent].
pub fn acp_model_label(name: &str, agent: &str) -> Value {
    let (group, raw) = match name.split_once(" · ") {
        Some((g, r)) => (g.to_string(), r.split(" · ").next().unwrap_or(r).to_string()),
        None => (agent.to_string(), name.to_string()),
    };
    let wide = WIDE.is_match(&raw);
    let id = DATED.replace(&WIDE.replace(&raw, ""), "").into_owned();
    let pretty = if !CLAUDE_ID.is_match(&id) {
        id
    } else {
        let a = id.strip_prefix("claude-").unwrap_or(&id).to_string();
        let a = VER2.replace(&a, " $1.$2").into_owned();
        let a = VER1.replace(&a, " $1").into_owned();
        upper_first(&a)
    };
    json!({ "name": pretty, "group": group, "note": if wide { "1M context" } else { "" } })
}

static CLAUDE_SUB: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^claude-subscription[0-9A-Za-z_-]*:").unwrap());
static PROVIDER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9A-Za-z_.-]+/").unwrap());
static BRACKET: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\[.*\]$").unwrap());
static MAKER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(Claude|Gemini) (\S)").unwrap());
static TIERED: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^gemini-([0-9]+(?:\.[0-9]+)?)-([a-z]+)-tiered(?:-[a-z]+)?$").unwrap());
static GEMINI: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^gemini-(.+)$").unwrap());
static CLAUDE_START: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^claude-|^(opus|sonnet|haiku|fable)\b").unwrap());
static CLAUDE_VER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"-([0-9]+)-([0-9]+)(?:-[0-9]{8})?(?:-(low|medium|high|xhigh))?$").unwrap());

/// "claude-opus-4-1-20250805" shows as "Opus 4.1" (usage.js prettyModel). A "provider/model" id shows the model only; a
/// display name drops its maker prefix. Only a Claude id gets a made name; another id keeps its spelling.
pub fn pretty_model(id: &str) -> String {
    let bare = CLAUDE_SUB.replace(id, "claude-").into_owned();
    let bare = PROVIDER.replace(&bare, "").into_owned();
    let bare = BRACKET.replace(&bare, "").into_owned();
    let bare = MAKER.replace(&bare, "$2").into_owned();
    if let Some(c) = TIERED.captures(&bare) {
        return format!("{} {}", upper_first(&c[2]), &c[1]);
    }
    // Any other Gemini id: its words, the version kept where it stands ("gemini-helium-high" shows "Helium High", "gemini-4-neon-low" "4 Neon Low").
    if let Some(c) = GEMINI.captures(&bare) {
        return c[1].split('-').map(upper_first).collect::<Vec<_>>().join(" ");
    }
    if !CLAUDE_START.is_match(&bare) {
        return bare;
    }
    let a = bare.strip_prefix("claude-").unwrap_or(&bare).to_string();
    let a = CLAUDE_VER.replace(&a, |c: &regex::Captures| format!(" {}.{}{}", &c[1], &c[2], c.get(3).map(|e| format!(" {}", upper_first(e.as_str()))).unwrap_or_default()));
    upper_first(&a)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_pi_model_table_reads_the_model_table_of_pi() {
        let out = "provider   model        context  max-out\nzen        glm-5        128K     16K\nopencode   big-pickle   200K     32K\n";
        assert_eq!(
            parse_pi_model_table(out),
            vec![
                PiModel { provider: "zen".into(), model: "glm-5".into(), context: "128K".into() },
                PiModel { provider: "opencode".into(), model: "big-pickle".into(), context: "200K".into() },
            ]
        );
        assert!(parse_pi_model_table("error: no models").is_empty());
    }

    #[test]
    fn acp_model_label_turns_hermes_model_names_into_names_people_use() {
        let l = |n: &str, a: &str| acp_model_label(n, a);
        assert_eq!(l("Anthropic · claude-fable-5-2", "Hermes"), json!({ "name": "Fable 5.2", "group": "Anthropic", "note": "" }));
        assert_eq!(l("Anthropic · claude-fable-5.1", "Hermes"), json!({ "name": "Fable 5.1", "group": "Anthropic", "note": "" }));
        assert_eq!(l("Anthropic · claude-opus-5", "Hermes"), json!({ "name": "Opus 5", "group": "Anthropic", "note": "" }));
        assert_eq!(l("Sub · claude-sonnet-5-5[1m]", "Hermes"), json!({ "name": "Sonnet 5.5", "group": "Sub", "note": "1M context" }));
        assert_eq!(l("Sub · claude-haiku-4-5-20251001", "Hermes"), json!({ "name": "Haiku 4.5", "group": "Sub", "note": "" }));
        assert_eq!(l("Sub · haiku", "Hermes"), json!({ "name": "Haiku", "group": "Sub", "note": "" }));
        assert_eq!(l("Gemini 3 Pro (High)", "Antigravity"), json!({ "name": "Gemini 3 Pro (High)", "group": "Antigravity", "note": "" }));
    }

    #[test]
    fn pretty_model_names_claude_ids_only() {
        assert_eq!(pretty_model("claude-opus-4-1-20250805"), "Opus 4.1");
        assert_eq!(pretty_model("claude-subscription-directsdk-experimental:haiku"), "Haiku");
        assert_eq!(pretty_model("Claude Haiku 5.5"), "Haiku 5.5");
        assert_eq!(pretty_model("qwen3.8-max"), "qwen3.8-max");
        assert_eq!(pretty_model("opencode/minimax-m3"), "minimax-m3");
        assert_eq!(pretty_model("gemini-4-hydrogen-tiered-high"), "Hydrogen 4");
        assert_eq!(pretty_model("qwen3:8b"), "qwen3:8b");
        assert_eq!(pretty_model("gpt-5"), "gpt-5");
        assert_eq!(pretty_model("Gemini Flash"), "Flash");
        assert_eq!(pretty_model("claude-sonnet-5-5[1m]"), "Sonnet 5.5");
        assert_eq!(pretty_model("anthropic/claude-sonnet-5-5"), "Sonnet 5.5");
        assert_eq!(pretty_model("custom:DeepSeek-V4.1-Flash"), "custom:DeepSeek-V4.1-Flash");
        assert_eq!(pretty_model("opus"), "Opus");
        assert_eq!(pretty_model("amd-tokenlab/DeepSeek-V4.1-Flash"), "DeepSeek-V4.1-Flash");
        assert_eq!(pretty_model("claude-opus-5-5"), "Opus 5.5");
        assert_eq!(pretty_model("claude-opus-5-5-high"), "Opus 5.5 High");
        assert_eq!(pretty_model("claude-sonnet-5-5-low"), "Sonnet 5.5 Low");
        assert_eq!(pretty_model("gemini-helium-xhigh"), "Helium Xhigh");
        assert_eq!(pretty_model("gemini-4-neon-high"), "4 Neon High");
        assert_eq!(pretty_model("gemini-4-carbon-medium"), "4 Carbon Medium");
        assert_eq!(pretty_model("gemini-pro-orchestrator-neon"), "Pro Orchestrator Neon");
        assert_eq!(pretty_model("gemini-2.5-pro"), "2.5 Pro");
        assert_eq!(pretty_model("Gemini Helium (High)"), "Helium (High)");
    }
}
