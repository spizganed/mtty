// The store of OpenCode: a chat of its database (or of `opencode session export`) as chat items. Chat only (`opencode acp`
// over acp-bridge.mjs) and History read the same store. Pure.
import { cut } from './text.js';
import { toolInput, toolName } from './tools.js';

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
