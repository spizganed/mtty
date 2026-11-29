// Whether an agent is installed, checked in this process with no child process.
import { accessSync, constants, statSync } from 'node:fs';
import { join } from 'node:path';

/**
 * An agent is installed when one of its programs ([exe]) is an executable file, its npm folder ([dir]) is there, or its command
 * ([cmd]) is a program on PATH. Checked in this process: a `sh -c test` for each of the agents cost a spawn each, and the
 * spawns blocked the event loop (about 1 s a minute in the release app).
 */
export function agentInstalled({ exe = [], dir, cmd } = {}, path = process.env.PATH || '') {
  const runs = f => { try { accessSync(f, constants.X_OK); return statSync(f).isFile(); } catch { return false; } };
  if (exe.some(runs)) return true;
  if (dir) { try { if (statSync(dir).isDirectory()) return true; } catch { /* not there */ } }
  return !!cmd && path.split(':').some(d => d && runs(join(d, cmd)));
}
