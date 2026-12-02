// Cross-harness delegated subagents: run another installed CLI agent (Claude Code, Codex, OpenCode, Antigravity, pi,
// Oh My Pi, Hermes) as a tracked subagent of the current mtty session. Each run writes metadata and a normalized
// Claude-format JSONL transcript to ~/.local/share/mtty/delegates/<session>/<id>.{meta.json,jsonl}, so SubagentScreen
// shows live steps, harness icon, model, effort and stats regardless of which harness started it. Each agent runs over a
// structured protocol (claude -p stream-json, ACP through acp-bridge.mjs, pi RPC through pi-rpc-bridge.mjs) in its own
// process group.
import { spawn } from 'node:child_process';
import { appendFileSync, closeSync, existsSync, mkdirSync, openSync, readdirSync, readFileSync, readSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { writeAtomic } from './atomic.js';
import { subagentStats } from './subagent-stats.js';
import { toolInput, toolName } from './tools.js';
import { ACP_AGENTS } from './agents.js';

export const DELEGATES_DIR = join(homedir(), '.local', 'share', 'mtty', 'delegates');
export const DELEGATE_HARNESSES = new Set(['claude', 'codex', 'opencode', 'antigravity', 'pi', 'pimono', 'hermes']);
const SAFE_ID = /^[\w-]{1,100}$/;
const SAFE_MODEL = /^[\w./:@-]{1,100}(\[1m\])?$/;
const SAFE_EFFORT = /^[a-z]{1,12}$/;

/** Pure: extract { id, harness } from a `[mtty-delegate:<id>:<harness>]` marker in tool output, or null. */
export function extractDelegateMarker(text) {
  const m = /\[mtty-delegate:(del-[\w-]+):([a-z_]+)\]/.exec(String(text || ''));
  return m ? { id: m[1], harness: m[2] } : null;
}

/**
 * The ids of the delegates that the chat [file] started: each start writes its marker into a tool result of the chat.
 * The session folder holds the delegates of every chat of the session, so the chat shows only these. [scan] keeps the
 * state between calls ({ file, off, rest, ids }): a call reads only the bytes that the file got since the last call.
 */
export function delegateIdsIn(file, scan = {}) {
  if (scan.file !== file) Object.assign(scan, { file, off: 0, rest: '', ids: new Set() });
  if (!file) return scan.ids;
  let size = 0;
  try { size = statSync(file).size; } catch { return scan.ids; }
  if (size < scan.off) Object.assign(scan, { off: 0, rest: '', ids: new Set() }); // the file was written again
  if (size === scan.off) return scan.ids;
  const buf = Buffer.alloc(size - scan.off);
  let fd;
  try { fd = openSync(file, 'r'); readSync(fd, buf, 0, buf.length, scan.off); } catch { return scan.ids; } finally { if (fd !== undefined) closeSync(fd); }
  scan.off = size;
  const text = scan.rest + buf.toString('utf8');
  for (const m of text.matchAll(/\[mtty-delegate:(del-[\w-]+):[a-z_]+\]/g)) scan.ids.add(m[1]);
  scan.rest = text.slice(-120); // a marker cut at the end of this read is found in the next one
  return scan.ids;
}

/** Pure: parse `mtty-delegate <harness> [--role ...] [--model ...] [--effort ...]` from a Bash command line, or null. */
export function parseDelegateBash(command) {
  const s = String(command || '');
  const hit = /(?:^|[;&|(\s])mtty-delegate\s+([a-z_]+)\b([\s\S]*)/.exec(s);
  if (!hit) return null;
  const harness = hit[1].toLowerCase();
  if (!DELEGATE_HARNESSES.has(harness)) return null;
  const rest = hit[2] || '';
  const flag = name => {
    const m = new RegExp(`--${name}(?:=|\\s+)(?:"([^"]+)"|'([^']+)'|([^\\s;|&]+))`).exec(rest);
    return m ? (m[1] ?? m[2] ?? m[3] ?? '').trim() : null;
  };
  return { harness, role: flag('role'), model: flag('model'), effort: flag('effort') };
}

/** Pure: generate a new safe delegate id. */
export const newDelegateId = () => `del-${Date.now().toString(36)}-${randomBytes(3).toString('hex')}`;

const HERE = dirname(fileURLToPath(import.meta.url));
// The ACP agents: acp-bridge.mjs runs the agent of its row in ACP_AGENTS (agents.js), as for a chat-only window: the program,
// its arguments, its script (agy.sh), its key files and its env all come from that one table.
// pi and Oh My Pi: pi-rpc-bridge.mjs runs the script in RPC mode.
const DELEGATE_PI = { pi: 'omp.sh', pimono: 'pimono.sh' };
// The env of a chat-only window that a delegate must not take over from its parent (a delegate started inside such a chat).
const BRIDGE_ENV = /^(MTTY_DELEGATE_|MTTY_AGY_|MTTY_ACP_|MTTY_PI_|MTTY_CODEX_|MTTY_TRANSCRIPT_DIR$|CLAUDECODE$|CLAUDE_CODE_ENTRYPOINT$)/;

// The key file parser lives in text.js; delegates.test.js and older callers import it from here.
export { envFile } from './text.js';

/**
 * Build the command `{ kind, bin, args, stdin, env, source? }` for delegating to [harness]. Each delegate talks a structured
 * protocol, never the text of a TUI:
 * - claude: the real `claude -p --output-format stream-json`; its stdout lines are the transcript.
 * - acp (Antigravity, Hermes, OpenCode, Codex): acp-bridge.mjs, the bridge of a chat-only window. It writes a Claude-format
 *   transcript to [source].
 * - pi (pi, Oh My Pi): pi-rpc-bridge.mjs. pi writes its session file to [source].
 * Both bridges take stream-json user messages on stdin and send stream events on stdout, as `claude -p` does.
 * [work]: the folder of this run for the files of the bridge. [program]: the program instead of the default (tests).
 */
export function delegateCommand(harness, { prompt, model, effort, home = homedir(), work, program }) {
  const h = String(harness || '').toLowerCase();
  if (!DELEGATE_HARNESSES.has(h)) throw new Error(`Unsupported delegate harness: ${harness}`);
  if (model && !SAFE_MODEL.test(model)) throw new Error(`Invalid model: ${model}`);
  if (effort && !SAFE_EFFORT.test(effort)) throw new Error(`Invalid effort: ${effort}`);
  const text = String(prompt || '').trim();
  if (!text) throw new Error('Prompt is empty');
  const conf = join(home, '.config', 'mtty');
  const env = Object.fromEntries(Object.entries(process.env).filter(([k]) => !BRIDGE_ENV.test(k)));
  env.PATH = `${join(home, '.local', 'bin')}:${join(home, '.opencode', 'bin')}:${process.env.PATH || ''}`;
  const level = effort && effort !== 'default' ? effort : null;
  const userLine = JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text }] } }) + '\n';

  if (h === 'claude') {
    const args = ['-p', '--output-format', 'stream-json', '--verbose', '--permission-mode', 'bypassPermissions'];
    if (model) args.push('--model', model);
    if (level) args.push('--effort', level);
    env.IS_SANDBOX = '1';
    env.DISABLE_AUTOUPDATER = '1';
    return { kind: 'claude', bin: program || 'claude', args, stdin: text, env };
  }
  if (!work) throw new Error('No work folder for the delegate');

  if (DELEGATE_PI[h]) {
    const script = program || join(conf, DELEGATE_PI[h]);
    if (!existsSync(script)) throw new Error(`${h === 'pi' ? 'Oh My Pi' : 'pi'} is not set up: ${script} is missing. Open it once in mtty.`);
    const source = join(work, 'pi');
    Object.assign(env, { MTTY_PI_SCRIPT: script, MTTY_PI_SESSIONS: source, MTTY_TRANSCRIPT_DIR: join(work, 'notes') });
    if (model) env.MTTY_PI_MODEL = model;
    if (level) env.MTTY_PI_THINKING = level;
    return { kind: 'pi', bin: process.execPath, args: [join(HERE, 'pi-rpc-bridge.mjs')], stdin: userLine, env, source };
  }

  if (!ACP_AGENTS[h]) throw new Error(`Unsupported delegate harness: ${harness}`);
  Object.assign(env, {
    MTTY_ACP_AGENT: h,
    MTTY_TRANSCRIPT_DIR: work,
    MTTY_AGY_MODELS: join(work, 'models.json'),
    // No one answers a permission question of a delegate: the bridge allows each action.
    MTTY_AGY_MODE: 'bypass',
    ...(program && { MTTY_AGY_COMMAND: program }),
  });
  if (model) env.MTTY_AGY_MODEL = model;
  if (level) env.MTTY_AGY_EFFORT = level;
  return { kind: 'acp', bin: process.execPath, args: [join(HERE, 'acp-bridge.mjs')], stdin: userLine, env, source: work };
}

const mkLine = (cwd, type, message, timestamp = new Date().toISOString()) => ({ timestamp, isSidechain: false, type, uuid: randomUUID(), cwd, message });
const textOfBlocks = c => (Array.isArray(c) ? c.filter(b => b?.type === 'text').map(b => b.text).join('\n') : typeof c === 'string' ? c : '').trim();

/**
 * Pure: one stdout line of `claude -p --output-format stream-json` as `{ lines, reply?, model? }`. The assistant and user
 * records are already transcript lines (the schema of `chatItems` and `subagentStats`).
 */
export function claudeStreamLine(rawLine) {
  let obj;
  try { obj = JSON.parse(String(rawLine || '').trim()); } catch { return { lines: [] }; }
  if (!obj || typeof obj !== 'object') return { lines: [] };
  if (obj.type === 'assistant' || obj.type === 'user') {
    const reply = obj.type === 'assistant' ? textOfBlocks(obj.message?.content) : '';
    return { lines: [obj], ...(reply && { reply }), ...(obj.message?.model && { model: obj.message.model }) };
  }
  if (obj.type === 'system' && obj.subtype === 'init' && obj.model) return { lines: [], model: obj.model };
  if (obj.type === 'result' && typeof obj.result === 'string' && obj.result.trim()) return { lines: [], reply: obj.result.trim() };
  return { lines: [] };
}

/**
 * Pure: one line of a pi session file as Claude-format transcript lines: a user message, an assistant message (text, thinking,
 * tool calls; the usage in Claude names) or a tool result.
 */
export function piSessionLines(rawLine, cwd = '') {
  let e;
  try { e = JSON.parse(String(rawLine || '').trim()); } catch { return []; }
  const m = e?.type === 'message' ? e.message : null;
  if (!m) return [];
  const ts = e.timestamp || (m.timestamp ? new Date(m.timestamp).toISOString() : undefined);
  const blocks = typeof m.content === 'string' ? [{ type: 'text', text: m.content }] : (Array.isArray(m.content) ? m.content : []);
  if (m.role === 'user') {
    const text = blocks.filter(b => b?.type === 'text').map(b => b.text).join('\n');
    return text.trim() ? [mkLine(cwd, 'user', { role: 'user', content: text }, ts)] : [];
  }
  if (m.role === 'toolResult') {
    const text = blocks.map(b => (b?.type === 'text' ? b.text : `[${b?.type}]`)).join('\n');
    return [mkLine(cwd, 'user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: m.toolCallId, content: text.slice(0, 8000), is_error: !!m.isError }] }, ts)];
  }
  if (m.role !== 'assistant') return [];
  const content = [];
  for (const b of blocks) {
    if (b?.type === 'text' && b.text?.trim()) content.push({ type: 'text', text: b.text });
    else if (b?.type === 'thinking' && b.thinking?.trim()) content.push({ type: 'thinking', thinking: b.thinking });
    else if (b?.type === 'toolCall') {
      const name = toolName('pi', b.name || 'Tool');
      content.push({ type: 'tool_use', id: b.id, name, input: toolInput(name, b.arguments || {}) });
    }
  }
  if (m.stopReason === 'error' && m.errorMessage) content.push({ type: 'text', text: `Error: ${m.errorMessage}` });
  if (!content.length) return [];
  const u = m.usage;
  const usage = u && { input_tokens: u.input || 0, cache_read_input_tokens: u.cacheRead || 0, cache_creation_input_tokens: u.cacheWrite || 0, output_tokens: u.output || 0 };
  return [mkLine(cwd, 'assistant', { role: 'assistant', ...(m.model && { model: m.model }), content, ...(usage && { usage }) }, ts)];
}

/** The newest .jsonl file in [dir] and its subfolders (not a pi subagent file: <chat>/<agent>.jsonl next to <chat>.jsonl). */
function newestJsonl(dir) {
  let best = null;
  const walk = (d, depth) => {
    let names = [];
    try { names = readdirSync(d); } catch { return; }
    for (const f of names) {
      const path = join(d, f);
      let st;
      try { st = statSync(path); } catch { continue; }
      if (st.isDirectory() && depth < 1) walk(path, depth + 1);
      else if (f.endsWith('.jsonl') && !existsSync(`${dirname(path)}.jsonl`) && (!best || st.mtimeMs > best.m)) best = { path, m: st.mtimeMs };
    }
  };
  walk(dir, 0);
  return best?.path || null;
}

/** Reads the complete lines that the newest .jsonl file in [dir] got since the last call. */
function jsonlTail(dir) {
  const t = { file: null, off: 0, rest: '' };
  return () => {
    const file = newestJsonl(dir);
    if (!file) return [];
    if (file !== t.file) Object.assign(t, { file, off: 0, rest: '' });
    let size = 0;
    try { size = statSync(file).size; } catch { return []; }
    if (size <= t.off) return [];
    const buf = Buffer.alloc(size - t.off);
    let fd;
    try { fd = openSync(file, 'r'); readSync(fd, buf, 0, buf.length, t.off); } catch { return []; } finally { if (fd !== undefined) closeSync(fd); }
    t.off = size;
    const lines = (t.rest + buf.toString('utf8')).split('\n');
    t.rest = lines.pop();
    return lines.filter(Boolean);
  };
}

const groupAlive = pid => { try { process.kill(-pid, 0); return true; } catch (e) { return e?.code === 'EPERM'; } };

/**
 * Stop the process group [pid] (a delegate runs as the leader of its own group): SIGTERM to the group, then SIGKILL to what
 * is left after [graceMs]. So the tool commands and MCP servers of the agent end too. A pid that leads no group (a run of an
 * older mttyd) gets the signals alone. Resolves when the group is gone or got SIGKILL.
 */
export function killGroup(pid, graceMs = 2000) {
  if (!Number.isInteger(pid) || pid <= 1) return Promise.resolve(false);
  let target = -pid;
  try { process.kill(target, 'SIGTERM'); } catch {
    target = pid;
    try { process.kill(pid, 'SIGTERM'); } catch { return Promise.resolve(false); }
  }
  const alive = () => (target < 0 ? groupAlive(pid) : pidAlive(pid));
  const t0 = Date.now();
  return new Promise(done => {
    const tick = () => {
      if (!alive()) return done(true);
      if (Date.now() - t0 >= graceMs) { try { process.kill(target, 'SIGKILL'); } catch {} return done(true); }
      setTimeout(tick, 50);
    };
    tick();
  });
}

/**
 * Run one delegate: write its metadata and transcript to [root]/<session>/<id>.{meta.json,jsonl} while it works.
 * The agent runs in its own process group: [stop] (and stopDelegate) end it with its children.
 * Returns { pid, stop(), done: Promise<{ code, reply, error }> }.
 */
export function runDelegate({ session, id, harness, prompt, role = '', model = null, effort = null, cwd = process.cwd(), root = DELEGATES_DIR, program, graceMs = 2000 }) {
  const dir = join(root, session);
  mkdirSync(dir, { recursive: true });
  const logFile = join(dir, `${id}.jsonl`);
  const work = join(dir, `${id}.run`);
  const cmd = delegateCommand(harness, { prompt, model, effort, work, program });
  if (cmd.source) mkdirSync(cmd.source, { recursive: true });
  const meta = {
    id, session, harness, role: role || prompt.split('\n')[0].slice(0, 60),
    // Start of normalized prompt + sha1 prefix: matches parent tool_use while running or after MCP timeout.
    head: promptHead(prompt), promptHash: promptHash(prompt),
    model: model || null, effort: effort || null, cwd,
    done: false, error: null, startedAt: Date.now(), endedAt: null, pid: process.pid, result: '',
  };
  saveDelegateMeta(session, meta, root);
  const append = lines => { if (lines.length) appendFileSync(logFile, lines.map(l => JSON.stringify(l) + '\n').join('')); };
  // First bubble in SubagentScreen is the delegated task prompt.
  append([mkLine(cwd, 'user', { role: 'user', content: prompt })]);
  const setModel = m => { if (m && m !== meta.model) { meta.model = m; saveDelegateMeta(session, meta, root); } };

  let reply = '', live = '', liveLast = '', stderr = '', outcome = null, promptSeen = false;
  const keep = l => {
    // The bridge writes the prompt into its transcript as well: the log has it already.
    if (!promptSeen && l?.type === 'user' && typeof l.message?.content === 'string' && l.message.content.trim() === prompt.trim()) { promptSeen = true; return false; }
    return l?.type === 'user' || l?.type === 'assistant';
  };
  const tail = cmd.source ? jsonlTail(cmd.source) : null;
  const pull = () => {
    if (!tail) return;
    const lines = [];
    for (const raw of tail()) {
      if (cmd.kind === 'pi') lines.push(...piSessionLines(raw, cwd));
      else { try { lines.push(JSON.parse(raw)); } catch {} }
    }
    const kept = lines.filter(keep);
    for (const l of kept) {
      if (l.type !== 'assistant') continue;
      const t = textOfBlocks(l.message?.content);
      if (t) reply = t;
      if (l.message?.model) setModel(l.message.model);
    }
    append(kept);
  };

  const child = spawn(cmd.bin, cmd.args, { cwd, env: cmd.env, stdio: ['pipe', 'pipe', 'pipe'], detached: true });
  meta.pid = child.pid || process.pid;
  saveDelegateMeta(session, meta, root);
  child.stdin.on('error', () => {});
  child.stdin.write(cmd.stdin);
  if (cmd.kind === 'claude') child.stdin.end();
  const poll = tail ? setInterval(pull, 700) : null;
  let stopping = null;
  const stop = () => (stopping ||= killGroup(child.pid, graceMs));

  child.stderr.on('data', d => { stderr = (stderr + d).slice(-4000); });
  createInterface({ input: child.stdout }).on('line', line => {
    if (cmd.kind === 'claude') {
      const p = claudeStreamLine(line);
      setModel(p.model);
      if (p.reply) reply = p.reply;
      append(p.lines);
      return;
    }
    let o;
    try { o = JSON.parse(line); } catch { return; }
    if (!o || typeof o !== 'object') return;
    if (o.type === 'system' && o.model) setModel(o.model);
    // The live text: the reply when the transcript has none (pi writes its session file on its own schedule).
    if (o.type === 'stream_event' && o.event?.type === 'content_block_start') { if (live.trim()) liveLast = live; live = ''; }
    if (o.type === 'stream_event' && o.event?.delta?.type === 'text_delta') live += o.event.delta.text || '';
    // A question of the agent (a pi extension dialog, a permission): no one is there to answer it.
    if (o.type === 'control_request' && o.request_id != null) {
      child.stdin.write(JSON.stringify({ type: 'control_response', response: { request_id: o.request_id, response: { behavior: 'deny', message: 'A delegate cannot ask the user.' } } }) + '\n');
    }
    if (o.type === 'result' && !outcome) {
      outcome = { error: o.is_error ? (String(o.result || '').trim() || 'Error') : null };
      pull();
      stop(); // one task, one turn: the bridge and the agent end with their group
    }
  });

  const done = new Promise(resolve => {
    let ended = false;
    const finish = (code, signal, spawnError) => {
      if (ended) return;
      ended = true;
      if (poll) clearInterval(poll);
      pull();
      if (!reply) reply = (live.trim() || liveLast).trim();
      let error = spawnError || null;
      if (!error && outcome) error = outcome.error;
      else if (!error && cmd.kind === 'claude' && code !== 0) error = signal ? `Killed (${signal})` : (stderr.trim().split('\n').pop() || `Exit ${code}`);
      else if (!error && !outcome && cmd.kind !== 'claude') error = signal ? `Killed (${signal})` : (stderr.trim().split('\n').pop() || `Exit ${code}`);
      // stopDelegate wrote its own reason first: keep it.
      let disk = null;
      try { disk = JSON.parse(readFileSync(join(dir, `${id}.meta.json`), 'utf8')); } catch {}
      if (disk?.done && disk.error) error = disk.error;
      Object.assign(meta, { done: true, endedAt: disk?.done && disk.endedAt ? disk.endedAt : Date.now(), result: reply.slice(0, 4000), error, model: meta.model || disk?.model || null });
      saveDelegateMeta(session, meta, root);
      resolve({ code: error ? (cmd.kind === 'claude' && code ? code : 1) : 0, reply, error });
    };
    child.on('error', e => finish(1, null, e.message));
    child.on('close', (code, signal) => finish(code, signal));
  });
  return { pid: child.pid, stop, done };
}

function pidAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try { process.kill(pid, 0); return true; } catch (e) { return e?.code === 'EPERM'; }
}

/** List all delegate runs of [session] (newest first). Automatically marks dead PIDs as done. */
export function listDelegates(session, root = DELEGATES_DIR) {
  if (!SAFE_ID.test(session || '')) return [];
  const dir = join(root, session);
  let files = [];
  try { files = readdirSync(dir).filter(f => f.endsWith('.meta.json')); } catch { return []; }
  const out = [];
  for (const f of files) {
    try {
      const m = JSON.parse(readFileSync(join(dir, f), 'utf8'));
      if (!m?.id) continue;
      if (!m.done && m.pid && !pidAlive(m.pid)) {
        m.done = true;
        m.endedAt ||= Date.now();
        try { writeAtomic(join(dir, f), JSON.stringify(m)); } catch {}
      }
      out.push(m);
    } catch {}
  }
  return out.sort((a, b) => (b.startedAt || 0) - (a.startedAt || 0));
}

/** Read steps & stats of one delegate [id] in [session], parsed via [parseLines] (chatItems). Returns null if not found. */
export function delegateSteps(session, id, parseLines, root = DELEGATES_DIR) {
  if (!SAFE_ID.test(session || '') || !SAFE_ID.test(id || '')) return null;
  const dir = join(root, session);
  const metaPath = join(dir, `${id}.meta.json`);
  if (!existsSync(metaPath)) return null;
  let meta;
  try { meta = JSON.parse(readFileSync(metaPath, 'utf8')); } catch { return null; }
  if (!meta.done && meta.pid && !pidAlive(meta.pid)) {
    meta.done = true;
    meta.endedAt ||= Date.now();
    try { writeAtomic(metaPath, JSON.stringify(meta)); } catch {}
  }
  let raw = '';
  try { raw = readFileSync(join(dir, `${id}.jsonl`), 'utf8'); } catch {}
  const items = raw ? raw.split('\n').flatMap(l => (l ? parseLines(l) : [])) : [];
  const stats = subagentStats(raw);
  if (stats && !stats.model && meta.model) stats.model = meta.model;
  return {
    found: true,
    title: meta.role || `${meta.harness || 'Subagent'}`,
    harness: meta.harness || null,
    model: stats?.model || meta.model || null,
    effort: meta.effort || null,
    done: !!meta.done,
    delegateId: meta.id,
    items,
    stats,
  };
}

/** Pure: first 200 chars of whitespace-normalized [prompt], used as fallback prefix match. */
export function promptHead(prompt) {
  return String(prompt || '').replace(/\s+/g, ' ').trim().slice(0, 200);
}

/** Pure: 8-char sha1 prefix of trimmed [prompt] for exact tool-call matching. */
export function promptHash(prompt) {
  const s = String(prompt || '').trim();
  return s ? createHash('sha1').update(s).digest('hex').slice(0, 8) : '';
}

/** Find a delegate matching a parent tool call id (or a delegate id directly) in [session]. */
export function findDelegate(session, toolOrId, transcriptText = '', root = DELEGATES_DIR) {
  if (!SAFE_ID.test(session || '')) return null;
  const list = listDelegates(session, root);
  if (!list.length) return null;
  const direct = list.find(d => d.id === toolOrId || d.tool === toolOrId);
  if (direct) return direct;
  if (!transcriptText || !toolOrId) return null;

  const { marker, input } = findToolCallInTranscript(transcriptText, toolOrId);
  if (marker) return list.find(d => d.id === marker.id) || null;
  if (!input) return null;

  // No marker in tool_result (still running, or timed out on MCP): match by promptHash, then role + head.
  // Prefer running (!d.done) first, then newest finished match.
  const pick = matches => matches.find(d => !d.done) || matches[0] || null;
  const bash = typeof input.command === 'string' ? parseDelegateBash(input.command) : null;
  const harness = (typeof input.harness === 'string' && input.harness.toLowerCase()) || bash?.harness || null;
  const byHarness = harness ? list.filter(d => !d.harness || d.harness === harness) : list;

  if (typeof input.prompt === 'string' && input.prompt.trim()) {
    const hash = promptHash(input.prompt);
    const exact = byHarness.filter(d => d.promptHash && d.promptHash === hash);
    if (exact.length) {
      const role = typeof input.role === 'string' ? input.role.trim() : '';
      const withRole = role ? exact.filter(d => d.role === role) : [];
      return pick(withRole.length ? withRole : exact);
    }
  }

  const role = typeof input.role === 'string' ? input.role.trim() : (bash?.role || '');
  const rawHay = typeof input.prompt === 'string' ? input.prompt : input.command;
  const hay = String(rawHay || '').replace(/\s+/g, ' ').trim();
  if (!hay) return null;
  const headMatches = byHarness.filter(d => {
    const h = promptHead(d.head);
    return h && hay.includes(h) && (!role || d.role === role);
  });
  if (!headMatches.length) return null;
  headMatches.sort((a, b) => (Number(!!a.done) - Number(!!b.done)) || (promptHead(b.head).length - promptHead(a.head).length));
  return headMatches[0];
}

function resultTextOf(content) {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return '';
  return content.map(b => (typeof b === 'string' ? b : (b?.text || ''))).join('\n');
}

/**
 * Scan [text] for the `tool_result` marker and `tool_use` input belonging only to [toolId].
 * Parses JSONL lines instead of slicing so parallel sibling results never hijack each other.
 */
function findToolCallInTranscript(text, toolId) {
  let marker = null;
  let input = null;
  for (const line of text.split('\n')) {
    if (!line || !line.includes(toolId)) continue;
    let obj;
    try { obj = JSON.parse(line); } catch { continue; }
    if (obj?.type === 'tool_result' && (obj.tool_use_id === toolId || obj.id === toolId)) {
      const hit = extractDelegateMarker(resultTextOf(obj.content ?? obj.output));
      if (hit) marker = hit;
      continue;
    }
    if (obj?.type === 'tool_use' && obj.id === toolId) {
      input = obj.input && typeof obj.input === 'object' ? obj.input : {};
      continue;
    }
    const content = obj?.message?.content ?? obj?.content;
    if (!Array.isArray(content)) continue;
    for (const b of content) {
      if (!b || typeof b !== 'object') continue;
      if (b.type === 'tool_result' && b.tool_use_id === toolId) {
        const hit = extractDelegateMarker(resultTextOf(b.content ?? b.output));
        if (hit) marker = hit;
      } else if (b.type === 'tool_use' && b.id === toolId) {
        input = b.input && typeof b.input === 'object' ? b.input : {};
      }
    }
  }
  return { marker, input };
}

/** Stop a running delegate [id] of [session]. Returns true if found. */
export function stopDelegate(session, id, root = DELEGATES_DIR, graceMs = 2000) {
  if (!SAFE_ID.test(session || '') || !SAFE_ID.test(id || '')) return false;
  const metaPath = join(root, session, `${id}.meta.json`);
  if (!existsSync(metaPath)) return false;
  let meta;
  try { meta = JSON.parse(readFileSync(metaPath, 'utf8')); } catch { return false; }
  // The agent leads its own process group: its tool commands and MCP servers end with it.
  if (meta.pid && !meta.done) killGroup(meta.pid, graceMs);
  meta.done = true;
  meta.error = 'Stopped by user';
  meta.endedAt = Date.now();
  try { writeAtomic(metaPath, JSON.stringify(meta)); } catch {}
  return true;
}

/** Save initial or updated delegate metadata. */
export function saveDelegateMeta(session, meta, root = DELEGATES_DIR) {
  if (!SAFE_ID.test(session || '') || !SAFE_ID.test(meta?.id || '')) return;
  const dir = join(root, session);
  mkdirSync(dir, { recursive: true });
  writeAtomic(join(dir, `${meta.id}.meta.json`), JSON.stringify(meta));
}
