// motion.js JAR VERSION DISPLAY PP COMMAND... : records a display with real frame times while `pp COMMAND` runs, then prints how the change moved.
const { execFileSync, execFile, spawn, spawnSync } = require('node:child_process');
const net = require('node:net');
const [jar, version, display, pp, ...command] = process.argv.slice(2);
const W = 135, H = 300, SIZE = W * H; // small grey frames are enough to see how much changed
const AFTER = 1500; // ms of recording after the command ended
const NOISE = 0.08; // mean change of a pixel (0 to 255) under which a frame counts as still
const adb = (...a) => execFileSync('adb', a, { encoding: 'utf8' });

const remote = '/data/local/tmp/scrcpy-motion.jar';
adb('push', jar, remote);
const scid = Math.floor(Math.random() * 0x7fffffff).toString(16).padStart(8, '0');
const port = Number(adb('forward', 'tcp:0', `localabstract:scrcpy_${scid}`).trim());
const server = spawn('adb', ['shell', `CLASSPATH=${remote} app_process / com.genymobile.scrcpy.Server ${version} scid=${scid} tunnel_forward=true audio=false control=false cleanup=false video_bit_rate=20000000 max_fps=120 max_size=1200 display_id=${display} send_device_meta=false send_dummy_byte=true`]);
let log = '';
server.stdout.on('data', (d) => (log += d));
server.stderr.on('data', (d) => (log += d));
const chunks = [];
let live = false;
function stop() {
  server.kill();
  try { adb('forward', '--remove', `tcp:${port}`); } catch {}
}
function fail(why) { stop(); console.error(`pp: ${why}\n${log}`); process.exit(4); }
setTimeout(() => live || fail('the recording did not start'), 12000).unref();

(function connect() {
  const s = net.connect(port, '127.0.0.1');
  s.on('data', (d) => {
    chunks.push(d);
    if (live) return;
    live = true;
    // The still screen first, so the first changed frame has one to compare with.
    setTimeout(() => execFile('bash', [pp, ...command], (err, out, bad) => {
      if (err) fail(`the command failed: ${bad || err.message}`);
      setTimeout(() => { stop(); report(Buffer.concat(chunks)); process.exit(0); }, AFTER);
    }), 400);
  });
  s.on('error', () => {});
  s.on('close', () => live || setTimeout(connect, 200));
})();

/** The stream: a dummy byte, the codec id, then packets (time and flags, length, data). The first one may hold the frame size. */
function parse(b) {
  const data = [], times = [];
  let i = 5;
  while (i + 12 <= b.length) {
    const head = b.readBigUInt64BE(i), len = b.readUInt32BE(i + 8);
    i += 12;
    if (head >> 63n) continue; // the size of the video: no data
    if (i + len > b.length) break;
    data.push(b.subarray(i, i + len));
    if (!((head >> 62n) & 1n)) times.push(Number(head & ((1n << 61n) - 1n)) / 1000);
    i += len;
  }
  return { video: Buffer.concat(data), times };
}

function report(raw) {
  const { video, times } = parse(raw);
  const { stdout: px } = spawnSync('ffmpeg', ['-v', 'error', '-f', 'h264', '-i', '-', '-fps_mode', 'passthrough', '-vf', `scale=${W}:${H}`, '-pix_fmt', 'gray', '-f', 'rawvideo', '-'], { input: video, maxBuffer: 1 << 30 });
  if (!px) { console.error('pp: motion needs ffmpeg'); process.exit(4); }
  const n = Math.min(Math.floor(px.length / SIZE), times.length);
  if (!n) { console.error('pp: the recording has no frames. With the phone screen off, Android sends none: turn it on, or use pp perf.'); process.exit(4); }
  const moves = [];
  for (let f = 1; f < n; f++) {
    let sum = 0;
    for (let p = 0, a = (f - 1) * SIZE, b = f * SIZE; p < SIZE; p++) sum += Math.abs(px[a + p] - px[b + p]);
    if (sum / SIZE > NOISE) moves.push({ at: times[f], change: sum / SIZE });
  }
  if (!moves.length) return console.log(`${command.join(' ')}: no change (${n} frames)`);
  // A pause of 400 ms ends a change. The biggest change is the one the command made.
  const bursts = [[moves[0]]];
  for (const m of moves.slice(1)) m.at - bursts.at(-1).at(-1).at < 400 ? bursts.at(-1).push(m) : bursts.push([m]);
  const total = (b) => b.reduce((s, m) => s + m.change, 0);
  const b = bursts.reduce((x, y) => (total(y) > total(x) ? y : x));
  const gaps = b.slice(1).map((m, k) => m.at - b[k].at);
  const share = (Math.max(...b.map((m) => m.change)) / total(b)) * 100;
  console.log(`${command.join(' ')}: ${Math.round(b.at(-1).at - b[0].at)} ms, ${b.length} frames, biggest ${Math.round(share)} %, pause ${Math.round(Math.max(0, ...gaps))} ms, hitches ${gaps.filter((g) => g > 34).length}`);
}
