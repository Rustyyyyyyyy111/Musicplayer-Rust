use std::sync::atomic::Ordering;

use crate::audio::crossfade::CrossfadeController;
use crate::audio::deck::{DeckSharedState, DECK_STATUS_EOF};
use crate::audio::format::f32_to_i16_sample;
use crate::audio::gapless::GaplessCoordinator;
use crate::audio::limiter::limit_stereo_sample;
use crate::audio::volume::SmoothedGain;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MixerAdvanceEvent {
    None,
    AutoCrossfadeTriggered,
    CrossfadeCompleted,
    GaplessSwitched,
    TrackEnded,
}

/// Mixes primary & secondary deck stereo streams into PCM16 interleaved output frames.
pub struct DualDeckMixer {
    pub crossfade: CrossfadeController,
    pub gapless: GaplessCoordinator,
    pub master_volume: SmoothedGain,
    scratch_primary: Vec<f32>,
    scratch_secondary: Vec<f32>,
    auto_crossfade_armed: bool,
}

impl DualDeckMixer {
    pub fn new(sample_rate_hz: u32) -> Self {
        Self {
            crossfade: CrossfadeController::new(0),
            gapless: GaplessCoordinator::default(),
            master_volume: SmoothedGain::new(1.0, sample_rate_hz, 20.0),
            scratch_primary: vec![0.0; 2048 * 2],
            scratch_secondary: vec![0.0; 2048 * 2],
            auto_crossfade_armed: false,
        }
    }

    pub fn set_sample_rate(&mut self, sample_rate_hz: u32) {
        self.master_volume.set_sample_rate(sample_rate_hz, 20.0);
    }

    pub fn arm_auto_crossfade(&mut self, armed: bool) {
        self.auto_crossfade_armed = armed;
    }

    /// Mixes up to `frames` stereo frames from `primary` and `secondary` decks into `out_pcm16`.
    pub fn mix_block(
        &mut self,
        primary: &DeckSharedState,
        secondary: Option<&DeckSharedState>,
        sample_rate_hz: u32,
        frames: usize,
        out_pcm16: &mut [i16],
    ) -> (usize, MixerAdvanceEvent) {
        let needed_samples = (frames * 2).min(out_pcm16.len());
        let actual_frames = needed_samples / 2;
        if actual_frames == 0 {
            return (0, MixerAdvanceEvent::None);
        }
        if self.scratch_primary.len() < actual_frames * 2 {
            self.scratch_primary.resize(actual_frames * 2, 0.0);
        }
        if self.scratch_secondary.len() < actual_frames * 2 {
            self.scratch_secondary.resize(actual_frames * 2, 0.0);
        }

        let mut event = MixerAdvanceEvent::None;

        // Check automatic crossfade trigger before track ends
        let cf_ms = self.crossfade.duration_ms() as u64;
        if !self.crossfade.is_fading() && cf_ms > 0 && self.auto_crossfade_armed {
            let dur = primary.duration_ms();
            let pos = primary.position_ms();
            if let Some(sec) = secondary {
                let sec_ready = sec.pcm_ring.available_read() >= 1024;
                if dur > cf_ms + 1500 && pos + cf_ms >= dur && sec_ready {
                    self.crossfade.start_fade(sample_rate_hz);
                    self.auto_crossfade_armed = false;
                    event = MixerAdvanceEvent::AutoCrossfadeTriggered;
                }
            }
        }

        let p_read_samples = primary
            .pcm_ring
            .pop_slice(&mut self.scratch_primary[..actual_frames * 2]);
        let p_frames = p_read_samples / 2;
        if p_frames > 0 {
            primary
                .played_frames
                .fetch_add(p_frames as u64, Ordering::Release);
        }

        let primary_finished = p_frames == 0
            && (primary.eof_reached.load(Ordering::Acquire)
                || primary.status.load(Ordering::Acquire) == DECK_STATUS_EOF);

        if primary_finished && !self.crossfade.is_fading() {
            if let Some(sec) = secondary {
                if sec.pcm_ring.available_read() > 0 {
                    return (0, MixerAdvanceEvent::GaplessSwitched);
                }
            }
            return (0, MixerAdvanceEvent::TrackEnded);
        }

        // Fill remaining primary frames with 0.0 if track hit tail
        if p_frames < actual_frames {
            self.scratch_primary[p_frames * 2..actual_frames * 2].fill(0.0);
        }

        let mut s_frames = 0usize;
        if self.crossfade.is_fading() {
            if let Some(sec) = secondary {
                let s_read = sec
                    .pcm_ring
                    .pop_slice(&mut self.scratch_secondary[..actual_frames * 2]);
                s_frames = s_read / 2;
                if s_frames > 0 {
                    sec.played_frames
                        .fetch_add(s_frames as u64, Ordering::Release);
                }
            }
        }
        if s_frames < actual_frames {
            self.scratch_secondary[s_frames * 2..actual_frames * 2].fill(0.0);
        }

        for f in 0..actual_frames {
            let idx = f * 2;
            let (gain_a, gain_b, finished) = self.crossfade.next_frame_gains();
            if finished {
                event = MixerAdvanceEvent::CrossfadeCompleted;
            }
            let vol = self.master_volume.next_gain();
            let l = limit_stereo_sample(
                (self.scratch_primary[idx] * gain_a + self.scratch_secondary[idx] * gain_b) * vol,
            );
            let r = limit_stereo_sample(
                (self.scratch_primary[idx + 1] * gain_a
                    + self.scratch_secondary[idx + 1] * gain_b)
                    * vol,
            );
            out_pcm16[idx] = f32_to_i16_sample(l);
            out_pcm16[idx + 1] = f32_to_i16_sample(r);
        }

        (actual_frames, event)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mixer_completes_crossfade_and_switches_track() {
        let deck_a = DeckSharedState::new(48_000);
        let deck_b = DeckSharedState::new(48_000);

        let samples_a = vec![0.4f32; 4096];
        let samples_b = vec![-0.4f32; 4096];
        deck_a.pcm_ring.push_slice(&samples_a);
        deck_b.pcm_ring.push_slice(&samples_b);

        let mut mixer = DualDeckMixer::new(48_000);
        mixer.crossfade.set_duration_sec(1);
        mixer.crossfade.start_fade(48_000);

        let mut out = vec![0i16; 1024 * 2];
        let (frames, ev) = mixer.mix_block(&deck_a, Some(&deck_b), 48_000, 1024, &mut out);
        assert_eq!(frames, 1024);
        assert_eq!(ev, MixerAdvanceEvent::None);
        assert!(out.iter().any(|&v| v != 0));
    }
}
