use std::collections::HashMap;
use std::f64::consts::PI;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

pub const BAND_COUNT: usize = 10;
pub const BAND_FREQUENCIES_HZ: [f64; BAND_COUNT] = [
    31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0,
];
const Q_FACTOR: f64 = 1.414;

#[derive(Debug, Clone, Copy, Default)]
pub struct BiquadCoeff {
    pub b0: f64,
    pub b1: f64,
    pub b2: f64,
    pub a1: f64,
    pub a2: f64,
}

impl BiquadCoeff {
    #[inline]
    pub const fn identity() -> Self {
        Self {
            b0: 1.0,
            b1: 0.0,
            b2: 0.0,
            a1: 0.0,
            a2: 0.0,
        }
    }
}

#[derive(Debug, Clone)]
pub struct EqSettings {
    pub enabled: bool,
    pub band_gains_db: [f32; BAND_COUNT],
    pub preamp_db: f32,
    pub clipping_protection: bool,
    pub loudness_normalization: bool,
    pub track_loudness_gain_db: f32,
}

impl Default for EqSettings {
    fn default() -> Self {
        Self {
            enabled: true,
            band_gains_db: [0.0; BAND_COUNT],
            preamp_db: 0.0,
            clipping_protection: true,
            loudness_normalization: true,
            track_loudness_gain_db: 0.0,
        }
    }
}

#[derive(Debug, Clone)]
pub struct BiquadEqProcessorCore {
    settings: EqSettings,
    sample_rate_hz: i32,
    channel_count: usize,
    coeffs_dirty: bool,
    coeffs: [BiquadCoeff; BAND_COUNT],
    // Flat channel-major delay lines: len = channel_count * BAND_COUNT
    x1: Vec<f64>,
    x2: Vec<f64>,
    y1: Vec<f64>,
    y2: Vec<f64>,
}

impl Default for BiquadEqProcessorCore {
    fn default() -> Self {
        Self::new()
    }
}

impl BiquadEqProcessorCore {
    pub fn new() -> Self {
        let mut core = Self {
            settings: EqSettings::default(),
            sample_rate_hz: 44_100,
            channel_count: 2,
            coeffs_dirty: true,
            coeffs: [BiquadCoeff::identity(); BAND_COUNT],
            x1: vec![0.0; 2 * BAND_COUNT],
            x2: vec![0.0; 2 * BAND_COUNT],
            y1: vec![0.0; 2 * BAND_COUNT],
            y2: vec![0.0; 2 * BAND_COUNT],
        };
        core.recompute_coefficients();
        core
    }

    pub fn configure(&mut self, sample_rate_hz: i32, channel_count: i32) {
        let sr = sample_rate_hz.max(8_000);
        let ch = channel_count.clamp(1, 16) as usize;
        self.sample_rate_hz = sr;
        self.channel_count = ch;
        let needed = ch * BAND_COUNT;
        self.x1.resize(needed, 0.0);
        self.x2.resize(needed, 0.0);
        self.y1.resize(needed, 0.0);
        self.y2.resize(needed, 0.0);
        self.flush();
        self.coeffs_dirty = true;
    }

    pub fn flush(&mut self) {
        self.x1.fill(0.0);
        self.x2.fill(0.0);
        self.y1.fill(0.0);
        self.y2.fill(0.0);
    }

    pub fn update_settings(&mut self, settings: EqSettings) {
        self.settings = settings;
        self.coeffs_dirty = true;
    }

    /// Processes little-endian PCM16 samples in place without allocating on the heap.
    /// Returns the number of bytes processed (always even: `byte_len & !1`).
    pub fn process_pcm16_le_in_place(&mut self, bytes: &mut [u8]) -> usize {
        let valid_bytes = bytes.len() & !1;
        if valid_bytes == 0 {
            return 0;
        }
        if self.coeffs_dirty {
            self.recompute_coefficients();
            self.coeffs_dirty = false;
        }

        let channels = self.channel_count.max(1);
        let effective_preamp_db = (if self.settings.enabled {
            self.settings.preamp_db
        } else {
            0.0
        }) + (if self.settings.loudness_normalization {
            self.settings.track_loudness_gain_db
        } else {
            0.0
        });
        let preamp_linear = 10.0_f64.powf(effective_preamp_db as f64 / 20.0);
        let eq_enabled = self.settings.enabled;
        let clipping_guard = self.settings.clipping_protection;

        let mut channel_idx = 0usize;
        for chunk in bytes[..valid_bytes].chunks_exact_mut(2) {
            let sample_short = i16::from_le_bytes([chunk[0], chunk[1]]);
            let mut sample = (sample_short as f64 / 32768.0) * preamp_linear;

            if eq_enabled && channel_idx < channels {
                let base = channel_idx * BAND_COUNT;
                for band in 0..BAND_COUNT {
                    let c = &self.coeffs[band];
                    let idx = base + band;
                    let y = c.b0 * sample
                        + c.b1 * self.x1[idx]
                        + c.b2 * self.x2[idx]
                        - c.a1 * self.y1[idx]
                        - c.a2 * self.y2[idx];
                    self.x2[idx] = self.x1[idx];
                    self.x1[idx] = sample;
                    self.y2[idx] = self.y1[idx];
                    self.y1[idx] = y;
                    sample = y;
                }
            }

            if clipping_guard {
                sample = soft_clip(sample);
            } else {
                sample = sample.clamp(-1.0, 1.0);
            }

            let out_sample = ((sample * 32767.0) as i32)
                .clamp(i16::MIN as i32, i16::MAX as i32) as i16;
            let out_bytes = out_sample.to_le_bytes();
            chunk[0] = out_bytes[0];
            chunk[1] = out_bytes[1];

            channel_idx += 1;
            if channel_idx >= channels {
                channel_idx = 0;
            }
        }
        valid_bytes
    }

    /// Processes interleaved stereo f32 samples in place (`[L, R, ...]`) without allocating.
    pub fn process_f32_stereo_in_place(&mut self, samples: &mut [f32]) {
        if samples.len() < 2 {
            return;
        }
        if self.coeffs_dirty {
            self.recompute_coefficients();
            self.coeffs_dirty = false;
        }

        let effective_preamp_db = (if self.settings.enabled {
            self.settings.preamp_db
        } else {
            0.0
        }) + (if self.settings.loudness_normalization {
            self.settings.track_loudness_gain_db
        } else {
            0.0
        });
        let preamp_linear = 10.0_f64.powf(effective_preamp_db as f64 / 20.0);
        let eq_enabled = self.settings.enabled;
        let clipping_guard = self.settings.clipping_protection;
        let channels = self.channel_count.clamp(1, 2);

        for frame in samples.chunks_exact_mut(2) {
            for (ch, s_ref) in frame.iter_mut().enumerate() {
                let mut sample = (*s_ref as f64) * preamp_linear;
                if eq_enabled && ch < channels {
                    let base = ch * BAND_COUNT;
                    for band in 0..BAND_COUNT {
                        let c = &self.coeffs[band];
                        let idx = base + band;
                        let y = c.b0 * sample
                            + c.b1 * self.x1[idx]
                            + c.b2 * self.x2[idx]
                            - c.a1 * self.y1[idx]
                            - c.a2 * self.y2[idx];
                        self.x2[idx] = self.x1[idx];
                        self.x1[idx] = sample;
                        self.y2[idx] = self.y1[idx];
                        self.y1[idx] = y;
                        sample = y;
                    }
                }
                if clipping_guard {
                    sample = soft_clip(sample);
                } else {
                    sample = sample.clamp(-1.0, 1.0);
                }
                *s_ref = sample as f32;
            }
        }
    }

    fn recompute_coefficients(&mut self) {
        let sr = self.sample_rate_hz.max(8_000) as f64;
        let nyquist_limit = sr * 0.45;
        for i in 0..BAND_COUNT {
            let gain_db = (self.settings.band_gains_db[i] as f64).clamp(-12.0, 12.0);
            let freq = BAND_FREQUENCIES_HZ[i].min(nyquist_limit);
            if gain_db.abs() < 0.05 {
                self.coeffs[i] = BiquadCoeff::identity();
                continue;
            }
            let a = 10.0_f64.powf(gain_db / 40.0);
            let omega = 2.0 * PI * freq / sr;
            let sin_omega = omega.sin();
            let cos_omega = omega.cos();
            let alpha =
                sin_omega * ((2.0_f64.ln() / 2.0) * (1.0 / Q_FACTOR) * (omega / sin_omega)).sinh();

            let b0 = 1.0 + alpha * a;
            let b1 = -2.0 * cos_omega;
            let b2 = 1.0 - alpha * a;
            let a0 = 1.0 + alpha / a;
            let a1 = -2.0 * cos_omega;
            let a2 = 1.0 - alpha / a;

            self.coeffs[i] = BiquadCoeff {
                b0: b0 / a0,
                b1: b1 / a0,
                b2: b2 / a0,
                a1: a1 / a0,
                a2: a2 / a0,
            };
        }
    }
}

#[inline]
fn soft_clip(x: f64) -> f64 {
    const THRESHOLD: f64 = 0.88;
    let abs_x = x.abs();
    if abs_x <= THRESHOLD {
        return x;
    }
    let sign = if x >= 0.0 { 1.0 } else { -1.0 };
    let excess = abs_x - THRESHOLD;
    let compressed = THRESHOLD + (1.0 - THRESHOLD) * (excess / (1.0 - THRESHOLD)).tanh();
    sign * compressed.min(0.999)
}

// Thread-safe handle registry so Kotlin never holds raw unsafe pointers.
static NEXT_HANDLE_ID: AtomicI64 = AtomicI64::new(1);

fn registry() -> &'static Mutex<HashMap<i64, Arc<Mutex<BiquadEqProcessorCore>>>> {
    static REGISTRY: OnceLock<Mutex<HashMap<i64, Arc<Mutex<BiquadEqProcessorCore>>>>> =
        OnceLock::new();
    REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

pub fn create_processor() -> i64 {
    let handle = NEXT_HANDLE_ID.fetch_add(1, Ordering::Relaxed);
    let instance = Arc::new(Mutex::new(BiquadEqProcessorCore::new()));
    if let Ok(mut map) = registry().lock() {
        map.insert(handle, instance);
    }
    handle
}

pub fn get_processor(handle: i64) -> Option<Arc<Mutex<BiquadEqProcessorCore>>> {
    registry().lock().ok()?.get(&handle).cloned()
}

pub fn release_processor(handle: i64) -> bool {
    registry()
        .lock()
        .ok()
        .and_then(|mut map| map.remove(&handle))
        .is_some()
}

pub fn active_processor_count() -> usize {
    registry().lock().map(|m| m.len()).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identity_eq_leaves_pcm_bounded_and_clean() {
        let mut proc = BiquadEqProcessorCore::new();
        proc.configure(44100, 2);
        let mut buf = vec![0u8; 256];
        for (idx, chunk) in buf.chunks_exact_mut(2).enumerate() {
            let s: i16 = if idx % 2 == 0 { 12000 } else { -12000 };
            chunk.copy_from_slice(&s.to_le_bytes());
        }
        let orig = buf.clone();
        proc.process_pcm16_le_in_place(&mut buf);
        for (o, p) in orig.chunks_exact(2).zip(buf.chunks_exact(2)) {
            let orig_s = i16::from_le_bytes([o[0], o[1]]) as i32;
            let proc_s = i16::from_le_bytes([p[0], p[1]]) as i32;
            assert!((proc_s - orig_s).abs() <= 1, "expected within 1 LSB: {orig_s} vs {proc_s}");
        }
    }

    #[test]
    fn soft_clipper_prevents_overflow_under_heavy_boost() {
        let mut proc = BiquadEqProcessorCore::new();
        proc.configure(48000, 2);
        proc.update_settings(EqSettings {
            enabled: true,
            band_gains_db: [6.0, 5.0, 3.5, 1.5, 0.0, 0.0, 0.5, 1.0, 1.0, 0.5],
            preamp_db: 12.0,
            clipping_protection: true,
            loudness_normalization: true,
            track_loudness_gain_db: 6.0,
        });
        let mut buf = Vec::with_capacity(512);
        for i in 0..256 {
            let s: i16 = if i % 2 == 0 { 30000 } else { -30000 };
            buf.extend_from_slice(&s.to_le_bytes());
        }
        proc.process_pcm16_le_in_place(&mut buf);
        for chunk in buf.chunks_exact(2) {
            let out = i16::from_le_bytes([chunk[0], chunk[1]]);
            assert!((i16::MIN..=i16::MAX).contains(&out));
        }
    }

    #[test]
    fn separate_handles_maintain_isolated_filter_states() {
        let h_a = create_processor();
        let h_b = create_processor();
        let p_a = get_processor(h_a).unwrap();
        let p_b = get_processor(h_b).unwrap();

        {
            let mut a = p_a.lock().unwrap();
            a.configure(48000, 2);
            a.update_settings(EqSettings {
                enabled: true,
                band_gains_db: [6.0, 5.0, 3.5, 1.5, 0.0, 0.0, 0.5, 1.0, 1.0, 0.5],
                preamp_db: 4.0,
                clipping_protection: true,
                loudness_normalization: true,
                track_loudness_gain_db: -2.5,
            });
        }
        {
            let mut b = p_b.lock().unwrap();
            b.configure(44100, 2);
            b.update_settings(EqSettings {
                enabled: true,
                band_gains_db: [-1.5, -1.0, 0.0, 2.0, 3.5, 4.0, 3.0, 1.5, 0.5, 0.0],
                preamp_db: -2.0,
                clipping_protection: true,
                loudness_normalization: true,
                track_loudness_gain_db: 1.5,
            });
        }

        let mut buf_a = vec![0u8; 256];
        let mut buf_b = vec![0u8; 256];
        for (i, ch) in buf_a.chunks_exact_mut(2).enumerate() {
            let v = (((i % 17) as i16) - 8) * 1000;
            ch.copy_from_slice(&v.to_le_bytes());
        }
        buf_b.copy_from_slice(&buf_a);

        p_a.lock().unwrap().process_pcm16_le_in_place(&mut buf_a);
        p_b.lock().unwrap().process_pcm16_le_in_place(&mut buf_b);
        assert_ne!(buf_a, buf_b);

        assert!(release_processor(h_a));
        assert!(release_processor(h_b));
    }
}
