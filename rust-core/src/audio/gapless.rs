/// Coordinates gapless handoff when outgoing deck hits exact EOF before any crossfade.
#[derive(Debug, Default)]
pub struct GaplessCoordinator {
    standby_prebuffered: bool,
    auto_advance_pending: bool,
}

#[allow(dead_code)]
impl GaplessCoordinator {
    pub fn set_standby_ready(&mut self, ready: bool) {
        self.standby_prebuffered = ready;
    }

    pub fn is_standby_ready(&self) -> bool {
        self.standby_prebuffered
    }

    pub fn notify_gapless_advance(&mut self) {
        self.auto_advance_pending = true;
    }

    pub fn take_gapless_advance(&mut self) -> bool {
        let had = self.auto_advance_pending;
        self.auto_advance_pending = false;
        had
    }
}
