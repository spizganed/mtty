import test from 'node:test';
import assert from 'node:assert/strict';
import { projectIcon } from './projecticon.js';

test('projectIcon: the icon made for mtty wins, then the usual places; none gives null', () => {
  const files = new Set(['/p/logo.png', '/p/.mtty/icon.png', '/q/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png']);
  const exists = f => files.has(f);
  assert.equal(projectIcon('/p', exists), '/p/.mtty/icon.png');
  assert.equal(projectIcon('/q', exists), '/q/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png');
  assert.equal(projectIcon('/r', exists), null);
});
