// Run: node --test mttyd/harness.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { createHarnesses } from './harness.js';

const table = {
  claude: 'claude', openrouter: 'CLAUDE_CONFIG_DIR=$HOME/.claude-or claude', claude_2: 'CLAUDE_CONFIG_DIR=/x claude',
  pi: 'omp.sh', codex: 'codex', opencode: 'opencode', local: 'omp.sh --local', shell: 'shell',
};
const h = createHarnesses(() => table);

test('Claude Code is known by its command, also for accounts and OpenRouter', () => {
  for (const n of ['claude', 'openrouter', 'claude_2']) assert.equal(h.isClaude(n), true, n);
  for (const n of ['pi', 'codex', 'opencode', 'shell', 'unknown']) assert.equal(h.isClaude(n), false, n);
});

test('pi is known by omp.sh', () => {
  assert.equal(h.isPi('pi'), true);
  assert.equal(h.isPi('local'), true);
  assert.equal(h.isPi('claude'), false);
});

test('the chat-only mode: every agent but the shell (pi and the local models over the pi bridge)', () => {
  for (const n of ['claude', 'openrouter', 'codex', 'opencode', 'antigravity', 'hermes', 'pi', 'local']) assert.equal(h.headlessCapable(n), true, n);
  for (const n of ['shell', 'unknown']) assert.equal(h.headlessCapable(n), false, n);
});

test('the chat of a window: every agent but the shell and an unknown harness', () => {
  for (const n of ['claude', 'pi', 'codex', 'opencode', 'local']) assert.equal(h.hasChat(n), true, n);
  assert.equal(h.hasChat('shell'), false);
  assert.equal(h.hasChat('unknown'), false);
  assert.equal(h.hasChat(undefined), false);
});

test('the kind: by name, then by command; an unknown harness is custom, never Claude Code', () => {
  assert.equal(h.kindOf('codex'), 'codex');
  assert.equal(h.kindOf('claude_2'), 'claude');
  assert.equal(h.kindOf('local'), 'pi');
  assert.equal(h.kindOf('unknown'), 'custom');
});

test('the table is read at each call: a harness added later counts', () => {
  const t = { ...table };
  const g = createHarnesses(() => t);
  assert.equal(g.isClaude('late'), false);
  t.late = 'claude';
  assert.equal(g.isClaude('late'), true);
});

test('agyTerminalCommand: the conversation, the mode and the thinking level', async () => {
  const { agyTerminalCommand } = await import('./harness.js');
  const base = 'sh "$HOME/.config/mtty/agy.sh"';
  assert.equal(agyTerminalCommand(base), base);
  assert.equal(agyTerminalCommand(base, { mode: 'manual', effort: 'default' }), base);
  assert.equal(agyTerminalCommand(base, { resume: 'c6ef753a-d824', mode: 'acceptEdits', effort: 'low' }), `MTTY_AGY_TRUST=1 ${base} --conversation c6ef753a-d824 --mode accept-edits --effort low`);
  assert.equal(agyTerminalCommand(base, { mode: 'bypassPermissions' }), `${base} --dangerously-skip-permissions`);
  assert.throws(() => agyTerminalCommand(base, { resume: 'x; rm -rf /' }), /bad session id/);
});
