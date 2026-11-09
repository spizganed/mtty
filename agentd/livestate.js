// The live state of a window, read from its screen: busy, prompt, permission mode, open dialog.
// Pure rules with no tmux and no timer. A clock is a parameter, so a test sets the time.
import { PROMPT_FOOT, SPINNER, backgroundShells, opencodeNews, parsePrompt, replyCore } from './parsers.js';

// The permission mode line at the foot of the Claude Code screen, such as "⏵⏵ auto mode on".
export const MODES = { 'manual mode': 'manual', 'accept edits': 'acceptEdits', 'plan mode': 'plan', 'auto mode': 'auto', 'bypass permissions': 'bypassPermissions' };
export const MODE_LINE = /(?:⏵⏵|⏸)\s+(manual mode|accept edits|plan mode|auto mode|bypass permissions) on/;

// The Codex screen of an empty chat is a picture of dots, braille characters like a spinner. Codex says "Working (3s" while it works.
export const CODEX_WORKING = /Working\.\.\.|Working \(\d+[ms]/;

/** What one capture of the screen shows. [claude] says the window is a Claude Code window. */
export function screenState(text, window, claude) {
  const mode = text.match(MODE_LINE)?.[1];
  return {
    busy: (window === 'codex' ? CODEX_WORKING : SPINNER).test(text), prompt: parsePrompt(text) || opencodeNews(text), mode: mode ? MODES[mode] : null,
    shells: claude ? backgroundShells(text) : 0, // the background shells that the footer of Claude Code counts
  };
}

// Claude Code sometimes clears its screen and draws it again. A capture in that moment shows no spinner, although
// the turn runs on. So a window counts as busy until no capture has shown the spinner for BUSY_HOLD_MS.
// Was: one capture with no spinner ended the turn, and the queue went into the running turn.
// The session poll runs every 1.5 s: 2.5 s takes 2 polls with no spinner.
export const BUSY_HOLD_MS = 2500;

/** Remembers when each session last showed the spinner. */
export function createBusyHold(holdMs = BUSY_HOLD_MS, clock = Date.now) {
  const seen = new Map(); // session -> the time of the newest capture with the spinner
  return {
    steady(session, raw) {
      const now = clock();
      if (raw) { seen.set(session, now); return true; }
      return now - (seen.get(session) ?? 0) < holdMs;
    },
    forget(session) { seen.delete(session); },
  };
}

// The first seconds of a dialog give it time to show on the screen.
export const DIALOG_GRACE_MS = 3000;

/** A permission dialog that asked at [at] (ms) is gone: the user answered in the terminal and no later event came yet. */
export const dialogGone = (at, now, text) => now - at > DIALOG_GRACE_MS && !PROMPT_FOOT.test(text);

// The footers of the dialogs of Claude Code (2.1.319).
const WAIT_FOOT = /\besc to (cancel|close|clear|exit|go back|dismiss)\b|\benter to (confirm|select)\b/i;

/** A dialog footer sits in the last 3 lines of the screen. */
export const hasDialogFoot = text => text.split('\n').map(l => l.trim()).filter(Boolean).slice(-3).some(l => WAIT_FOOT.test(l));

/** The Notification hook said "waiting" at [n.at]: it still holds while a footer shows or the grace time runs. */
export const notifyStale = (n, foot, now) => !!n && !foot && now - n.at > DIALOG_GRACE_MS;

/**
 * One look at a Claude Code window that streams its answer. Claude Code writes a text block to the transcript only when it ends;
 * the screen has the text while it streams. [st] is { text, sig }: the live text and the spinner last sent (sig "null" = none).
 * [look] is { busy, status, text, answer, lastItem }: the screen shows a spinner, the spinner word and tokens, the text on the screen,
 * the answer that the transcript sent last, and the chat item of that answer. Returns the messages to send and updates [st].
 */
export function liveStep(st, { busy, status, text, answer, lastItem }) {
  const out = [];
  if (!busy) {
    // A finished turn: the transcript has the answer, and the working row goes away.
    if (st.sig !== 'null') { st.sig = 'null'; out.push({ t: 'working', working: null }); }
    // A live copy that came after the transcript answer stays in the app: the answer again replaces it.
    if (st.text !== null) { st.text = null; if (lastItem) out.push({ t: 'chat', items: [lastItem] }); }
    return out;
  }
  const sig = status ? `${status.verb}|${status.tokens}` : 'null';
  if (sig !== st.sig) { st.sig = sig; out.push({ t: 'working', working: status }); }
  // The screen shows the Markdown as plain text (no "**", "#" or "`"): compare the letters and digits only.
  const known = answer ? replyCore(answer) : '';
  const core = replyCore(text || '');
  if (!text || text === st.text || (known && core && (known.startsWith(core) || core.startsWith(known)))) return out;
  st.text = text;
  out.push({ t: 'chat', items: [{ id: 'live', kind: 'text', text }] });
  return out;
}
