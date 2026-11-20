#!/usr/bin/env node
// A fake `codex app-server` for the tests (JSON-RPC lines, the shapes of the Codex 0.171 schema). It writes each request to
// stderr ("REQ <json>"). A turn in plan mode (collaborationMode.mode plan) writes a plan item.
const w = o => process.stdout.write(JSON.stringify(o) + '\n');
let rest = '', n = 0;
process.stdin.on('end', () => process.exit(0)); // the bridge ended: as codex app-server does
process.stdin.on('data', d => {
  rest += d;
  let i;
  while ((i = rest.indexOf('\n')) >= 0) {
    const line = rest.slice(0, i); rest = rest.slice(i + 1);
    const m = JSON.parse(line);
    if (m.method) process.stderr.write(`REQ ${line}\n`);
    if (m.id == null) continue; // a notification (initialized)
    if (m.method === 'initialize') w({ id: m.id, result: {} });
    else if (m.method === 'thread/start' || m.method === 'thread/resume') w({ id: m.id, result: { thread: { id: 'th1' }, model: 'gpt-x' } });
    else if (m.method === 'turn/start') {
      const turn = { id: `t${++n}` };
      w({ id: m.id, result: { turn } });
      w({ method: 'turn/started', params: { turn } });
      if (m.params.collaborationMode?.mode === 'plan') w({ method: 'item/completed', params: { item: { type: 'plan', id: 'p1', text: '1. Make hello.txt' } } });
      w({ method: 'turn/completed', params: { turn: { ...turn, status: 'completed' } } });
    } else w({ id: m.id, result: {} });
  }
});
