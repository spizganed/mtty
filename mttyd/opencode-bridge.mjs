// Chat-only OpenCode: a bridge between `opencode serve` (HTTP and server-sent events) and mttyd.
// mttyd talks to it as it talks to `claude -p --input-format stream-json --output-format stream-json`: user messages and control
// requests in on stdin, stream events out on stdout. The chat is in the database of OpenCode (the same as the terminal): mttyd
// reads it in both modes. The bridge writes only its notes to MTTY_TRANSCRIPT_DIR/<session id>.jsonl, as codex-bridge.mjs does.
// Env: MTTY_OPENCODE_MODEL (provider/model), MTTY_OPENCODE_EFFORT (a variant), MTTY_OPENCODE_RESUME (session id), MTTY_OPENCODE_MODE (a permission mode: plan is the plan agent, the others build).
import { spawn } from 'node:child_process';
import { appendFileSync, mkdirSync, readFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { createInterface } from 'node:readline';
import { basename, join } from 'node:path';
import { randomBytes, randomUUID } from 'node:crypto';
import { tmpdir } from 'node:os';
import { expandSlash, personalHints, personalSkills } from './skills.mjs';
import { toolName } from './tools.js';


/** Pure: the file parts of OpenCode for the image blocks of a message (mttyd sends the path of its kept copy). The shape is the one OpenCode stores. */
export function filesOf(content) {
  return (content || []).filter(b => b.type === 'image' && b.source?.type === 'path' && b.source.path)
    .map(b => ({ mime: b.source.media_type || 'image/png', name: b.source.path.split('/').pop(), source: { type: 'uri', uri: `file://${encodeURI(b.source.path)}` } }));
}

/** Pure: the can_use_tool request of the Claude stream for a permission request of OpenCode. */
export function permissionRequest(req) {
  const what = (req.resources || []).join(', ');
  const action = req.action || 'permission';
  if (action === 'shell' || action === 'bash') return { tool_name: 'Bash', input: { command: what, description: req.message || '' }, suggestions: [] };
  if (['edit', 'write', 'read'].includes(action)) return { tool_name: toolName('opencode', action), input: { file_path: what, description: req.message || '' }, suggestions: [] };
  return { tool_name: 'Permissions', input: { description: req.message || `OpenCode asks for ${action}: ${what}` }, suggestions: [] };
}

/** Pure: the decision of OpenCode for an answer of the app (a can_use_tool response). */
export function permissionDecision(answer) {
  if (answer?.behavior !== 'allow') return { decision: 'reject' };
  return { decision: Array.isArray(answer.updatedPermissions) && answer.updatedPermissions.length ? 'always' : 'once' };
}

/** Pure: the questions of the app (AskUserQuestion) for the fields of a form of OpenCode. */
export function formQuestions(form) {
  return (form.fields || []).map(f => ({
    question: f.description || f.title || f.key, header: (f.title || f.key || '').slice(0, 12), multiSelect: f.type === 'multiselect',
    options: (f.options || []).map(o => ({ label: o.label ?? o.value, description: o.description || '' })), id: f.key,
  }));
}

/** Pure: the answer of a form (key to value) from the answers of the app (question text to label or labels). */
export function formAnswer(form, given) {
  const answer = {};
  for (const f of form.fields || []) {
    const q = f.description || f.title || f.key;
    const v = given?.[q] ?? given?.[f.key];
    if (v === undefined) continue;
    const labelToValue = l => (f.options || []).find(o => (o.label ?? o.value) === l)?.value ?? l;
    answer[f.key] = f.type === 'multiselect' ? [].concat(v).map(String).map(labelToValue) : labelToValue(String([].concat(v)[0]));
  }
  return answer;
}

/** Pure: the usage event for the Claude stream from the tokens of a step. */
export function usageMessage(tokens) {
  return { type: 'assistant', message: { role: 'assistant', content: [], usage: { input_tokens: tokens?.input || 0, cache_read_input_tokens: tokens?.cache?.read || 0, cache_creation_input_tokens: tokens?.cache?.write || 0, output_tokens: tokens?.output || 0 } } };
}

/** Pure: "/name args" for a command or a skill of OpenCode: { kind, entry, args }, or null for any other text. `known` maps a name to { kind, id }. */
export function agentCall(text, known) {
  const m = text.trim().match(/^\/([\w:.-]+)(?:\s+([\s\S]*))?$/);
  const entry = m && known.get(m[1]);
  return entry ? { kind: entry.kind, name: m[1], id: entry.id, args: (m[2] || '').trim() } : null;
}

/**
 * Pure: the primary agent of OpenCode for a permission mode of the app. OpenCode 2.3.2 has two: build (the default; its rules
 * allow nearly all) and plan (no edits but its plan files). Plan mode is plan; the other modes are build.
 */
export const agentOfMode = mode => (mode === 'plan' ? 'plan' : 'build');
/** Pure: the permission mode of the app for an OpenCode agent. */
export const modeOfAgent = agent => (agent === 'plan' ? 'plan' : 'default');

/** The slash commands of a chat-only OpenCode window: the bridge answers them. */
export const SLASH = [
  ['model', 'Show or change the model'], ['compact', 'Summarise the conversation to free context'], ['new', 'Start a new conversation'],
  ['status', 'Show the model and the folder'], ['help', 'Show the commands'],
].map(([name, description]) => ({ name, description }));

const freePort = () => new Promise((res, rej) => { const s = createServer(); s.listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => res(p)); }); s.on('error', rej); });

async function main() {
  const out = o => process.stdout.write(JSON.stringify(o) + '\n');
  const dir = process.env.MTTY_TRANSCRIPT_DIR || join(tmpdir(), 'opencode-chat');
  mkdirSync(dir, { recursive: true });
  const cwd = process.cwd();
  const state = { personal: new Map(), known: new Map(), session: null, model: process.env.MTTY_OPENCODE_MODEL || null, effort: process.env.MTTY_OPENCODE_EFFORT || null, wantMode: process.env.MTTY_OPENCODE_MODE || null, agent: 'build', shown: null, transcript: null, liveBlock: false, busy: false, waiting: new Map(), contextWindow: null, lastTokens: null };
  const note = lines => { if (state.transcript) for (const l of lines) appendFileSync(state.transcript, JSON.stringify(l) + '\n'); };
  const say = (user, text) => { const t = new Date().toISOString(); note([{ timestamp: t, isSidechain: false, type: 'user', uuid: randomUUID(), message: { role: 'user', content: user } }, { timestamp: t, isSidechain: false, type: 'assistant', uuid: randomUUID(), message: { role: 'assistant', content: [{ type: 'text', text }] } }]); };

  const password = randomBytes(12).toString('hex');
  const port = await freePort();
  const server = spawn('opencode', ['serve', '--port', String(port), '--hostname', '127.0.0.1'], { cwd, env: { ...process.env, OPENCODE_SERVER_PASSWORD: password, ...opencodeMcpEnv(readMcp(), process.env.OPENCODE_CONFIG_CONTENT, phoneHttp()) }, stdio: ['ignore', 'ignore', 'inherit'] });
  server.on('exit', code => process.exit(code ?? 1));
  process.on('exit', () => server.kill());
  const auth = 'Basic ' + Buffer.from(`opencode:${password}`).toString('base64');
  const api = async (method, path, body) => {
    const r = await fetch(`http://127.0.0.1:${port}${path}`, { method, headers: { authorization: auth, ...(body ? { 'content-type': 'application/json' } : {}) }, body: body ? JSON.stringify(body) : undefined });
    const text = await r.text();
    let json; try { json = text ? JSON.parse(text) : null; } catch { json = null; }
    if (!r.ok) throw new Error(json?.message || text || `HTTP ${r.status}`);
    return json?.data !== undefined ? json.data : json;
  };

  const modelRef = () => { const [providerID, ...rest] = (state.model || '').split('/'); return rest.length ? { providerID, id: rest.join('/'), ...(state.effort && state.effort !== 'default' ? { variant: state.effort } : {}) } : null; };
  const learnModel = async () => {
    try {
      const m = await api('GET', '/api/model/default');
      const ref = modelRef();
      const cur = ref ? (await api('GET', '/api/model')).find?.(x => x.id === ref.id && x.providerID === ref.providerID) || m : m;
      state.shown = state.model || `${m.providerID}/${m.modelID || m.id}`;
      state.contextWindow = cur?.limit?.context || null;
    } catch { state.shown = state.model || null; } // no model name is better than a fake one: the app then names the agent
  };

  const startSession = async ({ fresh = false } = {}) => {
    const resume = fresh ? null : process.env.MTTY_OPENCODE_RESUME;
    const s = resume ? await api('GET', `/api/session/${resume}`) : await api('POST', '/api/session', {});
    state.session = s.id;
    state.agent = s.agent || 'build';
    state.transcript = join(dir, `${basename(String(state.session))}.jsonl`);
    // The mode that the window was started with (MTTY_OPENCODE_MODE), or the one of the last request: also for /new.
    if (state.wantMode) await setAgent(agentOfMode(state.wantMode)).catch(() => {});
    await learnModel();
    // The commands and skills that OpenCode lists are the hints of the app. The bridge answers its own commands (SLASH) first.
    state.known.clear();
    state.personal = personalSkills(cwd);
    const own = new Set(SLASH.map(c => c.name));
    for (const [kind, path] of [['command', '/api/command'], ['skill', '/api/skill']]) {
      try { for (const x of (await api('GET', path)) || []) { const name = x.name || x.id; if (name && !own.has(name) && !state.known.has(name)) state.known.set(name, { kind, id: x.id || name, description: x.description || '' }); } } catch { /* this OpenCode has no such list */ }
    }
    out({ type: 'system', subtype: 'init', session_id: state.session, model: state.shown, effort: state.effort, permissionMode: modeOfAgent(state.agent), slash_commands: [...state.known].map(([name, x]) => ({ name, description: x.description })).concat(personalHints(state.personal, new Set([...state.known.keys(), ...own]))) });
  };

  // The agent of the session (build or plan). OpenCode can change it itself (the plan agent hands over): the bridge reads it again at
  // each turn end and tells the app the mode that holds.
  const status = () => out({ type: 'system', subtype: 'status', permissionMode: modeOfAgent(state.agent) });
  const setAgent = async agent => {
    if (!state.session || agent === state.agent) return;
    await api('POST', `/api/session/${state.session}/agent`, { agent });
    state.agent = agent;
  };
  const checkAgent = async () => {
    try {
      const s = await api('GET', `/api/session/${state.session}`);
      if (s?.agent && s.agent !== state.agent) { state.agent = s.agent; status(); }
    } catch { /* the next turn end tries again */ }
  };
  const result = (error, text = '', stop) => out({ type: 'result', subtype: error ? 'error' : 'success', is_error: !!error, result: text, ...(stop && { stop_reason: stop }), total_cost_usd: 0, usage: {}, modelUsage: state.contextWindow ? { [state.shown]: { contextWindow: state.contextWindow } } : undefined, session_id: state.session });

  const send = async message => {
    const text = (message.content || []).filter(b => b.type === 'text' && b.text).map(b => b.text).join('\n');
    const files = filesOf(message.content);
    // Every message ends with a result, also one with nothing to send: mttyd set the window busy when it sent it.
    if (!text && !files.length) { result(false); return; }
    try {
      const ref = modelRef();
      if (ref) await api('POST', `/api/session/${state.session}/model`, { model: ref });
      const call = files.length ? null : agentCall(text, state.known);
      const attach = files.length ? { files } : {};
      if (call?.kind === 'command') await api('POST', `/api/session/${state.session}/command`, { name: call.name, text: call.args });
      else if (call) await api('POST', `/api/session/${state.session}/prompt`, { text: call.args || `Use the ${call.name} skill.`, skills: [{ id: call.id }] });
      else {
        // A skill of Claude Code goes as its text. The alias line tells mttyd to show the "/name args" in the chat.
        const skill = text && expandSlash(text, state.personal, new Set([...state.known.keys(), ...SLASH.map(c => c.name)]));
        if (skill) note([{ type: 'mtty-alias', text: skill, shown: text }]);
        await api('POST', `/api/session/${state.session}/prompt`, { text: skill || text, ...attach });
      }
    } catch (e) { result(true, String(e.message || e)); }
  };

  const slash = async (name, args) => {
    const echo = `/${name}${args ? ` ${args}` : ''}`;
    try {
      if (name === 'new') { await startSession({ fresh: true }); say(echo, 'A new conversation started.'); return; }
      if (name === 'compact') { say(echo, 'Compacting the conversation.'); out({ type: 'stream_event', event: { type: 'message_start' } }); await api('POST', `/api/session/${state.session}/compact`, {}); result(false); return; }
      if (name === 'model' && args) { state.model = args.trim(); await learnModel(); say(echo, `Model for the next message: ${state.model}`); return; }
      if (name === 'model') { const list = await api('GET', '/api/model'); say(echo, `**Models** (now ${state.shown || 'the default model'})\n\n${(list || []).slice(0, 60).map(m => `- \`${m.providerID}/${m.id}\`${m.name ? `: ${m.name}` : ''}`).join('\n') || 'none'}`); return; }
      if (name === 'status') { say(echo, ['**Status**', '', `- Model: ${state.shown || 'the default model'}${state.effort ? `, variant ${state.effort}` : ''}`, `- Session: \`${state.session}\``, `- Folder: \`${cwd}\``].join('\n')); return; }
      if (name === 'help') { say(echo, `**Commands**\n\n${SLASH.map(c => `- \`/${c.name}\`: ${c.description}`).join('\n')}`); return; }
    } catch (e) { say(echo, `The command failed: ${e.message}`); result(false); }
  };

  const control = m => {
    const r = m.request || {};
    if (r.subtype === 'slash') slash(r.command, r.args || '');
    if (r.subtype === 'interrupt') api('POST', `/api/session/${state.session}/interrupt`, {}).catch(() => {});
    if (r.subtype === 'set_model' && r.model) state.model = r.model;
    if (r.subtype === 'set_effort' && r.effort) state.effort = r.effort;
    if (r.subtype === 'set_permission_mode' && r.mode) { state.wantMode = r.mode; setAgent(agentOfMode(r.mode)).catch(e => process.stderr.write(`agent: ${e.message}\n`)).then(status); }
    out({ type: 'control_response', response: { subtype: 'success', request_id: m.request_id, response: {} } });
  };

  const onEvent = e => {
    const d = e.data || {};
    if (d.sessionID && d.sessionID !== state.session && !(e.type.startsWith('form.') || e.type.startsWith('permission.'))) return;
    switch (e.type) {
      case 'session.execution.started': state.busy = true; out({ type: 'stream_event', event: { type: 'message_start' } }); break;
      case 'session.text.delta':
        if (!state.liveBlock) { state.liveBlock = true; out({ type: 'stream_event', event: { type: 'content_block_start', content_block: { type: 'text' } } }); }
        out({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: d.delta } } });
        break;
      case 'session.reasoning.delta': out({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'thinking_delta', thinking: d.delta } } }); break;
      // The live text of the stream ends at each finished part: the database has it.
      case 'session.text.ended': case 'session.reasoning.ended': case 'session.tool.called': case 'session.tool.success': case 'session.tool.failed':
        if (e.type === 'session.text.ended') state.liveBlock = false;
        out({ type: 'assistant', message: { role: 'assistant', content: [] } });
        break;
      case 'session.step.ended': if (d.tokens) out(usageMessage(d.tokens)); break;
      // A failed request that OpenCode sends again: the working line shows "Retrying n".
      // `next` is the time of the next try (ms since 1970), as in the retry status of OpenCode: the line counts down to it.
      case 'session.retry.scheduled': out({ type: 'system', subtype: 'api_retry', attempt: d.attempt, error: d.error?.message || d.message || '', retry_delay_ms: Number(d.next) > Date.now() ? Number(d.next) - Date.now() : 0 }); break;
      // The agent of the session changed (the app, or the plan agent that hands over to build): the mode pill follows.
      case 'session.agent.selected': if (d.agent && d.agent !== state.agent) { state.agent = d.agent; status(); } break;
      case 'session.execution.succeeded': case 'session.execution.interrupted':
        state.busy = false; state.liveBlock = false; result(false, '', e.type === 'session.execution.interrupted' ? 'cancelled' : undefined); checkAgent(); break;
      case 'session.execution.failed': state.busy = false; state.liveBlock = false; result(true, String(d.error?.message || d.message || 'The turn failed')); break;
      case 'permission.asked': {
        const req = d.request || d;
        // A subagent runs in a child session: its request is shown too, and the reply goes to its own session (w.session).
        const card = permissionRequest(req);
        state.waiting.set(req.id, { kind: 'permission', session: req.sessionID || state.session });
        out({ type: 'control_request', request_id: req.id, request: { subtype: 'can_use_tool', tool_name: card.tool_name, input: card.input, permission_suggestions: card.suggestions } });
        break;
      }
      case 'form.created': {
        const form = d.form || d;
        if (form.sessionID !== state.session) break;
        state.waiting.set(form.id, { kind: 'form', form });
        out({ type: 'control_request', request_id: form.id, request: { subtype: 'can_use_tool', tool_name: 'AskUserQuestion', input: { questions: formQuestions(form) }, permission_suggestions: [] } });
        break;
      }
      default: if (process.env.MTTY_OPENCODE_DEBUG) process.stderr.write(`event ${e.type}\n`); break;
    }
  };

  const answer = m => {
    const id = m.response?.request_id;
    const w = state.waiting.get(id);
    if (!w) return;
    state.waiting.delete(id);
    const a = m.response?.response || {};
    if (w.kind === 'form') api('POST', `/api/session/${state.session}/form/${id}/reply`, { answer: formAnswer(w.form, a.updatedInput?.answers) }).catch(e => process.stderr.write(`form reply: ${e.message}\n`));
    else api('POST', `/api/session/${w.session}/permission/${id}/reply`, permissionDecision(a)).catch(e => process.stderr.write(`permission reply: ${e.message}\n`));
  };

  // Server-sent events: lines "data: {json}" with a blank line between them. The stream ends when the server stops.
  const listen = async () => {
    const r = await fetch(`http://127.0.0.1:${port}/api/event`, { headers: { authorization: auth } });
    let rest = '';
    const decoder = new TextDecoder(); // streaming: a character split between two chunks stays whole
    for await (const chunk of r.body) {
      rest += decoder.decode(chunk, { stream: true });
      const lines = rest.split('\n'); rest = lines.pop();
      for (const l of lines) if (l.startsWith('data:')) { try { onEvent(JSON.parse(l.slice(5))); } catch { /* a partial or foreign line */ } }
    }
  };

  const backlog = [];
  const handle = m => {
    if (m.type === 'user') send(m.message || {});
    else if (m.type === 'control_request') control(m);
    else if (m.type === 'control_response') answer(m);
  };
  createInterface({ input: process.stdin }).on('line', line => {
    let m; try { m = JSON.parse(line); } catch { return; } if (!m || typeof m !== 'object') return;
    if (state.session) handle(m); else backlog.push(m);
  });

  try {
    for (let i = 0; ; i++) { // the server needs a moment to listen
      try { await api('GET', '/api/info'); break; } catch (e) { if (i > 100) throw e; await new Promise(r => setTimeout(r, 200)); }
    }
    listen().catch(() => process.exit(1));
    await startSession();
    for (const m of backlog.splice(0)) handle(m);
  } catch (e) {
    out({ type: 'result', subtype: 'error', is_error: true, result: `OpenCode did not start: ${e.message}` });
    setTimeout(() => process.exit(1), 300);
  }
}

if (import.meta.url === `file://${process.argv[1]}`) main();

/** The phone tools of mttyd over HTTP for this chat (MTTY_PORT, MTTY_SESSION, the token file), or null. */
function phoneHttp() {
  const port = process.env.MTTY_PORT || '8767', session = process.env.MTTY_SESSION;
  let token;
  try { token = readFileSync(`${process.env.HOME}/.config/mtty/token`, 'utf8').trim(); } catch { return null; }
  return session && token ? { url: `http://127.0.0.1:${port}/mcp`, headers: { 'X-Mtty-Token': token, 'X-Mtty-Session': session } } : null;
}

/** The MCP servers of mtty (MTTY_TOOLS_MCP: a Claude-style MCP config), or none. */
function readMcp() {
  try { return process.env.MTTY_TOOLS_MCP ? JSON.parse(readFileSync(process.env.MTTY_TOOLS_MCP, 'utf8')) : null; } catch { return null; }
}

/**
 * Pure: OPENCODE_CONFIG_CONTENT (inline config that OpenCode merges over its own files) with the stdio servers of a
 * Claude-style MCP config as `mcp` entries of type local. [own] is a config the user set already; its servers win.
 */
export function opencodeMcpEnv(config, own, phone = null) {
  const servers = Object.entries(config?.mcpServers || {}).filter(([, s]) => typeof s?.command === 'string');
  if (!servers.length) return {};
  let base = {};
  try { base = own ? JSON.parse(own) : {}; } catch { return {}; }
  // [phone] ({ url, headers }): the phone tools over HTTP from mttyd, not one more node process for each chat.
  const mcp = Object.fromEntries(servers.map(([name, s]) => [name, name === 'phone' && phone
    ? { type: 'remote', url: phone.url, headers: phone.headers, enabled: true }
    : { type: 'local', command: [s.command, ...(s.args || []).map(String)], enabled: true }]));
  return { OPENCODE_CONFIG_CONTENT: JSON.stringify({ ...base, mcp: { ...mcp, ...(base.mcp || {}) } }) };
}
