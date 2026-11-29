import test from 'node:test';
import assert from 'node:assert/strict';
import { entryOf, parseUnit, serviceId, unitName, withEntry } from './mtty-systemctl.mjs';

const PG = `[Unit]
Description=PostgreSQL Cluster %i
[Service]
Type=forking
User=postgres
EnvironmentFile=-/etc/default/pg
Environment="PGDATA=/var/lib/pg/%i" LANG=C
ExecStartPre=-/usr/bin/pg_check %i
ExecStart=-/usr/bin/pg_ctlcluster --skip-systemctl-redirect %i start
PIDFile=/run/postgresql/%i.pid
RuntimeDirectory=postgresql
Restart=on-failure
`;

test('unitName and serviceId: templates and plain names', () => {
  assert.deepEqual(unitName('postgresql@18-main'), { name: 'postgresql@18-main.service', file: 'postgresql@.service', instance: '18-main' });
  assert.equal(unitName('nginx.service').file, 'nginx.service');
  assert.equal(serviceId('postgresql@18-main.service'), 'postgresql-18-main');
});

test('entryOf: a forking unit with a user, an env file, env words and a pre step', () => {
  const e = entryOf(parseUnit(PG), 'postgresql@18-main.service', '18-main');
  assert.equal(e.id, 'postgresql-18-main');
  assert.equal(e.label, 'PostgreSQL Cluster 18-main');
  assert.equal(e.restart, 'on-failure');
  assert.match(e.command, /^sh -c /);
  assert.match(e.command, /su -s \/bin\/sh -c/);
  assert.match(e.command, /set -a/);
  assert.match(e.command, /PGDATA=/);
  assert.match(e.command, /\/var\/lib\/pg\/18-main/);
  assert.match(e.command, /pg_check 18-main \|\| true/);
  assert.match(e.command, /tail --pid=/);
  assert.match(e.command, /\/run\/postgresql\/18-main\.pid/);
  assert.doesNotMatch(e.command, /ExecStart|%i/);
});

test('entryOf: a simple unit runs its command in the foreground; no ExecStart is null', () => {
  const e = entryOf(parseUnit('[Service]\nExecStart=/usr/bin/redis-server /etc/redis.conf\nWorkingDirectory=/var/lib/redis\nRestart=always\n'), 'redis.service');
  assert.equal(e.command, `sh -c 'exec /usr/bin/redis-server /etc/redis.conf'`);
  assert.equal(e.cwd, '/var/lib/redis');
  assert.equal(e.restart, true);
  assert.equal(entryOf(parseUnit('[Unit]\nDescription=x\n'), 'x.service'), null);
});

test('withEntry: adds a block once, then only changes autostart', () => {
  const e = { id: 'redis', label: 'Redis "x"', command: "sh -c 'exec r'", cwd: '/', restart: 'on-failure' };
  const a = withEntry('[service.web]\nlabel = "w"\ncommand = "w"\n', e, false);
  assert.match(a, /\n\n\[service\.redis\]\nlabel = "Redis \\"x\\""\n/);
  assert.match(a, /restart = "on-failure"/);
  assert.equal(withEntry(a, e, undefined), a);
  const b = withEntry(a, e, true);
  assert.match(b, /\[service\.redis\][^[]*autostart = true/);
  assert.match(b, /\[service\.web\]\nlabel = "w"/);
});
