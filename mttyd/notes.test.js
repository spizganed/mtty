import test from 'node:test';
import assert from 'node:assert/strict';
import { envNotes, withBlock } from './notes.js';

const base = { distro: 'Ubuntu 26.04 LTS', tools: new Set(['git', 'node', 'adb']), androidBuilds: false };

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
  assert.match(without, /mtty-module install agentadb/);
  const withPp = envNotes({ ...base, tools: new Set([...base.tools, 'pp', 'tailscale']), androidBuilds: true }, 'claude');
  assert.match(withPp, /pp texts/);
  assert.match(withPp, /Tailscale/);
  assert.match(withPp, /Android builds are set up/);
  assert.doesNotMatch(withPp, /install agentadb/);
  assert.ok(without.length < withPp.length);
});

test('the marked block keeps the text of the user', () => {
  const once = withBlock('You are Hermes.', 'notes 1');
  assert.match(once, /^You are Hermes\.\n\n<!-- mtty: start/);
  const twice = withBlock(once + '\nMore of mine.', 'notes 2');
  assert.match(twice, /You are Hermes\./);
  assert.match(twice, /More of mine\./);
  assert.match(twice, /notes 2/);
  assert.doesNotMatch(twice, /notes 1/);
  assert.equal(withBlock(twice, 'notes 2'), twice);
  assert.equal(withBlock('', 'x').startsWith('<!-- mtty: start'), true);
});

test('the notes point to mtty-help, and every topic has a summary line', async () => {
  assert.match(envNotes(base, 'pi'), /run "mtty-help"/);
  const { readdirSync, readFileSync } = await import('node:fs');
  const dir = new URL('./help/', import.meta.url);
  const files = readdirSync(dir).filter(f => f.endsWith('.md'));
  assert.ok(files.length >= 5);
  for (const f of files) assert.match(readFileSync(new URL(f, dir), 'utf8').split('\n')[0], new RegExp(`^# ${f.slice(0, -3)}: \\S`));
});

test('Antigravity learns that Stop ends its tasks and how to start a detached job', () => {
  assert.match(envNotes(base, 'antigravity'), /setsid nohup/);
  assert.doesNotMatch(envNotes(base, 'claude'), /setsid nohup/);
});
