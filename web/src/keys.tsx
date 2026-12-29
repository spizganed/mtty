// Keys: the vault of the app on the page of a PC, as in KeysPage.kt and KeyCards.kt. The app has the keys and decides (PcKeys.kt). A secret comes only after the screen
// lock on the phone, one at a time. It lives in one signal of its entry and nowhere else, for 30 s at most and only while the page is on screen.
import { For, type JSX, Show, createEffect, createMemo, createRoot, createSignal, on, onCleanup } from "solid-js"
import { createStore, reconcile, unwrap } from "solid-js/store"
import { MARKS } from "./gen"
import { Page } from "./page"
import { link, send, setToast } from "./state"
import "./keys.css"
import { Button, CopyButton, Dialog, Fold, Icon, Mark, Switch, copy, enter, focusSelf, rise } from "./ui"

interface Field { label: string; var: string; secret: boolean; file?: string; size?: number; value?: string }
interface Key { key: number; name: string; service: string; ask: boolean; ssh: boolean; now: boolean; fields: Field[] }
interface Ask { question: number; name: string; why: string; from: string; session: string; service: string; form: boolean; sign: boolean; command: string; stays?: boolean; fields: Field[] }
interface Kind { id: string; title: string; icon: string; words: string; fields: Field[] }
interface Draft { name: string; service: string; fields: (Field & { at: number; length: number })[] }
interface Answer { ok: boolean; error?: string; keys?: Key[]; asks?: Ask[]; kinds?: Kind[]; key?: number; value?: string; note?: string; public?: string; fingerprint?: string; fields?: Field[]; draft?: Draft }

const SHOWN_MS = 30_000, LIST_MS = 8_000, ANSWER_MS = 140_000, FILE_MAX = 256 * 1024, PASTE = 15, SEARCH_FROM = 8, ARM_MS = 500
const DOTS = "••••••••", CONFIRM = "Confirm on your phone"
const ASK_INFO = "mtty asks you before each use of this key and shows the command, if there is one. The agent waits for your answer, and gets no key while mtty is closed."
const ABOUT = "Agents see the names of your keys and use them in commands, and mtty hides the values in the output. SSH keys never leave the app. Other keys can reach Linux, where a harmful program could read them."

// ---- the link to the app

let seq = 0
const waiting = new Map<number, { done: (r: Answer) => void; confirm?: () => void }>()
/** A `key-res` or a `key-news` of mttyd (state.ts). */
export function take(m: Answer & { t: string; id?: number; wait?: boolean }) {
  if (m.t === "key-news") return void (users && load())
  const w = waiting.get(m.id!)
  if (m.wait) return w?.confirm?.()
  w?.done(m)
}
/** `confirm` runs when the user has to answer on the phone. */
function ask(what: string, fields: object = {}, confirm?: () => void): Promise<Answer> {
  return new Promise(done => {
    const id = ++seq
    const end = (r: Answer) => { clearTimeout(late); waiting.delete(id); done(r) }
    const late = setTimeout(() => end({ ok: false, error: "The phone did not answer." }), what === "list" || what === "kinds" ? LIST_MS : ANSWER_MS)
    waiting.set(id, { done: end, confirm })
    if (!send("key", { id, what, ...fields })) end({ ok: false, error: "The phone is not connected." })
  })
}

const [vault, setVault] = createStore({ keys: null as Key[] | null, asks: [] as Ask[], kinds: [] as Kind[] })
const [failed, setFailed] = createSignal<string | null>(null)
let users = 0, loading: Promise<void> | undefined, again = false
/** Reads the names again. A call while one runs reads once more after it. */
function load(): Promise<void> {
  if (loading) { again = true; return loading }
  return (loading = (async () => {
    do {
      again = false
      const r = await ask("list")
      setFailed(r.ok ? null : r.error ?? "The phone did not answer.")
      if (r.ok) { setVault("keys", reconcile(r.keys ?? [], { key: "key" })); setVault("asks", reconcile(r.asks ?? [], { key: "question" })) }
      if (r.ok && !vault.kinds.length) setVault("kinds", (await ask("kinds")).kinds ?? [])
    } while (again)
    loading = undefined
  })())
}
createRoot(() => createEffect(on(link, now => {
  // A new link never gets the answer to an old question.
  if (now !== "open") for (const w of [...waiting.values()]) w.done({ ok: false, error: "The phone is not connected." })
  else if (users) void load()
}, { defer: true })))
/** The part that shows keys is on the page. */
function use() { users++; void load(); onCleanup(() => users--) }

const kindOf = (id: string) => vault.kinds.find(k => k.id === id)

// ---- marks

/** Material Icons, Round and Baseline (Apache 2.0), as KeyForm.kt has them. */
const SYMBOLS: Record<string, string> = {
  key: "M12.65 10A5.99 5.99 0 0 0 7 6c-3.31 0-6 2.69-6 6s2.69 6 6 6a5.99 5.99 0 0 0 5.65-4H17v4h4v-4h2v-4H12.65zM7 14c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2z",
  cloud: "M19.35 10.04A7.49 7.49 0 0 0 12 4C9.11 4 6.6 5.64 5.35 8.04A5.994 5.994 0 0 0 0 14c0 3.31 2.69 6 6 6h13c2.76 0 5-2.24 5-5 0-2.64-2.05-4.78-4.65-4.96z",
  bolt: "M11 21h-1l1-7H7.5c-.88 0-.33-.75-.31-.78C8.48 10.94 10.42 7.54 13.01 3h1l-1 7h3.51c.4 0 .62.19.4.66C12.97 17.55 11 21 11 21z",
  image: "M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z",
  mail: "M20 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zm0 4l-8 5-8-5V6l8 5 8-5v2z",
  login: "M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z",
  oauth: "M20 7h-5V4c0-1.1-.9-2-2-2h-2c-1.1 0-2 .9-2 2v3H4c-1.1 0-2 .9-2 2v11c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V9c0-1.1-.9-2-2-2zM9 12c.83 0 1.5.67 1.5 1.5S9.83 15 9 15s-1.5-.67-1.5-1.5S8.17 12 9 12zm3 6H6v-.75c0-1 2-1.5 3-1.5s3 .5 3 1.5V18zm1-9h-2V4h2v5zm5 7.5h-4V15h4v1.5zm0-3h-4V12h4v1.5z",
  wifi: "M1 9l2 2c4.97-4.97 13.03-4.97 18 0l2-2C16.93 2.93 7.08 2.93 1 9zm8 8l3 3 3-3a4.237 4.237 0 0 0-6 0zm-4-4l2 2a7.074 7.074 0 0 1 10 0l2-2C15.14 9.14 8.87 9.14 5 13z",
  Paste: "M19 2h-4.18C14.4.84 13.3 0 12 0c-1.3 0-2.4.84-2.82 2H5c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-7 0c.55 0 1 .45 1 1s-.45 1-1 1-1-.45-1-1 .45-1 1-1zm7 18H5V4h2v3h10V4h2v16z",
  Delete: "M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V9c0-1.1-.9-2-2-2H8c-1.1 0-2 .9-2 2v10zM18 4h-2.5l-.71-.71c-.18-.18-.44-.29-.7-.29H9.91c-.26 0-.52.11-.7.29L8.5 4H6c-.55 0-1 .45-1 1s.45 1 1 1h12c.55 0 1-.45 1-1s-.45-1-1-1z",
}
/** generalKeyIcon in KeyForm.kt, where the app has an icon of its own. */
const GENERAL: Record<string, string> = { chat: "Chats", search: "Search", phone: "Phone", storage: "Layers", database: "Servers", folder: "Folder", certificate: "Guard", file: "File", ssh: "Terminal", computer: "Laptop" }
const Sym = (p: { name: string; size?: number }) => <Show when={SYMBOLS[p.name]} fallback={<Icon name={p.name} size={p.size} />}>{d => <svg class="icon" width={p.size ?? 24} height={p.size ?? 24} viewBox="0 0 24 24" aria-hidden="true"><path d={d()} fill="currentColor" stroke="none" /></svg>}</Show>
/** The mark of a service: its brand when the page has it, else what it is. */
function KeyMark(p: { service: string }) {
  const icon = () => kindOf(p.service)?.icon ?? "key"
  return <Show when={icon() in MARKS} fallback={<Sym name={GENERAL[icon()] ?? (icon() in SYMBOLS ? icon() : "key")} size={20} />}><Mark agent={icon()} size={20} /></Show>
}

// ---- the page

const slide = (el: Element) => enter(el, [{ opacity: 0, transform: "translateX(24px)" }, { opacity: 1, transform: "none" }], "push")
const Head = (p: { title: string; back: () => void; children?: JSX.Element }) => <div class="ky-head"><Button kind="bar" label="Back" onClick={p.back}><Icon name="Back" /></Button><h2 class="grow">{p.title}</h2>{p.children}</div>
const Phone = () => <span class="ky-phone" role="status"><Icon name="Phone" size={16} />{CONFIRM}</span>

type At = { at: "kinds"; form?: Form } | { at: "form"; form: Form } | { at: "entry"; key: number }

export default function KeysPage(p: { menu: () => void }) {
  const [at, setAt] = createSignal<At | null>(null)
  const [query, setQuery] = createSignal("")
  const [about, setAbout] = createSignal(false)
  /** What waits for the answer to "Discard your changes?". */
  const [asking, setAsking] = createSignal<(() => void) | null>(null)
  use()
  const go = (to: At | null) => {
    const now = at(), form = now && "form" in now ? now.form : undefined
    if (form?.changed() && !(to && "form" in to && to.form === form)) setAsking(() => () => setAt(to))
    else setAt(to)
  }
  const shown = createMemo(() => { const a = at(); return a?.at === "entry" ? a.key : null })
  // Removed on the phone, or its hour is over.
  createEffect(() => { if (shown() !== null && vault.keys && !vault.keys.some(k => k.key === shown())) setAt(null) })
  const found = () => {
    const q = query().trim().toLowerCase(), all = vault.keys ?? []
    return [...all].sort((a, b) => a.name.toLowerCase().localeCompare(b.name.toLowerCase()))
      .filter(k => all.length < SEARCH_FROM || [k.name, kindOf(k.service)?.title, kindOf(k.service)?.words, ...k.fields.map(f => f.var)].some(w => w?.toLowerCase().includes(q)))
  }
  const saved = async (key: number) => { await load(); setAt({ at: "entry", key }) } // the list first: an entry that is not in it closes
  return (
    <Page title="Keys" wide menu={p.menu}>
      <Show when={failed()}><p class="note bad" role="alert">{failed()} <Button class="link" onClick={() => void load()}>Try Again</Button></p></Show>
      <Show when={vault.keys} fallback={<Show when={!failed()}><p class="note"><span class="spin" /> Loading</p></Show>}>
        <div class="ky" classList={{ "ky-in": !!at() }}>
          <div class="ky-list">
            <div class="ky-top">
              <Show when={vault.keys!.length >= SEARCH_FROM}><label class="search"><Icon name="Search" size={18} /><input placeholder="Search keys" aria-label="Search keys" value={query()} onInput={e => setQuery(e.currentTarget.value)} /></label></Show>
              <Button kind="bar" label="About Keys" onClick={() => setAbout(true)}><Icon name="Info" size={20} /></Button>
              <Button onClick={() => go({ at: "kinds" })}><Icon name="Plus" size={18} />Add</Button>
            </div>
            <KeyNeeded />
            <Show when={found().length} fallback={<Show when={vault.keys!.length} fallback={<div class="ky-empty"><Sym name="key" /><span>No keys yet</span></div>}><p class="note">No matches.</p></Show>}>
              <div class="group"><For each={found()}>{k => (
                <button type="button" class="set-row ky-row" aria-current={shown() === k.key ? "true" : undefined} onClick={() => go({ at: "entry", key: k.key })}>
                  <KeyMark service={k.service} /><b class="grow">{k.name}</b><Show when={k.now || k.ask}><small>{k.now ? "Only now" : "Asks"}</small></Show><Icon name="Next" size={18} class="dim" />
                </button>
              )}</For></div>
            </Show>
          </div>
          <div class="ky-side"><Show when={at()} keyed>{a => (
            a.at === "entry" ? <Show when={vault.keys!.find(k => k.key === a.key)}>{k => <Entry k={k()} onBack={() => go(null)} onEdit={form => go({ at: "form", form })} />}</Show>
              : a.at === "form" ? <FormPage form={a.form} onBack={() => go(a.form.old ? { at: "entry", key: a.form.old.key } : null)} onKind={() => setAt({ at: "kinds", form: a.form })} onSaved={saved} />
              : <Kinds choosing={!!a.form} onBack={() => (a.form ? setAt({ at: "form", form: a.form }) : go(null))} onPick={(k, text) => {
                if (a.form) { a.form.service(k.id); setAt({ at: "form", form: a.form }) }
                else { const form = newForm(k); setAt({ at: "form", form }); if (text) form.type(0, text) }
              }} />
          )}</Show></div>
        </div>
      </Show>
      <Show when={about()}><Dialog title="Keys" onClose={() => setAbout(false)} buttons={<Button kind="main" onClick={() => setAbout(false)}>Got It</Button>}><p>{ABOUT}</p></Dialog></Show>
      <Show when={asking()}>
        <Dialog title="Discard your changes?" onClose={() => setAsking(null)} buttons={<><Button onClick={() => setAsking(null)}>Keep Editing</Button><Button kind="stop" onClick={() => { const then = asking()!; setAsking(null); then() }}>Discard</Button></>}><p>What you typed on this page is not saved.</p></Dialog>
      </Show>
    </Page>
  )
}

/** What a new entry can be. `choosing`: only the service of the open form. */
function Kinds(p: { choosing: boolean; onBack: () => void; onPick: (k: Kind, text?: string) => void }) {
  const [query, setQuery] = createSignal("")
  const [error, setError] = createSignal<string | null>(null)
  const q = () => query().trim().toLowerCase()
  const found = () => vault.kinds.filter(k => k.id !== "other" && [k.title, k.words, ...k.fields.map(f => f.var)].some(w => w.toLowerCase().includes(q())))
  const other = () => kindOf("other")
  // Only a page with https may read the clipboard. Else the field of the form takes the paste.
  const paste = async () => {
    const text = navigator.clipboard?.readText ? await navigator.clipboard.readText().catch(() => null) : null
    if (text !== null && !text.trim()) setError("The clipboard is empty.")
    else if (other()) p.onPick(other()!, text ?? undefined)
  }
  return (
    <div class="ky-page" ref={slide}>
      <Head title={p.choosing ? "Service" : "Add"} back={p.onBack}><Show when={!p.choosing}><Button onClick={paste}><Sym name="Paste" size={18} />Paste</Button></Show></Head>
      <Show when={error()}><p class="note bad" role="alert">{error()}</p></Show>
      <div class="ky-top"><label class="search"><Icon name="Search" size={18} /><input placeholder="Search services" aria-label="Search services" value={query()} ref={el => queueMicrotask(() => focusSelf(el))} onInput={e => setQuery(e.currentTarget.value)} /></label></div>
      <div class="group">
        <For each={found()}>{k => <button type="button" class="set-row ky-row" onClick={() => p.onPick(k)}><KeyMark service={k.id} /><b class="grow">{k.title}</b><Icon name="Next" size={18} class="dim" /></button>}</For>
        <Show when={other() && (!found().length || "other".includes(q()))}><button type="button" class="set-row ky-row" onClick={() => p.onPick(other()!)}><KeyMark service="other" /><b class="grow">Other</b><Icon name="Next" size={18} class="dim" /></button></Show>
      </div>
    </div>
  )
}

/** One entry. A secret shows as dots until the phone allows this one. */
function Entry(p: { k: Key; onBack: () => void; onEdit: (f: Form) => void }) {
  const [more, setMore] = createSignal<Answer | null>(null)
  const [error, setError] = createSignal<string | null>(null)
  /** What waits for the phone: the place of a field, or an action. */
  const [busy, setBusy] = createSignal<number | "ask" | "remove" | null>(null)
  const [confirm, setConfirm] = createSignal(false)
  const [removing, setRemoving] = createSignal(false)
  /** The one secret that the phone let through. */
  const [held, setHeld] = createSignal<{ i: number; value: string } | null>(null)
  let timer = 0
  const drop = () => { clearTimeout(timer); setHeld(null) }
  const hidden = () => { if (document.hidden) drop() }
  document.addEventListener("visibilitychange", hidden)
  addEventListener("pagehide", drop)
  onCleanup(() => { drop(); document.removeEventListener("visibilitychange", hidden); removeEventListener("pagehide", drop) })
  createEffect(on(() => [p.k.key, p.k.name, JSON.stringify(p.k.fields)].join(), async () => { drop(); const r = await ask("open", { key: p.k.key }); if (r.ok) setMore(r); else setError(r.error!) }))

  async function run(what: string, as: number | "ask" | "remove", fields: object = {}) {
    if (busy() !== null) return null
    setBusy(as); setError(null)
    const r = await ask(what, { key: p.k.key, ...fields }, () => setConfirm(true))
    setBusy(null); setConfirm(false)
    if (!r.ok) setError(r.error ?? "That did not work.")
    return r.ok ? r : null
  }
  /** Gets the secret of field `i`, and copies it when the browser still lets the page do that. */
  async function show(i: number, thenCopy = false) {
    drop()
    const r = await run("show", i, { field: i })
    if (r?.value === undefined) return
    if (document.hidden) return void setError("This page was not on screen. Try again.")
    if (thenCopy && await copy(r.value)) return void setToast({ text: `${p.k.fields[i].label} copied` })
    setHeld({ i, value: r.value })
    timer = window.setTimeout(drop, SHOWN_MS)
  }
  const field = (i: number) => more()?.fields?.[i]
  const words = (f: Field, i: number) => (f.file !== undefined ? (field(i)?.file ? `${field(i)!.file} · ${field(i)!.size} bytes` : "") : f.secret ? (held()?.i === i ? held()!.value : DOTS) : field(i)?.value ?? "")
  return (
    <div class="ky-page" ref={slide}>
      <Head title={p.k.name} back={p.onBack}><Show when={more()}><Button kind="bar" label="Edit" onClick={() => p.onEdit(editForm(p.k, more()!))}><Icon name="Pen" /></Button></Show></Head>
      <Show when={error()}><p class="note bad" role="alert">{error()}</p></Show>
      <h4>{kindOf(p.k.service)?.title ?? "Other"}</h4>
      <div class="group">
        <For each={p.k.fields}>{(f, i) => (
          <div class="set-row ky-row">
            <span class="grow"><b>{f.label}</b><Show when={busy() === i() && confirm()} fallback={<small classList={{ "ky-value": held()?.i === i() }}>{words(f, i())}</small>}><Phone /></Show></span>
            <Show when={f.file === undefined}>
              <Show when={f.secret && held()?.i !== i()} fallback={<><Show when={f.secret}><Button onClick={drop}>Hide</Button></Show><CopyButton label={`Copy ${f.label}`} text={() => words(f, i())} /></>}>
                <Button disabled={busy() !== null} onClick={() => void show(i())}>Show</Button>
                <Button kind="bar" class="small" label={`Copy ${f.label}`} disabled={busy() !== null} onClick={() => void show(i(), true)}><Icon name="Copy" size={18} /></Button>
              </Show>
            </Show>
          </div>
        )}</For>
        <Show when={more()?.public}><div class="set-row ky-row"><span class="grow"><b>Public Key</b></span><CopyButton label="Copy public key" text={() => more()!.public!} /></div></Show>
      </div>
      <Show when={more()?.fingerprint}><p class="ky-foot">{more()!.fingerprint}</p></Show>
      <Show when={more()?.note}><div class="group"><div class="set-row ky-row"><span class="grow"><b>Note</b><small>{more()!.note}</small></span></div></div></Show>
      <div class="group"><AskRow on={p.k.ask} disabled={busy() !== null} confirm={busy() === "ask" && confirm()} onChange={on => void run("ask", "ask", { on })} /></div>
      <div class="group"><button type="button" class="set-row ky-row bad" disabled={busy() !== null} onClick={() => setRemoving(true)}><Sym name="Delete" /><b class="grow">Remove</b><Show when={busy() === "remove" && confirm()}><Phone /></Show></button></div>
      <Show when={removing()}>
        <Dialog title={`Remove ${p.k.name}?`} onClose={() => setRemoving(false)} buttons={<><Button onClick={() => setRemoving(false)}>Cancel</Button><Button kind="stop" onClick={() => { setRemoving(false); void run("remove", "remove") }}>Remove</Button></>}><p>mtty cannot bring it back.</p></Dialog>
      </Show>
    </div>
  )
}

function AskRow(p: { on: boolean; disabled?: boolean; confirm?: boolean; onChange: (on: boolean) => void }) {
  const [info, setInfo] = createSignal(false)
  return (
    <div class="set-row ky-row">
      <Icon name="Ask" /><b>Ask each time</b><Button kind="bar" class="small" label="About Ask each time" onClick={() => setInfo(true)}><Icon name="Info" size={18} /></Button>
      <span class="grow"><Show when={p.confirm}><Phone /></Show></span>
      <Switch label="Ask each time" on={p.on} disabled={p.disabled} onChange={p.onChange} />
      <Show when={info()}><Dialog title="Ask each time" onClose={() => setInfo(false)} buttons={<Button kind="main" onClick={() => setInfo(false)}>Got It</Button>}><p>{ASK_INFO}</p></Dialog></Show>
    </div>
  )
}

// ---- the form (KeyForm.kt)

/** A field while the user edits it. `old`: its place in the entry, whose value it keeps until `typed`. `data`: a file in base64. */
interface Typing { old?: number; label: string; var: string; secret: boolean; file?: string; text: string; data?: string; typed: boolean; create?: boolean }
interface Typed { name: string; service: string; note: string; ask: boolean; fields: Typing[] }
const full = (f: Typing) => !!f.create || (f.typed ? (f.file !== undefined ? !!f.data : !!f.text.trim()) : f.old !== undefined)
const blank = (f: Field): Typing => ({ label: f.label, var: f.var, secret: f.secret, file: f.file, text: "", typed: false })
/** variableOf in KeyKinds.kt, for a suggestion: the app checks the name. */
const variableOf = (text: string, among: string[] = []) => {
  const clean = text.toUpperCase().replace(/[^A-Z0-9]+/g, "_").replace(/^_+|_+$/g, "").slice(0, 48).replace(/_+$/, "") || "KEY", name = /^\d/.test(clean) ? `KEY_${clean}` : clean
  for (let i = 1; ; i++) { const n = i === 1 ? name : `${name}_${i}`; if (!among.includes(n)) return n }
}
type Form = ReturnType<typeof makeForm>
const newForm = (k: Kind) => makeForm({ name: k.id === "other" ? "" : k.title, service: k.id, note: "", ask: false, fields: k.fields.map(blank) })
const editForm = (k: Key, more: Answer) => makeForm({ name: k.name, service: k.service, note: more.note ?? "", ask: k.ask, fields: (more.fields ?? []).map((f, old) => ({ ...blank(f), old, text: f.value ?? "" })) }, k)

function makeForm(from: Typed, old?: Key) {
  const start = JSON.stringify(from)
  const [f, set] = createStore<Typed>(JSON.parse(start))
  const changed = () => JSON.stringify(f) !== start
  /** A paste of a known shape into an empty form fills all of it. The app says where each value stands in the text. */
  async function type(i: number, text: string) {
    const empty = !old && !f.fields.some(full)
    set("fields", i, { text, typed: true, create: false })
    if (!empty || text.length <= PASTE) return
    const d = (await ask("read", { text })).draft
    if (!d || f.fields[i]?.text !== text || (d.service !== f.service && f.service !== "other" && f.service !== "file")) return
    if (!f.name.trim() || f.name === kindOf(f.service)?.title) set("name", d.name)
    set("service", d.service)
    set("fields", d.fields.map(x => { const v = text.slice(x.at, x.at + x.length); return { ...blank(x), text: x.file === undefined ? v : "", data: x.file === undefined ? undefined : base64(new TextEncoder().encode(v)), typed: !!v } }))
  }
  return {
    f, set, old, changed, type,
    service: (id: string) => set("service", id),
    /** The one field of a new "Other" entry takes its variable from the name, until the user changes the variable. */
    rename(to: string) {
      if (!old && f.fields.length === 1 && f.service === "other" && f.fields[0].var === variableOf(f.name)) set("fields", 0, "var", variableOf(to))
      set("name", to)
    },
    /** What goes to the app: of an entry only what changed, and a value only when the user typed it. */
    message() {
      const was = JSON.parse(start) as Typed, now = unwrap(f), out: Record<string, unknown> = {}
      for (const k of ["name", "service", "note", "ask"] as const) if (!old || now[k] !== was[k]) out[k] = now[k]
      if (!old || JSON.stringify(now.fields) !== JSON.stringify(was.fields)) out.fields = now.fields.map(x => ({
        old: x.old, label: x.label, var: x.var, secret: x.secret, file: x.file, create: x.create || undefined, ...(x.typed && !x.create ? (x.file !== undefined ? { data: x.data ?? "" } : { value: x.text }) : {}),
      }))
      return out
    },
  }
}

const base64 = (b: Uint8Array) => { let s = ""; for (let i = 0; i < b.length; i += 8192) s += String.fromCharCode(...b.subarray(i, i + 8192)); return btoa(s) }
/** Dots with no password field: a browser would offer to keep the key, and its spell check could send it away. */
const MASKS = CSS.supports("-webkit-text-security", "disc")
const QUIET = { autocomplete: "off", autocapitalize: "off", spellcheck: false, "data-1p-ignore": "", "data-lpignore": "true", "data-bwignore": "" } as const

/** The value of a field: dots for a secret, plain for a user name, a button for a file. */
function Value(p: { f: Typing; label: string; onText: (text: string) => void; onFile: (name: string, data: string) => void }) {
  let pick!: HTMLInputElement
  const [error, setError] = createSignal(false)
  const hint = () => (p.f.create ? "New key" : p.f.old !== undefined && p.f.secret && !p.f.typed ? DOTS : "")
  const cls = () => (p.f.secret ? "field ky-secret" : "field")
  return (
    <Show when={p.f.file !== undefined} fallback={
      <Show when={p.f.var === "ssh"} fallback={<input class={cls()} type={p.f.secret && !MASKS ? "password" : "text"} aria-label={p.label} placeholder={hint()} value={p.f.text} {...QUIET} onInput={e => p.onText(e.currentTarget.value)} onPaste={e => {
        // An input drops the line ends of a paste, and an .env or a key needs them.
        const text = e.clipboardData?.getData("text/plain") ?? ""
        if (!e.currentTarget.value && text.trim().includes("\n")) { e.preventDefault(); p.onText(text) }
      }} />}>
        <textarea class={cls()} rows="4" aria-label={p.label} placeholder={hint()} value={p.f.text} {...QUIET} onInput={e => p.onText(e.currentTarget.value)} />
      </Show>
    }>
      <div class="ky-file">
        <span class="grow">{p.f.file || (p.f.old !== undefined ? "" : p.label)}</span>
        <input ref={pick} type="file" aria-label={p.label} onChange={async e => {
          const file = e.currentTarget.files?.[0]
          e.currentTarget.value = ""
          if (!file) return
          const data = file.size && file.size <= FILE_MAX ? await file.arrayBuffer().catch(() => null) : null
          setError(!data)
          if (data) p.onFile(file.name, base64(new Uint8Array(data)))
        }} />
        <Button onClick={() => pick.click()}>{p.f.file ? "Replace" : "Choose"}</Button>
      </div>
      <Show when={error()}><p class="bad" role="alert">Could not read the file (256 KB max).</p></Show>
    </Show>
  )
}

function FormPage(p: { form: Form; onBack: () => void; onKind: () => void; onSaved: (key: number) => void }) {
  const { f, set, old } = p.form
  const [error, setError] = createSignal<string | null>(null)
  const [busy, setBusy] = createSignal(false)
  const [confirm, setConfirm] = createSignal(false)
  const [open, setOpen] = createSignal<number | null>(null)
  const ready = () => !!f.name.trim() && f.fields.some(full) && !busy()
  async function save() {
    if (!ready()) return
    setBusy(true); setError(null)
    const r = await ask(old ? "edit" : "add", { ...(old ? { key: old.key } : {}), ...p.form.message() }, () => setConfirm(true))
    setBusy(false); setConfirm(false)
    if (r.ok) p.onSaved(r.key!)
    else setError(r.error ?? "That did not work.")
  }
  return (
    <div class="ky-page" ref={slide}>
      <Head title={old ? "Edit" : "Add"} back={p.onBack}><Show when={confirm()}><Phone /></Show><Button kind="main" disabled={!ready()} onClick={save}>Save</Button></Head>
      <Show when={error()}><p class="note bad" role="alert">{error()}</p></Show>
      <div class="group">
        <div class="ky-field"><label>Name<input class="field" value={f.name} {...QUIET} onInput={e => p.form.rename(e.currentTarget.value)} /></label></div>
        <button type="button" class="set-row ky-row" onClick={p.onKind}><KeyMark service={f.service} /><b class="grow">Service</b><small>{kindOf(f.service)?.title ?? "Other"}</small><Icon name="Next" size={18} class="dim" /></button>
      </div>
      <For each={f.fields}>{(x, i) => (
        <div class="group">
          <div class="ky-field">
            <div class="ky-var"><small class="dim">{x.label}</small><Show when={x.var !== "ssh"}><Button aria-expanded={open() === i()} title="Field options" onClick={() => setOpen(open() === i() ? null : i())}>{x.var}</Button></Show></div>
            <Value f={x} label={x.label} onText={t => void p.form.type(i(), t)} onFile={(file, data) => set("fields", i(), { file, data, typed: true })} />
            <Show when={x.var !== "ssh"}><Fold open={open() === i()}><div class="ky-options">
              <label>Label<input class="field" value={x.label} {...QUIET} onInput={e => set("fields", i(), "label", e.currentTarget.value)} /></label>
              <label>Variable<input class="field" value={x.var} {...QUIET} onInput={e => { const v = e.currentTarget.value.toUpperCase().replace(/ /g, "_"); e.currentTarget.value = v; set("fields", i(), "var", v) }} /></label>
              <div class="set-row"><b class="grow">Secret</b><Switch label="Secret" on={x.secret} onChange={v => set("fields", i(), "secret", v)} /></div>
              <div class="set-row"><b class="grow">File</b><Switch label="File" on={x.file !== undefined} onChange={v => set("fields", i(), { file: v ? "" : undefined, text: "", data: undefined, typed: true })} /></div>
              <Show when={f.fields.length > 1}><Button class="no" onClick={() => { setOpen(null); set("fields", all => all.filter((_, n) => n !== i())) }}>Remove Field</Button></Show>
            </div></Fold></Show>
            <Show when={x.var === "ssh" && !old}><Button onClick={() => set("fields", i(), { text: "", typed: true, create: true })}><Sym name="key" size={18} />Create New</Button></Show>
          </div>
        </div>
      )}</For>
      <div class="group"><button type="button" class="set-row ky-row" onClick={() => { set("fields", all => [...all, { ...blank({ label: "Value", var: variableOf("VALUE", all.map(x => x.var)), secret: true }) }]); setOpen(f.fields.length - 1) }}><Icon name="Plus" /><b class="grow">Add Field</b></button></div>
      <div class="group">
        <div class="ky-field"><label>Note<textarea class="field" rows="2" value={f.note} {...QUIET} onInput={e => set("note", e.currentTarget.value)} /></label></div>
        <AskRow on={f.ask} onChange={v => set("ask", v)} />
      </div>
    </div>
  )
}

// ---- the questions of agents (KeyCards.kt)

/** The questions of agents for a key: those of the chat `session`, or all of them. */
export function KeyNeeded(p: { session?: string }) {
  use()
  return <For each={vault.asks.filter(a => !p.session || a.session === p.session)}>{a => <Card a={a} />}</For>
}

function Card(p: { a: Ask }) {
  const [f, set] = createStore<Typing[]>(p.a.fields.map(blank))
  const [error, setError] = createSignal<string | null>(null)
  // The card can land under a click that was meant for something else: its buttons wait half a second.
  const [armed, setArmed] = createSignal(false)
  const timer = setTimeout(() => setArmed(true), ARM_MS)
  onCleanup(() => clearTimeout(timer))
  const answer = async (what: string, more: object = {}) => {
    if (!armed()) return
    setArmed(false); setError(null)
    const r = await ask(what, { question: p.a.question, name: p.a.name, ...more })
    setArmed(true)
    if (!r.ok) setError(r.error ?? "That did not work.")
    void load()
  }
  const give = (keep: boolean) => void answer("give", { keep, fields: f.map(x => (x.file !== undefined ? { file: x.file, data: x.data ?? "" } : { value: x.text })) })
  return (
    <div class="ky-card" ref={rise} role="group" aria-label="Key question">
      <div class="ky-head">
        <KeyMark service={p.a.service} /><h2 class="grow">{p.a.form ? `Key needed: ${p.a.name}` : p.a.sign ? `Sign with ${p.a.name}?` : `Use ${p.a.name}?`}</h2>
        <Show when={p.a.stays !== undefined}><span class={`ky-stays ${p.a.stays ? "good" : "held"}`}><Icon name={p.a.stays ? "Lock" : "Warning"} size={12} />{p.a.stays ? "Stays in mtty" : "Given to command"}</span></Show>
      </div>
      <p>{[p.a.from.trim() ? `Says it is from ${p.a.from}` : "A program in Linux", p.a.why].filter(Boolean).join("\n")}</p>
      <Show when={p.a.command}><pre tabindex="0">{p.a.command}</pre></Show>
      <Show when={p.a.form} fallback={<><Phone /><div class="ky-buttons"><Button class="no" disabled={!armed()} onClick={() => void answer("refuse")}>No</Button></div></>}>
        <For each={f}>{(x, i) => <div class="ky-field"><label>{x.label}<Value f={x} label={x.label} onText={text => set(i(), { text, typed: true })} onFile={(file, data) => set(i(), { file, data, typed: true })} /></label></div>}</For>
        <div class="ky-buttons"><Button class="no" disabled={!armed()} onClick={() => void answer("refuse")}>No</Button><Button disabled={!armed() || !f.some(full)} onClick={() => give(false)}>Only Now</Button><Button kind="main" disabled={!armed() || !f.some(full)} onClick={() => give(true)}>Keep in mtty</Button></div>
      </Show>
      <Show when={error()}><p class="bad" role="alert">{error()}</p></Show>
    </div>
  )
}
