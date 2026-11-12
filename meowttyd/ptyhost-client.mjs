// The meowttyd side of the PTY host (ptyhost.mjs): start it when it does not run, then talk to it. docs/PTYHOST.md.
import { spawn } from 'node:child_process';
import { connect as netConnect } from 'node:net';
import { fileURLToPath } from 'node:url';
import { json, data, reader, parseData, VERSION } from './ptyhost.mjs';

const HOST = fileURLToPath(new URL('./ptyhost.mjs', import.meta.url));
const sleep = ms => new Promise(r => setTimeout(r, ms));

/**
 * A connection to the host. [onData](id, Buffer) gets the output of the attached sessions, [onEvent](message) the exit events.
 * request(op, fields) answers the reply of the host, or throws its error.
 */
export function connect(path, { onData = () => {}, onEvent = () => {} } = {}) {
  return new Promise((resolve, reject) => {
    const sock = netConnect(path);
    const waiting = new Map();
    let rid = 0;
    sock.on('data', reader((type, p) => {
      if (type === 'D') { const { id, bytes } = parseData(p); onData(id, bytes); return; }
      const m = JSON.parse(p.toString('utf8'));
      const w = waiting.get(m.rid);
      if (!w) { onEvent(m); return; }
      waiting.delete(m.rid);
      if (m.op === 'error') w.reject(new Error(m.error)); else w.resolve(m);
    }));
    const fail = e => { for (const w of waiting.values()) w.reject(e); waiting.clear(); };
    sock.on('close', () => fail(new Error('the PTY host closed the connection')));
    sock.on('error', e => { reject(e); fail(e); });
    sock.on('connect', () => resolve({
      request: (op, fields = {}) => new Promise((res, rej) => { const r = ++rid; waiting.set(r, { resolve: res, reject: rej }); sock.write(json({ op, rid: r, ...fields })); }),
      write: (id, text) => sock.write(data(id, text)),
      close: () => sock.end(),
      socket: sock,
    }));
  });
}

/**
 * Connects to the host on [path]; starts it first when none answers. The host is a new session leader (detached), so it lives on
 * when meowttyd exits or its process group gets a signal. [script] and [node]: for the tests.
 */
export async function ensureHost(path, opts = {}, { script = HOST, node = process.execPath, wait = 5000 } = {}) {
  try { return await hello(await connect(path, opts)); } catch {}
  spawn(node, [script, path], { detached: true, stdio: 'ignore' }).unref();
  for (const end = Date.now() + wait; Date.now() < end; await sleep(50)) {
    try { return await hello(await connect(path, opts)); } catch {}
  }
  throw new Error('the PTY host did not start');
}

async function hello(c) {
  const h = await c.request('hello');
  // An older host keeps running while it has sessions: meowttyd still talks to it. It is replaced only when it is empty.
  if (h.version > VERSION) throw new Error(`the PTY host is newer (${h.version}) than this meowttyd (${VERSION})`);
  return Object.assign(c, { host: h });
}
