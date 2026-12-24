//! Small text helpers that many parts of the chat use. Pure: no I/O. Port of text.js.

const MAX_FIELD: usize = 4000;

/// The first `n` characters of `s` (not bytes: a cut never splits a character).
pub fn head(s: &str, n: usize) -> &str {
    match s.char_indices().nth(n) {
        Some((i, _)) => &s[..i],
        None => s,
    }
}

pub fn char_len(s: &str) -> usize {
    s.chars().count()
}

/// `s` cut to MAX_FIELD characters, with an ellipsis line when it was longer.
pub fn cut(s: &str) -> String {
    if char_len(s) > MAX_FIELD { format!("{}\n…", head(s, MAX_FIELD)) } else { s.to_string() }
}

/// A symbol of the "other" class (\p{So} in JavaScript): the spinner glyphs of the agents.
fn is_symbol_other(c: char) -> bool {
    let u = c as u32;
    matches!(u,
        0x00A6 | 0x00A9 | 0x00AE | 0x00B0 | 0x0482 | 0x058D | 0x058E | 0x060E | 0x060F | 0x06DE | 0x06E9 | 0x06FD | 0x06FE
        | 0x2100..=0x2101 | 0x2103..=0x2106 | 0x2108..=0x2109 | 0x2114 | 0x2116..=0x2117 | 0x211E..=0x2123
        | 0x2195..=0x2199 | 0x219C..=0x219F | 0x21A1..=0x21A2 | 0x21A4..=0x21A5 | 0x21A7..=0x21AD | 0x21AF..=0x21CD
        | 0x21D0..=0x21D1 | 0x21D3 | 0x21D5..=0x21F3 | 0x2300..=0x2307 | 0x230C..=0x231F | 0x2322..=0x2328 | 0x232B..=0x237B
        | 0x237D..=0x239A | 0x23B4..=0x23DB | 0x23E2..=0x2426 | 0x2440..=0x244A | 0x249C..=0x24E9 | 0x2500..=0x25B6
        | 0x25B8..=0x25C0 | 0x25C2..=0x25F7 | 0x2600..=0x266E | 0x2670..=0x2767 | 0x2794..=0x27BF | 0x2800..=0x28FF
        | 0x2B00..=0x2B2F | 0x2B45..=0x2B46 | 0x2B4D..=0x2B73 | 0x2B76..=0x2B95 | 0x2B97..=0x2BFF | 0x1F000..=0x1F0FF
        | 0x1F10D..=0x1F1AD | 0x1F1E6..=0x1F202 | 0x1F210..=0x1F23B | 0x1F240..=0x1F248 | 0x1F250..=0x1F251
        | 0x1F260..=0x1F265 | 0x1F300..=0x1F3FA | 0x1F400..=0x1F6D7 | 0x1F6DC..=0x1F6EC | 0x1F6F0..=0x1F6FC
        | 0x1F700..=0x1F776 | 0x1F77B..=0x1F7D9 | 0x1F7E0..=0x1F7EB | 0x1F7F0 | 0x1F800..=0x1F8FF | 0x1F900..=0x1FAFF)
}

/// The title of a terminal window as the app shows it. Claude Code puts a spinner glyph (✳, ✶, ◑, *) before its title,
/// other agents a braille spinner: the "other symbol" class holds them all, and a path title ("~/p/x") keeps its "~".
/// OpenCode puts "OC | " before the chat title: the agent mark of the app says that already.
pub fn plain_title(title: &str) -> String {
    let t = title.trim_start_matches(|c: char| is_symbol_other(c) || c == '·' || c == '*' || c.is_whitespace());
    if let Some(rest) = t.strip_prefix("OC") {
        let r = rest.trim_start();
        if let Some(r) = r.strip_prefix('|') {
            return r.trim_start().to_string();
        }
    }
    t.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn plain_title_drops_the_spinner_and_the_opencode_mark() {
        assert_eq!(plain_title("✳ Fix the bug"), "Fix the bug");
        assert_eq!(plain_title("OC | Pear reply"), "Pear reply");
        assert_eq!(plain_title("~/p/x"), "~/p/x");
        assert_eq!(plain_title(""), "");
        assert_eq!(plain_title("⠦ braille"), "braille");
    }

}
