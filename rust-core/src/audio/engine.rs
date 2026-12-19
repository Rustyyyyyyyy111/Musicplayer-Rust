use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use crate::audio::deck::{
    AudioDeck, DeckOpenInput, DECK_STATUS_EMPTY, DECK_STATUS_ERROR, DECK_STATUS_LOADING,
    DECK_STATUS_NEEDS_EXTERNAL_CODEC, DECK_STATUS_EOF,
};
use crate::audio::eq::EqSettings;
use crate::audio::mixer::{DualDeckMixer, MixerAdvanceEvent};
use crate::audio::output::{AudioCallbackShared, NativeAudioOutput, OUTPUT_BACKEND_NONE};
use crate::audio::session::{
    EngineTelemetrySnapshot, ENGINE_STATE_BUFFERING, ENGINE_STATE_ENDED, ENGINE_STATE_ERROR,
    ENGINE_STATE_IDLE, ENGINE_STATE_NEEDS_EXTERNAL_CODEC, ENGINE_STATE_PAUSED, ENGINE_STATE_PLAYING,
    ENGINE_STATE_READY,
};

struct EngineCoreState {
    decks: [AudioDeck; 2],
    active_slot: usize,
    mixer: DualDeckMixer,
    output: Option<NativeAudioOutput>,
    backend_kind: i32,
    sample_rate_hz: u32,
    is_playing: bool,
    track_ended: bool,
    gapless_switch_count: i64,
    lifecycle_seq: u64,
    eq_settings: EqSettings,
    replay_gain_db: [f32; 2],
}

pub struct RustAudioEngine {
    state: Arc<Mutex<EngineCoreState>>,
    cb_shared: Arc<AudioCallbackShared>,
    stop_pump: Arc<AtomicBool>,
    pump_thread: Mutex<Option<JoinHandle<()>>>,
}

impl RustAudioEngine {
    pub fn new(preferred_sample_rate_hz: u32) -> Arc<Self> {
        let cb_shared = Arc::new(AudioCallbackShared::new());
        let output = NativeAudioOutput::open(preferred_sample_rate_hz, Arc::clone(&cb_shared));
        let (backend_kind, actual_sr) = match &output {
            Some(o) => (o.backend_kind(), o.sample_rate_hz()),
            None => (OUTPUT_BACKEND_NONE, preferred_sample_rate_hz.max(8_000)),
        };

        let core = Arc::new(Mutex::new(EngineCoreState {
            decks: [AudioDeck::new(actual_sr), AudioDeck::new(actual_sr)],
            active_slot: 0,
            mixer: DualDeckMixer::new(actual_sr),
            output,
            backend_kind,
            sample_rate_hz: actual_sr,
            is_playing: false,
            track_ended: false,
            gapless_switch_count: 0,
            lifecycle_seq: 0,
            eq_settings: EqSettings::default(),
            replay_gain_db: [0.0, 0.0],
        }));

        let stop_pump = Arc::new(AtomicBool::new(false));
        let pump_core = Arc::clone(&core);
        let pump_cb = Arc::clone(&cb_shared);
        let pump_stop = Arc::clone(&stop_pump);

        let pump = thread::Builder::new()
            .name("mp-rust-mixer".to_string())
            .spawn(move || mixer_pump_loop(pump_core, pump_cb, pump_stop))
            .ok();

        Arc::new(Self {
            state: core,
            cb_shared,
            stop_pump,
            pump_thread: Mutex::new(pump),
        })
    }

    fn load_slot_input(&self, slot: usize, input: DeckOpenInput, make_active: bool, arm_crossfade: bool) -> bool {
        let idx = slot.min(1);
        let (expected_seq, old_worker) = {
            let Ok(mut s) = self.state.lock() else {
                return false;
            };
            s.lifecycle_seq = s.lifecycle_seq.wrapping_add(1);
            let seq = s.lifecycle_seq;
            if make_active {
                s.active_slot = idx;
                s.track_ended = false;
                s.mixer.crossfade.cancel_fade();
                self.cb_shared.ring.clear();
            }
            let w = s.decks[idx].cancel_and_take_worker();
            (seq, w)
        };

        // Join old worker OUTSIDE `self.state` mutex to prevent UI/mixer deadlocks.
        if let Some(handle) = old_worker {
            let _ = handle.join();
        }

        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        if s.lifecycle_seq != expected_seq {
            // A newer load/stop superseded this request while joining.
            return false;
        }
        let eq = s.eq_settings.clone();
        let rg = s.replay_gain_db[idx];
        s.decks[idx].update_eq_settings(eq, rg);
        s.decks[idx].start_load(input);
        if arm_crossfade {
            s.mixer.arm_auto_crossfade(true);
        }
        true
    }

    pub fn load_local_file(
        &self,
        slot: usize,
        path: String,
        ext_hint: String,
        known_duration_ms: u64,
        make_active: bool,
    ) -> bool {
        self.load_slot_input(
            slot,
            DeckOpenInput::LocalFile {
                path,
                ext_hint,
                known_duration_ms,
            },
            make_active,
            true,
        )
    }

    pub fn load_stream(
        &self,
        slot: usize,
        ext_hint: String,
        total_bytes: Option<u64>,
        known_duration_ms: u64,
        make_active: bool,
    ) -> bool {
        self.load_slot_input(
            slot,
            DeckOpenInput::Stream {
                ext_hint,
                total_bytes,
                known_duration_ms,
            },
            make_active,
            true,
        )
    }

    pub fn load_external_pcm(
        &self,
        slot: usize,
        sample_rate_hz: u32,
        channels: usize,
        known_duration_ms: u64,
        make_active: bool,
    ) -> bool {
        self.load_slot_input(
            slot,
            DeckOpenInput::ExternalPcm {
                sample_rate_hz,
                channels,
                known_duration_ms,
            },
            make_active,
            false,
        )
    }

    pub fn append_stream_bytes(&self, slot: usize, bytes: &[u8]) -> bool {
        // Clone the SharedStreamBuffer Arc under lock and release mutex before waiting on backpressure.
        let stream_buf = {
            let Ok(s) = self.state.lock() else {
                return false;
            };
            s.decks[slot.min(1)]
                .shared
                .stream_buffer
                .lock()
                .ok()
                .and_then(|g| g.clone())
        };
        match stream_buf {
            Some(buf) => buf.append_bytes(bytes),
            None => false,
        }
    }

    pub fn finish_stream(&self, slot: usize) -> bool {
        let Ok(s) = self.state.lock() else {
            return false;
        };
        s.decks[slot.min(1)].finish_stream()
    }

    pub fn push_external_pcm16(&self, slot: usize, pcm_bytes: &[u8]) -> bool {
        let feed = {
            let Ok(s) = self.state.lock() else {
                return false;
            };
            s.decks[slot.min(1)]
                .shared
                .external_pcm
                .lock()
                .ok()
                .and_then(|g| g.clone())
        };
        match feed {
            Some(f) => f.push_pcm16_le(pcm_bytes),
            None => false,
        }
    }

    pub fn finish_external_pcm(&self, slot: usize) -> bool {
        let Ok(s) = self.state.lock() else {
            return false;
        };
        s.decks[slot.min(1)].finish_external_pcm()
    }

    pub fn configure_external_pcm(
        &self,
        slot: usize,
        sample_rate_hz: u32,
        channels: usize,
        base_pos_ms: u64,
    ) -> bool {
        let Ok(s) = self.state.lock() else {
            return false;
        };
        s.decks[slot.min(1)].configure_external_pcm(sample_rate_hz, channels, base_pos_ms);
        true
    }

    pub fn play(&self) -> bool {
        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        s.is_playing = true;
        s.track_ended = false;
        self.cb_shared.active.store(true, Ordering::Release);
        if let Some(ref out) = s.output {
            out.start();
        }
        true
    }

    pub fn pause(&self) -> bool {
        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        s.is_playing = false;
        self.cb_shared.active.store(false, Ordering::Release);
        if let Some(ref out) = s.output {
            out.stop();
        }
        true
    }

    pub fn stop_all(&self) -> bool {
        let (expected_seq, w0, w1) = {
            let Ok(mut s) = self.state.lock() else {
                return false;
            };
            s.lifecycle_seq = s.lifecycle_seq.wrapping_add(1);
            let seq = s.lifecycle_seq;
            s.is_playing = false;
            s.track_ended = false;
            s.mixer.crossfade.cancel_fade();
            self.cb_shared.active.store(false, Ordering::Release);
            if let Some(ref out) = s.output {
                out.stop();
            }
            self.cb_shared.ring.clear();
            let w0 = s.decks[0].cancel_and_take_worker();
            let w1 = s.decks[1].cancel_and_take_worker();
            (seq, w0, w1)
        };

        if let Some(h) = w0 {
            let _ = h.join();
        }
        if let Some(h) = w1 {
            let _ = h.join();
        }

        if let Ok(mut s) = self.state.lock() {
            if s.lifecycle_seq == expected_seq {
                s.decks[0].finish_reset();
                s.decks[1].finish_reset();
            }
        }
        true
    }

    pub fn seek_ms(&self, position_ms: u64) -> bool {
        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        let active = s.active_slot;
        s.track_ended = false;
        self.cb_shared.ring.clear();
        s.decks[active].seek_ms(position_ms);
        true
    }

    pub fn set_volume(&self, volume: f32) -> bool {
        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        s.mixer.master_volume.set_target(volume);
        true
    }

    pub fn set_crossfade_sec(&self, sec: u32) -> bool {
        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        s.mixer.crossfade.set_duration_sec(sec);
        true
    }

    pub fn trigger_manual_crossfade(&self, target_slot: usize) -> bool {
        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        let target = target_slot.min(1);
        if target == s.active_slot {
            return false;
        }
        let sr = s.sample_rate_hz;
        s.mixer.crossfade.start_fade(sr);
        s.mixer.arm_auto_crossfade(false);
        true
    }

    pub fn switch_active_slot(&self, target_slot: usize) -> bool {
        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        let target = target_slot.min(1);
        if s.active_slot != target {
            s.active_slot = target;
            s.mixer.crossfade.cancel_fade();
            self.cb_shared.ring.clear();
            s.track_ended = false;
            s.mixer.arm_auto_crossfade(true);
        }
        true
    }

    pub fn clear_slot(&self, slot: usize) -> bool {
        let idx = slot.min(1);
        let (expected_seq, old_worker) = {
            let Ok(mut s) = self.state.lock() else {
                return false;
            };
            s.lifecycle_seq = s.lifecycle_seq.wrapping_add(1);
            (s.lifecycle_seq, s.decks[idx].cancel_and_take_worker())
        };
        if let Some(h) = old_worker {
            let _ = h.join();
        }
        if let Ok(mut s) = self.state.lock() {
            if s.lifecycle_seq == expected_seq {
                s.decks[idx].finish_reset();
            }
        }
        true
    }

    pub fn update_eq_settings(
        &self,
        settings: EqSettings,
        replay_gain_db_slot0: f32,
        replay_gain_db_slot1: f32,
    ) -> bool {
        let Ok(mut s) = self.state.lock() else {
            return false;
        };
        s.eq_settings = settings.clone();
        s.replay_gain_db = [replay_gain_db_slot0, replay_gain_db_slot1];
        s.decks[0].update_eq_settings(settings.clone(), replay_gain_db_slot0);
        s.decks[1].update_eq_settings(settings, replay_gain_db_slot1);
        true
    }

    pub fn poll_snapshot(&self) -> EngineTelemetrySnapshot {
        let Ok(mut s) = self.state.lock() else {
            return EngineTelemetrySnapshot::default();
        };
        let active = s.active_slot;
        let (
            deck_status,
            deck_ring_empty,
            position_ms,
            duration_ms,
            buffered_ms,
            seek_supported,
            last_error_code,
            seek_seq_applied,
        ) = {
            let deck = &s.decks[active].shared;
            (
                deck.status.load(Ordering::Acquire),
                deck.pcm_ring.available_read() == 0,
                deck.position_ms() as i64,
                deck.duration_ms() as i64,
                deck.buffered_ms() as i64,
                if deck.seek_supported.load(Ordering::Acquire) { 1 } else { 0 },
                deck.last_error_code.load(Ordering::Acquire) as i64,
                deck.seek_seq_applied.load(Ordering::Acquire) as i64,
            )
        };
        let engine_state = match deck_status {
            DECK_STATUS_EMPTY => ENGINE_STATE_IDLE,
            DECK_STATUS_LOADING => ENGINE_STATE_BUFFERING,
            DECK_STATUS_NEEDS_EXTERNAL_CODEC => ENGINE_STATE_NEEDS_EXTERNAL_CODEC,
            DECK_STATUS_ERROR => ENGINE_STATE_ERROR,
            _ if s.track_ended => ENGINE_STATE_ENDED,
            _ if s.is_playing => {
                if deck_ring_empty
                    && deck_status != DECK_STATUS_EOF
                    && self.cb_shared.ring.available_read() == 0
                {
                    ENGINE_STATE_BUFFERING
                } else {
                    ENGINE_STATE_PLAYING
                }
            }
            _ => ENGINE_STATE_PAUSED.max(ENGINE_STATE_READY),
        };

        let gapless_advanced = s.gapless_switch_count;
        s.gapless_switch_count = 0;

        EngineTelemetrySnapshot {
            engine_state,
            backend_kind: s.backend_kind as i64,
            active_slot: active as i64,
            is_crossfading: if s.mixer.crossfade.is_fading() { 1 } else { 0 },
            position_ms,
            duration_ms,
            buffered_ms,
            underruns: self.cb_shared.underruns.load(Ordering::Relaxed) as i64,
            sample_rate_hz: s.sample_rate_hz as i64,
            gapless_advanced,
            seek_supported,
            last_error_code,
            seek_seq_applied,
        }
    }

    pub fn shutdown(&self) {
        self.stop_pump.store(true, Ordering::Release);
        self.cb_shared.active.store(false, Ordering::Release);
        let (w0, w1, old_out) = match self.state.lock() {
            Ok(mut s) => {
                s.lifecycle_seq = s.lifecycle_seq.wrapping_add(1);
                s.is_playing = false;
                if let Some(ref out) = s.output {
                    out.stop();
                }
                let out = s.output.take();
                let w0 = s.decks[0].cancel_and_take_worker();
                let w1 = s.decks[1].cancel_and_take_worker();
                (w0, w1, out)
            }
            Err(_) => (None, None, None),
        };

        drop(old_out);
        if let Some(h) = w0 {
            let _ = h.join();
        }
        if let Some(h) = w1 {
            let _ = h.join();
        }
        if let Ok(mut guard) = self.pump_thread.lock() {
            if let Some(handle) = guard.take() {
                let _ = handle.join();
            }
        }
        if let Ok(mut s) = self.state.lock() {
            s.decks[0].finish_reset();
            s.decks[1].finish_reset();
        }
    }
}

impl Drop for RustAudioEngine {
    fn drop(&mut self) {
        self.shutdown();
    }
}

fn mixer_pump_loop(
    core: Arc<Mutex<EngineCoreState>>,
    cb_shared: Arc<AudioCallbackShared>,
    stop: Arc<AtomicBool>,
) {
    let mut pcm_block = vec![0i16; 1024 * 2];

    while !stop.load(Ordering::Acquire) {
        let mut sleep_ms = 6u64;
        let mut detached_worker: Option<(usize, JoinHandle<()>)> = None;

        if let Ok(mut s) = core.lock() {
            if let Some(ref out) = s.output {
                if out.take_reopen_needed() {
                    let was_playing = s.is_playing;
                    let req_sr = s.sample_rate_hz;
                    s.output = None;
                    if let Some(reopened) = NativeAudioOutput::open(req_sr, Arc::clone(&cb_shared)) {
                        s.backend_kind = reopened.backend_kind();
                        let new_sr = reopened.sample_rate_hz();
                        s.sample_rate_hz = new_sr;
                        s.decks[0].set_output_sample_rate(new_sr);
                        s.decks[1].set_output_sample_rate(new_sr);
                        s.mixer.set_sample_rate(new_sr);
                        if was_playing {
                            reopened.start();
                        }
                        s.output = Some(reopened);
                    }
                }
            }

            if s.is_playing && !s.track_ended && cb_shared.ring.available_write() >= pcm_block.len() {
                let active_idx = s.active_slot;
                let secondary_idx = 1 - active_idx;
                let sr = s.sample_rate_hz;
                let active_shared = Arc::clone(&s.decks[active_idx].shared);
                let secondary_shared = Arc::clone(&s.decks[secondary_idx].shared);

                let (frames, ev) = s.mixer.mix_block(
                    &active_shared,
                    Some(&secondary_shared),
                    sr,
                    1024,
                    &mut pcm_block,
                );
                if frames > 0 {
                    cb_shared.ring.push_slice(&pcm_block[..frames * 2]);
                    sleep_ms = 2;
                }

                match ev {
                    MixerAdvanceEvent::CrossfadeCompleted | MixerAdvanceEvent::GaplessSwitched => {
                        s.active_slot = secondary_idx;
                        detached_worker = s.decks[active_idx]
                            .cancel_and_take_worker()
                            .map(|h| (active_idx, h));
                        if detached_worker.is_none() {
                            s.decks[active_idx].finish_reset();
                        }
                        s.mixer.arm_auto_crossfade(true);
                        s.gapless_switch_count += 1;
                    }
                    MixerAdvanceEvent::TrackEnded => {
                        s.track_ended = true;
                        s.is_playing = false;
                        cb_shared.active.store(false, Ordering::Release);
                    }
                    MixerAdvanceEvent::AutoCrossfadeTriggered | MixerAdvanceEvent::None => {}
                }
            }
        }

        // Join finished crossfade outgoing worker OUTSIDE core lock.
        if let Some((slot_idx, handle)) = detached_worker {
            let _ = handle.join();
            if let Ok(mut s) = core.lock() {
                if s.active_slot != slot_idx {
                    s.decks[slot_idx].finish_reset();
                }
            }
        }

        thread::sleep(Duration::from_millis(sleep_ms));
    }
}

// Thread-safe engine handle registry
static NEXT_ENGINE_ID: AtomicI64 = AtomicI64::new(1);
static ENGINE_REGISTRY: OnceLock<Mutex<HashMap<i64, Arc<RustAudioEngine>>>> = OnceLock::new();

fn engine_registry() -> &'static Mutex<HashMap<i64, Arc<RustAudioEngine>>> {
    ENGINE_REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

pub fn create_audio_engine(preferred_sample_rate_hz: i32) -> i64 {
    let handle = NEXT_ENGINE_ID.fetch_add(1, Ordering::Relaxed);
    let sr = preferred_sample_rate_hz.max(8_000) as u32;
    let engine = RustAudioEngine::new(sr);
    if let Ok(mut map) = engine_registry().lock() {
        map.insert(handle, engine);
    }
    handle
}

pub fn get_audio_engine(handle: i64) -> Option<Arc<RustAudioEngine>> {
    engine_registry().lock().ok()?.get(&handle).cloned()
}

pub fn destroy_audio_engine(handle: i64) -> bool {
    let removed = engine_registry()
        .lock()
        .ok()
        .and_then(|mut map| map.remove(&handle));
    if let Some(eng) = removed {
        eng.shutdown();
        true
    } else {
        false
    }
}

pub fn active_engine_count() -> usize {
    engine_registry().lock().map(|m| m.len()).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn engine_lifecycle_creates_polls_and_destroys_cleanly() {
        let handle = create_audio_engine(48_000);
        assert!(handle > 0);
        let engine = get_audio_engine(handle).unwrap();
        let snap = engine.poll_snapshot();
        assert_eq!(snap.sample_rate_hz, 48_000);
        assert_eq!(snap.engine_state, ENGINE_STATE_IDLE);
        assert_eq!(snap.seek_supported, 0);
        assert_eq!(snap.last_error_code, 0);
        assert!(destroy_audio_engine(handle));
        assert!(get_audio_engine(handle).is_none());
    }

    #[test]
    fn engine_stop_all_and_reload_do_not_deadlock() {
        let handle = create_audio_engine(48_000);
        let engine = get_audio_engine(handle).unwrap();
        assert!(engine.load_stream(0, "mp3".to_string(), None, 60_000, true));
        assert!(engine.play());
        let snap_while_loading = engine.poll_snapshot();
        assert!(
            snap_while_loading.engine_state == ENGINE_STATE_BUFFERING
                || snap_while_loading.engine_state == ENGINE_STATE_PLAYING
                || snap_while_loading.engine_state == ENGINE_STATE_NEEDS_EXTERNAL_CODEC
        );
        assert!(engine.stop_all());
        assert!(engine.load_stream(0, "flac".to_string(), Some(1024), 120_000, true));
        assert!(destroy_audio_engine(handle));
    }

    #[test]
    fn snapshot_wire_slice_supports_both_10_and_13_elements() {
        let snap = EngineTelemetrySnapshot {
            engine_state: ENGINE_STATE_PLAYING,
            seek_supported: 1,
            last_error_code: 4,
            seek_seq_applied: 9,
            ..Default::default()
        };
        let mut short = [0i64; 10];
        assert_eq!(snap.write_to_i64_slice(&mut short), 10);
        assert_eq!(short[0], ENGINE_STATE_PLAYING);

        let mut full = [0i64; 13];
        assert_eq!(snap.write_to_i64_slice(&mut full), 13);
        assert_eq!(full[10], 1);
        assert_eq!(full[11], 4);
        assert_eq!(full[12], 9);
    }
}
