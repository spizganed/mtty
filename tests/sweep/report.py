# Sums up a sweep run (tests/sweep/run.sh): for each agent the chat items, the reply, the errors and the usage fields.
import json, sys, os, glob
d = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.environ.get('TMPDIR', '/tmp'), 'mtty-sweep')
for f in sorted(glob.glob(os.path.join(d, '*.watch'))):
    h = os.path.basename(f)[:-6]
    items, usage, working = {}, None, False
    for line in open(f, errors='replace'):
        line = line.rstrip('\n')
        if line.startswith('chat: '):
            try: m = json.loads(line[6:])
            except Exception: continue
            for it in m.get('items', []): items[it.get('id')] = it
        elif line.startswith('usage: '):
            try: u = json.loads(line[7:])
            except Exception: continue
            if u: usage = u
        elif line.startswith('working: ') and 'null' not in line: working = True
    kinds = [i.get('kind') for i in items.values()]
    reply = ' '.join(i.get('text', '') for i in items.values() if i.get('kind') == 'text' and i.get('id') != 'live')[-120:]
    errs = [i.get('text', '')[:160] for i in items.values() if i.get('kind') == 'error']
    tools = [i.get('name') for i in items.values() if i.get('kind') == 'tool']
    u = usage or {}
    have = {k: (u.get(k) is not None and u.get(k) != {} and u.get(k) != []) for k in ['model', 'context', 'fiveHour', 'sevenDay', 'cost', 'tokens', 'cache', 'effort', 'windows']}
    print(f"== {h}: kinds={sorted(set(kinds))} tools={tools[:3]} working={working}")
    print(f"   reply: {reply!r}")
    if errs: print(f"   errors: {errs}")
    print(f"   usage keys: {sorted(k for k,v in u.items() if v not in (None, {}, []))}")
    if u.get('context'): print(f"   context: {json.dumps(u.get('context'))[:200]}")
