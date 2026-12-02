// Run: node --test mttyd/adapters.test.js
// The adapters live in server.js, which starts a server when it is imported: read the table from the source and check its shape.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { ACP_AGENTS } from './agents.js';

const src = readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'server.js'), 'utf8');
const table = src.slice(src.indexOf('const ADAPTERS = {'), src.indexOf('/** The adapter of a harness'));

test('every known agent has a command, a model list and slash hints', () => {
  for (const name of ['shell', 'openrouter', 'pi', 'custom']) {
    const m = table.match(new RegExp(`\\n  ${name}[:\\s]`));
    assert.ok(m || (name === 'pi' && table.includes('pi: piAdapter')), `ADAPTERS has ${name}`);
  }
  // Every ACP agent has the adapter of its row (acpAdapter), which has the three parts.
  for (const kind of Object.keys(ACP_AGENTS)) assert.match(table, new RegExp(`\\n  ${kind}: acpAdapter\\('${kind}'`), `ADAPTERS has ${kind}`);
  const acp = src.slice(src.indexOf('function acpAdapter('), src.indexOf('const ADAPTERS = {'));
  for (const part of ['command', 'models', 'slash']) assert.match(acp, new RegExp(`\\b${part}:`), `acpAdapter has ${part}`);
  const body = table.replace(/\s+/g, ' ');
  for (const part of ['command', 'models', 'slash']) {
    const n = (body.match(new RegExp(`\\b${part}\\b`, 'g')) || []).length;
    assert.ok(n >= 3, `${part} appears for each other adapter (${n})`);
  }
});

test('call sites go through adapterOf, not harness-name chains', () => {
  assert.match(src, /const harnessCommand = \(harness, opts = \{\}\) => adapterOf\(harness\)\.command\(harness, opts\)/);
  assert.match(src, /async function modelList\(harness\) \{\s+return adapterOf\(harness\)\.models\(harness\);/);
  assert.match(src, /const commands = \(cwd, harness, headless = false, fromAgent = null\) => adapterOf\(harness\)\.slash/);
});
