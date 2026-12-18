/// Computes linear gain from ReplayGain / LUFS normalization dB delta, safely bounded to [-18dB, +12dB].
#[inline]
pub fn replay_gain_db_to_linear(gain_db: f32, enabled: bool) -> f32 {
    if !enabled {
        return 1.0;
    }
    let clamped = gain_db.clamp(-18.0, 12.0);
    if clamped.abs() < 0.01 {
        1.0
    } else {
        10.0_f32.powf(clamped / 20.0)
    }
}
