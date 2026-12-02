// The safe settings of an agent CLI: the "Settings" page of Settings, Agents, an agent. Only the keys in FIELDS are read or
// written. Every other key (and every login file) stays untouched: a write loads the file, changes the keys of the request, and
// saves it again. A value of null removes the key.
import { existsSync, mkdirSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { writeAtomic } from './atomic.js';

const FILES = {
  claude: { settings: ['.claude', 'settings.json'] },
  antigravity: { settings: ['.gemini', 'antigravity-cli', 'settings.json'], config: ['.gemini', 'config', 'config.json'] },
};
// type: bool | string | list (of strings) | strings (map of strings) | flags (map name to boolean) | permissions ({ allow, deny } lists).
// flags on plugins keep the other keys of each entry: antigravity { name: { enabled } }.
const FIELDS = {
  claude: [
    { key: 'autoMemoryEnabled', file: 'settings', type: 'bool' },
    { key: 'skipDangerousModePermissionPrompt', file: 'settings', type: 'bool' },
    { key: 'permissions', file: 'settings', type: 'permissions' },
    { key: 'enabledPlugins', file: 'settings', type: 'flags' },
    { key: 'theme', file: 'settings', type: 'string' },
    { key: 'effortLevel', file: 'settings', type: 'string', options: ['low', 'medium', 'high', 'xhigh'] },
    { key: 'model', file: 'settings', type: 'string' },
  ],
  antigravity: [
    { key: 'model', file: 'settings', type: 'string' },
    { key: 'orchestrator', file: 'settings', type: 'strings' },
    { key: 'queuedMessages', file: 'settings', type: 'string' },
    { key: 'showTips', file: 'settings', type: 'bool' },
    { key: 'trustedWorkspaces', file: 'settings', type: 'list' },
    { key: 'plugins', file: 'config', type: 'plugins' },
  ],
};
export const CONFIG_AGENTS = Object.keys(FILES);

const plain = o => (o && typeof o === 'object' && !Array.isArray(o) ? o : {});
const strList = a => (Array.isArray(a) ? a.map(String) : []);
const path = (home, harness, file) => join(home, ...FILES[harness][file]);

function read(file) {
  if (!existsSync(file)) return {};
  return plain(JSON.parse(readFileSync(file, 'utf8'))); // A broken file throws: never write over it.
}

/** Pure: the value of a field as the UI sees it. */
export function shown(f, raw) {
  switch (f.type) {
    case 'bool': return typeof raw === 'boolean' ? raw : null;
    case 'string': return typeof raw === 'string' ? raw : null;
    case 'list': return Array.isArray(raw) ? strList(raw) : null;
    case 'strings': return raw && typeof raw === 'object' ? Object.fromEntries(Object.entries(plain(raw)).map(([k, v]) => [k, String(v)])) : null;
    case 'flags': return raw && typeof raw === 'object' ? Object.fromEntries(Object.entries(plain(raw)).map(([k, v]) => [k, v === true])) : null;
    case 'plugins': return raw && typeof raw === 'object' ? Object.fromEntries(Object.entries(plain(raw)).map(([k, v]) => [k, plain(v).enabled !== false])) : null;
    case 'permissions': return { allow: strList(plain(raw).allow), deny: strList(plain(raw).deny) };
  }
}

/** Pure: the value to store for a request value [v], or throws. [old] is the stored value. */
export function stored(f, v, old) {
  const bad = () => { throw new Error(`Bad value for ${f.key}.`); };
  switch (f.type) {
    case 'bool': return typeof v === 'boolean' ? v : bad();
    case 'string': return typeof v === 'string' ? v : bad();
    case 'list': return Array.isArray(v) ? strList(v) : bad();
    case 'strings': return v && typeof v === 'object' && !Array.isArray(v) ? Object.fromEntries(Object.entries(v).map(([k, x]) => [k, String(x)])) : bad();
    case 'flags': return v && typeof v === 'object' && !Array.isArray(v) ? Object.fromEntries(Object.entries(v).map(([k, x]) => [k, !!x])) : bad();
    case 'plugins': {
      if (!v || typeof v !== 'object' || Array.isArray(v)) bad();
      return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, { ...plain(plain(old)[k]), enabled: !!x }]));
    }
    case 'permissions': {
      if (!v || typeof v !== 'object') bad();
      return { ...plain(old), ...(v.allow !== undefined && { allow: strList(v.allow) }), ...(v.deny !== undefined && { deny: strList(v.deny) }) };
    }
  }
}

/** Pure: a short summary of the hooks in the settings: [{ event, count }]. Read only. */
export function hooksSummary(hooks) {
  return Object.entries(plain(hooks)).map(([event, groups]) => ({
    event, count: (Array.isArray(groups) ? groups : []).reduce((n, g) => n + (Array.isArray(g?.hooks) ? g.hooks.length : 0), 0),
  }));
}

/** { harness, fields: [{ key, type, options?, value }], hooks? } */
export function configList(harness, home = homedir()) {
  if (!FILES[harness]) return { harness, supported: false, fields: [] };
  const docs = Object.fromEntries(Object.keys(FILES[harness]).map(k => [k, read(path(home, harness, k))]));
  return {
    harness, supported: true,
    fields: FIELDS[harness].map(f => ({ key: f.key, type: f.type, ...(f.options && { options: f.options }), value: shown(f, docs[f.file][f.key]) })),
    ...(harness === 'claude' && { hooks: hooksSummary(docs.settings.hooks) }),
  };
}

/** Runs { harness, set?: { key: value|null } } and gives the reply body. Without `set` it only lists. */
export function configRequest(m, home = homedir()) {
  const harness = String(m.harness || '');
  if (!FILES[harness]) return { harness, supported: false, fields: [], error: 'This agent has no settings page.' };
  const set = plain(m.set);
  if (!Object.keys(set).length) { try { return configList(harness, home); } catch (e) { return { harness, supported: true, fields: [], error: e.message }; } }
  try {
    const fields = FIELDS[harness];
    const unknown = Object.keys(set).find(k => !fields.some(f => f.key === k));
    if (unknown) throw new Error(`Unknown setting ${unknown}.`);
    const docs = {};
    for (const [key, v] of Object.entries(set)) {
      const f = fields.find(x => x.key === key);
      const doc = docs[f.file] ||= read(path(home, harness, f.file));
      if (v === null) delete doc[key]; else doc[key] = stored(f, v, doc[key]);
    }
    for (const [k, doc] of Object.entries(docs)) {
      const file = path(home, harness, k);
      mkdirSync(dirname(file), { recursive: true });
      writeAtomic(file, JSON.stringify(doc, null, 2) + '\n');
    }
    return configList(harness, home);
  } catch (e) {
    let now = { harness, supported: true, fields: [] };
    try { now = configList(harness, home); } catch {}
    return { ...now, error: e.message };
  }
}
