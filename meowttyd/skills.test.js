// Run: node --test meowttyd/skills.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, expandSlash, personalHints, personalSkills, skillPrompt } from './skills.mjs';

const home = mkdtempSync(join(tmpdir(), 'skills-'));
mkdirSync(join(home, '.claude', 'skills', 'session-end'), { recursive: true });
writeFileSync(join(home, '.claude', 'skills', 'session-end', 'SKILL.md'), '---\nname: session-end\ndescription: Close a work session\n---\nUpdate the handoff.\n');
mkdirSync(join(home, '.claude', 'commands'), { recursive: true });
writeFileSync(join(home, '.claude', 'commands', 'greet.md'), '---\ndescription: Greet\n---\nSay hello to $ARGUMENTS.\n');
const skills = personalSkills(null, {}, home);

test('skills: the skills and the commands of Claude Code are found with their kind', () => {
  assert.deepEqual([...skills.keys()].sort(), ['greet', 'session-end']);
  assert.equal(skills.get('session-end').kind, 'skill');
  assert.equal(skills.get('greet').kind, 'command');
  assert.equal(describe(skills.get('session-end').file), 'Close a work session');
  assert.deepEqual(personalHints(skills, new Set(['greet'])), [{ name: 'session-end', description: 'Close a work session' }]);
});

test('skills: a slash name becomes the text of the skill or the command', () => {
  const s = expandSlash('/session-end now', skills);
  assert.match(s, /Follow the skill "session-end"/);
  assert.match(s, /Arguments: now/);
  assert.match(s, /Update the handoff\./);
  assert.doesNotMatch(s, /description:/);
  assert.equal(expandSlash('/greet Bob', skills), 'Say hello to Bob.');
  assert.equal(skillPrompt('x', { kind: 'command', file: '/a' }, 'Do it', 'now'), 'Do it\n\nnow');
});

test('skills: a name that the agent has itself, an unknown name and plain text are not expanded', () => {
  assert.equal(expandSlash('/session-end', skills, new Set(['session-end'])), null);
  assert.equal(expandSlash('/nope', skills), null);
  assert.equal(expandSlash('session-end', skills), null);
});
