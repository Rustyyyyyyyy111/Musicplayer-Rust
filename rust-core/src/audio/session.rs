pub const ENGINE_STATE_IDLE: i64 = 0;
pub const ENGINE_STATE_BUFFERING: i64 = 1;
pub const ENGINE_STATE_READY: i64 = 2;
pub const ENGINE_STATE_PLAYING: i64 = 3;
pub const ENGINE_STATE_PAUSED: i64 = 4;
pub const ENGINE_STATE_ENDED: i64 = 5;
pub const ENGINE_STATE_ERROR: i64 = 6;
pub const ENGINE_STATE_NEEDS_EXTERNAL_CODEC: i64 = 7;

#[derive(Debug, Clone, Copy, Default)]
pub struct EngineTelemetrySnapshot {
    pub engine_state: i64,
    pub backend_kind: i64,
    pub active_slot: i64,
    pub is_crossfading: i64,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub buffered_ms: i64,
    pub underruns: i64,
    pub sample_rate_hz: i64,
    pub gapless_advanced: i64,
    pub seek_supported: i64,
    pub last_error_code: i64,
    pub seek_seq_applied: i64,
}

impl EngineTelemetrySnapshot {
    pub const WIRE_FIELD_COUNT: usize = 13;

    pub fn write_to_i64_slice(&self, out: &mut [i64]) -> usize {
        let fields = [
            self.engine_state,
            self.backend_kind,
            self.active_slot,
            self.is_crossfading,
            self.position_ms,
            self.duration_ms,
            self.buffered_ms,
            self.underruns,
            self.sample_rate_hz,
            self.gapless_advanced,
            self.seek_supported,
            self.last_error_code,
            self.seek_seq_applied,
        ];
        let n = out.len().min(fields.len());
        out[..n].copy_from_slice(&fields[..n]);
        n
    }
}
