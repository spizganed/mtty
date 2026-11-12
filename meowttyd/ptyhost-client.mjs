// The meowttyd side of the PTY host (tools/ptyhost/host.c, the binary meowtty-ptyhost): start it when it does not run,
// then talk to it. docs/PTYHOST.md.
//
// Protocol on a Unix socket, frames of [type: 1 byte][length: 4 bytes, big endian][payload]:
//   J  a JSON object. Client to host: {op, rid?, ...}; the host answers with the same rid.
//   D  terminal bytes: [id length: 1 byte][id][bytes]. Client to host: input for that session. Host to client: its output.
import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { connect as netConnect } from 'node:net';
import { fileURLToPath } from 'node:url';

/** The host version this meowttyd speaks. An older host keeps running while it has sessions. */
export const VERSION = 4;
// The packed meowttyd has the binary next to this file; the repo has it in prebuilt/.
const HOST = [new URL('./meowtty-ptyhost', import.meta.url), new URL('./prebuilt/meowtty-ptyhost', import.meta.url)]
  .map(u => fileURLToPath(u)).find(p => existsSync(p)) || fileURLToPath(new URL('./meowtty-ptyhost', import.meta.url));
const sleep = ms => new Promise(r => setTimeout(r, ms));

/** Pure: one frame. */
export function frame(type, payload) {
  const body = Buffer.isBuffer(payload) ? payload : Buffer.from(payload);
  const head = Buffer.alloc(5);
  head.write(type, 0, 1, 'latin1');
  head.writeUInt32BE(body.length, 1);
  return Buffer.concat([head, body]);
}
export const json = o => frame('J', JSON.stringify(o));
export function data(id, bytes) {
  const name = Buffer.from(id);
  return frame('D', Buffer.concat([Buffer.from([name.length]), name, Buffer.isBuffer(bytes) ? bytes : Buffer.from(bytes)]));
}
/** Pure: splits a stream into frames. Returns a function that takes a chunk and calls [on](type, payload) for each whole frame. */
export function reader(on) {
  let buf = Buffer.alloc(0);
  return chunk => {
    buf = buf.length ? Buffer.concat([buf, chunk]) : chunk;
    while (buf.length >= 5) {
      const n = buf.readUInt32BE(1);
      if (buf.length < 5 + n) break;
      on(buf.toString('latin1', 0, 1), buf.subarray(5, 5 + n));
      buf = buf.subarray(5 + n);
    }
  };
}
/** Pure: the id and the bytes of a D frame. */
export function parseData(p) { const n = p[0]; return { id: p.toString('utf8', 1, 1 + n), bytes: p.subarray(1 + n) }; }

/**
 * A connection to the host. [onData](id, Buffer) gets the output of the attached sessions, [onEvent](message) the events
 * (exit, status, progress, notify). request(op, fields) answers the reply of the host, or throws its error.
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
 * when meowttyd exits or its process group gets a signal. An older host with no session is asked to quit and replaced.
 * [host]: the binary, for the tests.
 */
export async function ensureHost(path, opts = {}, { host = HOST, wait = 5000 } = {}) {
  try {
    const c = await hello(await connect(path, opts));
    if (c.host.version >= VERSION || c.host.live) return c;
    await c.request('quit').catch(() => {});
    c.close();
    for (const end = Date.now() + 2000; Date.now() < end && existsSync(path); await sleep(50));
  } catch {}
  spawn(host, [path], { detached: true, stdio: 'ignore' }).unref();
  for (const end = Date.now() + wait; Date.now() < end; await sleep(50)) {
    try { return await hello(await connect(path, opts)); } catch {}
  }
  throw new Error('the PTY host did not start');
}

async function hello(c) {
  const h = await c.request('hello');
  if (h.version > VERSION) { c.close(); throw new Error(`the PTY host is newer (${h.version}) than this meowttyd (${VERSION})`); }
  return Object.assign(c, { host: h });
}

// tmux key names to the bytes a terminal sends. A word that is no key name goes as text, as in tmux.
const KEYS = {
  Enter: '\r', Escape: '\x1b', Tab: '\t', BTab: '\x1b[Z', Space: ' ', BSpace: '\x7f', DC: '\x1b[3~',
  Up: '\x1b[A', Down: '\x1b[B', Right: '\x1b[C', Left: '\x1b[D', Home: '\x1b[H', End: '\x1b[F',
  PageUp: '\x1b[5~', PPage: '\x1b[5~', PageDown: '\x1b[6~', NPage: '\x1b[6~',
};
/** Pure: the bytes of the words of a `send-keys` (not -l). */
export function keyBytes(words) {
  return words.map(w => KEYS[w] ?? (/^C-[a-z]$/i.test(w) ? String.fromCharCode(w.toLowerCase().charCodeAt(2) - 96)
    : /^M-.$/.test(w) ? `\x1b${w[2]}` : w)).join('');
}

