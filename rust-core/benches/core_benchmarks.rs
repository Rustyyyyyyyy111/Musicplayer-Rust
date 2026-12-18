use criterion::{black_box, criterion_group, criterion_main, BenchmarkId, Criterion};
use musicplayer_core::audio::eq::{BiquadEqProcessorCore, EqSettings};
use musicplayer_core::library::duplicate::{find_duplicates, DuplicateTrackInput};
use musicplayer_core::audio::resampler::StereoResampler;
use musicplayer_core::library::query::{query_tracks, LibraryQueryRequest, QueryTrackEntry};
use musicplayer_core::lyrics::parse_lrc;
use musicplayer_core::smart_mix::scoring::{plan_smart_mix, SmartMixRequest, SmartMixTrackInput};

fn bench_biquad_eq(c: &mut Criterion) {
    let mut group = c.benchmark_group("audio_dsp_biquad_eq");
    for frames in [1024usize, 4096usize] {
        let mut proc = BiquadEqProcessorCore::new();
        proc.configure(48_000, 2);
        proc.update_settings(EqSettings {
            enabled: true,
            band_gains_db: [4.5, 4.0, 2.5, 0.5, -1.0, 0.0, 1.5, 3.0, 4.0, 3.5],
            preamp_db: 2.0,
            clipping_protection: true,
            loudness_normalization: true,
            track_loudness_gain_db: -2.5,
        });
        let mut pcm = vec![0u8; frames * 4];
        for (i, chunk) in pcm.chunks_exact_mut(2).enumerate() {
            let s = (((i % 64) as i16) - 32) * 512;
            chunk.copy_from_slice(&s.to_le_bytes());
        }
        group.bench_with_input(BenchmarkId::new("stereo_pcm16", frames), &frames, |b, _| {
            b.iter(|| {
                black_box(proc.process_pcm16_le_in_place(black_box(&mut pcm)));
            });
        });
    }
    group.finish();
}

fn bench_resampler(c: &mut Criterion) {
    let mut group = c.benchmark_group("audio_resampler_441_to_48k");
    let mut resampler = StereoResampler::new(44_100, 48_000);
    let input = vec![0.25f32; 4096 * 2];
    let mut out = Vec::with_capacity(4800 * 2);
    group.bench_function("4096_frames", |b| {
        b.iter(|| {
            resampler.process_stereo(black_box(&input), &mut out);
            black_box(out.len());
        });
    });
    group.finish();
}

fn bench_duplicate_detector(c: &mut Criterion) {
    let mut group = c.benchmark_group("library_duplicate_detector");
    for count in [500usize, 2500usize] {
        let tracks: Vec<DuplicateTrackInput> = (0..count)
            .map(|i| DuplicateTrackInput {
                index: i as u32,
                id: format!("t_{i}"),
                title: format!("Bài Hát Tình Yêu Số {}", i % 400),
                artist: format!("Nghệ Sĩ {}", i % 80),
                duration_ms: 210_000 + ((i % 3) as i64 * 400),
                file_size_bytes: 8_000_000 + (i as i64 * 1024),
                file_hash: String::new(),
                format_code: (i % 5) as i32,
                bitrate_kbps: 320,
                sample_rate_hz: 44_100,
                bit_depth: 16,
                is_offline_or_completed: true,
            })
            .collect();
        group.bench_with_input(BenchmarkId::new("find_duplicates", count), &count, |b, _| {
            b.iter(|| black_box(find_duplicates(black_box(&tracks))));
        });
    }
    group.finish();
}

fn bench_smart_mix(c: &mut Criterion) {
    let mut group = c.benchmark_group("smart_mix_scoring");
    let now = 1_750_000_000_000i64;
    for count in [500usize, 2500usize] {
        let tracks: Vec<SmartMixTrackInput> = (0..count)
            .map(|i| SmartMixTrackInput {
                index: i as u32,
                id: format!("t_{i}"),
                title: format!("Bản Ballad Chill Lofi {}", i),
                artist: format!("Nghệ Sĩ {}", i % 60),
                album: "Album".into(),
                genre_code: (i % 12) as i32,
                is_offline: i % 2 == 0,
                play_count: (i % 15) as i32,
                is_favorite: i % 7 == 0,
                last_played_epoch_ms: if i % 3 == 0 { now - 86_400_000 } else { 0 },
                signal_completions: (i % 4) as i32,
                signal_early_skips: if i % 11 == 0 { 5 } else { 0 },
                signal_completion_rate: 0.75,
                has_signal: true,
            })
            .collect();
        let req = SmartMixRequest {
            tracks,
            artist_affinity: vec![("nghệ sĩ 1".into(), 12.0), ("nghệ sĩ 2".into(), 8.0)],
            keyword_affinity: vec![("Ballad".into(), 10.0), ("Lofi".into(), 6.0)],
            time_bucket_genres: vec![(0, 8), (9, 4)],
            hour_of_day: 21,
            refresh_seed: 1,
            allow_online_discovery: false,
            target_size: 18,
            now_epoch_ms: now,
        };
        group.bench_with_input(BenchmarkId::new("plan_smart_mix", count), &count, |b, _| {
            b.iter(|| black_box(plan_smart_mix(black_box(&req))));
        });
    }
    group.finish();
}

fn bench_lrc_and_query(c: &mut Criterion) {
    let mut group = c.benchmark_group("lyrics_and_query");
    let lrc: String = (0..120)
        .map(|i| format!("[0{}:12.34] 사랑해 Line number {i}\n", i % 5))
        .collect();
    group.bench_function("parse_lrc_120_lines", |b| {
        b.iter(|| black_box(parse_lrc(black_box(&lrc))));
    });

    let query_req = LibraryQueryRequest {
        filter_source: -1,
        filter_genre: -1,
        query: "tinh yeu".to_string(),
        tracks: (0..2000)
            .map(|i| QueryTrackEntry {
                index: i,
                source_ordinal: (i % 3) as i32,
                genre_ordinal: (i % 10) as i32,
                search_blob: format!("Bài Hát Tình Yêu Số {i} Nghệ Sĩ {i}"),
            })
            .collect(),
    };
    group.bench_function("vietnamese_query_2000_tracks", |b| {
        b.iter(|| black_box(query_tracks(black_box(&query_req))));
    });
    group.finish();
}

criterion_group!(
    benches,
    bench_biquad_eq,
    bench_resampler,
    bench_duplicate_detector,
    bench_smart_mix,
    bench_lrc_and_query
);
criterion_main!(benches);
