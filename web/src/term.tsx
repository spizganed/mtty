// The terminal: xterm.js on the bytes of mttyd, in the colors and the font of the app.
import { FitAddon } from "@xterm/addon-fit"
import { WebLinksAddon } from "@xterm/addon-web-links"
import { Terminal } from "@xterm/xterm"
import "@xterm/xterm/css/xterm.css"
import { createSignal, onCleanup, onMount } from "solid-js"
import { TERM } from "./gen"
import { screen, send, setToast, terminal, type } from "./state"
import { Button, Icon, Swap, copy, move } from "./ui"
import { agentName } from "./words"

const SIZES = [10, 24] as const
export default function Term(p: { name: string; menu: () => void }) {
  let box!: HTMLDivElement
  const [size, setSize] = createSignal(Number(localStorage.getItem("mtty.term")) || 14)
  let grow = (_: number) => {}
  onMount(() => {
    const term = new Terminal({ fontFamily: "Cascadia, ui-monospace, Consolas, monospace", fontSize: size(), theme: TERM, cursorBlink: true, scrollback: 10_000, macOptionIsMeta: true, rightClickSelectsWord: true })
    const fit = new FitAddon(), text = new TextEncoder()
    term.loadAddon(fit)
    term.loadAddon(new WebLinksAddon((e, url) => { if (/^https?:/i.test(url)) { e.preventDefault(); window.open(url, "_blank", "noopener,noreferrer") } }))
    term.onData(d => type(text.encode(d)))
    term.onBinary(d => type(Uint8Array.from(d, c => c.charCodeAt(0))))
    term.onResize(({ cols, rows }) => send("resize", { cols, rows }))
    term.attachCustomKeyEventHandler(e => {
      if (e.type !== "keydown") return true
      const c = e.ctrlKey && e.shiftKey && e.code === "KeyC"
      // Ctrl+C copies while text is selected, else it goes to the program. Ctrl+Shift+V and Ctrl+V paste through the browser.
      if (c || (e.ctrlKey && !e.shiftKey && !e.altKey && e.code === "KeyC" && term.hasSelection())) {
        e.preventDefault()
        void copy(term.getSelection()).then(ok => { term.focus(); if (!ok) setToast({ text: "The browser did not copy.", error: true }) })
        term.clearSelection()
        return false
      }
      return !(e.ctrlKey && !e.altKey && e.code === "KeyV") && !((e.ctrlKey || e.metaKey) && !e.shiftKey && e.key === "k" && e.metaKey)
    })
    const attach = () => { term.reset(); fit.fit(); send("attach", { session: p.name, cols: term.cols, rows: term.rows }) }
    screen({ bytes: b => term.write(b), attach })
    // The cells need the size of the real font.
    void document.fonts.load(`${size()}px Cascadia`).catch(() => {}).then(() => { term.open(box); attach(); term.focus() })
    const o = new ResizeObserver(() => term.element && fit.fit())
    o.observe(box)
    grow = by => {
      setSize(Math.min(SIZES[1], Math.max(SIZES[0], size() + by)))
      localStorage.setItem("mtty.term", String(size()))
      term.options.fontSize = size()
      fit.fit()
      term.focus()
    }
    // The phone gave the session its own size: a click here takes it back.
    const take = () => send("scroll-end")
    box.addEventListener("pointerdown", take)
    move(box, [{ opacity: 0 }, { opacity: 1 }], "push")
    onCleanup(() => { o.disconnect(); screen(); send("follow", { session: null }); term.dispose() })
  })
  const s = () => terminal()
  return (
    <section class="chat term" aria-label="Terminal">
      <header class="bar">
        <Button kind="bar" label="Menu" onClick={p.menu}><Icon name="Menu" /></Button>
        <div class="bar-title"><h1><Swap text={(s()?.title !== s()?.path && s()?.title) || (s()?.window === "shell" ? "Terminal" : agentName(s()?.window ?? ""))} /></h1><p>{s()?.path.replace("/root", "~")}</p></div>
        <Button kind="bar" class="letter" label="Smaller text" onClick={() => grow(-1)}><small>A</small></Button>
        <Button kind="bar" class="letter" label="Larger text" onClick={() => grow(1)}>A</Button>
        <Button kind="bar" label="Close the terminal" onClick={() => send("kill", { session: p.name })}><Icon name="Close" size={20} /></Button>
      </header>
      <div class="term-box" ref={box} />
    </section>
  )
}
