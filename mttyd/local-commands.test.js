// Run: node --test mttyd/local-commands.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { localCommand, LOCAL_COMMANDS } from './local-commands.js';

const dir = mkdtempSync(join(tmpdir(), 'lc-'));
const cfg = join(dir, 'cfg'), cwd = join(dir, 'proj');
mkdirSync(join(cwd, '.claude'), { recursive: true }); mkdirSync(cfg, { recursive: true });
writeFileSync(join(cwd, 'CLAUDE.md'), 'rules');
writeFileSync(join(cwd, '.claude', 'settings.json'), JSON.stringify({ permissions: { allow: ['Bash(ls:*)'], deny: ['Read(.env)'] }, hooks: { Stop: [{ hooks: [{ type: 'command', command: 'echo done' }] }] } }));
let mode = null;
const ctx = { cwd, configDir: cfg, version: '2.1.319', state: { model: 'm', permissionMode: 'default', sessionId: 's' }, commands: [{ name: 'a', description: 'b' }], items: [{ kind: 'user', text: 'hi' }, { kind: 'text', text: 'yo' }], transcript: 't', setMode: async m => { mode = m; } };

test('local commands: files and settings show up', async () => {
  assert.match(await localCommand('/memory', ctx), /CLAUDE\.md/);
  assert.match(await localCommand('/permissions', ctx), /Bash\(ls:\*\)[\s\S]*Read\(\.env\)/);
  assert.match(await localCommand('/hooks', ctx), /Stop.*echo done/);
  assert.match(await localCommand('/help', ctx), /`\/a`: b/);
});

test('local commands: /plan sets the mode, /export writes a file', async () => {
  await localCommand('/plan', ctx);
  assert.equal(mode, 'plan');
  assert.match(await localCommand('/export', ctx), /claude-export-.*\.md/);
});

test('local commands: Claude Code keeps the commands it runs itself', async () => {
  for (const c of ['/context', '/cost', '/model sonnet', '/compact', 'hello']) assert.equal(await localCommand(c, ctx), null);
  assert.ok(LOCAL_COMMANDS.includes('status'));
});

test('localCommand: a name of Object.prototype is no command', async () => {
  for (const name of ['constructor', 'valueof', '__proto__']) assert.equal(await localCommand(`/${name}`, {}), null);
});
