// The files each finished turn changed (turnChanges in ToolWords.kt).
import type { Row, StepFile } from "./state"
import { changed, editTexts, filePath, isEdit } from "./words"

export type FileChange = {
  path: string
  name: string
  added: number
  removed: number
  binary?: boolean
  deleted?: boolean
  checkpoint?: string
  edits: [string, string][]
  steps: [string, StepFile][]
}

export type TurnSummary = {
  replyKey: string
  userId?: string
  checkpoint?: string
  files: FileChange[]
}

const baseName = (p: string) => p.split("/").pop() || p
const inProject = (whole: string, path: string) => whole === path || whole.endsWith(`/${path}`)

function otherChanges(edits: Row[], made: [string, StepFile][]): FileChange[] {
  const byPath = new Map<string, FileChange>()
  for (const t of edits) {
    const path = filePath(t)!
    const f = byPath.get(path) ?? { path, name: baseName(path), added: 0, removed: 0, edits: [], steps: [] }
    const pair = editTexts(t), lines = changed(t), added = lines.filter(([k]) => k === "+").length
    if (pair[0] || pair[1]) f.edits.push(pair)
    f.added += added
    f.removed += lines.length - added
    byPath.set(path, f)
  }
  for (const [stepId, f] of made) {
    const cur = byPath.get(f.path)
    if (cur) {
      cur.steps.push([stepId, f])
      cur.added += f.added
      cur.removed += f.removed
      if (f.binary) cur.binary = true
      if (f.deleted) cur.deleted = true
    } else {
      byPath.set(f.path, { path: f.path, name: baseName(f.path), added: f.added, removed: f.removed, binary: f.binary, deleted: f.deleted, edits: [], steps: [[stepId, f]] })
    }
  }
  return [...byPath.values()]
}

/**
 * The files each finished turn changed, keyed by the last reply of the turn.
 * A turn that still runs (`busy`) has none yet.
 */
export function turnList(
  rows: Row[],
  busy: boolean,
  compared: Record<string, StepFile[]> = {},
  marks: Record<string, string> = {},
  steps: Record<string, StepFile[]> = {},
): TurnSummary[] {
  const out: TurnSummary[] = []
  let asked: string | undefined
  let reply: string | undefined
  let edits: Row[] = []
  let made: [string, StepFile][] = []

  const close = () => {
    const at = reply
    const cp = asked ? marks[asked] : undefined
    const files: FileChange[] = (asked ? compared[asked] ?? [] : []).map(f => ({
      path: f.path,
      name: baseName(f.path),
      added: f.added,
      removed: f.removed,
      binary: f.binary,
      deleted: f.deleted,
      checkpoint: cp,
      edits: [],
      steps: [],
    }))
    const others = otherChanges(edits, made).filter(o => !files.some(f => inProject(o.path, f.path)))
    if (at && (files.length || others.length)) out.push({ replyKey: at, userId: asked, checkpoint: cp, files: [...files, ...others] })
    reply = undefined
    edits = []
    made = []
  }

  for (const r of rows) {
    if (r.kind === "user") {
      if (!r.id.startsWith("mine-") && (!(asked && asked in compared) || r.id in marks)) {
        close()
        asked = r.id
      }
    } else if (r.kind === "reply") {
      // The text of a live reply is not read: the list would be made again with each of its words.
      if (r.id === "live" || r.text?.trim()) reply = r.key
    } else if (r.kind === "tool") {
      if (isEdit(r) && r.result != null && !r.error && filePath(r)) edits.push(r)
      else {
        const list = steps[r.id]
        if (list?.length) for (const f of list) made.push([`step:${r.id}`, f])
      }
    }
  }
  if (!busy) close()
  return out
}

export function turnChanges(
  rows: Row[],
  busy: boolean,
  compared: Record<string, StepFile[]> = {},
  marks: Record<string, string> = {},
  steps: Record<string, StepFile[]> = {},
): Map<string, FileChange[]> {
  return new Map(turnList(rows, busy, compared, marks, steps).map(t => [t.replyKey, t.files]))
}
