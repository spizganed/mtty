// Attachments are part of the message (docs/audits/2026-11-15-agent-parity.md, D3).
// meowttyd keeps a copy of each sent image and a record of the message. The chat layer then adds the image items before the
// matching user item for every agent: the picture shows whether the agent's own store keeps it or not.
// Was: the app showed a picture only when the agent's transcript had it. Codex, OpenCode, Hermes and pi chats lost it.
import { copyFileSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { join } from 'node:path';

export const IMAGE_FILE = /\.(png|jpe?g|gif|webp|bmp)$/i;
export const IMAGE_MIME = { png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', bmp: 'image/bmp' };
const MAX_RECORDS = 500;
// A user item matches a record that is at most this old. A queued message gets its record when it goes in, not when it was typed.
const MATCH_MS = 30 * 60 * 1000;

/** Pure: the words of a user message, without image marks of a terminal ("[Image #1]") and @path mentions. */
export function plainText(text) {
  return String(text || '').replace(/\[Image #\d+\]/g, ' ').replace(/(^|\s)@\S+/g, ' ').replace(/\s+/g, ' ').trim();
}

/**
 * Pure: the chat items with the sent images added. [records] are { id, cwd, text, images: [path], at }; [st] holds the state of
 * one chat stream between calls: { used: Set of record ids, prevImage: the last item was an image }. Give a new [st] on a reset.
 * A record with text matches the first user item with the same words. A record with no text (an image with no words) matches the
 * first item after its time. An item that has image items right before it already (the agent stored the picture) gets none.
 */
export function withSentImages(items, records, cwd, st) {
  const open = records.filter(r => r.cwd === cwd && !st.used.has(r.id));
  if (!open.length) { if (items.length) st.prevImage = items[items.length - 1].kind === 'image'; return items; }
  const out = [];
  items.forEach((it, n) => {
    if (it.kind === 'image') { out.push(it); st.prevImage = true; return; }
    const inTime = r => it.ts == null || (it.ts >= r.at - 5000 && it.ts <= r.at + MATCH_MS);
    const words = it.kind === 'user' ? plainText(it.text) : null;
    const rec = open.find(r => !st.used.has(r.id) && inTime(r) && (r.text ? words != null && words && (words === r.text || words.endsWith(r.text)) : it.ts != null));
    if (rec) {
      st.used.add(rec.id);
      if (!st.prevImage && items[n + 1]?.kind !== 'image') rec.images.forEach((src, i) => out.push({ id: `${it.id}.sent${i}`, kind: 'image', src, ...(it.ts != null ? { ts: it.ts } : {}) }));
    }
    out.push(it);
    st.prevImage = false;
  });
  return out;
}

/** The store of sent images: [dir] holds the copies and the record list. [now] is the clock (ms). */
export function createSentStore(dir, now = () => Date.now()) {
  const index = join(dir, 'sent.json');
  let list = null;
  const load = () => { if (!list) { try { list = JSON.parse(readFileSync(index, 'utf8')); } catch { list = []; } } return list; };
  const save = () => { try { mkdirSync(dir, { recursive: true }); writeFileSync(index, JSON.stringify(list)); } catch {} };
  return {
    /** A copy of the image that stays (the upload folder is swept after 10 min). Same bytes, same copy. Returns its path. */
    keep(abs) {
      const ext = abs.split('.').pop().toLowerCase();
      const name = `${createHash('sha256').update(readFileSync(abs)).digest('hex').slice(0, 24)}.${ext}`;
      const to = join(dir, 'images', name);
      if (!existsSync(to)) { mkdirSync(join(dir, 'images'), { recursive: true }); copyFileSync(abs, to); }
      return to;
    },
    /** Records a sent message with images. The oldest records and the images that no record names go. */
    record(cwd, text, images) {
      if (!images.length) return null;
      const all = load();
      const rec = { id: `${now()}-${Math.random().toString(36).slice(2, 8)}`, cwd: cwd || '', text: plainText(text), images, at: now() };
      all.push(rec);
      const gone = all.splice(0, Math.max(0, all.length - MAX_RECORDS));
      const named = new Set(all.flatMap(r => r.images));
      for (const p of gone.flatMap(r => r.images)) if (!named.has(p)) rmSync(p, { force: true });
      save();
      return rec;
    },
    records: () => load(),
  };
}
