// The screen of a tmux pane as data: `tmux capture-pane -p -e` text (SGR escapes only) turned into rows of
// styled runs. Pure functions: `node --test meowttyd/screen.test.js` runs the tests on any machine.

/** The default style: no attributes, default colors. */
const PLAIN = Object.freeze({});

/** An xterm color from SGR: a palette index (0 to 255) or '#rrggbb'. */
const hex = (r, g, b) => '#' + [r, g, b].map(v => Math.max(0, Math.min(255, v)).toString(16).padStart(2, '0')).join('');

/**
 * Applies the SGR parameters to a style and returns the new style. The parameters are strings, with ':' kept
 * inside one parameter (for example '38:2::255:0:0' or '4:3').
 */
export function applySgr(style, params) {
  const s = { ...style };
  const list = params.length ? params : ['0'];
  for (let i = 0; i < list.length; i++) {
    const sub = list[i].split(':').map(x => (x === '' ? -1 : Number(x)));
    const code = sub[0] < 0 ? 0 : sub[0];
    // An extended color: 38/48/58 with ';5;n', ';2;r;g;b', ':5:n', ':2:r:g:b' or ':2:cs:r:g:b'.
    const color = () => {
      if (sub.length > 1) {
        if (sub[1] === 5) return sub[2];
        if (sub[1] === 2) return sub.length >= 6 ? hex(sub[3], sub[4], sub[5]) : hex(sub[2], sub[3], sub[4]);
        return undefined;
      }
      const kind = Number(list[i + 1]);
      if (kind === 5) { const n = Number(list[i + 2]); i += 2; return n; }
      if (kind === 2) { const c = hex(Number(list[i + 2]), Number(list[i + 3]), Number(list[i + 4])); i += 4; return c; }
      return undefined;
    };
    if (code === 0) { for (const k of Object.keys(s)) delete s[k]; }
    else if (code === 1) s.bold = true;
    else if (code === 2) s.dim = true;
    else if (code === 3) s.italic = true;
    else if (code === 4) {
      const kind = sub.length > 1 ? sub[1] : 1;
      const names = [undefined, 'single', 'double', 'curly', 'dotted', 'dashed'];
      if (kind === 0) delete s.underline; else s.underline = names[kind] || 'single';
    } else if (code === 5 || code === 6) s.blink = true;
    else if (code === 7) s.inverse = true;
    else if (code === 8) s.hidden = true;
    else if (code === 9) s.strike = true;
    else if (code === 21) s.underline = 'double';
    else if (code === 22) { delete s.bold; delete s.dim; }
    else if (code === 23) delete s.italic;
    else if (code === 24) delete s.underline;
    else if (code === 25) delete s.blink;
    else if (code === 27) delete s.inverse;
    else if (code === 28) delete s.hidden;
    else if (code === 29) delete s.strike;
    else if (code >= 30 && code <= 37) s.fg = code - 30;
    else if (code === 38) { const c = color(); if (c !== undefined) s.fg = c; }
    else if (code === 39) delete s.fg;
    else if (code >= 40 && code <= 47) s.bg = code - 40;
    else if (code === 48) { const c = color(); if (c !== undefined) s.bg = c; }
    else if (code === 49) delete s.bg;
    else if (code === 53) s.overline = true;
    else if (code === 55) delete s.overline;
    else if (code === 58) { const c = color(); if (c !== undefined) s.underlineColor = c; }
    else if (code === 59) delete s.underlineColor;
    else if (code >= 90 && code <= 97) s.fg = code - 90 + 8;
    else if (code >= 100 && code <= 107) s.bg = code - 100 + 8;
  }
  return s;
}

const sameStyle = (a, b) => {
  const ka = Object.keys(a);
  return ka.length === Object.keys(b).length && ka.every(k => a[k] === b[k]);
};

/**
 * Parses `capture-pane -p -e` output: one row for each line, each row a list of runs { text, ...style }.
 * The style holds only what is not default (bold, fg, underline: 'curly', link: url, ...). The style carries
 * over from one line to the next, as in the captured stream. OSC 8 links become a `link` field.
 */
export function parseStyled(text) {
  const rows = [];
  let style = PLAIN;
  for (const line of text.replace(/\n$/, '').split('\n')) {
    const runs = [];
    let buf = '';
    const flush = () => {
      if (!buf) return;
      const last = runs[runs.length - 1];
      if (last && sameStyle(last.style, style)) last.text += buf;
      else runs.push({ text: buf, style });
      buf = '';
    };
    for (let i = 0; i < line.length; i++) {
      const ch = line[i];
      if (ch !== '\x1b') { buf += ch; continue; }
      if (line[i + 1] === '[') {
        // CSI: only SGR (final 'm') matters here; others are skipped.
        let j = i + 2;
        while (j < line.length && !/[\x40-\x7e]/.test(line[j])) j++;
        if (line[j] === 'm') {
          flush();
          const body = line.slice(i + 2, j);
          style = applySgr(style, body === '' ? [] : body.split(';'));
        }
        // Cursor forward: the PTY host writes a gap of empty cells this way. The gap is spaces in the current style.
        else if (line[j] === 'C') buf += ' '.repeat(Math.min(Number(line.slice(i + 2, j)) || 1, 1000));
        i = j;
      } else if (line[i + 1] === ']') {
        // OSC, to BEL or ST. OSC 8 sets or ends a link.
        let j = i + 2;
        while (j < line.length && line[j] !== '\x07' && !(line[j] === '\x1b' && line[j + 1] === '\\')) j++;
        const body = line.slice(i + 2, j);
        if (body.startsWith('8;')) {
          flush();
          const url = body.slice(body.indexOf(';', 2) + 1);
          style = { ...style };
          if (url) style.link = url; else delete style.link;
        }
        i = line[j] === '\x07' ? j : j + 1;
      } else {
        // Another escape: ESC, any intermediates (0x20 to 0x2F), the final char. Skip it.
        let j = i + 1;
        while (j < line.length && line[j] >= ' ' && line[j] <= '/') j++;
        i = j;
      }
    }
    flush();
    rows.push(runs.map(r => ({ text: r.text, ...r.style })));
  }
  return rows;
}

/** The plain text of a parsed row. */
export const rowText = row => row.map(r => r.text).join('');
