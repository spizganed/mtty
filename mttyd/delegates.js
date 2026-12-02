// Cross-harness delegated subagents: run another installed CLI agent (Claude Code, Codex, OpenCode, Antigravity, pi,
// Oh My Pi, Hermes) as a tracked subagent of the current mtty session. Each run writes metadata and a normalized
// Claude-format JSONL transcript to ~/.local/share/mtty/delegates/<session>/<id>.{meta.json,jsonl}, so SubagentScreen
// shows live steps, harness icon, model, effort and stats regardless of which harness started it.
import { closeSync, existsSync, mkdirSync, openSync, readdirSync, readFileSync, readSync, statSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { writeAtomic } from './atomic.js';
import { subagentStats } from './subagent-stats.js';
import { toolInput, toolName } from './tools.js';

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

/**
 * Pure: build the real CLI command `{ bin, args, stdin, env }` for delegating to [harness].
 * Always invokes the real installed CLI binary (never a third-party Agent SDK).
 */
export function delegateCommand(harness, { prompt, model, effort, home = homedir() }) {
  const h = String(harness || '').toLowerCase();
  if (!DELEGATE_HARNESSES.has(h)) throw new Error(`Unsupported delegate harness: ${harness}`);
  if (model && !SAFE_MODEL.test(model)) throw new Error(`Invalid model: ${model}`);
  if (effort && !SAFE_EFFORT.test(effort)) throw new Error(`Invalid effort: ${effort}`);
  const text = String(prompt || '').trim();
  if (!text) throw new Error('Prompt is empty');
  const conf = join(home, '.config', 'mtty');
  const env = { ...process.env, PATH: `${join(home, '.local', 'bin')}:${join(home, '.opencode', 'bin')}:${process.env.PATH || ''}` };
  // Never pass parent Claude Code internal entrypoint vars into child agents.
  delete env.CLAUDECODE;
  delete env.CLAUDE_CODE_ENTRYPOINT;

  switch (h) {
    case 'claude': {
      const args = ['-p', '--output-format', 'stream-json', '--verbose', '--permission-mode', 'bypassPermissions'];
      if (model) args.push('--model', model);
      if (effort && effort !== 'default') args.push('--effort', effort);
      env.IS_SANDBOX = '1';
      env.DISABLE_AUTOUPDATER = '1';
      return { bin: 'claude', args, stdin: text, env };
    }
    case 'codex': {
      const args = ['exec', '--json', '--dangerously-bypass-approvals-and-sandbox'];
      if (model) args.push('--model', model);
      if (effort && effort !== 'default') args.push('-c', `model_reasoning_effort="${effort}"`);
      args.push('-');
      return { bin: 'codex', args, stdin: text, env };
    }
    case 'opencode': {
      const args = ['run', '--format', 'json'];
      if (model) args.push('--model', model);
      if (effort && effort !== 'default') args.push('--variant', effort);
      args.push(text);
      return { bin: 'opencode', args, stdin: null, env };
    }
    case 'antigravity': {
      const agySh = join(conf, 'agy.sh');
      const args = existsSync(agySh) ? [agySh] : [];
      args.push('-p', text, '--output-format', 'stream-json', '--dangerously-skip-permissions');
      if (model) args.push('--model', model);
      if (effort && effort !== 'default') args.push('--effort', effort);
      env.MTTY_AGY_TRUST = '1';
      return { bin: existsSync(agySh) ? 'sh' : 'agy', args, stdin: null, env };
    }
    case 'pi':
    case 'pimono': {
      const script = join(conf, h === 'pi' ? 'omp.sh' : 'pimono.sh');
      const args = existsSync(script) ? [script] : [];
      args.push('-p', '--mode', 'json');
      if (model) args.push('--model', model);
      if (effort && effort !== 'default') args.push('--thinking', effort);
      args.push(text);
      return { bin: existsSync(script) ? 'sh' : (h === 'pi' ? 'omp' : 'pi'), args, stdin: null, env };
    }
    case 'hermes': {
      const args = ['chat', '-q', text];
      if (model) args.push('--model', model);
      return { bin: 'hermes', args, stdin: null, env };
    }
    default:
      throw new Error(`Unsupported delegate harness: ${harness}`);
  }
}

/**
 * Pure: normalize one stdout line from a delegated child CLI into `{ lines: object[], reply?: string, model?: string }`,
 * where `lines` are Claude-format JSONL records compatible with `chatItems` and `subagentStats`.
 */
export function normalizeDelegateLine(harness, rawLine, cwd = '') {
  const trimmed = String(rawLine || '').trim();
  if (!trimmed) return { lines: [] };
  const h = String(harness || '').toLowerCase();
  const ts = new Date().toISOString();
  const mk = (type, message, extra = {}) => ({ timestamp: ts, isSidechain: false, type, uuid: randomUUID(), cwd, message, ...extra });

  let obj = null;
  if (trimmed.startsWith('{')) {
    try { obj = JSON.parse(trimmed); } catch {}
  }

  // Claude stream-json already matches the exact transcript schema.
  if (h === 'claude' && obj) {
    if (obj.type === 'assistant' || obj.type === 'user') {
      let reply;
      if (obj.type === 'assistant') {
        const c = obj.message?.content;
        const t = (Array.isArray(c) ? c.filter(b => b?.type === 'text').map(b => b.text).join('\n') : typeof c === 'string' ? c : '').trim();
        if (t) reply = t;
      }
      return { lines: [obj], ...(reply && { reply }), ...(obj.message?.model && { model: obj.message.model }) };
    }
    if (obj.type === 'system' && obj.subtype === 'init' && obj.model) return { lines: [], model: obj.model };
    if (obj.type === 'result' && typeof obj.result === 'string' && obj.result.trim()) return { lines: [], reply: obj.result.trim() };
    return { lines: [] };
  }

  // Codex `codex exec --json` events.
  if (h === 'codex' && obj) {
    if (obj.type === 'item.completed' && obj.item) {
      const it = obj.item;
      if (it.type === 'agent_message' && it.text) return { lines: [mk('assistant', { role: 'assistant', content: [{ type: 'text', text: it.text }] })], reply: it.text.trim() };
      if (it.type === 'reasoning' && it.text) return { lines: [mk('assistant', { role: 'assistant', content: [{ type: 'thinking', thinking: it.text }] })] };
      if (it.type === 'command_execution') {
        const id = it.id || randomUUID();
        return {
          lines: [
            mk('assistant', { role: 'assistant', content: [{ type: 'tool_use', id, name: 'Bash', input: { command: it.command || '' } }] }),
            mk('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: id, content: String(it.aggregated_output || '').slice(0, 8000), is_error: (it.exit_code || 0) !== 0 }] }),
          ],
        };
      }
      if (it.type === 'file_change') {
        const id = it.id || randomUUID();
        const paths = (it.changes || []).map(c => c.path).filter(Boolean).join(', ');
        return {
          lines: [
            mk('assistant', { role: 'assistant', content: [{ type: 'tool_use', id, name: 'Edit', input: { file_path: paths || 'files' } }] }),
            mk('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: id, content: it.status || 'Applied', is_error: it.status === 'failed' }] }),
          ],
        };
      }
    }
    return { lines: [] };
  }

  // OpenCode `opencode run --format json` events.
  if (h === 'opencode' && obj) {
    const part = obj.part || obj;
    if (obj.type === 'text' && part.text) return { lines: [mk('assistant', { role: 'assistant', content: [{ type: 'text', text: part.text }] })], reply: String(part.text).trim() };
    if (obj.type === 'tool_use' && part.tool) {
      const id = part.callID || part.id || randomUUID();
      const name = toolName('opencode', part.tool);
      const input = toolInput(name, part.state?.input || {});
      const lines = [mk('assistant', { role: 'assistant', content: [{ type: 'tool_use', id, name, input }] })];
      if (part.state?.output !== undefined || part.state?.error) {
        lines.push(mk('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: id, content: String(part.state.error || part.state.output || '').slice(0, 8000), is_error: !!part.state.error }] }));
      }
      return { lines };
    }
    return { lines: [] };
  }

  // Antigravity `agy -p --output-format stream-json` events.
  if (h === 'antigravity' && obj) {
    if (obj.type === 'assistant' || obj.type === 'message') {
      const text = obj.content || obj.text || obj.response || '';
      if (text) return { lines: [mk('assistant', { role: 'assistant', content: [{ type: 'text', text: String(text) }] })], reply: String(text).trim(), ...(obj.model && { model: obj.model }) };
    }
    if (obj.type === 'tool_use' || obj.type === 'tool_call') {
      const id = obj.id || obj.tool_use_id || randomUUID();
      const name = toolName('agy', obj.name || obj.tool || 'Tool');
      return { lines: [mk('assistant', { role: 'assistant', content: [{ type: 'tool_use', id, name, input: toolInput(name, obj.input || obj.args || {}) }] })] };
    }
    if (obj.type === 'tool_result') {
      return { lines: [mk('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: obj.tool_use_id || obj.id || '', content: String(obj.output ?? obj.content ?? '').slice(0, 8000), is_error: !!obj.is_error }] })] };
    }
    if (obj.response && obj.status) {
      const text = String(obj.response).trim();
      return { lines: text ? [mk('assistant', { role: 'assistant', content: [{ type: 'text', text }] })] : [], ...(text && { reply: text }) };
    }
    return { lines: [] };
  }

  // pi / Oh My Pi `--mode json` events.
  if ((h === 'pi' || h === 'pimono') && obj) {
    if (obj.type === 'message_end' && obj.message?.role === 'assistant') {
      const blocks = Array.isArray(obj.message.content) ? obj.message.content : [];
      const text = blocks.filter(b => b?.type === 'text').map(b => b.text).join('\n').trim();
      if (text) return { lines: [mk('assistant', { role: 'assistant', model: obj.message.model, content: [{ type: 'text', text }] })], reply: text, ...(obj.message.model && { model: obj.message.model }) };
    }
    if (obj.type === 'tool_execution_end' && obj.toolCallId) {
      const name = toolName('pi', obj.toolName || 'Tool');
      return {
        lines: [
          mk('assistant', { role: 'assistant', content: [{ type: 'tool_use', id: obj.toolCallId, name, input: toolInput(name, obj.args || {}) }] }),
          mk('user', { role: 'user', content: [{ type: 'tool_result', tool_use_id: obj.toolCallId, content: String(obj.result?.content?.[0]?.text || obj.result || '').slice(0, 8000), is_error: !!obj.isError }] }),
        ],
      };
    }
    return { lines: [] };
  }

  // Fallback plain text (e.g. hermes or unstructured output).
  if (!obj) {
    return { lines: [mk('assistant', { role: 'assistant', content: [{ type: 'text', text: trimmed }] })], reply: trimmed };
  }
  return { lines: [] };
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
export function stopDelegate(session, id, root = DELEGATES_DIR) {
  if (!SAFE_ID.test(session || '') || !SAFE_ID.test(id || '')) return false;
  const metaPath = join(root, session, `${id}.meta.json`);
  if (!existsSync(metaPath)) return false;
  let meta;
  try { meta = JSON.parse(readFileSync(metaPath, 'utf8')); } catch { return false; }
  if (meta.pid && pidAlive(meta.pid)) {
    try { process.kill(meta.pid, 'SIGTERM'); } catch {}
  }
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
