// Runs the mttyd tests with TMPDIR set to a folder of this run, and removes that folder at the end: the tests make many temp
// folders, and /tmp of the Linux system of mtty is never emptied by a boot. Use: node run-tests.mjs [test files], or npm test.
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const tmp = mkdtempSync(join(tmpdir(), 'mttyd-tests-'));
const files = process.argv.slice(2).length ? process.argv.slice(2) : readdirSync(here).filter(f => f.endsWith('.test.js')).map(f => join(here, f));
const r = spawnSync(process.execPath, ['--test', ...files], { stdio: 'inherit', env: { ...process.env, TMPDIR: tmp } });
rmSync(tmp, { recursive: true, force: true });
process.exit(r.status ?? 1);
