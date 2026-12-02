// The store of Codex: its rollout JSONL (~/.codex/sessions/Y/M/D/rollout-*.jsonl) as chat items, and its usage. Chat only
// (codex-acp over acp-bridge.mjs) and History read the same rollout. Pure, except codexUsage, which reads one file.
import { readFileSync } from 'node:fs';
import { cut } from './text.js';
import { toolInput, toolName } from './tools.js';

// Reader: the Codex rollout JSONL (~/.codex/sessions/Y/M/D/rollout-*.jsonl) as chat items. Codex names its tools exec_command, shell and apply_patch.
export const CODEX_HIDDEN = /^\s*<(environment_context|user_instructions|turn_aborted|permissions)|^# AGENTS\.md/;
export function codexCommandText(args) {
  let a = args;
  if (typeof a === 'string') { try { a = JSON.parse(a); } catch { return a; } }
  const c = a?.cmd ?? a?.command;
  return Array.isArray(c) ? c.join(' ').replace(/^(?:bash|sh) -lc /, '') : String(c ?? '');
}
// An apply_patch body as one Edit: the removed lines and the added lines.
export function codexPatch(input) {
  const files = [...input.matchAll(/^\*\*\* (?:Update|Add|Delete) File: (.+)$/gm)].map(m => m[1]);
  const old = [], add = [];
  for (const l of input.split('\n')) {
    if (l.startsWith('+') && !l.startsWith('+++')) add.push(l.slice(1));
    else if (l.startsWith('-') && !l.startsWith('---')) old.push(l.slice(1));
  }
  return { file_path: files.join(', '), old_string: cut(old.join('\n')), new_string: cut(add.join('\n')) };
}
/** The tool name without a namespace ("multi_agent.spawn_agent" -> "spawn_agent"). */
const codexBaseName = name => String(name ?? '').split(/[.:/]|__/).pop();

/** The thread id of the subagent that the spawn_agent call [tool] started: its output is { agent_id, nickname }. Null: none yet. */
export function codexSpawnId(lines, tool) {
  for (const line of lines) {
    if (!line.includes(tool) || !line.includes('function_call_output')) continue;
    let e;
    try { e = JSON.parse(line); } catch { continue; }
    const p = e?.payload;
    if (e?.type !== 'response_item' || p?.type !== 'function_call_output' || p.call_id !== tool) continue;
    let out = p.output;
    if (Array.isArray(out)) out = out.map(c => c?.text || '').join('');
    if (out && typeof out === 'object' && typeof out.content === 'string') out = out.content;
    try { const j = typeof out === 'string' ? JSON.parse(out) : out; if (typeof j?.agent_id === 'string' && /^[\w-]{1,100}$/.test(j.agent_id)) return { id: j.agent_id, nickname: typeof j.nickname === 'string' ? j.nickname : null }; } catch {}
    return null;
  }
  return null;
}

/** True when the last turn of a Codex rollout has ended (its last task event is task_complete or turn_aborted). */
export function codexDone(lines) {
  for (let i = lines.length - 1; i >= 0; i--) {
    const l = lines[i];
    if (!l.includes('"event_msg"')) continue;
    let e;
    try { e = JSON.parse(l); } catch { continue; }
    const t = e?.payload?.type;
    if (t === 'task_complete' || t === 'turn_aborted') return true;
    if (t === 'task_started') return false;
  }
  return false;
}

export function codexItems(line) {
  let e;
  try { e = JSON.parse(line); } catch { return []; }
  if (!e || typeof e !== 'object') return [];
  const ts = e.timestamp ? Date.parse(e.timestamp) : undefined;
  const p = e.payload || {};
  if (e.type === 'event_msg' && p.type === 'error') return [{ id: `err.${ts}`, kind: 'error', text: cut(p.message || 'Codex reported an error'), ts }];
  if (e.type !== 'response_item') return [];
  const id = p.id || p.call_id || `${e.type}.${ts}`;
  if (p.type === 'message') {
    // An attached image comes as <image name=[Image #1] path="/x.png"> and </image> around the image block: show the file.
    const pics = [];
    const parts = (p.content || []).map(c => c.text || '').filter(t => {
      const m = p.role === 'user' && t.match(/^<image\b[^>]*\bpath="([^"]+)"[^>]*>$/);
      if (m) pics.push(m[1]);
      return !m && !(p.role === 'user' && t === '</image>');
    });
    const text = parts.join('\n').trim();
    if (p.role === 'user') {
      if (CODEX_HIDDEN.test(text)) return [];
      const images = pics.map((src, i) => ({ id: `${id}.img${i}`, kind: 'image', src, ts }));
      return text ? [...images, { id, kind: 'user', text, ts }] : images;
    }
    if (!text) return [];
    if (p.role === 'assistant') return [{ id, kind: 'text', text, ts }];
    return [];
  }
  if (p.type === 'reasoning') {
    const text = (p.summary || []).map(c => c.text || '').join('\n').trim();
    return text ? [{ id, kind: 'thinking', text: cut(text), ts }] : [];
  }
  if (p.type === 'local_shell_call' || (p.type === 'function_call' && toolName('codex', p.name) === 'Bash')) {
    return [{ id: p.call_id || id, kind: 'tool', name: 'Bash', input: { command: cut(codexCommandText(p.arguments ?? p.action)) }, ts }];
  }
  // A subagent (multi_agents spawn_agent: { message, items, agent_type, model, reasoning_effort, fork_context }). Its output names
  // the thread of the child (codexSpawnId); the app opens a tab for Task. The tool can come with a namespace ("ns.spawn_agent").
  if (p.type === 'function_call' && codexBaseName(p.name) === 'spawn_agent') {
    let a = p.arguments;
    if (typeof a === 'string') { try { a = JSON.parse(a); } catch { a = {}; } }
    const prompt = typeof a?.message === 'string' ? a.message : (Array.isArray(a?.items) ? a.items.map(x => x?.text || '').filter(Boolean).join('\n') : '');
    return [{ id: p.call_id || id, kind: 'tool', name: 'Task', input: { description: cut(String(a?.agent_type || 'Subagent')), prompt: cut(prompt) }, ts }];
  }
  // The checklist of Codex (update_plan: { explanation, plan: [{ step, status }] }) is TodoWrite in the app: a checklist card.
  if (p.type === 'function_call' && codexBaseName(p.name) === 'update_plan') {
    let a = p.arguments;
    if (typeof a === 'string') { try { a = JSON.parse(a); } catch { a = {}; } }
    const todos = (Array.isArray(a?.plan) ? a.plan : []).filter(x => typeof x?.step === 'string').map(x => ({ content: cut(x.step), status: ['pending', 'in_progress', 'completed'].includes(x.status) ? x.status : 'pending' }));
    return [{ id: p.call_id || id, kind: 'tool', name: 'TodoWrite', input: { todos }, ts }];
  }
  if (p.type === 'function_call') {
    // Any other tool keeps its arguments, in the field names of the app (view_image is Read with file_path). An MCP tool keeps its name.
    let args = p.arguments;
    if (typeof args === 'string') { try { args = JSON.parse(args); } catch { args = { arguments: args }; } }
    const name = toolName('codex', p.name || 'tool');
    const input = toolInput(name, Object.fromEntries(Object.entries(args && typeof args === 'object' ? args : {}).map(([k, v]) => [k, typeof v === 'string' ? cut(v) : JSON.stringify(v)])));
    return [{ id: p.call_id || id, kind: 'tool', name, input, ts }];
  }
  if (p.type === 'custom_tool_call') {
    const input = String(p.input || '');
    if (p.name === 'apply_patch' || input.startsWith('*** Begin Patch')) return [{ id: p.call_id || id, kind: 'tool', name: 'Edit', input: codexPatch(input), ts }];
    // The "exec" tool takes a small script that calls tools.exec_command({ cmd: "..." }): show the command.
    const cmd = input.match(/\bcmd:\s*("(?:[^"\\]|\\.)*")/)?.[1];
    let command = input;
    if (cmd) { try { command = JSON.parse(cmd); } catch {} }
    return [{ id: p.call_id || id, kind: 'tool', name: 'Bash', input: { command: cut(command) }, ts }];
  }
  if (p.type === 'function_call_output' || p.type === 'custom_tool_call_output') {
    let out = p.output;
    if (Array.isArray(out)) out = out.map(c => c.text || '').join('');
    if (typeof out === 'string' && out.startsWith('Script completed')) out = out.replace(/^Script completed\nWall time [^\n]*\nOutput:\n/, '');
    if (typeof out === 'string') { try { const j = JSON.parse(out); if (j && typeof j === 'object' && 'output' in j) out = j.output; } catch {} }
    else if (out && typeof out === 'object') out = out.content ?? out.output ?? JSON.stringify(out);
    const text = String(out ?? '');
    return [{ id: `${p.call_id}.out`, kind: 'result', tool: p.call_id, error: /^(?:error|Exited \(status [1-9])/.test(text), text: cut(text), images: [], ts }];
  }
  return [];
}

// The model, effort and context use of a Codex window, from the last lines of its rollout.
export function codexUsage(file) {
  let model = null, effort = null, window = null, used = null, rate = null;
  try {
    const lines = readFileSync(file, 'utf8').trimEnd().split('\n');
    for (let i = lines.length - 1; i >= 0 && (!model || used == null); i--) {
      let e; try { e = JSON.parse(lines[i]); } catch { continue; } if (!e || typeof e !== 'object') continue; // the last line can be half written
      if (!model && e.type === 'turn_context') { model = e.payload.model; effort = e.payload.effort || null; }
      if (used == null && e.type === 'event_msg' && e.payload?.type === 'token_count' && e.payload.info) {
        window = e.payload.info.model_context_window; used = e.payload.info.last_token_usage?.total_tokens ?? null;
        rate = e.payload.rate_limits || null;
      }
    }
  } catch {}
  if (!model) return null;
  const usage = { fiveHour: null, sevenDay: null, windows: [], model, modelId: model, effort,
    context: used != null && window ? { used_percentage: Math.min(100, (used / window) * 100), total_input_tokens: used, context_window_size: window } : null };
  // Codex names each limit by its window in minutes: 300 is 5 hours, 10080 is 7 days; a plan can have another (30 days on the free plan).
  for (const w of [rate?.primary, rate?.secondary]) {
    if (!w || w.used_percent == null) continue;
    const limit = { used_percentage: w.used_percent, resets_at: w.resets_at };
    if (w.window_minutes <= 360) usage.fiveHour = limit;
    else if (w.window_minutes === 10080) usage.sevenDay = limit;
    else usage.windows.push({ label: w.window_minutes % 1440 === 0 ? `${w.window_minutes / 1440} days` : `${Math.round(w.window_minutes / 60)} hours`, ...limit });
  }
  return usage;
}
