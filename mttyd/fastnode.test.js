import test from 'node:test';
import assert from 'node:assert/strict';
import { needsFastNode, newestOf, shaOf } from './fastnode.js';

test('needsFastNode: only a node with no startup snapshot, on arm64 or x64', () => {
  assert.equal(needsFastNode({ node_use_node_snapshot: false }, 'arm64'), true);
  assert.equal(needsFastNode({ node_use_node_snapshot: true }, 'arm64'), false);
  assert.equal(needsFastNode({ node_use_node_snapshot: false }, 'riscv64'), false);
});

test('newestOf: the first (newest) release of the major', () => {
  assert.equal(newestOf([{ version: 'v24.1.0' }, { version: 'v22.23.5' }, { version: 'v22.23.4' }], '22'), 'v22.23.5');
  assert.equal(newestOf([{ version: 'v24.1.0' }], '22'), null);
});

test('shaOf: the sum of one file', () => {
  const sums = 'aaa  node-v22.1.0-linux-x64.tar.xz\nbbb  node-v22.1.0-linux-arm64.tar.xz\n';
  assert.equal(shaOf(sums, 'node-v22.1.0-linux-arm64.tar.xz'), 'bbb');
  assert.equal(shaOf(sums, 'node-v22.1.0-darwin-arm64.tar.gz'), null);
});
