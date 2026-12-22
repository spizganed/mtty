//! The sizes of the pictures that a chat message names, from their headers. The app draws each loading box in the shape of its
//! picture, so the list does not jump when the picture arrives.

use super::items::Images;
use super::pins::PIC;
use base64::Engine;
use serde_json::{Map, Value, json};
use std::io::Read;
use std::path::Path;

/// The size stands in the first bytes; a JPEG can have a thumbnail and a colour profile before it.
const HEAD: usize = 192 * 1024;

/// Adds `sizes` (`{ src: [width, height] }`) to the chat message `m`: the picture items, the results and the replies.
/// `images`: the transcript images of this read. A picture with no readable header is left out.
pub fn add(m: &mut Value, images: &Images, home: &Path, cwd: &Path) {
    let Some(items) = m["items"].as_array() else { return };
    let mut sizes = Map::new();
    for i in items {
        let srcs: Vec<&str> = match i["kind"].as_str() {
            Some("image") => i["src"].as_str().into_iter().collect(),
            Some("result") => i["images"].as_array().into_iter().flatten().filter_map(Value::as_str).collect(),
            Some("text") => PIC
                .captures_iter(i["text"].as_str().unwrap_or(""))
                .filter_map(|c| c.get(1))
                .map(|s| i["pics"][s.as_str()].as_str().unwrap_or(s.as_str()))
                .collect(),
            _ => continue,
        };
        for src in srcs {
            if !sizes.contains_key(src)
                && let Some((w, h)) = head(src, images, home, cwd).and_then(|b| size_of(&b))
            {
                sizes.insert(src.to_string(), json!([w, h]));
            }
        }
    }
    if !sizes.is_empty() {
        m["sizes"] = Value::Object(sizes);
    }
}

fn head(src: &str, images: &Images, home: &Path, cwd: &Path) -> Option<Vec<u8>> {
    if let Some(id) = src.strip_prefix("tx:") {
        let data = images.get(id)?.1.as_bytes();
        // 4 characters hold 3 bytes: a cut at a multiple of 4 decodes.
        return base64::engine::general_purpose::STANDARD.decode(&data[..data.len().min(HEAD)]).ok();
    }
    let file = src.strip_prefix("~/").map_or_else(|| cwd.join(src), |r| home.join(r));
    if !std::fs::metadata(&file).is_ok_and(|m| m.is_file()) {
        return None; // a pipe would block the read
    }
    let mut out = Vec::new();
    std::fs::File::open(&file).ok()?.take(HEAD as u64).read_to_end(&mut out).ok()?;
    Some(out)
}

/// Width and height of a PNG, GIF, BMP, WebP or JPEG.
fn size_of(b: &[u8]) -> Option<(u32, u32)> {
    let be16 = |i: usize| Some(u16::from_be_bytes(b.get(i..i + 2)?.try_into().ok()?) as u32);
    let le16 = |i: usize| Some(u16::from_le_bytes(b.get(i..i + 2)?.try_into().ok()?) as u32);
    let le24 = |i: usize| Some(le16(i)? | (*b.get(i + 2)? as u32) << 16);
    let be32 = |i: usize| Some(u32::from_be_bytes(b.get(i..i + 4)?.try_into().ok()?));
    let le32 = |i: usize| Some(i32::from_le_bytes(b.get(i..i + 4)?.try_into().ok()?).unsigned_abs());
    let (w, h) = if b.starts_with(b"\x89PNG") {
        (be32(16)?, be32(20)?)
    } else if b.starts_with(b"GIF8") {
        (le16(6)?, le16(8)?)
    } else if b.starts_with(b"BM") {
        (le32(18)?, le32(22)?) // a negative height: the rows go from the top
    } else if b.starts_with(b"RIFF") && b.get(8..12)? == b"WEBP" {
        match b.get(12..16)? {
            b"VP8X" => (le24(24)? + 1, le24(27)? + 1),
            b"VP8L" => {
                let v = le32_bits(b.get(21..25)?);
                ((v & 0x3fff) + 1, (v >> 14 & 0x3fff) + 1)
            }
            _ => (le16(26)? & 0x3fff, le16(28)? & 0x3fff),
        }
    } else if b.starts_with(&[0xff, 0xd8]) {
        let mut i = 2;
        loop {
            let (mark, kind) = (*b.get(i)?, *b.get(i + 1)?);
            if mark != 0xff {
                return None;
            }
            match kind {
                0xff => i += 1, // a fill byte
                0xc0..=0xcf if !matches!(kind, 0xc4 | 0xc8 | 0xcc) => break (be16(i + 7)?, be16(i + 5)?),
                _ => i += 2 + be16(i + 2)? as usize,
            }
        }
    } else {
        return None;
    };
    (w > 0 && h > 0).then_some((w, h))
}

fn le32_bits(b: &[u8]) -> u32 {
    b.iter().rev().fold(0, |v, x| v << 8 | *x as u32)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_the_size_of_each_format() {
        let png = [b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR".as_slice(), &[0, 0, 7, 208, 0, 0, 4, 56]].concat();
        assert_eq!(size_of(&png), Some((2000, 1080)));
        assert_eq!(size_of(b"GIF89a\x0a\0\x05\0"), Some((10, 5)));
        // An EXIF part and a table (0xc4) stand before the frame.
        let jpg = [0xff, 0xd8, 0xff, 0xe1, 0, 4, 1, 1, 0xff, 0xc4, 0, 3, 9, 0xff, 0xc2, 0, 17, 8, 1, 0, 2, 0];
        assert_eq!(size_of(&jpg), Some((512, 256)));
        assert_eq!(size_of(b"RIFF\0\0\0\0WEBPVP8X\0\0\0\0\0\0\0\0\x63\0\0\x31\0\0"), Some((100, 50)));
        // 14 bits of width - 1, then 14 bits of height - 1.
        let v: u32 = 99 | 49 << 14;
        assert_eq!(size_of(&[b"RIFF\0\0\0\0WEBPVP8L\0\0\0\0\x2f".as_slice(), &v.to_le_bytes()].concat()), Some((100, 50)));
        assert_eq!(size_of(&jpg[..12]), None);
        assert_eq!(size_of(b"no picture"), None);
    }

    #[test]
    fn a_message_names_the_size_of_each_picture() {
        let d = std::env::temp_dir().join(format!("picsize-{}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        std::fs::write(d.join("a.gif"), b"GIF89a\x0a\0\x05\0").unwrap();
        std::fs::write(d.join("copy.gif"), b"GIF89a\x03\0\x04\0").unwrap();
        let copy = d.join("copy.gif").display().to_string();
        let mut images = Images::new();
        images.insert("i1".into(), ("image/gif".into(), base64::engine::general_purpose::STANDARD.encode(b"GIF89a\x01\0\x02\0")));
        let mut m = json!({ "t": "chat", "items": [
            { "kind": "text", "text": "![x](a.gif) ![y](old.gif) ![z](gone.gif)", "pics": { "old.gif": copy } },
            { "kind": "image", "src": "tx:i1" }, { "kind": "result", "images": ["tx:i1", "tx:none"] }, { "kind": "user", "text": "hi" },
        ] });
        add(&mut m, &images, &d, &d);
        assert_eq!(m["sizes"], json!({ "a.gif": [10, 5], copy: [3, 4], "tx:i1": [1, 2] }));
        let mut none = json!({ "t": "chat", "items": [{ "kind": "user", "text": "hi" }] });
        add(&mut none, &images, &d, &d);
        assert!(none.get("sizes").is_none());
        std::fs::remove_dir_all(&d).unwrap();
    }
}
