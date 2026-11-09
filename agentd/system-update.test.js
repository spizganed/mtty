// Run: node --test agentd/system-update.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { labelsIn, stepCount, updateScript } from './system-update.js';

const installs = { opencodeInstall: 'oc-install', ompInstall: 'omp-install', npm: '/n/npm' };

test('the script updates the packages for every package manager and adds a step for each installed agent', () => {
  const { script, labels } = updateScript(['claude', 'codex'], installs);
  for (const pm of ['pacman -Syu', 'dnf -y upgrade', 'apk update', 'apt-get update', 'full-upgrade']) assert.ok(script.includes(pm), pm);
  assert.ok(script.includes('claude update'));
  assert.ok(script.includes('/n/npm install -g @openai/codex@latest'));
  assert.ok(!script.includes('oc-install') && !script.includes('omp-install'));
  assert.ok(labels.has('Updating Claude Code') && labels.has('Updating Codex'));
  assert.ok(!labels.has('Updating OpenCode'));
  assert.ok(script.includes('exit 1'), 'a failed step ends with exit 1');
});

test('stepCount: apt has two steps of packages, the others one', () => {
  const { labels } = updateScript(['claude'], installs); // 3 package labels + Claude = 4 distinct
  assert.equal(labels.size, 4);
  assert.equal(stepCount(labels, true), 3); // apt: 2 package steps + Claude
  assert.equal(stepCount(labels, false), 2); // one package step + Claude
});

test('labelsIn counts only the lines that are labels', () => {
  const { labels } = updateScript(['claude'], installs);
  assert.equal(labelsIn(labels, ['Updating Claude Code', 'Hit:1 http://x', '  Upgrading the packages  ']), 2);
});
