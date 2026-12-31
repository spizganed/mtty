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

test("uiTitle: as in the app", async () => {
  const { uiTitle } = await load("words.ts")
  assert.deepEqual(["Detail level", "Separate look for this browser", "up to 5 hours of OpenCode", "one-time code", "mtty in"].map(uiTitle), ["Detail Level", "Separate Look for This Browser", "Up to 5 Hours of OpenCode", "One-Time Code", "mtty In"])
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
    fetch: async () => ({ ok: true, status: 200, headers: new Headers() }),
    setInterval: () => 0, // the page watches its link for as long as it lives: the test would never end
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

test("look prefs: ownBubble and replyStyle round trip", async () => {
  const { look, takeLook, pick, onPick } = await load("prefs.ts")
  const sent = []
  onPick(f => sent.push(f))
  assert.equal(look["chat.ownBubble"], true)
  assert.equal(look["chat.replyStyle"], "Plain")
  pick({ "chat.ownBubble": false, "chat.replyStyle": "Bubble" })
  assert.deepEqual(sent.at(-1), { "chat.ownBubble": false, "chat.replyStyle": "Bubble" })
  assert.equal(look["chat.ownBubble"], false)
  assert.equal(look["chat.replyStyle"], "Bubble")
  takeLook({ "chat.ownBubble": true, "chat.replyStyle": "Plain", "chat.unknown": 123 })
  assert.equal(look["chat.ownBubble"], true)
  assert.equal(look["chat.replyStyle"], "Plain")
  assert.equal("chat.unknown" in look, false)
  // Wrong type is ignored.
  takeLook({ "chat.ownBubble": "no", "chat.replyStyle": false })
  assert.equal(look["chat.ownBubble"], true)
  assert.equal(look["chat.replyStyle"], "Plain")
})

test("chat times: closed chat dates and open chat running clock", async () => {
  const { when, openClock, uptime } = await load("words.ts")
  const now = new Date(2026, 10, 29, 9, 0).getTime()
  const at = (y, m, d, h = 12, min = 0) => new Date(y, m - 1, d, h, min).getTime()
  assert.equal(when(at(2026, 11, 29, 8, 30), now), "08:30")
  assert.equal(when(at(2026, 11, 29, 0, 0), now), "00:00")
  assert.equal(when(at(2026, 11, 28, 23, 59), now), "28/11")
  assert.equal(when(at(2026, 11, 1), now), "01/11")
  assert.equal(when(at(2025, 12, 3), now), "03/12/25")
  assert.deepEqual([-5000, 0, 42_900, 725_000, 3_725_000, (2 * 86_400 + 4 * 3600 + 10 * 60) * 1000].map(openClock), ["00:00", "00:00", "00:42", "12:05", "1:02:05", "2d 04:10"])
  assert.equal(uptime(725_000), "12 min")
})

test("run times: the form of the app, the threshold, and the end of a wait that is known", async () => {
  const { taskElapsed, runTime, workTime, taskClock, sleepMs, cronNext, backgroundTasks } = await load("words.ts")
  assert.deepEqual([0, 42_900, 725_000, 3_900_000].map(taskElapsed), ["0 s", "42 s", "12:05", "1 h 05 min"])
  assert.equal(taskElapsed(-5000), "0 s")
  assert.deepEqual([18, 125].map(runTime), ["18 s", "2 min 5 s"])
  assert.deepEqual(workTime([{ ts: 1000, end: 1999 }]), [])
  // Steps side by side count once.
  assert.deepEqual(workTime([{ ts: 1000, end: 41_000 }, { ts: 21_000, end: 71_000 }]), [{ text: "1:10" }])
  const bash = (command, more) => ({ id: "b", kind: "tool", name: "Bash", ts: 1000, input: { command, ...more } })
  assert.deepEqual(["sleep 30", "cd /x && sleep 2m", "sleep 5; make", "make; sleep 30"].map(sleepMs), [30_000, 120_000, undefined, undefined])
  assert.equal(taskClock(bash("sleep 30"), 21_000), "20/30s")
  assert.equal(taskClock(bash("npm test", { timeout: 600_000 }), 71_000), "1m10s/10m")
  assert.equal(taskClock(bash("sleep 30"), 41_000), "40 s")
  assert.equal(new Date(cronNext("7 * * * *", new Date(2026, 0, 1, 10, 30).getTime())).getHours(), 11)
  assert.equal(cronNext("bad", 0), undefined)
  const session = { busy: true, prompt: null }, rows = [bash("make")]
  assert.equal(backgroundTasks(rows, session, 60_000).length, 0)
  assert.equal(backgroundTasks(rows, { ...session, shellTools: ["b"] }, 60_000).length, 1)
})

test("a delegate and its row: each call takes its own run, a known id wins, a run with no call stays", async () => {
  const { pairDelegates, subagents, subagentTitle, subagentLine } = await load("words.ts")
  const call = (id, more) => ({ key: id, id, kind: "tool", name: "Bash", ts: 100_000, subagent: true, harness: "opencode", input: { command: `mtty-delegate opencode --model x "Task ${id}"` }, ...more })
  const run = (id, startedAt, more) => ({ id, harness: "opencode", role: "", done: false, startedAt, ...more })
  const delegates = [run("old", 50_000), run("two", 102_000), run("one", 101_000), run("other", 101_000, { harness: "codex" })]
  const got = pairDelegates([call("a"), call("b")], delegates)
  assert.deepEqual([got.get("a").id, got.get("b").id], ["one", "two"])
  // The id that the result names wins, and no other call takes that run.
  const known = pairDelegates([call("a"), call("b", { delegateId: "one" })], delegates)
  assert.deepEqual([known.get("a").id, known.get("b").id], ["two", "one"])
  // The MCP tool, as Claude Code names it.
  assert.equal(pairDelegates([call("m", { name: "mcp__mtty__delegate", input: {} })], delegates).get("m").id, "one")
  // A call with a result that names a run works until that run ends, not until the call does.
  const done = run("one", 101_000, { done: true, endedAt: 176_000, model: "claude-sonnet-5-5", effort: "medium" })
  const [a] = subagents([call("a", { result: "started", delegateId: "one" })], [done])
  assert.deepEqual([a.working, a.failed, subagentLine(a)], [false, false, "Sonnet 5.5 · medium · 1 min 15 s"])
  assert.equal(subagents([call("a", { result: "x" })], [run("one", 101_000)])[0].working, true)
  const stopped = subagents([], [run("one", 1, { done: true, error: "Stopped by user", endedAt: 2 })])[0]
  assert.deepEqual([stopped.t.id, stopped.stopped, stopped.failed], ["one", true, false])
  assert.equal(subagentTitle(call("a")), "Task a")
})

test("a call that gets no result any more: stopped when the chat is idle or a later message is there", async () => {
  const { stoppedCalls, STOPPED_RESULT, stepNews } = await load("words.ts")
  const bash = { key: "b", id: "b", kind: "tool", name: "Bash", ts: 1000, input: { command: "make" } }
  const user = { key: "u", id: "u", kind: "user", text: "go" }, mine = { key: "m", id: "mine-1", kind: "user", text: "more" }
  const one = (rows, idle, helpers = 0, now = 10_000) => stoppedCalls(rows, idle, helpers, now)
  const busy = [user, bash]
  assert.equal(one(busy, false), busy)
  assert.equal(one([bash, mine], false)[0].result, undefined)
  assert.equal(one(busy, true, 0, 2000)[1].result, undefined)
  const [, t] = one(busy, true)
  assert.deepEqual([t.result, t.error, t.live], [STOPPED_RESULT, true, false])
  assert.equal(one(busy, true)[1], t)
  assert.deepEqual(stepNews(t).peek, [["!", STOPPED_RESULT]])
  assert.equal(one([bash, user], false)[0].error, true)
  assert.equal(one([{ ...bash, result: "line 1", live: true }], true)[0].result, `line 1\n${STOPPED_RESULT}`)
  const helper = { ...bash, name: "Task", subagent: true, result: "launched", live: true }
  assert.equal(one([helper, user], false)[0].result, "launched")
  assert.equal(one([helper], true, 1)[0].result, "launched")
  assert.equal(one([helper], true)[0].result, STOPPED_RESULT)
})

test("usage of a chat: the bars of the app, the forecast of a limit and the cache", async () => {
  const { usageBars, paceWords, runAgainPrompt, shellBroken } = await load("words.ts")
  const now = 1_000_000
  assert.deepEqual(usageBars(null, now).map(b => b.key), [])
  const u = { model: "m", context: null, fiveHour: { used_percentage: 80, resets_at: now + 9000 }, sevenDay: null, windows: [{ label: "Opus", used_percentage: 0, resets_at: 0 }], cache: { ttl: "5m", expiresAt: now + 65, hitRatio: 0.5, coldTokens: 2000 } }
  const [five, opus, cache] = usageBars(u, now)
  assert.equal(five.pace, 50)
  assert.ok(five.runsOut > now && five.runsOut < now + 9000)
  assert.match(paceWords(five, now), /^30% ahead of an even rate · runs out /)
  assert.deepEqual([opus.key, opus.detail], ["w:Opus", "Not used yet"])
  assert.deepEqual([cache.label, cache.value, cache.detail], ["Cache warm", "1:05", "cached rate · 50% cached"])
  assert.equal(usageBars(u, now + 100)[2].label, "Cache cold")
  assert.equal(runAgainPrompt(" ls "), "Run this command again:\n```sh\nls\n```")
  const bad = { kind: "tool", name: "Bash", error: true, result: "spawn sh ENOENT" }
  assert.deepEqual([shellBroken([bad]), shellBroken([bad, bad])], [false, true])
})

test("keyboard shortcuts: what each place keeps for itself", async () => {
  const { action } = await load("keymap.ts")
  const press = (code, mods = "", at = "", more = {}) => {
    const key = code.startsWith("Key") ? code.slice(3).toLowerCase() : code.startsWith("Digit") ? code.slice(5) : code
    const r = action({ key, code, altKey: mods.includes("alt"), ctrlKey: mods.includes("ctrl"), metaKey: mods.includes("meta"), shiftKey: mods.includes("shift"), isComposing: false, keyCode: 0, repeat: false, defaultPrevented: false, getModifierState: m => m === "AltGraph" && mods.includes("graph"), ...more },
      { mac: at.includes("mac"), terminal: at.includes("terminal"), field: at.includes("field"), dialog: at.includes("dialog") })
    return r && [r.do, r.by ?? r.n].filter(x => x !== undefined).join(" ")
  }
  assert.deepEqual([press("KeyK", "ctrl"), press("KeyN", "alt"), press("Escape"), press("ArrowUp", "alt"), press("ArrowDown", "alt"), press("Digit3", "alt")], ["search", "new", "escape", "step -1", "step 1", "pick 3"])
  assert.deepEqual(["KeyT", "KeyC", "KeyU", "KeyB"].map(k => press(k, "alt", "field")), ["terminal", "changes", "usage", "list"])
  assert.deepEqual([press("Slash", "", "", { key: "/" }), press("Slash", "shift", "", { key: "?" })], ["box", "help"])
  // The keys of the browser.
  for (const [code, mods] of [["KeyT", "ctrl"], ["KeyW", "ctrl"], ["KeyL", "ctrl"], ["KeyR", "ctrl"], ["Tab", ""], ["Tab", "ctrl"], ["ArrowLeft", "alt"], ["ArrowRight", "alt"], ["KeyD", "alt"], ["KeyU", "meta alt"], ["KeyK", "ctrl shift"], ["Digit1", "ctrl"]]) assert.equal(press(code, mods), null, `${mods} ${code}`)
  assert.equal(action({ key: "3", code: "Digit3", altKey: true, getModifierState: () => false }, { mac: false, tabs: true, terminal: false, field: false, dialog: false }), null)
  // AltGr: AltGraph, or Ctrl+Alt as Windows sends it.
  for (const k of ["KeyN", "KeyC", "KeyU"]) assert.deepEqual([press(k, "ctrl alt"), press(k, "alt graph"), press(k, "ctrl alt graph", "field")], [null, null, null])
  // A terminal: only with Shift. No Ctrl+K, no Escape, no "/".
  assert.deepEqual([press("KeyC", "alt", "terminal"), press("KeyB", "alt", "terminal"), press("KeyK", "ctrl", "terminal"), press("Escape", "", "terminal"), press("Slash", "", "terminal", { key: "/" })], [null, null, null, null, null])
  assert.deepEqual([press("KeyC", "alt shift", "terminal"), press("ArrowDown", "alt shift", "terminal"), press("KeyK", "meta", "mac terminal")], ["changes", "step 1", "search"])
  // A field keeps what it types.
  assert.deepEqual([press("Slash", "", "field", { key: "/" }), press("Slash", "shift", "field", { key: "?" }), press("Escape", "", "field"), press("KeyK", "ctrl", "field")], [null, null, "escape", "search"])
  // A dialog, an input method, a key that a part of the page took.
  assert.deepEqual([press("KeyN", "alt", "dialog"), press("KeyK", "ctrl", "dialog"), press("Escape", "", "dialog")], [null, null, null])
  assert.deepEqual([press("Escape", "", "", { isComposing: true }), press("KeyN", "alt", "", { keyCode: 229 }), press("Escape", "", "", { defaultPrevented: true }), press("KeyN", "alt", "", { repeat: true })], [null, null, null, null])
  // Mac: Cmd+K, and Option types characters in a field.
  assert.deepEqual([press("KeyK", "meta", "mac"), press("KeyK", "ctrl", "mac field"), press("KeyN", "alt", "mac"), press("KeyN", "alt", "mac field"), press("Digit2", "alt", "mac field")], ["search", null, "new", null, null])
})

test("voice: lines, the wait for the end of a turn, what is spoken and what the agent knows", async () => {
  const { Transcript, turnWait, Speech, Notes, Dictated, TalkOver, SpeechLevel, VoiceGate, pauses } = await load("voice/turns.ts")
  // Each sound has its bands, as in VoiceMeterTest.kt.
  const { VoiceBands } = await load("voice/bands.ts"), { Hills } = await load("voice/hills.ts"), sound = (rate, hz, amp) => { const v = new VoiceBands(rate); for (let k = 0; k < 15; k++) v.feed(Float32Array.from({ length: 512 }, (_, i) => Math.sin(2 * Math.PI * hz * (k * 512 + i) / rate) * amp)); return v.out }, top = b => b.indexOf(Math.max(...b))
  for (const rate of [16000, 24000]) assert.deepEqual([[250, .06, 1, 4], [1200, .03, 9, 13], [5000, .02, 20, 23]].map(([hz, amp, from, to]) => { const b = sound(rate, hz, amp); return top(b) >= from && top(b) <= to && Math.max(...b) > .6 }), [true, true, true])
  const line = b => { const h = new Hills(); for (let k = 0; k < 30; k++) h.step(.016, "speaking", null, b, false); return h }
  const oo = line(sound(24000, 250, .06)), ss = line(sound(24000, 5000, .02))
  assert.ok(oo.height(0) > .4 && oo.height(.74) < .05 && ss.height(0) < .05 && Math.max(...[.5, .6, .7, .75, .8].map(x => ss.height(x))) > .3)
  // Sudden bursts stay calm: bounded slope and bounded per-frame jump at 60 fps.
  {
    const h = new Hills(), burst = new Float32Array(24).fill(1), hi = Float32Array.from({ length: 24 }, (_, i) => (i >= 16 ? 1 : 0))
    const sample = () => Array.from({ length: 101 }, (_, i) => h.height((i - 50) / 50))
    let prev = sample(), maxSlope = 0, maxJump = 0
    for (let f = 0; f < 80; f++) {
      h.step(.016, "speaking", null, f < 25 ? burst : f < 45 ? null : f < 65 ? hi : null, false)
      const cur = sample()
      for (let i = 0; i < cur.length - 1; i++) maxSlope = Math.max(maxSlope, Math.abs(cur[i + 1] - cur[i]) / .02)
      for (let i = 0; i < cur.length; i++) maxJump = Math.max(maxJump, Math.abs(cur[i] - prev[i]))
      prev = cur
    }
    assert.ok(maxSlope < 5 && maxJump < .07, `slope=${maxSlope} jump=${maxJump}`)
  }
  // A pause of the voice longer than 0.42 s is cut to it, and 0.28 s stay at the end.
  const ms = (n, v) => Array(n * 24).fill(v), cut = pauses(), all = Float32Array.from([...ms(130, 0), ...ms(500, .5), ...ms(900, 0), ...ms(300, .25), ...ms(650, 0)]), kept = []
  for (let i = 0; i < all.length; i += 1920) kept.push(...cut(all.subarray(i, i + 1920)))
  assert.deepEqual([0, .5, .25].map(v => kept.filter(x => x === v).length / 24), [130 + 420 + 280, 500, 300])
  const w = s => s.split(" ").map(text => ({ text }))
  const t = new Transcript()
  assert.deepEqual(t.take([{ type: "partial", open: [], tail: w("hello") }]), { started: true, words: "hello" })
  assert.deepEqual(t.take([{ type: "eou", p: 0.2 }, { type: "commit", words: w("Hello there") }, { type: "partial", open: [], tail: [] }]), { started: false, words: "Hello there" }) // the speaker goes on
  assert.deepEqual(t.take([{ type: "partial", open: w("my"), tail: w("friend") }]), { started: false, words: "Hello there my friend" })
  assert.deepEqual(t.take([{ type: "eou", p: 0.9 }]), { started: false, words: undefined })
  assert.deepEqual(t.take([{ type: "commit", words: w("my friend.") }, { type: "partial", open: [], tail: [] }]), { started: false, line: "Hello there my friend." })
  assert.deepEqual(t.take([], true), { started: false, line: "" })
  assert.deepEqual(["Do it and", "Call five", "Fix the build now.", "Yes.", "fix it now please do"].map(turnWait), [2600, 1800, 1300, 1500, 1400])
  const said = [], s = new Speech(x => said.push(x))
  for (const x of ["I will", "I will look. Then", "I will look. Then I fix `a.ts`.\n```js\nlet a = 1. ", "I will look. Then I fix `a.ts`.\n```js\nlet a = 1. \n```\nSee [this](https://x.y/z). Done"]) s.grow(x)
  s.end("I will look. Then I fix `a.ts`.\n```js\nlet a = 1. \n```\nSee [this](https://x.y/z). Done")
  assert.deepEqual(said, ["I will look.", "Then I fix a.ts.", "See this.", "Done"])
  s.next(); s.grow("I fixed main."); s.grow("I fixed main.ts in 3."); s.grow("I fixed main.ts in 3.5 s. Next")
  assert.deepEqual(said.splice(4), ["I fixed main.ts in 3.5 s."])
  // Japanese has no space after a sentence, Hindi has a sign of its own.
  s.next(); s.grow("確認します。三つの"); s.next(); s.grow("ठीक है। अब")
  assert.deepEqual(said.slice(4), ["確認します。", "ठीक है।"])
  const n = new Notes()
  assert.equal(n.before("c", "typed", false), "")
  assert.match(n.before("c", "one", true), /^\[Voice mode: on\..*]\n$/)
  assert.deepEqual([n.before("c", "two", true), n.before("c", "/model", false), n.before("c", "typed", false), n.before("c", "typed", false), n.before("c", "three", true)], ["[voice mode-on]\n", "", "[voice mode-off]\n", "", "[voice mode-on]\n"])
  n.gender = "female"
  assert.match(n.before("c", "another voice", true), /^\[Voice mode: on\.[^\]]*Your voice is female[^\]]*]\n$/)
  assert.equal(n.before("c", "four", true), "[voice mode-on]\n")
  n.context("c", 80); n.context("c", 20)
  assert.match(n.before("c", "after a compact", true), /^\[Voice mode/)
  let box = ""
  const d = new Dictated(box), put = (x, done) => { box = d.put(box, x, done) }
  put("one"); put("One.", true); box = "One, typed"; put("two"); put("Two.", true); put("", true)
  assert.equal(box, "One, typed Two.")
  const level = new SpeechLevel(), over = new TalkOver(level), gate = new VoiceGate(level)
  assert.equal(Array.from({ length: 60 }, () => over.feed(0.02)).some(Boolean), false) // the echo of the voice
  assert.equal(Array.from({ length: 8 }, () => over.feed(0.12)).at(-1), true)
  assert.deepEqual([Array.from({ length: 20 }, () => gate.feed(0.003)).at(-1), Array.from({ length: 4 }, () => gate.feed(0.05)).at(-1)], [false, true])
})

test("voice hints: fixed names, order, dedupe, filters, commas and cap", async () => {
  const { DEFAULT_VOICE_HINTS, voiceHints } = await load("voice/hints.ts")
  const fixed = DEFAULT_VOICE_HINTS.split(", ")
  assert.equal(voiceHints(null, null, []), DEFAULT_VOICE_HINTS)
  assert.deepEqual(
    voiceHints("sidepod", "feat/voice-hints", ["app/src/VoiceHints.kt", "web\\src\\asr.worker.ts", "dir/my-cool_file.kt", "repo/.gitignore", "Makefile"]).split(", "),
    [...fixed, "sidepod", "feat/voice-hints", "VoiceHints", "asr.worker", "my-cool_file", ".gitignore", "Makefile"],
  )
  assert.deepEqual(
    voiceHints("MTTY", "main", ["src/sidepod.kt", "src/Foo.kt", "test/foo.ts", "a/b/bar.kt", "src/Bar.ts"]).split(", "),
    [...fixed, "sidepod", "Foo", "bar"],
  )
  assert.deepEqual(
    voiceHints("sidepod", "MAIN", ["src/Foo.kt", "test/foo.ts", "src/MTTY.kt", "a/bar.kt", "b/Bar.ts"]).split(", "),
    [...fixed, "sidepod", "Foo", "bar"],
  )
  assert.deepEqual(
    voiceHints("ab", "master", ["a/io.kt", "a/123.kt", "a/2026.txt", "a/a1b2c3d.log", "a/deadbeef.bin", "a/0123456789abcdef.dat", "a/facade.kt", "a/decade.ts", "a/main.kt", "a/---.txt"]).split(", "),
    [...fixed, "facade", "decade", "main"],
  )
  assert.deepEqual(voiceHints("12", "Main", ["x/y.kt", "a/42.txt", "a/1234567"]).split(", "), fixed)
  assert.deepEqual(voiceHints("a", "Master", []).split(", "), fixed)
  const clean = voiceHints("my,proj\nname", "feat,\r\nbranch", ["dir/one,two\nthree.kt"])
  assert.ok(!clean.includes("\n") && !clean.includes("\r"))
  assert.deepEqual(clean.split(", "), [...fixed, "my proj name", "feat branch", "one two three"])
  const files = Array.from({ length: 25 }, (_, i) => `dir/module_${i + 1}.kt`)
  const capped = voiceHints("sidepod", "voice-hints", files).split(", ")
  assert.equal(capped.length, 30)
  const room = 30 - fixed.length - 2
  assert.deepEqual(capped, [...fixed, "sidepod", "voice-hints", ...Array.from({ length: room }, (_, i) => `module_${i + 1}`)])
})
