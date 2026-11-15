// Chat-only Codex: a bridge between `codex app-server` (JSON-RPC lines on stdio) and meowttyd.
// meowttyd talks to it as it talks to `claude -p --input-format stream-json --output-format stream-json`: user messages and control
// requests in on stdin, stream events out on stdout. So meowttyd reads a headless Codex with the code of a headless Claude Code.
// The bridge also writes the chat as a Claude-format transcript (MEOWTTY_TRANSCRIPT_DIR/<thread id>.jsonl) that meowttyd follows.
// Env: MEOWTTY_CODEX_MODEL, MEOWTTY_CODEX_EFFORT, MEOWTTY_CODEX_APPROVAL (untrusted | on-request | never), MEOWTTY_CODEX_RESUME (thread id).
import { execFile, spawn } from 'node:child_process';
import { appendFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { tmpdir } from 'node:os';
import { expandSlash, personalHints, personalSkills } from './skills.mjs';

/** Pure: the translation of one app-server item into transcript lines (Claude format). Exported for the tests. */
export function itemLines(item, phase, now = new Date().toISOString()) {
  const base = { timestamp: now, isSidechain: false };
  const assistant = (id, content) => ({ ...base, type: 'assistant', uuid: id, message: { role: 'assistant', content } });
  const result = (id, tool, text, error) => ({ ...base, type: 'user', uuid: `${id}.r`, message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: tool, content: text, is_error: !!error }] } });
  const done = phase === 'completed';
  switch (item.type) {
    case 'userMessage': {
      if (!done) return [];
      const text = (item.content || []).filter(c => c.type === 'text').map(c => c.text).join('\n');
      return text ? [{ ...base, type: 'user', uuid: item.id, message: { role: 'user', content: text } }] : [];
    }
    case 'agentMessage':
      return done && item.text?.trim() ? [assistant(item.id, [{ type: 'text', text: item.text }])] : [];
    case 'reasoning': {
      const text = [...(item.summary || []), ...(item.content || [])].join('\n').trim();
      return done && text ? [assistant(item.id, [{ type: 'thinking', thinking: text }])] : [];
    }
    case 'plan':
      return done && item.text?.trim() ? [assistant(item.id, [{ type: 'text', text: item.text }])] : [];
    case 'commandExecution': {
      const command = (item.commandActions?.[0]?.command) || item.command;
      if (!done) return [assistant(item.id, [{ type: 'tool_use', id: item.id, name: 'Bash', input: { command } }])];
      return [result(item.id, item.id, item.aggregatedOutput || (item.status === 'declined' ? 'Declined' : ''), item.exitCode ? true : item.status === 'failed' || item.status === 'declined')];
    }
    case 'fileChange': {
      if (!done) return [assistant(item.id, (item.changes || []).map((c, i) => ({ type: 'tool_use', id: `${item.id}.${i}`, name: 'Edit', input: { file_path: c.path, new_string: c.diff || '' } })))];
      const failed = item.status === 'failed' || item.status === 'declined';
      return (item.changes || []).map((c, i) => result(`${item.id}.${i}`, `${item.id}.${i}`, failed ? 'Not applied' : 'Applied', failed));
    }
    case 'mcpToolCall':
      if (!done) return [assistant(item.id, [{ type: 'tool_use', id: item.id, name: `mcp__${item.server}__${item.tool}`, input: item.arguments || {} }])];
      return [result(item.id, item.id, JSON.stringify(item.result ?? item.error ?? ''), !!item.error)];
    case 'webSearch':
      return done ? [] : [assistant(item.id, [{ type: 'tool_use', id: item.id, name: 'WebSearch', input: { query: item.query || '' } }])];
    default:
      return [];
  }
}

/** Pure: the rate limit event of the Claude stream for the windows of Codex. A window of other length than 5 h or 7 d keeps its own key. */
export function rateLimitEvent(limits) {
  const windows = {};
  for (const w of [limits?.primary, limits?.secondary].filter(Boolean)) {
    const mins = w.windowDurationMins || 0;
    const key = mins && mins <= 300 ? 'five_hour' : mins && mins <= 10080 ? 'seven_day' : `window_${mins}`;
    const label = mins >= 1440 ? `${Math.round(mins / 1440)} days` : mins >= 60 ? `${Math.round(mins / 60)} hours` : `${mins} minutes`;
    windows[key] = { utilization: (w.usedPercent || 0) / 100, resetsAt: w.resetsAt, label };
  }
  return { type: 'rate_limit_event', rate_limit_info: { unifiedWindows: windows } };
}

/** Pure: the can_use_tool request of the Claude stream for an approval request of the app-server. */
export function approvalRequest(method, params) {
  if (method === 'item/commandExecution/requestApproval') {
    const command = (params.command || '').replace(/^\/bin\/(?:ba)?sh -lc '([\s\S]*)'$/, '$1'); // the card shows the command, not the wrapper
    return { tool_name: 'Bash', input: { command, description: params.reason || '' }, suggestions: params.availableDecisions?.includes?.('acceptForSession') ? [{ type: 'addRules', behavior: 'allow', destination: 'session', rules: [{ toolName: 'Bash', ruleContent: command }] }] : [] };
  }
  if (method === 'item/fileChange/requestApproval') {
    return { tool_name: 'Edit', input: { file_path: params.grantRoot || '', description: params.reason || 'Codex wants to change files' }, suggestions: [] };
  }
  if (method === 'item/permissions/requestApproval') {
    return { tool_name: 'Permissions', input: { description: params.reason || 'Codex asks for more permissions' }, suggestions: [] };
  }
  return null;
}

/** Pure: the answer of the app-server to a request, from the answer of the app (a can_use_tool response). */
export function approvalAnswer(method, answer, params = {}) {
  const allow = answer?.behavior === 'allow';
  const session = allow && Array.isArray(answer.updatedPermissions) && answer.updatedPermissions.length > 0;
  if (method === 'item/permissions/requestApproval') return { permissions: allow ? params.permissions || {} : {}, scope: session ? 'session' : 'turn' };
  return { decision: allow ? (session ? 'acceptForSession' : 'accept') : 'decline' };
}

/** Pure: "/name args" for a skill of Codex becomes a skill item and the text "$name args". Null for any other text. */
export function skillCall(first, skills) {
  const m = first?.type === 'text' && first.text.trim().match(/^\/([\w:.-]+)(?:\s+([\s\S]*))?$/);
  const skill = m && skills.get(m[1]);
  if (!skill) return null;
  return { item: { type: 'skill', name: skill.name, path: skill.path }, text: { type: 'text', text: `$${skill.name}${m[2] ? ` ${m[2].trim()}` : ''}`, text_elements: [] } };
}

/** The slash commands of a chat-only Codex window: the bridge answers them. */
export const SLASH = [
  ['model', 'Show or change the model'], ['effort', 'Show or change the reasoning effort'], ['compact', 'Summarise the conversation to free context'],
  ['review', 'Review the uncommitted changes'], ['init', 'Write an AGENTS.md for this project'], ['new', 'Start a new conversation'],
  ['status', 'Show the model, folder and limits'], ['diff', 'Show the changes of the folder'], ['mcp', 'List the MCP servers'],
  ['resume', 'Open an earlier conversation'], ['help', 'Show the commands'],
].map(([name, description]) => ({ name, description }));

const INIT_PROMPT = 'Create an AGENTS.md file in the root of this repository that tells contributors how it is built: the structure, the commands to build and test, the style rules. Keep it short and base it on the files you read.';

const APPROVAL_OF_MODE = { default: 'on-request', manual: 'on-request', acceptEdits: 'on-request', plan: 'on-request', auto: 'on-request', bypassPermissions: 'never' };

function main() {
  const out = o => process.stdout.write(JSON.stringify(o) + '\n');
  const dir = process.env.MEOWTTY_TRANSCRIPT_DIR || join(tmpdir(), 'codex-chat');
  mkdirSync(dir, { recursive: true });
  const cwd = process.cwd();
  const state = { expanded: new Map(), personal: new Map(), skills: new Map(), thread: null, turn: null, model: process.env.MEOWTTY_CODEX_MODEL || null, effort: process.env.MEOWTTY_CODEX_EFFORT || null, approval: process.env.MEOWTTY_CODEX_APPROVAL || 'on-request', transcript: null, started: new Set(), liveBlock: false, queue: [], starting: null, results: 0, waiting: new Map(), contextWindow: null };
  const log = lines => { if (state.transcript) for (const l of lines) appendFileSync(state.transcript, JSON.stringify(l) + '\n'); };

  const say = (user, text) => {
    const stamp = new Date().toISOString();
    log([{ timestamp: stamp, isSidechain: false, type: 'user', uuid: randomUUID(), message: { role: 'user', content: user } },
      { timestamp: stamp, isSidechain: false, type: 'assistant', uuid: randomUUID(), message: { role: 'assistant', content: [{ type: 'text', text }] } }]);
  };

  const server = spawn('codex', ['app-server'], { cwd, stdio: ['pipe', 'pipe', 'inherit'] });
  server.on('exit', code => process.exit(code ?? 1));
  let seq = 0;
  const pending = new Map();
  const write = o => server.stdin.write(JSON.stringify(o) + '\n');
  const call = (method, params) => new Promise((res, rej) => { const id = ++seq; pending.set(id, { res, rej }); write({ id, method, params }); });

  const startThread = async ({ fresh = false } = {}) => {
    const common = { cwd, approvalPolicy: state.approval, sandbox: 'danger-full-access', ...(state.model ? { model: state.model } : {}) };
    const resume = fresh ? null : process.env.MEOWTTY_CODEX_RESUME;
    const r = resume ? await call('thread/resume', { threadId: resume, ...common }) : await call('thread/start', common);
    state.thread = r.thread.id;
    state.model = r.model || r.thread.model || state.model || 'codex';
    state.effort = state.effort || r.reasoningEffort || null;
    state.transcript = join(dir, `${state.thread}.jsonl`);
    if (!resume) writeFileSync(state.transcript, '');
    // The skills of Codex are the hints of the app: "/name" in the box. Codex runs one with a skill item and "$name" in the text.
    state.skills.clear();
    state.personal = personalSkills(cwd);
    try { for (const e of (await call('skills/list', { cwds: [cwd] })).data || []) for (const k of e.skills || []) if (k.enabled !== false && k.name) state.skills.set(k.name, k); } catch { /* an older Codex has no skills/list */ }
    out({ type: 'system', subtype: 'init', session_id: state.thread, model: state.model, effort: state.effort, permissionMode: state.approval === 'never' ? 'bypassPermissions' : 'default', slash_commands: [...state.skills.values()].map(k => ({ name: k.name, description: k.interface?.shortDescription || k.description || '' })).concat(personalHints(state.personal, new Set([...state.skills.keys(), ...SLASH.map(s => s.name)]))) });
    call('account/rateLimits/read', {}).then(r => r?.rateLimits && out(rateLimitEvent(r.rateLimits))).catch(() => {});
  };

  const inputOf = message => {
    const input = [];
    for (const b of message.content || []) {
      if (b.type === 'text' && b.text) input.push({ type: 'text', text: b.text, text_elements: [] });
      if (b.type === 'image' && b.source?.type === 'base64') {
        const path = join(dir, `${randomUUID()}.${(b.source.media_type || 'image/png').split('/')[1] || 'png'}`);
        writeFileSync(path, Buffer.from(b.source.data, 'base64'));
        input.push({ type: 'localImage', path });
      }
    }
    return input;
  };

  const send = async message => {
    const input = inputOf(message);
    if (!input.length) return;
    const skill = skillCall(input[0], state.skills);
    if (skill) { input[0] = skill.text; input.unshift(skill.item); }
    else if (input[0]?.type === 'text') { // a skill of Claude Code: its text goes to Codex, the chat shows the "/name"
      const shown = input[0].text;
      const text = expandSlash(shown, state.personal, new Set([...state.skills.keys(), ...SLASH.map(s => s.name)]));
      if (text) { input[0] = { type: 'text', text, text_elements: [] }; state.expanded.set(text, shown); }
    }
    while (state.starting) await state.starting.catch(() => {}); // a turn is starting: wait for its id, then steer
    if (state.turn) { await call('turn/steer', { threadId: state.thread, expectedTurnId: state.turn, input }).catch(e => { if (/cannot steer/i.test(String(e.message))) state.queue.push(message); else out({ type: 'result', subtype: 'error', is_error: true, result: String(e.message || e) }); }); return; }
    out({ type: 'stream_event', event: { type: 'message_start' } });
    const start = call('turn/start', { threadId: state.thread, input, approvalPolicy: state.approval, ...(state.model ? { model: state.model } : {}), ...(state.effort ? { effort: state.effort } : {}) }).then(r => { state.turn = r.turn.id; });
    state.starting = start;
    try { await start; } catch (e) { out({ type: 'result', subtype: 'error', is_error: true, result: String(e.message || e) }); } finally { if (state.starting === start) state.starting = null; }
  };

  const slash = async (name, args) => {
    const echo = `/${name}${args ? ` ${args}` : ''}`;
    try {
      if (name === 'compact') { say(echo, 'Compacting the conversation.'); out({ type: 'stream_event', event: { type: 'message_start' } }); await call('thread/compact/start', { threadId: state.thread }); const seen = state.results; setTimeout(() => { if (!state.turn && state.results === seen) out({ type: 'result', subtype: 'success', is_error: false, result: '', session_id: state.thread }); }, 4000); return; } // the compaction is a turn: its end is the result
      if (name === 'review') { log([{ timestamp: new Date().toISOString(), isSidechain: false, type: 'user', uuid: randomUUID(), message: { role: 'user', content: echo } }]); out({ type: 'stream_event', event: { type: 'message_start' } }); await call('review/start', { threadId: state.thread, target: { type: 'uncommittedChanges' }, delivery: 'inline' }); return; }
      if (name === 'init') return void send({ content: [{ type: 'text', text: INIT_PROMPT }] });
      if (name === 'new') { await startThread({ fresh: true }); say(echo, 'A new conversation started.'); return; }
      if (name === 'model' && args) { state.model = args.trim(); say(echo, `Model for the next message: ${state.model}`); return; }
      if (name === 'model') { const r = await call('model/list', {}); const names = (r.data || []).map(x => `- \`${x.id || x.model}\`${x.displayName ? `: ${x.displayName}` : ''}`); say(echo, `**Models** (now ${state.model})\n\n${names.join('\n') || 'none'}`); return; }
      if (name === 'effort' && args) { state.effort = args.trim(); say(echo, `Effort for the next message: ${state.effort}`); return; }
      if (name === 'effort') { say(echo, `Effort: ${state.effort || 'default'}`); return; }
      if (name === 'status') { say(echo, ['**Status**', '', `- Model: ${state.model}${state.effort ? `, effort ${state.effort}` : ''}`, `- Approval: ${state.approval}`, `- Thread: \`${state.thread}\``, `- Folder: \`${cwd}\``].join('\n')); return; }
      if (name === 'diff') { const run = a => new Promise(done => execFile('git', a, { cwd, timeout: 8000 }, (e, o, er) => done((o || er || e?.message || '').trim()))); const status = await run(['status', '-sb']); if (/not a git repository/i.test(status)) { say(echo, 'This folder is not a git repository.'); return; } const stat = await run(['diff', '--stat', 'HEAD']); say(echo, `**Changes**\n\n\`\`\`\n${status}\n\n${stat || 'No change since the last commit.'}\n\`\`\``); return; }
      if (name === 'mcp') { const r = await call('mcpServerStatus/list', {}); const rows = (r.data || []).map(x => `- ${x.name}: ${x.authStatus || x.status || 'ready'}, ${(x.tools && Object.keys(x.tools).length) || 0} tools`); say(echo, `**MCP servers**\n\n${rows.join('\n') || 'none'}`); return; }
      if (name === 'resume') { say(echo, 'Open History in the drawer to resume an earlier chat.'); return; }
      if (name === 'help') { say(echo, `**Commands**\n\n${SLASH.map(c => `- \`/${c.name}\`: ${c.description}`).join('\n')}`); return; }
    } catch (e) { say(echo, `The command failed: ${e.message}`); out({ type: 'result', subtype: 'error', is_error: false, result: '', session_id: state.thread }); }
  };

  const control = m => {
    const r = m.request || {};
    if (r.subtype === 'slash') slash(r.command, r.args || '');
    // An interrupt ends the turn but leaves its commands running as background terminals (Codex does that on purpose):
    // Stop in the app must also end the command that runs, so the clean follows, as /stop does in the Codex terminal.
    // It ends every background terminal of the chat. Was: Stop ended the turn and a long command ran on.
    if (r.subtype === 'interrupt' && (state.turn || state.starting)) {
      // A turn that is still starting has no id yet: wait for it.
      (state.starting ? state.starting.catch(() => {}) : Promise.resolve()).then(() => {
        if (!state.turn) return;
        call('turn/interrupt', { threadId: state.thread, turnId: state.turn }).catch(() => {});
        call('thread/backgroundTerminals/clean', { threadId: state.thread }).catch(() => {});
      });
    }
    if (r.subtype === 'set_model' && r.model) state.model = r.model;
    if (r.subtype === 'set_effort' && r.effort) state.effort = r.effort;
    if (r.subtype === 'set_permission_mode') state.approval = APPROVAL_OF_MODE[r.mode] || 'on-request';
    out({ type: 'control_response', response: { subtype: 'success', request_id: m.request_id, response: {} } });
  };

  const onNotification = (method, p) => {
    switch (method) {
      case 'turn/started': state.turn = p.turn.id; out({ type: 'stream_event', event: { type: 'message_start' } }); break;
      case 'item/started': log(itemLines(p.item, 'started')); break;
      case 'item/agentMessage/delta':
        if (!state.liveBlock) { state.liveBlock = true; out({ type: 'stream_event', event: { type: 'content_block_start', content_block: { type: 'text' } } }); }
        out({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: p.delta } } });
        break;
      case 'item/reasoning/summaryTextDelta': case 'item/reasoning/textDelta':
        out({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'thinking_delta', thinking: p.delta } } });
        break;
      case 'item/completed':
        state.liveBlock = false;
        if (p.item.type === 'userMessage') { // the chat shows "/name args", not the text of the skill
          const sent = (p.item.content || []).filter(x => x.type === 'text').map(x => x.text).join('\n');
          if (state.expanded.has(sent)) p.item = { ...p.item, content: [{ type: 'text', text: state.expanded.get(sent) }] };
        }
        log(itemLines(p.item, 'completed'));
        out({ type: 'assistant', message: { role: 'assistant', content: [] } }); // the live text of the stream ends here: the transcript has the item
        break;
      case 'thread/tokenUsage/updated': {
        const last = p.tokenUsage?.last || {};
        state.contextWindow = p.tokenUsage?.modelContextWindow || state.contextWindow;
        out({ type: 'assistant', message: { role: 'assistant', content: [], usage: { input_tokens: last.inputTokens || 0, cache_read_input_tokens: 0, cache_creation_input_tokens: 0, output_tokens: last.outputTokens || 0 } } });
        break;
      }
      case 'account/rateLimits/updated': if (p.rateLimits) out(rateLimitEvent(p.rateLimits)); break;
      case 'turn/completed': {
        const failed = p.turn.status === 'failed';
        state.turn = null; state.liveBlock = false; state.results++;
        const queued = state.queue.shift(); // a message that a compaction or review could not take
        if (queued) setTimeout(() => send(queued), 100);
        out({ type: 'result', subtype: failed ? 'error' : 'success', is_error: failed, result: failed ? String(p.turn.error?.message || 'The turn failed') : '', total_cost_usd: 0, usage: {}, modelUsage: state.contextWindow ? { [state.model]: { contextWindow: state.contextWindow } } : undefined, session_id: state.thread });
        break;
      }
      default: if (process.env.MEOWTTY_CODEX_DEBUG) process.stderr.write(`notification ${method} ${JSON.stringify(p).slice(0, 200)}\n`); break;
    }
  };

  const onServerRequest = (id, method, p) => {
    if (method === 'item/tool/requestUserInput') {
      // A question of Codex: the form of the app (AskUserQuestion).
      const questions = (p.questions || []).map(q => ({ question: q.question || q.header || '', header: (q.header || q.id || '').slice(0, 12), multiSelect: false, options: (q.options || []).map(o => ({ label: o.label, description: o.description || '' })), id: q.id }));
      state.waiting.set(String(id), { id, method, questions });
      out({ type: 'control_request', request_id: String(id), request: { subtype: 'can_use_tool', tool_name: 'AskUserQuestion', input: { questions }, permission_suggestions: [] } });
      return;
    }
    if (method === 'mcpServer/elicitation/request') { write({ id, result: { action: 'decline' } }); return; } // a form of an MCP server: not shown in the app
    const req = approvalRequest(method, p);
    if (!req) { write({ id, error: { code: -32601, message: `unsupported: ${method}` } }); return; }
    state.waiting.set(String(id), { id, method, params: p });
    out({ type: 'control_request', request_id: String(id), request: { subtype: 'can_use_tool', tool_name: req.tool_name, input: req.input, permission_suggestions: req.suggestions } });
  };

  const answer = m => {
    const key = String(m.response?.request_id);
    const w = state.waiting.get(key);
    if (!w) return;
    state.waiting.delete(key);
    const id = w.id; // the id as the server sent it (number or string)
    const a = m.response?.response || {};
    if (w.method === 'item/tool/requestUserInput') {
      const given = a.updatedInput?.answers || {};
      const answers = {};
      for (const q of w.questions) answers[q.id] = { answers: [].concat(given[q.question] ?? given[q.id] ?? []).map(String) };
      write({ id, result: { answers } });
    } else write({ id, result: approvalAnswer(w.method, a, w.params) });
  };

  createInterface({ input: server.stdout }).on('line', line => {
    let m; try { m = JSON.parse(line); } catch { return; }
    if (m.id !== undefined && m.method) onServerRequest(m.id, m.method, m.params || {});
    else if (m.id !== undefined) { const p = pending.get(m.id); pending.delete(m.id); if (p) (m.error ? p.rej(new Error(m.error.message)) : p.res(m.result)); }
    else if (m.method) onNotification(m.method, m.params || {});
  });

  // A message that arrives before the thread exists waits here: the app can send as soon as the window shows.
  const backlog = [];
  const handle = m => {
    if (m.type === 'user') send(m.message || {});
    else if (m.type === 'control_request') control(m);
    else if (m.type === 'control_response') answer(m);
  };
  createInterface({ input: process.stdin }).on('line', line => {
    let m; try { m = JSON.parse(line); } catch { return; }
    if (state.thread) handle(m); else backlog.push(m);
  });

  // experimentalApi: for thread/backgroundTerminals/clean (Stop).
  call('initialize', { clientInfo: { name: 'meowtty', title: 'MeowTTY', version: '1' }, capabilities: { experimentalApi: true } })
    .then(() => { write({ method: 'initialized' }); return startThread(); })
    .then(() => { for (const m of backlog.splice(0)) handle(m); })
        .catch(e => {
      const signin = /auth|sign|login|log in|unauthor/i.test(String(e.message));
      out({ type: 'result', subtype: 'error', is_error: true, result: signin ? 'Codex is not signed in. Turn off chat only in Settings, Chat, start a Codex session and sign in there.' : `Codex did not start: ${e.message}` });
      setTimeout(() => process.exit(1), 300); // the last line leaves the pipe first
    });
}

if (import.meta.url === `file://${process.argv[1]}`) main();
