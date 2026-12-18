use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;

use crate::audio::buffering::SpscRingBuffer;

#[allow(dead_code)]
pub const OUTPUT_BACKEND_NONE: i32 = 0;
#[allow(dead_code)]
pub const OUTPUT_BACKEND_AAUDIO: i32 = 1;
#[allow(dead_code)]
pub const OUTPUT_BACKEND_OPENSL_ES: i32 = 2;
#[allow(dead_code)]
pub const OUTPUT_BACKEND_MOCK: i32 = 3;

const OUTPUT_RING_SAMPLES: usize = 65_536; // ~341ms @ 48kHz stereo PCM16

/// Wait-free shared ring & counters read directly inside AAudio/OpenSL ES real-time callbacks.
pub struct AudioCallbackShared {
    pub ring: SpscRingBuffer<i16>,
    pub active: AtomicBool,
    pub underruns: AtomicU64,
    pub frames_rendered: AtomicU64,
}

impl AudioCallbackShared {
    pub fn new() -> Self {
        Self {
            ring: SpscRingBuffer::with_capacity_pow2(OUTPUT_RING_SAMPLES),
            active: AtomicBool::new(false),
            underruns: AtomicU64::new(0),
            frames_rendered: AtomicU64::new(0),
        }
    }

    pub fn fill_output(&self, out_pcm: &mut [i16], num_frames: usize) -> usize {
        let needed_samples = (num_frames * 2).min(out_pcm.len());
        if needed_samples == 0 {
            return 0;
        }
        if !self.active.load(Ordering::Acquire) {
            out_pcm[..needed_samples].fill(0);
            return num_frames;
        }
        let popped = self.ring.pop_slice(&mut out_pcm[..needed_samples]);
        let frames_popped = popped / 2;
        if popped < needed_samples {
            out_pcm[popped..needed_samples].fill(0);
            if frames_popped == 0 {
                self.underruns.fetch_add(1, Ordering::Relaxed);
            }
        }
        self.frames_rendered
            .fetch_add(frames_popped as u64, Ordering::Relaxed);
        num_frames
    }
}

impl Default for AudioCallbackShared {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(target_os = "android")]
mod android_ffi {
    use std::ffi::c_void;
    use std::slice;

    #[repr(C)]
    pub struct MpAndroidAudioOut {
        _private: [u8; 0],
    }

    pub type MpAudioRenderCb =
        extern "C" fn(user_data: *mut c_void, out_pcm: *mut i16, num_frames: i32) -> i32;

    extern "C" {
        pub fn mp_audio_out_create(
            sample_rate_hz: i32,
            channel_count: i32,
            render_cb: MpAudioRenderCb,
            user_data: *mut c_void,
        ) -> *mut MpAndroidAudioOut;
        pub fn mp_audio_out_start(ctx: *mut MpAndroidAudioOut) -> bool;
        pub fn mp_audio_out_stop(ctx: *mut MpAndroidAudioOut);
        pub fn mp_audio_out_destroy(ctx: *mut MpAndroidAudioOut);
        pub fn mp_audio_out_backend_kind(ctx: *const MpAndroidAudioOut) -> i32;
        pub fn mp_audio_out_sample_rate(ctx: *const MpAndroidAudioOut) -> i32;
        pub fn mp_audio_out_take_reopen_needed(ctx: *mut MpAndroidAudioOut) -> bool;
    }

    pub extern "C" fn rust_audio_render_cb(
        user_data: *mut c_void,
        out_pcm: *mut i16,
        num_frames: i32,
    ) -> i32 {
        if user_data.is_null() || out_pcm.is_null() || num_frames <= 0 {
            return 0;
        }
        let frames = num_frames as usize;
        // SAFETY: `user_data` is a raw pointer kept valid inside `NativeAudioOutput` across stream lifetime
        // and destroyed strictly after `mp_audio_out_destroy` stops callbacks.
        let shared = unsafe { &*(user_data as *const super::AudioCallbackShared) };
        let sample_count = frames * 2;
        // SAFETY: Android AAudio/OpenSL ES guarantees `out_pcm` has `num_frames * channel_count` writable `i16` elements.
        let slice = unsafe { slice::from_raw_parts_mut(out_pcm, sample_count) };
        shared.fill_output(slice, frames) as i32
    }
}

#[cfg(target_os = "android")]
pub struct NativeAudioOutput {
    raw: *mut android_ffi::MpAndroidAudioOut,
    // Keeps `Arc` refcount alive while raw pointer is registered in C callback.
    _shared_guard: Arc<AudioCallbackShared>,
    backend_kind: i32,
    sample_rate_hz: u32,
}

#[cfg(target_os = "android")]
// SAFETY: `MpAndroidAudioOut` lifecycle methods are only invoked under the engine's mutex.
unsafe impl Send for NativeAudioOutput {}

#[cfg(target_os = "android")]
impl NativeAudioOutput {
    pub fn open(requested_sample_rate_hz: u32, shared: Arc<AudioCallbackShared>) -> Option<Self> {
        let user_data = Arc::as_ptr(&shared) as *mut std::ffi::c_void;
        let raw = unsafe {
            android_ffi::mp_audio_out_create(
                requested_sample_rate_hz as i32,
                2,
                android_ffi::rust_audio_render_cb,
                user_data,
            )
        };
        if raw.is_null() {
            return None;
        }
        let backend_kind = unsafe { android_ffi::mp_audio_out_backend_kind(raw) };
        let actual_sr = unsafe { android_ffi::mp_audio_out_sample_rate(raw) }.max(8_000) as u32;
        Some(Self {
            raw,
            _shared_guard: shared,
            backend_kind,
            sample_rate_hz: actual_sr,
        })
    }

    pub fn start(&self) -> bool {
        unsafe { android_ffi::mp_audio_out_start(self.raw) }
    }

    pub fn stop(&self) {
        unsafe { android_ffi::mp_audio_out_stop(self.raw) }
    }

    pub fn backend_kind(&self) -> i32 {
        self.backend_kind
    }

    pub fn sample_rate_hz(&self) -> u32 {
        self.sample_rate_hz
    }

    pub fn take_reopen_needed(&self) -> bool {
        unsafe { android_ffi::mp_audio_out_take_reopen_needed(self.raw) }
    }
}

#[cfg(target_os = "android")]
impl Drop for NativeAudioOutput {
    fn drop(&mut self) {
        if !self.raw.is_null() {
            unsafe {
                android_ffi::mp_audio_out_destroy(self.raw);
            }
            self.raw = std::ptr::null_mut();
        }
    }
}

#[cfg(not(target_os = "android"))]
pub struct NativeAudioOutput {
    _shared_guard: Arc<AudioCallbackShared>,
    sample_rate_hz: u32,
    running: AtomicBool,
}

#[cfg(not(target_os = "android"))]
impl NativeAudioOutput {
    pub fn open(requested_sample_rate_hz: u32, shared: Arc<AudioCallbackShared>) -> Option<Self> {
        Some(Self {
            _shared_guard: shared,
            sample_rate_hz: requested_sample_rate_hz.max(8_000),
            running: AtomicBool::new(false),
        })
    }

    pub fn start(&self) -> bool {
        self.running.store(true, Ordering::Release);
        true
    }

    pub fn stop(&self) {
        self.running.store(false, Ordering::Release);
    }

    pub fn backend_kind(&self) -> i32 {
        OUTPUT_BACKEND_MOCK
    }

    pub fn sample_rate_hz(&self) -> u32 {
        self.sample_rate_hz
    }

    pub fn take_reopen_needed(&self) -> bool {
        false
    }
}
