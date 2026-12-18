use std::fs::File;
use std::io::Read;

#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct AudioTagMetadata {
    pub replay_gain_db: Option<f32>,
    pub replay_gain_peak: Option<f32>,
    pub bpm: i32,
}

/// Parses ReplayGain and BPM from FLAC VorbisComment, MP3 ID3v2 (v3/v4), or Ogg Vorbis/Opus headers.
pub fn analyze_audio_file_headers(path: &str) -> AudioTagMetadata {
    let Ok(mut file) = File::open(path) else {
        return AudioTagMetadata::default();
    };
    let len = file.metadata().map(|m| m.len()).unwrap_or(0);
    if len < 16 {
        return AudioTagMetadata::default();
    }
    let read_cap = len.min(512 * 1024) as usize;
    let mut buf = vec![0u8; read_cap];
    let Ok(n) = file.read(&mut buf) else {
        return AudioTagMetadata::default();
    };
    buf.truncate(n);
    analyze_audio_header_bytes(&buf)
}

pub fn analyze_audio_header_bytes(bytes: &[u8]) -> AudioTagMetadata {
    if bytes.len() < 16 {
        return AudioTagMetadata::default();
    }
    if bytes.starts_with(b"fLaC") {
        return parse_flac_blocks(bytes);
    }
    if bytes.starts_with(b"ID3") {
        return parse_id3v2(bytes);
    }
    if bytes.starts_with(b"OggS") {
        return parse_ogg_vorbis_or_opus(bytes);
    }
    AudioTagMetadata::default()
}

fn parse_flac_blocks(bytes: &[u8]) -> AudioTagMetadata {
    let mut pos = 4usize;
    while pos + 4 <= bytes.len() {
        let header_byte = bytes[pos];
        let is_last = (header_byte & 0x80) != 0;
        let block_type = header_byte & 0x7F;
        let length = ((bytes[pos + 1] as usize) << 16)
            | ((bytes[pos + 2] as usize) << 8)
            | (bytes[pos + 3] as usize);
        pos += 4;
        if pos + length > bytes.len() {
            break;
        }
        if block_type == 4 {
            return parse_vorbis_comment_payload(&bytes[pos..pos + length]);
        }
        pos += length;
        if is_last {
            break;
        }
    }
    AudioTagMetadata::default()
}

fn parse_vorbis_comment_payload(slice: &[u8]) -> AudioTagMetadata {
    let mut pos = 0usize;
    if pos + 4 > slice.len() {
        return AudioTagMetadata::default();
    }
    let vendor_len = read_u32_le(slice, pos) as usize;
    pos += 4;
    if pos.saturating_add(vendor_len).saturating_add(4) > slice.len() {
        return AudioTagMetadata::default();
    }
    pos += vendor_len;
    let count = (read_u32_le(slice, pos) as usize).min(512);
    pos += 4;

    let mut track_gain: Option<f32> = None;
    let mut album_gain: Option<f32> = None;
    let mut r128_gain: Option<f32> = None;
    let mut track_peak: Option<f32> = None;
    let mut bpm = 0i32;

    for _ in 0..count {
        if pos + 4 > slice.len() {
            break;
        }
        let item_len = read_u32_le(slice, pos) as usize;
        pos += 4;
        if pos.saturating_add(item_len) > slice.len() {
            break;
        }
        let entry = String::from_utf8_lossy(&slice[pos..pos + item_len]);
        pos += item_len;
        let Some(eq_idx) = entry.find('=') else {
            continue;
        };
        let key = entry[..eq_idx].trim().to_ascii_uppercase();
        let value = entry[eq_idx + 1..].trim();
        match key.as_str() {
            "REPLAYGAIN_TRACK_GAIN" => track_gain = parse_replay_gain_db(value),
            "REPLAYGAIN_ALBUM_GAIN" => album_gain = parse_replay_gain_db(value),
            "R128_TRACK_GAIN" => r128_gain = parse_r128_q78(value),
            "REPLAYGAIN_TRACK_PEAK" => track_peak = value.parse::<f32>().ok(),
            "BPM" | "TBPM" => {
                if let Some(b) = value
                    .parse::<f32>()
                    .ok()
                    .map(|v| v as i32)
                    .filter(|&b| (40..=260).contains(&b))
                {
                    bpm = b;
                }
            }
            _ => {}
        }
    }

    AudioTagMetadata {
        replay_gain_db: track_gain.or(r128_gain).or(album_gain),
        replay_gain_peak: track_peak,
        bpm,
    }
}

fn parse_id3v2(bytes: &[u8]) -> AudioTagMetadata {
    if bytes.len() < 20 {
        return AudioTagMetadata::default();
    }
    let major = bytes[3];
    if !(3..=4).contains(&major) {
        return AudioTagMetadata::default();
    }
    let flags = bytes[5];
    let tag_size = decode_synchsafe(bytes, 6);
    let limit = bytes.len().min(10usize.saturating_add(tag_size));
    let mut pos = 10usize;
    if (flags & 0x40) != 0 && pos + 4 <= limit {
        let ext = if major == 4 {
            decode_synchsafe(bytes, pos)
        } else {
            read_u32_be(bytes, pos) as usize
        };
        pos += ext.max(4);
    }

    let mut track_gain: Option<f32> = None;
    let mut album_gain: Option<f32> = None;
    let mut track_peak: Option<f32> = None;
    let mut bpm = 0i32;

    while pos + 10 <= limit {
        let frame_id = &bytes[pos..pos + 4];
        if frame_id == [0, 0, 0, 0] {
            break;
        }
        let frame_size = if major == 4 {
            decode_synchsafe(bytes, pos + 4)
        } else {
            read_u32_be(bytes, pos + 4) as usize
        };
        pos += 10;
        if frame_size == 0 || pos + frame_size > limit {
            break;
        }
        let payload = &bytes[pos..pos + frame_size];
        if frame_id == b"TBPM" && frame_size >= 2 {
            let txt = decode_id3_text(payload);
            if let Some(b) = txt
                .trim()
                .parse::<f32>()
                .ok()
                .map(|v| v as i32)
                .filter(|&b| (40..=260).contains(&b))
            {
                bpm = b;
            }
        } else if frame_id == b"TXXX" && frame_size >= 3 {
            let (desc, val) = decode_id3_txxx(payload);
            match desc.trim().to_ascii_uppercase().as_str() {
                "REPLAYGAIN_TRACK_GAIN" => track_gain = parse_replay_gain_db(&val),
                "REPLAYGAIN_ALBUM_GAIN" => album_gain = parse_replay_gain_db(&val),
                "REPLAYGAIN_TRACK_PEAK" => track_peak = val.trim().parse::<f32>().ok(),
                "BPM" | "FBPM" => {
                    if let Some(b) = val
                        .trim()
                        .parse::<f32>()
                        .ok()
                        .map(|v| v as i32)
                        .filter(|&b| (40..=260).contains(&b))
                    {
                        bpm = b;
                    }
                }
                _ => {}
            }
        }
        pos += frame_size;
    }

    AudioTagMetadata {
        replay_gain_db: track_gain.or(album_gain),
        replay_gain_peak: track_peak,
        bpm,
    }
}

fn parse_ogg_vorbis_or_opus(bytes: &[u8]) -> AudioTagMetadata {
    if let Some(pos) = find_subslice(bytes, b"OpusTags") {
        return parse_vorbis_comment_payload(&bytes[pos + b"OpusTags".len()..]);
    }
    if let Some(pos) = find_subslice(bytes, b"\x03vorbis") {
        return parse_vorbis_comment_payload(&bytes[pos + 7..]);
    }
    AudioTagMetadata::default()
}

fn decode_id3_text(payload: &[u8]) -> String {
    if payload.len() < 2 {
        return String::new();
    }
    decode_encoded_str(payload[0], &payload[1..])
        .trim_end_matches('\0')
        .to_string()
}

fn decode_id3_txxx(payload: &[u8]) -> (String, String) {
    if payload.len() < 2 {
        return (String::new(), String::new());
    }
    let enc = payload[0];
    let body = &payload[1..];
    if enc == 1 || enc == 2 {
        let mut i = 0usize;
        let mut split = None;
        while i + 1 < body.len() {
            if body[i] == 0 && body[i + 1] == 0 {
                split = Some(i);
                break;
            }
            i += 2;
        }
        let Some(s) = split else {
            return (String::new(), String::new());
        };
        let desc = decode_encoded_str(enc, &body[..s]);
        let val_start = (s + 2).min(body.len());
        let val = decode_encoded_str(enc, &body[val_start..])
            .trim_end_matches('\0')
            .to_string();
        (desc, val)
    } else {
        let Some(s) = body.iter().position(|&b| b == 0) else {
            return (String::new(), String::new());
        };
        let desc = decode_encoded_str(enc, &body[..s]);
        let val_start = (s + 1).min(body.len());
        let val = decode_encoded_str(enc, &body[val_start..])
            .trim_end_matches('\0')
            .to_string();
        (desc, val)
    }
}

fn decode_encoded_str(enc: u8, bytes: &[u8]) -> String {
    match enc {
        1 | 2 => {
            let is_be = enc == 2 || (bytes.len() >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF);
            let start = if enc == 1 && bytes.len() >= 2 && ((bytes[0] == 0xFF && bytes[1] == 0xFE) || (bytes[0] == 0xFE && bytes[1] == 0xFF)) {
                2
            } else {
                0
            };
            let units: Vec<u16> = bytes[start..]
                .chunks_exact(2)
                .map(|c| {
                    if is_be {
                        u16::from_be_bytes([c[0], c[1]])
                    } else {
                        u16::from_le_bytes([c[0], c[1]])
                    }
                })
                .collect();
            String::from_utf16_lossy(&units)
        }
        3 => String::from_utf8_lossy(bytes).into_owned(),
        _ => bytes.iter().map(|&b| b as char).collect(),
    }
}

fn parse_replay_gain_db(raw: &str) -> Option<f32> {
    let norm = raw.trim().replace(',', ".");
    let mut num = String::new();
    let mut started = false;
    for ch in norm.chars() {
        if !started && (ch == '+' || ch == '-' || ch.is_ascii_digit()) {
            started = true;
            num.push(ch);
        } else if started && (ch.is_ascii_digit() || ch == '.') {
            num.push(ch);
        } else if started {
            break;
        }
    }
    if num.is_empty() || num == "+" || num == "-" {
        return None;
    }
    num.parse::<f32>().ok().map(|v| v.clamp(-15.0, 15.0))
}

fn parse_r128_q78(raw: &str) -> Option<f32> {
    let q78 = raw.trim().parse::<i32>().ok()?;
    Some(((q78 as f32 / 256.0) + 5.0).clamp(-15.0, 15.0))
}

fn decode_synchsafe(bytes: &[u8], off: usize) -> usize {
    (((bytes[off] & 0x7F) as usize) << 21)
        | (((bytes[off + 1] & 0x7F) as usize) << 14)
        | (((bytes[off + 2] & 0x7F) as usize) << 7)
        | ((bytes[off + 3] & 0x7F) as usize)
}

fn read_u32_be(bytes: &[u8], off: usize) -> u32 {
    u32::from_be_bytes([bytes[off], bytes[off + 1], bytes[off + 2], bytes[off + 3]])
}

fn read_u32_le(bytes: &[u8], off: usize) -> u32 {
    u32::from_le_bytes([bytes[off], bytes[off + 1], bytes[off + 2], bytes[off + 3]])
}

fn find_subslice(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_flac_vorbis_comment_replaygain_and_bpm() {
        let comment1 = b"REPLAYGAIN_TRACK_GAIN=-4.25 dB";
        let comment2 = b"BPM=128";
        let mut vc = Vec::new();
        vc.extend_from_slice(&4u32.to_le_bytes());
        vc.extend_from_slice(b"test");
        vc.extend_from_slice(&2u32.to_le_bytes());
        vc.extend_from_slice(&(comment1.len() as u32).to_le_bytes());
        vc.extend_from_slice(comment1);
        vc.extend_from_slice(&(comment2.len() as u32).to_le_bytes());
        vc.extend_from_slice(comment2);

        let len = vc.len();
        let mut flac = Vec::new();
        flac.extend_from_slice(b"fLaC");
        flac.push(0x80 | 4); // last block, type 4 (VORBIS_COMMENT)
        flac.push(((len >> 16) & 0xFF) as u8);
        flac.push(((len >> 8) & 0xFF) as u8);
        flac.push((len & 0xFF) as u8);
        flac.extend_from_slice(&vc);

        let meta = analyze_audio_header_bytes(&flac);
        assert_eq!(meta.replay_gain_db, Some(-4.25));
        assert_eq!(meta.bpm, 128);
    }
}
