use std::fs::File;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use crate::audio::buffering::{SharedStreamBuffer, SpscRingBuffer};
use crate::audio::codecs::symphonia_decoder::DecodePacketResult;
use crate::audio::decoder::{DeckDecoder, ExternalPcmFeed};
use crate::audio::dsp::replay_gain::replay_gain_db_to_linear;
use crate::audio::eq::{BiquadEqProcessorCore, EqSettings};
use crate::audio::resampler::StereoResampler;
use crate::audio::source::DeckMediaSource;

pub const DECK_STATUS_EMPTY: i32 = 0;
pub const DECK_STATUS_LOADING: i32 = 1;
pub const DECK_STATUS_READY: i32 = 2;
pub const DECK_STATUS_NEEDS_EXTERNAL_CODEC: i32 = 3;
pub const DECK_STATUS_EOF: i32 = 4;
pub const DECK_STATUS_ERROR: i32 = 5;

const DECK_RING_SAMPLES: usize = 65_536; // ~341ms @ 48kHz stereo

pub struct DeckSharedState {
    pub pcm_ring: SpscRingBuffer<f32>,
    pub status: AtomicI32,
    pub src_sample_rate_hz: AtomicU32,
    pub output_sample_rate_hz: AtomicU32,
    pub duration_ms: AtomicU64,
    pub decoded_frames: AtomicU64,
    pub played_frames: AtomicU64,
    pub base_seek_ms: AtomicU64,
    pub eof_reached: AtomicBool,
    pub stop_requested: AtomicBool,
    pub seek_request_ms: AtomicI64Flag,
    pub eq_dirty: AtomicBool,
    pub eq_settings: Mutex<EqSettings>,
    pub replay_gain_db: AtomicI32Bits,
    pub replay_gain_enabled: AtomicBool,
    pub stream_buffer: Mutex<Option<SharedStreamBuffer>>,
    pub external_pcm: Mutex<Option<Arc<ExternalPcmFeed>>>,
    pub last_error: Mutex<Option<String>>,
}

pub struct AtomicI64Flag {
    val: std::sync::atomic::AtomicI64,
}

impl AtomicI64Flag {
    pub fn none() -> Self {
        Self {
            val: std::sync::atomic::AtomicI64::new(-1),
        }
    }
    pub fn set(&self, ms: u64) {
        self.val.store(ms as i64, Ordering::Release);
    }
    pub fn take(&self) -> Option<u64> {
        let prev = self.val.swap(-1, Ordering::AcqRel);
        if prev >= 0 {
            Some(prev as u64)
        } else {
            None
        }
    }
}

pub struct AtomicI32Bits {
    bits: AtomicU32,
}

impl AtomicI32Bits {
    pub fn new(v: f32) -> Self {
        Self {
            bits: AtomicU32::new(v.to_bits()),
        }
    }
    pub fn store(&self, v: f32) {
        self.bits.store(v.to_bits(), Ordering::Release);
    }
    pub fn load(&self) -> f32 {
        f32::from_bits(self.bits.load(Ordering::Acquire))
    }
}

impl DeckSharedState {
    pub fn new(output_sample_rate_hz: u32) -> Self {
        Self {
            pcm_ring: SpscRingBuffer::with_capacity_pow2(DECK_RING_SAMPLES),
            status: AtomicI32::new(DECK_STATUS_EMPTY),
            src_sample_rate_hz: AtomicU32::new(output_sample_rate_hz),
            output_sample_rate_hz: AtomicU32::new(output_sample_rate_hz),
            duration_ms: AtomicU64::new(0),
            decoded_frames: AtomicU64::new(0),
            played_frames: AtomicU64::new(0),
            base_seek_ms: AtomicU64::new(0),
            eof_reached: AtomicBool::new(false),
            stop_requested: AtomicBool::new(false),
            seek_request_ms: AtomicI64Flag::none(),
            eq_dirty: AtomicBool::new(false),
            eq_settings: Mutex::new(EqSettings::default()),
            replay_gain_db: AtomicI32Bits::new(0.0),
            replay_gain_enabled: AtomicBool::new(true),
            stream_buffer: Mutex::new(None),
            external_pcm: Mutex::new(None),
            last_error: Mutex::new(None),
        }
    }

    pub fn position_ms(&self) -> u64 {
        let sr = self.output_sample_rate_hz.load(Ordering::Relaxed).max(8_000) as u64;
        let frames = self.played_frames.load(Ordering::Acquire);
        self.base_seek_ms.load(Ordering::Acquire) + (frames.saturating_mul(1000) / sr)
    }

    pub fn buffered_ms(&self) -> u64 {
        let sr = self.output_sample_rate_hz.load(Ordering::Relaxed).max(8_000) as u64;
        let stereo_samples = self.pcm_ring.available_read() as u64;
        let frames = stereo_samples / 2;
        (frames.saturating_mul(1000)) / sr
    }

    pub fn duration_ms(&self) -> u64 {
        self.duration_ms.load(Ordering::Acquire)
    }
}

pub enum DeckOpenInput {
    LocalFile {
        path: String,
        ext_hint: String,
        known_duration_ms: u64,
    },
    Stream {
        ext_hint: String,
        total_bytes: Option<u64>,
        known_duration_ms: u64,
    },
    ExternalPcm {
        sample_rate_hz: u32,
        channels: usize,
        known_duration_ms: u64,
    },
}

pub struct AudioDeck {
    pub shared: Arc<DeckSharedState>,
    worker: Option<JoinHandle<()>>,
}

impl AudioDeck {
    pub fn new(output_sample_rate_hz: u32) -> Self {
        Self {
            shared: Arc::new(DeckSharedState::new(output_sample_rate_hz)),
            worker: None,
        }
    }

    pub fn set_output_sample_rate(&self, hz: u32) {
        self.shared
            .output_sample_rate_hz
            .store(hz.max(8_000), Ordering::Release);
    }

    pub fn update_eq_settings(&self, settings: EqSettings, replay_gain_db: f32) {
        if let Ok(mut guard) = self.shared.eq_settings.lock() {
            *guard = settings;
        }
        self.shared.replay_gain_db.store(replay_gain_db);
        self.shared.eq_dirty.store(true, Ordering::Release);
    }

    pub fn reset(&mut self) {
        self.shared.stop_requested.store(true, Ordering::Release);
        if let Ok(guard) = self.shared.stream_buffer.lock() {
            if let Some(ref buf) = *guard {
                buf.cancel();
            }
        }
        if let Ok(guard) = self.shared.external_pcm.lock() {
            if let Some(ref feed) = *guard {
                feed.close();
            }
        }
        if let Some(handle) = self.worker.take() {
            let _ = handle.join();
        }
        if let Ok(mut guard) = self.shared.stream_buffer.lock() {
            *guard = None;
        }
        if let Ok(mut guard) = self.shared.external_pcm.lock() {
            *guard = None;
        }
        self.shared.pcm_ring.clear();
        self.shared.stop_requested.store(false, Ordering::Release);
        self.shared.eof_reached.store(false, Ordering::Release);
        self.shared.decoded_frames.store(0, Ordering::Release);
        self.shared.played_frames.store(0, Ordering::Release);
        self.shared.base_seek_ms.store(0, Ordering::Release);
        self.shared.duration_ms.store(0, Ordering::Release);
        self.shared.status.store(DECK_STATUS_EMPTY, Ordering::Release);
    }

    pub fn load(&mut self, input: DeckOpenInput) {
        self.reset();
        self.shared.status.store(DECK_STATUS_LOADING, Ordering::Release);

        match &input {
            DeckOpenInput::LocalFile { known_duration_ms, .. } => {
                self.shared.duration_ms.store(*known_duration_ms, Ordering::Release);
            }
            DeckOpenInput::Stream {
                total_bytes,
                known_duration_ms,
                ..
            } => {
                let buf = SharedStreamBuffer::new(*total_bytes);
                if let Ok(mut guard) = self.shared.stream_buffer.lock() {
                    *guard = Some(buf);
                }
                self.shared.duration_ms.store(*known_duration_ms, Ordering::Release);
            }
            DeckOpenInput::ExternalPcm {
                sample_rate_hz,
                channels,
                known_duration_ms,
            } => {
                let feed = Arc::new(ExternalPcmFeed::new(*sample_rate_hz, *channels));
                if let Ok(mut guard) = self.shared.external_pcm.lock() {
                    *guard = Some(feed);
                }
                self.shared.duration_ms.store(*known_duration_ms, Ordering::Release);
            }
        }

        let shared = Arc::clone(&self.shared);
        if let Ok(handle) = thread::Builder::new()
            .name("mp-rust-deck".to_string())
            .spawn(move || deck_decode_loop(shared, input))
        {
            self.worker = Some(handle);
        } else {
            self.shared.status.store(DECK_STATUS_ERROR, Ordering::Release);
        }
    }

    pub fn append_stream_bytes(&self, bytes: &[u8]) -> bool {
        if let Ok(guard) = self.shared.stream_buffer.lock() {
            if let Some(ref buf) = *guard {
                buf.append_bytes(bytes);
                return true;
            }
        }
        false
    }

    pub fn finish_stream(&self) -> bool {
        if let Ok(guard) = self.shared.stream_buffer.lock() {
            if let Some(ref buf) = *guard {
                buf.mark_eof();
                return true;
            }
        }
        false
    }

    pub fn push_external_pcm16(&self, pcm_bytes: &[u8]) -> bool {
        if let Ok(guard) = self.shared.external_pcm.lock() {
            if let Some(ref feed) = *guard {
                feed.push_pcm16_le(pcm_bytes);
                return true;
            }
        }
        false
    }

    pub fn finish_external_pcm(&self) -> bool {
        if let Ok(guard) = self.shared.external_pcm.lock() {
            if let Some(ref feed) = *guard {
                feed.mark_eof();
                return true;
            }
        }
        false
    }

    pub fn configure_external_pcm(&self, sample_rate_hz: u32, channels: usize, base_pos_ms: u64) {
        if let Ok(guard) = self.shared.external_pcm.lock() {
            if let Some(ref feed) = *guard {
                self.shared.pcm_ring.clear();
                self.shared.base_seek_ms.store(base_pos_ms, Ordering::Release);
                self.shared.played_frames.store(0, Ordering::Release);
                self.shared.eof_reached.store(false, Ordering::Release);
                feed.reconfigure(sample_rate_hz, channels);
            }
        }
    }

    pub fn seek_ms(&self, target_ms: u64) {
        self.shared.seek_request_ms.set(target_ms);
    }
}

impl Drop for AudioDeck {
    fn drop(&mut self) {
        self.reset();
    }
}

fn deck_decode_loop(shared: Arc<DeckSharedState>, input: DeckOpenInput) {
    let mut decoder = match input {
        DeckOpenInput::LocalFile { path, ext_hint, .. } => {
            let file = match File::open(&path) {
                Ok(f) => f,
                Err(err) => {
                    if let Ok(mut e) = shared.last_error.lock() {
                        *e = Some(format!("Failed to open file: {err}"));
                    }
                    shared.status.store(DECK_STATUS_ERROR, Ordering::Release);
                    return;
                }
            };
            match DeckDecoder::open_symphonia(Box::new(DeckMediaSource::from_file(file)), &ext_hint)
            {
                Ok(dec) => dec,
                Err(reason) => {
                    if let Ok(mut e) = shared.last_error.lock() {
                        *e = Some(reason);
                    }
                    shared
                        .status
                        .store(DECK_STATUS_NEEDS_EXTERNAL_CODEC, Ordering::Release);
                    return;
                }
            }
        }
        DeckOpenInput::Stream { ext_hint, .. } => {
            let stream_buf = shared
                .stream_buffer
                .lock()
                .ok()
                .and_then(|g| g.clone());
            let Some(buf) = stream_buf else {
                shared.status.store(DECK_STATUS_ERROR, Ordering::Release);
                return;
            };
            match DeckDecoder::open_symphonia(
                Box::new(DeckMediaSource::from_stream(buf)),
                &ext_hint,
            ) {
                Ok(dec) => dec,
                Err(reason) => {
                    if let Ok(mut e) = shared.last_error.lock() {
                        *e = Some(reason);
                    }
                    shared
                        .status
                        .store(DECK_STATUS_NEEDS_EXTERNAL_CODEC, Ordering::Release);
                    return;
                }
            }
        }
        DeckOpenInput::ExternalPcm { .. } => {
            let feed = shared.external_pcm.lock().ok().and_then(|g| g.clone());
            let Some(f) = feed else {
                shared.status.store(DECK_STATUS_ERROR, Ordering::Release);
                return;
            };
            DeckDecoder::from_external(f)
        }
    };

    if let Some(dur) = decoder.duration_ms() {
        if dur > 0 {
            shared.duration_ms.store(dur, Ordering::Release);
        }
    }

    let mut out_sr = shared.output_sample_rate_hz.load(Ordering::Acquire).max(8_000);
    let mut src_sr = decoder.sample_rate_hz();
    shared.src_sample_rate_hz.store(src_sr, Ordering::Release);

    let mut resampler = StereoResampler::new(src_sr, out_sr);
    let mut eq = BiquadEqProcessorCore::new();
    eq.configure(out_sr as i32, 2);
    if let Ok(s) = shared.eq_settings.lock() {
        eq.update_settings(s.clone());
    }

    shared.status.store(DECK_STATUS_READY, Ordering::Release);

    let mut raw_stereo = Vec::with_capacity(8192);
    let mut resampled = Vec::with_capacity(8192);

    while !shared.stop_requested.load(Ordering::Acquire) {
        if let Some(seek_ms) = shared.seek_request_ms.take() {
            match decoder.seek_ms(seek_ms) {
                Ok(actual_ms) => {
                    shared.pcm_ring.clear();
                    resampler.reset();
                    eq.flush();
                    shared.base_seek_ms.store(actual_ms, Ordering::Release);
                    shared.played_frames.store(0, Ordering::Release);
                    shared.eof_reached.store(false, Ordering::Release);
                    shared.status.store(DECK_STATUS_READY, Ordering::Release);
                }
                Err(_) => {
                    // External PCM seeks are handled by Kotlin MediaCodec bridge via configure_external_pcm.
                }
            }
        }

        if shared.eq_dirty.swap(false, Ordering::AcqRel) {
            if let Ok(s) = shared.eq_settings.lock() {
                eq.update_settings(s.clone());
            }
        }

        let current_out_sr = shared.output_sample_rate_hz.load(Ordering::Acquire).max(8_000);
        if current_out_sr != out_sr {
            out_sr = current_out_sr;
            resampler.configure(src_sr, out_sr);
            eq.configure(out_sr as i32, 2);
        }

        // Wait briefly while ring has enough data (~200ms) so decode does not spin
        if shared.pcm_ring.available_write() < 4096 {
            thread::sleep(Duration::from_millis(6));
            continue;
        }

        match decoder.decode_next(&mut raw_stereo) {
            DecodePacketResult::DecodedFrames {
                sample_rate_hz,
                frames,
            } => {
                if frames == 0 || raw_stereo.is_empty() {
                    continue;
                }
                if sample_rate_hz != src_sr {
                    src_sr = sample_rate_hz;
                    shared.src_sample_rate_hz.store(src_sr, Ordering::Release);
                    resampler.configure(src_sr, out_sr);
                }

                resampler.process_stereo(&raw_stereo, &mut resampled);
                if resampled.is_empty() {
                    continue;
                }

                let rg_linear = replay_gain_db_to_linear(
                    shared.replay_gain_db.load(),
                    shared.replay_gain_enabled.load(Ordering::Acquire),
                );
                if (rg_linear - 1.0).abs() > 0.001 {
                    for s in resampled.iter_mut() {
                        *s *= rg_linear;
                    }
                }

                eq.process_f32_stereo_in_place(&mut resampled);

                let mut offset = 0usize;
                while offset < resampled.len() && !shared.stop_requested.load(Ordering::Acquire) {
                    if shared.seek_request_ms.val.load(Ordering::Acquire) >= 0 {
                        break;
                    }
                    let pushed = shared.pcm_ring.push_slice(&resampled[offset..]);
                    offset += pushed;
                    if offset < resampled.len() {
                        thread::sleep(Duration::from_millis(4));
                    }
                }
                shared
                    .decoded_frames
                    .fetch_add((resampled.len() / 2) as u64, Ordering::Relaxed);
            }
            DecodePacketResult::EndOfStream => {
                shared.eof_reached.store(true, Ordering::Release);
                shared.status.store(DECK_STATUS_EOF, Ordering::Release);
                while !shared.stop_requested.load(Ordering::Acquire) {
                    if shared.seek_request_ms.val.load(Ordering::Acquire) >= 0 {
                        break;
                    }
                    thread::sleep(Duration::from_millis(12));
                }
            }
            DecodePacketResult::NeedsExternalFallback(reason) => {
                if let Ok(mut e) = shared.last_error.lock() {
                    *e = Some(reason);
                }
                shared
                    .status
                    .store(DECK_STATUS_NEEDS_EXTERNAL_CODEC, Ordering::Release);
                return;
            }
        }
    }
}
