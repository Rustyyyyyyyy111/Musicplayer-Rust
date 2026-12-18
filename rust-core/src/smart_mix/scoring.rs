use std::collections::{HashMap, HashSet};

use crate::error::RustCoreError;
use crate::library::duplicate::{write_str, write_u32, BinReader};
use crate::library::vietnamese_normalize;

const DAY_MS: i64 = 24 * 60 * 60 * 1000;

/// Genre codes matching Kotlin `GenreType.ordinal`:
/// 0=BALLAD, 1=TRU_TINH, 2=BOLERO, 3=EDM, 4=REMIX, 5=HOUSE, 6=POP, 7=ROCK,
/// 8=RAP_HIPHOP, 9=ACOUSTIC, 10=CLASSICAL, 11=JAZZ, 12=OTHER
pub fn genre_display_vi(genre_code: i32) -> &'static str {
    match genre_code {
        0 => "Ballad",
        1 => "Trữ tình",
        2 => "Bolero",
        3 => "EDM",
        4 => "Remix",
        5 => "House",
        6 => "Pop",
        7 => "Rock",
        8 => "Rap / Hip-hop",
        9 => "Acoustic",
        10 => "Classical",
        11 => "Jazz",
        _ => "Other",
    }
}

/// Time-of-day bucket indices:
/// 0=MORNING (5..=11), 1=AFTERNOON (12..=17), 2=EVENING (18..=21), 3=LATE_NIGHT (else)
pub fn time_bucket_from_hour(hour: i32) -> u8 {
    match hour {
        5..=11 => 0,
        12..=17 => 1,
        18..=21 => 2,
        _ => 3,
    }
}

fn time_bucket_favored_genres(bucket: u8) -> &'static [i32] {
    match bucket {
        0 => &[6, 9, 3],      // POP, ACOUSTIC, EDM
        1 => &[9, 6, 3, 11],  // ACOUSTIC, POP, EDM, JAZZ
        2 => &[0, 6, 9, 1],   // BALLAD, POP, ACOUSTIC, TRU_TINH
        _ => &[0, 1, 2, 10],  // BALLAD, TRU_TINH, BOLERO, CLASSICAL
    }
}

fn time_bucket_favored_keywords(bucket: u8) -> &'static [&'static str] {
    match bucket {
        0 => &["v-pop", "acoustic", "chill", "indie"],
        1 => &["lofi", "chill", "remix", "edm", "piano"],
        2 => &["ballad", "acoustic", "v-pop", "cover", "live"],
        _ => &["lofi", "ballad", "chill", "piano", "bolero"],
    }
}

const KEYWORD_SPECS: [(&str, &[&str]); 14] = [
    ("Remix", &["remix", "rmx", "mixset", "dj"]),
    ("Lofi", &["lofi", "lo-fi"]),
    ("Ballad", &["ballad", "buon", "tinh ca"]),
    ("EDM", &["edm", "house", "trance", "techno", "dubstep"]),
    ("V-Pop", &["vpop", "v-pop", "nhac viet", "nhac tre"]),
    ("Acoustic", &["acoustic", "moc", "guitar"]),
    ("Bolero", &["bolero", "tru tinh"]),
    ("Chill", &["chill", "relax", "thu gian"]),
    ("Live", &["live", "session", "concert"]),
    ("Cover", &["cover"]),
    ("Vinahouse", &["vinahouse"]),
    ("Rap", &["rap", "hiphop", "hip-hop"]),
    ("Indie", &["indie"]),
    ("Piano", &["piano", "instrumental", "khong loi"]),
];

#[inline]
fn is_word_char(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'_'
}

fn contains_word_phrase(haystack: &str, phrase: &str) -> bool {
    let h = haystack.as_bytes();
    let p = phrase.as_bytes();
    if p.is_empty() || h.len() < p.len() {
        return false;
    }
    let mut start = 0usize;
    while let Some(rel) = haystack[start..].find(phrase) {
        let pos = start + rel;
        let end = pos + p.len();
        let left_ok = pos == 0 || !is_word_char(h[pos - 1]);
        let right_ok = end == h.len() || !is_word_char(h[end]);
        if left_ok && right_ok {
            return true;
        }
        start = pos + 1;
        if start >= h.len() {
            break;
        }
    }
    false
}

pub fn normalize_artist_key(raw_artist: &str) -> String {
    let trimmed = raw_artist.trim();
    let lower = trimmed.to_lowercase();
    let stripped = if let Some(prefix) = lower.strip_suffix("topic") {
        let p = prefix.trim_end();
        if let Some(before_dash) = p.strip_suffix('-') {
            before_dash.trim()
        } else {
            lower.as_str()
        }
    } else {
        lower.as_str()
    };

    let cleaned = stripped.trim();
    if cleaned.is_empty()
        || cleaned == "unknown"
        || cleaned == "nghệ sĩ không rõ"
        || cleaned == "youtube music"
    {
        String::new()
    } else {
        cleaned.to_string()
    }
}

pub fn extract_keywords(title: &str, album: &str, genre_code: i32) -> Vec<&'static str> {
    let combined = format!("{title} {album} {}", genre_display_vi(genre_code));
    let normalized = vietnamese_normalize(&combined);
    let mut hits: Vec<&'static str> = Vec::with_capacity(6);
    for (label, phrases) in KEYWORD_SPECS {
        if phrases.iter().any(|p| contains_word_phrase(&normalized, p)) {
            hits.push(label);
        }
    }
    let explicit = match genre_code {
        4 => Some("Remix"),
        5 => Some("EDM"),
        0 | 1 => Some("Ballad"),
        3 => Some("EDM"),
        9 => Some("Acoustic"),
        2 => Some("Bolero"),
        8 => Some("Rap"),
        10 => Some("Piano"),
        6 => Some("V-Pop"),
        11 => Some("Chill"),
        _ => None,
    };
    if let Some(lbl) = explicit {
        if !hits.contains(&lbl) {
            hits.push(lbl);
        }
    }
    hits
}

/// Exact UTF-16 `java.lang.String.hashCode()` for deterministic jitter parity with Kotlin.
#[inline]
fn java_string_hashcode(s: &str) -> i32 {
    let mut h: i32 = 0;
    for unit in s.encode_utf16() {
        h = h.wrapping_mul(31).wrapping_add(unit as i32);
    }
    h
}

#[derive(Debug, Clone)]
pub struct SmartMixTrackInput {
    pub index: u32,
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub genre_code: i32,
    pub is_offline: bool,
    pub play_count: i32,
    pub is_favorite: bool,
    pub last_played_epoch_ms: i64,
    pub signal_completions: i32,
    pub signal_early_skips: i32,
    pub signal_completion_rate: f32,
    pub has_signal: bool,
}

#[derive(Debug, Clone)]
pub struct SmartMixRequest {
    pub tracks: Vec<SmartMixTrackInput>,
    pub artist_affinity: Vec<(String, f32)>,
    pub keyword_affinity: Vec<(String, f32)>,
    pub time_bucket_genres: Vec<(i32, i32)>,
    pub hour_of_day: i32,
    pub refresh_seed: i32,
    pub allow_online_discovery: bool,
    pub target_size: i32,
    pub now_epoch_ms: i64,
}

#[derive(Debug, Clone)]
pub struct SmartMixPlanResult {
    pub time_bucket: u8,
    pub desired_total: i32,
    pub target_familiar_count: i32,
    pub target_discovery_count: i32,
    pub favorite_artists: Vec<String>,
    pub top_keywords: Vec<String>,
    pub familiar_selected_indices: Vec<u32>,
    pub discovery_local_indices: Vec<u32>,
    pub ranked_all_local_discovery_indices: Vec<u32>,
    pub ranked_all_familiar_indices: Vec<u32>,
}

fn normalized_signature(title: &str, artist: &str) -> String {
    format!(
        "{}|{}",
        title.trim().to_lowercase(),
        artist.trim().to_lowercase()
    )
}

pub fn plan_smart_mix(req: &SmartMixRequest) -> SmartMixPlanResult {
    let bucket = time_bucket_from_hour(req.hour_of_day);
    let favored_genres = time_bucket_favored_genres(bucket);
    let favored_keywords = time_bucket_favored_keywords(bucket);

    // 1. Deduplicate by normalized signature (preserving first occurrence like Kotlin `distinctBy`)
    let mut seen_sigs = HashSet::<String>::with_capacity(req.tracks.len());
    let mut library: Vec<(&SmartMixTrackInput, String, Vec<&'static str>)> =
        Vec::with_capacity(req.tracks.len());
    for t in &req.tracks {
        let sig = normalized_signature(&t.title, &t.artist);
        if seen_sigs.insert(sig) {
            let artist_key = normalize_artist_key(&t.artist);
            let kws = extract_keywords(&t.title, &t.album, t.genre_code);
            library.push((t, artist_key, kws));
        }
    }

    // 2. Artist affinity map + Top 5 favorite artists
    let mut artist_affinity_map = HashMap::<String, f32>::new();
    let mut artist_scores = HashMap::<String, f32>::new();
    for (k, v) in &req.artist_affinity {
        artist_affinity_map.insert(k.clone(), *v);
        if *v > 0.0 {
            artist_scores.insert(k.clone(), *v);
        }
    }
    for (t, artist_key, _) in &library {
        if !artist_key.is_empty() {
            let boost = (t.play_count as f32 * 1.2) + if t.is_favorite { 4.0 } else { 0.0 };
            if boost > 0.0 {
                *artist_scores.entry(artist_key.clone()).or_insert(0.0) += boost;
            }
        }
    }
    let mut artist_entries: Vec<(String, f32)> = artist_scores.into_iter().collect();
    artist_entries.sort_by(|a, b| b.1.total_cmp(&a.1));
    let favorite_artists_vec: Vec<String> = artist_entries
        .into_iter()
        .take(5)
        .map(|(k, _)| k)
        .collect();
    let favorite_artists_set: HashSet<&str> =
        favorite_artists_vec.iter().map(|s| s.as_str()).collect();

    // 3. Keyword affinity map + Top 3 keywords
    let mut keyword_affinity_map = HashMap::<String, f32>::new();
    let mut kw_scores = HashMap::<String, f32>::new();
    for (k, v) in &req.keyword_affinity {
        keyword_affinity_map.insert(k.clone(), *v);
        if *v > 0.0 {
            kw_scores.insert(k.clone(), *v);
        }
    }
    for (t, _, kws) in &library {
        if t.play_count > 0 || t.is_favorite {
            let weight = 1.0 + (t.play_count as f32 * 0.6) + if t.is_favorite { 2.0 } else { 0.0 };
            for &kw in kws {
                *kw_scores.entry(kw.to_string()).or_insert(0.0) += weight;
            }
        }
    }
    let mut kw_entries: Vec<(String, f32)> = kw_scores.into_iter().collect();
    kw_entries.sort_by(|a, b| b.1.total_cmp(&a.1));
    let mut top_keywords: Vec<String> = kw_entries.into_iter().take(3).map(|(k, _)| k).collect();
    if top_keywords.is_empty() {
        top_keywords = favored_keywords
            .iter()
            .take(3)
            .map(|kw| {
                let mut chars = kw.chars();
                match chars.next() {
                    Some(first) => format!("{}{}", first.to_uppercase(), chars.as_str()),
                    None => String::new(),
                }
            })
            .collect();
    }
    let top_keywords_set: HashSet<&str> = top_keywords.iter().map(|s| s.as_str()).collect();

    // 4. Time-preferred genres (top 2 learned, else bucket defaults)
    let mut time_genre_entries = req.time_bucket_genres.clone();
    time_genre_entries.sort_by(|a, b| b.1.cmp(&a.1));
    let preferred_genres: HashSet<i32> = if time_genre_entries.is_empty() {
        favored_genres.iter().copied().collect()
    } else {
        time_genre_entries
            .into_iter()
            .take(2)
            .map(|(g, _)| g)
            .collect()
    };

    let target_size = req.target_size.max(0);
    let desired_total = if library.len() >= target_size as usize || req.allow_online_discovery {
        target_size
    } else {
        library.len() as i32
    };
    let target_discovery_count = if desired_total >= 4 {
        ((desired_total as f32 * 0.30) as i32).clamp(1, 6)
    } else {
        0
    };
    let target_familiar_count = (desired_total - target_discovery_count).max(0);

    // 5. Score every library track for familiar ranking
    let mut scored_familiar: Vec<(usize, bool, bool, f32)> = Vec::with_capacity(library.len());
    for (lib_idx, (t, artist_key, kws)) in library.iter().enumerate() {
        let is_familiar = t.play_count > 0
            || t.is_favorite
            || t.last_played_epoch_ms > 0
            || t.signal_completions > 0;
        let heavily_skipped = t.has_signal && t.signal_early_skips > t.signal_completions + 1;

        let mut score = 0.0f32;
        score += (t.play_count as f32 * 7.0).min(56.0);
        score += t.signal_completions as f32 * 18.0;
        score -= t.signal_early_skips as f32 * 24.0;
        if t.has_signal && (t.signal_completions + t.signal_early_skips) > 0 {
            score += (t.signal_completion_rate - 0.5) * 30.0;
        }
        if t.is_favorite {
            score += 45.0;
        }

        let age_days = if t.last_played_epoch_ms > 0 {
            ((req.now_epoch_ms - t.last_played_epoch_ms) / DAY_MS).max(0)
        } else {
            999
        };
        if age_days <= 7 {
            score += (18.0 - (age_days as f32 * 2.0)).max(4.0);
        }

        if !artist_key.is_empty() {
            score += artist_affinity_map.get(artist_key).copied().unwrap_or(0.0) * 3.5;
            if favorite_artists_set.contains(artist_key.as_str()) {
                score += 26.0;
            }
        }

        for &kw in kws {
            score += keyword_affinity_map.get(kw).copied().unwrap_or(0.0) * 2.5;
            if top_keywords_set.contains(kw) {
                score += 16.0;
            }
            let kw_lower = kw.to_lowercase();
            if favored_keywords.contains(&kw_lower.as_str()) {
                score += 10.0;
            }
        }

        if preferred_genres.contains(&t.genre_code) {
            score += 22.0;
        }
        if favored_genres.contains(&t.genre_code) {
            score += 12.0;
        }
        if t.is_offline {
            score += 6.0;
        }
        if req.refresh_seed > 0 {
            let h = java_string_hashcode(&t.id);
            let mixed = h.wrapping_mul(31) ^ req.refresh_seed.wrapping_mul(997);
            let jitter = (mixed.wrapping_abs() % 23) as f32;
            score += jitter;
        }

        scored_familiar.push((lib_idx, is_familiar, heavily_skipped, score));
    }

    scored_familiar.sort_by(|a, b| b.3.total_cmp(&a.3));

    // Selection helpers matching AiSmartMixEngine.kt
    let mut selected_ids = HashSet::<&str>::new();
    let mut selected_sigs = HashSet::<String>::new();
    let mut artist_counts = HashMap::<&str, usize>::new();

    let mut familiar_selected: Vec<usize> = Vec::new();
    fn try_add_track<'a>(
        lib_idx: usize,
        library: &'a [(&'a SmartMixTrackInput, String, Vec<&'static str>)],
        target_list: &mut Vec<usize>,
        max_per_artist: usize,
        selected_ids: &mut HashSet<&'a str>,
        selected_sigs: &mut HashSet<String>,
        artist_counts: &mut HashMap<&'a str, usize>,
    ) -> bool {
        let (t, artist_key, _) = &library[lib_idx];
        if !selected_ids.insert(t.id.as_str()) {
            return false;
        }
        let sig = normalized_signature(&t.title, &t.artist);
        if !selected_sigs.insert(sig.clone()) {
            selected_ids.remove(t.id.as_str());
            return false;
        }
        if !artist_key.is_empty() {
            let cur = artist_counts.get(artist_key.as_str()).copied().unwrap_or(0);
            if cur >= max_per_artist {
                selected_ids.remove(t.id.as_str());
                selected_sigs.remove(&sig);
                return false;
            }
            artist_counts.insert(artist_key.as_str(), cur + 1);
        }
        target_list.push(lib_idx);
        true
    }

    // Pass 1: familiar, non-skipped, max 3 per artist
    for &(lib_idx, is_familiar, heavily_skipped, _) in &scored_familiar {
        if familiar_selected.len() >= target_familiar_count as usize {
            break;
        }
        if is_familiar && !heavily_skipped {
            try_add_track(
                lib_idx,
                &library,
                &mut familiar_selected,
                3,
                &mut selected_ids,
                &mut selected_sigs,
                &mut artist_counts,
            );
        }
    }

    // Pass 2: relax per-artist cap for familiar non-skipped
    if familiar_selected.len() < target_familiar_count as usize {
        for &(lib_idx, is_familiar, heavily_skipped, _) in &scored_familiar {
            if familiar_selected.len() >= target_familiar_count as usize {
                break;
            }
            if is_familiar && !heavily_skipped {
                try_add_track(
                    lib_idx,
                    &library,
                    &mut familiar_selected,
                    usize::MAX,
                    &mut selected_ids,
                    &mut selected_sigs,
                    &mut artist_counts,
                );
            }
        }
    }

    // Pass 3: non-skipped remaining
    if familiar_selected.len() < target_familiar_count as usize {
        for &(lib_idx, _, heavily_skipped, _) in &scored_familiar {
            if familiar_selected.len() >= target_familiar_count as usize {
                break;
            }
            if !heavily_skipped {
                try_add_track(
                    lib_idx,
                    &library,
                    &mut familiar_selected,
                    usize::MAX,
                    &mut selected_ids,
                    &mut selected_sigs,
                    &mut artist_counts,
                );
            }
        }
    }

    // 6. Score local fresh discovery candidates
    let mut fresh_candidates: Vec<(usize, f32)> = Vec::new();
    for (lib_idx, (t, artist_key, kws)) in library.iter().enumerate() {
        if selected_ids.contains(t.id.as_str()) {
            continue;
        }
        let heavily_skipped = t.has_signal && t.signal_early_skips > t.signal_completions + 1;
        if (t.play_count == 0 || t.last_played_epoch_ms == 0)
            && !heavily_skipped
            && t.signal_early_skips == 0
        {
            let mut score = 20.0f32;
            if favorite_artists_set.contains(artist_key.as_str()) {
                score += 28.0;
            }
            for &kw in kws {
                if top_keywords_set.contains(kw) {
                    score += 18.0;
                }
                let kw_lower = kw.to_lowercase();
                if favored_keywords.contains(&kw_lower.as_str()) {
                    score += 12.0;
                }
            }
            if preferred_genres.contains(&t.genre_code) {
                score += 20.0;
            }
            if favored_genres.contains(&t.genre_code) {
                score += 14.0;
            }
            if req.refresh_seed > 0 {
                let h = java_string_hashcode(&t.id);
                let mixed = h.wrapping_mul(17) ^ req.refresh_seed.wrapping_mul(7919);
                score += (mixed.wrapping_abs() % 25) as f32;
            }
            fresh_candidates.push((lib_idx, score));
        }
    }
    fresh_candidates.sort_by(|a, b| b.1.total_cmp(&a.1));

    let yt_budget = if req.allow_online_discovery {
        let cap = if (fresh_candidates.len() as i32) < target_discovery_count {
            target_discovery_count
        } else {
            3
        };
        target_discovery_count.min(cap)
    } else {
        0
    };
    let local_fresh_budget = (target_discovery_count - yt_budget).max(0) as usize;

    let mut discovery_selected: Vec<usize> = Vec::new();
    for &(lib_idx, _) in &fresh_candidates {
        if discovery_selected.len() >= local_fresh_budget {
            break;
        }
        try_add_track(
            lib_idx,
            &library,
            &mut discovery_selected,
            2,
            &mut selected_ids,
            &mut selected_sigs,
            &mut artist_counts,
        );
    }

    SmartMixPlanResult {
        time_bucket: bucket,
        desired_total,
        target_familiar_count,
        target_discovery_count,
        favorite_artists: favorite_artists_vec,
        top_keywords,
        familiar_selected_indices: familiar_selected
            .into_iter()
            .map(|i| library[i].0.index)
            .collect(),
        discovery_local_indices: discovery_selected
            .into_iter()
            .map(|i| library[i].0.index)
            .collect(),
        ranked_all_local_discovery_indices: fresh_candidates
            .into_iter()
            .map(|(i, _)| library[i].0.index)
            .collect(),
        ranked_all_familiar_indices: scored_familiar
            .into_iter()
            .map(|(i, _, _, _)| library[i].0.index)
            .collect(),
    }
}

pub fn decode_smart_mix_request(bytes: &[u8]) -> Result<SmartMixRequest, RustCoreError> {
    let mut r = BinReader::new(bytes);
    let hour_of_day = r.read_i32()?;
    let refresh_seed = r.read_i32()?;
    let allow_online_discovery = r.read_u8()? != 0;
    let target_size = r.read_i32()?;
    let now_epoch_ms = r.read_i64()?;

    let artist_aff_count = r.read_u32()? as usize;
    let mut artist_affinity = Vec::with_capacity(artist_aff_count);
    for _ in 0..artist_aff_count {
        artist_affinity.push((r.read_str()?, r.read_f32()?));
    }

    let kw_aff_count = r.read_u32()? as usize;
    let mut keyword_affinity = Vec::with_capacity(kw_aff_count);
    for _ in 0..kw_aff_count {
        keyword_affinity.push((r.read_str()?, r.read_f32()?));
    }

    let tb_genre_count = r.read_u32()? as usize;
    let mut time_bucket_genres = Vec::with_capacity(tb_genre_count);
    for _ in 0..tb_genre_count {
        time_bucket_genres.push((r.read_i32()?, r.read_i32()?));
    }

    let track_count = r.read_u32()? as usize;
    if track_count > 200_000 {
        return Err(RustCoreError::InvalidPayload(format!(
            "Track count too large: {track_count}"
        )));
    }
    let mut tracks = Vec::with_capacity(track_count);
    for _ in 0..track_count {
        let index = r.read_u32()?;
        let id = r.read_str()?;
        let title = r.read_str()?;
        let artist = r.read_str()?;
        let album = r.read_str()?;
        let genre_code = r.read_i32()?;
        let is_offline = r.read_u8()? != 0;
        let play_count = r.read_i32()?;
        let is_favorite = r.read_u8()? != 0;
        let last_played_epoch_ms = r.read_i64()?;
        let has_signal = r.read_u8()? != 0;
        let signal_completions = r.read_i32()?;
        let signal_early_skips = r.read_i32()?;
        let signal_completion_rate = r.read_f32()?;
        tracks.push(SmartMixTrackInput {
            index,
            id,
            title,
            artist,
            album,
            genre_code,
            is_offline,
            play_count,
            is_favorite,
            last_played_epoch_ms,
            signal_completions,
            signal_early_skips,
            signal_completion_rate,
            has_signal,
        });
    }

    Ok(SmartMixRequest {
        tracks,
        artist_affinity,
        keyword_affinity,
        time_bucket_genres,
        hour_of_day,
        refresh_seed,
        allow_online_discovery,
        target_size,
        now_epoch_ms,
    })
}

pub fn encode_smart_mix_response(res: &SmartMixPlanResult) -> Vec<u8> {
    let mut out = Vec::with_capacity(512);
    out.push(res.time_bucket);
    write_u32(&mut out, res.desired_total as u32);
    write_u32(&mut out, res.target_familiar_count as u32);
    write_u32(&mut out, res.target_discovery_count as u32);

    write_u32(&mut out, res.favorite_artists.len() as u32);
    for a in &res.favorite_artists {
        write_str(&mut out, a);
    }

    write_u32(&mut out, res.top_keywords.len() as u32);
    for k in &res.top_keywords {
        write_str(&mut out, k);
    }

    for list in [
        &res.familiar_selected_indices,
        &res.discovery_local_indices,
        &res.ranked_all_local_discovery_indices,
        &res.ranked_all_familiar_indices,
    ] {
        write_u32(&mut out, list.len() as u32);
        for &idx in list {
            write_u32(&mut out, idx);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn word_boundary_keyword_extraction_matches_kotlin_regexes() {
        let kws = extract_keywords("Lofi Chill Đêm Khuya (V-Pop Remix)", "Album", 0);
        assert!(kws.contains(&"Lofi"));
        assert!(kws.contains(&"Chill"));
        assert!(kws.contains(&"V-Pop"));
        assert!(kws.contains(&"Remix"));
        assert!(kws.contains(&"Ballad"));
    }

    #[test]
    fn smart_mix_balances_familiar_and_discovery_and_penalizes_skips() {
        let now = 1_750_000_000_000i64;
        let mut tracks = vec![
            SmartMixTrackInput {
                index: 0,
                id: "t_fav".into(),
                title: "Em Của Ngày Hôm Qua (Ballad)".into(),
                artist: "Sơn Tùng M-TP".into(),
                album: "Personal".into(),
                genre_code: 0,
                is_offline: true,
                play_count: 14,
                is_favorite: true,
                last_played_epoch_ms: now - 3_600_000,
                signal_completions: 12,
                signal_early_skips: 0,
                signal_completion_rate: 1.0,
                has_signal: true,
            },
            SmartMixTrackInput {
                index: 1,
                id: "t_skip".into(),
                title: "Bài Bị Bỏ Qua".into(),
                artist: "Random Artist".into(),
                album: "Personal".into(),
                genre_code: 7,
                is_offline: true,
                play_count: 2,
                is_favorite: false,
                last_played_epoch_ms: now - 7_200_000,
                signal_completions: 0,
                signal_early_skips: 6,
                signal_completion_rate: 0.0,
                has_signal: true,
            },
        ];
        for i in 1..=12 {
            tracks.push(SmartMixTrackInput {
                index: (1 + i) as u32,
                id: format!("fam_{i}"),
                title: format!("Bản Ballad Quen Thuộc {i}"),
                artist: if i % 2 == 0 {
                    "Sơn Tùng M-TP".into()
                } else {
                    "Hoàng Dũng".into()
                },
                album: "Personal".into(),
                genre_code: 0,
                is_offline: true,
                play_count: 5 + i,
                is_favorite: false,
                last_played_epoch_ms: now - (i as i64 * DAY_MS),
                signal_completions: 0,
                signal_early_skips: 0,
                signal_completion_rate: 0.5,
                has_signal: false,
            });
        }
        for i in 1..=8 {
            tracks.push(SmartMixTrackInput {
                index: (13 + i) as u32,
                id: format!("disc_{i}"),
                title: format!("Lofi Chill Đêm Khuya Mới {i}"),
                artist: format!("Nghệ Sĩ Mới {i}"),
                album: "Personal".into(),
                genre_code: 9,
                is_offline: true,
                play_count: 0,
                is_favorite: false,
                last_played_epoch_ms: 0,
                signal_completions: 0,
                signal_early_skips: 0,
                signal_completion_rate: 0.5,
                has_signal: false,
            });
        }

        let plan = plan_smart_mix(&SmartMixRequest {
            tracks,
            artist_affinity: vec![("sơn tùng m-tp".into(), 14.0), ("hoàng dũng".into(), 8.0)],
            keyword_affinity: vec![("Ballad".into(), 10.0), ("Lofi".into(), 6.0)],
            time_bucket_genres: vec![(0, 9), (9, 5)],
            hour_of_day: 23,
            refresh_seed: 0,
            allow_online_discovery: false,
            target_size: 18,
            now_epoch_ms: now,
        });

        assert_eq!(plan.time_bucket, 3);
        assert_eq!(plan.familiar_selected_indices.len(), 13);
        assert_eq!(plan.discovery_local_indices.len(), 5);
        assert!(plan.familiar_selected_indices.contains(&0));
        assert!(!plan.familiar_selected_indices.contains(&1));
    }
}
