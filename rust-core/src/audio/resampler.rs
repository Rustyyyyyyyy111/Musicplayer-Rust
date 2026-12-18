/// Allocation-free stereo linear resampler for converting arbitrary source sample rates
/// to the device audio output stream sample rate (typically 48,000 Hz).
#[derive(Debug, Clone)]
pub struct StereoResampler {
    src_rate_hz: u32,
    dst_rate_hz: u32,
    phase: f64,
    prev_l: f32,
    prev_r: f32,
    has_prev: bool,
}

impl StereoResampler {
    pub fn new(src_rate_hz: u32, dst_rate_hz: u32) -> Self {
        Self {
            src_rate_hz: src_rate_hz.max(8_000),
            dst_rate_hz: dst_rate_hz.max(8_000),
            phase: 0.0,
            prev_l: 0.0,
            prev_r: 0.0,
            has_prev: false,
        }
    }

    pub fn configure(&mut self, src_rate_hz: u32, dst_rate_hz: u32) {
        let new_src = src_rate_hz.max(8_000);
        let new_dst = dst_rate_hz.max(8_000);
        if self.src_rate_hz != new_src || self.dst_rate_hz != new_dst {
            self.src_rate_hz = new_src;
            self.dst_rate_hz = new_dst;
            self.reset();
        }
    }

    pub fn reset(&mut self) {
        self.phase = 0.0;
        self.prev_l = 0.0;
        self.prev_r = 0.0;
        self.has_prev = false;
    }

    pub fn is_passthrough(&self) -> bool {
        self.src_rate_hz == self.dst_rate_hz
    }

    /// Resamples interleaved stereo f32 input (`[L, R, ...]`) into `out`.
    pub fn process_stereo(&mut self, input_stereo: &[f32], out_stereo: &mut Vec<f32>) {
        out_stereo.clear();
        let in_frames = input_stereo.len() / 2;
        if in_frames == 0 {
            return;
        }
        if self.src_rate_hz == self.dst_rate_hz {
            out_stereo.extend_from_slice(&input_stereo[..in_frames * 2]);
            let last = (in_frames - 1) * 2;
            self.prev_l = input_stereo[last];
            self.prev_r = input_stereo[last + 1];
            self.has_prev = true;
            return;
        }

        let step = self.src_rate_hz as f64 / self.dst_rate_hz as f64;
        let est_frames = ((in_frames as f64 / step).ceil() as usize) + 4;
        out_stereo.reserve(est_frames * 2);

        if !self.has_prev {
            self.prev_l = input_stereo[0];
            self.prev_r = input_stereo[1];
            self.has_prev = true;
        }

        // Virtual timeline: index -1.0 is `prev`, 0..in_frames-1 are current chunk frames.
        // `self.phase` is maintained in `[0.0, in_frames)` across calls.
        while self.phase < (in_frames as f64) - 1.0 {
            let idx = self.phase.floor() as isize;
            let frac = (self.phase - idx as f64) as f32;

            let (l0, r0) = if idx < 0 {
                (self.prev_l, self.prev_r)
            } else {
                let p = (idx as usize) * 2;
                (input_stereo[p], input_stereo[p + 1])
            };
            let next_idx = ((idx + 1) as usize).min(in_frames - 1) * 2;
            let (l1, r1) = (input_stereo[next_idx], input_stereo[next_idx + 1]);

            out_stereo.push(l0 + (l1 - l0) * frac);
            out_stereo.push(r0 + (r1 - r0) * frac);
            self.phase += step;
        }

        // Wrap phase relative to end of chunk, saving last frame as previous boundary
        self.phase -= (in_frames - 1) as f64;
        if self.phase < -1.0 {
            self.phase = 0.0;
        }
        let last = (in_frames - 1) * 2;
        self.prev_l = input_stereo[last];
        self.prev_r = input_stereo[last + 1];
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resamples_44100_to_48000_within_expected_frame_ratio() {
        let mut r = StereoResampler::new(44_100, 48_000);
        let in_frames = 4410usize;
        let mut input = Vec::with_capacity(in_frames * 2);
        for i in 0..in_frames {
            let v = (i as f32 * 0.01).sin();
            input.push(v);
            input.push(v);
        }
        let mut out = Vec::new();
        r.process_stereo(&input, &mut out);
        let out_frames = out.len() / 2;
        assert!((4780..=4820).contains(&out_frames), "got {out_frames}");
    }
}
