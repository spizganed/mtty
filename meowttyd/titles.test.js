import test from 'node:test';
import assert from 'node:assert/strict';
import { needsTitle, parseTitle, titlePrompt } from './titles.js';

test('needsTitle: only a first message longer than 6 words', () => {
  assert.equal(needsTitle('Fix the build'), false);
  assert.equal(needsTitle('please look at why the gradle build fails on this phone today'), true);
  assert.equal(needsTitle(null), false);
});

test('titlePrompt: holds the message, cut to 2000 characters', () => {
  const p = titlePrompt('x'.repeat(3000));
  assert.ok(p.includes('<message>') && p.length < 2400);
});

test('parseTitle: the first line, with no quotes, period or label; errors and long answers give null', () => {
  assert.equal(parseTitle(JSON.stringify({ result: '"Fix Gradle Build on ARM."' })), 'Fix Gradle Build on ARM');
  assert.equal(parseTitle(JSON.stringify({ result: 'Title: Phone Storage Access\n' })), 'Phone Storage Access');
  assert.equal(parseTitle(JSON.stringify({ is_error: true, result: 'x' })), null);
  assert.equal(parseTitle(JSON.stringify({ result: 'word '.repeat(20) })), null);
  assert.equal(parseTitle('not json'), null);
});
