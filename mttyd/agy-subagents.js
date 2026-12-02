// The subagents of an Antigravity (agy) chat, read from the files of agy. agy writes each conversation to
// <brain>/<conversation id>/.system_generated/ (brain: ~/.gemini/antigravity-cli/brain):
// - subagents/<sub id>.json: one subagent of the chat ({ conversationId, subagentDescriptor: { role } }). Its state stays
//   SUBAGENT_STATE_ALIVE after the subagent ends: the state does not say "done".
// - messages/<id>.json: the messages to the conversation. The first message of a subagent comes from its parent and names the
//   tool call that started it (sourceMetadata.tool.toolCall.id, the toolCallId of ACP). When a subagent ends, agy sends its
//   parent a system message: "Subagent <sub id> has gone idle. This was the subagent's most recent response: <text>".
// - logs/transcript.jsonl: the steps (SYSTEM_MESSAGE, PLANNER_RESPONSE with content, thinking and tool_calls, ERROR_MESSAGE).
// A subagent can also wait for a permission between turns: agy asks for it only in the next turn of the parent.
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { homedir } from 'node:os';
import { agyTranscript } from './agy.js';

export const AGY_BRAIN = join(homedir(), '.gemini', 'antigravity-cli', 'brain');
const ID = /^[\w-]{1,100}$/;
const IDLE = /^Subagent ([\w-]+) has gone idle\.(?: This was the subagent's most recent response: ([\s\S]*))?/;

const gen = (brain, id) => join(brain, id, '.system_generated');
const list = dir => { try { return readdirSync(dir).filter(f => f.endsWith('.json') && f !== 'read.json'); } catch { return []; } };
// File access, replaceable in tests (they count the reads).
export const io = { stat: statSync, read: readFileSync };
const json = file => { try { return JSON.parse(io.read(file, 'utf8')); } catch { return null; } };

// The message and subagent files of agy never change once written, so each is read and parsed once. One cache per scope (a
// parent conversation and a call kind): each call keeps only the files it used, so a deleted file or folder leaves the cache.
// Size and mtime guard against a rewrite. A file that does not parse (maybe half written) is not cached.
const cache = new Map();
function scoped(key, fn) {
  const prev = cache.get(key), next = new Map();
  const read = file => {
    let st;
    try { st = io.stat(file); } catch { return null; }
    const e = prev?.get(file);
    if (e && e.size === st.size && e.mtimeMs === st.mtimeMs) { next.set(file, e); return e.value; }
    const value = json(file);
    if (value) next.set(file, { size: st.size, mtimeMs: st.mtimeMs, value });
    return value;
  };
  try { return fn(read); } finally { if (next.size) cache.set(key, next); else cache.delete(key); }
}

/**
 * The subagents of the agy conversation [parent]: [{ id, role, tool, done, result }]. [tool] is the ACP tool call id that
 * started the subagent (null: not found). [done] is true after the idle message; [result] is its last reply.
 */
export function agySubagents(parent, brain = AGY_BRAIN) {
  if (!ID.test(parent || '')) return [];
  return scoped(`subs\0${brain}\0${parent}`, json => subagentsOf(parent, brain, json));
}

function subagentsOf(parent, brain, json) {
  const idle = new Map();
  let stoppedAt = 0;
  for (const f of list(join(gen(brain, parent), 'messages'))) {
    const m = json(join(gen(brain, parent), 'messages', f));
    if (!m) continue;
    const hit = m.sender === 'system' && IDLE.exec(String(m.content || ''));
    if (hit) { idle.set(hit[1], (hit[2] || '').trim()); continue; }
    // agy 1.5.21+: a finished subagent sends its reply straight to the parent with sender === subagent conversationId.
    if (m.sender && m.sender !== 'system' && m.sender !== parent && !String(m.sender).includes('/')) {
      idle.set(String(m.sender), String(m.content || '').trim());
      continue;
    }
    if (m.sender === 'system' && /All your subagents and background tasks have been stopped/i.test(String(m.content || ''))) {
      const t = Date.parse(m.timestamp || '') || 0;
      if (t > stoppedAt) stoppedAt = t;
    }
  }
  return list(join(gen(brain, parent), 'subagents')).map(f => {
    const s = json(join(gen(brain, parent), 'subagents', f)) || {};
    const id = s.conversationId || f.slice(0, -5);
    let tool = null, startedAt = 0;
    if (ID.test(id)) for (const g of list(join(gen(brain, id), 'messages'))) {
      const m = json(join(gen(brain, id), 'messages', g));
      if (m?.sender === parent && m.sourceMetadata?.tool?.toolCall?.id) {
        tool = m.sourceMetadata.tool.toolCall.id;
        startedAt = Date.parse(m.timestamp || '') || 0;
        break;
      }
    }
    const model = s.subagentDescriptor?.model || s.model || null;
    const done = idle.has(id) || (stoppedAt > 0 && startedAt > 0 && stoppedAt >= startedAt);
    return {
      id, role: s.subagentDescriptor?.role || 'Subagent', tool, done, result: idle.get(id) ?? null,
      ...(model && { model }),
    };
  });
}

/** The steps of the subagent that tool call [tool] of the agy conversation [parent] started: { found, title, harness, model, effort, done, items }. */
export function agySubagentSteps(parent, tool, brain = AGY_BRAIN) {
  const subs = agySubagents(parent, brain);
  // A terminal window names a call by its step (agy<step>.<n>), not by the ACP id: its result in the transcript of the parent
  // names the child.
  const term = subs.some(s => s.tool === tool) ? null : terminalChild(parent, tool, brain);
  const found = subs.find(s => s.tool === tool || (term && s.id === term.child));
  if (!found) return null;
  // A terminal writes no idle message: the report of the child to the parent ends it.
  const sub = term?.reported ? { ...found, done: true } : found;
  let text = '';
  try { text = readFileSync(join(gen(brain, sub.id), 'logs', 'transcript.jsonl'), 'utf8'); } catch {}
  let model = sub.model || null;
  if (!model && text) {
    for (const l of text.split('\n')) {
      if (!l.includes('"model"')) continue;
      try { const e = JSON.parse(l); const m = e?.model || e?.metadata?.model; if (typeof m === 'string' && m) { model = m; break; } } catch {}
    }
  }
  return {
    found: true, title: sub.role, harness: 'antigravity', model, effort: null, done: sub.done,
    items: (r => text.split('\n').flatMap(l => (l ? r.feed(l) : [])))(agyTranscript({ tasks: true })),
  };
}

/** { child, reported }: the child conversation that the call [tool] of the terminal transcript of [parent] started, and if
 * it sent its report. Null: no such call or child. */
function terminalChild(parent, tool, brain) {
  if (!/^agy\d+\.\d+$/.test(tool || '')) return null;
  let text = '';
  try { text = readFileSync(join(gen(brain, parent), 'logs', 'transcript.jsonl'), 'utf8'); } catch { return null; }
  const r = agyTranscript();
  let child = null, reported = false;
  for (const l of text.split('\n')) for (const i of l ? r.feed(l) : []) {
    if (i.kind === 'result' && i.tool === tool && i.child) child = i.child;
    if (i.kind === 'notice' && i.tool === tool) reported = true;
  }
  return child ? { child, reported } : null;
}

/** Pure: the transcript line (Claude format) that ends the tab of the subagent [sub]: a task notification that names its call. */
export function agyEndNotice(sub) {
  const said = sub.result ? `: ${sub.result.replace(/\s+/g, ' ').trim()}` : '';
  const esc = s => s.replace(/</g, '‹');
  return `<task-notification><tool-use-id>${sub.tool}</tool-use-id><summary>${esc(`${sub.role} ended${said}`)}</summary></task-notification>`;
}

const TASK_END = /^Task id "([^"]+)" (finished|was canceled) with result:\n?([\s\S]*?)(?:\nLog: \S+)?$/;
const TASK_FORCE_STOP = /All your subagents and background tasks have been stopped/i;

/**
 * The background tasks of the agy conversation [chat] that ended: [{ id, status, code, result }]. A task id is
 * "<chat>/task-<n>". agy writes one message to the conversation when a task ends (messages/*.json, sender is the task).
 * status: completed (exit 0), failed (exit not 0), stopped (canceled). Force-cancel notices yield id "*".
 */
export function agyTaskEnds(chat, brain = AGY_BRAIN) {
  if (!ID.test(chat || '')) return [];
  return scoped(`ends\0${brain}\0${chat}`, json => taskEndsOf(chat, brain, json));
}

function taskEndsOf(chat, brain, json) {
  const out = [];
  let stoppedAt = -1;
  for (const f of list(join(gen(brain, chat), 'messages'))) {
    const m = json(join(gen(brain, chat), 'messages', f));
    if (!m || typeof m.content !== 'string') continue;
    const text = m.content.trim();
    if (TASK_FORCE_STOP.test(text)) {
      const t = Date.parse(m.timestamp || '') || 0;
      if (t > stoppedAt) stoppedAt = t;
      continue;
    }
    const hit = TASK_END.exec(text);
    if (!hit) continue;
    const result = hit[3].replace(/^Command exited with code \d+\.\s*(?:Command output:\s*)?/, '').trim();
    const code = /^Command exited with code (\d+)/.exec(hit[3])?.[1];
    out.push({ id: hit[1], status: hit[2] === 'was canceled' ? 'stopped' : code && code !== '0' ? 'failed' : 'completed', code: code === undefined ? null : Number(code), result });
  }
  if (stoppedAt >= 0) out.push({ id: '*', status: 'stopped', code: null, result: '', at: stoppedAt });
  return out;
}

/** Pure: the transcript line (Claude format) that ends a background command: a task notification that names its call. */
export function agyTaskNotice(task, end) {
  const cmd = String(task.command || '').replace(/\s+/g, ' ').trim();
  const word = end.status === 'stopped' ? 'was stopped' : end.status === 'failed' ? `failed (exit code ${end.code})` : 'completed';
  const esc = s => s.replace(/</g, '‹');
  return `<task-notification><tool-use-id>${task.tool}</tool-use-id><status>${end.status}</status><summary>${esc(`Background command "${cmd}" ${word}`)}</summary></task-notification>`;
}
