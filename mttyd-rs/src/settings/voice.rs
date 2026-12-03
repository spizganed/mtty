//! Offline text-to-speech for the app. Port of voice.js.
//! Speech out: a Doosha voice (the runtime folder of github.com/spizganed/doosha: `node/doosha-tts.mjs`, `data/`,
//! `model/model.onnx`), run as a child process; or a VITS or Piper model that the user picks (a folder with the .onnx file,
//! tokens.txt and espeak-ng-data), spoken by the sherpa-onnx Node package that Settings, Voice installs into the voice folder.
//! Nothing ships with the APK. Speech in is the speech service of the phone (the app); mttyd has no recognizer.
//! The two engines are JavaScript programs: the daemon starts `node` for them (a Rust daemon cannot load a Node package), the
//! same way the Node daemon started the Doosha runner.

use anyhow::{Result, anyhow, bail};
use base64::Engine;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::process::{Child, ChildStdin, Command};
use tokio::sync::{Mutex, oneshot, watch};

/// 1.13: the last line with the espeak-ng frontend that Piper voices need (2.x wants an outside phonemizer).
const PACKAGE: &str = "sherpa-onnx-node@1.13.8";
/// Ours: the runner stops after this long with nothing to say; the next reply starts it again (about 1.5 s).
const DOOSHA_IDLE: Duration = Duration::from_secs(5 * 60);

pub type Say = Arc<dyn Fn(Value) + Send + Sync>;
pub type Out = Arc<dyn Fn(Value) + Send + Sync>;

#[derive(Debug, PartialEq)]
pub struct TtsFiles {
    pub model: String,
    pub tokens: String,
    pub data_dir: Option<String>,
    pub lexicon: Option<String>,
}

/// The files of a VITS or Piper voice in `dir` (`names`: the file names in it), or an error text. Piper voices need
/// espeak-ng-data; other VITS voices may have a lexicon instead.
pub fn tts_files(dir: &str, names: &[String]) -> Result<TtsFiles, String> {
    let models: Vec<&String> = names.iter().filter(|n| n.ends_with(".onnx")).collect();
    if models.len() != 1 {
        return Err(if models.is_empty() { "The folder has no .onnx file." } else { "The folder has more than one .onnx file." }.into());
    }
    if !names.iter().any(|n| n == "tokens.txt") {
        return Err("The folder has no tokens.txt.".into());
    }
    let has = |n: &str| names.iter().any(|x| x == n);
    Ok(TtsFiles {
        model: format!("{dir}/{}", models[0]),
        tokens: format!("{dir}/tokens.txt"),
        data_dir: has("espeak-ng-data").then(|| format!("{dir}/espeak-ng-data")),
        lexicon: has("lexicon.txt").then(|| format!("{dir}/lexicon.txt")),
    })
}

/// The sentences of `text` to speak, with no Markdown marks and no code blocks.
pub fn sentences(text: &str) -> Vec<String> {
    // ```fenced code``` goes.
    let mut plain = String::new();
    let mut rest = text;
    while let Some(i) = rest.find("```") {
        plain.push_str(&rest[..i]);
        match rest[i + 3..].find("```") {
            Some(j) => {
                plain.push(' ');
                rest = &rest[i + 3 + j + 3..];
            }
            None => {
                plain.push_str(&rest[i..]);
                rest = "";
            }
        }
    }
    plain.push_str(rest);
    let plain = strip_inline_code(&plain);
    let plain = strip_links(&plain);
    let plain: String = plain.chars().filter(|c| !matches!(c, '*' | '_' | '#' | '>' | '|')).collect();
    // List marks at the start of a line.
    let plain = plain.split('\n').map(strip_list_mark).collect::<Vec<_>>().join("\n");
    // Split after . ! ? that a space follows, and at line breaks.
    let mut out = Vec::new();
    for line in plain.split('\n') {
        let chars: Vec<char> = line.chars().collect();
        let mut cur = String::new();
        let mut i = 0;
        while i < chars.len() {
            let c = chars[i];
            if c.is_whitespace() && cur.chars().last().is_some_and(|l| matches!(l, '.' | '!' | '?')) {
                out.push(std::mem::take(&mut cur));
                while i < chars.len() && chars[i].is_whitespace() {
                    i += 1;
                }
                continue;
            }
            cur.push(c);
            i += 1;
        }
        out.push(cur);
    }
    out.into_iter().map(|x| x.split_whitespace().collect::<Vec<_>>().join(" ")).filter(|x| x.chars().any(char::is_alphanumeric)).collect()
}

/// `code` becomes code.
fn strip_inline_code(s: &str) -> String {
    let mut out = String::new();
    let mut rest = s;
    while let Some(i) = rest.find('`') {
        match rest[i + 1..].find('`') {
            Some(j) => {
                out.push_str(&rest[..i]);
                out.push_str(&rest[i + 1..i + 1 + j]);
                rest = &rest[i + 2 + j..];
            }
            None => break,
        }
    }
    out.push_str(rest);
    out
}

/// [text](url) and ![alt](url) become the text.
fn strip_links(s: &str) -> String {
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        let start = if chars[i] == '!' && chars.get(i + 1) == Some(&'[') { i + 1 } else { i };
        if chars[start] == '[' {
            if let Some(close) = chars[start + 1..].iter().position(|c| *c == ']').map(|p| p + start + 1) {
                if !chars[start + 1..close].contains(&'[') && chars.get(close + 1) == Some(&'(') {
                    if let Some(end) = chars[close + 2..].iter().position(|c| *c == ')').map(|p| p + close + 2) {
                        out.extend(&chars[start + 1..close]);
                        i = end + 1;
                        continue;
                    }
                }
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

fn strip_list_mark(line: &str) -> String {
    let t = line.trim_start();
    let after = if let Some(r) = t.strip_prefix(['-', '+']) {
        Some(r)
    } else {
        let n = t.chars().take_while(char::is_ascii_digit).count();
        (n > 0).then(|| t[n..].strip_prefix('.')).flatten()
    };
    match after {
        Some(r) if r.starts_with(char::is_whitespace) => r.trim_start().to_string(),
        _ => line.to_string(),
    }
}

/// Floats in -1 to 1 as 16-bit little-endian PCM.
pub fn float_to_pcm(samples: &[f32]) -> Vec<u8> {
    let mut out = Vec::with_capacity(samples.len() * 2);
    for s in samples {
        let v = (*s as f64 * 32767.0).round().clamp(-32768.0, 32767.0) as i16;
        out.extend_from_slice(&v.to_le_bytes());
    }
    out
}

/// A Doosha voice folder: the runtime folder of the Doosha repo, with its Node runner.
pub fn is_doosha_dir(d: &str) -> bool {
    !d.is_empty() && Path::new(d).join("node/doosha-tts.mjs").exists()
}

/// The Doosha voices on this system: the runtime folders in the usual places. The app lists them in Settings, Voice.
pub fn doosha_voices(home: &Path) -> Vec<Value> {
    [home.join("projects/doosha/runtime"), home.join("doosha/runtime"), home.join(".local/share/mtty/doosha")]
        .iter()
        .map(|p| p.display().to_string())
        .filter(|d| is_doosha_dir(d))
        .map(|dir| json!({ "name": "Doosha", "dir": dir }))
        .collect()
}

/// Reads the frames of the Doosha runner from `buf` ([u8 kind][u32le length][payload]). Returns the whole frames and the bytes
/// left over for the next read.
pub fn doosha_frames(buf: &[u8]) -> (Vec<(u8, Vec<u8>)>, Vec<u8>) {
    let mut frames = Vec::new();
    let mut at = 0;
    while buf.len() - at >= 5 {
        let len = u32::from_le_bytes([buf[at + 1], buf[at + 2], buf[at + 3], buf[at + 4]]) as usize;
        if buf.len() - at - 5 < len {
            break;
        }
        frames.push((buf[at], buf[at + 5..at + 5 + len].to_vec()));
        at += 5 + len;
    }
    (frames, buf[at..].to_vec())
}

fn clamp_speed(v: &Value) -> f64 {
    v.as_f64().filter(|x| *x != 0.0).unwrap_or(1.0).clamp(0.5, 2.0)
}

fn last_line(s: &str) -> String {
    s.trim().lines().last().unwrap_or("").to_string()
}

fn tail(s: &mut String, more: &str, keep: usize) {
    s.push_str(more);
    let n = s.chars().count();
    if n > keep {
        *s = s.chars().skip(n - keep).collect();
    }
}

struct Job {
    out: Out,
    done: Option<oneshot::Sender<Result<(), String>>>,
    seq: i64,
}

struct Running {
    dir: String,
    stdin: Arc<Mutex<ChildStdin>>,
    ready: watch::Receiver<Option<Result<(), String>>>,
    _child: Arc<Mutex<Child>>,
    id: u64,
}

#[derive(Default)]
struct DState {
    running: Option<Running>,
    jobs: HashMap<String, Job>,
    next_id: u64,
    next_child: u64,
    idle_gen: u64,
}

/// The Doosha runner: one `node doosha-tts.mjs` child for the voice folder in use (JS phonemizer and ONNX Runtime, no Python).
/// JSON lines go in; PCM frames (s16le mono 24 kHz) and events come out. A new reply cancels the one before.
#[derive(Default, Clone)]
struct Doosha {
    s: Arc<StdMutex<DState>>,
}

impl Doosha {
    fn stop(&self) {
        let r = self.s.lock().unwrap().running.take();
        if let Some(r) = r {
            tokio::spawn(async move {
                let _ = r.stdin.lock().await.write_all(format!("{}\n", json!({ "op": "quit" })).as_bytes()).await;
            });
        }
    }

    fn arm(&self) {
        let gen_ = {
            let mut s = self.s.lock().unwrap();
            s.idle_gen += 1;
            s.idle_gen
        };
        let me = self.clone();
        tokio::spawn(async move {
            tokio::time::sleep(DOOSHA_IDLE).await;
            let idle = { let s = me.s.lock().unwrap(); s.idle_gen == gen_ && s.jobs.is_empty() };
            if idle {
                me.stop();
            }
        });
    }

    /// The running child for `voice_dir`, started when needed. Waits until it says ready.
    async fn start(&self, voice_dir: &str) -> Result<(Arc<Mutex<ChildStdin>>, ())> {
        let existing = {
            let s = self.s.lock().unwrap();
            s.running.as_ref().filter(|r| r.dir == voice_dir).map(|r| (r.stdin.clone(), r.ready.clone()))
        };
        let (stdin, mut ready) = match existing {
            Some(x) => x,
            None => {
                self.stop();
                let mut child = Command::new("node")
                    .arg(Path::new(voice_dir).join("node/doosha-tts.mjs"))
                    .args(["--threads", "3"])
                    .current_dir(voice_dir)
                    .stdin(Stdio::piped())
                    .stdout(Stdio::piped())
                    .stderr(Stdio::piped())
                    .kill_on_drop(true)
                    .spawn()
                    .map_err(|e| anyhow!("{e}"))?;
                let stdin = Arc::new(Mutex::new(child.stdin.take().ok_or_else(|| anyhow!("no stdin"))?));
                let mut stdout = child.stdout.take().ok_or_else(|| anyhow!("no stdout"))?;
                let mut stderr = child.stderr.take().ok_or_else(|| anyhow!("no stderr"))?;
                let (tx, rx) = watch::channel(None);
                let err_text = Arc::new(StdMutex::new(String::new()));
                {
                    let et = err_text.clone();
                    tokio::spawn(async move {
                        let mut b = [0u8; 2048];
                        while let Ok(n) = stderr.read(&mut b).await {
                            if n == 0 {
                                break;
                            }
                            tail(&mut et.lock().unwrap(), &String::from_utf8_lossy(&b[..n]), 2000);
                        }
                    });
                }
                let child_id = {
                    let mut s = self.s.lock().unwrap();
                    s.next_child += 1;
                    s.next_child
                };
                let shared = Arc::new(Mutex::new(child));
                {
                    let mut s = self.s.lock().unwrap();
                    s.running = Some(Running { dir: voice_dir.to_string(), stdin: stdin.clone(), ready: rx.clone(), _child: shared.clone(), id: child_id });
                }
                let me = self.clone();
                tokio::spawn(async move {
                    let mut rest: Vec<u8> = Vec::new();
                    let mut b = [0u8; 65536];
                    while let Ok(n) = stdout.read(&mut b).await {
                        if n == 0 {
                            break;
                        }
                        rest.extend_from_slice(&b[..n]);
                        let (frames, left) = doosha_frames(&rest);
                        rest = left;
                        for (kind, payload) in frames {
                            me.frame(kind, &payload, &tx);
                        }
                    }
                    // The child ended.
                    let code = shared.lock().await.wait().await.ok().and_then(|s| s.code());
                    {
                        let mut s = me.s.lock().unwrap();
                        if s.running.as_ref().is_some_and(|r| r.id == child_id) {
                            s.running = None;
                        }
                    }
                    let why = Some(last_line(&err_text.lock().unwrap())).filter(|l| !l.is_empty()).unwrap_or_else(|| format!("The Doosha voice stopped ({})", code.map(|c| c.to_string()).unwrap_or_else(|| "null".into())));
                    let _ = tx.send_if_modified(|v| if v.is_none() { *v = Some(Err(why.clone())); true } else { false });
                    let jobs: Vec<Job> = me.s.lock().unwrap().jobs.drain().map(|(_, j)| j).collect();
                    for mut j in jobs {
                        if let Some(d) = j.done.take() {
                            let _ = d.send(Err(why.clone()));
                        }
                    }
                });
                (stdin, rx)
            }
        };
        loop {
            if let Some(r) = ready.borrow().clone() {
                return r.map(|_| (stdin.clone(), ())).map_err(|e| anyhow!("{e}"));
            }
            if ready.changed().await.is_err() {
                bail!("The Doosha voice stopped");
            }
        }
    }

    fn frame(&self, kind: u8, payload: &[u8], ready: &watch::Sender<Option<Result<(), String>>>) {
        if kind == 1 {
            if payload.len() < 4 {
                return;
            }
            let seq = u32::from_le_bytes([payload[0], payload[1], payload[2], payload[3]]) as i64;
            let out = self.s.lock().unwrap().jobs.values().find(|j| j.seq == seq).map(|j| j.out.clone());
            if let Some(out) = out {
                out(json!({ "pcm": base64::engine::general_purpose::STANDARD.encode(&payload[4..]), "rate": 24000, "last": false }));
            }
            return;
        }
        let Ok(e) = serde_json::from_slice::<Value>(payload) else { return };
        let ev = e.get("ev").and_then(Value::as_str).unwrap_or("");
        if ev == "ready" {
            let _ = ready.send(Some(Ok(())));
            return;
        }
        let id = e.get("id").and_then(Value::as_str).unwrap_or("").to_string();
        match ev {
            "start" => {
                if let Some(j) = self.s.lock().unwrap().jobs.get_mut(&id) {
                    j.seq = e.get("seq").and_then(Value::as_i64).unwrap_or(-1);
                }
            }
            "done" | "cancelled" => {
                let job = self.s.lock().unwrap().jobs.remove(&id);
                if let Some(mut j) = job {
                    (j.out)(json!({ "pcm": "", "rate": 24000, "last": true }));
                    if let Some(d) = j.done.take() {
                        let _ = d.send(Ok(()));
                    }
                    self.arm();
                }
            }
            "error" => {
                let job = self.s.lock().unwrap().jobs.remove(&id);
                if let Some(mut j) = job {
                    if let Some(d) = j.done.take() {
                        let _ = d.send(Err(e.get("message").and_then(Value::as_str).filter(|m| !m.is_empty()).unwrap_or("Doosha failed").to_string()));
                    }
                    self.arm();
                }
            }
            _ => {}
        }
    }

    async fn speak(&self, text: &str, voice_dir: &str, speed: &Value, out: Out) -> Result<()> {
        let said = sentences(&text.chars().take(20000).collect::<String>()).join(" ");
        if said.is_empty() {
            out(json!({ "pcm": "", "rate": 24000, "last": true }));
            return Ok(());
        }
        let (stdin, _) = self.start(voice_dir).await?;
        let (id, old) = {
            let mut s = self.s.lock().unwrap();
            s.next_id += 1;
            (format!("s{}", s.next_id), s.jobs.keys().cloned().collect::<Vec<_>>())
        };
        {
            let mut w = stdin.lock().await;
            for o in old {
                w.write_all(format!("{}\n", json!({ "op": "cancel", "id": o })).as_bytes()).await?;
            }
        }
        let (tx, rx) = oneshot::channel();
        self.s.lock().unwrap().jobs.insert(id.clone(), Job { out, done: Some(tx), seq: -1 });
        stdin.lock().await.write_all(format!("{}\n", json!({ "op": "speak", "id": id, "text": said, "speed": clamp_speed(speed) })).as_bytes()).await?;
        rx.await.map_err(|_| anyhow!("The Doosha voice stopped"))?.map_err(|e| anyhow!("{e}"))
    }
}

/// The helper that speaks with the sherpa-onnx package: the files and the sentences come on stdin as JSON, one JSON line with
/// the PCM of each sentence goes out.
const SHERPA_RUN: &str = r#"
const { createRequire } = require('node:module');
const [pkgDir, speed] = process.argv.slice(1);
let input = '';
process.stdin.on('data', d => { input += d; }).on('end', () => {
  const { files, parts } = JSON.parse(input);
  const sherpa = createRequire(pkgDir + '/package.json')('sherpa-onnx-node');
  const tts = new sherpa.OfflineTts({ model: { vits: { model: files.model, tokens: files.tokens, dataDir: files.dataDir || '', lexicon: files.lexicon || '' }, numThreads: 2, provider: 'cpu' }, maxNumSentences: 1 });
  parts.forEach((part, i) => {
    const audio = tts.generate({ text: part, sid: 0, speed: Number(speed) });
    const pcm = Buffer.alloc(audio.samples.length * 2);
    for (let k = 0; k < audio.samples.length; k++) pcm.writeInt16LE(Math.max(-32768, Math.min(32767, Math.round(audio.samples[k] * 32767))), k * 2);
    process.stdout.write(JSON.stringify({ pcm: pcm.toString('base64'), rate: audio.sampleRate, last: i === parts.length - 1 }) + '\n');
  });
});
"#;

struct VoiceState {
    installing: Option<String>,
}

/// The speech engine of one mttyd. `dir`: the folder of the package. `say` sends a message to every app.
pub struct Voice {
    dir: PathBuf,
    home: PathBuf,
    say: Say,
    doosha: Doosha,
    st: StdMutex<VoiceState>,
}

impl Voice {
    pub fn new(dir: PathBuf, home: PathBuf, say: Say) -> Arc<Voice> {
        Arc::new(Voice { dir, home, say, doosha: Doosha::default(), st: StdMutex::new(VoiceState { installing: None }) })
    }

    fn package_ready(&self) -> bool {
        self.dir.join("node_modules/sherpa-onnx-node/package.json").exists()
    }

    pub fn status(&self) -> Value {
        json!({ "t": "voice-status", "ready": self.package_ready(), "installing": self.st.lock().unwrap().installing, "bytes": self.size(), "voices": doosha_voices(&self.home) })
    }

    /// Installs the sherpa-onnx package (Piper and VITS voices need it; Doosha does not). Every app gets `voice-status` at each step.
    pub async fn install(self: &Arc<Self>) {
        if self.st.lock().unwrap().installing.is_some() {
            return;
        }
        let res: Result<()> = async {
            std::fs::create_dir_all(&self.dir)?;
            if !self.package_ready() {
                self.st.lock().unwrap().installing = Some("Installing the speech engine (about 40 MB)".into());
                (self.say)(self.status());
                let out = Command::new("npm")
                    .args(["install", "--prefix"])
                    .arg(&self.dir)
                    .args(["--no-audit", "--no-fund", "--silent", PACKAGE])
                    .current_dir(&self.dir)
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::piped())
                    .output()
                    .await
                    .map_err(|e| anyhow!("{e}"))?;
                if !out.status.success() {
                    let err = String::from_utf8_lossy(&out.stderr);
                    let tail: String = err.chars().rev().take(2000).collect::<Vec<_>>().into_iter().rev().collect();
                    bail!("{}", Some(last_line(&tail)).filter(|l| !l.is_empty()).unwrap_or_else(|| format!("npm failed ({})", out.status.code().map(|c| c.to_string()).unwrap_or_else(|| "null".into()))));
                }
            }
            Ok(())
        }
        .await;
        self.st.lock().unwrap().installing = None;
        match res {
            Ok(()) => (self.say)(self.status()),
            Err(e) => {
                let mut s = self.status();
                s["error"] = json!(format!("The install failed: {e}"));
                (self.say)(s);
            }
        }
    }

    pub fn remove(&self) {
        let _ = std::fs::remove_dir_all(&self.dir);
        (self.say)(self.status());
    }

    /// Speaks `text` with the voice in `voice_dir`, one sentence at a time: `out` gets { pcm (base64, 16-bit mono), rate, last }
    /// for each.
    pub async fn speak(&self, text: &str, voice_dir: &str, speed: &Value, out: Out) -> Result<()> {
        if is_doosha_dir(voice_dir) {
            return self.doosha.speak(text, voice_dir, speed, out).await;
        }
        if !self.package_ready() {
            bail!("Install the speech engine first (Settings, Voice).");
        }
        let names = std::fs::read_dir(voice_dir).map_err(|_| anyhow!("No such folder: {voice_dir}"))?.filter_map(|e| e.ok()).map(|e| e.file_name().to_string_lossy().into_owned()).collect::<Vec<_>>();
        let f = tts_files(voice_dir, &names).map_err(|e| anyhow!("{e}"))?;
        let parts = sentences(&text.chars().take(20000).collect::<String>());
        if parts.is_empty() {
            out(json!({ "pcm": "", "rate": 16000, "last": true }));
            return Ok(());
        }
        let mut child = Command::new("node")
            .args(["-e", SHERPA_RUN, "--"])
            .arg(&self.dir)
            .arg(clamp_speed(speed).to_string())
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .kill_on_drop(true)
            .spawn()?;
        let input = json!({ "files": { "model": f.model, "tokens": f.tokens, "dataDir": f.data_dir, "lexicon": f.lexicon }, "parts": parts }).to_string();
        let mut stdin = child.stdin.take().ok_or_else(|| anyhow!("no stdin"))?;
        stdin.write_all(input.as_bytes()).await?;
        drop(stdin);
        let mut lines = BufReader::new(child.stdout.take().ok_or_else(|| anyhow!("no stdout"))?).lines();
        let mut errs = child.stderr.take().ok_or_else(|| anyhow!("no stderr"))?;
        let err_task = tokio::spawn(async move {
            let mut s = String::new();
            let _ = errs.read_to_string(&mut s).await;
            s
        });
        while let Some(line) = lines.next_line().await? {
            if let Ok(v) = serde_json::from_str::<Value>(&line) {
                out(v);
            }
        }
        let status = child.wait().await?;
        if !status.success() {
            let e = err_task.await.unwrap_or_default();
            bail!("{}", Some(last_line(&e)).filter(|l| !l.is_empty()).unwrap_or_else(|| "The speech engine failed".into()));
        }
        Ok(())
    }

    /// The size of the installed engine in bytes.
    fn size(&self) -> u64 {
        fn walk(d: &Path) -> u64 {
            let mut total = 0;
            for n in crate::util::safe_list(d) {
                let p = d.join(n);
                if let Ok(m) = std::fs::metadata(&p) {
                    total += if m.is_dir() { walk(&p) } else { m.len() };
                }
            }
            total
        }
        walk(&self.dir)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn v(l: &[&str]) -> Vec<String> {
        l.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn sentences_have_no_markdown_marks_or_code_blocks_and_split_at_sentence_ends_and_lines() {
        assert_eq!(sentences("Done. See **file.kt**!\n```js\nx()\n```\n- [link](http://a) next"), v(&["Done.", "See file.kt!", "link next"]));
        assert!(sentences("```only code```").is_empty());
    }

    #[test]
    fn tts_files_one_onnx_and_tokens_and_espeak_data_when_there() {
        let ok = tts_files("/v", &v(&["me.onnx", "tokens.txt", "espeak-ng-data", "me.onnx.json"])).unwrap();
        assert_eq!(ok, TtsFiles { model: "/v/me.onnx".into(), tokens: "/v/tokens.txt".into(), data_dir: Some("/v/espeak-ng-data".into()), lexicon: None });
        assert!(tts_files("/v", &v(&["tokens.txt"])).is_err());
        assert!(tts_files("/v", &v(&["a.onnx", "b.onnx", "tokens.txt"])).is_err());
        assert!(tts_files("/v", &v(&["a.onnx"])).is_err());
    }

    #[test]
    fn float_to_pcm_writes_16_bit_little_endian_samples_clamped() {
        let b = float_to_pcm(&[0.0, 0.5, -1.0, 2.0]);
        let at = |i: usize| i16::from_le_bytes([b[i * 2], b[i * 2 + 1]]);
        assert_eq!([at(0), at(1), at(2), at(3)], [0, 16384, -32767, 32767]);
    }

    #[test]
    fn doosha_frames_reads_whole_frames_and_keeps_the_rest() {
        let frame = |kind: u8, payload: &[u8]| {
            let mut h = vec![kind];
            h.extend_from_slice(&(payload.len() as u32).to_le_bytes());
            h.extend_from_slice(payload);
            h
        };
        let a = frame(2, br#"{"ev":"ready"}"#);
        let b = frame(1, &[1, 0, 0, 0, 9, 9]);
        let all = [a.clone(), b].concat();
        let (frames, rest) = doosha_frames(&all[..a.len() + 3]);
        assert_eq!(frames.len(), 1);
        assert_eq!(frames[0].0, 2);
        assert_eq!(rest.len(), 3);
        let (frames2, _) = doosha_frames(&[rest, all[a.len() + 3..].to_vec()].concat());
        assert_eq!(frames2.len(), 1);
        assert_eq!(frames2[0].1, [1, 0, 0, 0, 9, 9]);
    }
}
