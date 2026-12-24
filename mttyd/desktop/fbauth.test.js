import { test } from 'node:test'
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

// The login of the desktop helper (fbauth.py) has Python tests: run them here.
const dir = dirname(fileURLToPath(import.meta.url))
const have = spawnSync('python3', ['--version']).status === 0

test('fbauth.py: the helper takes only a client with the secret', { skip: !have && 'python3 is missing' }, () => {
  const r = spawnSync('python3', ['-I', join(dir, 'test_fbauth.py')], { encoding: 'utf8' })
  assert.equal(r.status, 0, r.stderr)
})

test('fb.py: signs that no key has', { skip: !have && 'python3 is missing' }, () => {
  const r = spawnSync('python3', ['-I', join(dir, 'test_fb.py')], { encoding: 'utf8' })
  assert.equal(r.status, 0, r.stderr)
})
