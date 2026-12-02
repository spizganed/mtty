import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { configRequest } from './agent-config.mjs';

const home = () => mkdtempSync(join(tmpdir(), 'cfg-'));
const put = (h, rel, o) => { const f = join(h, ...rel); mkdirSync(join(f, '..'), { recursive: true }); writeFileSync(f, JSON.stringify(o)); return f; };
const val = (r, k) => r.fields.find(f => f.key === k).value;

test('claude: list, set, unknown keys and hooks kept', () => {
  const h = home();
  const f = put(h, ['.claude', 'settings.json'], { env: { A: '1' }, hooks: { Stop: [{ hooks: [{}, {}] }] }, permissions: { allow: ['Bash(ls)'], defaultMode: 'plan' }, theme: 'dark' });
  let r = configRequest({ harness: 'claude' }, h);
  assert.deepEqual(val(r, 'permissions'), { allow: ['Bash(ls)'], deny: [] });
  assert.deepEqual(r.hooks, [{ event: 'Stop', count: 2 }]);
  assert.equal(val(r, 'autoMemoryEnabled'), null);
  r = configRequest({ harness: 'claude', set: { autoMemoryEnabled: false, permissions: { deny: ['Bash(rm:*)'] }, theme: null, enabledPlugins: { 'p@m': true } } }, h);
  assert.equal(r.error, undefined);
  const j = JSON.parse(readFileSync(f, 'utf8'));
  assert.deepEqual(j.permissions, { allow: ['Bash(ls)'], defaultMode: 'plan', deny: ['Bash(rm:*)'] });
  assert.deepEqual([j.autoMemoryEnabled, j.theme, j.env, j.enabledPlugins], [false, undefined, { A: '1' }, { 'p@m': true }]);
  assert.equal(j.hooks.Stop[0].hooks.length, 2);
});

test('rejects unknown keys and wrong types, writes nothing', () => {
  const h = home();
  const f = put(h, ['.claude', 'settings.json'], { a: 1 });
  assert.match(configRequest({ harness: 'claude', set: { apiKeyHelper: 'x' } }, h).error, /Unknown/);
  assert.match(configRequest({ harness: 'claude', set: { model: 5 } }, h).error, /Bad value/);
  assert.deepEqual(JSON.parse(readFileSync(f, 'utf8')), { a: 1 });
  assert.equal(configRequest({ harness: 'nope' }, h).supported, false);
});

test('antigravity: two files, plugin entries keep other keys', () => {
  const h = home();
  const s = put(h, ['.gemini', 'antigravity-cli', 'settings.json'], { model: 'M', showFeedbackSurvey: false, orchestrator: { planner: 'P', executor: 'E' }, trustedWorkspaces: ['/'] });
  const c = put(h, ['.gemini', 'config', 'config.json'], { plugins: { swarm: { enabled: true, extra: 1 } }, other: 2 });
  let r = configRequest({ harness: 'antigravity' }, h);
  assert.deepEqual(val(r, 'plugins'), { swarm: true });
  assert.deepEqual(val(r, 'orchestrator'), { planner: 'P', executor: 'E' });
  r = configRequest({ harness: 'antigravity', set: { showTips: true, trustedWorkspaces: ['/', '/x'], plugins: { swarm: false } } }, h);
  assert.equal(r.error, undefined);
  assert.deepEqual(JSON.parse(readFileSync(s, 'utf8')), { model: 'M', showFeedbackSurvey: false, orchestrator: { planner: 'P', executor: 'E' }, trustedWorkspaces: ['/', '/x'], showTips: true });
  assert.deepEqual(JSON.parse(readFileSync(c, 'utf8')), { plugins: { swarm: { enabled: false, extra: 1 } }, other: 2 });
});
