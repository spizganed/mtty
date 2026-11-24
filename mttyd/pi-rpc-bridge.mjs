// Chat-only pi and Oh My Pi: a bridge between `pi --mode rpc` (or `omp --mode rpc`) and mttyd. Facts: docs/PI-RPC.md.
// mttyd talks to it as it talks to `claude -p --input-format stream-json --output-format stream-json`: user messages and control
// requests in on stdin, stream events out on stdout. The chat itself is the session file that pi writes to --session-dir, the same
// store as in the terminal: mttyd reads it (readPi), so the bridge writes no transcript. The stream carries the live text, the
// busy state, the usage, the turn ends and the dialogs of pi extensions.
// Env: MTTY_PI_SCRIPT (omp.sh or pimono.sh, required), MTTY_PI_SESSIONS (the session folder, required),
// MTTY_PI_MODEL (provider/model), MTTY_PI_THINKING (a thinking level), MTTY_PI_CONTINUE=1 (go on with the newest session),
// MTTY_TRANSCRIPT_DIR (the notes: the replies of the bridge to its own slash commands, <dir>/<session id>.jsonl, as the Codex
// and OpenCode bridges write them).
import { spawn } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { appendFileSync, mkdirSync, readFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { createInterface } from 'node:readline';

/** The thinking levels of pi (set_thinking_level). */
export const PI_LEVELS = ['off', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'];

/** The slash commands of a chat-only pi window that the bridge answers (the TUI commands of pi do not run in RPC mode). */
export const SLASH = [
  ['model', 'Show or change the model'], ['new', 'Start a new conversation'], ['compact', 'Summarise the conversation to free context'],
  ['status', 'Show the model and the session'], ['help', 'Show the commands'],
].map(([name, description]) => ({ name, description }));

/** Pure: { provider, modelId } of "provider/model" (the model id can hold more slashes), or null. */
export function modelRef(name) {
  const s = String(name || '').trim();
  const at = s.indexOf('/');
  return at > 0 && at < s.length - 1 ? { provider: s.slice(0, at), modelId: s.slice(at + 1) } : null;
}

/** Pure: "provider/model" of a pi Model object, or null. */
export const modelName = m => (m?.provider && m?.id ? `${m.provider}/${m.id}` : null);

/** Pure: the pi images of the content of a user message (the app sends image blocks with the path of its kept copy). */
export function imagesOf(content, read = p => readFileSync(p).toString('base64')) {
  const out = [];
  for (const b of content || []) {
    if (b?.type !== 'image') continue;
    let data = null;
    if (b.source?.type === 'path' && b.source.path) { try { data = read(b.source.path); } catch { data = null; } } else if (b.source?.type === 'base64') data = b.source.data;
    if (data) out.push({ type: 'image', data, mimeType: b.source.media_type || 'image/png' });
  }
  return out;
}

/** Pure: the text of the content of a user message. */
export const textOf = content => (typeof content === 'string' ? content : (content || []).filter(b => b?.type === 'text' && b.text).map(b => b.text).join('\n'));

/**
 * Pure: the question form of the app (AskUserQuestion questions) for a dialog of a pi extension, or null for a method with no
 * answer (notify, setStatus, setWidget, setTitle, set_editor_text).
 */
export function uiQuestions(req) {
  const title = String(req?.title || 'Pi asks');
  if (req?.method === 'select') {
    const options = (Array.isArray(req.options) ? req.options : []).map(String).filter(Boolean);
    return [{ question: title, header: '', multiSelect: false, options: options.map(label => ({ label, description: '' })) }];
  }
  if (req?.method === 'confirm') return [{ question: req.message ? `${title}\n${req.message}` : title, header: '', multiSelect: false, options: [{ label: 'Yes', description: '' }, { label: 'No', description: '' }] }];
  // input and editor: a typed answer (a form with no options).
  if (req?.method === 'input' || req?.method === 'editor') return [{ question: title, header: '', multiSelect: false, options: [] }];
  return null;
}

/**
 * Pure: an error of pi as the chat shows it. An error about a missing or refused login becomes "<name> is not signed in. Tap Sign
 * In." with the error after it: the app gives that text a Sign In button (needsSignIn). Other errors stay as they are.
 */
export function signInError(text, name = process.env.MTTY_PI_SCRIPT?.endsWith('omp.sh') ? 'Oh My Pi' : 'pi') {
  const t = String(text ?? '');
  return /no api key|api key (is )?(missing|not (set|found)|required)|not (logged|signed) in|unauthori[sz]ed|\b401\b|no credentials|invalid (api )?key|authenticat/i.test(t)
    ? `${name} is not signed in. Tap Sign In.\n${t}` : t;
}

/** Pure: the extension_ui_response for the answer of the app to the dialog [req] (AskUserQuestion: answers question -> text). */
export function uiAnswer(req, response) {
  const q = uiQuestions(req)?.[0];
  const given = response?.behavior === 'allow' ? response.updatedInput?.answers?.[q?.question] : undefined;
  const value = Array.isArray(given) ? given.join(', ') : given;
  if (typeof value !== 'string') return { type: 'extension_ui_response', id: req.id, cancelled: true };
  if (req.method === 'confirm') return { type: 'extension_ui_response', id: req.id, confirmed: value === 'Yes' };
  return { type: 'extension_ui_response', id: req.id, value };
}

/** Pure: the usage of an assistant message of pi in the shape of a Claude stream usage. */
export const usageOf = u => ({ input_tokens: u?.input || 0, cache_read_input_tokens: u?.cacheRead || 0, cache_creation_input_tokens: u?.cacheWrite || 0, output_tokens: u?.output || 0 });

/**
 * Pure: the Claude stream records for one session event of pi. [st] is the state of the bridge: { busy, cost, contextWindow,
 * model, error }; the function changes it. The chat items come from the session file, so a message only ends the live block.
 */
export function streamOf(ev, st) {
  const out = [];
  switch (ev?.type) {
    case 'agent_start':
      if (!st.busy) { st.busy = true; st.error = null; out.push({ type: 'stream_event', event: { type: 'message_start' } }); }
      break;
    case 'message_update': {
      const a = ev.assistantMessageEvent || {};
      if (a.type === 'text_delta' && a.delta) out.push({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: a.delta } } });
      if (a.type === 'thinking_delta' && a.delta) out.push({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'thinking_delta', thinking: a.delta } } });
      // A new block (text after thinking, a tool call) ends the live text of the block before: the session file gets the message.
      if (a.type === 'toolcall_start' || a.type === 'text_start' || a.type === 'thinking_start') out.push({ type: 'stream_event', event: { type: 'content_block_start' } });
      break;
    }
    case 'message_end': {
      const m = ev.message || {};
      if (m.role !== 'assistant') break;
      st.cost += Number(m.usage?.cost?.total) || 0;
      if (m.stopReason === 'error' && m.errorMessage) st.error = String(m.errorMessage);
      out.push({ type: 'assistant', message: { role: 'assistant', content: [], usage: usageOf(m.usage) } });
      break;
    }
    case 'auto_retry_start':
      out.push({ type: 'system', subtype: 'api_retry', attempt: ev.attempt, max_retries: ev.maxAttempts, retry_delay_ms: ev.delayMs, error: ev.errorMessage });
      break;
    case 'thinking_level_changed':
      if (ev.level) out.push({ type: 'system', subtype: 'status', effort: String(ev.level) });
      break;
    case 'agent_settled': {
      if (!st.busy) break;
      st.busy = false;
      const err = st.error;
      st.error = null;
      out.push({ type: 'result', subtype: err ? 'error' : 'success', is_error: !!err, result: err ? signInError(err) : '', total_cost_usd: st.cost, usage: {},
        ...(ev.aborted && { stop_reason: 'cancelled' }), ...(st.contextWindow && st.model && { modelUsage: { [st.model]: { contextWindow: st.contextWindow } } }) });
      break;
    }
    default: break;
  }
  return out;
}

/** Splits a byte stream into LF records (pi asks for this: readline also splits on U+2028 and U+2029, which JSON allows). */
export function lfRecords(onRecord) {
  let rest = '';
  return chunk => {
    rest += chunk;
    let i;
    while ((i = rest.indexOf('\n')) >= 0) {
      const line = rest.slice(0, i).replace(/\r$/, '');
      rest = rest.slice(i + 1);
      if (line) onRecord(line);
    }
  };
}

async function main() {
  const out = o => process.stdout.write(JSON.stringify(o) + '\n');
  const script = process.env.MTTY_PI_SCRIPT, sessions = process.env.MTTY_PI_SESSIONS;
  if (!script || !sessions) { out({ type: 'result', subtype: 'error', is_error: true, result: 'The pi bridge needs MTTY_PI_SCRIPT and MTTY_PI_SESSIONS' }); process.exit(1); }
  const args = ['--mode', 'rpc', '--session-dir', sessions];
  if (process.env.MTTY_PI_MODEL) args.push('--model', process.env.MTTY_PI_MODEL);
  if (PI_LEVELS.includes(process.env.MTTY_PI_THINKING)) args.push('--thinking', process.env.MTTY_PI_THINKING);
  if (process.env.MTTY_PI_CONTINUE === '1') args.push('-c');
  if (/omp\.sh$/.test(script)) args.push('--allow-home');
  const cmd = script.endsWith('.mjs') ? [process.execPath, [script, ...args]] : ['sh', [script, ...args]]; // .mjs: the fake pi of the tests
  const pi = spawn(cmd[0], cmd[1], { stdio: ['pipe', 'pipe', 'pipe'] });
  // The last lines of stderr go to our stderr (the .err file of the window) and, when pi stops before it is ready, into the chat:
  // "Model not found" is the only answer the user gets. Was: no text, and a pi that waited on its own question hung the window.
  let errTail = '';
  pi.stderr.on('data', d => { process.stderr.write(d); errTail = (errTail + d).slice(-2000); });
  const reason = () => errTail.replace(/\x1b\[[0-9;]*m/g, '').trim().split('\n').filter(Boolean).slice(-6).join('\n');
  let ready = false;
  const fail = text => { out({ type: 'result', subtype: 'error', is_error: true, result: signInError(text) }); setTimeout(() => process.exit(1), 300); };
  pi.on('exit', code => { if (!ready) fail(`pi stopped: ${reason() || `exit code ${code}`}`); else process.exit(code ?? 1); });

  const st = { busy: false, started: false, cost: 0, contextWindow: null, model: null, error: null, session: null, level: null };
  let seq = 0;
  const pending = new Map();
  const write = o => pi.stdin.write(JSON.stringify(o) + '\n');
  // A command of pi with its response (or the error of a failed one).
  const call = (type, fields = {}) => new Promise((res, rej) => { const id = `b${++seq}`; pending.set(id, { res, rej }); write({ id, type, ...fields }); });
  const dialogs = new Map(); // request id of the app -> the extension_ui_request of pi

  // The conversation id for mttyd is the name of the session file: History, a resume and the switch to the terminal use it.
  const learn = s => {
    st.session = (s?.sessionFile && basename(s.sessionFile)) || s?.sessionId || st.session;
    st.model = modelName(s?.model) || st.model;
    st.contextWindow = s?.model?.contextWindow || st.contextWindow;
    st.level = s?.thinkingLevel || st.level;
  };
  const init = async () => {
    learn(await call('get_state'));
    let hints = [];
    try { hints = ((await call('get_commands'))?.commands || []).map(c => ({ name: String(c.name), description: String(c.description || '') })); } catch { /* an older pi */ }
    const own = new Set(SLASH.map(c => c.name));
    out({ type: 'system', subtype: 'init', session_id: st.session, model: st.model, ...(st.level && { effort: st.level }), slash_commands: [...SLASH, ...hints.filter(h => !own.has(h.name))] });
  };

  // A reply of the bridge itself (a slash command it answers): pi does not know it. It goes to the notes, which mttyd merges
  // into the chat by time, and the command ends with a result (no turn ran: mttyd counts no turn).
  const notesDir = process.env.MTTY_TRANSCRIPT_DIR;
  const say = (echo, text) => {
    if (notesDir && st.session) {
      const t = new Date().toISOString();
      try {
        mkdirSync(notesDir, { recursive: true });
        appendFileSync(join(notesDir, `${st.session}.jsonl`), [{ type: 'user', message: { role: 'user', content: echo } }, { type: 'assistant', message: { role: 'assistant', content: [{ type: 'text', text }] } }]
          .map(l => JSON.stringify({ timestamp: t, isSidechain: false, uuid: randomUUID(), ...l }) + '\n').join(''));
      } catch { /* the notes are a convenience */ }
    }
    out({ type: 'result', subtype: 'success', is_error: false, result: '' });
  };
  const slash = async (name, rest) => {
    const echo = `/${name}${rest ? ` ${rest}` : ''}`;
    if (name === 'new') { await call('new_session'); st.cost = 0; learn(await call('get_state')); out({ type: 'system', subtype: 'init', session_id: st.session, model: st.model, ...(st.level && { effort: st.level }) }); return say(echo, 'A new conversation started.'); }
    if (name === 'model' && rest) { const ref = modelRef(rest); if (!ref) return say(echo, 'Name the model as provider/model.'); learn({ model: await call('set_model', ref) }); return say(echo, `Model: ${st.model}`); }
    if (name === 'model') { const list = (await call('get_available_models'))?.models || []; return say(echo, `**Models** (now ${st.model})\n\n${list.slice(0, 60).map(m => `- \`${modelName(m)}\``).join('\n')}`); }
    if (name === 'compact') { await call('compact'); return say(echo, 'The conversation is compacted.'); }
    if (name === 'status') return say(echo, ['**Status**', '', `- Model: ${st.model}`, `- Thinking: ${st.level || 'default'}`, `- Session: \`${st.session}\``].join('\n'));
    if (name === 'help') return say(echo, `**Commands**\n\n${SLASH.map(c => `- \`/${c.name}\`: ${c.description}`).join('\n')}`);
    return say(echo, `Unknown command: /${name}`);
  };

  // One message at a time: a second message must know if the first one started a run (then it steers). pi reports agent_start
  // after the answer to prompt, so an accepted prompt counts as a run at once (st.started). Was possible: a fast second message
  // went as a plain prompt, pi refused it as busy, and the error ended the turn in mttyd while pi worked on.
  let chain = Promise.resolve();
  const send = message => { chain = chain.then(() => sendOne(message)).catch(() => {}); return chain; };
  const sendOne = async message => {
    const text = textOf(message.content).trim();
    const images = imagesOf(message.content);
    const m = /^\/(\w[\w:-]*)(?:\s+([\s\S]*))?$/.exec(text);
    if (m && SLASH.some(c => c.name === m[1]) && !images.length) {
      try { await slash(m[1], (m[2] || '').trim()); } catch (e) { say(text, `The command failed: ${e.message}`); }
      return;
    }
    if (!text && !images.length) { out({ type: 'result', subtype: 'success', is_error: false, result: '' }); return; }
    try {
      // A message during a turn steers it: pi takes it after the tool calls of the current step.
      const running = st.busy || st.started;
      const r = await call('prompt', { message: text, ...(images.length && { images }), ...(running && { streamingBehavior: 'steer' }) });
      if (r?.disposition === 'started') st.started = true;
      // A prompt that an extension handled starts no run: the turn ends here.
      if (r?.disposition === 'handled' && !running) out({ type: 'result', subtype: 'success', is_error: false, result: '' });
    } catch (e) {
      out({ type: 'result', subtype: 'error', is_error: true, result: signInError(e.message || e) });
    }
  };

  const control = m => {
    const r = m.request || {};
    if (r.subtype === 'interrupt') call('abort').catch(() => {});
    if (r.subtype === 'set_model' && r.model) { const ref = modelRef(r.model); if (ref) call('set_model', ref).then(x => learn({ model: x })).catch(e => process.stderr.write(`set_model: ${e.message}\n`)); }
    if (r.subtype === 'set_effort' && PI_LEVELS.includes(r.effort)) call('set_thinking_level', { level: r.effort }).then(() => { st.level = r.effort; out({ type: 'system', subtype: 'status', effort: r.effort }); }).catch(e => process.stderr.write(`set_thinking_level: ${e.message}\n`));
    if (r.subtype === 'slash' && r.command) slash(r.command, r.args || '').catch(e => say(`/${r.command}`, `The command failed: ${e.message}`));
    out({ type: 'control_response', response: { subtype: 'success', request_id: m.request_id, response: {} } });
  };

  const answer = m => {
    const id = String(m.response?.request_id);
    const req = dialogs.get(id);
    if (!req) return;
    dialogs.delete(id);
    write(uiAnswer(req, m.response?.response));
  };

  const onRecord = line => {
    let e;
    try { e = JSON.parse(line); } catch { return; } if (!e || typeof e !== 'object') return;
    if (e.type === 'response') {
      const p = e.id && pending.get(e.id);
      if (!p) return;
      pending.delete(e.id);
      if (e.success) p.res(e.data); else p.rej(new Error(e.error || `${e.command} failed`));
      return;
    }
    if (e.type === 'extension_ui_request') {
      const questions = uiQuestions(e);
      if (!questions) return; // notify, status, widget, title: nothing to answer
      const id = `ui-${e.id}`;
      dialogs.set(id, e);
      out({ type: 'control_request', request_id: id, request: { subtype: 'can_use_tool', tool_name: 'AskUserQuestion', input: { questions }, permission_suggestions: [] } });
      return;
    }
    if (e.type === 'thinking_level_changed' && e.level) st.level = e.level;
    if (e.type === 'agent_settled') st.started = false;
    if (e.type === 'agent_settled') for (const id of dialogs.keys()) out({ type: 'control_cancel_request', request_id: id }), dialogs.delete(id);
    for (const o of streamOf(e, st)) out(o);
  };
  pi.stdout.setEncoding('utf8');
  pi.stdout.on('data', lfRecords(onRecord));

  const backlog = [];
  const handle = m => {
    if (m.type === 'user') send(m.message || {});
    else if (m.type === 'control_request') control(m);
    else if (m.type === 'control_response') answer(m);
  };
  createInterface({ input: process.stdin }).on('line', line => {
    let m; try { m = JSON.parse(line); } catch { return; } if (!m || typeof m !== 'object') return;
    if (ready) handle(m); else backlog.push(m);
  });
  // pi answers get_state at once when it runs; no answer in START_MS means it waits on something of its own (a model it cannot find).
  const START_MS = Number(process.env.MTTY_PI_START_MS) || 30000;
  const late = setTimeout(() => { if (!ready) { fail(`pi did not start: ${reason() || 'no answer'}`); pi.kill(); } }, START_MS);
  try {
    await init();
    ready = true;
    clearTimeout(late);
    for (const m of backlog.splice(0)) handle(m);
  } catch (e) {
    clearTimeout(late);
    fail(`pi did not start: ${e.message}`);
    pi.kill();
  }
}

if (import.meta.url === `file://${process.argv[1]}`) main();
