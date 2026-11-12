import test from 'node:test';
import assert from 'node:assert/strict';
import { envNotes, withBlock } from './notes.js';

const base = { distro: 'Ubuntu 26.04 LTS', engine: 'fastroot', tools: new Set(['git', 'node', 'adb']), androidBuilds: false };

test('the notes name the real system and tools', () => {
  const t = envNotes(base, 'claude', true);
  assert.match(t, /the Ubuntu 26\.04 LTS userland under fastroot/);
  assert.match(t, /Installed: git, node, adb\. Not installed: gcc, make\./);
  assert.match(t, /no terminal/);
  assert.doesNotMatch(t, /Debian 13/);
});

test('each agent gets its own web tools', () => {
  assert.match(envNotes(base, 'claude'), /WebSearch and WebFetch/);
  assert.match(envNotes(base, 'pi'), /web_search and web_fetch/);
  assert.doesNotMatch(envNotes(base, 'codex'), /WebSearch|web_search/);
});

test('a module block shows only when the module is installed', () => {
  const without = envNotes(base, 'claude');
  assert.doesNotMatch(without, /pp texts/);
  assert.match(without, /meowtty-module install whiskeradb/);
  const withPp = envNotes({ ...base, tools: new Set([...base.tools, 'pp', 'tailscale']), androidBuilds: true }, 'claude');
  assert.match(withPp, /pp texts/);
  assert.match(withPp, /Tailscale/);
  assert.match(withPp, /Android builds are set up/);
  assert.doesNotMatch(withPp, /install whiskeradb/);
  assert.ok(without.length < withPp.length);
});

test('the marked block keeps the text of the user', () => {
  const once = withBlock('You are Hermes.', 'notes 1');
  assert.match(once, /^You are Hermes\.\n\n<!-- meowtty: start/);
  const twice = withBlock(once + '\nMore of mine.', 'notes 2');
  assert.match(twice, /You are Hermes\./);
  assert.match(twice, /More of mine\./);
  assert.match(twice, /notes 2/);
  assert.doesNotMatch(twice, /notes 1/);
  assert.equal(withBlock(twice, 'notes 2'), twice);
  assert.equal(withBlock('', 'x').startsWith('<!-- meowtty: start'), true);
});
