// Offline speech for the app: sherpa-onnx (github.com/k2-fsa/sherpa-onnx, Apache-2.0) in the Linux system, through its
// Node package. Nothing ships with the APK: Settings, Voice installs the package and a speech model into VOICE_DIR.
// Speech in: the app sends 16 kHz 16-bit mono audio (`voice-audio`), mttyd answers the words so far (`voice-text`).
// Speech out: a VITS or Piper model that the user picks (a folder with the .onnx file, tokens.txt and espeak-ng-data), or a
// Doosha voice: the runtime folder of github.com/spizganed/doosha (`node/doosha-tts.mjs`, `data/`, `model/model.onnx`), run as
// a child process (`createDoosha`).
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, rmSync, renameSync, statSync } from 'node:fs';
import { createRequire } from 'node:module';
import { homedir } from 'node:os';
import { join } from 'node:path';

// 1.13: the last line with the espeak-ng frontend that Piper voices need (2.x wants an outside phonemizer).
const PACKAGE = 'sherpa-onnx-node@1.13.8';

/** The speech-in models that Settings offers. The first is the default. Each file comes from Hugging Face. */
export const STT_MODELS = {
  // Voice mode: Silero VAD finds the speech, Moonshine Tiny writes each turn (RTF 0.06 on this phone, local/RESEARCH-voice.md).
  live: {
    label: 'Voice mode (Moonshine Tiny and Silero VAD)', size: '120 MB', license: 'MIT',
    repo: 'csukuangfj/sherpa-onnx-moonshine-tiny-en-int8',
    files: { preprocessor: 'preprocess.onnx', encoder: 'encode.int8.onnx', uncachedDecoder: 'uncached_decode.int8.onnx', cachedDecoder: 'cached_decode.int8.onnx', tokens: 'tokens.txt' },
    extra: { vad: 'https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx' },
  },
  'en-20M': {
    label: 'English, small', size: '42 MB', license: 'Apache-2.0',
    repo: 'csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17',
    files: { encoder: 'encoder-epoch-99-avg-1.int8.onnx', decoder: 'decoder-epoch-99-avg-1.onnx', joiner: 'joiner-epoch-99-avg-1.int8.onnx', tokens: 'tokens.txt' },
  },
};

/**
 * Pure: the files of a VITS or Piper voice in [dir] ([names]: the file names in it): { model, tokens, dataDir? } or an error
 * text. Piper voices need espeak-ng-data; other VITS voices may have a lexicon instead.
 */
export function ttsFiles(dir, names) {
  const models = names.filter(n => n.endsWith('.onnx'));
  if (models.length !== 1) return { error: models.length ? 'The folder has more than one .onnx file.' : 'The folder has no .onnx file.' };
  if (!names.includes('tokens.txt')) return { error: 'The folder has no tokens.txt.' };
  return {
    model: join(dir, models[0]), tokens: join(dir, 'tokens.txt'),
    ...(names.includes('espeak-ng-data') && { dataDir: join(dir, 'espeak-ng-data') }),
    ...(names.includes('lexicon.txt') && { lexicon: join(dir, 'lexicon.txt') }),
  };
}

/** Pure: the sentences of [text] to speak, with no Markdown marks and no code blocks. */
export function sentences(text) {
  const plain = text.replace(/```[\s\S]*?```/g, ' ').replace(/`([^`]*)`/g, '$1').replace(/!?\[([^\]]*)\]\([^)]*\)/g, '$1').replace(/[*_#>|]+/g, '').replace(/^\s*(?:[-+]|\d+\.)\s+/gm, '');
  return plain.split(/(?<=[.!?])\s+|\n+/).map(x => x.replace(/\s+/g, ' ').trim()).filter(x => /[\p{L}\p{N}]/u.test(x));
}

/** Pure: 16-bit little-endian PCM (a Buffer) as floats in -1 to 1. */
export function pcmToFloat(buf) {
  const n = Math.floor(buf.length / 2), out = new Float32Array(n);
  for (let i = 0; i < n; i++) out[i] = buf.readInt16LE(i * 2) / 32768;
  return out;
}

/** Pure: floats in -1 to 1 as 16-bit little-endian PCM (a Buffer). */
export function floatToPcm(samples) {
  const out = Buffer.alloc(samples.length * 2);
  for (let i = 0; i < samples.length; i++) out.writeInt16LE(Math.max(-32768, Math.min(32767, Math.round(samples[i] * 32767))), i * 2);
  return out;
}

/** The speech engine of one mttyd. [dir]: the folder of the package and the models. [say]: sends a message to every app. */
const require0 = d => createRequire(join(d, 'package.json'))('sherpa-onnx-node');

/** Ours: the pause that ends a part of speech (Silero VAD), and the extra wait when the text does not end a sentence. */
const LIVE_SILENCE_S = 0.5;
const LIVE_HOLD_MS = 700;

/**
 * Pure (with timers): the end of a turn. [part] adds the text of one part of speech. A part that ends a sentence (. ? !) ends the
 * turn at once; else the turn waits [hold] ms for more speech ([speech] cancels the wait). [emit] gets the whole turn.
 */
export function createTurn(emit, hold = LIVE_HOLD_MS, timers = { set: setTimeout, clear: clearTimeout }) {
  let text = '', timer = null;
  const done = () => { timers.clear(timer); timer = null; const t = text.trim(); text = ''; if (t) emit(t); };
  return {
    part(words) {
      if (!words) return;
      text = `${text} ${words}`;
      timers.clear(timer);
      if (/[.?!]["')\]]*$/.test(words)) done(); else timer = timers.set(done, hold);
    },
    speech() { timers.clear(timer); timer = null; },
    flush: done,
  };
}

export function createVoice(dir, say) {
  const doosha = createDoosha();
  const modelDir = id => join(dir, 'models', id);
  let installing = null, recognizer = null, recognizerId = null, tts = null, ttsDir = null;
  const sherpa = () => createRequire(join(dir, 'package.json'))('sherpa-onnx-node');
  const packageReady = () => existsSync(join(dir, 'node_modules', 'sherpa-onnx-node', 'package.json'));
  const modelReady = id => STT_MODELS[id] && [...Object.values(STT_MODELS[id].files), ...Object.keys(STT_MODELS[id].extra || {}).map(k => `${k}.onnx`)].every(f => existsSync(join(modelDir(id), f)));

  const status = () => ({
    t: 'voice-status', ready: packageReady() && modelReady('en-20M'), installing, bytes: size(),
    models: Object.entries(STT_MODELS).map(([id, m]) => ({ id, label: m.label, size: m.size, installed: modelReady(id) })),
    voices: dooshaVoices(),
  });

  const run = (cmd, args) => new Promise((resolve, reject) => {
    const p = spawn(cmd, args, { cwd: dir, stdio: ['ignore', 'ignore', 'pipe'] });
    let err = '';
    p.stderr.on('data', d => { err = (err + d).slice(-2000); });
    p.on('error', reject);
    p.on('close', code => (code === 0 ? resolve() : reject(new Error(err.trim().split('\n').pop() || `${cmd} failed (${code})`))));
  });

  /** Installs the package and the model [id]. Every app gets `voice-status` at each step. */
  async function install(id = 'en-20M') {
    const m = STT_MODELS[id];
    if (!m) throw new Error(`No such speech model: ${id}`);
    if (installing) return;
    const step = text => { installing = text; say(status()); };
    try {
      mkdirSync(modelDir(id), { recursive: true });
      if (!packageReady()) {
        step('Installing the speech engine (about 40 MB)');
        await run('npm', ['install', '--prefix', dir, '--no-audit', '--no-fund', '--silent', PACKAGE]);
      }
      const files = [...Object.values(m.files).map(f => [f, `https://huggingface.co/${m.repo}/resolve/main/${f}`]),
        ...Object.entries(m.extra || {}).map(([k, url]) => [`${k}.onnx`, url])];
      for (const [i, [f, url]] of files.entries()) {
        if (existsSync(join(modelDir(id), f))) continue;
        step(`Downloading the speech model (${i + 1} of ${files.length})`);
        const part = join(modelDir(id), `${f}.part`);
        await run('curl', ['-fsSL', '--retry', '3', '-o', part, url]);
        renameSync(part, join(modelDir(id), f));
      }
      installing = null;
      say(status());
    } catch (e) {
      installing = null;
      say({ ...status(), error: `The install failed: ${e.message}` });
    }
  }

  function remove() {
    recognizer = null; recognizerId = null;
    rmSync(dir, { recursive: true, force: true });
    say(status());
  }

  function getRecognizer(id = 'en-20M') {
    if (recognizer && recognizerId === id) return recognizer;
    if (!packageReady() || !modelReady(id)) throw new Error('Install the offline speech model first (Settings, Voice).');
    const f = Object.fromEntries(Object.entries(STT_MODELS[id].files).map(([k, v]) => [k, join(modelDir(id), v)]));
    recognizer = new (sherpa().OnlineRecognizer)({
      featConfig: { sampleRate: 16000, featureDim: 80 },
      modelConfig: { transducer: { encoder: f.encoder, decoder: f.decoder, joiner: f.joiner }, tokens: f.tokens, numThreads: 2, provider: 'cpu' },
      decodingMethod: 'greedy_search', enableEndpoint: true,
    });
    recognizerId = id;
    return recognizer;
  }

  /**
   * One dictation of one app link. [reply] sends to that link. The words of each spoken part end at a pause (an endpoint);
   * `voice-text` has the text of the done parts and the part so far, and `final` at the end.
   */
  function dictation(reply) {
    let stream = null, done = '';
    const text = () => {
      const now = recognizer.getResult(stream).text.trim().toLowerCase();
      return [done, now].filter(Boolean).join(' ');
    };
    const decode = () => {
      while (recognizer.isReady(stream)) recognizer.decode(stream);
      if (recognizer.isEndpoint(stream)) {
        const part = recognizer.getResult(stream).text.trim().toLowerCase();
        if (part) done = [done, part].filter(Boolean).join(' ');
        recognizer.reset(stream);
      }
    };
    return {
      start(id) { const r = getRecognizer(id); stream = r.createStream(); done = ''; reply({ t: 'voice-text', text: '', final: false }); },
      audio(b64) {
        if (!stream) return;
        stream.acceptWaveform({ samples: pcmToFloat(Buffer.from(String(b64 || ''), 'base64')), sampleRate: 16000 });
        decode();
        reply({ t: 'voice-text', text: text(), final: false });
      },
      stop() {
        if (!stream) return;
        // A short silence at the end lets the model finish the last word.
        stream.acceptWaveform({ samples: new Float32Array(16000 * 0.5), sampleRate: 16000 });
        stream.inputFinished();
        decode();
        reply({ t: 'voice-text', text: text(), final: true });
        stream = null;
      },
      end() { stream = null; },
    };
  }

  /**
   * Speaks [text] with the voice in [voiceDir], one sentence at a time: [out] gets { pcm (base64, 16-bit mono), rate, last }
   * for each. Between sentences mttyd answers other messages (a sentence takes a few hundred ms).
   */
  async function speak(text, voiceDir, speed, out) {
    if (isDooshaDir(voiceDir)) return doosha.speak(text, voiceDir, speed, out);
    if (!packageReady()) throw new Error('Install the speech engine first (Settings, Voice).');
    if (!tts || ttsDir !== voiceDir) {
      let names;
      try { names = readdirSync(voiceDir); } catch { throw new Error(`No such folder: ${voiceDir}`); }
      const f = ttsFiles(voiceDir, names);
      if (f.error) throw new Error(f.error);
      tts = new (sherpa().OfflineTts)({ model: { vits: { model: f.model, tokens: f.tokens, dataDir: f.dataDir || '', lexicon: f.lexicon || '' }, numThreads: 2, provider: 'cpu' }, maxNumSentences: 1 });
      ttsDir = voiceDir;
    }
    const parts = sentences(String(text).slice(0, 20000));
    const rate = Math.min(Math.max(Number(speed) || 1, 0.5), 2);
    for (const [i, part] of parts.entries()) {
      const audio = tts.generate({ text: part, sid: 0, speed: rate });
      out({ pcm: floatToPcm(audio.samples).toString('base64'), rate: audio.sampleRate, last: i === parts.length - 1 });
      await new Promise(r => setImmediate(r));
    }
    if (!parts.length) out({ pcm: '', rate: 16000, last: true });
  }

  /** The size of the installed engine and models in bytes. */
  function size() {
    let total = 0;
    const walk = d => { for (const n of (() => { try { return readdirSync(d); } catch { return []; } })()) { const p = join(d, n); try { const s = statSync(p); if (s.isDirectory()) walk(p); else total += s.size; } catch {} } };
    walk(dir);
    return total;
  }

  /**
   * Voice mode for one app link: the app streams 16 kHz audio (`voice-audio`); Silero VAD cuts the speech, Moonshine writes each
   * part, and [turnEnd] decides when the turn is over. [reply] gets `voice-live` events: `speech` when speech starts (the app
   * stops Read Aloud: barge-in) and `turn` with the text of a finished turn.
   */
  function live(reply, dirOverride) {
    const md = dirOverride || modelDir('live');
    if (!dirOverride && (!packageReady() || !modelReady('live'))) throw new Error('Install the voice mode model first (Settings, Voice).');
    const s = dirOverride ? require0(dirOverride) : sherpa();
    const f = STT_MODELS.live.files;
    const vad = new s.Vad({ sileroVad: { model: join(md, 'vad.onnx'), threshold: 0.5, minSpeechDuration: 0.25, minSilenceDuration: LIVE_SILENCE_S, windowSize: 512 }, sampleRate: 16000, numThreads: 1, debug: false }, 60);
    const asr = new s.OfflineRecognizer({
      featConfig: { sampleRate: 16000, featureDim: 80 },
      modelConfig: { moonshine: Object.fromEntries(Object.entries(f).filter(([k]) => k !== 'tokens').map(([k, v]) => [k, join(md, v)])), tokens: join(md, f.tokens), numThreads: 2, provider: 'cpu' },
    });
    const turn = createTurn(text => reply({ t: 'voice-live', ev: 'turn', text }));
    let talking = false;
    return {
      audio(b64) {
        vad.acceptWaveform(pcmToFloat(Buffer.from(String(b64 || ''), 'base64')));
        const now = vad.isDetected();
        if (now && !talking) { reply({ t: 'voice-live', ev: 'speech' }); turn.speech(); }
        talking = now;
        while (!vad.isEmpty()) {
          const seg = vad.front();
          vad.pop();
          const st = asr.createStream();
          st.acceptWaveform({ samples: seg.samples, sampleRate: 16000 });
          asr.decode(st);
          turn.part(asr.getResult(st).text.trim());
        }
      },
      stop() { vad.flush(); turn.flush(); vad.reset(); },
    };
  }

  return { status, install, remove, dictation, speak, live };
}

/** A Doosha voice folder: the runtime folder of the Doosha repo, with its Node runner. */
/** The Doosha voices on this system: the runtime folders in the usual places. The app lists them in Settings, Voice. */
export const DOOSHA_PLACES = () => [join(homedir(), 'projects', 'doosha', 'runtime'), join(homedir(), 'doosha', 'runtime'), join(homedir(), '.local', 'share', 'mtty', 'doosha')];
export const dooshaVoices = (places = DOOSHA_PLACES()) => places.filter(isDooshaDir).map(dir => ({ name: 'Doosha', dir }));

export const isDooshaDir = d => !!d && existsSync(join(d, 'node', 'doosha-tts.mjs'));

/**
 * Pure: reads the frames of the Doosha runner from [buf] ([u8 kind][u32le length][payload]). Returns the whole frames and the
 * bytes left over for the next read.
 */
export function dooshaFrames(buf) {
  const frames = [];
  let at = 0;
  while (buf.length - at >= 5) {
    const len = buf.readUInt32LE(at + 1);
    if (buf.length - at - 5 < len) break;
    frames.push({ kind: buf[at], payload: buf.subarray(at + 5, at + 5 + len) });
    at += 5 + len;
  }
  return { frames, rest: buf.subarray(at) };
}

/** Ours: the runner stops after this long with nothing to say; the next reply starts it again (about 1.5 s). */
const DOOSHA_IDLE_MS = 5 * 60 * 1000;

/**
 * The Doosha runner: one `node doosha-tts.mjs` child for the voice folder in use (JS phonemizer and ONNX Runtime, no Python).
 * JSON lines go in; PCM frames (s16le mono 24 kHz) and events come out. A new reply cancels the one before.
 */
function createDoosha() {
  let child = null, childDir = null, ready = null, rest = Buffer.alloc(0), idle = null, nextId = 0;
  const jobs = new Map(); // id -> { out, done, fail }
  const stop = () => { if (child) { try { child.stdin.end(JSON.stringify({ op: 'quit' }) + '\n'); } catch {} child = null; childDir = null; ready = null; } };
  const arm = () => { clearTimeout(idle); idle = setTimeout(() => { if (!jobs.size) stop(); }, DOOSHA_IDLE_MS); idle.unref?.(); };

  function start(voiceDir) {
    if (child && childDir === voiceDir) return ready;
    stop();
    const p = spawn('node', [join(voiceDir, 'node', 'doosha-tts.mjs'), '--threads', '3'], { cwd: voiceDir, stdio: ['pipe', 'pipe', 'pipe'] });
    child = p; childDir = voiceDir; rest = Buffer.alloc(0);
    let err = '';
    p.stderr.on('data', d => { err = (err + d).slice(-2000); });
    ready = new Promise((resolve, reject) => {
      p.stdout.on('data', d => {
        const r = dooshaFrames(Buffer.concat([rest, d]));
        rest = Buffer.from(r.rest);
        for (const f of r.frames) {
          if (f.kind === 1) {
            const job = [...jobs.values()].find(j => j.seq === f.payload.readUInt32LE(0));
            job?.out({ pcm: Buffer.from(f.payload.subarray(4)).toString('base64'), rate: 24000, last: false });
            continue;
          }
          let e;
          try { e = JSON.parse(f.payload.toString('utf8')); } catch { continue; }
          if (e.ev === 'ready') { resolve(); continue; }
          const job = jobs.get(e.id);
          if (!job) continue;
          if (e.ev === 'start') job.seq = e.seq;
          else if (e.ev === 'done' || e.ev === 'cancelled') { jobs.delete(e.id); job.out({ pcm: '', rate: 24000, last: true }); job.done(); arm(); }
          else if (e.ev === 'error') { jobs.delete(e.id); job.fail(new Error(e.message || 'Doosha failed')); arm(); }
        }
      });
      p.on('error', reject);
      p.on('close', code => {
        if (child === p) { child = null; childDir = null; ready = null; }
        const why = new Error(err.trim().split('\n').pop() || `The Doosha voice stopped (${code})`);
        reject(why);
        for (const [id, j] of jobs) { jobs.delete(id); j.fail(why); }
      });
    });
    return ready;
  }

  async function speak(text, voiceDir, speed, out) {
    const said = sentences(String(text).slice(0, 20000)).join(' ');
    if (!said) { out({ pcm: '', rate: 24000, last: true }); return; }
    await start(voiceDir);
    for (const id of jobs.keys()) child.stdin.write(JSON.stringify({ op: 'cancel', id }) + '\n');
    const id = `s${++nextId}`;
    const rate = Math.min(Math.max(Number(speed) || 1, 0.5), 2);
    await new Promise((done, fail) => {
      jobs.set(id, { out, done, fail, seq: -1 });
      child.stdin.write(JSON.stringify({ op: 'speak', id, text: said, speed: rate }) + '\n');
    });
  }

  return { speak, stop };
}
