#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AudioSpec {
    pub sample_rate_hz: u32,
    pub channels: usize,
}

impl Default for AudioSpec {
    fn default() -> Self {
        Self {
            sample_rate_hz: 48_000,
            channels: 2,
        }
    }
}

/// Converts normalized interleaved stereo or mono samples into stereo f32 frames (`[L, R, L, R...]`).
pub fn normalize_to_stereo_f32(input: &[f32], src_channels: usize, out_stereo: &mut Vec<f32>) {
    out_stereo.clear();
    if input.is_empty() || src_channels == 0 {
        return;
    }
    if src_channels == 2 {
        let frames = input.len() / 2;
        out_stereo.extend_from_slice(&input[..frames * 2]);
        return;
    }
    if src_channels == 1 {
        out_stereo.reserve(input.len() * 2);
        for &s in input {
            out_stereo.push(s);
            out_stereo.push(s);
        }
        return;
    }
    let frames = input.len() / src_channels;
    out_stereo.reserve(frames * 2);
    for frame in input.chunks_exact(src_channels) {
        out_stereo.push(frame[0]);
        out_stereo.push(frame[1]);
    }
}

/// Converts little-endian PCM16 bytes (`src_channels` interleaved) into stereo f32 samples.
pub fn pcm16_le_to_stereo_f32(bytes: &[u8], src_channels: usize, out_stereo: &mut Vec<f32>) {
    out_stereo.clear();
    if bytes.len() < 2 || src_channels == 0 {
        return;
    }
    let total_samples = bytes.len() / 2;
    let frames = total_samples / src_channels;
    out_stereo.reserve(frames * 2);
    let stride = src_channels * 2;
    for frame in bytes.chunks_exact(stride) {
        let l = i16::from_le_bytes([frame[0], frame[1]]) as f32 / 32768.0;
        let r = if src_channels >= 2 {
            i16::from_le_bytes([frame[2], frame[3]]) as f32 / 32768.0
        } else {
            l
        };
        out_stereo.push(l);
        out_stereo.push(r);
    }
}

#[inline]
pub fn f32_to_i16_sample(sample: f32) -> i16 {
    let clamped = sample.clamp(-1.0, 1.0);
    ((clamped * 32767.0) as i32).clamp(i16::MIN as i32, i16::MAX as i32) as i16
}
