use crate::library::duplicate::write_str;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedLyricLine {
    pub timestamp_ms: i64,
    pub text: String,
    pub romanization: Option<String>,
}

const HANGUL_INITIALS: [&str; 19] = [
    "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p",
    "h",
];
const HANGUL_MEDIALS: [&str; 21] = [
    "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we",
    "wi", "yu", "eu", "ui", "i",
];
const HANGUL_FINALS: [&str; 28] = [
    "", "k", "k", "ks", "n", "nj", "nh", "t", "l", "lk", "lm", "lb", "ls", "lt", "lp", "lh", "m",
    "p", "ps", "t", "t", "ng", "t", "t", "k", "t", "p", "h",
];

fn hiragana_to_roman(ch: char) -> Option<&'static str> {
    match ch {
        'あ' => Some("a"),
        'い' => Some("i"),
        'う' => Some("u"),
        'え' => Some("e"),
        'お' => Some("o"),
        'か' => Some("ka"),
        'き' => Some("ki"),
        'く' => Some("ku"),
        'け' => Some("ke"),
        'こ' => Some("ko"),
        'さ' => Some("sa"),
        'し' => Some("shi"),
        'す' => Some("su"),
        'せ' => Some("se"),
        'そ' => Some("so"),
        'た' => Some("ta"),
        'ち' => Some("chi"),
        'つ' => Some("tsu"),
        'て' => Some("te"),
        'と' => Some("to"),
        'な' => Some("na"),
        'に' => Some("ni"),
        'ぬ' => Some("nu"),
        'ね' => Some("ne"),
        'の' => Some("no"),
        'は' => Some("ha"),
        'ひ' => Some("hi"),
        'ふ' => Some("fu"),
        'へ' => Some("he"),
        'ほ' => Some("ho"),
        'ま' => Some("ma"),
        'み' => Some("mi"),
        'む' => Some("mu"),
        'め' => Some("me"),
        'も' => Some("mo"),
        'ら' => Some("ra"),
        'り' => Some("ri"),
        'る' => Some("ru"),
        'れ' => Some("re"),
        'ろ' => Some("ro"),
        'わ' => Some("wa"),
        'を' => Some("o"),
        'ん' => Some("n"),
        _ => None,
    }
}

pub fn romanize_if_needed(text: &str) -> Option<String> {
    let has_hangul_or_kana = text
        .chars()
        .any(|c| ('\u{AC00}'..='\u{D7A3}').contains(&c) || ('\u{3040}'..='\u{30FF}').contains(&c));
    if !has_hangul_or_kana {
        return None;
    }
    let mut out = String::with_capacity(text.len() * 2);
    for ch in text.chars() {
        if ('\u{AC00}'..='\u{D7A3}').contains(&ch) {
            let code = (ch as u32) - 0xAC00;
            let i = (code / (21 * 28)) as usize;
            let m = ((code % (21 * 28)) / 28) as usize;
            let f = (code % 28) as usize;
            out.push_str(HANGUL_INITIALS[i]);
            out.push_str(HANGUL_MEDIALS[m]);
            out.push_str(HANGUL_FINALS[f]);
        } else if ('\u{3041}'..='\u{3096}').contains(&ch) {
            if let Some(r) = hiragana_to_roman(ch) {
                out.push_str(r);
            } else {
                out.push(ch);
            }
        } else {
            out.push(ch);
        }
    }
    let trimmed = out.trim();
    if trimmed.is_empty() || trimmed == text {
        None
    } else {
        Some(trimmed.to_string())
    }
}

/// Parses `[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, `[mm:ss:xx]` multi-tag LRC content in a single pass.
pub fn parse_lrc(lrc_content: &str) -> Vec<ParsedLyricLine> {
    let mut out = Vec::new();
    let mut tags: Vec<i64> = Vec::with_capacity(4);
    let mut clean_buf = String::with_capacity(128);

    for raw_line in lrc_content.lines() {
        tags.clear();
        clean_buf.clear();

        let bytes = raw_line.as_bytes();
        let mut i = 0usize;
        while i < bytes.len() {
            if bytes[i] == b'[' {
                if let Some((tag_ms, end_bracket)) = try_parse_time_tag(&raw_line[i..]) {
                    tags.push(tag_ms);
                    i += end_bracket + 1;
                    continue;
                }
            }
            let ch = raw_line[i..].chars().next().unwrap();
            clean_buf.push(ch);
            i += ch.len_utf8();
        }

        if tags.is_empty() {
            continue;
        }
        let clean = clean_buf.trim();
        if clean.is_empty() {
            continue;
        }
        let rom = romanize_if_needed(clean);
        for &ts in &tags {
            out.push(ParsedLyricLine {
                timestamp_ms: ts,
                text: clean.to_string(),
                romanization: rom.clone(),
            });
        }
    }

    out.sort_by_key(|line| line.timestamp_ms);
    out
}

fn try_parse_time_tag(slice: &str) -> Option<(i64, usize)> {
    let close = slice.find(']')?;
    if !(5..=12).contains(&close) {
        return None;
    }
    let inner = &slice[1..close];
    let colon = inner.find(':')?;
    let min_str = &inner[..colon];
    if min_str.is_empty() || min_str.len() > 2 || !min_str.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let rest = &inner[colon + 1..];
    let (sec_str, frac_str) = if let Some(sep) = rest.find(['.', ':']) {
        (&rest[..sep], Some(&rest[sep + 1..]))
    } else {
        (rest, None)
    };
    if sec_str.len() != 2 || !sec_str.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let min: i64 = min_str.parse().ok()?;
    let sec: i64 = sec_str.parse().ok()?;
    let millis: i64 = match frac_str {
        None => 0,
        Some(f) => {
            if f.is_empty() || f.len() > 3 || !f.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            let raw: i64 = f.parse().ok()?;
            match f.len() {
                1 => raw * 100,
                2 => raw * 10,
                _ => raw,
            }
        }
    };
    Some((min * 60_000 + sec * 1_000 + millis, close))
}

pub fn encode_lrc_lines(lines: &[ParsedLyricLine]) -> Vec<u8> {
    let mut buf = Vec::with_capacity(lines.len() * 48 + 4);
    buf.extend_from_slice(&(lines.len() as u32).to_le_bytes());
    for line in lines {
        buf.extend_from_slice(&line.timestamp_ms.to_le_bytes());
        write_str(&mut buf, &line.text);
        match &line.romanization {
            Some(r) => {
                buf.push(1);
                write_str(&mut buf, r);
            }
            None => {
                buf.push(0);
            }
        }
    }
    buf
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_multi_tag_lrc_and_romanizes_hangul() {
        let lrc = "[ti:Song]\n[00:12.50][01:05.2]사랑해\n[00:05.00]Hello\n[00:20]   \n";
        let lines = parse_lrc(lrc);
        assert_eq!(lines.len(), 3);
        assert_eq!(lines[0].timestamp_ms, 5000);
        assert_eq!(lines[0].text, "Hello");
        assert_eq!(lines[0].romanization, None);
        assert_eq!(lines[1].timestamp_ms, 12500);
        assert_eq!(lines[1].text, "사랑해");
        assert_eq!(lines[1].romanization.as_deref(), Some("saranghae"));
        assert_eq!(lines[2].timestamp_ms, 65200);
    }
}
