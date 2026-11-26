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
 * Writes [data] (a Buffer) into the pipe. Resolves when all bytes are in the pipe. The writes of one run go in order.
 * A message with pictures is larger than the pipe buffer (64 KiB), and the agent reads its input only after its start.
 * So the write continues while the agent reads. It fails only after [stallMs] with no progress. It never blocks mttyd.
 * A reader that went away fails with GONE.
 */
export function writePipe(run, data, stallMs = 30_000) {
  const job = (run.writing || Promise.resolve()).catch(() => {}).then(() => writeAll(run, data, stallMs));
  run.writing = job;
  return job;
}

async function writeAll(run, data, stallMs) {
  const fd = pipeFd(run);
  let last = Date.now();
  for (let at = 0; at < data.length;) {
    try { at += writeSync(fd, data, at); last = Date.now(); } catch (e) {
      if (e.code === 'EPIPE') { closePipe(run); throw new Error(GONE); }
      if (e.code !== 'EAGAIN' || Date.now() - last > stallMs) throw new Error('The agent does not read its input. Close the chat and resume it from History.');
      await new Promise(r => setTimeout(r, 20));
    }
  }
}

/** Waits up to [ms] until the pipe has a reader (the window can start after the message). False: no reader came. */
export async function pipeReady(run, ms = 10_000) {
  for (const end = Date.now() + ms; ; await new Promise(r => setTimeout(r, 200))) {
    try { pipeFd(run); return true; } catch { if (Date.now() >= end) return false; }
  }
}
