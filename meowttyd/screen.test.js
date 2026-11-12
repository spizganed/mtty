import { test } from 'node:test';
import assert from 'node:assert/strict';
import { applySgr, parseStyled, rowText } from './screen.js';

test('plain text', () => {
  assert.deepEqual(parseStyled('hello\nworld\n'), [[{ text: 'hello' }], [{ text: 'world' }]]);
});

test('runs with styles', () => {
  const rows = parseStyled('a\x1b[1;31mbold red\x1b[0m b');
  assert.deepEqual(rows[0], [{ text: 'a' }, { text: 'bold red', bold: true, fg: 1 }, { text: ' b' }]);
});

test('style carries to the next line', () => {
  const rows = parseStyled('\x1b[7mone\ntwo\x1b[0m');
  assert.deepEqual(rows[1], [{ text: 'two', inverse: true }]);
});

test('extended colors', () => {
  assert.deepEqual(applySgr({}, ['38', '5', '196']), { fg: 196 });
  assert.deepEqual(applySgr({}, ['48', '2', '1', '2', '3']), { bg: '#010203' });
  assert.deepEqual(applySgr({}, ['38:2::255:128:0']), { fg: '#ff8000' });
  assert.deepEqual(applySgr({}, ['38:2:10:20:30']), { fg: '#0a141e' });
  assert.deepEqual(applySgr({}, ['58:5:45', '4:3']), { underlineColor: 45, underline: 'curly' });
  assert.deepEqual(applySgr({}, ['93', '104']), { fg: 11, bg: 12 });
});

test('resets', () => {
  assert.deepEqual(applySgr({ bold: true, fg: 1, underline: 'single' }, ['22', '39', '24']), {});
  assert.deepEqual(applySgr({ bold: true }, []), {});
});

test('same style joins runs', () => {
  const rows = parseStyled('\x1b[1mab\x1b[1mcd\x1b[0m');
  assert.deepEqual(rows[0], [{ text: 'abcd', bold: true }]);
});

test('osc 8 link', () => {
  const rows = parseStyled('see \x1b]8;;https://x.dev\x1b\\docs\x1b]8;;\x1b\\ now');
  assert.deepEqual(rows[0], [{ text: 'see ' }, { text: 'docs', link: 'https://x.dev' }, { text: ' now' }]);
});

test('other escapes are skipped', () => {
  assert.equal(rowText(parseStyled('a\x1b[2Kb\x1b(Bc')[0]), 'abc');
});

test('a cursor forward is a gap of spaces (the PTY host writes gaps this way)', () => {
  assert.equal(rowText(parseStyled('a\x1b[7Cb\x1b[Cc')[0]), 'a       b c');
});
