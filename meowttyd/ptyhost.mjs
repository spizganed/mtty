// The PTY host: one small process that owns the terminals of the sessions, apart from meowttyd. meowttyd can stop, crash or update,
// and the programs in the sessions keep running; a new meowttyd attaches again. This is the job that the tmux server does today.
// Plan and reasons: docs/PTYHOST.md. Phase 2b: each session has a headless terminal (xterm.js), so an attach gets a snapshot of
// the screen and its history, and `screen` answers the visible lines (for meowtty-screen and the screen check).
//
// Protocol on a Unix socket, frames of [type: 1 byte]["length": 4 bytes, big endian][payload]:
//   J  a JSON object. Client to host: {op, rid?, ...}; the host answers with the same rid.
//   D  terminal bytes: [id length: 1 byte][id][bytes]. Client to host: input for that session. Host to client: its output.
// Ops: hello, spawn, list, attach, detach, resize, screen, write is a D frame, kill, forget, quit. Events: exit.
// Start: node ptyhost.mjs <socket path>. A second host on the same socket exits at once.
import { createServer, connect } from 'node:net';
import { existsSync, unlinkSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';

export const VERSION = 2;
/** The history lines that the terminal of a session keeps for a client that attaches later. About 3 MB for a full session. */
export const HISTORY = 1000;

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

function main(path) {
  const require = createRequire(import.meta.url);
  const pty = require('node-pty');
  const { Terminal } = require('@xterm/headless');
  const { SerializeAddon } = require('@xterm/addon-serialize');
  const sessions = new Map(); // id -> { term, vt, snap, cols, rows, file, cwd, created, exit, clients: Set }
  const info = s => ({ id: s.id, pid: s.term.pid, file: s.file, cwd: s.cwd, cols: s.cols, rows: s.rows, created: s.created, exit: s.exit, clients: s.clients.size });
  const live = () => [...sessions.values()].filter(s => !s.exit).length;

  const server = createServer(sock => {
    const send = b => { if (!sock.destroyed) sock.write(b); };
    const mine = new Set(); // the sessions this client follows
    sock.on('data', reader((type, p) => {
      if (type === 'D') { const { id, bytes } = parseData(p); const s = sessions.get(id); if (s && !s.exit) s.term.write(bytes.toString('utf8')); return; }
      let m; try { m = JSON.parse(p.toString('utf8')); } catch { return; }
      const answer = o => send(json({ rid: m.rid, ...o }));
      const s = sessions.get(m.id);
      try {
        switch (m.op) {
          case 'hello': return answer({ op: 'hello', version: VERSION, pid: process.pid, live: live() });
          case 'spawn': {
            if (!/^[\w.:-]{1,80}$/.test(m.id || '')) throw new Error('bad session id');
            if (s && !s.exit) throw new Error(`session ${m.id} exists`);
            const term = pty.spawn(m.file, m.args || [], { name: m.term || 'xterm-256color', cols: m.cols || 80, rows: m.rows || 24, cwd: m.cwd || process.env.HOME, env: m.env || process.env });
            const cols = m.cols || 80, rows = m.rows || 24;
            const vt = new Terminal({ cols, rows, scrollback: HISTORY, allowProposedApi: true });
            const snap = new SerializeAddon();
            vt.loadAddon(snap);
            const n = { id: m.id, term, vt, snap, cols, rows, file: m.file, cwd: m.cwd, created: Date.now(), exit: null, clients: new Set() };
            sessions.set(m.id, n);
            // A query of the program (fish asks for the device attributes at start) gets the answer of the host terminal while no
            // view is attached. An attached view answers by itself.
            vt.onData(d => { if (!n.clients.size && !n.exit) term.write(d); });
            term.onData(d => {
              vt.write(d);
              const b = Buffer.from(d, 'utf8');
              for (const c of n.clients) c(data(n.id, b));
            });
            term.onExit(({ exitCode, signal }) => {
              n.exit = { code: exitCode, signal: signal || 0 };
              for (const c of n.clients) c(json({ op: 'exit', id: n.id, ...n.exit }));
            });
            return answer({ op: 'spawned', id: m.id, pid: term.pid });
          }
          case 'list': return answer({ op: 'sessions', list: [...sessions.values()].map(info) });
          case 'attach': {
            if (!s) throw new Error(`no session ${m.id}`);
            // A snapshot first (the history and the screen as escape codes, from the parsed state), then the live bytes.
            // Was: the newest 2 MB of raw output; a tail that starts in the middle of an escape code draws a broken screen.
            const shot = s.snap.serialize({ scrollback: HISTORY });
            if (shot) send(data(s.id, shot));
            s.clients.add(send); mine.add(s);
            answer({ op: 'attached', ...info(s) });
            if (s.exit) send(json({ op: 'exit', id: s.id, ...s.exit }));
            return;
          }
          case 'detach': if (s) { s.clients.delete(send); mine.delete(s); } return answer({ op: 'detached', id: m.id });
          case 'resize': if (s && !s.exit) { s.term.resize(m.cols, m.rows); s.vt.resize(m.cols, m.rows); s.cols = m.cols; s.rows = m.rows; } return answer({ op: 'resized', id: m.id });
          // The visible lines as text and the cursor: what capture-pane gives for a tmux window.
          case 'screen': {
            if (!s) throw new Error(`no session ${m.id}`);
            const b = s.vt.buffer.active;
            const lines = [];
            for (let y = 0; y < s.vt.rows; y++) lines.push(b.getLine(b.viewportY + y)?.translateToString(true) ?? '');
            return answer({ op: 'screen', id: s.id, lines, cursor: { x: b.cursorX, y: b.cursorY }, cols: s.vt.cols, rows: s.vt.rows, history: b.baseY });
          }
          case 'kill': if (s && !s.exit) s.term.kill(m.signal || 'SIGHUP'); return answer({ op: 'killed', id: m.id });
          case 'forget': if (s?.exit) sessions.delete(m.id); return answer({ op: 'forgot', id: m.id });
          // An update of the host: meowttyd asks the old one to go only when no program runs in it ([force] ends them).
          case 'quit':
            if (live() && !m.force) throw new Error(`${live()} sessions still run`);
            answer({ op: 'quit' });
            for (const x of sessions.values()) if (!x.exit) x.term.kill('SIGHUP');
            setTimeout(() => { server.close(); try { unlinkSync(path); } catch {} process.exit(0); }, 100);
            return;
          default: throw new Error(`unknown op ${m.op}`);
        }
      } catch (e) { answer({ op: 'error', error: String(e.message || e) }); }
    }));
    const gone = () => { for (const s of mine) s.clients.delete(send); mine.clear(); };
    sock.on('close', gone); sock.on('error', gone);
  });

  // One host for each socket: a socket that answers belongs to a running host. A dead one (a host that was killed) is removed.
  const probe = connect(path);
  probe.on('connect', () => { probe.destroy(); process.exit(0); });
  probe.on('error', () => {
    if (existsSync(path)) unlinkSync(path);
    server.listen(path, () => { try { writeFileSync(`${path}.pid`, String(process.pid)); } catch {} });
  });
  // The host lives on when meowttyd and its terminal go.
  process.on('SIGHUP', () => {});
  process.on('SIGPIPE', () => {});
}

if (import.meta.url === `file://${process.argv[1]}`) main(process.argv[2] || `${process.env.HOME}/.config/meowtty/ptyhost.sock`);
