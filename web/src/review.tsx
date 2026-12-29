// Review Changes: step through the changed files and hunks of a turn with Keep, Undo and Redo.
import { For, Index, Match, Show, Switch, createEffect, createMemo, createSignal, on, onCleanup, onMount } from "solid-js"
import { type FileChange, turnList } from "./changes"
import { Diff } from "./md"
import { look } from "./prefs"
import { askHunks, closeReview, data, hunkKey, keepHunks, link, review, roomy, send, session, setHunks, stepText } from "./state"
import { Button, Icon, focusSelf } from "./ui"
import "./review.css"

function dirOf(path: string): string {
  const i = path.lastIndexOf("/")
  return i > 0 ? path.slice(0, i) : ""
}

function Counts(p: { added: number; removed: number; binary?: boolean; deleted?: boolean }) {
  return (
    <span class="counts">
      <Show when={p.binary}><span class="dim">Binary</span></Show>
      <Show when={!p.binary && p.deleted && !p.added && !p.removed}><span class="bad">Deleted</span></Show>
      <Show when={p.added > 0}><span class="good">+{p.added}</span></Show>
      <Show when={p.removed > 0}><span class="bad">−{p.removed}</span></Show>
    </span>
  )
}

export default function ReviewPage() {
  const s = () => review()?.session ?? ""
  const busy = () => { const cur = session(); return !!cur?.busy && !cur.prompt }
  const turns = createMemo(() => {
    const name = s()
    return name ? turnList(data.rows[name] ?? [], busy(), data.changes[name], data.marks[name], data.steps[name]) : []
  })

  /** Settings, Look, Review changes: Keep and Undo at each change. */
  const may = () => look["chat.reviewChanges"]
  const [turnAt, setTurnAt] = createSignal(0)
  const [fileAt, setFileAt] = createSignal(0)
  const [hunkAt, setHunkAt] = createSignal(0)

  // The turn that Review was opened at.
  createEffect(on(review, r => {
    const list = turns()
    if (!r || !list.length) return
    const ti = list.findIndex(t => t.replyKey === r.replyKey)
    setTurnAt(ti >= 0 ? ti : list.length - 1)
    setFileAt(0)
    setHunkAt(0)
  }))

  const turn = createMemo(() => {
    const list = turns()
    if (!list.length) return undefined
    return list[Math.min(turnAt(), list.length - 1)]
  })
  const files = () => turn()?.files ?? []
  const file = createMemo<FileChange | undefined>(() => {
    const list = files()
    if (!list.length) return undefined
    return list[Math.min(fileAt(), list.length - 1)]
  })
  const totals = createMemo(() => {
    let added = 0, removed = 0
    for (const f of files()) { added += f.added; removed += f.removed }
    return { added, removed }
  })

  // Ask mttyd for the hunks of the file on screen, or the texts of what commands changed. Once for each file: the list of
  // files is new with each step of a busy chat.
  const wanted = createMemo(() => { const f = file(); return f ? [link(), s(), f.checkpoint, f.path, ...f.steps.map(([id]) => id)].join("\n") : "" })
  createEffect(on(wanted, () => {
    const name = s(), f = file()
    if (!name || !f) return
    if (f.checkpoint) askHunks(name, f.checkpoint, f.path)
    else for (const [id, sf] of f.steps) if (!data.texts[stepText(name, id, sf.path)]) send("turn-diff", { session: name, id, path: sf.path })
  }))

  const res = () => {
    const name = s(), f = file()
    return name && f?.checkpoint ? data.hunks[stepText(name, f.checkpoint, f.path)] : undefined
  }
  const hunks = () => res()?.list ?? []
  const isKept = (n: number) => {
    const name = s(), f = file()
    return !!(name && f?.checkpoint && data.kept[hunkKey(name, f.checkpoint, f.path, n)])
  }
  const openIdx = createMemo(() => hunks().flatMap((h, i) => (h.state === "in" && !isKept(i) ? [i] : [])))
  const undoneIdx = createMemo(() => hunks().flatMap((h, i) => (h.state === "out" ? [i] : [])))

  /** Per-file review badge based on already-loaded hunks. */
  const fileMark = (f: FileChange): "kept" | "undone" | "" => {
    const name = s()
    if (!name || !f.checkpoint) return ""
    const r = data.hunks[stepText(name, f.checkpoint, f.path)]
    if (!r?.list.length) return ""
    if (r.list.every(h => h.state === "out")) return "undone"
    if (r.list.every((h, i) => h.state !== "in" || data.kept[hunkKey(name, f.checkpoint!, f.path, i)])) return "kept"
    return ""
  }

  let mainBox!: HTMLDivElement
  const focusHunk = (n: number) => {
    setHunkAt(n)
    requestAnimationFrame(() => mainBox?.querySelector<HTMLElement>(`[data-hunk="${n}"]`)?.scrollIntoView({ block: "nearest" }))
  }
  const pickFile = (i: number) => {
    const len = files().length
    if (!len) return
    setFileAt(Math.max(0, Math.min(len - 1, i)))
    setHunkAt(0)
    mainBox?.scrollTo(0, 0)
  }

  const stepHunk = (delta: 1 | -1) => {
    const list = hunks()
    if (!list.length) {
      const next = fileAt() + delta
      if (next >= 0 && next < files().length) pickFile(next)
      return
    }
    const next = hunkAt() + delta
    if (next >= 0 && next < list.length) focusHunk(next)
    else {
      const nf = fileAt() + delta
      if (nf >= 0 && nf < files().length) pickFile(nf)
    }
  }

  const keepCurrent = () => {
    const name = s(), f = file(), list = hunks(), n = hunkAt()
    if (!name || !f?.checkpoint || !list[n]) return
    if (list[n].state === "in" && !isKept(n)) {
      keepHunks(name, f.checkpoint, f.path, [n])
      const next = list.findIndex((h, i) => i > n && h.state === "in" && !isKept(i))
      if (next >= 0) focusHunk(next)
    }
  }

  const toggleUndoCurrent = () => {
    const name = s(), f = file(), list = hunks(), n = hunkAt()
    if (!name || !f?.checkpoint || !list[n]) return
    if (list[n].state === "in") setHunks(name, f.checkpoint, f.path, [n], true)
    else if (list[n].state === "out") setHunks(name, f.checkpoint, f.path, [n], false)
  }

  const onKey = (e: KeyboardEvent) => {
    // A dialog, or the drawer of a narrow window, is over the page.
    if (e.defaultPrevented || e.metaKey || e.ctrlKey || e.altKey || document.querySelector(".scrim")) return
    const el = e.target as HTMLElement
    // Beside the chat the keys are for Review only while it has the focus: "u" on the chat must not undo a change.
    if (el.closest("input, textarea, select, aside") || (roomy() && !page.contains(el))) return
    const arrow = hunks().length ? e.key : "" // with no changes to step through, the arrows scroll
    if (e.key === "Escape") closeReview()
    else if (e.key === "j" || arrow === "ArrowDown") stepHunk(1)
    else if (e.key === "k" || arrow === "ArrowUp") stepHunk(-1)
    else if (e.key === "]") pickFile(fileAt() + 1)
    else if (e.key === "[") pickFile(fileAt() - 1)
    else if (may() && e.key === "a") { if (!e.repeat) keepCurrent() }
    else if (may() && e.key === "u") { if (!e.repeat) toggleUndoCurrent() }
    else return
    e.preventDefault()
  }
  document.addEventListener("keydown", onKey)
  onCleanup(() => document.removeEventListener("keydown", onKey))
  let page!: HTMLElement
  const back = document.activeElement as HTMLElement | null
  onMount(() => page.focus({ preventScroll: true }))
  onCleanup(() => queueMicrotask(() => { if (back?.isConnected) focusSelf(back) }))

  return (
    <section ref={page} class="chat review rv-page" tabindex="-1" aria-label="Review Changes">
      <header class="bar">
        <Show when={!roomy()}><Button kind="bar" label="Back to chat" onClick={closeReview}><Icon name="Back" /></Button></Show>
        <div class="bar-title">
          <h1>{may() ? "Review Changes" : "Changed Files"}</h1>
          <Show when={files().length}>
            <p>
              <span>{files().length === 1 ? "1 file" : `${files().length} files`}</span>
              <Show when={totals().added || totals().removed}><span>·</span><Counts added={totals().added} removed={totals().removed} /></Show>
            </p>
          </Show>
        </div>
        <Show when={turns().length > 1}>
          <div class="turn-nav rv-turn-nav" role="group" aria-label="Turn">
            <Button kind="bar" class="small" label="Previous turn" disabled={turnAt() <= 0} onClick={() => { setTurnAt(i => Math.max(0, i - 1)); pickFile(0) }}><Icon name="Back" size={16} /></Button>
            <small class="mono">{turnAt() + 1} / {turns().length}</small>
            <Button kind="bar" class="small" label="Next turn" disabled={turnAt() >= turns().length - 1} onClick={() => { setTurnAt(i => Math.min(turns().length - 1, i + 1)); pickFile(0) }}><Icon name="Next" size={16} /></Button>
          </div>
        </Show>
        <Show when={roomy()}><Button kind="bar" label="Close panel" onClick={closeReview}><Icon name="Close" /></Button></Show>
      </header>

      <Show when={files().length} fallback={<p class="note">No file changes to review.</p>}>
        <div class="review-body rv-body">
          <nav class="review-files rv-files" aria-label="Changed files">
            <div class="review-list rv-list" role="listbox" aria-label="Changed files">
              <Index each={files()}>{(f, i) => (
                <button type="button" role="option" class="review-file rv-file" title={f().path} aria-selected={i === fileAt()} onClick={() => pickFile(i)}>
                  <span class="grow">
                    <b>{f().name}</b>
                    <Show when={dirOf(f().path)}><small>{dirOf(f().path)}</small></Show>
                  </span>
                  <Counts added={f().added} removed={f().removed} binary={f().binary} deleted={f().deleted} />
                  <Show when={fileMark(f()) === "kept"}><Icon name="Check" size={15} class="good" /></Show>
                  <Show when={fileMark(f()) === "undone"}><Icon name="Rewind" size={15} class="dim" /></Show>
                </button>
              )}</Index>
            </div>
          </nav>

          <div ref={mainBox} class="review-main rv-main">
            <Show when={file()}>{f => (
              <>
                <div class="review-head rv-head">
                  <div class="grow">
                    <b class="mono">{f().path}</b>
                    <Counts added={f().added} removed={f().removed} binary={f().binary} deleted={f().deleted} />
                  </div>
                  <Show when={may() && f().checkpoint && (openIdx().length > 1 || undoneIdx().length > 1)}>
                    <div class="review-bulk">
                      <Show when={openIdx().length > 1} fallback={<Button onClick={() => setHunks(s(), f().checkpoint!, f().path, undoneIdx(), false)}>Redo All</Button>}>
                        <Button onClick={() => keepHunks(s(), f().checkpoint!, f().path, openIdx())}>Keep All</Button>
                        <Button class="no" onClick={() => setHunks(s(), f().checkpoint!, f().path, openIdx(), true)}>Undo All</Button>
                      </Show>
                    </div>
                  </Show>
                </div>

                <Show when={f().checkpoint} fallback={
                  <div class="review-hunks rv-hunks">
                    <Index each={f().edits}>{e => <article class="hunk rv-hunk"><Diff before={e()[0]} after={e()[1]} /></article>}</Index>
                    <Index each={f().steps}>{step => {
                      const text = () => data.texts[stepText(s(), step()[0], step()[1].path)]
                      return (
                        <article class="hunk rv-hunk">
                          <Show when={text()} fallback={<p class="note"><span class="spin" /> Loading…</p>}>
                            {t => <Show when={!t().error} fallback={<div class="error-row"><Icon name="Warning" size={18} /><span>{t().error}</span></div>}><Diff whole before={t().before ?? ""} after={t().after ?? ""} /></Show>}
                          </Show>
                        </article>
                      )
                    }}</Index>
                  </div>
                }>
                  <Show when={res()?.error}><div class="error-row"><Icon name="Warning" size={18} /><span>{res()!.error}</span></div></Show>
                  <Show when={res()} fallback={<p class="note"><span class="spin" /> Loading…</p>}>
                    <Show when={hunks().length} fallback={<Show when={!res()?.error}><p class="note">No text changes.</p></Show>}>
                      <div class="review-hunks rv-hunks">
                        <For each={hunks()}>{(h, n) => {
                          const kept = () => isKept(n())
                          const word = () => (h.state === "changed" ? "Changed since" : h.state === "out" ? "Undone" : kept() ? "Kept" : null)
                          return (
                            <article data-hunk={n()} class="hunk rv-hunk" classList={{ active: n() === hunkAt(), undone: h.state === "out", kept: kept() }} onClick={() => setHunkAt(n())}>
                              <div class="hunk-bar rv-hunk-bar">
                                <small class="mono">Change {n() + 1} of {hunks().length}</small>
                                <Show when={may()}><div class="hunk-actions">
                                  <Show when={word()} fallback={<Button title="Keep (A)" onClick={() => keepHunks(s(), f().checkpoint!, f().path, [n()])}>Keep</Button>}>
                                    <small class="hunk-state">{word()}</small>
                                  </Show>
                                  <Switch>
                                    <Match when={h.state === "in"}><Button class="no" title="Undo (U)" onClick={() => setHunks(s(), f().checkpoint!, f().path, [n()], true)}>Undo</Button></Match>
                                    <Match when={h.state === "out"}><Button onClick={() => setHunks(s(), f().checkpoint!, f().path, [n()], false)}>Redo</Button></Match>
                                  </Switch>
                                </div></Show>
                              </div>
                              <Diff before={h.before} after={h.after} />
                            </article>
                          )
                        }}</For>
                      </div>
                    </Show>
                  </Show>
                </Show>
              </>
            )}</Show>
          </div>
        </div>
      </Show>
    </section>
  )
}
