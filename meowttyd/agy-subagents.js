// The subagents of an Antigravity (agy) chat, read from the files of agy. agy writes each conversation to
// <brain>/<conversation id>/.system_generated/ (brain: ~/.gemini/antigravity-cli/brain):
// - subagents/<sub id>.json: one subagent of the chat ({ conversationId, subagentDescriptor: { role } }). Its state stays
//   SUBAGENT_STATE_ALIVE after the subagent ends: the state does not say "done".
// - messages/<id>.json: the messages to the conversation. The first message of a subagent comes from its parent and names the
//   tool call that started it (sourceMetadata.tool.toolCall.id, the toolCallId of ACP). When a subagent ends, agy sends its
//   parent a system message: "Subagent <sub id> has gone idle. This was the subagent's most recent response: <text>".
// - logs/transcript.jsonl: the steps (SYSTEM_MESSAGE, PLANNER_RESPONSE with content, thinking and tool_calls, ERROR_MESSAGE).
// A subagent can also wait for a permission between turns: agy asks for it only in the next turn of the parent.
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { homedir } from 'node:os';

export const AGY_BRAIN = join(homedir(), '.gemini', 'antigravity-cli', 'brain');
const ID = /^[\w-]{1,100}$/;
const IDLE = /^Subagent ([\w-]+) has gone idle\.(?: This was the subagent's most recent response: ([\s\S]*))?/;

const gen = (brain, id) => join(brain, id, '.system_generated');
const list = dir => { try { return readdirSync(dir).filter(f => f.endsWith('.json') && f !== 'read.json'); } catch { return []; } };
const json = file => { try { return JSON.parse(readFileSync(file, 'utf8')); } catch { return null; } };

/**
 * The subagents of the agy conversation [parent]: [{ id, role, tool, done, result }]. [tool] is the ACP tool call id that
 * started the subagent (null: not found). [done] is true after the idle message; [result] is its last reply.
 */
export function agySubagents(parent, brain = AGY_BRAIN) {
  if (!ID.test(parent || '')) return [];
  const idle = new Map();
  for (const f of list(join(gen(brain, parent), 'messages'))) {
    const m = json(join(gen(brain, parent), 'messages', f));
    const hit = m?.sender === 'system' && IDLE.exec(String(m.content || ''));
    if (hit) idle.set(hit[1], (hit[2] || '').trim());
  }
  return list(join(gen(brain, parent), 'subagents')).map(f => {
    const s = json(join(gen(brain, parent), 'subagents', f)) || {};
    const id = s.conversationId || f.slice(0, -5);
    let tool = null;
    if (ID.test(id)) for (const g of list(join(gen(brain, id), 'messages'))) {
      const m = json(join(gen(brain, id), 'messages', g));
      if (m?.sender === parent && m.sourceMetadata?.tool?.toolCall?.id) { tool = m.sourceMetadata.tool.toolCall.id; break; }
    }
    return { id, role: s.subagentDescriptor?.role || 'Subagent', tool, done: idle.has(id), result: idle.get(id) ?? null };
  });
}

// A tool argument of agy is a JSON text ("\"ls -la\""): the value inside it.
const arg = v => { if (typeof v !== 'string') return v; try { return JSON.parse(v); } catch { return v; } };

/** Pure: one step line of an agy transcript as chat items (the shape of chatItems in server.js). */
export function agyStepItems(line) {
  let e;
  try { e = JSON.parse(line); } catch { return []; }
  const id = `agy-${e.step_index}`;
  const ts = e.created_at ? Date.parse(e.created_at) : undefined;
  if (e.type === 'SYSTEM_MESSAGE') {
    // The task of the parent: "... content=<task>\n</SYSTEM_MESSAGE>".
    const text = /content=([\s\S]*?)\n?<\/SYSTEM_MESSAGE>/.exec(String(e.content || ''))?.[1]?.trim();
    return text ? [{ id, kind: 'user', text, ts }] : [];
  }
  if (e.type === 'ERROR_MESSAGE') return e.error ? [{ id, kind: 'error', text: String(e.error), ts }] : [];
  if (e.type !== 'PLANNER_RESPONSE') return [];
  const items = [];
  if (String(e.thinking || '').trim()) items.push({ id: `${id}.think`, kind: 'thinking', text: e.thinking.trim(), ts });
  if (String(e.content || '').trim()) items.push({ id: `${id}.text`, kind: 'text', text: e.content, ts });
  (e.tool_calls || []).forEach((c, i) => {
    const a = Object.fromEntries(Object.entries(c.args || {}).map(([k, v]) => [k, arg(v)]));
    const bash = c.name === 'run_command';
    items.push({ id: `${id}.tool${i}`, kind: 'tool', name: bash ? 'Bash' : String(c.name || 'tool'), input: bash ? { command: a.CommandLine || '', description: a.toolSummary || '' } : a, ts });
  });
  return items;
}

/** The steps of the subagent that tool call [tool] of the agy conversation [parent] started: { found, title, done, items }. */
export function agySubagentSteps(parent, tool, brain = AGY_BRAIN) {
  const sub = agySubagents(parent, brain).find(s => s.tool === tool);
  if (!sub) return null;
  let text = '';
  try { text = readFileSync(join(gen(brain, sub.id), 'logs', 'transcript.jsonl'), 'utf8'); } catch {}
  return { found: true, title: sub.role, done: sub.done, items: text.split('\n').flatMap(l => (l ? agyStepItems(l) : [])) };
}

/** Pure: the transcript line (Claude format) that ends the tab of the subagent [sub]: a task notification that names its call. */
export function agyEndNotice(sub) {
  const said = sub.result ? `: ${sub.result.replace(/\s+/g, ' ').trim()}` : '';
  const esc = s => s.replace(/</g, '‹');
  return `<task-notification><tool-use-id>${sub.tool}</tool-use-id><summary>${esc(`${sub.role} ended${said}`)}</summary></task-notification>`;
}
