/// Per-sample smoothed gain control preventing zipper noise and clicks during volume changes or pauses.
#[derive(Debug, Clone)]
pub struct SmoothedGain {
    current: f32,
    target: f32,
    coeff: f32,
}

impl SmoothedGain {
    pub fn new(initial: f32, sample_rate_hz: u32, smoothing_ms: f32) -> Self {
        let clamped = initial.clamp(0.0, 2.0);
        Self {
            current: clamped,
            target: clamped,
            coeff: compute_coeff(sample_rate_hz, smoothing_ms),
        }
    }

    pub fn set_sample_rate(&mut self, sample_rate_hz: u32, smoothing_ms: f32) {
        self.coeff = compute_coeff(sample_rate_hz, smoothing_ms);
    }

    pub fn set_target(&mut self, target: f32) {
        self.target = target.clamp(0.0, 2.0);
    }

    pub fn snap(&mut self, value: f32) {
        let c = value.clamp(0.0, 2.0);
        self.current = c;
        self.target = c;
    }

    pub fn current(&self) -> f32 {
        self.current
    }

    #[inline]
    pub fn next_gain(&mut self) -> f32 {
        let diff = self.target - self.current;
        if diff.abs() < 1e-6 {
            self.current = self.target;
        } else {
            self.current += diff * self.coeff;
        }
        self.current
    }
}

fn compute_coeff(sample_rate_hz: u32, smoothing_ms: f32) -> f32 {
    let samples = (sample_rate_hz.max(8_000) as f32) * (smoothing_ms.max(0.5) / 1000.0);
    (1.0 / samples).clamp(0.0001, 1.0)
}
