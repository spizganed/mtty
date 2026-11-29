#!/usr/bin/env node
// Lists the functions of a .cpuprofile (the `cpu-profile` message of mttyd) by own time and by total time.
//   node mttyd/profile-top.mjs <file> [rows]
import { readFileSync } from 'node:fs';

const [file, rows = 25] = process.argv.slice(2);
const p = JSON.parse(readFileSync(file, 'utf8'));
const byId = new Map(p.nodes.map(n => [n.id, n]));
const dt = new Map();
p.samples.forEach((id, i) => dt.set(id, (dt.get(id) || 0) + (p.timeDeltas[i] || 0)));
const parent = new Map();
for (const n of p.nodes) for (const c of n.children || []) parent.set(c, n.id);
const key = n => `${n.callFrame.functionName || '(anon)'} ${n.callFrame.url.split('/').pop()}:${n.callFrame.lineNumber + 1}`;
const self = new Map(), total = new Map();
for (const [id, t] of dt) {
  const n = byId.get(id);
  self.set(key(n), (self.get(key(n)) || 0) + t);
  const seen = new Set();
  for (let x = id; x != null; x = parent.get(x)) { const k = key(byId.get(x)); if (!seen.has(k)) { seen.add(k); total.set(k, (total.get(k) || 0) + t); } }
}
const all = [...dt.values()].reduce((a, b) => a + b, 0);
const show = (title, m) => {
  console.log(`${title} (of ${(all / 1e6).toFixed(1)} s sampled)`);
  for (const [k, t] of [...m].sort((a, b) => b[1] - a[1]).slice(0, +rows)) console.log(`  ${(100 * t / all).toFixed(1).padStart(5)} %  ${k}`);
};
show('Own time', self);
show('Total time', new Map([...total].filter(([k]) => !/^\(root\)|^\(program\)|^\(idle\)/.test(k))));
