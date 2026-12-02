// Chat-only Antigravity, Hermes, Cursor, Grok, DeepSeek, OpenCode and Codex: a bridge between an ACP agent (JSON-RPC lines on
// stdio, protocol 1) and mttyd. The row of the agent in ACP_AGENTS (agents.js) names its program, its arguments and its rules.
// mttyd talks to it as it talks to `claude -p --input-format stream-json --output-format stream-json`: user messages and control
// requests in on stdin, stream events out on stdout. The bridge also writes the chat as a Claude-format transcript
// (MTTY_TRANSCRIPT_DIR/<session id>.jsonl) that mttyd follows. Facts: docs/ANTIGRAVITY.md.
// An agent with its own store that mttyd reads (Hermes: ~/.hermes/state.db) gets MTTY_AGY_NOTES_ONLY=1: the transcript
// then has only the replies to the slash commands of the bridge.
// Env: MTTY_ACP_AGENT (the kind: a key of ACP_AGENTS, default antigravity), MTTY_AGY_MODEL (a model id such as gemini-3.8-flash),
// MTTY_AGY_MODE (bypass: allow every action; acceptEdits, plan, auto: that mode of the agent, if it has it; else the app asks),
// MTTY_AGY_EFFORT (a thinking level: low, medium, high), MTTY_AGY_COMMAND (the program instead of the one of the row; the tests
// use a fake one), MTTY_AGY_ARGS (its arguments instead of the ones of the row, split as a shell splits words, with no shell),
// MTTY_AGY_RESUME (a session id: session/load continues it),
// MTTY_AGY_MODELS (a file: the bridge writes the model list there, for the model list of the app),
// MTTY_AGY_MCP (an MCP config file: its servers go to each session).
import { spawn } from 'node:child_process';
import { appendFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { basename, dirname, join, resolve } from 'node:path';
import { randomUUID } from 'node:crypto';
import { homedir, tmpdir } from 'node:os';
import { agyScheduleInput, knownTool, toolName } from './tools.js';
import { agyEndNotice, agySubagents, agyTaskEnds, agyTaskNotice } from './agy-subagents.js';
import { userAcpConfig } from './mcp.mjs';
import { ACP_AGENTS, acpSignIn } from './agents.js';
import { envFile, shellWords } from './text.js';


/** Pure: the Claude tool name and input of an ACP tool call. */
export function toolOf(call) {
  const raw = call.rawInput || call.args || {};
  const kind = call.kind || 'other';
  const path = call.locations?.[0]?.path || raw.Path || raw.AbsolutePath || raw.path || '';
  // Hermes sends its subagent tool as a command titled "delegate_task: 1 tasks: <goal>". The app shows Show Steps for Task.
  const title = String(call.title || '');
  if (/^delegate_task\b/.test(title)) return { name: 'Task', input: { description: title.replace(/^delegate_task:\s*/, '') } };
  // Antigravity starts a subagent with invoke_subagent ({ Role, Prompt }): the subagent runs on in the background.
  const questions = agyQuestions(call);
  if (questions) return { name: 'AskUserQuestion', input: { questions } };
  if (isAgySubagent(call)) return { name: 'Task', input: { description: String(raw.Role || 'Subagent'), prompt: String(raw.Prompt || '') } };
  // DeepSeek Harness sends kind "other" and the tool name as the title ("bash").
  const named = kind === 'other' && knownTool('acpTitle', title) && toolName('acpTitle', title);
  if (named) return { name: named, input: raw.path && !raw.file_path ? { ...raw, file_path: raw.path } : raw };
  // Antigravity: a command that runs past WaitMsBeforeAsync goes on as a background task. Its result names the task.
  if (isAgyTool(call, 'schedule')) return agySchedule(call, raw);
  if (isAgyTool(call, 'manage_task')) {
    const id = String(raw.TaskId || '');
    return String(raw.Action).toLowerCase() === 'kill' ? { name: 'KillShell', input: { shell_id: id } } : { name: 'BashOutput', input: { bash_id: id || 'all' } };
  }
  if (kind === 'execute') {
    const background = !!bgTask(call);
    return { name: 'Bash', input: { command: raw.CommandLine || raw.command || call.title || '', ...(raw.toolSummary && { description: String(raw.toolSummary) }), ...(background && { run_in_background: true }) } };
  }
  if (kind === 'edit' || (call.content || []).some(c => c.type === 'diff')) return editOf(call, raw, path);
  if (kind === 'read') return { name: 'Read', input: { file_path: path } };
  return { name: knownTool('acp', kind) ? toolName('acp', kind) : String(call.name || call.title || kind), input: raw };
}

const str = (...v) => { const s = v.find(x => typeof x === 'string'); return s === undefined ? '' : s; };

/**
 * Pure: an ACP edit call as Edit (old_string, new_string), Write (content: a new file, no old text) or MultiEdit (edits: one
 * pair for each diff block). The text comes from the diff blocks of the call, else from the raw input of the agent
 * (Antigravity TargetContent/ReplacementContent, OpenCode oldString/newString, Claude-style old_string/new_string).
 */
function editOf(call, raw, path) {
  const diffs = (call.content || []).filter(c => c.type === 'diff');
  const file_path = diffs[0]?.path || path;
  if (diffs.length > 1) {
    return { name: 'MultiEdit', input: { file_path, edits: diffs.map(d => ({ old_string: str(d.oldText), new_string: str(d.newText) })) } };
  }
  const d = diffs[0];
  const old = d ? d.oldText : [raw.TargetContent, raw.old_string, raw.OldString, raw.oldString].find(x => typeof x === 'string');
  const nextRaw = [d?.newText, raw.ReplacementContent, raw.new_string, raw.NewString, raw.newString, raw.Content, raw.content].find(x => typeof x === 'string');
  // The first event of an edit call can carry only the path: the diff comes in a later update with the same id.
  if (nextRaw === undefined && typeof old !== 'string') return { name: 'Edit', input: { file_path } };
  const next = str(nextRaw);
  if (typeof old !== 'string' || old === '') return { name: 'Write', input: { file_path, content: next } };
  return { name: 'Edit', input: { file_path, old_string: old, new_string: next } };
}

const SUBAGENT_POLL_MS = 3000;
const IDLE_FLUSH_MS = 1500;

/**
 * Pure: the questions of an Antigravity ask_question call in the shape of AskUserQuestion, or null. agy 1.5.13 sends
 * { questions: [{ question, options: [labels], is_multi_select }] }, leaves the call pending and writes the question as text.
 */
export function agyQuestions(call) {
  if (call.name !== 'ask_question' && !/^Run ask_question\b/.test(String(call.title || ''))) return null;
  const list = (call.rawInput || call.args || {}).questions;
  if (!Array.isArray(list) || !list.length) return null;
  const qs = list.filter(q => q && typeof q.question === 'string' && q.question.trim()).map(q => ({
    question: q.question.trim(), header: '', multiSelect: !!(q.is_multi_select ?? q.multiSelect),
    options: (Array.isArray(q.options) ? q.options : []).map(o => (typeof o === 'string' ? o : o?.label)).filter(l => typeof l === 'string' && l.trim()).map(label => ({ label: label.trim(), description: '' })),
  }));
  return qs.length ? qs : null;
}

/**
 * Pure: the plan text of an Antigravity plan artifact, or null. In plan mode agy 1.5.13 writes plan.md with write_file and
 * ArtifactMetadata.RequestFeedback true, then asks in text for an approval.
 */
export function agyPlan(call) {
  const raw = call.rawInput || call.args || {};
  return raw.ArtifactMetadata?.RequestFeedback === true && typeof raw.Content === 'string' && raw.Content.trim() ? raw.Content : null;
}

/** Pure: the text of the answers of the question form (AskUserQuestion updatedInput.answers: question -> label or labels). */
export function answerText(questions, answers) {
  return questions.map(q => {
    const a = [].concat(answers?.[q.question] ?? []).map(String).filter(Boolean);
    return `${q.question} ${a.length ? a.join(', ') : '(no answer)'}`;
  }).join('\n');
}

/** Pure: the ACP call is the Antigravity tool [name] (the name of its own transcript, or the title "Run <name>"). */
export const isAgyTool = (call, name) => call.name === name || new RegExp(`^Run ${name}\\b`).test(String(call.title || ''));

const BG_TASK = /running as a background task with task id: (\S+)/;

/**
 * Pure: the background task of a finished Antigravity command, { id, log } (log: the file of its output), or null. agy answers a
 * command that is still running after WaitMsBeforeAsync with "Tool is running as a background task with task id: <id>" and
 * "Task logs are available at: file://<path>". The same text starts the result of `schedule`.
 */
export function bgTask(call) {
  if (isAgyTool(call, 'schedule')) return null;
  const text = rawText(call);
  const id = BG_TASK.exec(text)?.[1];
  if (!id) return null;
  const log = /Task logs are available at: file:\/\/(\S+)/.exec(text)?.[1];
  return { id, log: log ? decodeURI(log) : null };
}

const rawText = call => {
  const out = call.rawOutput?.output;
  if (typeof out === 'string') return out;
  return (call.content || []).filter(c => c.type === 'content' && c.content?.type === 'text').map(c => c.content.text).join('');
};

/**
 * Pure: the Antigravity `schedule` tool ({ DurationSeconds, CronExpression, Prompt }) as CronCreate, the card of a scheduled job.
 */
function agySchedule(call, raw) {
  return { name: 'CronCreate', input: agyScheduleInput(raw, call.at || 0) };
}

/** Pure: the scheduled job of a `schedule` call, { id, next, after | cron }, or null for any other call. The id is the number
    of the task without the conversation part: "c1/task-263" gives "task263". */
export function agyJob(call) {
  if (!isAgyTool(call, 'schedule')) return null;
  const use = agySchedule(call, call.rawInput || call.args || {});
  const id = BG_TASK.exec(rawText(call))?.[1] || call.toolCallId;
  const base = { id: `task${String(id).split('/').pop().replace(/\D/g, '') || '0'}`, next: Number(use.input.next) || 0 };
  return use.input.recurring ? { ...base, cron: use.input.cron } : { ...base, after: use.input.after };
}

/** Pure: the ACP tool call starts an Antigravity subagent. */
export const isAgySubagent = call => call.name === 'invoke_subagent' || /^Run invoke_subagent\b/.test(String(call.title || ''));

/**
 * Pure: one tool_call or tool_call_update [u] on the call [prev] that the bridge has (undefined: none yet). Returns the merged
 * call, the tool_use to write (when the name or input changed, else null) and done (the call ended).
 */
export function toolStep(prev, u, now = 0) {
  const call = { ...(prev || {}), ...Object.fromEntries(Object.entries(u).filter(([, v]) => v !== undefined && v !== null)) };
  if (!call.at && now) call.at = now; // the time of the first update: a timer (schedule) counts from it
  const use = toolOf(call);
  const before = prev && toolOf(prev);
  const changed = !before || before.name !== use.name || JSON.stringify(before.input) !== JSON.stringify(use.input);
  return { call, use: changed ? use : null, done: call.status === 'completed' || call.status === 'failed' };
}

/** Pure: a tool call that only enters or leaves plan mode (Grok). The mode pill shows it; a card adds nothing. */
export const isPlanToggle = call => /^(Enter|Exit)PlanMode$/.test(String(call.rawInput?.variant || '')) || /^(enter|exit)_plan_mode$/.test(String(call.name || call.rawInput?.name || '')) || /^Plan mode (entered|exited)$/i.test(String(call.title || ''));

/** Pure: the ACP option for an answer of the app. "always" (the app sends updatedPermissions) picks allow_always when the agent has it. */
export function permissionPick(options, answer) {
  const allow = answer?.behavior === 'allow';
  const always = allow && Array.isArray(answer.updatedPermissions) && answer.updatedPermissions.length > 0;
  const kinds = allow ? (always ? ['allow_always', 'allow_once'] : ['allow_once']) : ['reject_once'];
  for (const k of kinds) { const o = options.find(x => x.kind === k); if (o) return o; }
  return options[allow ? 0 : options.length - 1];
}

/** Pure: the slash hints of an available_commands_update. */
export const commandHints = list => (list || []).filter(c => c?.name).map(c => ({ name: String(c.name).replace(/^\//, ''), description: String(c.description || '') }));

/**
 * Pure: the text of a JSON-RPC error of an ACP agent. "Internal error" alone says nothing: the reason is in data (Hermes:
 * data.details names a lost turn and the /discard command that frees the session).
 */
export function acpErrorText(err) {
  const d = err?.data;
  const why = typeof d === 'string' ? d : d && typeof d === 'object' ? d.details || d.message || d.error : null;
  const msg = String(err?.message || 'Error');
  return typeof why === 'string' && why.trim() && !msg.includes(why.trim()) ? `${msg}: ${why.trim()}` : msg;
}

/** Pure: the text of the result of a finished ACP tool call. */
export function resultText(call) {
  const job = agyJob(call);
  if (job) return job.cron ? `Scheduled recurring job ${job.id} (${job.cron})` : `Scheduled one-shot job ${job.id} (After ${job.after})`;
  const bg = bgTask(call);
  if (bg) return `Command running in background with ID: ${bg.id}.${bg.log ? ` Output is being written to: ${bg.log}` : ''}`;
  const out = call.rawOutput?.output;
  if (typeof out === 'string') return out.replace(/^Command exited with code \d+\.\s*(?:Command output:\s*)?/, '').trim();
  const diff = call.content?.find(c => c.type === 'diff');
  if (diff) return 'Applied';
  // DeepSeek Harness: the output as text content blocks.
  const text = (call.content || []).filter(c => c.type === 'content' && c.content?.type === 'text').map(c => c.content.text).join('');
  if (text) return text.trim();
  return call.status === 'failed' ? 'Failed' : '';
}

/**
 * Pure: the ACP mcpServers list (stdio servers: { name, command, args, env: [{ name, value }] }) of a Claude-style MCP config
 * ({ mcpServers: { <name>: { command, args, env } } }). [which] finds the full path of a bare command (ACP wants a path).
 */
export function acpMcpServers(config, which = c => c) {
  return Object.entries(config?.mcpServers || {}).filter(([, s]) => typeof s?.command === 'string').map(([name, s]) => ({
    name, command: which(s.command), args: Array.isArray(s.args) ? s.args.map(String) : [],
    env: Object.entries(s.env || {}).map(([k, v]) => ({ name: k, value: String(v) })),
  }));
}

/**
 * Pure: [list] with the phone server over HTTP from mttyd ([phone]: { url, headers }) when the agent takes HTTP MCP servers
 * ([http]: agentCapabilities.mcpCapabilities.http). Else the list stays: the phone runs as a stdio server.
 */
export function withHttpPhone(list, http, phone) {
  if (!http || !phone) return list;
  return list.map(s => (s.name === 'phone' ? { type: 'http', name: 'phone', url: phone.url, headers: Object.entries(phone.headers).map(([name, value]) => ({ name, value })) } : s));
}

/** Pure: the todos of TodoWrite (Claude Code) from the entries of an ACP plan update. */
export const planTodos = entries => (Array.isArray(entries) ? entries : []).filter(e => typeof e?.content === 'string')
  .map(e => ({ content: e.content, status: ['pending', 'in_progress', 'completed'].includes(e.status) ? e.status : 'pending' }));

/** Pure: the newest part of [text] that fits in [limit] bytes, cut at a character boundary (ACP terminal outputByteLimit). */
export function keepTail(text, limit) {
  const b = Buffer.from(text);
  if (b.length <= limit) return text;
  return tailText(b, limit);
}
// The last [limit] bytes of [b] as text, cut at a character boundary.
const tailText = (b, limit) => {
  let i = Math.max(0, b.length - limit);
  while (i < b.length && (b[i] & 0xc0) === 0x80) i++;
  return b.subarray(i).toString();
};

/**
 * The output of a client terminal: the newest [limit] bytes. A chunk is kept as it came (no copy of the whole output for each
 * chunk), and old chunks go once the newer ones hold [limit] bytes. text(max) joins only the chunks that the newest [max] bytes
 * need, so the live view of a long command costs the size of the view, not of the output. Bytes go in as they came, so a
 * character that two chunks split is whole in the text.
 */
export function tailBuffer(limit) {
  const parts = [];
  let bytes = 0, dropped = false;
  return {
    push(d) {
      let b = Buffer.isBuffer(d) ? d : Buffer.from(String(d));
      if (!b.length) return;
      if (b.length > limit) { b = Buffer.from(b.subarray(b.length - limit)); dropped = true; }
      parts.push(b);
      bytes += b.length;
      while (parts.length > 1 && bytes - parts[0].length >= limit) { bytes -= parts.shift().length; dropped = true; }
    },
    text(max = limit) {
      const want = Math.min(max, limit);
      const take = [];
      let n = 0;
      for (let i = parts.length - 1; i >= 0 && n < want; i--) { take.unshift(parts[i]); n += parts[i].length; }
      const b = take.length === 1 ? take[0] : Buffer.concat(take);
      return b.length > want ? tailText(b, want) : b.toString();
    },
    /** Output went: more came than [limit] bytes. */
    get truncated() { return dropped || bytes > limit; },
    get bytes() { return Math.min(bytes, limit); },
  };
}

/** The script that an agent runs as $BROWSER or xdg-open: it adds the link to the file of $MTTY_AUTH_URL_FILE. No path is in the text. */
export const OPENER_SCRIPT = '#!/bin/sh\nprintf \'%s\\n\' "$1" >> "$MTTY_AUTH_URL_FILE"\n';

/**
 * The program, the arguments and the env of the ACP agent [kind] (a key of ACP_AGENTS; unknown: antigravity). MTTY_AGY_COMMAND
 * and MTTY_AGY_ARGS of [env] override the row. A script of mttyd (agy.sh) runs through sh when it exists. A program from npm
 * (codex-acp) runs as `node <main file>` from the npm prefix ~/.local, so no PATH lookup and no npx. A program that ends in .js
 * or .mjs runs through node. The key files of the row (~/.config/mtty/<name>.env) and the env of the row come on top of [env];
 * $HOME in a value of the row is the home folder.
 */
export function agentSpawn(kind, env = process.env, { exists = existsSync, read = f => readFileSync(f, 'utf8'), node = process.execPath } = {}) {
  const row = ACP_AGENTS[kind] || ACP_AGENTS.antigravity;
  const home = env.HOME || homedir();
  const conf = join(home, '.config', 'mtty');
  const expand = v => String(v).replace(/\$HOME\b/g, home);
  const script = row.script && exists(join(conf, row.script)) ? join(conf, row.script) : null;
  const npmMain = row.npm ? join(home, '.local', 'lib', 'node_modules', row.npm.pkg, row.npm.main) : null;
  let command = env.MTTY_AGY_COMMAND || (script ? 'sh' : npmMain && exists(npmMain) ? npmMain : row.program);
  let args = env.MTTY_AGY_ARGS !== undefined ? shellWords(env.MTTY_AGY_ARGS) : [...(script && !env.MTTY_AGY_COMMAND ? [script] : []), ...row.args];
  if (/\.m?js$/.test(command)) { args = [command, ...args]; command = node; }
  const keys = {};
  for (const f of row.envFiles || []) { try { Object.assign(keys, envFile(read(join(conf, `${f}.env`)))); } catch {} }
  const extra = Object.fromEntries(Object.entries(row.env || {}).map(([k, v]) => [k, expand(v)]));
  const path = [...(row.path || []).map(expand), join(home, '.local', 'bin'), env.PATH || ''].filter(Boolean).join(':');
  return { command, args, env: { ...env, ...keys, ...extra, PATH: path } };
}

/**
 * Pure: the model choice of an ACP configOptions list (DeepSeek Harness), or null. A value can be a JSON list
 * ('["provider","model"]'): its id for the app is "provider/model", which mttyd accepts as a model name.
 */
export function modelOption(options) {
  const o = (options || []).find(x => x.category === 'model' && x.type === 'select');
  if (!o) return null;
  const idOf = v => { try { const a = JSON.parse(v); return Array.isArray(a) ? a.join('/') : String(v); } catch { return String(v); } };
  const flat = (o.options || []).flatMap(x => (x.options ? x.options.map(y => ({ ...y, group: x.name })) : [x]));
  return {
    id: o.id, current: idOf(o.currentValue),
    models: flat.map(x => ({ modelId: idOf(x.value), value: x.value, name: x.group ? `${x.group} · ${x.name}` : x.name })),
  };
}

const norm = v => String(v ?? '').toLowerCase().replace(/[^a-z0-9]/g, '');

/**
 * Pure: the modes of an ACP session (session/new or session/load result), or null. The agent names them in `modes`
 * (session/set_mode) or as a configOptions select of the category 'mode' (session/set_config_option).
 * Antigravity 1.5.13: default, accept-edits, auto, plan.
 */
export function modesOf(r) {
  const m = r?.modes;
  if (Array.isArray(m?.availableModes) && m.availableModes.length) return { config: null, current: m.currentModeId ?? null, ids: m.availableModes.map(x => String(x.id)) };
  const o = (r?.configOptions || []).find(x => x.category === 'mode' && x.type === 'select');
  if (o && Array.isArray(o.options) && o.options.length) return { config: o.id, current: o.currentValue ?? null, ids: o.options.map(x => String(x.value)) };
  return null;
}

/** Pure: the ACP mode id for a permission mode of the app (default, acceptEdits, plan, auto), or null when the agent has no such mode. */
export function acpMode(mode, modes) {
  if (!modes) return null;
  const want = norm(mode === 'manual' ? 'default' : mode);
  return modes.ids.find(id => norm(id) === want) ?? null;
}

/**
 * Pure: the plan switch of an agent that keeps plan mode in a configOptions select of [category] (Codex: collaboration_mode,
 * values default and plan), or null.
 */
export function planOptionOf(options, category) {
  const o = category && (options || []).find(x => x.category === category && x.type === 'select');
  if (!o || !Array.isArray(o.options)) return null;
  const values = o.options.map(x => String(x.value));
  return values.includes('plan') ? { id: o.id, current: o.currentValue ?? null, values } : null;
}

/** Pure: the ACP mode id for an app permission mode, through the mode names of the row of the agent ([alias]: OpenCode build). */
export const rowMode = (mode, modes, alias) => acpMode(alias?.[mode] || mode, modes);

/** Pure: the permission mode of the app for an ACP mode id (the reverse of acpMode). An unknown id is 'default'. */
export function appMode(id) {
  const n = norm(id);
  return { acceptedits: 'acceptEdits', plan: 'plan', auto: 'auto' }[n] || 'default';
}

/**
 * Pure: the context window of each model, from an ACP model list whose models carry it in _meta (Grok: totalContextTokens).
 * An agent that sends the window with usage_update (Antigravity, DeepSeek Harness) needs none of this.
 */
export function windowsOf(models) {
  return Object.fromEntries((models || []).filter(m => m?.modelId && m._meta?.totalContextTokens > 0).map(m => [m.modelId, m._meta.totalContextTokens]));
}

/**
 * Pure: the tokens in the context after one model call of Grok (its response_completed): the prompt of that call, cached or not.
 * Null when the update holds no usage.
 */
export function grokContextUsed(update) {
  const u = update?.usage;
  if (!u) return null;
  return (u.input_tokens || 0) + (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0);
}

const EFFORT_ORDER = ['low', 'medium', 'high', 'xhigh', 'max'];

/**
 * Pure: split a legacy flattened Antigravity model id ("gemini-4-neon-high") into { base, effort } when [models] contains
 * the base id ("gemini-4-neon"). Otherwise returns { base: id, effort: null }.
 */
export function splitModelEffort(id, models) {
  if (!id || !Array.isArray(models)) return { base: id || null, effort: null };
  if (models.some(m => m.modelId === id)) return { base: id, effort: null };
  const m = String(id).match(/^(.+)-(low|medium|high|xhigh|max)$/);
  if (m && models.some(x => x.modelId === m[1])) return { base: m[1], effort: m[2] };
  return { base: id, effort: null };
}

/**
 * Pure: canonical model catalog from an ACP session/new or session/load response.
 * When configOptions has a model select (Antigravity 1.5+, DeepSeek), prefer its clean base models (e.g. "gemini-4-neon",
 * "gemini-pro-orchestrator-neon") and derive exact per-model efforts from availableModels variants when present.
 * Orchestrator models have no effort suffix variants -> efforts: [] (picker hides effort automatically).
 */
export function acpModelCatalog(r) {
  const opt = modelOption(r?.configOptions);
  const eff = effortOption(r?.configOptions);
  const avail = Array.isArray(r?.models?.availableModels) ? r.models.availableModels : null;
  if (opt && opt.models.length) {
    const anyVariant = avail && opt.models.some(m => avail.some(a => EFFORT_ORDER.some(lv => a.modelId === `${m.modelId}-${lv}`)));
    const models = opt.models.map(m => {
      if (anyVariant) {
        const matched = EFFORT_ORDER.filter(lv => avail.some(a => a.modelId === `${m.modelId}-${lv}`));
        return { ...m, efforts: matched };
      }
      return { ...m, ...(eff && { efforts: eff.values }) };
    });
    return { modelConfig: opt.id, models, current: opt.current || null, effortOpt: eff };
  }
  const models = (avail || []).map(m => ({ modelId: m.modelId, name: m.name || m.modelId, ...(eff && { efforts: eff.values }) }));
  return { modelConfig: null, models, current: r?.models?.currentModelId || null, effortOpt: eff };
}

/** Pure: the thinking level choice of an ACP configOptions list (the category 'thought_level'), or null. */
export function effortOption(options) {
  const o = (options || []).find(x => x.category === 'thought_level' && x.type === 'select');
  if (!o || !Array.isArray(o.options) || !o.options.length) return null;
  return { id: o.id, current: o.currentValue ?? null, values: o.options.map(x => String(x.value)) };
}

/**
 * Pure: the value of [opt] for an effort level of the app, or null. A level above the top value (xhigh, max) takes the top value,
 * a level below the lowest (minimal) takes the lowest. The values are in order, low to high.
 */
export function effortValue(level, opt) {
  if (!opt) return null;
  const exact = opt.values.find(v => norm(v) === norm(level));
  if (exact) return exact;
  if (['xhigh', 'max', 'ultra'].includes(level)) return opt.values[opt.values.length - 1];
  if (['minimal', 'off'].includes(level)) return opt.values[0];
  return null;
}

/**
 * Pure: the ACP prompt of a message. An image goes as an image block only when the agent says it takes images
 * (promptCapabilities.image); else as a resource_link to the file, which every ACP agent takes. mttyd sends the path of its kept copy.
 */
/** The text of a file for embedded context: undefined when it is no file, null when it is binary or over 256 KB. */
function fileText(path) {
  try {
    const st = statSync(path);
    if (!st.isFile()) return undefined;
    if (st.size > 256 * 1024) return null;
    const buf = readFileSync(path);
    return buf.includes(0) ? null : buf.toString('utf8');
  } catch { return undefined; }
}

export function promptOf(content, caps = {}, read = p => readFileSync(p).toString('base64'), readText = fileText) {
  const prompt = [];
  for (const b of content || []) {
    if (b.type === 'text' && b.text) {
      prompt.push({ type: 'text', text: b.text });
      // An attached file is an "@/path" word (PROTOCOL-CHAT.md, Attachments). An agent with embeddedContext gets its text too;
      // the others get a link. A word that names no file stays only a word.
      for (const [, path] of b.text.matchAll(/(?:^|\s)@(\/[^\s]+)/g)) {
        const text = readText(path);
        if (text === undefined) continue;
        const uri = `file://${encodeURI(path)}`, name = path.split('/').pop();
        prompt.push(caps?.embeddedContext && text !== null ? { type: 'resource', resource: { uri, mimeType: 'text/plain', text } } : { type: 'resource_link', uri, name });
      }
    }
    if (b.type !== 'image' || b.source?.type !== 'path' || !b.source.path) continue;
    const mimeType = b.source.media_type || 'image/png', path = b.source.path;
    let data = null;
    if (caps?.image) { try { data = read(path); } catch {} }
    prompt.push(data ? { type: 'image', mimeType, data } : { type: 'resource_link', uri: `file://${encodeURI(path)}`, name: path.split('/').pop(), mimeType });
  }
  return prompt;
}

/**
 * Pure: the transcript lines (Claude format) of the replay of a resumed chat (the session/update messages that session/load
 * sends first). [line](type, message) makes one line. Chunks of one kind in a row are one message.
 */
export function replayLines(updates, line) {
  const lines = [];
  let cur = null; // { kind: 'user' | 'text' | 'thought', text }
  const end = () => {
    const t = cur?.text.trim();
    if (t) lines.push(cur.kind === 'user' ? line('user', { role: 'user', content: t })
      : line('assistant', { role: 'assistant', content: [cur.kind === 'text' ? { type: 'text', text: cur.text } : { type: 'thinking', thinking: t }] }));
    cur = null;
  };
  const tools = new Map();
  const kinds = { user_message_chunk: 'user', agent_message_chunk: 'text', agent_thought_chunk: 'thought' };
  for (const u of updates) {
    const kind = kinds[u.sessionUpdate];
    if (kind) {
      if (cur?.kind !== kind) { end(); cur = { kind, text: '' }; }
      cur.text += u.content?.text || '';
    } else if (u.sessionUpdate === 'tool_call' || u.sessionUpdate === 'tool_call_update') {
      end();
      const step = toolStep(tools.get(u.toolCallId), u);
      tools.set(u.toolCallId, step.call);
      if (step.use) lines.push(line('assistant', { role: 'assistant', content: [{ type: 'tool_use', id: u.toolCallId, name: step.use.name, input: step.use.input }] }));
      if (step.done) { tools.delete(u.toolCallId); lines.push(line('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: u.toolCallId, content: resultText(step.call), is_error: step.call.status === 'failed' }] })); }
    }
  }
  end();
  return lines;
}

/** The slash commands of a chat-only Antigravity window: the bridge answers them. */
export const SLASH = [
  ['model', 'Show or change the model'], ['new', 'Start a new conversation'], ['status', 'Show the model and the folder'], ['add-dir', 'Let the agent use one more folder'], ['help', 'Show the commands'],
].map(([name, description]) => ({ name, description }));

function main() {
  const out = o => process.stdout.write(JSON.stringify(o) + '\n');
  // The tools of mtty for the agent (MTTY_AGY_MCP: a Claude-style MCP config, now the browser of mtty-browser). Each session
  // gets them at its start. A bare command gets the path of /usr/local/bin, where mttyd puts its commands.
  const which = c => (c.includes('/') || !existsSync(`/usr/local/bin/${c}`) ? c : `/usr/local/bin/${c}`);
  // The enabled servers of the user (~/.config/mtty/agy-mcp.json, Settings, Agents, MCP) come after the tools of mtty.
  const mcpServers = (() => {
    let own = [];
    try { own = acpMcpServers(JSON.parse(readFileSync(process.env.MTTY_AGY_MCP, 'utf8')), which); } catch {}
    const mine = acpMcpServers(userAcpConfig(), which).filter(s => !own.some(o => o.name === s.name));
    return [...own, ...mine];
  })();
  // The phone tools of mttyd over HTTP for this chat, when the agent takes HTTP MCP servers (withHttpPhone).
  const phone = (() => {
    try {
      const token = readFileSync(join(process.env.HOME || '/root', '.config', 'mtty', 'token'), 'utf8').trim();
      return process.env.MTTY_SESSION && token ? { url: `http://127.0.0.1:${process.env.MTTY_PORT || '8767'}/mcp`, headers: { 'X-Mtty-Token': token, 'X-Mtty-Session': process.env.MTTY_SESSION } } : null;
    } catch { return null; }
  })();
  const servers = () => withHttpPhone(mcpServers, !!state.caps?.mcpHttp, phone);
  const dir = process.env.MTTY_TRANSCRIPT_DIR || join(tmpdir(), 'agy-chat');
  mkdirSync(dir, { recursive: true });
  const cwd = process.cwd();
  const state = { quiet: new Set(), session: null, transcript: null, model: process.env.MTTY_AGY_MODEL || null, models: [], bypass: process.env.MTTY_AGY_MODE === 'bypass', wantMode: process.env.MTTY_AGY_MODE === 'bypass' ? 'bypassPermissions' : process.env.MTTY_AGY_MODE || null, wantEffort: process.env.MTTY_AGY_EFFORT || null, busy: false, inFlight: 0, text: '', thought: '', waiting: new Map(), tools: new Map(), running: new Set(), queue: [], open: new Set(), watch: null, bg: new Map(), bgWatch: null, asks: new Map(), answered: new Set(), planId: `plan-${Date.now()}`, planShown: new Set() };
  // Each line carries the folder: the History list of mttyd reads it (chatHead).
  const line = (type, message) => ({ timestamp: new Date().toISOString(), isSidechain: false, type, uuid: randomUUID(), cwd, message });
  const note = (type, message) => { if (state.transcript) appendFileSync(state.transcript, JSON.stringify(line(type, message)) + '\n'); };
  const notesOnly = process.env.MTTY_AGY_NOTES_ONLY === '1';
  const log = notesOnly ? () => {} : note;
  const assistant = content => log('assistant', { role: 'assistant', content });
  const say = (user, text) => { note('user', { role: 'user', content: user }); note('assistant', { role: 'assistant', content: [{ type: 'text', text }] }); };
  const endLive = () => out({ type: 'assistant', message: { role: 'assistant', content: [] } }); // the live text ends: the transcript has it
  const flush = () => {
    if (state.thought.trim()) assistant([{ type: 'thinking', thinking: state.thought.trim() }]);
    if (state.text.trim()) assistant([{ type: 'text', text: state.text }]);
    if (state.thought || state.text) endLive();
    state.thought = ''; state.text = ''; state.liveBlock = false;
  };

  const kind = ACP_AGENTS[process.env.MTTY_ACP_AGENT] ? process.env.MTTY_ACP_AGENT : 'antigravity';
  const row = ACP_AGENTS[kind];
  const agentName = () => row.name;
  const spawned = agentSpawn(kind);
  // Sign-in over ACP (authenticate): an agent opens its sign-in page with $BROWSER or xdg-open. Both are a script here that
  // saves the link to a file, and the chat shows the link (signIn). The link can also come on stderr.
  const authDir = mkdtempSync(join(tmpdir(), 'mtty-acp-auth-'));
  const authUrlFile = join(authDir, 'url');
  // The folder goes with the bridge: each chat made one, and /tmp kept them all.
  process.on('exit', () => { try { rmSync(authDir, { recursive: true, force: true }); } catch {} });
  // A signal ends the bridge as before, through exit, so the folder goes then too.
  for (const sig of ['SIGTERM', 'SIGHUP', 'SIGINT']) process.once(sig, () => process.exit(128 + ({ SIGHUP: 1, SIGINT: 2, SIGTERM: 15 })[sig]));
  // The file goes to the script in an env var: a path in the text of a shell script would need quoting.
  writeFileSync(join(authDir, 'xdg-open'), OPENER_SCRIPT, { mode: 0o755 });
  const agentEnv = { ...spawned.env, MTTY_AUTH_URL_FILE: authUrlFile, BROWSER: join(authDir, 'xdg-open'), PATH: `${authDir}:${spawned.env.PATH}` };
  const agy = spawn(spawned.command, spawned.args, { cwd, env: agentEnv, stdio: ['pipe', 'pipe', 'pipe'] });
  let authErr = '';
  agy.stderr.on('data', d => { process.stderr.write(d); if (state.authing) authErr = (authErr + d).slice(-4000); });
  agy.on('exit', code => process.exit(code ?? 1));
  let seq = 0;
  const pending = new Map();
  const write = o => agy.stdin.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n');
  const call = (method, params) => new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); write({ id, method, params }); });

  /**
   * The agent is not signed in: try its sign-in methods of `initialize` (authMethods) in their order, but not one that needs a
   * terminal or an env var. A method that opens a page shows its link in the chat as live text. True: one method worked.
   */
  const signIn = async name => {
    for (const m of (state.authMethods || []).filter(x => !x.type || x.type === 'agent')) {
      state.authing = true; authErr = '';
      try { writeFileSync(authUrlFile, ''); } catch {}
      let shown = '';
      const poll = setInterval(() => {
        let url = '';
        try { url = readFileSync(authUrlFile, 'utf8').trim().split('\n').pop(); } catch {}
        url ||= authErr.match(/https:\/\/\S+/)?.[0] || '';
        if (!url || url === shown) return;
        shown = url;
        // The app opens its sign-in sheet with the link (mttyd puts it in `login` of the session).
        out({ type: 'system', subtype: 'auth', url, method: m.name || m.id });
      }, 500);
      try { await call('authenticate', { methodId: m.id }); return true; } catch {} finally { clearInterval(poll); state.authing = false; if (shown) out({ type: 'system', subtype: 'auth', url: null }); }
    }
    return false;
  };

  // The model list goes to a file: mttyd reads it for the model list of the app (there is no other way to ask agy for it).
  const saveModels = () => {
    const file = process.env.MTTY_AGY_MODELS;
    if (!file || !state.models.length) return;
    try {
      mkdirSync(dirname(file), { recursive: true });
      writeFileSync(file, JSON.stringify(state.models.map(m => ({
        id: m.modelId, name: m.name || m.modelId,
        ...(Array.isArray(m.efforts) ? { efforts: m.efforts } : state.effortOpt ? { efforts: state.effortOpt.values } : {}),
      }))));
    } catch {}
  };
  const applyConfigOptions = opts => {
    if (!Array.isArray(opts)) return false;
    const mOpt = modelOption(opts);
    const eOpt = effortOption(opts);
    const md = modesOf({ configOptions: opts });
    if (mOpt?.current) state.model = mOpt.current;
    state.effortOpt = eOpt;
    if (md && state.modes?.config) state.modes.current = md.current;
    const plan = planOptionOf(opts, row.planOption);
    if (plan) state.planOpt = plan;
    return !!(mOpt || eOpt !== undefined || md || plan);
  };
  // [resume]: session/load continues an earlier chat. The agent replays the old messages as updates first. A transcript that
  // has the chat skips them; a missing or empty one gets them (a chat begun in another client, or a lost file).
  const setModel = async id => {
    const split = splitModelEffort(id, state.models);
    const target = split.base || id;
    const res = state.modelConfig
      ? await call('session/set_config_option', { sessionId: state.session, configId: state.modelConfig, value: state.models.find(m => m.modelId === target)?.value ?? target })
      : await call('session/set_model', { sessionId: state.session, modelId: target });
    state.model = target;
    if (res?.configOptions) applyConfigOptions(res.configOptions);
    if (split.effort && state.effortOpt) await setEffort(split.effort).catch(() => {});
    return res;
  };
  // The permission mode that the app shows: bypass is the bridge's own (it allows every request), the others are modes of the agent.
  const shownMode = () => (state.bypass ? 'bypassPermissions' : state.planOpt?.current === 'plan' ? 'plan' : state.modes ? appMode(state.modes.current) : 'default');
  const writeMeta = () => {
    if (!notesOnly && state.transcript && state.model) {
      try { appendFileSync(state.transcript, JSON.stringify({ type: 'mtty-meta', model: state.model, effort: state.effortOpt?.current ?? null }) + '\n'); } catch {}
    }
  };
  const status = () => {
    writeMeta();
    out({ type: 'system', subtype: 'status', permissionMode: shownMode(), ...(state.model && { model: state.model }), effort: state.effortOpt?.current ?? null });
  };
  // A mode the agent does not have changes nothing: the status line tells the app the mode that holds.
  // When switching to Bypass, move the underlying ACP mode back to default so auto (sandbox) or plan does not stay stuck.
  const setMode = async mode => {
    state.wantMode = mode;
    state.bypass = mode === 'bypassPermissions';
    // Plan mode as a config option (Codex): on for plan, off for every other mode.
    const plan = state.planOpt;
    const planValue = mode === 'plan' ? 'plan' : 'default';
    if (plan && plan.current !== planValue && plan.values.includes(planValue)) {
      await call('session/set_config_option', { sessionId: state.session, configId: plan.id, value: planValue });
      plan.current = planValue;
    }
    const id = rowMode(state.bypass ? 'default' : mode === 'plan' && plan ? 'default' : mode, state.modes, row.modeAlias);
    if (id == null || id === state.modes.current) return;
    if (state.modes.config) await call('session/set_config_option', { sessionId: state.session, configId: state.modes.config, value: id });
    else await call('session/set_mode', { sessionId: state.session, modeId: id });
    state.modes.current = id;
  };
  const setEffort = async level => {
    state.wantEffort = level;
    const v = effortValue(level, state.effortOpt);
    if (v == null || v === state.effortOpt.current) return;
    const res = await call('session/set_config_option', { sessionId: state.session, configId: state.effortOpt.id, value: v });
    if (res?.configOptions) applyConfigOptions(res.configOptions);
    else state.effortOpt.current = v;
  };
  // Extra folders (/add-dir). ACP sets them only at session/new, session/load and session/resume, so /add-dir loads the session again.
  const extraDirs = [];
  const dirParams = () => (extraDirs.length ? { additionalDirectories: [...extraDirs] } : {});
  const startSession = async resume => {
    let r;
    if (resume) {
      state.loading = true;
      state.sent = true;
      const file = join(dir, `${resume}.jsonl`);
      let had = false;
      try { had = readFileSync(file, 'utf8').trim().length > 0; } catch {}
      // MTTY_AGY_REPLAY=1 (a switch from the terminal): the transcript misses the turns of the terminal, so the replay replaces it.
      state.replay = notesOnly || (had && process.env.MTTY_AGY_REPLAY !== '1') ? null : [];
      // session/resume (DeepSeek Harness) does not replay the chat; session/load does.
      try { r = await call(state.caps?.loadSession === false && state.caps?.sessionCapabilities?.resume ? 'session/resume' : 'session/load', { sessionId: resume, cwd, mcpServers: servers(), ...dirParams() }); } finally { state.loading = false; }
      state.session = resume;
      if (state.replay?.length) writeFileSync(file, replayLines(state.replay, line).map(l => JSON.stringify(l) + '\n').join(''));
      state.replay = null;
    } else {
      state.open.clear(); // the tabs of the old conversation stay as they are
      // /new: the agent frees the old session (session/close, where the agent has it: Antigravity, DeepSeek Harness).
      if (state.session && state.caps?.sessionCapabilities?.close) await call('session/close', { sessionId: state.session }).catch(() => {});
      r = await call('session/new', { cwd, mcpServers: servers(), ...dirParams() });
      state.session = r.sessionId;
    }
    state.modes = modesOf(r);
    state.planOpt = planOptionOf(r?.configOptions, row.planOption);
    const cat = acpModelCatalog(r);
    state.effortOpt = cat.effortOpt;
    state.modelConfig = cat.modelConfig;
    state.models = cat.models.length ? cat.models : state.models;
    state.windows = { ...state.windows, ...windowsOf(r?.models?.availableModels) };
    saveModels();
    const current = cat.current;
    if (state.model) {
      const split = splitModelEffort(state.model, state.models);
      if (split.effort && !state.wantEffort) state.wantEffort = split.effort;
      if (split.base && split.base !== current) await setModel(split.base).catch(() => {});
      else state.model = current || split.base;
    } else {
      state.model = current || state.model;
    }
    state.transcript = join(dir, `${basename(String(state.session))}.jsonl`);
    if (!notesOnly && (!resume || !existsSync(state.transcript))) writeFileSync(state.transcript, '');
    if (resume && !notesOnly) reopenSubagents();
    // The mode and the thinking level that the window was started with go to the new session too (a /new keeps them).
    if (state.wantMode) await setMode(state.wantMode).catch(() => {});
    if (state.wantEffort) await setEffort(state.wantEffort).catch(() => {});
    out({ type: 'system', subtype: 'init', session_id: state.session, model: state.model, permissionMode: shownMode(), ...(state.effortOpt?.current && { effort: state.effortOpt.current }), slash_commands: SLASH.map(s => s.name), tools: [], mcp_servers: servers().map(s => ({ name: s.name, status: 'connected' })) });
  };

  // Antigravity ACP supports mid-turn steering: sending session/prompt while a turn runs injects the message after the
  // active step instead of holding until turn end. Other ACP agents queue locally until the turn finishes.
  const canSteer = () => !!row.steer;
  const send = async message => {
    const prompt = promptOf(message.content, state.caps?.prompt);
    if (!prompt.length) { out({ type: 'result', subtype: 'success', is_error: false, result: '', session_id: state.session }); return; }
    if (state.busy && !canSteer()) { state.queue.push(message); return; }
    const steering = state.busy;
    state.busy = true;
    state.inFlight++;
    state.sent = true;
    if (!steering) state.planId = `plan-${Date.now()}`; // a plan of this turn gets its own card (unique after a resume too)
    clearTimeout(state.idleFlush); flush(); // flush any buffered text before the user message in transcript order
    // The message of the user goes into the transcript too: the chat shows it after a reload, and History takes its title from it.
    const said = prompt.filter(b => b.type === 'text').map(b => b.text).join('\n');
    if (said) log('user', { role: 'user', content: said });
    if (!steering) out({ type: 'stream_event', event: { type: 'message_start' } });
    let err = null, res = null;
    try {
      res = await call('session/prompt', { sessionId: state.session, prompt });
    } catch (e) {
      err = e;
    }
    state.inFlight = Math.max(0, state.inFlight - 1);
    if (state.inFlight > 0) return; // a newer steering prompt owns the active turn and will emit the final result
    flush();
    if (err) {
      out({ type: 'result', subtype: 'error', is_error: true, result: String(err.message || err), session_id: state.session });
    } else {
      // The context is what the last model call read: usage_update (Antigravity, DeepSeek Harness) or the last response_completed
      // (Grok) give it. The usage of a turn sums every call of it, so a turn with tool calls would count the context many times.
      // Grok puts the usage of the turn in _meta. DeepSeek Harness reports no usage here.
      const u = res?.usage || res?._meta?.usage || {};
      const ctx = state.ctx?.used;
      out({ type: 'assistant', message: { role: 'assistant', content: [], usage: ctx != null
        ? { input_tokens: ctx, cache_read_input_tokens: 0, cache_creation_input_tokens: 0, output_tokens: u.outputTokens || 0 }
        : { input_tokens: u.inputTokens || 0, cache_read_input_tokens: u.cachedReadTokens || 0, cache_creation_input_tokens: u.cachedWriteTokens || u.cacheCreationTokens || 0, output_tokens: u.outputTokens || 0 } } });
      out({ type: 'result', subtype: 'success', is_error: false, result: '', session_id: state.session, total_cost_usd: 0, usage: {}, stop_reason: res?.stopReason,
        ...((state.ctx?.size || state.windows?.[state.model]) && { modelUsage: { [state.model]: { contextWindow: state.ctx?.size || state.windows[state.model] } } }) });
      askOpen();
    }
    state.busy = false;
    state.running.clear();
    const next = state.queue.shift();
    if (next) send(next); // no gap: send sets busy at once, so a new message cannot pass the queue
  };

  const slash = async (name, args) => {
    const echo = `/${name}${args ? ` ${args}` : ''}`;
    try {
      if (name === 'new') { askClose(); await startSession(); say(echo, 'A new conversation started.'); }
      else if (name === 'model' && args) {
        const id = state.models.find(m => m.modelId === args.trim() || m.name === args.trim())?.modelId || args.trim();
        // setModel keeps the base model of a flattened id ("gemini-4-neon-high" sets gemini-4-neon and the level high).
        await setModel(id);
        status(); say(echo, `Model: ${state.model}`);
      } else if (name === 'model') say(echo, `**Models** (now ${state.model})\n\n${state.models.map(m => `- \`${m.modelId}\`: ${m.name}`).join('\n')}`);
      else if (name === 'status') say(echo, ['**Status**', '', `- Model: ${state.model}`, `- Session: \`${state.session}\``, `- Folder: \`${cwd}\``].join('\n'));
      else if (name === 'add-dir') {
        const dir = resolve(cwd, args.trim().replace(/^~(?=\/|$)/, homedir()));
        if (!state.caps?.sessionCapabilities?.additionalDirectories) say(echo, 'This agent cannot use more folders.');
        else if (!args.trim()) say(echo, `Give a folder: \`/add-dir ~/projects/other\`.${extraDirs.length ? `\n\nNow: ${extraDirs.map(d => `\`${d}\``).join(', ')}` : ''}`);
        else if (!existsSync(dir) || !statSync(dir).isDirectory()) say(echo, `No such folder: \`${dir}\``);
        else if (state.busy) say(echo, 'Wait for the reply to end, then add the folder.');
        else {
          if (!extraDirs.includes(dir)) extraDirs.push(dir);
          // A chat with no turn yet has nothing to load: it starts new. Otherwise load the same session with the new list.
          if (state.sent) await startSession(state.session); else await startSession();
          say(echo, `Folder added: \`${dir}\``);
        }
      }
      else if (name === 'help') say(echo, `**Commands**\n\n${SLASH.map(c => `- \`/${c.name}\`: ${c.description}`).join('\n')}`);
    } catch (e) { say(echo, `The command failed: ${e.message}`); }
    out({ type: 'result', subtype: 'success', is_error: false, result: '', session_id: state.session });
  };

  const control = m => {
    const r = m.request || {};
    if (r.subtype === 'slash') slash(r.command, r.args || '');
    if (r.subtype === 'interrupt' && state.busy) {
      write({ method: 'session/cancel', params: { sessionId: state.session } });
      for (const t of terms.values()) termKill(t); // a Stop ends the commands that the agent runs here too
      // ACP: every pending permission request gets the outcome "cancelled". The app card goes away too.
      for (const id of [...state.waiting.keys()]) {
        state.waiting.delete(id);
        write({ id: Number.isNaN(Number(id)) ? id : Number(id), result: { outcome: { outcome: 'cancelled' } } });
        out({ type: 'control_cancel_request', request_id: id });
      }
    }
    if (r.subtype === 'set_model' && r.model) setModel(r.model).catch(() => {}).then(status);
    if (r.subtype === 'set_permission_mode') setMode(r.mode).catch(() => {}).then(status);
    if (r.subtype === 'set_effort' && r.effort) setEffort(r.effort).catch(() => {}).then(status);
    out({ type: 'control_response', response: { subtype: 'success', request_id: m.request_id, response: {} } });
  };

  const onUpdate = u => {
    if (state.loading) { state.replay?.push(u); return; } // the replay of a resumed chat
    switch (u.sessionUpdate) {
      case 'agent_message_chunk': {
        const t = u.content?.text || '';
        if (state.thought) flushThought();
        state.text += t;
        if (!state.liveBlock) { state.liveBlock = true; out({ type: 'stream_event', event: { type: 'content_block_start', content_block: { type: 'text' } } }); }
        out({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: t } } });
        break;
      }
      case 'agent_thought_chunk': {
        const t = u.content?.text || '';
        if (state.text) { if (state.text.trim()) assistant([{ type: 'text', text: state.text }]); endLive(); state.text = ''; state.liveBlock = false; } // the text came first: write it before the thought
        state.thought += t;
        out({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'thinking_delta', thinking: t } } });
        break;
      }
      case 'tool_call': case 'tool_call_update': {
        // An update can bring the input (rawInput, title, locations) after the first tool_call, and a tool_call can come done.
        // The call keeps all fields it got; a changed input writes the tool_use again with the same id (the chat item updates).
        // agy marks an answered question done at the next turn: its card has the answer already.
        if (state.answered.has(u.toolCallId) || state.quiet.has(u.toolCallId)) break;
        const step = toolStep(state.tools.get(u.toolCallId), u, Date.now());
        if (isPlanToggle(step.call)) { state.quiet.add(u.toolCallId); state.tools.delete(u.toolCallId); break; }
        flush();
        state.tools.set(u.toolCallId, step.call);
        // A call that shows a client terminal: its output goes live to this card.
        for (const c of u.content || []) if (c.type === 'terminal') { const t = terms.get(c.terminalId); if (t) { t.tool = u.toolCallId; termLive(t); } }
        // A question that agy leaves pending: the form of the app opens when the turn ends (askOpen).
        const questions = agyQuestions(step.call);
        if (questions && !step.done) state.asks.set(u.toolCallId, { questions, shown: false });
        if (step.done) state.asks.delete(u.toolCallId);
        // A plan to approve: the approval card of the app opens when the turn ends, as ExitPlanMode of Claude Code.
        const plan = step.done && step.call.status === 'completed' && state.modes?.current === 'plan' ? agyPlan(step.call) : null;
        if (plan) state.asks.set(u.toolCallId, { plan, shown: false });
        if (step.use) assistant([{ type: 'tool_use', id: u.toolCallId, name: step.use.name, input: step.use.input }]);
        // The tool calls go to the transcript only: the stream says that one runs, so mttyd does not take a long tool for a
        // silent service (headless.js, trackTools).
        if (!step.done && !state.running.has(u.toolCallId)) { state.running.add(u.toolCallId); out({ type: 'system', subtype: 'tool_started', tool_use_id: u.toolCallId }); }
        if (step.done && state.running.delete(u.toolCallId)) out({ type: 'system', subtype: 'tool_ended', tool_use_id: u.toolCallId });
        if (step.done) {
          state.tools.delete(u.toolCallId);
          // The final result follows: no live output may come after it.
          for (const t of terms.values()) if (t.tool === u.toolCallId) { clearTimeout(t.timer); t.timer = null; t.tool = null; }
          if (liveTools.delete(u.toolCallId)) out({ type: 'tool_progress', tool_use_id: u.toolCallId, done: true });
          // A started Antigravity subagent works on after its call: the result says so in the words of Claude Code, so mttyd
          // and the app mark the tab as running. The tab ends with the notice of watchSubagents.
          // A command that went on as a background task, or a timer: the frames of Claude Code, so mttyd and the app list them
          // in the background tasks (headless.js, trackShells and trackCrons).
          const bg = step.call.status !== 'failed' && bgTask(step.call);
          if (bg && !state.bg.has(bg.id)) {
            state.bg.set(bg.id, { tool: u.toolCallId, command: String(toolOf(step.call).input.command || ''), at: step.call.at || Date.now() });
            out({ type: 'system', subtype: 'task_started', task_id: bg.id, tool_use_id: u.toolCallId, task_type: 'local_bash', is_backgrounded: true });
            watchTasks();
          }
          const job = step.call.status !== 'failed' && agyJob(step.call);
          if (job) {
            const taskId = BG_TASK.exec(rawText(step.call))?.[1];
            out({ type: 'system', subtype: 'cron_scheduled', id: job.id, ...(taskId && { task_id: taskId }), tool_use_id: u.toolCallId, once: !job.cron, next: job.next });
            if (taskId && !state.bg.has(taskId)) {
              state.bg.set(taskId, { tool: u.toolCallId, cronId: job.id, at: step.call.at || Date.now() });
              watchTasks();
            }
          }
          if (step.call.status !== 'failed' && isAgyTool(step.call, 'manage_task')) {
            const raw = step.call.rawInput || step.call.args || {};
            if (String(raw.Action).toLowerCase() === 'kill' && raw.TaskId) {
              const id = String(raw.TaskId);
              const task = state.bg.get(id);
              if (task) endTask(id, task, { status: 'stopped' });
              else out({ type: 'system', subtype: 'cron_cancelled', id });
            }
          }
          const sub = isAgySubagent(step.call) && step.call.status !== 'failed';
          if (sub) { state.open.add(u.toolCallId); watchSubagents(); }
          log('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: u.toolCallId, content: sub ? `Async agent launched: ${toolOf(step.call).input.description}` : resultText(step.call) || termText(step.call), is_error: step.call.status === 'failed' }] });
        }
        if (step.use || step.done) endLive();
        break;
      }
      // The checklist of the agent (Grok sends it; Antigravity and Cursor do not). The app shows TodoWrite as a checklist card:
      // one card for each turn, updated in place by the same id. Its result marks it as no longer pending.
      case 'plan': {
        flush();
        const id = state.planId;
        assistant([{ type: 'tool_use', id, name: 'TodoWrite', input: { todos: planTodos(u.entries) } }]);
        if (!state.planShown.has(id)) { state.planShown.add(id); log('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: id, content: 'Plan updated' }] }); }
        break;
      }
      case 'available_commands_update':
        // The slash commands of the agent: the hints of the app (the parser of mttyd keeps them).
        out({ type: 'system', subtype: 'commands', slash_commands: commandHints(u.availableCommands) });
        break;
      case 'config_option_update': {
        // Switching model can change available/active thinking levels (or remove thought_level for Orchestrator).
        if (applyConfigOptions(u.configOptions)) status();
        break;
      }
      case 'current_mode_update':
        // The agent changed its mode itself (plan mode ends): the pill of the app follows.
        if (state.modes && u.currentModeId) { state.modes.current = u.currentModeId; status(); }
        break;
      case 'usage_update':
        if (u.used >= 0 && u.size > 0) state.ctx = { used: u.used, size: u.size };
        break;
      case 'session_info_update':
        // The agent names the chat (Antigravity): History reads the title line of the transcript (`claudeTitle`).
        if (typeof u.title === 'string' && u.title.trim() && !notesOnly && state.transcript) appendFileSync(state.transcript, JSON.stringify({ type: 'ai-title', aiTitle: u.title.trim(), sessionId: state.session }) + '\n');
        break;
      default: break; // user_message_chunk, plan
    }
    // agy answers on its own when a subagent ends: text between turns, then a usage_update, and no turn end. The bridge
    // writes that text after a quiet second (or at the usage_update).
    if (!state.busy && (state.text || state.thought)) {
      clearTimeout(state.idleFlush);
      state.idleFlush = u.sessionUpdate === 'usage_update' ? null : setTimeout(flush, IDLE_FLUSH_MS);
      if (u.sessionUpdate === 'usage_update') flush();
    }
  };
  // The open Antigravity subagents (their tool call ids). agy ends a turn before its subagents end and tells the chat nothing
  // over ACP: the bridge reads the files of agy every 3 s (agy-subagents.js) and writes a notice for each subagent that ended.
  // No new turn starts: the results come with the next message of the user (a turn of its own would spend quota).
  const watchSubagents = () => {
    if (state.watch || !state.open.size) return;
    state.watch = setInterval(() => {
      for (const s of agySubagents(state.session)) {
        if (!s.done || !state.open.has(s.tool)) continue;
        state.open.delete(s.tool);
        note('user', { role: 'user', content: agyEndNotice(s) });
      }
      if (!state.open.size) { clearInterval(state.watch); state.watch = null; }
    }, SUBAGENT_POLL_MS);
  };
  // The background tasks of agy (a command past WaitMsBeforeAsync). agy tells the chat nothing over ACP when one ends: it writes
  // a message "Task id <id> finished|was canceled with result" to the files of the chat (agyTaskEnds). A Stop ends them all
  // ("user force cancellation"): agy cancels every task of the chat with its turn.
  const endTask = (id, task, e) => {
    state.bg.delete(id);
    if (task.cronId) {
      out({ type: 'system', subtype: 'cron_cancelled', id: task.cronId });
      return;
    }
    out({ type: 'system', subtype: 'task_notification', task_id: id, tool_use_id: task.tool, status: e.status });
    note('user', { role: 'user', content: agyTaskNotice(task, e) });
  };
  const watchTasks = () => {
    if (state.bgWatch || !state.bg.size) return;
    state.bgWatch = setInterval(() => {
      for (const e of agyTaskEnds(state.session)) {
        if (e.id === '*') {
          for (const [id, task] of [...state.bg.entries()]) {
            if (!e.at || !task.at || e.at + 1000 >= task.at) endTask(id, task, e);
          }
          continue;
        }
        const task = state.bg.get(e.id);
        if (task) endTask(e.id, task, e);
      }
      if (!state.bg.size) { clearInterval(state.bgWatch); state.bgWatch = null; }
    }, SUBAGENT_POLL_MS);
  };
  // A resumed chat: the subagents that it started and that have no notice yet are open again.
  const reopenSubagents = () => {
    let text = '';
    try { text = readFileSync(state.transcript, 'utf8'); } catch { return; }
    for (const s of agySubagents(state.session)) {
      if (s.tool && text.includes(`"tool_use_id":"${s.tool}"`) && !text.includes(`<tool-use-id>${s.tool}</tool-use-id>`)) state.open.add(s.tool);
    }
    watchSubagents();
  };
  const flushThought = () => { if (state.thought.trim()) assistant([{ type: 'thinking', thinking: state.thought.trim() }]); state.thought = ''; };

  // The questions of the turn that ended go to the app as the form of AskUserQuestion. After the result: a result clears the open
  // cards of mttyd. The answer comes back as the next message of the user, since agy ended the turn already.
  const askOpen = () => {
    for (const [id, a] of state.asks) {
      if (a.shown) continue;
      a.shown = true;
      out({ type: 'control_request', request_id: `ask-${id}`, request: a.plan
        ? { subtype: 'can_use_tool', tool_name: 'ExitPlanMode', input: { plan: a.plan }, permission_suggestions: [] }
        : { subtype: 'can_use_tool', tool_name: 'AskUserQuestion', input: { questions: a.questions }, permission_suggestions: [] } });
    }
  };
  // The card of a closed question ends too: a tool_use with no result spins for ever.
  const askClose = () => {
    if (!state.asks.size) return;
    for (const [id, a] of state.asks) {
      out({ type: 'control_cancel_request', request_id: `ask-${id}` });
      if (a.plan) continue; // the card of the plan file ended already
      state.tools.delete(id);
      state.answered.add(id);
      log('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: id, content: 'Answered in the chat' }] });
    }
    state.asks.clear();
    endLive();
  };
  const askAnswer = (id, response) => {
    const a = state.asks.get(id);
    if (!a) return;
    state.asks.delete(id);
    // An approved plan: agy leaves plan mode (to default: it asks before edits and commands) and goes on. No: it keeps planning,
    // and the user says what to change in a message.
    if (a.plan) {
      if (response?.behavior !== 'allow') return;
      setMode('manual').catch(() => {}).then(() => { status(); send({ role: 'user', content: [{ type: 'text', text: 'I approve the plan. Go ahead.' }] }); });
      return;
    }
    state.tools.delete(id);
    state.answered.add(id);
    const given = response?.behavior === 'allow' ? response.updatedInput?.answers : null;
    const text = given ? answerText(a.questions, given) : '';
    log('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: id, content: text || 'The user closed the questions without an answer', is_error: !text }] });
    endLive();
    if (text) send({ role: 'user', content: [{ type: 'text', text }] });
  };

  // Client terminals (ACP terminal/*): the agent asks the bridge to run a command (Grok does; Antigravity and Cursor run their
  // own). The bridge runs it in the folder of the chat, keeps the newest output up to outputByteLimit, and sends the output
  // live to the tool card of the call that shows the terminal (tool_progress; mttyd makes it a running result item).
  const terms = new Map(); // terminalId -> { proc, out (tailBuffer), exit, waits, tool, timer }
  let termSeq = 0;
  const liveTools = new Set(); // the tool cards that got live output: their end clears it (Grok releases the terminal first)
  const termLive = t => {
    if (!t.tool || t.timer) return;
    t.timer = setTimeout(() => { t.timer = null; if (!t.tool) return; liveTools.add(t.tool); out({ type: 'tool_progress', tool_use_id: t.tool, output: t.out.text(4000) }); }, 250);
  };
  const termCreate = p => {
    const env = { ...process.env, ...Object.fromEntries((p.env || []).map(e => [e.name, e.value])) };
    const where = { cwd: p.cwd || cwd, env };
    const proc = p.args?.length ? spawn(p.command, p.args, where) : spawn(p.command, { ...where, shell: true });
    const t = { proc, out: tailBuffer(p.outputByteLimit || 1_000_000), exit: null, waits: [], tool: null, timer: null };
    const add = d => { t.out.push(d); termLive(t); };
    const end = exit => { if (t.exit) return; t.exit = exit; termLive(t); for (const w of t.waits.splice(0)) w(exit); };
    proc.stdout.on('data', add); proc.stderr.on('data', add);
    proc.on('error', e => { add(`${e.message}\n`); end({ exitCode: 127, signal: null }); });
    proc.on('close', (code, signal) => end({ exitCode: code, signal: signal || null }));
    const id = `term-${++termSeq}`;
    terms.set(id, t);
    // Grok names no terminal in its tool call: the open command call whose command is in this one (else the newest) shows it.
    t.tool = termToolFor(p.command, p.args);
    return { terminalId: id };
  };
  const termToolFor = (command, args) => {
    const line = [command, ...(args || [])].join(' ');
    const open = [...state.tools.entries()].filter(([, c]) => c.kind === 'execute' || toolOf(c).name === 'Bash');
    const cmdOf = c => String(toolOf(c).input?.command || c._meta?.['x.ai/tool']?.input?.command || '');
    return (open.findLast(([, c]) => cmdOf(c) && line.includes(cmdOf(c))) || open.at(-1))?.[0] || null;
  };
  const termKill = t => { if (!t.exit) { try { t.proc.kill('SIGTERM'); } catch {} } };
  const terminal = (id, method, p) => {
    if (method === 'terminal/create') return write({ id, result: termCreate(p) });
    const t = terms.get(p.terminalId);
    if (!t) return write({ id, error: { code: -32602, message: `unknown terminal: ${p.terminalId}` } });
    if (method === 'terminal/output') return write({ id, result: { output: t.out.text(), truncated: t.out.truncated, ...(t.exit && { exitStatus: t.exit }) } });
    if (method === 'terminal/wait_for_exit') return t.exit ? write({ id, result: t.exit }) : t.waits.push(exit => write({ id, result: exit }));
    if (method === 'terminal/kill') { termKill(t); return write({ id, result: {} }); }
    if (method === 'terminal/release') { termKill(t); clearTimeout(t.timer); terms.delete(p.terminalId); return write({ id, result: {} }); }
    write({ id, error: { code: -32601, message: `unsupported: ${method}` } });
  };
  // The output of the terminal that a tool call shows: its result when the agent sends no text of its own.
  const termText = call => (call.content || []).filter(c => c.type === 'terminal').map(c => terms.get(c.terminalId)?.out.text() || '').join('').trim();

  const onRequest = (id, method, p) => {
    if (method.startsWith('terminal/')) return terminal(id, method, p);
    if (method !== 'session/request_permission') { write({ id, error: { code: -32601, message: `unsupported: ${method}` } }); return; }
    const allow = p.options?.find(o => o.kind === 'allow_once') || p.options?.[0];
    if (state.bypass) { write({ id, result: { outcome: { outcome: 'selected', optionId: allow?.optionId } } }); return; }
    const t = toolOf(p.toolCall || {});
    state.waiting.set(String(id), p.options || []);
    // An "always" option of the agent is the "always" button of the app: a suggestion that the answer sends back.
    const always = p.options?.some(o => o.kind === 'allow_always') ? [{ type: 'addRules', behavior: 'allow', destination: 'session', rules: [{ toolName: t.name }] }] : [];
    out({ type: 'control_request', request_id: String(id), request: { subtype: 'can_use_tool', tool_name: t.name, input: { ...t.input, description: p.toolCall?.title || '' }, permission_suggestions: always } });
  };

  const answer = m => {
    const id = String(m.response?.request_id);
    if (id.startsWith('ask-')) { askAnswer(id.slice(4), m.response?.response); return; }
    const options = state.waiting.get(id);
    if (!options) return;
    state.waiting.delete(id);
    const pick = permissionPick(options, m.response?.response);
    write({ id: Number.isNaN(Number(id)) ? id : Number(id), result: { outcome: pick ? { outcome: 'selected', optionId: pick.optionId } : { outcome: 'cancelled' } } });
  };

  createInterface({ input: agy.stdout }).on('line', line => {
    let m; try { m = JSON.parse(line); } catch { return; } if (!m || typeof m !== 'object') return;
    if (m.id !== undefined && m.method) onRequest(m.id, m.method, m.params || {});
    else if (m.id !== undefined) { const p = pending.get(m.id); pending.delete(m.id); if (p) (m.error ? p.rej(Object.assign(new Error(acpErrorText(m.error)), { code: m.error.code })) : p.res(m.result)); }
    else if (m.method === 'session/update') onUpdate(m.params?.update || {});
    // Grok: its usage and its retries come as its own notifications, its model list with the window sizes too.
    else if (m.method === '_x.ai/session_notification') {
      const u = m.params?.update || {};
      const used = u.sessionUpdate === 'response_completed' ? grokContextUsed(u) : null;
      if (used != null) state.ctx = { used, size: state.windows?.[state.model] || state.ctx?.size || 0 };
      if (u.sessionUpdate === 'retry_state' && u.type === 'retrying') out({ type: 'system', subtype: 'api_retry', attempt: u.attempt, max_retries: u.max_retries, retry_delay_ms: u.delay_ms || 0, error: u.reason });
    }
    else if (m.method === '_x.ai/models/update') state.windows = { ...state.windows, ...windowsOf(m.params?.availableModels) };
  });

  const backlog = [];
  const handle = m => {
    // A message that the user typed answers the open questions too: their forms close.
    if (m.type === 'user') { askClose(); send(m.message || {}); }
    else if (m.type === 'control_request') control(m);
    else if (m.type === 'control_response') answer(m);
  };
  createInterface({ input: process.stdin }).on('line', line => {
    let m; try { m = JSON.parse(line); } catch { return; } if (!m || typeof m !== 'object') return;
    if (state.session) handle(m); else backlog.push(m);
  });

  call('initialize', { protocolVersion: 1, clientCapabilities: { terminal: true } })
    .then(r => { state.authMethods = r?.authMethods || []; state.caps = { mcpHttp: !!r?.agentCapabilities?.mcpCapabilities?.http, loadSession: !!r?.agentCapabilities?.loadSession, sessionCapabilities: r?.agentCapabilities?.sessionCapabilities, prompt: r?.agentCapabilities?.promptCapabilities || {} }; })
    .then(() => startSession(process.env.MTTY_AGY_RESUME || null).catch(async e => {
      // ACP: -32000 is "authentication required". The agent signs in over ACP where it can, then the session starts.
      if ((e.code === -32000 || /auth|sign.?in|log.?in|api key/i.test(String(e.message))) && await signIn(agentName())) return startSession(process.env.MTTY_AGY_RESUME || null);
      throw e;
    }))
    .then(() => { for (const m of backlog.splice(0)) handle(m); })
    .catch(e => {
      const name = agentName();
      const signin = /auth|sign|login|log in|provider|api key/i.test(String(e.message));
      // The next step of each agent: the Sign In button under this error opens its sign-in page (AgentSignIn).
      const step = acpSignIn(kind);
      out({ type: 'result', subtype: 'error', is_error: true, result: signin ? step : `${name} did not start: ${e.message}` });
      setTimeout(() => process.exit(1), 300);
    });
}

if (import.meta.url === `file://${process.argv[1]}`) main();
