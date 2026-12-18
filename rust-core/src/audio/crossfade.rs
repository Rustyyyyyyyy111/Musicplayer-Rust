use std::f32::consts::FRAC_PI_2;

/// Equal-power crossfade calculator preserving perceived loudness across overlapping decks.
#[derive(Debug, Clone)]
pub struct CrossfadeController {
    enabled: bool,
    duration_ms: u32,
    active_fade_total_frames: u64,
    active_fade_elapsed_frames: u64,
    is_fading: bool,
}

impl CrossfadeController {
    pub fn new(duration_sec: u32) -> Self {
        Self {
            enabled: duration_sec > 0,
            duration_ms: duration_sec.clamp(0, 12) * 1000,
            active_fade_total_frames: 0,
            active_fade_elapsed_frames: 0,
            is_fading: false,
        }
    }

    pub fn set_duration_sec(&mut self, duration_sec: u32) {
        let clamped = duration_sec.clamp(0, 12);
        self.enabled = clamped > 0;
        self.duration_ms = clamped * 1000;
        if !self.enabled {
            self.is_fading = false;
        }
    }

    pub fn duration_ms(&self) -> u32 {
        self.duration_ms
    }

    pub fn is_fading(&self) -> bool {
        self.is_fading
    }

    pub fn start_fade(&mut self, output_sample_rate_hz: u32) {
        if !self.enabled || self.duration_ms == 0 {
            self.is_fading = false;
            return;
        }
        let total =
            ((output_sample_rate_hz.max(8_000) as u64) * (self.duration_ms as u64)) / 1000;
        if total == 0 {
            self.is_fading = false;
            return;
        }
        self.active_fade_total_frames = total;
        self.active_fade_elapsed_frames = 0;
        self.is_fading = true;
    }

    pub fn cancel_fade(&mut self) {
        self.is_fading = false;
        self.active_fade_elapsed_frames = 0;
    }

    /// Returns `(outgoing_gain, incoming_gain, finished_this_frame)` for one stereo frame.
    #[inline]
    pub fn next_frame_gains(&mut self) -> (f32, f32, bool) {
        if !self.is_fading || self.active_fade_total_frames == 0 {
            return (1.0, 0.0, false);
        }
        let progress = (self.active_fade_elapsed_frames as f32
            / self.active_fade_total_frames as f32)
            .clamp(0.0, 1.0);
        let angle = progress * FRAC_PI_2;
        let outgoing = angle.cos();
        let incoming = angle.sin();
        self.active_fade_elapsed_frames += 1;
        if self.active_fade_elapsed_frames >= self.active_fade_total_frames {
            self.is_fading = false;
            (0.0, 1.0, true)
        } else {
            (outgoing, incoming, false)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn equal_power_crossfade_maintains_constant_energy() {
        let mut cf = CrossfadeController::new(4);
        cf.start_fade(48_000);
        assert!(cf.is_fading());
        let mut saw_finish = false;
        for _ in 0..(4 * 48_000) {
            let (a, b, finished) = cf.next_frame_gains();
            let energy = a * a + b * b;
            assert!((energy - 1.0).abs() < 1e-4, "energy={energy}");
            if finished {
                saw_finish = true;
                break;
            }
        }
        assert!(saw_finish);
        assert!(!cf.is_fading());
    }
}
