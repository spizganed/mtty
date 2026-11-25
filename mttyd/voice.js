// Offline speech for the app: sherpa-onnx (github.com/k2-fsa/sherpa-onnx, Apache-2.0) in the Linux system, through its
// Node package. Nothing ships with the APK: Settings, Voice installs the package and a speech model into VOICE_DIR.
// Speech in: the app sends 16 kHz 16-bit mono audio (`voice-audio`), mttyd answers the words so far (`voice-text`).
// Speech out: a VITS or Piper model that the user picks (a folder with the .onnx file, tokens.txt and espeak-ng-data).
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, rmSync, renameSync, statSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join } from 'node:path';

// 1.13: the last line with the espeak-ng frontend that Piper voices need (2.x wants an outside phonemizer).
const PACKAGE = 'sherpa-onnx-node@1.13.8';

/** The speech-in models that Settings offers. The first is the default. Each file comes from Hugging Face. */
export const STT_MODELS = {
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
export function createVoice(dir, say) {
  const modelDir = id => join(dir, 'models', id);
  let installing = null, recognizer = null, recognizerId = null, tts = null, ttsDir = null;
  const sherpa = () => createRequire(join(dir, 'package.json'))('sherpa-onnx-node');
  const packageReady = () => existsSync(join(dir, 'node_modules', 'sherpa-onnx-node', 'package.json'));
  const modelReady = id => STT_MODELS[id] && Object.values(STT_MODELS[id].files).every(f => existsSync(join(modelDir(id), f)));

  const status = () => ({
    t: 'voice-status', ready: packageReady() && modelReady('en-20M'), installing,
    models: Object.entries(STT_MODELS).map(([id, m]) => ({ id, label: m.label, size: m.size, installed: modelReady(id) })),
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
      const files = Object.values(m.files);
      for (const [i, f] of files.entries()) {
        if (existsSync(join(modelDir(id), f))) continue;
        step(`Downloading the speech model (${i + 1} of ${files.length})`);
        const part = join(modelDir(id), `${f}.part`);
        await run('curl', ['-fsSL', '--retry', '3', '-o', part, `https://huggingface.co/${m.repo}/resolve/main/${f}`]);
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

  return { status: () => ({ ...status(), bytes: size() }), install, remove, dictation, speak };
}
