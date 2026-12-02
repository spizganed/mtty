// Antigravity: its transcript (brain/<id>/.system_generated/logs/transcript.jsonl) as chat items, and its usage JSON. Pure.
import { cut } from './text.js';
import { agyScheduleInput, toolName } from './tools.js';

/**
 * Pure: parse `agy -p "/usage" --output-format json` stdout into both:
 * - card shape: { ok, account, groups: [{ name, limits: [{ label, pct, note }] }] }
 * - standard plan limits shape: { fiveHour, sevenDay, windows } (used_percentage 0..100, resets_at unix seconds)
 * Returns { ok: false, error } on invalid/empty JSON.
 */
export function agyUsageJson(text) {
  let raw = String(text || '').trim();
  // agy may print spinner/warnings before the JSON line; take the last JSON object line.
  const line = raw.split('\n').reverse().find(l => l.trim().startsWith('{')) || raw;
  let doc;
  try { doc = JSON.parse(line); } catch { return { ok: false, error: 'Could not read agy usage JSON' }; }
  if (doc?.status && doc.status !== 'SUCCESS') return { ok: false, error: String(doc.error || doc.response || 'agy usage failed') };
  const srcGroups = doc?.command?.data?.groups;
  if (!Array.isArray(srcGroups) || !srcGroups.length) return { ok: false, error: 'No usage groups returned' };
  const fmtReset = iso => {
    const ms = Date.parse(iso || '');
    if (!Number.isFinite(ms) || ms <= 86400_000) return { resetsAt: 0, note: 'Quota available' };
    const secs = Math.floor(ms / 1000);
    const diff = Math.max(0, Math.floor((ms - Date.now()) / 60_000));
    const d = Math.floor(diff / 1440), h = Math.floor((diff % 1440) / 60), m = diff % 60;
    const rel = d > 0 ? `${d}d ${h}h` : h > 0 ? `${h}h ${m}m` : `${m}m`;
    return { resetsAt: secs, note: `Refreshes in ${rel}` };
  };
  let fiveHour = null, sevenDay = null;
  const windows = [];
  const groups = srcGroups.map(g => {
    const gname = String(g.name || 'Models');
    const isGemini = /gemini/i.test(gname);
    const shortGroup = isGemini ? 'Gemini' : /claude/i.test(gname) ? 'Claude/GPT' : gname;
    const limits = (g.buckets || []).map(b => {
      const rem = Math.max(0, Math.min(1, Number(b.remaining_fraction ?? 1)));
      const pctLeft = Math.round(rem * 1000) / 10;
      const usedPct = Math.round((1 - rem) * 1000) / 10;
      const { resetsAt, note } = fmtReset(b.reset_time);
      const win = String(b.window || '');
      const label = win === '5h' ? '5 hours' : win === 'weekly' ? '7 days' : String(b.name || 'Limit').replace(/\s*Remaining$/i, '');
      const lim = { used_percentage: usedPct, resets_at: resetsAt };
      if (isGemini && win === '5h') fiveHour = lim;
      else if (isGemini && win === 'weekly') sevenDay = lim;
      else windows.push({ label: `${shortGroup} ${win === '5h' ? '5h' : win === 'weekly' ? '7d' : label}`, ...lim });
      return { label, pct: pctLeft, note: b.description ? note : note };
    });
    return { name: gname, limits };
  });
  return { ok: true, account: '', groups, fiveHour, sevenDay, windows };
}


// An argument value of the Antigravity transcript is JSON text ("\"ls -la\"", "[{...}]"): the value it holds, else the text.
const agyArg = v => {
  if (typeof v !== 'string' || !/^["[{]/.test(v)) return v;
  try { return JSON.parse(v); } catch { return v; }
};
// The input of an Antigravity tool call in the field names of the app cards.
function agyInput(name, args, at = 0) {
  const a = Object.fromEntries(Object.entries(args || {}).map(([k, v]) => [k, agyArg(v)]));
  const path = a.AbsolutePath ?? a.Path ?? a.path;
  if (name === 'run_command') return { command: String(a.CommandLine ?? a.command ?? ''), ...(a.toolSummary ? { description: String(a.toolSummary) } : {}) };
  if (name === 'read_file') return { file_path: String(path ?? '') };
  if (name === 'write_file') return { file_path: String(path ?? ''), content: String(a.Content ?? '') };
  if (name === 'search_web') return { query: String(a.query ?? a.Query ?? '') };
  if (name === 'invoke_subagent') return { description: String(a.Role || 'Subagent'), prompt: String(a.Prompt ?? '') };
  if (name === 'schedule') return agyScheduleInput(a, at);
  if (name === 'manage_task') return String(a.Action).toLowerCase() === 'kill' ? { shell_id: String(a.TaskId ?? '') } : { bash_id: String(a.TaskId || 'all') };
  if (name === 'ask_question') {
    const qs = (Array.isArray(a.questions) ? a.questions : []).filter(q => q && typeof q.question === 'string');
    return { questions: qs.map(q => ({ question: q.question, header: '', multiSelect: !!q.is_multi_select, options: (Array.isArray(q.options) ? q.options : []).map(o => ({ label: String(typeof o === 'string' ? o : o?.label ?? ''), description: '' })) })) };
  }
  return a;
}
// The result text of a GENERIC step: without the "Created At" and "Completed At" lines and the command frame.
function agyResult(content) {
  const text = String(content || '').replace(/^(?:(?:Created|Completed) At: [^\n]*\n)+/, '');
  const code = /^Command exited with code (\d+)\./.exec(text);
  return { text: text.replace(/^Command exited with code \d+\.\s*(?:Command output:\s*)?/, '').trim(), failed: !!code && code[1] !== '0' };
}

/**
 * The reader of an Antigravity transcript (brain/<id>/.system_generated/logs/transcript.jsonl, agy 1.5.13): feed(line) returns
 * the chat items of one step. A PLANNER_RESPONSE holds the thinking, the text and the tool calls (no ids); the GENERIC steps that
 * follow are their results, in the order of the calls. So the reader keeps the open calls: one reader for each file, from its start.
 */
export function agyTranscript({ tasks = false } = {}) {
  const open = []; // the ids of the calls with no result yet, oldest first
  // A subagent (invoke_subagent) runs on in the background. Its result names the child ("Created the following subagent:
  // { conversationId }"), and the first message of the child to this chat ("[Message] sender=<child id>") ends its tab.
  const starts = new Map(); // tool id -> role, for the invoke_subagent calls with no result yet
  const kids = new Map(); // child conversation id -> { tool, role }
  const feed = line => {
    let e;
    try { e = JSON.parse(line); } catch { return []; }
    if (!e || typeof e !== 'object') return [];
    if (!e || typeof e !== 'object' || !Number.isInteger(e.step_index)) return [];
    const id = `agy${e.step_index}`, ts = Date.parse(e.created_at) || undefined;
    if (e.type === 'USER_INPUT') {
      // The prompt of the user sits in <USER_REQUEST>; the rest is metadata that agy adds.
      const c = String(e.content || '');
      const text = (/<USER_REQUEST>\n?([\s\S]*?)\n?<\/USER_REQUEST>/.exec(c)?.[1] ?? c).trim();
      return text ? [{ id, kind: 'user', text, ts }] : [];
    }
    if (e.type === 'PLANNER_RESPONSE') {
      const items = [];
      if (typeof e.thinking === 'string' && e.thinking.trim()) items.push({ id: `${id}.r`, kind: 'thinking', text: cut(e.thinking.trim()), ts });
      if (typeof e.content === 'string' && e.content.trim()) items.push({ id, kind: 'text', text: e.content.trim(), ts });
      (Array.isArray(e.tool_calls) ? e.tool_calls : []).forEach((c, k) => {
        const tid = `${id}.${k}`, raw = String(c?.name || 'tool');
        open.push(tid);
        const input = agyInput(raw, c?.args, ts);
        const name = raw === 'manage_task' && 'shell_id' in input ? 'KillShell' : toolName('agy', raw);
        if (raw === 'invoke_subagent') starts.set(tid, input.description);
        items.push({ id: tid, kind: 'tool', name, input: Object.fromEntries(Object.entries(input).map(([a, v]) => [a, typeof v === 'string' ? cut(v) : v])), ts });
      });
      return items;
    }
    if (e.type === 'GENERIC') {
      const tool = open.shift();
      if (!tool) return [];
      const r = agyResult(e.content);
      const images = (Array.isArray(e.media) ? e.media : []).map(m => String(m?.uri || '')).filter(u => u.startsWith('file://')).map(u => decodeURIComponent(u.slice(7)));
      const role = starts.get(tool);
      starts.delete(tool);
      const child = role !== undefined && /"conversationId":\s*"([\w-]{1,100})"/.exec(String(e.content || ''))?.[1];
      if (child) kids.set(child, { tool, role });
      return [{ id, kind: 'result', tool, error: e.status === 'ERROR' || r.failed, text: cut(r.text || String(e.error || '')), images, ...(child ? { running: true, child } : {}), ts }];
    }
    if (e.type === 'ERROR_MESSAGE') return [{ id, kind: 'error', text: cut(String(e.error?.message ?? e.error ?? 'Antigravity reported an error')), ts }];
    // [tasks] (a subagent): its task comes from the parent as "<SYSTEM_MESSAGE>[Message] sender=<id> content=<task>". Else a
    // SYSTEM_MESSAGE is what agy tells its model.
    const sender = e.type === 'SYSTEM_MESSAGE' && /\[Message\][^\n]*?\bsender=([\w-]{1,100})/.exec(String(e.content || ''))?.[1];
    if (sender && kids.has(sender)) {
      const { tool, role } = kids.get(sender);
      kids.delete(sender);
      return [{ id, kind: 'notice', text: `${role} reported back`, tool, ts }];
    }
    if (tasks && e.type === 'SYSTEM_MESSAGE') {
      const text = /content=([\s\S]*?)\n?<\/SYSTEM_MESSAGE>/.exec(String(e.content || ''))?.[1]?.trim();
      return text ? [{ id, kind: 'user', text, ts }] : [];
    }
    return [];
  };
  return { feed };
}
