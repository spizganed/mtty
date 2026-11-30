// Run: node --test mttyd/skills.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, expandSlash, frontMatter, isSkillFile, listSkills, personalHints, personalSkills, setCommandOnly, skillPrompt, withCommandOnly } from './skills.mjs';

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

const md = (name, extra = '') => `---\nname: ${name}\ndescription: Does ${name}.\n${extra}---\n\n# ${name}\n`;

test('skills page: front matter fields, quotes, and no front matter', () => {
  assert.deepEqual(frontMatter('---\nname: "a b"\ndescription: x: y\n---\nbody').fields, { name: 'a b', description: 'x: y' });
  assert.equal(frontMatter('# no front matter'), null);
});

test('skills page: only by /name is set, set again, removed', () => {
  const on = withCommandOnly(md('a'), true);
  assert.match(on, /disable-model-invocation: true\n---/);
  assert.equal(withCommandOnly(on, true), on, 'once only');
  assert.equal(withCommandOnly(on, false), md('a'));
  assert.equal(withCommandOnly('# x', true), null);
});

test('skills page: the skills of an agent, also in category folders; the switch writes only skill files', () => {
  const h = mkdtempSync(join(tmpdir(), 'skills-page-'));
  for (const n of ['b', 'a', 'empty']) mkdirSync(join(h, '.claude/skills', n), { recursive: true });
  writeFileSync(join(h, '.claude/skills/b/SKILL.md'), md('b', 'disable-model-invocation: true\n'));
  writeFileSync(join(h, '.claude/skills/a/SKILL.md'), md('a'));
  mkdirSync(join(h, '.hermes/skills/apple/notes'), { recursive: true });
  writeFileSync(join(h, '.hermes/skills/apple/notes/SKILL.md'), md('notes'));
  assert.deepEqual(listSkills(h, 'claude_b').map(s => [s.name, s.commandOnly]), [['a', false], ['b', true]]);
  assert.deepEqual(listSkills(h, 'hermes').map(s => [s.name, s.group]), [['notes', 'apple']]);
  assert.deepEqual(listSkills(h, 'grok'), []);
  const file = join(h, '.claude/skills/a/SKILL.md');
  assert.equal(isSkillFile(h, file), true);
  assert.equal(isSkillFile(h, join(h, '.claude/settings.json')), false);
  assert.equal(isSkillFile(h, join(h, '.claude/skills/../x/SKILL.md')), false);
  setCommandOnly(file, true);
  assert.match(readFileSync(file, 'utf8'), /disable-model-invocation: true/);
});
