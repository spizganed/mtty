// The pure parsers of mttyd: a screen text or a transcript line as chat items, a prompt or usage.
// No state, no native modules: the tests run on any machine with `node --test mttyd/parsers.test.js`.
import { agyScheduleInput, toolInput, toolName } from './tools.js';
import { readFileSync } from 'node:fs';

const MAX_FIELD = 4000;
export const cut = s => (s.length > MAX_FIELD ? s.slice(0, MAX_FIELD) + '\n…' : s);

// Claude Code: "Enter to confirm". Codex: "Press enter to confirm or esc to cancel" and "Press esc to go back".
export const PROMPT_FOOT = /enter to confirm|esc to cancel|esc to go back/i;
// The selected option: Claude Code marks it with ❯, Codex with › (and > on its sign-in menu).
export const SELECTOR = '[❯›>]';
// Logo art and the banner on the screen: block characters, or lines of only dots and stars.
export const ART = /[█▓▒░▀▄▌▐▖▗▘▝▚▞▙▛▜▟▮■▪]|^[\s.*·•]+$|^[.*·•\s]{3,}[^\w]*$|^Welcome to Claude Code/;
export const indent = line => line.search(/\S/);

/** Joins the lines that the screen width cut: a line near the longest length goes on in the next one. */
export function joinWrapped(list, width, lens = list.map(x => x.length)) {
  const out = [];
  list.forEach((raw, i) => {
    const l = raw.trim(), prev = { length: lens[i - 1] };
    // The terminal cuts a row that fills the whole width anywhere, even in a word, and goes on at column 0. Claude Code
    // wraps at a word and indents its next row. So: a full row and a next row at column 0 join with no space.
    if (i && prev.length >= width - 14) out[out.length - 1] += (prev.length >= width && /^\S/.test(raw) ? '' : ' ') + l;
    else out.push(l);
  });
  return out;
}

/**
 * A prompt on the agent screen: the question, the detail, the options and the selected one.
 * The options are the lines at one indent around the "❯" line, above a foot line such as "Esc to cancel".
 * Returns { question, detail, options, selected } or null.
 */
export function parsePrompt(text) {
  const lines = text.split('\n').map(l => l.trimEnd());
  let foot = -1;
  for (let i = lines.length - 1; i >= 0 && foot < 0; i--) if (PROMPT_FOOT.test(lines[i])) foot = i;
  if (foot < 0) {
    // Some menus (the login and theme choices) have no foot line: a "❯ 1." or "❯ ✔" option marks them.
    let end = lines.length;
    while (end > 0 && !lines[end - 1].trim()) end--;
    for (let i = end - 1; i >= Math.max(0, end - 40); i--) if (new RegExp(`^\\s*${SELECTOR}\\s+(?:\\d+\\.|[✔✓])\\s+\\S`).test(lines[i])) { foot = end; break; }
    // A screen that waits for Enter (login done, security notes) gets one Continue button.
    const c = lines.findLastIndex(l => /Press Enter to continue/i.test(l));
    if (foot < 0 && c >= 0 && c >= end - 3) return continuePrompt(lines, c);
  }
  if (foot < 0) return null;
  let sel = -1;
  for (let i = foot - 1; i >= Math.max(0, foot - 40) && sel < 0; i--) if (new RegExp(`^\\s*${SELECTOR}\\s+\\S`).test(lines[i])) sel = i;
  if (sel < 0) return null;
  const mark = lines[sel].match(/[❯›>]\s*(?:[✔✓]\s*)?/);
  const col = lines[sel].search(/[❯›>]/) + mark[0].length;
  const isOption = l => l.trim() && (indent(l) === col || (/^\s*[❯›✔✓]/.test(l) && l.search(/[❯›✔✓]/) < col));
  // The first option above the selected line, then every option and its wrapped lines down to the foot.
  // Codex lines of text sit at the option indent: there only the numbered lines are options, and deeper lines continue them.
  const numbered = !lines[sel].includes('❯') && /^\s*[›>]\s*\d+\.\s/.test(lines[sel]);
  const isNumbered = l => /^\s*(?:[›>]\s*)?\d+\.\s/.test(l);
  const optionLine = l => (numbered ? isNumbered(l) : isOption(l));
  let top = sel;
  for (let i = sel - 1; i >= 0; i--) {
    if (optionLine(lines[i])) top = i;
    else if (numbered ? false : (!lines[i].trim() || indent(lines[i]) < col)) break;
  }
  const options = [];
  let selected = 0;
  for (let i = top; i < foot; i++) {
    const l = lines[i];
    if (!l.trim()) continue;
    if (optionLine(l)) {
      if (i === sel) selected = options.length;
      options.push(l.replace(/^\s*(?:[❯›>]\s*)?(?:[✔✓]\s*)?/, '').replace(/^\d+\.\s+/, '').replace(/\s+\([a-z]+\)$/, ''));
    } else if (numbered) {
      continue; // the description under a Codex option: the pane wraps it without the indent, so it is not kept
    } else if (indent(l) > col && options.length) {
      options[options.length - 1] += ' ' + l.trim();
    } else break;
  }
  // The question is the text line above the options; the detail is the text above it, up to a rule line.
  const above = [];
  for (let i = top - 1; i >= 0 && above.length < 12; i--) {
    const l = lines[i].trim().replace(/^│\s*|\s*│$/g, '');
    if (/^─{8,}/.test(l)) break;
    if (l && !/^╌{8,}/.test(l) && !ART.test(l)) above.unshift(l);
  }
  if (!options.length) return null;
  const para = joinWrapped(above, Math.max(0, ...lines.map(l => l.length)));
  const q = para.findLastIndex(l => /[?:]$/.test(l) || /^(Choose|Select|Pick)\b/.test(l));
  const question = q >= 0 ? para.splice(q, 1)[0] : '';
  return { question, detail: para.slice(-6).join('\n'), options, selected };
}

/** A screen that waits for Enter ("Press Enter to continue"): the text above it, and one Continue button. */
export function continuePrompt(lines, c) {
  const own = lines[c].replace(/\s*Press Enter to continue.*$/i, '').trim();
  const raw = [];
  for (let i = c - 1; i >= 0 && raw.length < 24; i--) {
    const l = lines[i].trim();
    if (ART.test(l)) break;
    if (l) raw.unshift(l);
  }
  const text = joinWrapped(raw, Math.max(0, ...lines.map(l => l.length)));
  const head = own ? -1 : text.findIndex(l => /:$/.test(l));
  const question = own || (head >= 0 ? text[head] : '');
  const detail = (head >= 0 ? text.slice(head + 1) : text).join('\n');
  return { question, detail, options: ['Continue'], selected: 0 };
}

/**
 * The "What's new in 2.x" dialog that OpenCode 2 shows after an update. It covers the prompt until Esc: one Close button.
 * Returns a prompt with `escape: true` (the answer sends Esc, not Enter), or null.
 */
export function opencodeNews(text) {
  const lines = text.split('\n');
  // A narrow window wraps the title: "esc" can sit on the next line.
  const i = lines.findIndex((l, k) => /What's new in [\d.]+(?:\s+esc)?\s*$/.test(l) && (/\sesc\s*$/.test(l) || lines[k + 1]?.trim() === 'esc'));
  if (i < 0) return null;
  const detail = [];
  for (let j = i + 1; j < lines.length && detail.length < 10; j++) {
    if (lines[j].includes('┃')) break; // the prompt box starts under the dialog text
    const t = lines[j].trim();
    if (t && t !== 'esc') detail.push(t);
  }
  return { question: lines[i].replace(/\s+esc\s*$/, '').trim(), detail: detail.join('\n'), options: ['Close'], selected: 0, escape: true };
}

/**
 * The state of a device-code sign-in (AGENT_LOGIN in server.js) from its screen: the link and the code, the end, or a wait.
 * The command ends with the line "[exit <code>]". The code is the first group of letters and digits with a dash ("ABCD-1234"),
 * so a word with a dash in the text ("device-code") is no code: it needs a digit or only capitals.
 */
export function deviceLoginState(text) {
  const lines = text.split('\n').map(l => l.replace(/\x1b\[[0-9;]*m/g, '').replace(/\s+$/, ''));
  const exit = lines.findLast(l => /^\[exit \d+\]$/.test(l));
  if (exit) {
    const said = lines.filter(l => l.trim() && !/^\[exit/.test(l));
    const why = said.slice(-2).join(' ').trim();
    // A wizard that the user left (Hermes: an empty key, Cancel, Skip) ends with code 0 too: nothing changed.
    if (exit === '[exit 0]' && /^\s*(Cancelled|Canceled|No change)\.?\s*$/i.test(said.at(-1) || '')) return { kind: 'error', text: 'Cancelled. Nothing changed.' };
    // [C]lear of a saved key: the key is gone, and no provider is set up.
    if (exit === '[exit 0]' && /^\s*API key cleared\./.test(said.at(-1) || '')) return { kind: 'error', text: 'The API key is removed. Sign in again to pick a provider.' };
    // Hermes names the model and the provider that it uses now: the page shows them.
    const set = said.findLast(l => /Default model set to: /.test(l))?.trim().match(/Default model set to: (.+?) \(via (.+)\)\s*$/);
    if (exit === '[exit 0]') return { kind: 'done', text: set ? `Hermes uses ${set[1]} through ${set[2]}` : 'Signed in' };
    return { kind: 'error', text: why || 'The sign-in did not finish' };
  }
  const at = lines.findIndex(l => /https:\/\//.test(l));
  if (at < 0) return { kind: 'wait' };
  // A screen app (agy) breaks a long link into lines of its own: the next lines with no space inside belong to it.
  let url = lines[at].match(/https:\/\/[^\s"'<>)]+/)[0];
  for (let i = at + 1; i < lines.length && /^\s*\S+$/.test(lines[i]); i++) {
    url += lines[i].trim();
  }
  const code = text.match(/\b(?=[A-Z0-9-]*\d|[A-Z-]+\b)[A-Z0-9]{3,}(?:-[A-Z0-9]{3,})+\b/)?.[0] || null;
  // input: the screen asks for a code from the page (Antigravity), so the app shows a field for it.
  return { kind: 'link', url: url.replace(/[.,;]+$/, ''), code, input: /paste the authorization code/i.test(text) ? 'code' : null };
}

export function ocAuthState(text) {
  const lines = text.split('\n').map(l => l.replace(/\s+$/, ''));
  const exit = lines.findLast(l => /^\[exit \d+\]$/.test(l));
  const failure = lines.findLast(l => /^■\s+/.test(l));
  if (exit) {
    const ok = exit === '[exit 0]' && !failure;
    return { kind: ok ? 'done' : 'error', text: ok ? 'Connected' : (failure || 'The sign-in did not finish').replace(/^■\s+/, '') };
  }
  const q = lines.findLastIndex(l => /^◆\s+/.test(l));
  if (q >= 0) {
    const title = lines[q].replace(/^◆\s+/, '');
    const options = [];
    let selected = 0;
    for (const l of lines.slice(q + 1)) {
      const m = l.match(/^│\s+([●○◻◼])\s+(.*)$/);
      if (!m) continue;
      if (m[1] === '●' || m[1] === '◼') selected = options.length;
      options.push(m[2].trim());
    }
    if (options.length) return { kind: 'choice', title, options, selected };
    return { kind: 'text', title, secret: /key|token|secret|password/i.test(title) };
  }
  const url = lines.map(l => l.match(/https?:\/\/\S+/)?.[0]).find(Boolean);
  if (url) {
    const code = text.match(/Enter code:\s*([A-Z0-9-]{4,})/)?.[1];
    const hint = lines.find(l => /Complete authorization|Waiting for authorization/.test(l))?.replace(/^[●◇]\s+/, '');
    return { kind: 'link', url, code, hint: hint || null };
  }
  return { kind: 'wait' };
}

// The spinner frames of a working Claude Code window: "* Discombobulating… (1m 44s · ↓ 5.9k tokens)".
// The frame changes many times a second: the asterisk is one of them, so the busy check must know it too.
export const SPINNER_FRAME = '·✢✳✶✻✽*';
// A screen that works: a spinner frame with its word, a braille frame, or the Codex "Working (3s" line.
// The first frames of a turn have no timer yet ("✻ Considering…"): the word with no parenthesis counts too.
export const SPINNER = new RegExp(`⠋|⠙|⠹|⠸|⠼|⠴|⠦|⠧|⠇|⠏|Working\\.\\.\\.|Working \\(\\d+[ms]|^[ \\t]*[${SPINNER_FRAME}]\\s+\\p{L}+…\\s*(?:\\(|$)`, 'mu');
/**
 * The retry line of a Claude Code screen ("⎿  API Error (Connection error.) · Retrying in 5 seconds… (attempt 3/10)"),
 * as one short line for the app: "Retrying 3/10: Connection error · next try in 5 s". Null when the screen has none.
 */
export function retryLine(text) {
  const flat = String(text || '').replace(/\s*\n\s*/g, ' ');
  const m = [...flat.matchAll(/API Error(?: \((.+?)\))?[^·\n]*·\s*Retrying in (\d+) seconds?…?\s*\(attempt (\d+)\/(\d+)\)/g)].pop();
  if (!m) return null;
  const cause = (m[1] || '').replace(/\.$/, '').trim();
  return `Retrying ${m[3]}/${m[4]}${cause ? `: ${cause}` : ''} · next try in ${m[2]} s`;
}

/**
 * The text in the input box at the foot of a Claude Code screen, or null when the box is empty.
 * The box is the "❯" line and the lines under it, above the last rule line.
 */
export function inputBox(text) {
  const lines = text.split('\n').map(l => l.trimEnd());
  let foot = lines.findLastIndex(l => /^\s*[─━]{20,}\s*$/.test(l));
  if (foot < 0) foot = lines.length;
  let start = -1;
  for (let i = foot - 1; i >= 0; i--) if (/^\s*❯/.test(lines[i])) { start = i; break; }
  if (start < 0) return null;
  const out = [lines[start].replace(/^\s*❯\s?/, '')];
  for (let i = start + 1; i < foot; i++) out.push(lines[i].trim());
  return out.join('\n').trim() || null;
}

/**
 * The suggestion that Claude Code shows in its empty input box after a reply: dimmed text after the "❯" mark.
 * [rows] is parseStyled output (rows of runs). Typed text is never dim, so a line with any text that is not dim gives null.
 * The example prompt of an empty window ('Try "fix typecheck errors"') is a hint, not a suggestion: null too.
 */
export function ghostSuggestion(rows) {
  for (let i = rows.length - 1; i >= 0; i--) {
    const row = rows[i];
    const text = row.map(r => r.text).join('');
    if (!/^\s*❯/.test(text)) continue;
    // The runs after the mark: all of them dim, or there is no suggestion.
    let seen = false;
    const rest = [];
    for (const r of row) {
      let t = r.text;
      if (!seen) {
        const k = t.indexOf('❯');
        if (k < 0) continue;
        seen = true;
        t = t.slice(k + 1);
      }
      if (t.trim()) rest.push({ t, dim: r.dim === true });
    }
    if (!rest.length || !rest.every(x => x.dim)) return null;
    const s = rest.map(x => x.t).join('').trim();
    // "Press up to edit queued messages" is the hint of a box with queued messages: no suggestion either.
    return s && !/^Try "|^Press up to edit queued/.test(s) ? s : null;
  }
  return null;
}

// The model pill of an OpenCode window: the model that the prompt footer shows ("Build · GPT-6 Luna OpenCode Go"),
// for a window that has no message yet. `names` maps "provider/model" to the name on the screen.
export function ocFooterModel(text, names = new Map()) {
  const line = text.split('\n').find(l => /^\s*┃\s+(?:Build|Plan)\s+·\s+/.test(l));
  if (!line) return null;
  let name = line.replace(/^\s*┃\s+(?:Build|Plan)\s+·\s+/, '').trim();
  // With an effort set the footer reads "Claude Haiku 5.5 · high".
  let effort = null;
  const v = name.match(/\s+·\s+(none|low|medium|high|xhigh|max)$/);
  if (v) { effort = v[1]; name = name.slice(0, -v[0].length).trim(); }
  let label = null;
  for (const l of Object.values(OC_PROVIDER_LABEL).sort((a, b) => b.length - a.length)) {
    if (name.endsWith(` ${l}`)) { label = l; name = name.slice(0, -l.length - 1).trim(); break; }
  }
  const entry = [...names].find(([id, n]) => n === name && (!label || OC_PROVIDER_LABEL[id.split('/')[0]] === label));
  return { modelId: entry?.[0] || null, model: name, effort };
}

export const OC_PROVIDER_LABEL = { 'opencode-go': 'OpenCode Go', opencode: 'OpenCode' };

// OpenCode keeps its sessions in SQLite. `opencode session export <id>` gives a JSON document we can turn into chat items.
// A text that is a whole JSON string loses its quotes; a text with other quotes stays as it is.
const unquote = s => { if (!/^"[\s\S]*"$/.test(s)) return s; try { const v = JSON.parse(s); return typeof v === 'string' ? v : s; } catch { return s; } };
// [done]: only the text and the thinking of finished replies. Chat only streams the reply that grows (a live item), and a
// half reply from the database would show twice.
export function opencodeItems(data, { done = false } = {}) {
  const items = [];
  for (const m of data.messages || []) {
    if (m.type === 'user') {
      // An attached image: the app loads the file from its path.
      (m.files || []).forEach((f, i) => {
        const path = f.source?.uri?.startsWith('file://') ? decodeURIComponent(f.source.uri.slice(7)) : null;
        if (path && /^image\//.test(f.mime || '')) items.push({ id: `${m.id}.img${i}`, kind: 'image', src: path, ts: m.time?.created });
      });
      if (m.text) items.push({ id: m.id, kind: 'user', text: unquote(String(m.text)), ts: m.time?.created });
    } else if (m.type === 'assistant') {
      const growing = done && !m.time?.completed;
      m.content?.forEach((c, i) => {
        if (c.type === 'reasoning' && c.text?.trim() && !growing) items.push({ id: c.id || `${m.id}.r${i}`, kind: 'thinking', text: cut(c.text), ts: m.time?.created });
        else if (c.type === 'text' && c.text?.trim() && !growing) items.push({ id: c.id || (i ? `${m.id}.t${i}` : m.id), kind: 'text', text: c.text, ts: m.time?.created });
        else if (c.type === 'tool') {
          const name = toolName('opencode', c.name);
          const input = toolInput(name, c.state?.input || {});
          const fields = Object.fromEntries(Object.entries(input).map(([k, v]) => [k, typeof v === 'string' ? cut(v) : JSON.stringify(v)]));
          items.push({ id: c.id, kind: 'tool', name, input: fields, ts: c.time?.created || m.time?.created });
          const resultText = (c.state?.content || []).map(x => x.text).filter(Boolean).join('\n');
          if (resultText) items.push({ id: `${c.id}.result`, kind: 'result', tool: c.id, error: c.state?.status !== 'completed', text: cut(resultText), images: [], ts: c.time?.completed || m.time?.completed });
        }
      });
    }
  }
  return items;
}

// Reader: the Codex rollout JSONL (~/.codex/sessions/Y/M/D/rollout-*.jsonl) as chat items. Codex names its tools exec_command, shell and apply_patch.
export const CODEX_HIDDEN = /^\s*<(environment_context|user_instructions|turn_aborted|permissions)|^# AGENTS\.md/;
export function codexCommandText(args) {
  let a = args;
  if (typeof a === 'string') { try { a = JSON.parse(a); } catch { return a; } }
  const c = a?.cmd ?? a?.command;
  return Array.isArray(c) ? c.join(' ').replace(/^(?:bash|sh) -lc /, '') : String(c ?? '');
}
// An apply_patch body as one Edit: the removed lines and the added lines.
export function codexPatch(input) {
  const files = [...input.matchAll(/^\*\*\* (?:Update|Add|Delete) File: (.+)$/gm)].map(m => m[1]);
  const old = [], add = [];
  for (const l of input.split('\n')) {
    if (l.startsWith('+') && !l.startsWith('+++')) add.push(l.slice(1));
    else if (l.startsWith('-') && !l.startsWith('---')) old.push(l.slice(1));
  }
  return { file_path: files.join(', '), old_string: cut(old.join('\n')), new_string: cut(add.join('\n')) };
}
/** The tool name without a namespace ("multi_agent.spawn_agent" -> "spawn_agent"). */
const codexBaseName = name => String(name ?? '').split(/[.:/]|__/).pop();

/** The thread id of the subagent that the spawn_agent call [tool] started: its output is { agent_id, nickname }. Null: none yet. */
export function codexSpawnId(lines, tool) {
  for (const line of lines) {
    if (!line.includes(tool) || !line.includes('function_call_output')) continue;
    let e;
    try { e = JSON.parse(line); } catch { continue; }
    const p = e?.payload;
    if (e?.type !== 'response_item' || p?.type !== 'function_call_output' || p.call_id !== tool) continue;
    let out = p.output;
    if (Array.isArray(out)) out = out.map(c => c?.text || '').join('');
    if (out && typeof out === 'object' && typeof out.content === 'string') out = out.content;
    try { const j = typeof out === 'string' ? JSON.parse(out) : out; if (typeof j?.agent_id === 'string' && /^[\w-]{1,100}$/.test(j.agent_id)) return { id: j.agent_id, nickname: typeof j.nickname === 'string' ? j.nickname : null }; } catch {}
    return null;
  }
  return null;
}

/** True when the last turn of a Codex rollout has ended (its last task event is task_complete or turn_aborted). */
export function codexDone(lines) {
  for (let i = lines.length - 1; i >= 0; i--) {
    const l = lines[i];
    if (!l.includes('"event_msg"')) continue;
    let e;
    try { e = JSON.parse(l); } catch { continue; }
    const t = e?.payload?.type;
    if (t === 'task_complete' || t === 'turn_aborted') return true;
    if (t === 'task_started') return false;
  }
  return false;
}

export function codexItems(line) {
  let e;
  try { e = JSON.parse(line); } catch { return []; }
  if (!e || typeof e !== 'object') return [];
  const ts = e.timestamp ? Date.parse(e.timestamp) : undefined;
  const p = e.payload || {};
  if (e.type === 'event_msg' && p.type === 'error') return [{ id: `err.${ts}`, kind: 'error', text: cut(p.message || 'Codex reported an error'), ts }];
  if (e.type !== 'response_item') return [];
  const id = p.id || p.call_id || `${e.type}.${ts}`;
  if (p.type === 'message') {
    // An attached image comes as <image name=[Image #1] path="/x.png"> and </image> around the image block: show the file.
    const pics = [];
    const parts = (p.content || []).map(c => c.text || '').filter(t => {
      const m = p.role === 'user' && t.match(/^<image\b[^>]*\bpath="([^"]+)"[^>]*>$/);
      if (m) pics.push(m[1]);
      return !m && !(p.role === 'user' && t === '</image>');
    });
    const text = parts.join('\n').trim();
    if (p.role === 'user') {
      if (CODEX_HIDDEN.test(text)) return [];
      const images = pics.map((src, i) => ({ id: `${id}.img${i}`, kind: 'image', src, ts }));
      return text ? [...images, { id, kind: 'user', text, ts }] : images;
    }
    if (!text) return [];
    if (p.role === 'assistant') return [{ id, kind: 'text', text, ts }];
    return [];
  }
  if (p.type === 'reasoning') {
    const text = (p.summary || []).map(c => c.text || '').join('\n').trim();
    return text ? [{ id, kind: 'thinking', text: cut(text), ts }] : [];
  }
  if (p.type === 'local_shell_call' || (p.type === 'function_call' && toolName('codex', p.name) === 'Bash')) {
    return [{ id: p.call_id || id, kind: 'tool', name: 'Bash', input: { command: cut(codexCommandText(p.arguments ?? p.action)) }, ts }];
  }
  // A subagent (multi_agents spawn_agent: { message, items, agent_type, model, reasoning_effort, fork_context }). Its output names
  // the thread of the child (codexSpawnId); the app opens a tab for Task. The tool can come with a namespace ("ns.spawn_agent").
  if (p.type === 'function_call' && codexBaseName(p.name) === 'spawn_agent') {
    let a = p.arguments;
    if (typeof a === 'string') { try { a = JSON.parse(a); } catch { a = {}; } }
    const prompt = typeof a?.message === 'string' ? a.message : (Array.isArray(a?.items) ? a.items.map(x => x?.text || '').filter(Boolean).join('\n') : '');
    return [{ id: p.call_id || id, kind: 'tool', name: 'Task', input: { description: cut(String(a?.agent_type || 'Subagent')), prompt: cut(prompt) }, ts }];
  }
  // The checklist of Codex (update_plan: { explanation, plan: [{ step, status }] }) is TodoWrite in the app: a checklist card.
  if (p.type === 'function_call' && codexBaseName(p.name) === 'update_plan') {
    let a = p.arguments;
    if (typeof a === 'string') { try { a = JSON.parse(a); } catch { a = {}; } }
    const todos = (Array.isArray(a?.plan) ? a.plan : []).filter(x => typeof x?.step === 'string').map(x => ({ content: cut(x.step), status: ['pending', 'in_progress', 'completed'].includes(x.status) ? x.status : 'pending' }));
    return [{ id: p.call_id || id, kind: 'tool', name: 'TodoWrite', input: { todos }, ts }];
  }
  if (p.type === 'function_call') {
    // Any other tool keeps its arguments, in the field names of the app (view_image is Read with file_path). An MCP tool keeps its name.
    let args = p.arguments;
    if (typeof args === 'string') { try { args = JSON.parse(args); } catch { args = { arguments: args }; } }
    const name = toolName('codex', p.name || 'tool');
    const input = toolInput(name, Object.fromEntries(Object.entries(args && typeof args === 'object' ? args : {}).map(([k, v]) => [k, typeof v === 'string' ? cut(v) : JSON.stringify(v)])));
    return [{ id: p.call_id || id, kind: 'tool', name, input, ts }];
  }
  if (p.type === 'custom_tool_call') {
    const input = String(p.input || '');
    if (p.name === 'apply_patch' || input.startsWith('*** Begin Patch')) return [{ id: p.call_id || id, kind: 'tool', name: 'Edit', input: codexPatch(input), ts }];
    // The "exec" tool takes a small script that calls tools.exec_command({ cmd: "..." }): show the command.
    const cmd = input.match(/\bcmd:\s*("(?:[^"\\]|\\.)*")/)?.[1];
    let command = input;
    if (cmd) { try { command = JSON.parse(cmd); } catch {} }
    return [{ id: p.call_id || id, kind: 'tool', name: 'Bash', input: { command: cut(command) }, ts }];
  }
  if (p.type === 'function_call_output' || p.type === 'custom_tool_call_output') {
    let out = p.output;
    if (Array.isArray(out)) out = out.map(c => c.text || '').join('');
    if (typeof out === 'string' && out.startsWith('Script completed')) out = out.replace(/^Script completed\nWall time [^\n]*\nOutput:\n/, '');
    if (typeof out === 'string') { try { const j = JSON.parse(out); if (j && typeof j === 'object' && 'output' in j) out = j.output; } catch {} }
    else if (out && typeof out === 'object') out = out.content ?? out.output ?? JSON.stringify(out);
    const text = String(out ?? '');
    return [{ id: `${p.call_id}.out`, kind: 'result', tool: p.call_id, error: /^(?:error|Exited \(status [1-9])/.test(text), text: cut(text), images: [], ts }];
  }
  return [];
}

// The model, effort and context use of a Codex window, from the last lines of its rollout.
export function codexUsage(file) {
  let model = null, effort = null, window = null, used = null, rate = null;
  try {
    const lines = readFileSync(file, 'utf8').trimEnd().split('\n');
    for (let i = lines.length - 1; i >= 0 && (!model || used == null); i--) {
      let e; try { e = JSON.parse(lines[i]); } catch { continue; } if (!e || typeof e !== 'object') continue; // the last line can be half written
      if (!model && e.type === 'turn_context') { model = e.payload.model; effort = e.payload.effort || null; }
      if (used == null && e.type === 'event_msg' && e.payload?.type === 'token_count' && e.payload.info) {
        window = e.payload.info.model_context_window; used = e.payload.info.last_token_usage?.total_tokens ?? null;
        rate = e.payload.rate_limits || null;
      }
    }
  } catch {}
  if (!model) return null;
  const usage = { fiveHour: null, sevenDay: null, windows: [], model, modelId: model, effort,
    context: used != null && window ? { used_percentage: Math.min(100, (used / window) * 100), total_input_tokens: used, context_window_size: window } : null };
  // Codex names each limit by its window in minutes: 300 is 5 hours, 10080 is 7 days; a plan can have another (30 days on the free plan).
  for (const w of [rate?.primary, rate?.secondary]) {
    if (!w || w.used_percent == null) continue;
    const limit = { used_percentage: w.used_percent, resets_at: w.resets_at };
    if (w.window_minutes <= 360) usage.fiveHour = limit;
    else if (w.window_minutes === 10080) usage.sevenDay = limit;
    else usage.windows.push({ label: w.window_minutes % 1440 === 0 ? `${w.window_minutes / 1440} days` : `${Math.round(w.window_minutes / 60)} hours`, ...limit });
  }
  return usage;
}

/**
 * The number of shells that Claude Code runs in the background, as its footer shows it under the input box:
 * "⏵⏵ bypass permissions on · 1 shell". 0 when the footer names none.
 */
export function backgroundShells(text) {
  const lines = text.split('\n');
  const rule = lines.findLastIndex(l => /^\s*[─━]{20,}\s*$/.test(l));
  const foot = (rule >= 0 ? lines.slice(rule + 1) : lines.slice(-3)).join(' ');
  const m = foot.match(/·\s*(\d+)\s+(?:background\s+)?(?:shells?|tasks?)\b/);
  return m ? Number(m[1]) : 0;
}

/**
 * The text of a message that the user sent during a turn: Claude Code writes it as a "queued_command" attachment.
 * The prompt is a string, or a list of content blocks (newer versions, with no `origin`). A command of the system
 * (a task notification, a hook) has an `origin` that is not "human": it is no bubble. Returns '' for those.
 */
export function queuedPrompt(attachment) {
  const a = attachment;
  if (a?.type !== 'queued_command') return '';
  if (a.origin && a.origin.kind !== 'human') return '';
  if (a.commandMode && a.commandMode !== 'prompt' && !a.origin) return '';
  const p = a.prompt;
  const text = typeof p === 'string' ? p : Array.isArray(p) ? p.filter(b => b?.type === 'text' && typeof b.text === 'string').map(b => b.text).join('\n') : '';
  return text.trim() ? text : '';
}

/**
 * A line of status for a system message that Claude Code queues: a finished background task or monitor event
 * (`<task-notification>` with a `<summary>`), or a prompt from a schedule. It is no bubble of the user. Returns '' for a human prompt.
 */
const decodeEntities = t => t.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&amp;/g, '&');
/**
 * A `<task-notification>` of Claude Code (also written by the ACP bridge for a subagent that ended): a background task
 * ended, or a monitor sent an event. Returns null for any other text. [text] is the summary, [event] the line that a monitor
 * saw, [status] completed, failed, killed or stopped (no status: an event, the task runs on), [tool] the call that started it.
 */
export function taskNotice(raw) {
  if (typeof raw !== 'string' || !raw.includes('<task-notification>')) return null;
  const tag = n => decodeEntities(new RegExp(`<${n}>([\\s\\S]*?)</${n}>`).exec(raw)?.[1]?.trim() || '');
  const event = tag('event'), status = tag('status'), tool = tag('tool-use-id');
  return {
    text: shortSummary(tag('summary')) || 'A background task sent an update', task: true,
    ...(event ? { event: event.length > 400 ? `${event.slice(0, 397)}...` : event } : {}),
    ...(status ? { status } : {}), ...(tool ? { tool } : {}),
  };
}

// A summary in one line. A finished background command names the whole command: keep its first words.
function shortSummary(summary) {
  const task = /^Background command "([\s\S]*)" (completed|failed|was stopped)(.*)$/.exec(summary);
  if (task) { const cmd = task[1].replace(/\s+/g, ' ').trim(); return `Background command "${cmd.length > 40 ? `${cmd.slice(0, 37)}...` : cmd}" ${task[2]}${task[3]}`; }
  return summary.length > 160 ? `${summary.slice(0, 157)}...` : summary;
}

export function queuedNotice(attachment) {
  const a = attachment;
  if (a?.type !== 'queued_command' || queuedPrompt(a)) return '';
  const raw = typeof a.prompt === 'string' ? a.prompt : Array.isArray(a.prompt) ? a.prompt.map(b => b?.text || '').join('\n') : '';
  const summary = decodeEntities(/<summary>([\s\S]*?)<\/summary>/.exec(raw)?.[1]?.trim() || '');
  if (summary) return shortSummary(summary);
  if (a.commandMode === 'task-notification' || a.origin?.kind === 'task-notification') return 'A background task sent an update';
  const text = raw.replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim();
  const who = a.origin?.kind && a.origin.kind !== 'human' ? a.origin.kind : (a.commandMode && a.commandMode !== 'prompt' ? a.commandMode : '');
  return text && who ? `${who}: ${text.length > 120 ? `${text.slice(0, 117)}...` : text}` : '';
}

/**
 * The /usage panel of Antigravity ("Models & Quota"), as text. A group header is an upper case line ("GEMINI MODELS"). Each limit has
 * a label ending in "Remaining", a bar with the percent, and a note ("Refreshes in 167h 58m", "Quota available").
 * Returns { account, groups: [{ name, limits: [{ label, pct, note }] }] }.
 */
export function agyQuotaState(text) {
  const lines = String(text || '').split('\n').map(l => l.replace(/\s+$/, ''));
  const account = lines.map(l => l.match(/Account:\s*(\S+)/)).find(Boolean)?.[1] || '';
  const groups = [];
  let group = null, limit = null;
  for (const raw of lines) {
    const l = raw.trim();
    if (/^[A-Z][A-Z0-9 &]{3,}$/.test(l)) { group = { name: l, limits: [] }; groups.push(group); limit = null; continue; }
    if (!group) continue;
    const label = l.match(/^(.*?)\s*Remaining$/);
    if (label) { limit = { label: label[1], pct: null, note: '' }; group.limits.push(limit); continue; }
    if (!limit) continue;
    const bar = l.match(/[█▓▒░]\s*([\d.]+)\s*%?/) || l.match(/\]\s*([\d.]+)\s*%?/);
    if (bar && limit.pct === null) { limit.pct = Number(bar[1]); continue; }
    if (limit.pct !== null && !limit.note && l) { limit.note = l; limit = null; }
  }
  return { account, groups };
}

/**
 * Pure: parse `agy -p "/usage" --output-format json` stdout into both:
 * - card shape: { ok, account, groups: [{ name, limits: [{ label, pct, note }] }] }
 * - standard plan limits shape: { fiveHour, sevenDay, windows } (used_percentage 0..100, resets_at unix seconds)
 * Returns { ok: false, error } on invalid/empty JSON.
 */
export function agyUsageJson(text) {
  let raw = String(text || '').trim();
  // agy may print spinner/warnings before the JSON line; take the last JSON object line.
  const line = raw.split('\n').reverse().find(l => l.trim().startsWith('{')) || raw;
  let doc;
  try { doc = JSON.parse(line); } catch { return { ok: false, error: 'Could not read agy usage JSON' }; }
  if (doc?.status && doc.status !== 'SUCCESS') return { ok: false, error: String(doc.error || doc.response || 'agy usage failed') };
  const srcGroups = doc?.command?.data?.groups;
  if (!Array.isArray(srcGroups) || !srcGroups.length) return { ok: false, error: 'No usage groups returned' };
  const fmtReset = iso => {
    const ms = Date.parse(iso || '');
    if (!Number.isFinite(ms) || ms <= 86400_000) return { resetsAt: 0, note: 'Quota available' };
    const secs = Math.floor(ms / 1000);
    const diff = Math.max(0, Math.floor((ms - Date.now()) / 60_000));
    const d = Math.floor(diff / 1440), h = Math.floor((diff % 1440) / 60), m = diff % 60;
    const rel = d > 0 ? `${d}d ${h}h` : h > 0 ? `${h}h ${m}m` : `${m}m`;
    return { resetsAt: secs, note: `Refreshes in ${rel}` };
  };
  let fiveHour = null, sevenDay = null;
  const windows = [];
  const groups = srcGroups.map(g => {
    const gname = String(g.name || 'Models');
    const isGemini = /gemini/i.test(gname);
    const shortGroup = isGemini ? 'Gemini' : /claude/i.test(gname) ? 'Claude/GPT' : gname;
    const limits = (g.buckets || []).map(b => {
      const rem = Math.max(0, Math.min(1, Number(b.remaining_fraction ?? 1)));
      const pctLeft = Math.round(rem * 1000) / 10;
      const usedPct = Math.round((1 - rem) * 1000) / 10;
      const { resetsAt, note } = fmtReset(b.reset_time);
      const win = String(b.window || '');
      const label = win === '5h' ? '5 hours' : win === 'weekly' ? '7 days' : String(b.name || 'Limit').replace(/\s*Remaining$/i, '');
      const lim = { used_percentage: usedPct, resets_at: resetsAt };
      if (isGemini && win === '5h') fiveHour = lim;
      else if (isGemini && win === 'weekly') sevenDay = lim;
      else windows.push({ label: `${shortGroup} ${win === '5h' ? '5h' : win === 'weekly' ? '7d' : label}`, ...lim });
      return { label, pct: pctLeft, note: b.description ? note : note };
    });
    return { name: gname, limits };
  });
  return { ok: true, account: '', groups, fiveHour, sevenDay, windows };
}

/** The table of `pi --list-models`: a header line, then provider, model, context and more, split by spaces. */
export function parsePiModelTable(text) {
  const rows = text.split('\n').map(l => l.trim().split(/\s+/)).filter(r => r.length >= 3);
  const start = rows.findIndex(r => r[0] === 'provider' && r[1] === 'model');
  return start < 0 ? [] : rows.slice(start + 1).map(([provider, model, context]) => ({ provider, model, context }));
}

/**
 * The model list of an ACP agent names a model "Provider · id" (Hermes). For the app: the id as people say it ("Fable 5.2"),
 * the provider as the group, and "1M context" for a [1m] id. Other names stay as they are, in the group [agent].
 */
export function acpModelLabel(name, agent) {
  const [group, raw] = name.includes(' · ') ? name.split(' · ', 2) : [agent, name];
  const wide = /\[1m\]$/i.test(raw);
  const id = raw.replace(/\[1m\]$/i, '').replace(/-\d{8}$/, '');
  const claude = /^(claude-)?(opus|sonnet|haiku|fable)\b/i.test(id);
  const pretty = !claude ? id : id.replace(/^claude-/, '').replace(/-(\d+)[-.](\d+)$/, ' $1.$2').replace(/-(\d+)$/, ' $1').replace(/^./, c => c.toUpperCase());
  return { name: pretty, group, note: wide ? '1M context' : '' };
}

/**
 * The Hermes gateway writes the results of background subagents into the chat as a user message, marked as an internal
 * notification. It is not the user's words: a muted notice with its first line. Null for a message of the user.
 */
export function hermesGatewayNote(text) {
  if (!/\[INTERNAL NOTIFICATION\b/.test(text)) return null;
  const first = text.split('\n').map(l => l.replace(/^[-\s]+|[-\s]+$/g, '')).find(l => l && !l.startsWith('[INTERNAL NOTIFICATION')) || 'A background task ended';
  return first.length > 160 ? `${first.slice(0, 157)}...` : first;
}

// An argument value of the Antigravity transcript is JSON text ("\"ls -la\"", "[{...}]"): the value it holds, else the text.
const agyArg = v => {
  if (typeof v !== 'string' || !/^["[{]/.test(v)) return v;
  try { return JSON.parse(v); } catch { return v; }
};
// The input of an Antigravity tool call in the field names of the app cards.
function agyInput(name, args, at = 0) {
  const a = Object.fromEntries(Object.entries(args || {}).map(([k, v]) => [k, agyArg(v)]));
  const path = a.AbsolutePath ?? a.Path ?? a.path;
  if (name === 'run_command') return { command: String(a.CommandLine ?? a.command ?? ''), ...(a.toolSummary ? { description: String(a.toolSummary) } : {}) };
  if (name === 'read_file') return { file_path: String(path ?? '') };
  if (name === 'write_file') return { file_path: String(path ?? ''), content: String(a.Content ?? '') };
  if (name === 'search_web') return { query: String(a.query ?? a.Query ?? '') };
  if (name === 'invoke_subagent') return { description: String(a.Role || 'Subagent'), prompt: String(a.Prompt ?? '') };
  if (name === 'schedule') return agyScheduleInput(a, at);
  if (name === 'manage_task') return String(a.Action).toLowerCase() === 'kill' ? { shell_id: String(a.TaskId ?? '') } : { bash_id: String(a.TaskId || 'all') };
  if (name === 'ask_question') {
    const qs = (Array.isArray(a.questions) ? a.questions : []).filter(q => q && typeof q.question === 'string');
    return { questions: qs.map(q => ({ question: q.question, header: '', multiSelect: !!q.is_multi_select, options: (Array.isArray(q.options) ? q.options : []).map(o => ({ label: String(typeof o === 'string' ? o : o?.label ?? ''), description: '' })) })) };
  }
  return a;
}
// The result text of a GENERIC step: without the "Created At" and "Completed At" lines and the command frame.
function agyResult(content) {
  const text = String(content || '').replace(/^(?:(?:Created|Completed) At: [^\n]*\n)+/, '');
  const code = /^Command exited with code (\d+)\./.exec(text);
  return { text: text.replace(/^Command exited with code \d+\.\s*(?:Command output:\s*)?/, '').trim(), failed: !!code && code[1] !== '0' };
}

/**
 * The reader of an Antigravity transcript (brain/<id>/.system_generated/logs/transcript.jsonl, agy 1.5.13): feed(line) returns
 * the chat items of one step. A PLANNER_RESPONSE holds the thinking, the text and the tool calls (no ids); the GENERIC steps that
 * follow are their results, in the order of the calls. So the reader keeps the open calls: one reader for each file, from its start.
 */
export function agyTranscript({ tasks = false } = {}) {
  const open = []; // the ids of the calls with no result yet, oldest first
  // A subagent (invoke_subagent) runs on in the background. Its result names the child ("Created the following subagent:
  // { conversationId }"), and the first message of the child to this chat ("[Message] sender=<child id>") ends its tab.
  const starts = new Map(); // tool id -> role, for the invoke_subagent calls with no result yet
  const kids = new Map(); // child conversation id -> { tool, role }
  const feed = line => {
    let e;
    try { e = JSON.parse(line); } catch { return []; }
    if (!e || typeof e !== 'object') return [];
    if (!e || typeof e !== 'object' || !Number.isInteger(e.step_index)) return [];
    const id = `agy${e.step_index}`, ts = Date.parse(e.created_at) || undefined;
    if (e.type === 'USER_INPUT') {
      // The prompt of the user sits in <USER_REQUEST>; the rest is metadata that agy adds.
      const c = String(e.content || '');
      const text = (/<USER_REQUEST>\n?([\s\S]*?)\n?<\/USER_REQUEST>/.exec(c)?.[1] ?? c).trim();
      return text ? [{ id, kind: 'user', text, ts }] : [];
    }
    if (e.type === 'PLANNER_RESPONSE') {
      const items = [];
      if (typeof e.thinking === 'string' && e.thinking.trim()) items.push({ id: `${id}.r`, kind: 'thinking', text: cut(e.thinking.trim()), ts });
      if (typeof e.content === 'string' && e.content.trim()) items.push({ id, kind: 'text', text: e.content.trim(), ts });
      (Array.isArray(e.tool_calls) ? e.tool_calls : []).forEach((c, k) => {
        const tid = `${id}.${k}`, raw = String(c?.name || 'tool');
        open.push(tid);
        const input = agyInput(raw, c?.args, ts);
        const name = raw === 'manage_task' && 'shell_id' in input ? 'KillShell' : toolName('agy', raw);
        if (raw === 'invoke_subagent') starts.set(tid, input.description);
        items.push({ id: tid, kind: 'tool', name, input: Object.fromEntries(Object.entries(input).map(([a, v]) => [a, typeof v === 'string' ? cut(v) : v])), ts });
      });
      return items;
    }
    if (e.type === 'GENERIC') {
      const tool = open.shift();
      if (!tool) return [];
      const r = agyResult(e.content);
      const images = (Array.isArray(e.media) ? e.media : []).map(m => String(m?.uri || '')).filter(u => u.startsWith('file://')).map(u => decodeURIComponent(u.slice(7)));
      const role = starts.get(tool);
      starts.delete(tool);
      const child = role !== undefined && /"conversationId":\s*"([\w-]{1,100})"/.exec(String(e.content || ''))?.[1];
      if (child) kids.set(child, { tool, role });
      return [{ id, kind: 'result', tool, error: e.status === 'ERROR' || r.failed, text: cut(r.text || String(e.error || '')), images, ...(child ? { running: true, child } : {}), ts }];
    }
    if (e.type === 'ERROR_MESSAGE') return [{ id, kind: 'error', text: cut(String(e.error?.message ?? e.error ?? 'Antigravity reported an error')), ts }];
    // [tasks] (a subagent): its task comes from the parent as "<SYSTEM_MESSAGE>[Message] sender=<id> content=<task>". Else a
    // SYSTEM_MESSAGE is what agy tells its model.
    const sender = e.type === 'SYSTEM_MESSAGE' && /\[Message\][^\n]*?\bsender=([\w-]{1,100})/.exec(String(e.content || ''))?.[1];
    if (sender && kids.has(sender)) {
      const { tool, role } = kids.get(sender);
      kids.delete(sender);
      return [{ id, kind: 'notice', text: `${role} reported back`, tool, ts }];
    }
    if (tasks && e.type === 'SYSTEM_MESSAGE') {
      const text = /content=([\s\S]*?)\n?<\/SYSTEM_MESSAGE>/.exec(String(e.content || ''))?.[1]?.trim();
      return text ? [{ id, kind: 'user', text, ts }] : [];
    }
    return [];
  };
  return { feed };
}

/**
 * The output of a command as a terminal shows it. "\r" starts the line again, so a progress bar ("####  77.1%" written again
 * and again) stays one line.
 * push(chunk) gives the lines that ended in this chunk. lines() gives the last [max] lines, with the open line last.
 */
export function outputLog(max) {
  const done = [];
  let cur = '';
  let cr = false;
  return {
    push(chunk) {
      const ended = [];
      for (const ch of String(chunk)) {
        if (cr) { cr = false; if (ch === '\n') { ended.push(cur); cur = ''; continue; } cur = ''; }
        if (ch === '\r') cr = true;
        else if (ch === '\n') { ended.push(cur); cur = ''; }
        else cur += ch;
      }
      const kept = ended.map(l => l.trimEnd()).filter(l => l.trim());
      done.push(...kept);
      if (done.length > max) done.splice(0, done.length - max);
      return kept;
    },
    lines() { return [...done, ...(cur.trim() ? [cur.trimEnd()] : [])].slice(-max).map(l => l.slice(0, 200)); },
    last() { return (this.lines().at(-1) || '').trim(); },
  };
}

/**
 * A prompt of a line-based wizard (Hermes `hermes model`): the last line of the screen ends in ":" and waits for typed input.
 * - Keys in brackets ("[K]eep / [R]eplace / [C]lear (default K):", "[Y/n]:") and numbered rows above "Choice [1/2/3]:" are a
 *   choice; [keys] are what a pick types.
 * - Anything else is a text: [secret] for a key, token or password; [optional] when the prompt shows a default in brackets,
 *   so an empty answer (Enter) keeps it.
 * Null when the last line is no prompt.
 */
export function typedPrompt(lines) {
  const at = lines.findLastIndex(l => l.trim());
  const last = at < 0 ? '' : lines[at].trim();
  if (!/:$/.test(last) || last.length > 160 || /https?:\/\//.test(last.replace(/\[[^\]]*\]/g, ''))) return null;
  const title = last.replace(/:$/, '').trim();
  const lettered = [...last.matchAll(/\[([A-Za-z])\]([A-Za-z]+)/g)];
  if (lettered.length >= 2) {
    const def = last.match(/default ([A-Za-z])\b/i)?.[1]?.toLowerCase();
    const keys = lettered.map(m => m[1].toLowerCase());
    return { kind: 'choice', title, options: lettered.map(m => m[1] + m[2]), keys, selected: Math.max(0, keys.indexOf(def)) };
  }
  const yn = last.match(/\[(Y\/n|y\/N)\]/);
  if (yn) return { kind: 'choice', title: title.replace(/\s*\[(Y\/n|y\/N)\]/, ''), options: ['Yes', 'No'], keys: ['y', 'n'], selected: yn[1] === 'Y/n' ? 0 : 1 };
  if (/\[\d+([/-]\d+)+\]/.test(last)) {
    const rows = [];
    for (let i = at - 1; i >= 0; i--) {
      const m = lines[i].match(/^\s*\[?(\d+)[.)\]]\s+(\S.*)$/);
      if (m) rows.unshift({ key: m[1], text: m[2].trim() });
      else if (lines[i].trim() || rows.length) break;
    }
    if (rows.length >= 2) {
      const head = lines.slice(0, at).findLast((l, i) => i < at && /:\s*$/.test(l) && !/^\s*\[?\d+[.)\]]/.test(l));
      const def = last.match(/\((\d+)\)\s*:$/)?.[1];
      return { kind: 'choice', title: head?.trim().replace(/:$/, '') || title, options: rows.map(r => r.text), keys: rows.map(r => r.key), selected: Math.max(0, rows.findIndex(r => r.key === def)) };
    }
  }
  return { kind: 'text', title, secret: /key|token|secret|password/i.test(title), optional: /\[[^\]]+\]/.test(title) };
}

/**
 * The state of any sign-in screen (the hidden window of AGENT_LOGIN): a list to pick from, a text or key to type, a link with a
 * code, the end, or a wait. It knows four list styles: the box of Oh My Pi ("│ ❯ item"), the radio rows of Hermes ("→ (●) item"),
 * the prompts of OpenCode (clack, ocAuthState) and the arrow rows of pi ("→ item" under "Select ...:").
 */
export function loginScreenState(text) {
  const lines = text.split('\n').map(l => l.replace(/\x1b\[[0-9;]*m/g, '').replace(/\s+$/, ''));
  if (lines.some(l => /^\[exit \d+\]$/.test(l))) return { ...deviceLoginState(text), input: null };
  const choice = (title, rows) => {
    const options = rows.map(r => r.text);
    return options.length >= 2 ? { kind: 'choice', title, options, selected: Math.max(0, rows.findIndex(r => r.on)) } : null;
  };
  // Oh My Pi: a box with a title line and a marker on the row in use.
  const box = lines.findLastIndex(l => /^╭─ .+ ─*╮$/.test(l));
  if (box >= 0 && lines.slice(box + 1).some(l => /^│ ❯ /.test(l))) {
    const rows = [];
    for (const l of lines.slice(box + 1)) {
      if (/^╰/.test(l)) break;
      const m = l.match(/^│ ([❯ ]) (\S.*?)\s*[│█]?\s*│?$/);
      if (m && !/^Type to search/.test(m[2])) rows.push({ on: m[1] === '❯', text: m[2].trim() });
    }
    const c = choice(lines[box].replace(/^╭─ /, '').replace(/ ─*╮$/, ''), rows);
    // more: the list scrolls (a scroll bar or a search line), so rows below the box exist: mttyd walks it once (agentLoginRead).
    if (c) return { ...c, more: lines.slice(box + 1).some(l => /█|Type to search/.test(l)) };
  }
  // Hermes: radio rows under a title line that ends in ":".
  const radio = lines.map((l, i) => ({ i, m: l.match(/^\s*(→)?\s*\(([○●])\)\s+(\S.*)$/) })).filter(x => x.m);
  if (radio.length >= 2) {
    const ti = lines.slice(0, radio[0].i).findLastIndex(l => /:\s*$/.test(l));
    // A found login above the title ("Claude Code credentials: ✓ (auto-detected)") says whose login "Use existing" takes.
    const found = ti < 0 ? [] : lines.slice(Math.max(0, ti - 3), ti).filter(l => /✓/.test(l)).map(l => l.trim());
    const title = [ti < 0 ? 'Choose' : lines[ti].trim().replace(/:$/, ''), ...found].join('. ');
    // Columns (the prices of a model list) lose their padding: "model · $0.20 · $1.15".
    const c = choice(title, radio.map(x => ({ on: !!x.m[1], text: x.m[3].replace(/\s+←.*$/, '').trim().replace(/\s{2,}/g, ' · ') })));
    // more: the rows fill the sign-in window (70 rows, LOGIN_WIN in server.js) to its end, so the list scrolls (a model list of
    // OpenRouter has 300 rows). The provider list (45 rows) fits.
    if (c) return { ...c, more: radio.at(-1).i >= 64 && !lines.slice(radio.at(-1).i + 1).some(l => l.trim()) };
  }
  const oc = ocAuthState(text);
  if (oc.kind === 'choice' || oc.kind === 'text') return oc;
  // pi: arrow rows under the last "Select ...:" line, up to the key help or the rule line.
  const sel = lines.findLastIndex(l => /^\s*Select [^:]*:\s*$/.test(l));
  if (sel >= 0) {
    const rows = [];
    for (const l of lines.slice(sel + 1)) {
      if (/^\s*(↑↓|\(\d+\/\d+\)|─{5,})/.test(l)) break;
      const m = l.match(/^\s(→| ) (\S.*)$/);
      if (m && m[2] !== '>') rows.push({ on: m[1] === '→', text: m[2].trim() });
    }
    const c = choice(lines[sel].trim().replace(/:$/, ''), rows);
    const count = lines.slice(sel + 1).map(l => l.match(/^\s*\((\d+)\/(\d+)\)/)).find(Boolean);
    if (c) return { ...c, more: !!count && Number(count[2]) > rows.length };
  }
  // A wizard prompt on the last line: a choice, a key or an answer with a default beats a link above it ("Get a key at
  // https://...", "Base URL [https://...]:"). A plain answer keeps the link: it is the code of the page ("Paste the code:").
  const typed = typedPrompt(lines);
  if (typed && (typed.kind === 'choice' || typed.secret || typed.optional)) return typed;
  // A link, also inside a box: the box lines lose their frame first.
  const link = deviceLoginState(lines.map(l => l.replace(/^│ ?/, '').replace(/\s*[│█]$/, '')).join('\n'));
  if (link.kind === 'link') return link;
  const ask = lines.findLast(l => /^\s*(enter|paste|type)\b.*\b(api key|key|token)\b/i.test(l));
  if (ask) return { kind: 'text', title: ask.trim().replace(/[:>]\s*$/, ''), secret: true };
  if (typed) return typed;
  if (/logged in to|login successful|successfully (logged|signed) in|signed in as|credentials saved/i.test(text)) return { kind: 'done', text: 'Signed in' };
  return { kind: 'wait' };
}

/**
 * A usage or rate limit in the error text of an agent, or null. [resetsAt] (seconds since 1970) when the text names the reset:
 * a clock time ("resets 6pm", "try again at 18:30"), a wait ("try again in 2 hours 5 minutes", "retry after 120 seconds") or a
 * date ("2026-11-24T03:00:00Z"). Null when it names none. [now]: milliseconds, for tests.
 * The words come from the agents: Claude Code, Codex, OpenCode ("Free usage limit reached"), OpenRouter (429, "rate-limited"),
 * Antigravity and Gemini ("RESOURCE_EXHAUSTED", "quota"), Grok and Cursor ("usage limit").
 */
export function limitInfo(text, now = Date.now()) {
  const t = String(text || '');
  if (!/(usage|rate|plan|session|weekly|5-hour|free usage) limit|limit (reached|exceeded)|hit your (usage )?limit|quota (exceeded|exhausted|reached)|exceeded your (current )?quota|RESOURCE_EXHAUSTED|FreeUsageLimit|too many requests|rate[- ]?limited|\b429\b/i.test(t)) return null;
  const sec = ms => Math.round(ms / 1000);
  const iso = t.match(/\b(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2}))\b/);
  if (iso) { const at = Date.parse(iso[1]); if (at > now) return { resetsAt: sec(at) }; }
  const wait = t.match(/(?:try again|retry|resets?|available again|wait)\s+(?:in|after)\s+((?:\d+\s*(?:hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b[\s,and]*)+)/i)
    || t.match(/retry-after:?\s*((\d+))\b/i);
  if (wait) {
    let ms = 0;
    for (const [, n, u] of wait[1].matchAll(/(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)?/gi)) {
      const k = (u || 's').toLowerCase()[0];
      ms += Number(n) * (k === 'h' ? 3600_000 : k === 'm' ? 60_000 : 1000);
    }
    if (ms > 0) return { resetsAt: sec(now + ms) };
  }
  const clock = t.match(/(?:resets?|try again|available again|until)\s+(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*([ap]\.?m\.?)?/i);
  if (clock && (clock[2] || clock[3])) {
    let h = Number(clock[1]) % 24;
    const m = Number(clock[2] || 0), ap = (clock[3] || '').toLowerCase()[0];
    if (ap === 'p' && h < 12) h += 12;
    if (ap === 'a' && h === 12) h = 0;
    const d = new Date(now);
    d.setHours(h, m, 0, 0);
    if (d.getTime() <= now) d.setDate(d.getDate() + 1);
    return { resetsAt: sec(d.getTime()) };
  }
  return { resetsAt: null };
}

// The subagent marks of a Claude Code tool result (D4). running: the subagent works on after this result, until a notice
// names its call: a background subagent ("Async agent launched"), or a SendMessage that resumed a subagent (its result names
// resumedAgentId). subagent: the call starts a subagent (the SendMessage).
export function subagentResult(text) {
  // The whole result is the JSON of SendMessage. A command output that only quotes the key (a grep of this file) is no subagent.
  let resumed = false;
  if (text.startsWith('{')) try { resumed = typeof JSON.parse(text)?.resumedAgentId === 'string'; } catch {}
  return resumed ? { running: true, subagent: true } : /^Async agent launched/.test(text) ? { running: true } : {};
}

/**
 * The title of a terminal window as the app shows it. Claude Code puts a spinner glyph (✳, ✶, ◑, *) before its title, other
 * agents a braille spinner: \p{So} holds them all, and a path title ("~/p/x") keeps its "~". OpenCode puts "OC | " before the
 * chat title: the agent mark of the app says that already.
 */
export const plainTitle = title => (title || '').replace(/^[\p{So}·*\s]+/u, '').replace(/^OC\s*\|\s*/, '');
