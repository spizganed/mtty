// The logic of the page that no type check sees: npm test. Vite loads the sources, as for the build.
import { after, test } from "node:test"
import assert from "node:assert/strict"
import { fileURLToPath } from "node:url"
import { createServer } from "vite"

const vite = await createServer({ configFile: false, logLevel: "silent", root: fileURLToPath(new URL(".", import.meta.url)), server: { middlewareMode: true, ws: false, watch: null } })
after(() => vite.close())
const load = f => vite.ssrLoadModule(`/src/${f}`)

test("paint: a growing block gives the same parts as the whole text, and its start stays", async () => {
  const { paint } = await load("paint.ts")
  const text = 'const a = "x" // one\n/* two\n three */ let b = `four\n five` + 6 # seven\n<!-- eight\n --> return /* open\nif (a) x = \'9\'\n */ end `\nfor x in y\n` done\n'.repeat(3)
  for (const size of [1, 7, 40]) {
    let old = { text: "", parts: [] }
    for (let n = size; n < text.length + size; n += size) {
      const now = text.slice(0, n)
      old = { text: now, parts: paint(now, old) }
      assert.deepEqual(old.parts, paint(now), `${size}: ${JSON.stringify(now.slice(-60))}`)
    }
  }
  // A comment with no end: only its end in the new text makes the whole block new.
  const bits = ["/*", "*/", "<!--", "-->", "`", "\n", " x = 1 ", "'s'", "// c", "# h", "\\", "if "]
  for (let run = 0, seed = 1; run < 200; run++) {
    let old = { text: "", parts: [] }
    for (let i = 0; i < 40; i++) {
      seed = (seed * 48271) % 2147483647
      const now = old.text + bits[seed % bits.length]
      old = { text: now, parts: paint(now, old) }
      assert.deepEqual(old.parts, paint(now), JSON.stringify(now))
    }
  }
  const stuck = "/* no end\n" + "let a = 1\n".repeat(100), was = paint(stuck)
  was[2] = ["mark", was[2][1]]
  assert.equal(paint(stuck + "let b", { text: stuck, parts: was })[2], was[2])
  const lines = "let a = 1\n".repeat(100), first = paint(lines)
  // A part that stays is not read again: a wrong one in the old result stays too.
  first[0] = ["mark", first[0][1]]
  assert.equal(paint(lines + "let b", { text: lines, parts: first })[0], first[0])
})

test("a step: one diff for the same texts, a new one for other texts", async () => {
  const { stepNews } = await load("words.ts")
  const t = { id: "1", name: "Edit", input: { file_path: "a", old_string: "a\nb", new_string: "a\nc" }, end: 1 }
  let reads = 0
  const split = String.prototype.split
  String.prototype.split = function (...a) { if (this.valueOf() === "a\nb") reads++; return split.apply(this, a) }
  try {
    assert.deepEqual(stepNews(t).peek, [["-", "b"], ["+", "c"]])
    stepNews(t)
    assert.equal(reads, 1)
    t.input = { ...t.input, new_string: "a\nd" }
    assert.deepEqual(stepNews(t).peek, [["-", "b"], ["+", "d"]])
  } finally { String.prototype.split = split }
})

test("a command that changed files: counts, and the changes of a whole file with the lines around them", async () => {
  const { stepNews, runFacts } = await load("words.ts"), { hunks } = await load("diff.ts")
  const t = { id: "1", name: "Bash", input: { command: "./fix" }, result: "ok", end: 1 }, files = [{ path: "a/x.go", added: 2, removed: 1 }, { path: "b", added: 0, removed: 3 }]
  const words = l => l.map(f => f.text).join(" ")
  assert.equal(words(stepNews(t, files).facts), "+2 −4")
  assert.equal(words(stepNews(t).facts), "")
  const edit = { id: "2", name: "Edit", input: { file_path: "/p/a/x.go", old_string: "a", new_string: "b" }, result: "ok", end: 1 }
  assert.equal(words(runFacts([t, edit], { 1: files.slice(0, 1) })), "x.go +3 −2 1 command")
  assert.equal(words(runFacts([t], { 1: files })), "2 files +2 −4 1 command")
  const text = Array.from({ length: 2000 }, (_, i) => `${i}`), now = text.with(10, "new").toSpliced(1990, 1)
  assert.deepEqual(hunks(text.join("\n") + "\n", now.join("\n") + "\n").map(([k, l]) => (k === " " ? "" : k) + l).join(" "), "~⋯ 7 8 9 -10 +new 11 12 13 ~⋯ 1987 1988 1989 -1990 1991 1992 1993 ~⋯")
  assert.deepEqual(hunks("", "a\n"), [["+", "a"]])
  assert.deepEqual(hunks("", ""), [])
})

test("wake: of two idle chats the last pick opens", async () => {
  const sent = []
  let socket
  Object.assign(globalThis, {
    addEventListener() {},
    location: { protocol: "http:", host: "h", hash: "", pathname: "/", search: "" },
    history: { pushState() {}, replaceState() {} },
    matchMedia: () => ({ matches: false, addEventListener() {} }),
    localStorage: { getItem: () => null, setItem() {} },
    document: { hidden: false, addEventListener() {} },
    fetch: async () => ({ ok: true, status: 200 }),
    WebSocket: class { static OPEN = 1; readyState = 1; constructor() { socket = this } send(s) { sent.push(JSON.parse(s)) } close() {} },
  })
  const { connect, wake } = await load("state.ts")
  await connect()
  const past = id => ({ id, harness: "claude", cwd: "/", title: id, modified: 0, project: null })
  const answer = (id, tokens) => socket.onmessage({ data: JSON.stringify({ t: "chat-size", id, tokens }) })
  const opened = () => sent.splice(0).filter(m => m.t === "new").map(m => m.resume)
  const asked = []
  wake(past("A"), () => asked.push("A"))
  wake(past("B"), () => asked.push("B"))
  answer("A", 1)
  answer("B", 1)
  await new Promise(r => setTimeout(r, 2100))
  assert.deepEqual(opened(), ["B"])
  wake(past("A"), () => asked.push("A"))
  wake(past("B"), () => asked.push("B"))
  answer("B", 200_000)
  await new Promise(r => setTimeout(r, 2100))
  assert.deepEqual([opened(), asked], [[], ["B"]])
  // A new chat, a new terminal and a look elsewhere are picks too.
  const { start, newTerminal, go } = await load("state.ts")
  for (const [pick, want] of [[() => start({ cwd: "/new" }), [undefined]], [() => newTerminal("/"), [undefined]], [() => go(null), []]]) {
    wake(past("A"), () => asked.push("A"))
    pick()
    answer("A", 1)
    assert.deepEqual(opened(), want)
  }
})

test("qr: the code of a pairing has its marks, and the same text gives the same code", async () => {
  const { qr } = await load("qr.ts")
  const code = qr("mtty:pair:0123456789abcdef")
  assert.equal(code.length, 29)
  for (const [y, x] of [[0, 0], [0, 22], [22, 0]]) assert.deepEqual(code.slice(y, y + 7).map(r => r.slice(x, x + 7).map(Number).join("")), ["1111111", "1000001", "1011101", "1011101", "1011101", "1000001", "1111111"])
  assert.ok(code.every(r => r.length === 29 && r.every(c => typeof c === "boolean")))
  assert.throws(() => qr("x".repeat(43)))
})
