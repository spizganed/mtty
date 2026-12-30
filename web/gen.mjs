// Writes src/gen.css and src/gen.ts from the Kotlin files of the app, so the page has the same colors, sizes, corners, motion,
// icons, marks and greetings. Runs before each build. A value that it cannot find stops the build: the app moved it.
import { readFileSync, writeFileSync } from "node:fs"

const app = new URL("../app/src/main/", import.meta.url)
const kit = name => readFileSync(new URL(`kotlin/com/spizganed/mtty/ui/kit/${name}`, app), "utf8")
const [newChat, picker, brands, agentParts] = ["UiNewChat.kt", "Picker.kt", "Brands.kt", "AgentParts.kt"].map(kit)
const appearance = readFileSync(new URL("kotlin/com/spizganed/mtty/ui/settings/Appearance.kt", app), "utf8")
// packages/kit: the parts with nothing of mtty in them.
const [ui, kitTheme, icons, motion] = ["Ui.kt", "Theme.kt", "UiIcons.kt", "Motion.kt"].map(name => readFileSync(new URL(`../packages/kit/src/main/kotlin/com/spizganed/mtty/ui/kit/${name}`, import.meta.url), "utf8"))
// The options of the chats are in the app.
const theme = kitTheme + readFileSync(new URL("../app/src/main/kotlin/com/spizganed/mtty/ui/kit/ChatLook.kt", import.meta.url), "utf8")
const kitFile = name => readFileSync(new URL(`../packages/kit/src/main/kotlin/com/spizganed/mtty/ui/kit/${name}`, import.meta.url), "utf8")
const [fluid, marksKt, dialogKt] = ["FluidText.kt", "WorkingMark.kt", "UiDialog.kt"].map(kitFile)
const glideKt = readFileSync(new URL("../packages/glide/src/main/kotlin/com/spizganed/mtty/term/Glide.kt", import.meta.url), "utf8")
const menuKt = kit("SideMenu.kt")
const mttyd = readFileSync(new URL("kotlin/com/spizganed/mtty/daemon/Mttyd.kt", app), "utf8")
const find = (text, re, what) => {
  const m = text.match(re)
  if (!m) throw new Error(`gen.mjs: ${what} is not where it was`)
  return m
}

const css = (hex, dark) => {
  const m = hex.match(/^Color\(0x([0-9A-F]{2})([0-9A-F]{6})\)$/)
  if (m) return m[1] === "FF" ? `#${m[2]}` : `#${m[2]}${m[1]}`
  const ref = hex.match(/^dark\.(\w+)$/)
  if (ref && dark?.[ref[1]]) return dark[ref[1]]
  throw new Error(`gen.mjs: color ${hex}`)
}
function palette(name, dark) {
  const body = find(ui, new RegExp(`val ${name} = Palette\\(([\\s\\S]*?)\\n    \\)`), `the palette ${name}`)[1]
  const p = Object.fromEntries([...body.matchAll(/(\w+) = (Color\(0x[0-9A-F]{8}\)|dark\.\w+)/g)].map(([, k, v]) => [k, css(v, dark)]))
  p.accentText ??= p.accent
  p.amber = p.accent // the page can set another accent; the first dot of the choice shows this one
  return p
}
const dark = palette("dark")
const themes = { oled: dark, soft: palette("soft", dark), dark: palette("grey"), light: palette("light") }
const [, lightError] = find(theme, /error = Color\(0xFF([0-9A-F]{6})\), onError = Color.White/, "the light error color")
const [, oledError, greyError] = find(theme, /error = if \(oled\) Color\(0xFF([0-9A-F]{6})\) else Color\(0xFF([0-9A-F]{6})\)/, "the dark error colors")
const errors = { oled: `#${oledError}`, soft: `#${oledError}`, dark: `#${greyError}`, light: `#${lightError}` }
// Code: the light colors come first in Theme.kt, then the dark ones.
const code = [...theme.matchAll(/codeString = Color\(0xFF([0-9A-F]{6})\), codeNumber = Color\(0xFF([0-9A-F]{6})\)/g)]
if (code.length !== 2) throw new Error("gen.mjs: the code colors are not where they were")
for (const [name, i] of [["light", 0], ["oled", 1], ["soft", 1], ["dark", 1]]) themes[name] = { ...themes[name], codeString: `#${code[i][1]}`, codeNumber: `#${code[i][2]}` }
// The hues of the effort ring, in the order of EFFORT_HUES.
const hue = Object.fromEntries([...ui.matchAll(/(\w+)\(Color\(0xFF([0-9A-F]{6})\), Color\(0xFF([0-9A-F]{6})\)\)/g)].map(([, n, d, l]) => [n, [d, l]]))
const effortHues = find(agentParts, /EFFORT_HUES = listOf\(([^)]*)\)/, "the effort colors")[1].split(", ").map(h => hue[h.replace("Hue.", "")])
if (effortHues.some(h => !h)) throw new Error("gen.mjs: a color of EFFORT_HUES is not in Hue")
effortHues.forEach(([d, l], i) => { for (const n of ["oled", "soft", "dark", "light"]) themes[n][`effort${i}`] = `#${n === "light" ? l : d}` })
const kebab = s => s.replace(/[A-Z]/g, c => `-${c.toLowerCase()}`)
const vars = (p, error) => [...Object.entries(p), ["error", error]].map(([k, v]) => `--${kebab(k)}: ${v};`).join(" ")

const dp = (name, text = ui) => Number(find(text, new RegExp(`val ${name}(?:: Dp)?(?: get\\(\\))? = ([\\d.]+)\\.dp`), name)[1])
const shape = name => Number(find(theme, new RegExp(`val ${name} = RoundedCornerShape\\((\\d+)\\.dp`), `the corner ${name}`)[1])
const size = name => Number(find(ui, new RegExp(`const val ${name} = ([\\d.]+)f`), name)[1])
const type = name => {
  const [, s, l] = find(ui, new RegExp(`val ${name} = TextStyle\\(fontSize = (\\d+)\\.sp, lineHeight = (\\d+)\\.sp`), `the type ${name}`)
  return `${s}px/${l}px`
}
const px = { margin: dp("margin"), "chat-margin": dp("chatMargin"), gap: dp("gap"), "row-height": dp("rowHeight"), "row-icon": dp("rowIcon"), hit: dp("hit"), "mark-slot": dp("menuMarkSlot"), "row-inset": dp("menuRowPad"), dot: dp("statusDot"), "state-mark": dp("detailIcon"), "bar-icon": dp("barIcon"),
  "composer-button": dp("composerButton"), "capsule-min": dp("capsuleMin"), "card-gap": dp("cardGap"), "pill-icon": dp("pillIcon"), "tool-icon": dp("toolIcon"),
  "r-small": shape("small"), "r-row": shape("row"), "r-box": shape("box") }

/** A spring of Compose (mass 1) as a CSS linear() curve and its length. */
function spring(damping, stiffness) {
  const w = Math.sqrt(stiffness), under = damping < 1, wd = under ? w * Math.sqrt(1 - damping ** 2) : 0
  const at = t => (under ? 1 - Math.exp(-damping * w * t) * (Math.cos(wd * t) + ((damping * w) / wd) * Math.sin(wd * t)) : 1 - Math.exp(-w * t) * (1 + w * t))
  let end = 0
  for (let t = 0; t < 2; t += 0.004) if (Math.abs(1 - at(t)) > 0.002) end = t
  end += 0.004
  const steps = 28
  const curve = Array.from({ length: steps + 1 }, (_, i) => (i === steps ? 1 : Number(at((end * i) / steps).toFixed(4))))
  return { ms: Math.round(end * 1000), curve: `linear(${curve.join(", ")})` }
}
const springOf = name => {
  const m = find(ui, new RegExp(`fun <T> ${name}\\(\\)[\\s\\S]*?spring\\(dampingRatio = ([\\d.]+)f, stiffness = ([\\w.]+?)f?\\)`), `the spring ${name}`)
  const k = Number(m[2]) || Number(find(ui, new RegExp(`const val ${m[2]} = (\\d+)f`), m[2])[1])
  return spring(Number(m[1]), k)
}
const springs = { press: springOf("press"), settle: springOf("settle"), push: springOf("tab"), "drawer-close": springOf("drawerClose"), follow: spring(1, 1500) /* StiffnessMedium of Compose, in UiMotion.follow */ }
const ms = name => Number(find(motion, new RegExp(`const val ${name} = (\\d+)`), name)[1])

/** One number of a Kotlin file by the text before it. */
const num = (text, before, what = before) => Number(find(text, new RegExp(`${before}([\\d.]+)`), what)[1])
/** Times in ms, distances in px, speeds in 1/s: what motion.ts and marks.tsx move by. */
const MOTION = {
  fade: ms("SMALL"), screen: ms("SCREEN"), pulse: ms("PULSE"), replyLetters: ms("FADE_IN"),
  letters: num(ui, "const val LETTERS_MS = "), lettersRise: dp("lettersRise"), gone: num(fluid, "FADE_S = ") * 1000,
  blink: { on: num(fluid, "BLINK_ON_MS = "), off: num(fluid, "BLINK_OFF_MS = "), fade: num(fluid, "BLINK_FADE_MS = ") },
  cursor: { front: num(glideKt, "front = Glide\\("), back: num(glideKt, "back = Glide\\("), line: num(glideKt, "line = Glide\\(") },
  menuFrom: num(ui, "scaleIn\\(UiMotion.drawerClose\\(\\), initialScale = ", "the open of a menu"), menuTo: num(ui, "scaleOut\\(UiMotion.drawerClose\\(\\), targetScale = ", "the close of a menu"),
  dialogFrom: num(dialogKt, "DIALOG_FROM = "), sink: num(menuKt, "PAGE_SINK = "), dim: num(menuKt, "PAGE_DIM = "), corner: num(menuKt, "PAGE_CORNER = "),
  check: num(marksKt, "fun AnimatedCheckMark[\\s\\S]*?tween\\(", "the check"), cross: num(marksKt, "fun AnimatedErrorXMark[\\s\\S]*?tween\\(", "the cross"),
  mark: num(marksKt, "MARK_LOOP_MS = "), shimmer: num(marksKt, "SHIMMER_MS = "), band: num(marksKt, "SHIMMER_BAND = "),
}

writeFileSync(new URL("src/gen.css", import.meta.url), `/* Made by gen.mjs from the Kotlin files of the app. Do not edit. */
:root { ${vars(themes.oled, errors.oled)} color-scheme: dark; }
:root[data-theme="soft"] { ${vars(themes.soft, errors.soft)} }
:root[data-outlines] { --group: var(--content); --sheet: var(--content); --menu: var(--content); }
:root[data-theme="dark"] { ${vars(themes.dark, errors.dark)} }
:root[data-theme="light"] { ${vars(themes.light, errors.light)} color-scheme: light; }
:root {
  ${Object.entries(px).map(([k, v]) => `--${k}: ${v}px;`).join(" ")}
  ${["title2", "headline", "body", "chatRow", "subhead", "footnote", "caption1", "caption2"].map(t => `--t-${kebab(t)}: ${type(t)};`).join(" ")}
  --needs-fill: ${size("NEEDS_FILL") * 100}%; --needs-edge: ${size("NEEDS_EDGE") * 100}%; --past-title: ${size("PAST_TITLE") * 100}%; --selected: ${size("SELECTED") * 100}%;
  --press-button: ${size("PRESS_BUTTON")}; --press-pill: ${size("PRESS_PILL")}; --press-card: ${size("PRESS_CARD")};
  --fade: ${ms("SMALL")}ms ease; --spin: ${MOTION.mark / 6}ms; --check: ${MOTION.check}ms; --cross: ${MOTION.cross}ms; --shimmer: ${MOTION.shimmer}ms; --sink: ${(1 - MOTION.sink).toFixed(3)}; --dim: ${MOTION.dim}; --page-corner: ${MOTION.corner}px;
  ${Object.entries(springs).map(([k, s]) => `--${k}: ${s.ms}ms ${s.curve};`).join("\n  ")}
}
`)

const paths = Object.fromEntries([...icons.matchAll(/val (\w+): ImageVector by lazy \{ lines\("\w+", (.*?)\) \}/g)].map(([, name, args]) => [name, [...args.matchAll(/"([^"]+)"/g)].map(m => m[1])]))
if (Object.keys(paths).length < 20) throw new Error("gen.mjs: the icons are not where they were")
const all = JSON.parse(readFileSync(new URL("assets/brands.json", app), "utf8"))
const ids = Object.fromEntries([...find(brands, /fun brandOfHarness[\s\S]*?when \(id\) \{([\s\S]*?)else/, "brandOfHarness")[1].matchAll(/"(\w+)" -> "(\w+)"/g)].map(([, h, b]) => [h, b]))
const marks = Object.fromEntries(Object.entries(ids).filter(([, b]) => all[b]).map(([h, b]) => [h, { ...all[b], color: `#${(all[b].color >>> 0).toString(16).slice(2)}` }]))
// The marks of the services that a key can be for.
for (const [, b] of readFileSync(new URL("kotlin/com/spizganed/mtty/keys/KeyKinds.kt", app), "utf8").matchAll(/"(\w+)"/g)) if (all[b] && !marks[b]) marks[b] = { ...all[b], color: `#${(all[b].color >>> 0).toString(16).slice(2)}` }
const list = name => [...find(newChat, new RegExp(`${name} = listOf\\(([\\s\\S]*?)\\n?\\)\\n`), name)[1].matchAll(/"((?:[^"\\]|\\.)*)"/g)].map(m => JSON.parse(`"${m[1]}"`))
/** The arms `"a", "b" -> "words"` of the `when` of a function, as a map. */
const arms = (text, fun) => {
  const body = find(text, new RegExp(`fun ${fun}\\([\\s\\S]*?when \\(\\w+\\) \\{([\\s\\S]*?)\\n\\s*else`), fun)[1]
  return Object.fromEntries([...body.matchAll(/((?:"[^"]*"(?:, )?)+) -> "([^"]*)"/g)].flatMap(([, from, to]) => [...from.matchAll(/"([^"]*)"/g)].map(([, k]) => [k, to])))
}
const steps = [...find(agentParts, /EFFORT_STEPS = listOf\(([^)]*)\)/, "EFFORT_STEPS")[1].matchAll(/"(\w+)"/g)].map(m => m[1])
const style = readFileSync(new URL("../packages/term/src/main/kotlin/com/spizganed/mtty/term/Style.kt", import.meta.url), "utf8")
const ansi = find(style, /val base = intArrayOf\(([\s\S]*?)\)/, "the terminal colors")[1].match(/0x[0-9A-F]{6}/g).map(c => c.replace("0x", "#"))
if (ansi.length !== 16) throw new Error("gen.mjs: the terminal has not 16 colors")
const names = ["black", "red", "green", "yellow", "blue", "magenta", "cyan", "white"]
const TERM = { foreground: find(style, /c\[FOREGROUND\] = 0x(\w{6})/, "the text of the terminal")[1].replace(/^/, "#"), cursor: find(style, /c\[CURSOR\] = 0x(\w{6})/, "the cursor")[1].replace(/^/, "#"), background: "#000000", selectionBackground: `${dark.accent}59`,
  ...Object.fromEntries(ansi.map((c, i) => [i < 8 ? names[i] : `bright${names[i - 8][0].toUpperCase()}${names[i - 8].slice(1)}`, c])) }
const accents = [["Amber", ""], ...[...find(theme, /val ACCENTS = listOf\(([\s\S]*?)\n\)/, "ACCENTS")[1].matchAll(/"(\w+)" to 0xFF([0-9A-F]{6})/g)].map(([, n, c]) => [n, `#${c}`])]
const chatText = [...find(theme, /enum class ChatText\(.*?\) \{(.*?)\}/, "ChatText")[1].matchAll(/\("(\w+)", ([\d.]+)f\)/g)].map(([, n, s]) => [n, Number(s)])
/** The entries of an enum of Theme.kt or ChatLook.kt that Settings, Look offers: [stored, shown]. The effort style and the UI scale store their second value. */
const choices = (name, second) => {
  const all = [...find(theme, new RegExp(`enum class ${name}\\(.*?\\) \\{(.*?)\\}`), name)[1].matchAll(/(\w+)\("([^"]+)"(?:, "?([\w.]+?)f?"?)?\)/g)].map(([, entry, label, value]) => [second ? value : entry, label])
  if (all.length < 2 || all.some(([k]) => !k)) throw new Error(`gen.mjs: the choices of ${name}`)
  return all
}
const LOOKS = { theme: choices("ThemeMode"), detail: choices("DetailLevel"), text: choices("ChatText"), scale: choices("UiScale", true), replies: choices("ReplyStyle"), steps: choices("ToolSteps"), words: choices("StepWords"), effort: choices("EffortStyle", true), effortColors: choices("EffortColors"), motion: choices("MotionLevel") }
/** The made-up turn of the preview. */
const words = re => find(appearance, re, "PreviewTurn")[1]
const PREVIEW = { user: words(/ChatItem\.User\("u1", "(.*?)"\)/), thinking: words(/ChatItem\.Thinking\("t1", "(.*?)"\)/), reply: words(/REPLY = "(.*?)"/), pace: Number(words(/PACE_MS = (\d+)/)),
  calls: [...appearance.matchAll(/Triple\("(\w+)", mapOf\((.*?)\), "(.*?)"\)/g)].map(([, name, input, result]) => ({ name, input: Object.fromEntries([...input.matchAll(/"(\w+)" to "(.*?)"/g)].map(([, k, v]) => [k, v])), result })) }
if (PREVIEW.calls.length < 2) throw new Error("gen.mjs: the steps of PreviewTurn are not where they were")
if (accents.length < 5 || chatText.length < 3) throw new Error("gen.mjs: the accents or the chat text sizes are not where they were")
/** The language packs of TinyASR. English is in one of them too: the app has Parakeet for it, the page has not. */
const tiny = readFileSync(new URL("kotlin/com/spizganed/mtty/platform/TinyAsr.kt", app), "utf8")
const VOICE_PACKS = [...tiny.matchAll(/Pack\("([^"]+)", "([^"]+)", ([\d_]+)L, "(\w{64})", listOf\(([\s\S]*?)\n {12}\)\)/g)].map(([, id, file, bytes, sha, langs]) => ({ file, bytes: Number(bytes.replaceAll("_", "")), sha,
  languages: [...(id === "en-es-it-pt" ? [["en", "English"]] : []), ...[...langs.matchAll(/Lang\("([^"]+)", "([^"]+)"/g)].map(([, code, name]) => [code, name])] }))
if (VOICE_PACKS.length < 15 || !VOICE_PACKS.some(p => p.languages[0]?.[0] === "en") || VOICE_PACKS.some(p => !p.languages.length)) throw new Error("gen.mjs: the packs of TinyAsr.kt are not where they were")
const out = { VOICE_PACKS, EFFORT_HUES: effortHues.length, ACCENTS: accents, CHAT_TEXT: chatText, GROUNDS: Object.fromEntries(Object.entries(themes).map(([k, t]) => [k, t.content])), TERM, ICONS: paths, MARKS: marks, GREETINGS: { morning: list("GREET_MORNING"), afternoon: list("GREET_AFTERNOON"), evening: list("GREET_EVENING"), night: list("GREET_NIGHT"), anytime: list("GREET_ANYTIME"), rare: list("GREET_RARE"), plain: list("GREET_PLAIN") }, LOOKS, PREVIEW,
  AGENTS: arms(mttyd, "harnessLabelOf"), FOLDERS: arms(picker, "folderTitle"), EFFORT_STEPS: steps, EFFORT_TAGS: arms(agentParts, "effortTag"), EFFORT_TEXT: arms(agentParts, "effortText"),
  SPRING: Object.fromEntries(Object.entries(springs).map(([k, s]) => [k === "drawer-close" ? "drawerClose" : k, { duration: s.ms, easing: s.curve }])),
  RISE: { ms: Number(find(ui, /const val ROW_MS = (\d+)/, "ROW_MS")[1]), y: dp("rowRise"), scale: size("ROW_SCALE") },
  MOTION, REVEAL: { cps: ms("REVEAL_CPS"), lag: ms("REVEAL_LAG") } }
writeFileSync(new URL("src/gen.ts", import.meta.url), `// Made by gen.mjs from the Kotlin files of the app. Do not edit.
${Object.entries(out).map(([k, v]) => `export const ${k} = ${JSON.stringify(v, null, 1)}${{ ICONS: " satisfies Record<string, string[]>", ACCENTS: " as [string, string][]", LOOKS: " as Record<string, [string, string][]>", PREVIEW: " as { user: string; thinking: string; reply: string; pace: number; calls: { name: string; input: Record<string, string>; result: string }[] }", CHAT_TEXT: " as [string, number][]", AGENTS: " as Record<string, string>", FOLDERS: " as Record<string, string>", EFFORT_TAGS: " as Record<string, string>", EFFORT_TEXT: " as Record<string, string>" }[k] ?? ""}`).join("\n")}
`)
