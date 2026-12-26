// Markdown as elements, never as HTML text: what an agent writes cannot run in the page.
import { For, Index, type JSX, Match, Show, Switch, createMemo } from "solid-js"
import { type Token, type Tokens, lexer } from "marked"
import { CopyButton } from "./ui"

type List = Token[] | undefined
/** marked reads these texts as a whole: a link by name can be far from its address, and it drops carriage returns. */
const WHOLE = /\r|^ {0,3}\[[^\]]+\]:/m
const safe = (href: string) => (/^(https?:|mailto:)/i.test(href) ? href : undefined)

/** `Index` keeps the element of each block while its text grows, so a streaming reply changes only its last words. */
export function Markdown(p: { text: string; picture?: (href: string) => JSX.Element }) {
  const all = createMemo<{ text: string; list: Token[] }>(old => {
    const text = p.text
    // A text that grows keeps the blocks before its last one: each frame of a stream would else make every block again.
    if (old.text && text.startsWith(old.text) && !WHOLE.test(text)) {
      const last = old.list.findLastIndex(t => t.type !== "space"), keep = old.list.slice(0, Math.max(0, last))
      return { text, list: [...keep, ...lexer(text.slice(keep.reduce((n, t) => n + t.raw.length, 0)))] }
    }
    return { text, list: lexer(text) }
  }, { text: "", list: [] })
  const tokens = createMemo(() => all().list.filter(t => t.type !== "space" && t.type !== "def"))
  return <div class="md"><Index each={tokens()}>{t => <Block t={t()} picture={p.picture} />}</Index></div>
}

type P = { t: Token; picture?: (href: string) => JSX.Element }
function Block(p: P) {
  const type = createMemo(() => p.t.type)
  const kids = () => (p.t as Tokens.Generic).tokens as List
  return (
    <Switch fallback={<p>{(p.t as Tokens.Text).text}</p>}>
      <Match when={type() === "paragraph" || type() === "text"}><p><Inline list={kids()} text={(p.t as Tokens.Text).text} picture={p.picture} /></p></Match>
      <Match when={type() === "heading"}><p class={`h h${(p.t as Tokens.Heading).depth}`} role="heading" aria-level={(p.t as Tokens.Heading).depth}><Inline list={kids()} picture={p.picture} /></p></Match>
      <Match when={type() === "code"}><Code text={(p.t as Tokens.Code).text} lang={(p.t as Tokens.Code).lang} /></Match>
      <Match when={type() === "list"}><Items t={p.t as Tokens.List} picture={p.picture} /></Match>
      <Match when={type() === "blockquote"}><blockquote><Index each={kids()?.filter(t => t.type !== "space")}>{t => <Block t={t()} picture={p.picture} />}</Index></blockquote></Match>
      <Match when={type() === "table"}><Table t={p.t as Tokens.Table} /></Match>
      <Match when={type() === "hr"}><hr /></Match>
    </Switch>
  )
}

function Items(p: { t: Tokens.List; picture?: P["picture"] }) {
  const rows = () => <Index each={p.t.items}>{i => <li classList={{ task: i().task }}><Show when={i().task}><span class="box" classList={{ on: !!i().checked }} /></Show><div><Index each={i().tokens.filter(t => t.type !== "space" && t.type !== "checkbox")}>{t => <Block t={t()} picture={p.picture} />}</Index></div></li>}</Index>
  return <Show when={p.t.ordered} fallback={<ul>{rows()}</ul>}><ol start={p.t.start || 1}>{rows()}</ol></Show>
}

export function Code(p: { text: string; lang?: string }) {
  const plain = () => p.text.length >= 60_000 || PLAIN.test(p.lang ?? "text")
  // The same part stays the same object: only the end of a growing block changes on screen.
  const parts = createMemo<[string, string][]>(old => (plain() ? [] : paint(p.text).map((t, i) => (old[i]?.[0] === t[0] && old[i][1] === t[1] ? old[i] : t))), [])
  return (
    <figure class="code">
      <figcaption><span>{p.lang || "text"}</span><CopyButton text={() => p.text} label="Copy the code" /></figcaption>
      <pre tabindex="0"><code><Show when={!plain()} fallback={p.text}><Index each={parts()}>{t => <span class={t()[0]}>{t()[1]}</span>}</Index></Show></code></pre>
    </figure>
  )
}

const PLAIN = /^(text|txt|plain|output|log|markdown|md)?$/i
// Comments, strings, numbers and the words of most languages, the four kinds that the app colors. Not a parser: it colors what a reader looks for.
const PARTS = /(\/\/[^\n]*|\/\*[\s\S]*?\*\/|(?:^|(?<=\s))#(?!\[|include|define)[^\n]*|<!--[\s\S]*?-->)|("(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|`(?:\\.|[^`\\])*`)|\b(\d[\w.]*)\b|\b(as|async|await|break|case|catch|class|const|continue|def|defer|do|done|elif|else|enum|esac|export|extends|fi|finally|fn|for|from|fun|func|function|if|impl|import|in|interface|internal|is|let|loop|match|mod|mut|new|not|null|nil|None|object|of|or|and|override|package|private|protected|pub|public|raise|return|self|static|struct|suspend|super|switch|then|this|throw|trait|true|false|True|False|try|type|typeof|undefined|unsafe|use|using|val|var|void|when|where|while|with|yield|select|from|where|insert|update|delete)\b/gm
function paint(text: string): [string, string][] {
  const out: [string, string][] = []
  let at = 0
  for (const m of text.matchAll(PARTS)) {
    if (m.index > at) out.push(["", text.slice(at, m.index)])
    out.push([["c-comment", "c-string", "c-number", "c-word"][m.slice(1).findIndex(x => x !== undefined)], m[0]])
    at = m.index + m[0].length
  }
  out.push(["", text.slice(at)])
  return out
}

function Table(p: { t: Tokens.Table }) {
  const text = () => [p.t.header, ...p.t.rows].map(r => r.map(c => c.text).join("\t")).join("\n")
  return (
    <figure class="code">
      <figcaption><span>{p.t.rows.length === 1 ? "1 row" : `${p.t.rows.length} rows`}</span><CopyButton text={text} label="Copy the table" /></figcaption>
      <div class="scroll-x" tabindex="0">
        <table>
          <thead><tr><Index each={p.t.header}>{(c, i) => <th style={{ "text-align": p.t.align[i] ?? undefined }}><Inline list={c().tokens} /></th>}</Index></tr></thead>
          <tbody><Index each={p.t.rows}>{r => <tr><Index each={r()}>{(c, i) => <td style={{ "text-align": p.t.align[i] ?? undefined }}><Inline list={c().tokens} /></td>}</Index></tr>}</Index></tbody>
        </table>
      </div>
    </figure>
  )
}

function Inline(p: { list: List; text?: string; picture?: P["picture"] }): JSX.Element {
  return <Show when={p.list?.length} fallback={p.text}><Index each={p.list}>{t => <Span t={t()} picture={p.picture} />}</Index></Show>
}
function Span(p: P) {
  const type = createMemo(() => p.t.type)
  const t = () => p.t as Tokens.Generic
  const kids = () => <Inline list={t().tokens} text={plain(t().text)} picture={p.picture} />
  return (
    <Switch fallback={<>{plain(t().text ?? t().raw)}</>}>
      <Match when={type() === "strong"}><strong>{kids()}</strong></Match>
      <Match when={type() === "em"}><em>{kids()}</em></Match>
      <Match when={type() === "del"}><del>{kids()}</del></Match>
      <Match when={type() === "codespan"}><code>{plain(t().text)}</code></Match>
      <Match when={type() === "br"}><br /></Match>
      <Match when={type() === "link"}><Show when={safe(t().href)} fallback={<span class="path">{kids()}</span>}><a href={safe(t().href)} target="_blank" rel="noreferrer noopener">{kids()}</a></Show></Match>
      <Match when={type() === "image"}>{p.picture?.(t().href) ?? t().text}</Match>
    </Switch>
  )
}

const ENTITY: Record<string, string> = { "&amp;": "&", "&lt;": "<", "&gt;": ">", "&quot;": '"', "&#39;": "'" }
/** marked escapes some text for HTML. Here it is text. */
const plain = (s?: string) => s?.replace(/&(?:amp|lt|gt|quot|#39);/g, e => ENTITY[e])

/** A small line diff of an edit. Long texts show as they are: mttyd cuts them at 4000 characters. */
export function Diff(p: { before: string; after: string }) {
  const lines = createMemo(() => diff(p.before ? p.before.split("\n") : [], p.after.split("\n")))
  return <pre class="diff" tabindex="0"><For each={lines()}>{([k, l]) => <div class={k === "+" ? "add" : k === "-" ? "del" : ""}>{`${k} ${l}`}</div>}</For></pre>
}
function diff(a: string[], b: string[]): [string, string][] {
  const n = a.length, m = b.length
  if (n * m > 250_000) return [...a.map(l => ["-", l] as [string, string]), ...b.map(l => ["+", l] as [string, string])]
  const t = Array.from({ length: n + 1 }, () => new Uint16Array(m + 1))
  for (let i = n - 1; i >= 0; i--) for (let j = m - 1; j >= 0; j--) t[i][j] = a[i] === b[j] ? t[i + 1][j + 1] + 1 : Math.max(t[i + 1][j], t[i][j + 1])
  const out: [string, string][] = []
  for (let i = 0, j = 0; i < n || j < m; ) {
    if (i < n && j < m && a[i] === b[j]) out.push([" ", a[i]]), i++, j++
    else if (j >= m || (i < n && t[i + 1][j] >= t[i][j + 1])) out.push(["-", a[i++]])
    else out.push(["+", b[j++]])
  }
  return out
}
