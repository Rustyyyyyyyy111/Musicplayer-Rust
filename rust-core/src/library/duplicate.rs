use std::collections::{HashMap, HashSet};

use crate::error::RustCoreError;
use crate::library::vietnamese_normalize;

const VERSION_MARKERS: [&str; 14] = [
    "remix",
    "live",
    "acoustic",
    "instrumental",
    "karaoke",
    "demo",
    "cover",
    "vip",
    "edit",
    "mashup",
    "sped up",
    "slowed",
    "reverb",
    "radio",
];

#[derive(Debug, Clone)]
pub struct DuplicateTrackInput {
    pub index: u32,
    pub id: String,
    pub title: String,
    pub artist: String,
    pub duration_ms: i64,
    pub file_size_bytes: i64,
    pub file_hash: String,
    pub format_code: i32,
    pub bitrate_kbps: i32,
    pub sample_rate_hz: i32,
    pub bit_depth: i32,
    pub is_offline_or_completed: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DuplicateGroupResult {
    pub group_id: String,
    pub is_hash_group: bool,
    pub recommended_keep_index: u32,
    pub member_indices: Vec<u32>,
}

/// Format codes mapped identically to Kotlin `AudioFormat` ordinal / contract:
/// 0=MP3, 1=FLAC, 2=WAV, 3=M4A, 4=AAC, 5=ALAC, 6=OGG, 7=OPUS, 8=APE, 9=OTHER
pub fn quality_score(track: &DuplicateTrackInput) -> i32 {
    let format_score = match track.format_code {
        1 => 1000, // FLAC
        5 => 980,  // ALAC
        2 => 950,  // WAV
        8 => 920,  // APE
        3 => 400,  // M4A
        4 => 380,  // AAC
        7 => 360,  // OPUS
        6 => 340,  // OGG
        0 => 300,  // MP3
        _ => 100,  // OTHER
    };
    let bitrate_bonus = track.bitrate_kbps.clamp(0, 2000) / 2;
    let sample_rate_bonus = if track.sample_rate_hz > 48_000 { 80 } else { 0 };
    let bit_depth = if track.bit_depth <= 0 { 16 } else { track.bit_depth };
    let bit_depth_bonus = if bit_depth >= 24 { 100 } else { 0 };
    let offline_bonus = if track.is_offline_or_completed { 20 } else { 0 };
    format_score + bitrate_bonus + sample_rate_bonus + bit_depth_bonus + offline_bonus
}

fn extract_version_safe_signature(norm_title: &str) -> String {
    let mut markers: Vec<&str> = VERSION_MARKERS
        .iter()
        .copied()
        .filter(|m| norm_title.contains(*m))
        .collect();
    markers.sort_unstable();
    format!("{norm_title}|{}", markers.join(","))
}

pub fn find_duplicates(tracks: &[DuplicateTrackInput]) -> Vec<DuplicateGroupResult> {
    if tracks.len() < 2 {
        return Vec::new();
    }

    let scores: Vec<i32> = tracks.iter().map(quality_score).collect();
    let mut groups = Vec::new();
    let mut assigned = HashSet::<usize>::new();

    // 1. Exact SHA-256 hash duplicates (preserve insertion order of hash buckets via Vec)
    let mut hash_order: Vec<String> = Vec::new();
    let mut by_hash: HashMap<String, Vec<usize>> = HashMap::new();
    for (pos, t) in tracks.iter().enumerate() {
        if !t.file_hash.trim().is_empty() {
            if !by_hash.contains_key(&t.file_hash) {
                hash_order.push(t.file_hash.clone());
            }
            by_hash.entry(t.file_hash.clone()).or_default().push(pos);
        }
    }

    for hash in hash_order {
        if let Some(matches) = by_hash.get(&hash) {
            if matches.len() > 1 {
                let mut sorted = matches.clone();
                // Stable descending sort by qualityScore, matching Kotlin `sortedByDescending`
                sorted.sort_by(|&a, &b| scores[b].cmp(&scores[a]));
                let best_pos = sorted[0];
                for &m in &sorted {
                    assigned.insert(m);
                }
                groups.push(DuplicateGroupResult {
                    group_id: format!("hash_{hash}"),
                    is_hash_group: true,
                    recommended_keep_index: tracks[best_pos].index,
                    member_indices: sorted.into_iter().map(|p| tracks[p].index).collect(),
                });
            }
        }
    }

    // 2. Duration + Title + Version-marker-safe clustering for remaining tracks
    let mut sig_order: Vec<String> = Vec::new();
    let mut by_sig: HashMap<String, Vec<(usize, String)>> = HashMap::new();
    for (pos, t) in tracks.iter().enumerate() {
        if assigned.contains(&pos) {
            continue;
        }
        let norm_title = vietnamese_normalize(&t.title);
        let sig = extract_version_safe_signature(&norm_title);
        if sig.trim().is_empty() {
            continue;
        }
        let norm_artist = vietnamese_normalize(&t.artist);
        if !by_sig.contains_key(&sig) {
            sig_order.push(sig.clone());
        }
        by_sig.entry(sig).or_default().push((pos, norm_artist));
    }

    for sig in sig_order {
        let Some(candidates) = by_sig.get(&sig) else {
            continue;
        };
        if candidates.len() < 2 {
            continue;
        }
        let mut clusters: Vec<Vec<(usize, &str)>> = Vec::new();
        for (pos, norm_artist) in candidates {
            let cand = &tracks[*pos];
            let matched_cluster = clusters.iter_mut().find(|cluster| {
                let (ref_pos, ref_artist) = cluster[0];
                let ref_track = &tracks[ref_pos];
                let duration_match = (ref_track.duration_ms - cand.duration_ms).abs() <= 2000;
                let same_artist = ref_artist == norm_artist.as_str();
                let same_size = ref_track.file_size_bytes > 0
                    && cand.file_size_bytes > 0
                    && (ref_track.file_size_bytes - cand.file_size_bytes).abs() <= 4096;
                (duration_match && same_artist) || same_size
            });
            if let Some(cluster) = matched_cluster {
                cluster.push((*pos, norm_artist.as_str()));
            } else {
                clusters.push(vec![(*pos, norm_artist.as_str())]);
            }
        }

        let mut cluster_idx = 0usize;
        for cluster in clusters {
            if cluster.len() <= 1 {
                continue;
            }
            let mut sorted: Vec<usize> = cluster.into_iter().map(|(p, _)| p).collect();
            sorted.sort_by(|&a, &b| scores[b].cmp(&scores[a]));
            let best_pos = sorted[0];
            groups.push(DuplicateGroupResult {
                group_id: format!("meta_{sig}_{cluster_idx}"),
                is_hash_group: false,
                recommended_keep_index: tracks[best_pos].index,
                member_indices: sorted.into_iter().map(|p| tracks[p].index).collect(),
            });
            cluster_idx += 1;
        }
    }

    groups
}

// Compact binary wire format for JNI (avoids JSON overhead and per-object JNI calls).
// Request:
//   u32 count
//   For each track:
//     u32 index
//     str id, str title, str artist, str file_hash
//     i64 duration_ms, i64 file_size_bytes
//     i32 format_code, i32 bitrate_kbps, i32 sample_rate_hz, i32 bit_depth
//     u8 is_offline_or_completed (0 or 1)
// Response:
//   u32 group_count
//   For each group:
//     u8 is_hash_group (0 or 1)
//     str group_id
//     u32 recommended_keep_index
//     u32 member_count
//     [u32; member_count] member_indices
pub fn decode_duplicate_request(bytes: &[u8]) -> Result<Vec<DuplicateTrackInput>, RustCoreError> {
    let mut r = BinReader::new(bytes);
    let count = r.read_u32()? as usize;
    if count > 200_000 {
        return Err(RustCoreError::InvalidPayload(format!(
            "Track count too large: {count}"
        )));
    }
    let mut out = Vec::with_capacity(count);
    for _ in 0..count {
        let index = r.read_u32()?;
        let id = r.read_str()?;
        let title = r.read_str()?;
        let artist = r.read_str()?;
        let file_hash = r.read_str()?;
        let duration_ms = r.read_i64()?;
        let file_size_bytes = r.read_i64()?;
        let format_code = r.read_i32()?;
        let bitrate_kbps = r.read_i32()?;
        let sample_rate_hz = r.read_i32()?;
        let bit_depth = r.read_i32()?;
        let is_offline_or_completed = r.read_u8()? != 0;
        out.push(DuplicateTrackInput {
            index,
            id,
            title,
            artist,
            duration_ms,
            file_size_bytes,
            file_hash,
            format_code,
            bitrate_kbps,
            sample_rate_hz,
            bit_depth,
            is_offline_or_completed,
        });
    }
    Ok(out)
}

pub fn encode_duplicate_response(groups: &[DuplicateGroupResult]) -> Vec<u8> {
    let mut out = Vec::with_capacity(groups.len() * 64 + 4);
    write_u32(&mut out, groups.len() as u32);
    for g in groups {
        out.push(if g.is_hash_group { 1 } else { 0 });
        write_str(&mut out, &g.group_id);
        write_u32(&mut out, g.recommended_keep_index);
        write_u32(&mut out, g.member_indices.len() as u32);
        for &idx in &g.member_indices {
            write_u32(&mut out, idx);
        }
    }
    out
}

pub(crate) struct BinReader<'a> {
    bytes: &'a [u8],
    pos: usize,
}

impl<'a> BinReader<'a> {
    pub fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, pos: 0 }
    }

    pub fn read_u8(&mut self) -> Result<u8, RustCoreError> {
        if self.pos >= self.bytes.len() {
            return Err(RustCoreError::InvalidPayload("Unexpected EOF (u8)".into()));
        }
        let v = self.bytes[self.pos];
        self.pos += 1;
        Ok(v)
    }

    pub fn read_u32(&mut self) -> Result<u32, RustCoreError> {
        if self.pos + 4 > self.bytes.len() {
            return Err(RustCoreError::InvalidPayload("Unexpected EOF (u32)".into()));
        }
        let v = u32::from_le_bytes(self.bytes[self.pos..self.pos + 4].try_into().unwrap());
        self.pos += 4;
        Ok(v)
    }

    pub fn read_i32(&mut self) -> Result<i32, RustCoreError> {
        Ok(self.read_u32()? as i32)
    }

    pub fn read_i64(&mut self) -> Result<i64, RustCoreError> {
        if self.pos + 8 > self.bytes.len() {
            return Err(RustCoreError::InvalidPayload("Unexpected EOF (i64)".into()));
        }
        let v = i64::from_le_bytes(self.bytes[self.pos..self.pos + 8].try_into().unwrap());
        self.pos += 8;
        Ok(v)
    }

    pub fn read_f32(&mut self) -> Result<f32, RustCoreError> {
        Ok(f32::from_bits(self.read_u32()?))
    }

    pub fn read_str(&mut self) -> Result<String, RustCoreError> {
        let len = self.read_u32()? as usize;
        if self.pos + len > self.bytes.len() {
            return Err(RustCoreError::InvalidPayload("Unexpected EOF (str)".into()));
        }
        let slice = &self.bytes[self.pos..self.pos + len];
        self.pos += len;
        String::from_utf8(slice.to_vec())
            .map_err(|e| RustCoreError::InvalidPayload(format!("Invalid UTF-8: {e}")))
    }
}

pub(crate) fn write_u32(buf: &mut Vec<u8>, v: u32) {
    buf.extend_from_slice(&v.to_le_bytes());
}

pub(crate) fn write_str(buf: &mut Vec<u8>, s: &str) {
    let b = s.as_bytes();
    write_u32(buf, b.len() as u32);
    buf.extend_from_slice(b);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk_track(index: u32, id: &str, title: &str, artist: &str, format_code: i32) -> DuplicateTrackInput {
        DuplicateTrackInput {
            index,
            id: id.into(),
            title: title.into(),
            artist: artist.into(),
            duration_ms: 301_000,
            file_size_bytes: 12_000_000,
            file_hash: String::new(),
            format_code,
            bitrate_kbps: 320,
            sample_rate_hz: 44100,
            bit_depth: 16,
            is_offline_or_completed: false,
        }
    }

    #[test]
    fn separates_remixes_and_recommends_flac_over_mp3() {
        let mp3 = mk_track(0, "t_mp3", "Chúng Ta Của Hiện Tại", "Sơn Tùng M-TP", 0);
        let mut flac = mk_track(1, "t_flac", "Chúng Ta Của Hiện Tại", "Sơn Tùng M-TP", 1);
        flac.bitrate_kbps = 1411;
        flac.bit_depth = 24;
        flac.file_size_bytes = 42_000_000;
        let remix = mk_track(
            2,
            "t_remix",
            "Chúng Ta Của Hiện Tại (Vinahouse Remix)",
            "Sơn Tùng M-TP",
            0,
        );

        let groups = find_duplicates(&[mp3, flac, remix]);
        assert_eq!(groups.len(), 1);
        assert_eq!(groups[0].recommended_keep_index, 1);
        assert_eq!(groups[0].member_indices, vec![1, 0]);
    }
}
