/// Soft-knee stereo peak limiter protecting output against digital overs during crossfades or EQ boost.
#[inline]
pub fn limit_stereo_sample(x: f32) -> f32 {
    const THRESHOLD: f32 = 0.90;
    let abs_x = x.abs();
    if abs_x <= THRESHOLD {
        return x;
    }
    let sign = if x >= 0.0 { 1.0 } else { -1.0 };
    let excess = abs_x - THRESHOLD;
    let headroom = 1.0 - THRESHOLD;
    let compressed = THRESHOLD + headroom * (excess / headroom).tanh();
    sign * compressed.min(0.999)
}

pub fn limit_stereo_in_place(stereo: &mut [f32]) {
    for sample in stereo.iter_mut() {
        *sample = limit_stereo_sample(*sample);
    }
}
