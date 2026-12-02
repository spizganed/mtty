// The model and the effort that a chat used last, read from the store of its agent. A resume passes them to the new
// process: a resume with no --model starts on the default model of the account (Sonnet), not on the model of the chat.
// Each function returns { model, effort }; a value that the store does not hold is null.
import { closeSync, openSync, readdirSync, readFileSync, readSync, statSync } from 'node:fs';
import { join } from 'node:path';

const CHUNK = 256 * 1024;
const MAX_BACK = 32 * 1024 * 1024; // a resume reads at most this much from the end of a big chat file

/**
 * Calls [visit] with each line of [file], from the last line to the first, until it returns true. A half-written last line
 * is skipped by the JSON parse of the caller.
 */
export function eachLineBack(file, visit) {
  let fd;
  try {
    fd = openSync(file, 'r');
    let pos = statSync(file).size, rest = Buffer.alloc(0), read = 0;
    while (pos > 0 && read < MAX_BACK) {
      const n = Math.min(CHUNK, pos);
      pos -= n; read += n;
      const buf = Buffer.alloc(n);
      readSync(fd, buf, 0, n, pos);
      const all = Buffer.concat([buf, rest]);
      let end = all.length;
      for (let i = all.length - 1; i >= 0; i--) {
        if (all[i] !== 10) continue;
        if (i + 1 < end && visit(all.toString('utf8', i + 1, end))) return;
        end = i;
      }
      rest = all.subarray(0, end);
    }
    if (pos === 0 && rest.length) visit(rest.toString('utf8'));
  } catch {} finally { try { if (fd !== undefined) closeSync(fd); } catch {} }
}

const parse = line => { try { return JSON.parse(line); } catch { return null; } };

/**
 * Claude Code transcript: the model of the last assistant message (`message.model`; "<synthetic>" is an error message of
 * Claude Code, not a model) and the effort of the last API request (`params.output_config.effort`, newer versions only).
 */
export function claudeLast(file) {
  let model = null, effort = null, sawRequest = false;
  eachLineBack(file, line => {
    if (!model && line.includes('"assistant"')) {
      const e = parse(line);
      const m = e?.type === 'assistant' ? e.message?.model : null;
      if (m && m !== '<synthetic>') model = m;
    }
    if (!sawRequest && line.includes('"api-request"')) {
      const e = parse(line);
      if (e?.type === 'api-request') { sawRequest = true; effort = e.params?.output_config?.effort || null; }
    }
    return model && sawRequest;
  });
  return { model, effort };
}

/** Codex rollout: the last `turn_context` names the model and the reasoning effort. */
export function codexLast(file) {
  let out = { model: null, effort: null };
  eachLineBack(file, line => {
    if (!line.includes('"turn_context"')) return false;
    const p = parse(line)?.payload;
    if (!p) return false;
    out = { model: p.model || null, effort: p.effort || p.collaboration_mode?.settings?.reasoning_effort || null };
    return true;
  });
  return out;
}

/**
 * pi and Oh My Pi session file: the last `model_change` (provider, modelId) and `thinking_level_change` (thinkingLevel).
 * An assistant message names its provider and model too.
 */
export function piLast(file) {
  let model = null, effort = null;
  eachLineBack(file, line => {
    const e = (line.includes('model') || line.includes('thinking')) ? parse(line) : null;
    if (!e) return false;
    if (!model && e.type === 'model_change' && e.modelId) model = e.provider ? `${e.provider}/${e.modelId}` : e.modelId;
    if (!model && e.type === 'message' && e.message?.role === 'assistant' && e.message.model) model = e.message.provider ? `${e.message.provider}/${e.message.model}` : e.message.model;
    if (!effort && e.type === 'thinking_level_change' && e.thinkingLevel) effort = e.thinkingLevel;
    return model && effort;
  });
  return { model, effort };
}

/**
 * OpenCode database [db] (node:sqlite, read only), chat [id]. OpenCode 2.x: the last assistant row of `session_message`
 * has `model: { id, providerID, variant }`; the variant is the effort ("default" is none). Older: `message` rows with
 * `providerID` and `modelID`.
 */
export function opencodeLast(db, id) {
  const has = name => !!db.prepare("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?").get(name);
  if (has('session_message')) {
    const row = db.prepare("SELECT data FROM session_message WHERE session_id = ? AND type = 'assistant' ORDER BY seq DESC LIMIT 1").get(id);
    const m = row && parse(row.data)?.model;
    if (m?.id) return { model: m.providerID ? `${m.providerID}/${m.id}` : m.id, effort: m.variant && m.variant !== 'default' ? m.variant : null };
  }
  if (has('message')) {
    for (const row of db.prepare('SELECT data FROM message WHERE session_id = ? ORDER BY time_created DESC LIMIT 20').all(id)) {
      const d = parse(row.data);
      if (d?.role === 'assistant' && d.modelID) return { model: d.providerID ? `${d.providerID}/${d.modelID}` : d.modelID, effort: null };
    }
  }
  return { model: null, effort: null };
}

// The session that a Hermes terminal follows after [id]. `/new` ends a session with end_reason "new_session", and a context
// compression ends it with "compression": the next terminal session of the folder (or the child row) goes on. Else [id].
export function hermesFollow(db, id, cwd, taken = new Set()) {
  for (let hop = 0; hop < 20; hop++) {
    const row = db.prepare('SELECT ended_at, end_reason FROM sessions WHERE id = ?').get(id);
    if (!row || !['new_session', 'compression'].includes(row.end_reason)) return id;
    const next = db.prepare("SELECT id FROM sessions WHERE (parent_session_id = ? OR (created_source = 'cli' AND cwd = ? AND started_at >= ?)) AND id != ? ORDER BY started_at")
      .all(id, cwd, (row.ended_at || 0) - 5, id).find(r => !taken.has(r.id));
    if (!next) return id;
    id = next.id;
  }
  return id;
}
/** The first OpenCode 2.x chat of [cwd] (all folders when empty) that began at or after [since] (ms) and is not in [taken]. */
export function firstOpencodeChat(db, cwd, since, taken = new Set()) {
  return db.prepare('SELECT * FROM session_v2 WHERE parent_id IS NULL AND time_created >= ? AND (? = \'\' OR directory = ?) ORDER BY time_created')
    .all(since, cwd || '', cwd || '').find(r => !taken.has(r.id));
}

const ROLLOUT_ID = /([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.jsonl$/;
/**
 * The rollout of one Codex terminal window, below [root] (~/.codex/sessions): the first rollout of [cwd] that began at or
 * after [since] (ms) and whose chat id is not in [taken] (the chats of the other windows). The window's own Codex writes
 * its rollout before a program that it starts can.
 */
export function firstCodexRollout(root, cwd, since, taken = new Set()) {
  let best = null;
  const walk = (d, depth) => {
    let names = [];
    try { names = readdirSync(d); } catch { return; }
    for (const f of names) {
      const path = join(d, f);
      let st;
      try { st = statSync(path); } catch { continue; }
      if (st.isDirectory() && depth < 3) walk(path, depth + 1);
      else if (f.startsWith('rollout-') && f.endsWith('.jsonl') && st.mtimeMs >= since && !taken.has(path.match(ROLLOUT_ID)?.[1])) {
        try {
          const first = JSON.parse(readFileSync(path, 'utf8').split('\n', 1)[0]);
          const began = Date.parse(first.payload?.timestamp || first.timestamp) || st.mtimeMs;
          if (first.payload?.cwd === cwd && began >= since && (!best || began < best.began)) best = { path, began };
        } catch {}
      }
    }
  };
  walk(root, 0);
  return best?.path || null;
}

/**
 * One row for each chat, the newest copy first. [list] is sorted newest first; [family] names the store of a row, so
 * that two copies of one chat get one key. An account switch copies a Claude Code transcript to the other config folder:
 * both copies have the same chat id.
 */
export function uniqueChats(list, family) {
  const seen = new Set();
  return list.filter(h => {
    const key = `${family(h)}:${h.id}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

/**
 * The text of the last reply in a Claude Code transcript (the main chat, not a subagent), cut to [max] characters, or null.
 * The done alert shows it, so the user can answer from the shade.
 */
export function claudeLastReply(file, max = 300) {
  let text = null;
  eachLineBack(file, line => {
    if (!line.includes('"assistant"')) return false;
    const e = parse(line);
    if (e?.type !== 'assistant' || e.isSidechain) return false;
    const c = e.message?.content;
    const t = (typeof c === 'string' ? c : (c || []).filter(b => b.type === 'text').map(b => b.text).join('\n')).trim();
    if (t) text = t.length > max ? `${t.slice(0, max - 3)}...` : t;
    return !!t;
  });
  return text;
}

/**
 * Who started the last turn of a Claude Code transcript (the main chat): the `origin.kind` of its last prompt line, 'task-notification'
 * for a finished background task or subagent, 'human' for a message of the user. null when the file has none.
 */
export function claudeTurnOrigin(file) {
  let kind = null;
  eachLineBack(file, line => {
    if (!line.includes('"user"') && !line.includes('queued_command')) return false;
    const e = parse(line);
    if (!e || e.isSidechain || e.isMeta) return false;
    if (e.type === 'attachment' && e.attachment?.type === 'queued_command') {
      const a = e.attachment;
      kind = a.origin?.kind || (a.commandMode === 'task-notification' ? 'task-notification' : 'human');
      return true;
    }
    if (e.type !== 'user') return false;
    const c = e.message?.content;
    if (Array.isArray(c) && c.some(b => b?.type === 'tool_result')) return false;
    kind = e.origin?.kind || (typeof c === 'string' && /^<task-notification>/.test(c) ? 'task-notification' : 'human');
    return true;
  });
  return kind;
}

/** Antigravity / ACP bridge transcript: the last `mtty-meta` line names the model and effort. */
export function agyLast(file) {
  let out = { model: null, effort: null };
  eachLineBack(file, line => {
    if (!line.includes('"mtty-meta"')) return false;
    const e = parse(line);
    if (e?.type !== 'mtty-meta') return false;
    out = { model: e.model || null, effort: e.effort || null };
    return true;
  });
  return out;
}

/** Pure: the folders of the workspace_uris of an Antigravity conversation (a JSON list of file URIs). Bad input: none. */
export function agyFolders(uris) {
  let list;
  try { list = JSON.parse(uris); } catch { return []; }
  if (!Array.isArray(list)) return [];
  return list.filter(u => typeof u === 'string' && u.startsWith('file://')).map(u => { try { return decodeURIComponent(u.slice(7)).replace(/(.)\/+$/, '$1'); } catch { return null; } }).filter(Boolean);
}

/** Pure: epoch ms of an Antigravity time ("2026-11-20 03:51:01.227928738+00:00": nanoseconds), or 0. */
export function agyTime(t) {
  const m = /^(\d{4}-\d\d-\d\d)[ T](\d\d:\d\d:\d\d)(\.\d+)?(Z|[+-]\d\d:?\d\d)?$/.exec(String(t || '').trim());
  if (!m) return 0;
  const ms = Date.parse(`${m[1]}T${m[2]}${m[3] ? m[3].slice(0, 4) : ''}${m[4] || 'Z'}`);
  return Number.isNaN(ms) ? 0 : ms;
}

/** The last reply of a Codex rollout: last_agent_message of its last task_complete, or null. */
export function codexLastReply(file) {
  if (!file) return null;
  let text = null;
  eachLineBack(file, line => {
    if (!line.includes('"task_complete"')) return false;
    const e = parse(line);
    if (e?.payload?.type !== 'task_complete') return false;
    text = typeof e.payload.last_agent_message === 'string' && e.payload.last_agent_message.trim() ? e.payload.last_agent_message.trim() : null;
    return true;
  });
  return text;
}

/**
 * Pure: History entries of the sessions that an ACP agent lists (session/list: { sessionId, cwd, title?, updatedAt? }), for the
 * agents with no store that mttyd reads (Cursor, Grok, DeepSeek Harness). [known](id) is true for a chat that has a bridge
 * transcript: History reads that one. [at] (ms) dates a session with no updatedAt.
 */
export function acpListedChats(harness, sessions, known, at) {
  return (Array.isArray(sessions) ? sessions : []).filter(s => typeof s?.sessionId === 'string' && /^[\w.-]{1,120}$/.test(s.sessionId) && !known(s.sessionId))
    .map(s => ({
      file: `acp:${harness}`, harness, id: s.sessionId, modified: Date.parse(s.updatedAt) || at,
      entry: { cwd: typeof s.cwd === 'string' ? s.cwd : '', title: String(s.title || 'Chat from outside mtty').trim().replace(/\s+/g, ' ').slice(0, 120) },
    }));
}
