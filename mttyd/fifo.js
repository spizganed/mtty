// The input pipe of a chat-only run (`<sf>.in`, a FIFO that the agent reads). mttyd writes JSON lines into it.
// Rules (Linux fifo(7)): a write-only, non-blocking open fails with ENXIO when no process reads the FIFO, and a write with no
// reader fails with EPIPE (Node ignores SIGPIPE). So a message never goes into a pipe that nothing reads. A restart of the
// window removes the FIFO and makes a new one: the inode of the path then differs from the open fd, and the writer opens again.
import { closeSync, constants as FS, fstatSync, openSync, statSync, writeSync } from 'node:fs';

export const GONE = 'The agent is not running. Close the chat and resume it from History.';

/** The open write end of the pipe of [run] ({ sf, fd }), opened again when the FIFO at the path is a new one. Throws GONE. */
export function pipeFd(run) {
  const path = `${run.sf}.in`;
  if (run.fd != null) {
    let same = false;
    try { same = fstatSync(run.fd).ino === statSync(path).ino; } catch {}
    if (same) return run.fd;
    closePipe(run);
  }
  try { run.fd = openSync(path, FS.O_WRONLY | FS.O_NONBLOCK); }
  catch (e) { if (e.code === 'ENXIO' || e.code === 'ENOENT') throw new Error(GONE); throw e; }
  return run.fd;
}

export function closePipe(run) {
  if (run.fd != null) { try { closeSync(run.fd); } catch {} }
  run.fd = null;
}

/**
 * Writes [data] (a Buffer) into the pipe. Non-blocking: a full pipe (an agent that does not read) fails after [waitMs]
 * instead of freezing mttyd. A reader that went away fails with GONE.
 */
export function writePipe(run, data, waitMs = 2000) {
  const fd = pipeFd(run);
  const until = Date.now() + waitMs;
  for (let at = 0; at < data.length;) {
    try { at += writeSync(fd, data, at); } catch (e) {
      if (e.code === 'EPIPE') { closePipe(run); throw new Error(GONE); }
      if (e.code !== 'EAGAIN' || Date.now() > until) throw new Error('The agent does not read its input. Close the chat and resume it from History.');
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 5);
    }
  }
}

/** Waits up to [ms] until the pipe has a reader (the window can start after the message). False: no reader came. */
export async function pipeReady(run, ms = 10_000) {
  for (const end = Date.now() + ms; ; await new Promise(r => setTimeout(r, 200))) {
    try { pipeFd(run); return true; } catch { if (Date.now() >= end) return false; }
  }
}
