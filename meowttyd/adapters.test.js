// Run: node --test meowttyd/adapters.test.js
// The adapters live in server.js, which starts a server when it is imported: read the table from the source and check its shape.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const src = readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'server.js'), 'utf8');
const table = src.slice(src.indexOf('const ADAPTERS = {'), src.indexOf('/** The adapter of a harness'));

test('every known agent has a command, a model list and slash hints', () => {
  for (const name of ['shell', 'opencode', 'codex', 'openrouter', 'pi', 'local', 'custom']) {
    const m = table.match(new RegExp(`\\n  ${name}[:\\s]`));
    assert.ok(m || (name === 'pi' && table.includes('pi: piAdapter')), `ADAPTERS has ${name}`);
  }
  const body = table.replace(/\s+/g, ' ');
  for (const part of ['command', 'models', 'slash']) {
    const n = (body.match(new RegExp(`\\b${part}\\b`, 'g')) || []).length;
    assert.ok(n >= 6, `${part} appears for each adapter (${n})`);
  }
});

test('call sites go through adapterOf, not harness-name chains', () => {
  assert.match(src, /const harnessCommand = \(harness, opts = \{\}\) => adapterOf\(harness\)\.command\(harness, opts\)/);
  assert.match(src, /async function modelList\(harness\) \{\s+return adapterOf\(harness\)\.models\(harness\);/);
  assert.match(src, /const commands = \(cwd, harness, headless = false, fromAgent = null\) => adapterOf\(harness\)\.slash/);
});
