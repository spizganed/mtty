import test from 'node:test';
import assert from 'node:assert/strict';
import { resolveNamed } from './openpath.js';

// A fake tree: path -> list of names (a folder) or true (a file).
const fsOf = tree => ({
  exists: p => p in tree,
  list: p => (Array.isArray(tree[p]) ? tree[p] : []),
  isDir: p => Array.isArray(tree[p]),
});

test('resolveNamed: a path as written, from the folder of the chat or ~', () => {
  const fs = fsOf({ '/p/app': ['a.kt'], '/p/app/a.kt': true, '/root/x': true });
  assert.equal(resolveNamed('app/a.kt', '/p', '/root', fs), '/p/app/a.kt');
  assert.equal(resolveNamed('~/x', '/p', '/root', fs), '/root/x');
});

test('resolveNamed: a phone storage path goes to /sdcard (user bug: the APK path of a reply)', () => {
  const fs = fsOf({ '/sdcard/Download/meowTTY/m.apk': true });
  assert.equal(resolveNamed('Download/meowTTY/m.apk', '/p', '/root', fs), '/sdcard/Download/meowTTY/m.apk');
});

test('resolveNamed: a bare name is found under the folder, nearest first, never in node_modules (user bug: INSTALL-LINUX.md)', () => {
  const fs = fsOf({
    '/p': ['docs', 'node_modules', 'z'], '/p/docs': ['INSTALL-LINUX.md'], '/p/docs/INSTALL-LINUX.md': true,
    '/p/node_modules': ['README.md'], '/p/z': ['deep'], '/p/z/deep': ['README.md'], '/p/z/deep/README.md': true,
    '/p/node_modules/README.md': true,
  });
  assert.equal(resolveNamed('INSTALL-LINUX.md', '/p', '/root', fs), '/p/docs/INSTALL-LINUX.md');
  assert.equal(resolveNamed('README.md', '/p', '/root', fs), '/p/z/deep/README.md');
  assert.equal(resolveNamed('nope.md', '/p', '/root', fs), null);
  assert.equal(resolveNamed('a/nope.md', '/p', '/root', fs), null);
});
