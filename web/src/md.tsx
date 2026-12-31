// Markdown as elements, never as HTML text: what an agent writes cannot run in the page.
import { For, Index, type JSX, Match, Show, Switch, createEffect, createMemo, createSignal, on, onMount } from "solid-js"
import { type Token, type Tokens, lexer } from "marked"
import { risingText } from "./motion"
import { CopyButton } from "./ui"
import { diff, hunks } from "./diff"
import { PLAIN, paint } from "./paint"

type List = Token[] | undefined
/** marked reads these texts as a whole: a link by name can be far from its address, and it drops carriage returns. */
const WHOLE = /\r|^ {0,3}\[[^\]]+\]:/m
const safe = (href: string) => (/^(https?:|mailto:)/i.test(href) ? href : undefined)

/** `Index` keeps the element of each block while its text grows, so a streaming reply changes only its last words. */
export function Markdown(p: { text: string; picture?: (href: string) => JSX.Element }) {
  const all = createMemo<{ text: string; list: Token[]; whole: boolean }>(old => {
    const text = p.text
    // A text that grows keeps the blocks before its last one: each frame of a stream would else make every block again.
    if (old.text && text.startsWith(old.text)) {
      const whole = old.whole || WHOLE.test(text)
      if (!whole) {
        const last = old.list.findLastIndex(t => t.type !== "space"), keep = old.list.slice(0, Math.max(0, last))
        return { text, list: [...keep, ...lexer(text.slice(keep.reduce((n, t) => n + t.raw.length, 0)))], whole: false }
      }
      return { text, list: lexer(text), whole: true }
    }
    return { text, list: lexer(text), whole: WHOLE.test(text) }
  }, { text: "", list: [], whole: false })
  const tokens = createMemo(() => all().list.filter(t => t.type !== "space" && t.type !== "def"))
  let root!: HTMLDivElement
  onMount(() => { const rise = risingText(root); rise(); createEffect(on(() => p.text, rise, { defer: true })) })
  return <div ref={root} class="md"><Index each={tokens()}>{t => <Block t={t()} picture={p.picture} />}</Index></div>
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
  const all = createMemo<{ text: string; parts: [string, string][] }>(old => (plain() ? { text: "", parts: [] } : { text: p.text, parts: paint(p.text, old) }), { text: "", parts: [] })
  const parts = () => all().parts
  return (
    <figure class="code fence" classList={{ plain: plain() }}>
      <figcaption><span>{p.lang || "text"}</span><CopyButton text={() => p.text} label="Copy code" /></figcaption>
      <pre tabindex="0"><code><Show when={!plain()} fallback={p.text}><Index each={parts()}>{t => <span class={t()[0]}>{t()[1]}</span>}</Index></Show></code></pre>
    </figure>
  )
}

function Table(p: { t: Tokens.Table }) {
  const text = () => [p.t.header, ...p.t.rows].map(r => r.map(c => c.text).join("\t")).join("\n")
  return (
    <figure class="code">
      <figcaption><span>{p.t.rows.length === 1 ? "1 row" : `${p.t.rows.length} rows`}</span><CopyButton text={text} label="Copy table" /></figcaption>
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

const DIFF_CAP = 80
const split = (s: string) => (s ? s.replace(/\n$/, "").split("\n") : [])
/** A small line diff of an edit. Long diffs open incrementally so big files stay fast. */
export function Diff(p: { before: string; after: string; whole?: boolean }) {
  const lines = createMemo(() => (p.whole ? hunks(p.before, p.after) : diff(split(p.before), split(p.after))))
  const [limit, setLimit] = createSignal(DIFF_CAP)
  createEffect(() => { p.before; p.after; p.whole; setLimit(DIFF_CAP) })
  const shown = createMemo(() => (lines().length > limit() ? lines().slice(0, limit()) : lines()))
  const rest = () => lines().length - shown().length
  return (
    <div class="diff-wrap">
      <pre class="diff" tabindex="0"><For each={shown()}>{([k, l]) => <div class={k === "+" ? "add" : k === "-" ? "del" : ""}>{k === "~" ? l : `${k} ${l}`}</div>}</For></pre>
      <Show when={rest() > 0}><button type="button" class="b link diff-more" onClick={() => setLimit(n => (rest() <= 400 ? Infinity : n * 4))}>Show {rest() === 1 ? "1 more line" : `${rest()} more lines`}</button></Show>
    </div>
  )
}
