export const PLAIN = /^(text|txt|plain|output|log|markdown|md)?$/i
// Comments, strings, numbers and the words of most languages, the four kinds that the app colors. Not a parser: it colors what a reader looks for.
const PARTS = /(\/\/[^\n]*|\/\*[\s\S]*?\*\/|(?:^|(?<=\s))#(?!\[|include|define)[^\n]*|<!--[\s\S]*?-->)|("(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|`(?:\\.|[^`\\])*`)|\b(\d[\w.]*)\b|\b(as|async|await|break|case|catch|class|const|continue|def|defer|do|done|elif|else|enum|esac|export|extends|fi|finally|fn|for|from|fun|func|function|if|impl|import|in|interface|internal|is|let|loop|match|mod|mut|new|not|null|nil|None|object|of|or|and|override|package|private|protected|pub|public|raise|return|self|static|struct|suspend|super|switch|then|this|throw|trait|true|false|True|False|try|type|typeof|undefined|unsafe|use|using|val|var|void|when|where|while|with|yield|select|from|where|insert|update|delete)\b/gm
type Parts = [string, string][]
/**
 * The text as colored parts. old: the last result of a text that has grown since. Its parts stay (the same objects, so only
 * the end of the block changes on screen) and only the text after them is read again, not the whole block in each frame.
 */
export function paint(text: string, old?: { text: string; parts: Parts }): Parts {
  let keep = 0, at = 0
  if (old?.text && text.startsWith(old.text)) {
    // A match that ends before the last line stays as it is, up to a comment or a template string that has no end yet.
    const last = old.text.lastIndexOf("\n")
    // Only an end in the new text closes one of these. With none, the search starts at the back and is short.
    const tail = text.slice(old.text.length - 2)
    const open = [["*/", "/*"], ["-->", "<!--"], ["`", "`"]].filter(([close]) => tail.includes(close)).map(x => x[1])
    if (open.length) for (let i = 0, end = 0; i < old.parts.length; i++) {
      const [kind, part] = old.parts[i]
      end += part.length
      if (end > last || (!kind && open.some(o => part.includes(o)))) break
      if (kind) keep = i + 1, at = end
    }
    else for (let i = old.parts.length - 1, end = old.text.length; i >= 0 && !keep; end -= old.parts[i--][1].length)
      if (old.parts[i][0] && end <= last) keep = i + 1, at = end
  }
  const out: Parts = old?.parts.slice(0, keep) ?? []
  const push = (kind: string, part: string) => { const was = old?.parts[out.length]; out.push(was?.[0] === kind && was[1] === part ? was : [kind, part]) }
  PARTS.lastIndex = at // matchAll starts here, and still sees the text before it
  for (const m of text.matchAll(PARTS)) {
    if (m.index > at) push("", text.slice(at, m.index))
    push(["c-comment", "c-string", "c-number", "c-word"][m.slice(1).findIndex(x => x !== undefined)], m[0])
    at = m.index + m[0].length
  }
  PARTS.lastIndex = 0
  push("", text.slice(at))
  return out
}
