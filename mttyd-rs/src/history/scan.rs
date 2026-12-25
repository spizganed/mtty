//! The scan behind `usage-history`: the tokens of each day for each agent. The files of the last 60 days are read once; a file
//! that grew is read from where the last scan stopped (its offset and reader state are kept in the cache file, in the format
//! of the Node mttyd). OpenCode and Hermes keep their numbers in their databases.

use super::db::{oc_session_table, open};
use super::env::{Env, pi_files};
use super::stores::agy_folders;
use super::timeutil::{day_of, hour_of};
use super::usagehistory::{Days, Facets, ReaderState, Rec, UsageReader, add_usage, merge_days};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};

pub const USAGE_DAYS: i64 = 60;
const USAGE_CHUNK: usize = 4 * 1024 * 1024;
const DAY_MS: i64 = 86_400_000;

#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
struct Entry {
    v: i64,
    kind: String,
    offset: u64,
    state: ReaderState,
    days: Days,
    facets: Facets,
}

#[derive(Serialize, Deserialize, Default)]
struct Cache {
    files: BTreeMap<String, Entry>,
}

struct UsageFile {
    file: PathBuf,
    kind: &'static str,
    agent: String,
    size: u64,
}

fn usage_files(env: &Env) -> Vec<UsageFile> {
    let since = super::timeutil::now_ms_i64() - USAGE_DAYS * DAY_MS;
    let mut out = Vec::new();
    let mut add = |file: PathBuf, kind: &'static str, agent: &str| {
        if let Ok(st) = std::fs::metadata(&file) {
            let m = st.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis() as i64).unwrap_or(0);
            if m >= since {
                out.push(UsageFile { file, kind, agent: agent.to_string(), size: st.len() });
            }
        }
    };
    let mut seen: HashSet<PathBuf> = HashSet::new();
    for (dir, harness) in env.claude_configs() {
        let root = dir.join("projects");
        for d in crate::util::safe_list(&root) {
            let Ok(real) = std::fs::canonicalize(root.join(&d)) else { continue };
            if !seen.insert(real.clone()) {
                continue;
            }
            for f in crate::util::safe_list(&real) {
                if f.ends_with(".jsonl") {
                    add(real.join(&f), "claude", &harness);
                } else {
                    for g in crate::util::safe_list(&real.join(&f).join("subagents")) {
                        if g.ends_with(".jsonl") {
                            add(real.join(&f).join("subagents").join(&g), "claude", &harness);
                        }
                    }
                }
            }
        }
    }
    fn walk(d: &Path, depth: usize, files: &mut Vec<PathBuf>) {
        for f in crate::util::safe_list(d) {
            let p = d.join(&f);
            if f.ends_with(".jsonl") {
                files.push(p);
            } else if depth < 3 {
                walk(&p, depth + 1, files);
            }
        }
    }
    let mut codex = Vec::new();
    walk(&env.home.join(".codex/sessions"), 0, &mut codex);
    for f in codex {
        add(f, "codex", "codex");
    }
    // The live copy of a chat and the kept one have the same name: the newest counts, once.
    let mut pi: std::collections::HashMap<std::ffi::OsString, (Option<std::time::SystemTime>, PathBuf, &str)> = Default::default();
    for (dir, agent) in env.pi_dirs() {
        for f in pi_files(&dir) {
            let at = f.metadata().and_then(|m| m.modified()).ok();
            let Some(name) = f.file_name().map(|n| n.to_os_string()) else { continue };
            if pi.get(&name).is_none_or(|o| at > o.0) {
                pi.insert(name, (at, f, agent));
            }
        }
    }
    for (_, f, agent) in pi.into_values() {
        add(f, "pi", agent);
    }
    // Antigravity: one transcript for each conversation; its folder comes from conversation_summaries.db.
    let brain = env.agy_brain();
    for id in crate::util::safe_list(&brain) {
        add(brain.join(&id).join(".system_generated/logs/transcript.jsonl"), "agy", "antigravity");
    }
    out
}

/// Reads the new whole lines of a file from the offset of its entry on.
fn read_new(entry: &mut Entry, f: &UsageFile, agent: &str) -> std::io::Result<()> {
    let mut fh = std::fs::File::open(&f.file)?;
    while entry.offset < f.size {
        let len = USAGE_CHUNK.min((f.size - entry.offset) as usize);
        fh.seek(SeekFrom::Start(entry.offset))?;
        let mut buf = vec![0u8; len];
        let n = fh.read(&mut buf)?;
        if n == 0 {
            break;
        }
        buf.truncate(n);
        let Some(cut) = buf.iter().rposition(|b| *b == b'\n') else {
            // No line end in the chunk: a line still being written (stop), or one longer than a chunk (skip it).
            if entry.offset + n as u64 >= f.size {
                break;
            }
            entry.offset += n as u64;
            continue;
        };
        let text = String::from_utf8_lossy(&buf[..cut]).into_owned();
        let kind = entry.kind.clone();
        let mut state = std::mem::take(&mut entry.state);
        {
            let mut reader = UsageReader { kind: &kind, state: &mut state };
            for line in text.split('\n').filter(|l| !l.is_empty()) {
                if let Some(r) = reader.feed(line) {
                    add_usage(&mut entry.days, agent, &r, Some(&mut entry.facets));
                }
            }
        }
        entry.state = state;
        entry.offset += cut as u64 + 1;
    }
    Ok(())
}

/// The folder of each Antigravity conversation (its first workspace).
fn agy_conversation_folders(env: &Env) -> HashMap<String, String> {
    super::db::with_db(&env.agy_index(), |db| {
        let mut st = db.prepare("SELECT conversation_id, workspace_uris FROM conversation_summaries")?;
        let rows = st.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?.unwrap_or_default())))?;
        Ok(rows.flatten().filter_map(|(id, w)| agy_folders(&w).into_iter().next().map(|d| (id, d))).collect())
    }).unwrap_or_default()
}

/// The days and the facets of all agents.
pub fn scan_usage(env: &Env) -> (Days, Vec<Facets>) {
    let cache_file = env.cache_dir().join("usage-history.json");
    let mut cache: Cache = std::fs::read(&cache_file).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    let mut next: BTreeMap<String, Entry> = BTreeMap::new();
    let mut agy_dirs: Option<HashMap<String, String>> = None;
    let mut dirty = false;
    for f in usage_files(env) {
        let key = f.file.display().to_string();
        // v 2: the entry also has the facets (model, folder, hour); an older entry is read again from the start.
        let mut entry = match cache.files.remove(&key) {
            Some(e) if e.kind == f.kind && e.v == 2 && f.size >= e.offset => e,
            _ => {
                dirty = true;
                Entry { v: 2, kind: f.kind.to_string(), ..Default::default() }
            }
        };
        if f.kind == "agy" && entry.state.cwd.is_empty() {
            let id = f.file.ancestors().nth(3).and_then(|p| p.file_name()).map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
            let cwd = agy_dirs.get_or_insert_with(|| agy_conversation_folders(env)).get(&id).cloned().unwrap_or_default();
            if !cwd.is_empty() {
                entry.state.cwd = cwd;
                dirty = true;
            }
        }
        if f.size > entry.offset {
            let _ = read_new(&mut entry, &f, &f.agent);
            dirty = true;
        }
        next.insert(key, entry);
    }
    if !cache.files.is_empty() {
        dirty = true;
    }
    let cache = Cache { files: next };
    if dirty {
        let _ = std::fs::create_dir_all(env.cache_dir());
        if let Ok(j) = serde_json::to_vec(&cache) {
            let _ = crate::util::write_atomic(&cache_file, &j);
        }
    }
    // Hermes keeps the tokens and the cost of each session and model in its database (no row for each reply): one record each.
    let (mut hermes, mut hermes_facets) = (Days::new(), Facets::new());
    let mut dbs = vec![env.home.join(".hermes/state.db")];
    dbs.extend(crate::util::safe_list(&env.home.join(".hermes/profiles")).into_iter().map(|p| env.home.join(".hermes/profiles").join(p).join("state.db")));
    let since_s = (super::timeutil::now_ms_i64() - USAGE_DAYS * DAY_MS) as f64 / 1000.0;
    for file in dbs.into_iter().filter(|f| f.exists()) {
        let Ok(db) = open(&file) else { continue };
        let Ok(mut st) = db.prepare("SELECT u.model, u.last_seen, u.input_tokens, u.output_tokens, u.cache_read_tokens, u.cache_write_tokens, u.estimated_cost_usd, u.actual_cost_usd, u.api_call_count, s.cwd FROM session_model_usage u LEFT JOIN sessions s ON s.id = u.session_id WHERE u.last_seen >= ?") else { continue };
        let Ok(rows) = st.query_map([since_s], |r| Ok((r.get::<_, Option<String>>(0)?, r.get::<_, f64>(1)?, r.get::<_, Option<i64>>(2)?, r.get::<_, Option<i64>>(3)?, r.get::<_, Option<i64>>(4)?, r.get::<_, Option<i64>>(5)?, r.get::<_, Option<f64>>(6)?, r.get::<_, Option<f64>>(7)?, r.get::<_, Option<i64>>(8)?, r.get::<_, Option<String>>(9)?))) else { continue };
        for (model, at, i, o, cr, cw, est, act, n, cwd) in rows.flatten() {
            let at = (at * 1000.0) as i64;
            let cwd = cwd.filter(|c| !c.is_empty() && c != "/").unwrap_or_default();
            let cost = if act.unwrap_or(0.0) > 0.0 { act.unwrap_or(0.0) } else { est.unwrap_or(0.0) };
            let rec = Rec { day: day_of(at), hour: hour_of(at), model: model.unwrap_or_default(), project: cwd, input: i.unwrap_or(0), output: o.unwrap_or(0), cache_read: cr.unwrap_or(0), cache_write: cw.unwrap_or(0), cost, turns: n.filter(|n| *n != 0).unwrap_or(1) };
            add_usage(&mut hermes, "hermes", &rec, Some(&mut hermes_facets));
        }
    }
    // OpenCode keeps the tokens and the cost of each reply in its database.
    let (mut oc, mut oc_facets) = (Days::new(), Facets::new());
    if let Ok(db) = open(&env.oc_db()) {
        let q = format!("SELECT m.time_created, json_extract(m.data, '$.tokens.input'), json_extract(m.data, '$.tokens.output'), json_extract(m.data, '$.tokens.cache.read'), json_extract(m.data, '$.tokens.cache.write'), json_extract(m.data, '$.cost'), COALESCE(json_extract(m.data, '$.model.id'), json_extract(m.data, '$.modelID')), s.directory FROM session_message m LEFT JOIN {} s ON s.id = m.session_id WHERE m.type = 'assistant' AND m.time_created >= ?", oc_session_table(&db));
        if let Ok(mut st) = db.prepare(&q) {
            let since = super::timeutil::now_ms_i64() - USAGE_DAYS * DAY_MS;
            if let Ok(rows) = st.query_map([since], |r| Ok((r.get::<_, i64>(0)?, r.get::<_, Option<f64>>(1)?, r.get::<_, Option<f64>>(2)?, r.get::<_, Option<f64>>(3)?, r.get::<_, Option<f64>>(4)?, r.get::<_, Option<f64>>(5)?, r.get::<_, Option<String>>(6)?, r.get::<_, Option<String>>(7)?))) {
                for (at, i, o, cr, cw, c, model, dir) in rows.flatten() {
                    let rec = Rec { day: day_of(at), hour: hour_of(at), model: model.unwrap_or_default(), project: dir.unwrap_or_default(), input: i.unwrap_or(0.0) as i64, output: o.unwrap_or(0.0) as i64, cache_read: cr.unwrap_or(0.0) as i64, cache_write: cw.unwrap_or(0.0) as i64, cost: c.unwrap_or(0.0), turns: 1 };
                    add_usage(&mut oc, "opencode", &rec, Some(&mut oc_facets));
                }
            }
        }
    }
    let day_maps: Vec<&Days> = cache.files.values().map(|e| &e.days).collect();
    let mut all: Vec<&Days> = day_maps;
    all.push(&oc);
    all.push(&hermes);
    let days = merge_days(&all);
    let mut facets: Vec<Facets> = cache.files.into_values().map(|e| e.facets).collect();
    facets.push(oc_facets);
    facets.push(hermes_facets);
    (days, facets)
}
