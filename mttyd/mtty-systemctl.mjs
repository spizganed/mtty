#!/usr/bin/env node
// systemctl and journalctl for a Linux system with no systemd. A package (PostgreSQL, nginx, Redis) brings a unit file and
// tells the user to run `systemctl enable --now <unit>`; here PID 1 is no systemd, so the real systemctl only says "System
// has not been booted with systemd". This one reads the unit file and runs it as an mtty service: `start` adds the entry to
// ~/.config/mtty/services.toml (the app starts it), `enable` sets autostart, `journalctl -u` shows its log.
// It is installed as /usr/local/bin/systemctl and /usr/local/bin/journalctl, before the real ones in PATH.
import { existsSync, readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, dirname, join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const HOME = homedir();
export const SERVICES = join(HOME, '.config', 'mtty', 'services.toml');
const UNIT_DIRS = ['/etc/systemd/system', '/run/systemd/system', '/usr/local/lib/systemd/system', '/lib/systemd/system', '/usr/lib/systemd/system', join(HOME, '.config/systemd/user'), '/etc/systemd/user', '/usr/lib/systemd/user'];

/** A unit file as { Section: { Key: [values] } }. Continuation lines (a \ at the end) join. */
export function parseUnit(text) {
  const out = {};
  let sec = null;
  for (const raw of text.replace(/\\\n/g, ' ').split('\n')) {
    const line = raw.trim();
    if (!line || line.startsWith('#') || line.startsWith(';')) continue;
    const s = line.match(/^\[(.+)\]$/);
    if (s) { sec = out[s[1]] ??= {}; continue; }
    const kv = line.match(/^([\w-]+)\s*=\s*(.*)$/);
    if (kv && sec) (sec[kv[1]] ??= []).push(kv[2]);
  }
  return out;
}

/** The words of an Environment= line: A=b "C=d e" → ['A=b', 'C=d e']. */
const envWords = v => [...v.matchAll(/"([^"]*)"|'([^']*)'|(\S+)/g)].map(m => m[1] ?? m[2] ?? m[3]);
const quote = s => `'${String(s).replace(/'/g, `'\\''`)}'`;

/** The unit name with .service, and its file name (a template for name@instance). */
export function unitName(arg) {
  const name = /\.(service|socket|timer|target|mount|path)$/.test(arg) ? arg : `${arg}.service`;
  const m = name.match(/^([^@]+)@([^.]*)\.(\w+)$/);
  return { name, file: m ? `${m[1]}@.${m[3]}` : name, instance: m ? m[2] : '' };
}

/** The id of the mtty service of a unit: postgresql@18-main.service → postgresql-18-main. */
export const serviceId = name => name.replace(/\.service$/, '').replace(/[^A-Za-z0-9_-]+/g, '-').replace(/^-+|-+$/g, '');

/**
 * The service entry for a unit: { id, label, command, cwd, restart }. The command runs the ExecStartPre lines, then the
 * ExecStart line in the foreground (a forking daemon: the command waits while the process of its PIDFile runs). It loads the
 * EnvironmentFile and Environment lines, and runs as User= when that is not root. Null when the unit has no ExecStart.
 */
export function entryOf(unit, name, instance = '') {
  const svc = unit.Service || {};
  const spec = s => s.replace(/%%/g, '\0').replace(/%[iI]/g, instance).replace(/%n/g, name).replace(/%N/g, name.replace(/\.service$/, ''))
    .replace(/%p/g, name.split('@')[0].replace(/\.service$/, '')).replace(/%h/g, HOME).replace(/%t/g, '/run').replace(/\0/g, '%');
  const exec = v => spec(v).replace(/^[-@:+!]+/, '');
  const start = (svc.ExecStart || []).filter(Boolean);
  if (!start.length) return null;
  const type = (svc.Type || ['simple']).at(-1);
  const parts = [];
  for (const f of svc.EnvironmentFile || []) {
    const opt = f.startsWith('-'), path = spec(f.replace(/^-/, ''));
    parts.push(opt ? `[ -f ${quote(path)} ] && . ${quote(path)}` : `. ${quote(path)}`);
  }
  const env = (svc.Environment || []).flatMap(v => envWords(spec(v))).filter(w => /^[A-Za-z_]\w*=/.test(w));
  if (env.length) parts.push(`export ${env.map(w => { const i = w.indexOf('='); return `${w.slice(0, i)}=${quote(w.slice(i + 1))}`; }).join(' ')}`);
  for (const d of svc.RuntimeDirectory || []) for (const x of d.split(/\s+/)) parts.push(`mkdir -p ${quote(`/run/${x}`)}`);
  for (const p of svc.ExecStartPre || []) parts.push(p.startsWith('-') ? `${exec(p)} || true` : exec(p));
  const pidFile = svc.PIDFile?.at(-1);
  if (type === 'forking' && pidFile) parts.push(`${exec(start.at(-1))} && sleep 1 && exec tail --pid="$(cat ${quote(spec(pidFile))})" -f /dev/null`);
  else if (type === 'oneshot') parts.push(...start.map(exec));
  else parts.push(`exec ${exec(start.at(-1))}`);
  if (svc.EnvironmentFile?.length) parts.unshift('set -a');
  let command = parts.join('; ');
  const user = svc.User?.at(-1);
  if (user && user !== 'root' && user !== '0') command = `su -s /bin/sh -c ${quote(command)} ${quote(user)}`;
  const r = (svc.Restart || ['no']).at(-1);
  const restart = type === 'oneshot' ? false : r === 'always' ? true : r === 'no' ? false : 'on-failure';
  return {
    id: serviceId(name), label: spec(unit.Unit?.Description?.at(-1) || name).slice(0, 80),
    command: `sh -c ${quote(command)}`, cwd: spec(svc.WorkingDirectory?.at(-1)?.replace(/^-/, '') || '/'), restart,
  };
}

const tomlStr = s => `"${String(s).replace(/\\/g, '\\\\').replace(/"/g, '\\"')}"`;

/** services.toml with the entry [e] added, or with autostart set when it is there. */
export function withEntry(toml, e, autostart) {
  const head = `[service.${e.id}]`;
  const at = toml.indexOf(head);
  if (at >= 0) {
    if (autostart == null) return toml;
    const end = toml.indexOf('\n[', at + 1), block = toml.slice(at, end < 0 ? undefined : end);
    const nb = /^autostart\s*=.*$/m.test(block) ? block.replace(/^autostart\s*=.*$/m, `autostart = ${autostart}`) : block.replace(head, `${head}\nautostart = ${autostart}`);
    return toml.slice(0, at) + nb + (end < 0 ? '' : toml.slice(end));
  }
  const lines = [head, `label = ${tomlStr(e.label)}`, `command = ${tomlStr(e.command)}`, `cwd = ${tomlStr(e.cwd)}`,
    `autostart = ${!!autostart}`, `restart = ${typeof e.restart === 'string' ? tomlStr(e.restart) : e.restart}`];
  return `${toml.replace(/\n*$/, toml.trim() ? '\n\n' : '')}${lines.join('\n')}\n`;
}

function findUnit(file) {
  for (const d of UNIT_DIRS) if (existsSync(join(d, file))) return join(d, file);
  return null;
}

const here = dirname(fileURLToPath(import.meta.url));
const svc = (...a) => spawnSync('node', [join(here, 'mtty-svc.mjs'), ...a], { stdio: 'inherit' }).status ?? 1;
const svcOut = (...a) => spawnSync('node', [join(here, 'mtty-svc.mjs'), ...a], { encoding: 'utf8' });
const known = id => { try { return readFileSync(SERVICES, 'utf8').includes(`[service.${id}]`); } catch { return false; } };

/** Makes sure a unit has its service entry. Returns the id, or null with a message when the unit is not found. */
function ensure(arg, autostart) {
  const { name, file, instance } = unitName(arg);
  const id = serviceId(name);
  if (known(id) && autostart == null) return id;
  if (!name.endsWith('.service')) { console.error(`${name}: only .service units run here (no systemd)`); return null; }
  const path = findUnit(file);
  if (!path) { if (known(id)) return id; console.error(`Unit ${name} not found.`); return null; }
  const e = entryOf(parseUnit(readFileSync(path, 'utf8')), name, instance);
  if (!e) { console.error(`${name} has no ExecStart.`); return null; }
  mkdirSync(dirname(SERVICES), { recursive: true });
  let toml = '';
  try { toml = readFileSync(SERVICES, 'utf8'); } catch {}
  writeFileSync(SERVICES, withEntry(toml, e, autostart));
  // The app reads the file when it changes: wait until it knows the new service (5 s at most), so a start that follows finds it.
  if (!toml.includes(`[service.${id}]`)) for (let i = 0; i < 20 && svcOut('status', id).status !== 0; i++) spawnSync('sleep', ['0.25']);
  return id;
}

function systemctl(argv) {
  const flags = new Set(argv.filter(a => a.startsWith('-')));
  if (flags.has('--version')) return spawnSync('/usr/bin/systemctl', ['--version'], { stdio: 'inherit' }).status ?? 1;
  const [verb, ...units] = argv.filter(a => !a.startsWith('-'));
  const now = flags.has('--now');
  const quiet = flags.has('-q') || flags.has('--quiet');
  let code = 0;
  const each = f => { for (const u of units) { const r = f(u); if (r) code = r; } return code; };
  switch (verb) {
    case 'start': case 'restart': case 'reload': case 'try-restart': case 'reload-or-restart':
      return each(u => { const id = ensure(u); return id ? svc(verb === 'start' ? 'start' : 'restart', id) : 5; });
    case 'stop': return each(u => (known(serviceId(unitName(u).name)) ? svc('stop', serviceId(unitName(u).name)) : 0));
    case 'enable': return each(u => { const id = ensure(u, true); if (!id) return 1; if (!quiet) console.log(`${u}: autostart on in mtty Services`); return now ? svc('start', id) : 0; });
    case 'disable': return each(u => { const id = serviceId(unitName(u).name); if (known(id)) ensure(u, false); return now && known(id) ? svc('stop', id) : 0; });
    case 'status': case 'is-active': case 'is-failed': return each(u => {
      const id = serviceId(unitName(u).name);
      const st = known(id) ? JSON.parse(svcOut('status', id, '--json').stdout || '{}').state : null;
      const active = st === 'running';
      if (verb === 'status') {
        console.log(`● ${unitName(u).name} - mtty service ${id}\n     Active: ${st ? (active ? 'active (running)' : `inactive (${st})`) : 'inactive (not added)'}`);
        if (known(id)) svc('logs', id, '10');
        return active ? 0 : 3;
      }
      if (!quiet) console.log(verb === 'is-failed' ? (st === 'crashed' || st === 'failed' ? 'failed' : 'active') : active ? 'active' : 'inactive');
      return verb === 'is-failed' ? (st === 'crashed' || st === 'failed' ? 0 : 1) : active ? 0 : 3;
    });
    case 'is-enabled': return each(u => {
      let on = false;
      try { const t = readFileSync(SERVICES, 'utf8'), h = t.indexOf(`[service.${serviceId(unitName(u).name)}]`); on = h >= 0 && /^autostart\s*=\s*true/m.test(t.slice(h).split('\n[')[0]); } catch {}
      if (!quiet) console.log(on ? 'enabled' : 'disabled');
      return on ? 0 : 1;
    });
    case 'list-units': case 'list-unit-files': return svc('list');
    case 'cat': return each(u => { const p = findUnit(unitName(u).file); if (!p) return 1; console.log(`# ${p}\n${readFileSync(p, 'utf8')}`); return 0; });
    case 'daemon-reload': case 'daemon-reexec': case 'reset-failed': case 'mask': case 'unmask': case 'preset': return 0;
    case 'is-system-running': console.log('offline'); return 1;
    default:
      console.error('This Linux system has no systemd. mtty runs units as services: systemctl start|stop|restart|enable|disable|status|is-active|is-enabled|cat <unit>, and journalctl -u <unit>.');
      return 1;
  }
}

function journalctl(argv) {
  let unit = null, lines = 200, follow = false;
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '-u' || a === '--unit') unit = argv[++i];
    else if (a.startsWith('--unit=')) unit = a.slice(7);
    else if (a === '-n' || a === '--lines') lines = Number(argv[++i]) || 200;
    else if (a.startsWith('--lines=')) lines = Number(a.slice(8)) || 200;
    else if (a === '-f' || a === '--follow') follow = true;
  }
  if (!unit) { console.error('No journal here: journalctl -u <unit> shows the log of an mtty service.'); return 1; }
  const id = serviceId(unitName(unit).name);
  if (follow) return spawnSync('tail', ['-n', String(lines), '-F', join(HOME, '.config', 'mtty', 'logs', `${id}.log`)], { stdio: 'inherit' }).status ?? 1;
  return svc('logs', id, String(lines));
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  const as = process.env.MTTY_SYSTEMCTL_AS || basename(process.argv[1]);
  process.exit((as === 'journalctl' ? journalctl : systemctl)(process.argv.slice(2)));
}
