// Hint words for the speech recognizer. Same logic as platform/VoiceHints.kt.
const FIXED = [
  "Claude", "Claude Code", "OpenCode", "Codex", "Gemini", "Antigravity",
  "GitHub", "Kotlin", "Gradle", "APK", "CLI", "Tailscale", "mtty", "Doosha",
]
export const DEFAULT_VOICE_HINTS = FIXED.join(", ")

const MAX_HINTS = 30
const SEPARATORS = /[,\r\n\t]+/g
const SPACES = / {2,}/g
const HAS_LETTER = /\p{L}/u
const HEX_HASH = /^[0-9a-fA-F]{7,}$/

const clean = (raw: string) => raw.replace(SEPARATORS, " ").replace(SPACES, " ").trim()
const keep = (name: string) => name.length >= 3 && HAS_LETTER.test(name) && !HEX_HASH.test(name)

function fileStem(path: string): string {
  const trimmed = path.replace(/[/\\]+$/, "")
  const base = trimmed.slice(Math.max(trimmed.lastIndexOf("/"), trimmed.lastIndexOf("\\")) + 1)
  const dot = base.lastIndexOf(".")
  return dot > 0 ? base.slice(0, dot) : base
}

/** Fixed names, then project, branch (not main/master), and file names without folder or extension. `paths` are newest first. */
export function voiceHints(project: string | null | undefined, branch: string | null | undefined, paths: readonly string[]): string {
  const out: string[] = []
  const seen = new Set<string>()
  const add = (raw: string | null | undefined) => {
    if (out.length >= MAX_HINTS || raw == null) return
    const name = clean(raw)
    if (!keep(name)) return
    const key = name.toLowerCase()
    if (!seen.has(key)) { seen.add(key); out.push(name) }
  }
  for (const h of FIXED) add(h)
  add(project)
  if (branch != null) {
    const b = clean(branch).toLowerCase()
    if (b !== "main" && b !== "master") add(branch)
  }
  for (const p of paths) {
    if (out.length >= MAX_HINTS) break
    add(fileStem(p))
  }
  return out.join(", ")
}
