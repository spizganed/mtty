import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { parseHits, searchFiles } from './grepfiles.js';

test('parseHits reads path:line:text and keeps colons in the text', () => {
  const hits = parseHits('./a/b.kt:12:val x = "a:b"\n/r/c.md:3:hello\nnoise\n', '/r');
  assert.deepEqual(hits, [{ file: 'a/b.kt', line: 12, text: 'val x = "a:b"' }, { file: 'c.md', line: 3, text: 'hello' }]);
});

test('searchFiles finds plain text in any case and skips .git and node_modules', async () => {
  const d = mkdtempSync(join(tmpdir(), 'mtty-grep-'));
  mkdirSync(join(d, 'src')); mkdirSync(join(d, 'node_modules')); mkdirSync(join(d, '.git'));
  writeFileSync(join(d, 'src', 'Main.kt'), 'fun main() {\n  println("Hello (world)")\n}\n');
  writeFileSync(join(d, 'node_modules', 'x.js'), 'hello (world)\n');
  writeFileSync(join(d, '.git', 'y'), 'hello (world)\n');
  const r = await searchFiles(d, 'hello (world)');
  assert.deepEqual(r.hits, [{ file: 'src/Main.kt', line: 2, text: '  println("Hello (world)")' }]);
  assert.equal((await searchFiles(d, 'hello (world)', true)).hits.length, 0);
  await assert.rejects(searchFiles(d, 'x'), /2 to 200/);
  // Hidden files count, as in the grep fallback.
  writeFileSync(join(d, '.env'), 'hello (world)\n');
  assert.ok((await searchFiles(d, 'hello (world)')).hits.some(h => h.file === '.env'));
});
