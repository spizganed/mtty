// Hugging Face: search GGUF models, list the GGUF files of one repo, read a link, and make the entry of a local model.
// The network call is a parameter ([fetchFn]), so a test needs no network.
import { basename } from 'node:path';

export const HF = 'https://huggingface.co';
const REPO = /^(?!\.+\/)[\w.-]+\/(?!\.+$)[\w.-]+$/;
export const gb = bytes => `${(bytes / 1e9).toFixed(1)} GB`;

export function createHuggingFace(fetchFn = fetch) {
  return {
    async search(q) {
      const url = `${HF}/api/models?search=${encodeURIComponent(q)}&filter=gguf&sort=downloads&direction=-1&limit=25`;
      const list = await (await fetchFn(url, { signal: AbortSignal.timeout(15000) })).json();
      return list.map(m => ({ repo: m.id, downloads: m.downloads || 0, likes: m.likes || 0 }));
    },
    async files(repo) {
      if (!REPO.test(String(repo))) throw new Error('A repo is owner/name.');
      const res = await fetchFn(`${HF}/api/models/${repo}/tree/main?recursive=true`, { signal: AbortSignal.timeout(15000) });
      if (!res.ok) throw new Error(res.status === 404 ? 'No such model on Hugging Face.' : `Hugging Face answered ${res.status}.`);
      // The vision projector (mmproj) is not a model of its own. A model split in parts (-00001-of-00003) is too big for a phone anyway.
      return (await res.json())
        .filter(e => e.type === 'file' && /\.gguf$/i.test(e.path) && !/mmproj/i.test(e.path) && !/-\d{5}-of-\d{5}/.test(e.path))
        .map(e => ({ name: e.path, size: e.lfs?.size || e.size || 0 }))
        .sort((a, b) => a.size - b.size);
    },
  };
}

/** A link to a repo or to one file: https://huggingface.co/<owner>/<repo>[/resolve|blob/<rev>/<file>]. Also a bare "owner/repo". */
export function hfParse(text) {
  const t = text.trim().replace(/^hf\.co\//, `${HF}/`).replace(/\?.*$/, '');
  const m = t.match(/^(?:https?:\/\/(?:www\.)?huggingface\.co\/)?([\w.-]+\/[\w.-]+)(?:\/(?:resolve|blob)\/[^/]+\/(.+\.gguf))?\/?$/i);
  return m ? { repo: m[1], file: m[2] ? decodeURIComponent(m[2]) : null } : null;
}

/** The id of a local model from its file name: lower case, letters, digits and dots, 48 characters at most. */
export const hfModelId = file => basename(file).replace(/\.gguf$/i, '').toLowerCase().replace(/[^a-z0-9.]+/g, '-').replace(/^-|-$/g, '').slice(0, 48) || 'model';

/** The entry of a local model that comes from Hugging Face. [port] is the first free port. */
export function hfEntry(repo, file, size, port) {
  if (!REPO.test(String(repo)) || !/\.gguf$/i.test(String(file))) throw new Error('A model is a GGUF file of a repo owner/name.');
  return {
    name: basename(file).replace(/\.gguf$/i, ''), port, size: size ? gb(size) : '?', file: basename(file),
    url: `${HF}/${repo}/resolve/main/${file.split('/').map(encodeURIComponent).join('/')}`, repo,
  };
}
