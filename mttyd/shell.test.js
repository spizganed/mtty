import { test } from 'node:test'
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

// The shell scripts that run in the Linux system of the app. Each test has a folder of its own.
const dir = dirname(fileURLToPath(import.meta.url))
const fish = spawnSync('fish', ['--version']).status === 0
const temp = (t) => {
  const d = mkdtempSync(join(tmpdir(), 'mtty-sh-'))
  t.after(() => rmSync(d, { recursive: true, force: true }))
  return d
}
const stub = (bin, name, body) => {
  mkdirSync(bin, { recursive: true })
  writeFileSync(join(bin, name), `#!/bin/sh\n${body}\n`)
  chmodSync(join(bin, name), 0o755)
}
const run = (cmd, args, env) => spawnSync(cmd, args, { encoding: 'utf8', env: { PATH: process.env.PATH, ...env } })

// Every control character a command line can have.
const typed = 'a"b\\c' + Array.from({ length: 31 }, (_, i) => String.fromCharCode(i + 1)).join('') + '\x7f é end'

test('bash: a command with control characters is valid JSON in the log', (t) => {
  const r = run('bash', ['--norc', '-c', 'source "$1"; __mt_json "$2"; printf %s "$__mt_j"', '-', join(dir, 'shell/integration.bash'), typed], { HOME: temp(t), LANG: 'C.UTF-8' })
  assert.equal(JSON.parse(r.stdout), typed, r.stderr)
})

test('fish: the same, with one `date` for each command', { skip: !fish && 'fish is missing' }, (t) => {
  const d = temp(t), status = join(d, 'st')
  stub(join(d, 'bin'), 'date', `echo . >> "${d}/dates"; echo 1000`)
  const script = 'set -g mtty_theme 0; source $argv[1]; emit fish_preexec "$TYPED"; set -g CMD_DURATION 2500; emit fish_postexec x'
  const r = run('fish', ['--no-config', '-c', script, join(dir, 'shell/integration.fish')], { HOME: d, PATH: `${d}/bin:${process.env.PATH}`, MTTY_STATUS: status, TYPED: typed })
  const lines = readFileSync(`${status}.cmds`, 'utf8').trim().split('\n').map(JSON.parse)
  assert.equal(lines[0].cmd, typed, r.stderr)
  assert.deepEqual([lines[0].time, lines[1].time], [1000, 1002])
  assert.equal(readFileSync(`${d}/dates`, 'utf8'), '.\n')
})

test('mtty-as-user: another user name takes no sudo rule away', (t) => {
  const d = temp(t), bin = join(d, 'bin'), script = join(d, 'as-user.sh'), rules = join(d, 'sudoers.d/mtty-user')
  writeFileSync(script, readFileSync(join(dir, 'mtty-as-user.sh'), 'utf8').replaceAll('/etc/sudoers.d', join(d, 'sudoers.d')))
  stub(bin, 'id', 'echo 0')
  for (const name of ['useradd', 'runuser', 'sudo', 'chmod']) stub(bin, name, 'true')
  const as = (user) => assert.equal(run('sh', [script, 'true'], { PATH: `${bin}:${process.env.PATH}`, MTTY_USER: user }).status, 0)
  for (const users of [['user', 'alice', 'user', 'alice'], ['alice', 'user']]) {
    rmSync(join(d, 'sudoers.d'), { recursive: true, force: true })
    users.forEach(as)
    const have = readFileSync(rules, 'utf8').trim().split('\n').sort()
    assert.deepEqual(have, ['Defaults !use_pty', 'alice ALL=(ALL) NOPASSWD:ALL', 'user ALL=(ALL) NOPASSWD:ALL'])
  }
})

test('sound.sh: a write that fails leaves services.toml as it was', (t) => {
  const d = temp(t), bin = join(d, 'bin'), file = join(d, '.config/mtty/services.toml')
  stub(bin, 'apt-get', 'true')
  mkdirSync(dirname(file), { recursive: true })
  const keep = `[service.web]\ncommand = "x"\n${'# a line of the user\n'.repeat(150)}`
  const before = `${keep}[service.sound]\ncommand = "pulseaudio"\n`
  writeFileSync(file, before, { mode: 0o600 })
  const env = { HOME: d, PATH: `${bin}:${process.env.PATH}` }
  // The file size limit stops the write in the middle, as a full disk does.
  run('sh', ['-c', 'ulimit -f 1; exec sh "$1"', '-', join(dir, 'modules/sound.sh')], env)
  assert.equal(readFileSync(file, 'utf8'), before)
  run('sh', [join(dir, 'modules/sound.sh')], env)
  assert.equal(readFileSync(file, 'utf8'), keep)
  assert.equal(statSync(file).mode & 0o777, 0o600)
  assert.equal(existsSync(`${file}.new`), false)
})
