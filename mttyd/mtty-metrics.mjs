#!/usr/bin/env node
// mtty-metrics: what the phone spends on mtty, from the metrics of mttyd (metrics.js): CPU and disk writes by group and by
// process, memory, the event loop delay of mttyd, the frame times of the app, battery and temperature, and what grew.
//   mtty-metrics [1h|24h|7d] [--json]     the summary (24h by default)
// Exit code 0, or 3 when mttyd does not answer.
import { readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { WebSocket } = require('ws');
const args = process.argv.slice(2);
const json = args.includes('--json');
const range = args.find(a => /^(1h|24h|7d)$/.test(a)) || '24h';

let token, port = process.env.MTTY_PORT;
try { token = readFileSync(join(homedir(), '.config', 'mtty', 'token'), 'utf8').trim(); } catch { console.error('mtty-metrics: no token. Open mtty first.'); process.exit(3); }
if (!port) { try { port = readFileSync(join(homedir(), '.config', 'mtty', 'mttyd.port'), 'utf8').trim(); } catch {} }
const ws = new WebSocket(`ws://127.0.0.1:${port || 8767}/?token=${token}`);
const timer = setTimeout(() => { console.error('mtty-metrics: mttyd did not answer'); process.exit(3); }, 15000);
ws.on('open', () => ws.send(JSON.stringify({ t: 'metrics', range })));
ws.on('error', e => { console.error(`mtty-metrics: cannot reach mttyd: ${e.message}`); process.exit(3); });
ws.on('message', raw => {
  let m;
  try { m = JSON.parse(raw.toString()); } catch { return; }
  if (m.t !== 'metrics') return;
  clearTimeout(timer);
  ws.close();
  if (json) { console.log(JSON.stringify(m.summary, null, 2)); process.exit(0); }
  print(m.summary);
  process.exit(0);
});

const pc = v => `${(v * 100).toFixed(1)} %`;
const kb = v => (v >= 1048576 ? `${(v / 1048576).toFixed(1)} MB` : `${Math.round(v / 1024)} KB`);
function print(s) {
  if (!s.samples) { console.log(`No samples in the last ${range} yet (one a minute).`); return; }
  const mins = Math.round((s.to - s.from) / 60000);
  console.log(`mtty metrics, last ${range}: ${s.samples} samples over ${mins} min\n`);
  const block = (title, o, f) => {
    const rows = Object.entries(o || {}).filter(([, v]) => v);
    if (!rows.length) return;
    console.log(title);
    for (const [k, v] of rows.sort((a, b) => b[1].mean - a[1].mean)) console.log(`  ${k.padEnd(10)} mean ${f(v.mean).padStart(9)}  p95 ${f(v.p95).padStart(9)}  max ${f(v.max).padStart(9)}`);
  };
  block('CPU (share of one core)', s.cpu, pc);
  block('Disk writes (a minute)', s.writes, kb);
  block('Memory', s.mem, kb);
  block('mttyd event loop delay (ms)', s.loop, v => v.toFixed(1));
  block('App frames (ms)', s.frames, v => v.toFixed(1));
  block('Battery', s.battery, v => v.toFixed(1));
  if (s.topCpu?.length) { console.log('Top CPU'); for (const r of s.topCpu) console.log(`  ${pc(r.mean).padStart(8)}  ${r.name} [${r.group}]`); }
  if (s.topWrites?.length) { console.log('Top writes (a minute)'); for (const r of s.topWrites) console.log(`  ${kb(r.mean).padStart(8)}  ${r.name} [${r.group}]`); }
  console.log(s.grew?.length ? `Grew (newer half more than twice the older half):\n${s.grew.map(g => `  ${g.what}: ${g.before} -> ${g.now}`).join('\n')}` : 'Nothing grew.');
}
