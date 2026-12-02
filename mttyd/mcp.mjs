// The MCP servers of the user, per agent: the "MCP" page of Settings, Agents, an agent.
// claude: ~/.claude.json, key mcpServers. antigravity: ~/.config/mtty/agy-mcp.json, key mcpServers (mtty reads it for each ACP session).
// Both files may hold other keys: a write changes only mcpServers and mttyDisabledMcpServers. A disabled server moves to
// mttyDisabledMcpServers (same shape), so the agent does not load it and the entry stays complete. The files hold env values and
// headers (secrets): a list gives their keys only.
import { existsSync, mkdirSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { writeAtomic } from './atomic.js';

const FILES = { claude: ['.claude.json'], antigravity: ['.config', 'mtty', 'agy-mcp.json'] };
const DISABLED = 'mttyDisabledMcpServers';
/** The servers that mtty adds to every antigravity session. The user cannot change them. */
const BUILTIN = [
  { name: 'phone', transport: 'stdio', command: 'mtty-api', args: ['mcp'] },
  { name: 'browser', transport: 'stdio', command: 'mtty-browser', args: ['mcp'] },
];
export const MCP_AGENTS = Object.keys(FILES);

const fileOf = (home, harness) => join(home, ...FILES[harness]);
const plain = o => (o && typeof o === 'object' && !Array.isArray(o) ? o : {});

function read(file) {
  if (!existsSync(file)) return {};
  return plain(JSON.parse(readFileSync(file, 'utf8'))); // A broken file throws: never write over it.
}

/** Pure: the view of one server entry. Values of env and headers stay out. */
export function view(name, s, enabled) {
  const url = typeof s.url === 'string' ? s.url : '';
  const transport = url ? (s.type === 'sse' ? 'sse' : 'http') : 'stdio';
  return {
    name, transport, enabled, builtin: false,
    command: typeof s.command === 'string' ? s.command : '',
    args: Array.isArray(s.args) ? s.args.map(String) : [],
    url,
    env: Object.keys(plain(s.env)),
    headers: Object.keys(plain(s.headers)),
  };
}

/** Pure: { harness, file, servers } of the parsed config [json]. */
export function listMcp(harness, json) {
  const on = Object.entries(plain(json.mcpServers)).map(([n, s]) => view(n, plain(s), true));
  const off = Object.entries(plain(json[DISABLED])).map(([n, s]) => view(n, plain(s), false));
  const builtin = harness === 'antigravity' ? BUILTIN.map(b => ({ ...b, url: '', env: [], headers: [], enabled: true, builtin: true })) : [];
  return [...builtin, ...on, ...off];
}

/** Pure: the server entry for a save request [m]. [old] is the entry now: a secret value that the request leaves null stays. */
export function buildServer(m, old = {}) {
  const keep = (next, was) => {
    const out = {};
    for (const [k, v] of Object.entries(plain(next))) {
      if (v === null || v === undefined) { if (plain(was)[k] !== undefined) out[k] = was[k]; } else out[String(k)] = String(v);
    }
    return out;
  };
  const transport = m.transport === 'http' || m.transport === 'sse' ? m.transport : 'stdio';
  if (transport === 'stdio') {
    const command = String(m.command || '').trim();
    if (!command) throw new Error('The command is empty.');
    const env = keep(m.env, old.env);
    return { command, args: (Array.isArray(m.args) ? m.args : []).map(String), ...(Object.keys(env).length && { env }) };
  }
  const url = String(m.url || '').trim();
  if (!/^https?:\/\//.test(url)) throw new Error('The URL must start with http:// or https://.');
  const headers = keep(m.headers, old.headers);
  return { type: transport, url, ...(Object.keys(headers).length && { headers }) };
}

const NAME = /^[\w.-]{1,64}$/;

/** Pure: the config [json] after the action. Throws a message for the user. Other keys stay as they are. */
export function applyMcp(harness, json, m) {
  const name = String(m.name || '');
  if (!NAME.test(name)) throw new Error('The name needs 1 to 64 letters, digits, ".", "_" or "-".');
  if (harness === 'antigravity' && BUILTIN.some(b => b.name === name)) throw new Error(`"${name}" is a built-in server of mtty.`);
  const out = { ...json, mcpServers: { ...plain(json.mcpServers) }, [DISABLED]: { ...plain(json[DISABLED]) } };
  const live = out.mcpServers, off = out[DISABLED];
  const where = name in live ? live : name in off ? off : null;
  if (m.action === 'remove') { if (where) delete where[name]; }
  else if (m.action === 'toggle') {
    if (!where) throw new Error(`No server "${name}".`);
    const to = m.enabled ? live : off;
    if (where !== to) { to[name] = where[name]; delete where[name]; }
  } else if (m.action === 'save') {
    const rename = m.oldName && m.oldName !== name ? String(m.oldName) : '';
    if (rename && where) throw new Error(`A server "${name}" exists.`);
    const from = rename ? (rename in live ? live : rename in off ? off : null) : where;
    const old = plain(from?.[rename || name]);
    const target = (m.enabled ?? from !== off) ? live : off;
    if (rename && from) delete from[rename];
    delete live[name]; delete off[name];
    target[name] = buildServer(m, old);
  } else throw new Error('Unknown action.');
  if (!Object.keys(off).length) delete out[DISABLED];
  return out;
}

/** { harness, servers } for an agent. [home] is for tests. */
export function mcpList(harness, home = homedir()) {
  if (!FILES[harness]) return { harness, servers: [], supported: false };
  return { harness, supported: true, servers: listMcp(harness, read(fileOf(home, harness))) };
}

/** Runs a request { action: list|save|remove|toggle, harness, name, ... } and gives the reply body. */
export function mcpRequest(m, home = homedir()) {
  const harness = String(m.harness || '');
  if (!FILES[harness]) return { harness, servers: [], supported: false, error: 'This agent has no MCP page.' };
  if (m.action === 'list' || !m.action) { try { return mcpList(harness, home); } catch (e) { return { harness, supported: true, servers: [], error: e.message }; } }
  try {
    const file = fileOf(home, harness);
    const next = applyMcp(harness, read(file), m);
    mkdirSync(dirname(file), { recursive: true });
    writeAtomic(file, JSON.stringify(next, null, 2) + '\n');
    return mcpList(harness, home);
  } catch (e) {
    let now = { harness, supported: true, servers: [] };
    try { now = mcpList(harness, home); } catch {}
    return { ...now, error: e.message };
  }
}

/** The enabled servers of the user for the ACP agents: a Claude-style config for acpMcpServers. Stdio only. */
export function userAcpConfig(home = homedir()) {
  try { return { mcpServers: plain(read(fileOf(home, 'antigravity')).mcpServers) }; } catch { return { mcpServers: {} }; }
}
