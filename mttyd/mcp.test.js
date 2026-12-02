import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { mcpRequest, userAcpConfig } from './mcp.mjs';

const home = () => mkdtempSync(join(tmpdir(), 'mcp-'));
const claudeFile = h => join(h, '.claude.json');

test('claude: save keeps the other keys, list hides env values', () => {
  const h = home();
  writeFileSync(claudeFile(h), JSON.stringify({ userID: 'x', projects: { '/a': { k: 1 } }, mcpServers: { old: { command: 'a' } } }));
  const r = mcpRequest({ harness: 'claude', action: 'save', name: 'gh', transport: 'stdio', command: 'npx', args: ['-y', 'gh'], env: { TOKEN: 'secret' } }, h);
  const gh = r.servers.find(s => s.name === 'gh');
  assert.deepEqual([gh.transport, gh.command, gh.args, gh.env, gh.enabled], ['stdio', 'npx', ['-y', 'gh'], ['TOKEN'], true]);
  assert.ok(!JSON.stringify(r).includes('secret'));
  const file = JSON.parse(readFileSync(claudeFile(h), 'utf8'));
  assert.equal(file.userID, 'x'); assert.deepEqual(file.projects, { '/a': { k: 1 } }); assert.equal(file.mcpServers.gh.env.TOKEN, 'secret');
  assert.ok(file.mcpServers.old);
});

test('update with a null env value keeps the secret', () => {
  const h = home();
  mcpRequest({ harness: 'claude', action: 'save', name: 's', command: 'c', env: { A: '1' } }, h);
  mcpRequest({ harness: 'claude', action: 'save', name: 's', command: 'c2', env: { A: null, B: '2' } }, h);
  assert.deepEqual(JSON.parse(readFileSync(claudeFile(h), 'utf8')).mcpServers.s, { command: 'c2', args: [], env: { A: '1', B: '2' } });
});

test('toggle moves a server out of and back into mcpServers', () => {
  const h = home();
  mcpRequest({ harness: 'claude', action: 'save', name: 's', transport: 'http', url: 'https://x.test/mcp', headers: { Authorization: 'Bearer z' } }, h);
  let r = mcpRequest({ harness: 'claude', action: 'toggle', name: 's', enabled: false }, h);
  let f = JSON.parse(readFileSync(claudeFile(h), 'utf8'));
  assert.equal(f.mcpServers.s, undefined); assert.ok(f.mttyDisabledMcpServers.s);
  assert.deepEqual([r.servers[0].enabled, r.servers[0].transport, r.servers[0].headers], [false, 'http', ['Authorization']]);
  mcpRequest({ harness: 'claude', action: 'toggle', name: 's', enabled: true }, h);
  f = JSON.parse(readFileSync(claudeFile(h), 'utf8'));
  assert.ok(f.mcpServers.s); assert.equal(f.mttyDisabledMcpServers, undefined);
});

test('remove deletes from both places; rename moves the entry', () => {
  const h = home();
  mcpRequest({ harness: 'claude', action: 'save', name: 'a', command: 'c' }, h);
  mcpRequest({ harness: 'claude', action: 'save', oldName: 'a', name: 'b', command: 'c' }, h);
  assert.deepEqual(mcpRequest({ harness: 'claude', action: 'list' }, h).servers.map(s => s.name), ['b']);
  mcpRequest({ harness: 'claude', action: 'toggle', name: 'b', enabled: false }, h);
  assert.deepEqual(mcpRequest({ harness: 'claude', action: 'remove', name: 'b' }, h).servers, []);
});

test('antigravity: built-ins listed, read-only; user servers feed ACP', () => {
  const h = home();
  let r = mcpRequest({ harness: 'antigravity', action: 'list' }, h);
  assert.deepEqual(r.servers.filter(s => s.builtin).map(s => s.name), ['phone', 'browser']);
  r = mcpRequest({ harness: 'antigravity', action: 'save', name: 'phone', command: 'x' }, h);
  assert.match(r.error, /built-in/);
  mcpRequest({ harness: 'antigravity', action: 'save', name: 'a', command: 'node', args: ['s.js'], env: { K: 'v' } }, h);
  mcpRequest({ harness: 'antigravity', action: 'save', name: 'b', command: 'node' }, h);
  mcpRequest({ harness: 'antigravity', action: 'toggle', name: 'b', enabled: false }, h);
  assert.deepEqual(Object.keys(userAcpConfig(h).mcpServers), ['a']);
});

test('bad input errors and a broken file is not overwritten', () => {
  const h = home();
  assert.match(mcpRequest({ harness: 'claude', action: 'save', name: 'a b', command: 'c' }, h).error, /name/);
  assert.match(mcpRequest({ harness: 'claude', action: 'save', name: 'a', transport: 'http', url: 'x' }, h).error, /URL/);
  assert.match(mcpRequest({ harness: 'claude', action: 'toggle', name: 'zz', enabled: true }, h).error, /No server/);
  writeFileSync(claudeFile(h), '{broken');
  mcpRequest({ harness: 'claude', action: 'save', name: 'a', command: 'c' }, h);
  assert.equal(readFileSync(claudeFile(h), 'utf8'), '{broken');
  assert.equal(mcpRequest({ harness: 'codex' }, h).supported, false);
});
