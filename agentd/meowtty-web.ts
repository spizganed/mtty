// A pi extension of MeowTTY: two web tools for small models, without keys.
// web_search: DuckDuckGo HTML results. web_fetch: a page as Markdown. Reddit, YouTube transcripts and plain text have their own paths.
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { Readability } from "@mozilla/readability";
import { parseHTML } from "linkedom";
import TurndownService from "turndown";
import { Type } from "typebox";

const UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36";
const LIMIT = 12000; // characters: a small model has a small context

const text = (t: string) => ({ content: [{ type: "text" as const, text: t }], details: {} });
const cut = (t: string, n: number) => (t.length > n ? t.slice(0, n) + `\n[cut: ${t.length - n} more characters]` : t);

async function get(url: string, signal?: AbortSignal, headers: Record<string, string> = {}) {
  const r = await fetch(url, { headers: { "user-agent": UA, "accept-language": "en", ...headers }, signal: AbortSignal.any([signal ?? new AbortController().signal, AbortSignal.timeout(20000)]) });
  if (r.status === 429) throw new Error(`The site limits requests (HTTP 429) for ${url}. Wait a few minutes and try again.`);
  if (!r.ok) throw new Error(`HTTP ${r.status} for ${url}`);
  return r;
}

async function search(query: string, signal?: AbortSignal) {
  const html = await (await get(`https://html.duckduckgo.com/html/?q=${encodeURIComponent(query)}`, signal)).text();
  const { document } = parseHTML(html);
  const out: string[] = [];
  for (const el of Array.from(document.querySelectorAll(".result")).slice(0, 8) as any[]) {
    const a = el.querySelector("a.result__a");
    if (!a) continue;
    const href = a.getAttribute("href") ?? "";
    const link = new URL(href, "https://duckduckgo.com").searchParams.get("uddg") ?? href;
    out.push(`${out.length + 1}. ${a.textContent.trim()}\n   ${link}\n   ${el.querySelector(".result__snippet")?.textContent.trim() ?? ""}`);
  }
  if (!out.length) throw new Error("No results, or DuckDuckGo asked for a check. Try again later or change the query.");
  return out.join("\n");
}

// Reddit blocks its JSON API for scripts but serves Atom feeds: a list gives post titles, a post gives the post and its comments.
async function reddit(url: URL, signal?: AbortSignal) {
  const xml = await (await get(`https://www.reddit.com${url.pathname.replace(/\/$/, "")}.rss?limit=40${url.search ? "&" + url.search.slice(1) : ""}`, signal)).text();
  const { document } = parseHTML(xml);
  const plain = (html: string) => parseHTML(`<body>${html}</body>`).document.body.textContent.replace(/\s+/g, " ").trim();
  return Array.from(document.querySelectorAll("entry")).slice(0, 40).map((e: any) => {
    const title = e.querySelector("title")?.textContent.trim();
    const author = e.querySelector("author name")?.textContent.trim() ?? "";
    const link = e.querySelector("link")?.getAttribute("href") ?? "";
    const body = plain(e.querySelector("content")?.textContent ?? "");
    return `- ${author}: ${title}\n  ${link}\n  ${body.slice(0, 700)}`;
  }).join("\n");
}

// YouTube gives caption files to web clients only with a token. The Android client gets them without one.
const YT_UA = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip";

async function youtube(url: URL, signal?: AbortSignal) {
  const id = url.hostname === "youtu.be" ? url.pathname.slice(1) : url.searchParams.get("v");
  const r = await fetch("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", {
    method: "POST",
    headers: { "content-type": "application/json", "user-agent": YT_UA },
    body: JSON.stringify({ context: { client: { clientName: "ANDROID", clientVersion: "20.10.38", androidSdkVersion: 34, hl: "en" } }, videoId: id }),
    signal: AbortSignal.any([signal ?? new AbortController().signal, AbortSignal.timeout(20000)]),
  });
  const info: any = await r.json();
  const title = info.videoDetails?.title ?? id;
  const tracks: any[] = info.captions?.playerCaptionsTracklistRenderer?.captionTracks ?? [];
  const track = tracks.find(t => t.languageCode?.startsWith("en")) ?? tracks[0];
  if (!track) return `# ${title}\nThis video has no captions.`;
  const xml = await (await get(track.baseUrl, signal, { "user-agent": YT_UA })).text();
  const entities: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', "#39": "'" };
  const lines = [...xml.matchAll(/<p [^>]*>([\s\S]*?)<\/p>/g)]
    .map(m => m[1].replace(/<[^>]+>/g, "").replace(/&(amp|lt|gt|quot|#39);/g, (_, e) => entities[e]).replace(/\s+/g, " ").trim())
    .filter(Boolean);
  return `# ${title}\nTranscript (${track.languageCode}):\n${lines.join(" ")}`;
}

async function page(url: URL, signal?: AbortSignal) {
  const r = await get(url.href, signal);
  const type = r.headers.get("content-type") ?? "";
  const body = await r.text();
  if (!type.includes("html")) return body;
  const { document } = parseHTML(body);
  const article = new Readability(document as any).parse();
  if (!article?.content) return cut(document.body?.textContent?.replace(/\s+/g, " ") ?? "", LIMIT);
  return `# ${article.title}\n\n${new TurndownService({ headingStyle: "atx" }).turndown(article.content)}`;
}

export default function (pi: ExtensionAPI) {
  pi.registerTool({
    name: "web_search",
    label: "Web search",
    description: "Search the web. Returns up to 8 results with title, link and a snippet. Use web_fetch to read a result.",
    parameters: Type.Object({ query: Type.String({ description: "The search query" }) }),
    async execute(_id, params, signal) {
      return text(await search(params.query, signal));
    },
  });

  pi.registerTool({
    name: "web_fetch",
    label: "Web fetch",
    description: "Read a web page as Markdown. Reddit posts give the post and top comments. YouTube links give the transcript. Long pages are cut.",
    parameters: Type.Object({
      url: Type.String({ description: "A http or https link" }),
      maxChars: Type.Optional(Type.Number({ description: `Characters to return, default ${LIMIT}` })),
    }),
    async execute(_id, params, signal) {
      const url = new URL(params.url);
      if (!/^https?:$/.test(url.protocol)) throw new Error("Only http and https links work");
      const host = url.hostname.replace(/^www\.|^old\.|^m\./, "");
      const body = host === "reddit.com" ? await reddit(url, signal)
        : host === "youtube.com" || host === "youtu.be" ? await youtube(url, signal)
        : await page(url, signal);
      return text(cut(body, Math.min(params.maxChars ?? LIMIT, 50000)));
    },
  });
}
