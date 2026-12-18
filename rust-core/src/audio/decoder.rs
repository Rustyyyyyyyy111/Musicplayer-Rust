use std::collections::VecDeque;
use std::sync::{Condvar, Mutex};

use crate::audio::codecs::symphonia_decoder::{
    CodecOpenOutcome, DecodePacketResult, SymphoniaDeckDecoder,
};
use crate::audio::format::pcm16_le_to_stereo_f32;
use symphonia::core::io::MediaSource;

/// Receives decoded PCM16 chunks pushed from Android `MediaCodec` over JNI DirectByteBuffer
/// when Symphonia encounters an unsupported codec (Opus, HE-AAC, ALAC, APE, etc.).
pub struct ExternalPcmFeed {
    state: (Mutex<ExternalPcmState>, Condvar),
}

#[derive(Debug)]
struct ExternalPcmState {
    sample_rate_hz: u32,
    channels: usize,
    queue: VecDeque<Vec<u8>>,
    eof: bool,
    closed: bool,
}

impl ExternalPcmFeed {
    pub fn new(sample_rate_hz: u32, channels: usize) -> Self {
        Self {
            state: (
                Mutex::new(ExternalPcmState {
                    sample_rate_hz: sample_rate_hz.max(8_000),
                    channels: channels.clamp(1, 8),
                    queue: VecDeque::new(),
                    eof: false,
                    closed: false,
                }),
                Condvar::new(),
            ),
        }
    }

    pub fn reconfigure(&self, sample_rate_hz: u32, channels: usize) {
        let (lock, cv) = &self.state;
        if let Ok(mut s) = lock.lock() {
            s.sample_rate_hz = sample_rate_hz.max(8_000);
            s.channels = channels.clamp(1, 8);
            s.queue.clear();
            s.eof = false;
            cv.notify_all();
        }
    }

    pub fn push_pcm16_le(&self, pcm_bytes: &[u8]) {
        if pcm_bytes.is_empty() {
            return;
        }
        let (lock, cv) = &self.state;
        if let Ok(mut s) = lock.lock() {
            if !s.closed {
                s.queue.push_back(pcm_bytes.to_vec());
                cv.notify_all();
            }
        }
    }

    pub fn mark_eof(&self) {
        let (lock, cv) = &self.state;
        if let Ok(mut s) = lock.lock() {
            s.eof = true;
            cv.notify_all();
        }
    }

    pub fn clear(&self) {
        let (lock, cv) = &self.state;
        if let Ok(mut s) = lock.lock() {
            s.queue.clear();
            s.eof = false;
            cv.notify_all();
        }
    }

    pub fn close(&self) {
        let (lock, cv) = &self.state;
        if let Ok(mut s) = lock.lock() {
            s.closed = true;
            s.queue.clear();
            cv.notify_all();
        }
    }

    pub fn pop_stereo_f32(&self, out_stereo: &mut Vec<f32>) -> ExternalPopResult {
        out_stereo.clear();
        let (lock, cv) = &self.state;
        let Ok(mut s) = lock.lock() else {
            return ExternalPopResult::EndOfStream;
        };
        loop {
            if s.closed {
                return ExternalPopResult::EndOfStream;
            }
            if let Some(chunk) = s.queue.pop_front() {
                let sr = s.sample_rate_hz;
                let ch = s.channels;
                pcm16_le_to_stereo_f32(&chunk, ch, out_stereo);
                return ExternalPopResult::Frames {
                    sample_rate_hz: sr,
                    frames: out_stereo.len() / 2,
                };
            }
            if s.eof {
                return ExternalPopResult::EndOfStream;
            }
            let Ok(next) = cv.wait(s) else {
                return ExternalPopResult::EndOfStream;
            };
            s = next;
        }
    }
}

pub enum ExternalPopResult {
    Frames { sample_rate_hz: u32, frames: usize },
    EndOfStream,
}

pub enum DeckDecoder {
    Symphonia(Box<SymphoniaDeckDecoder>),
    ExternalPcm(std::sync::Arc<ExternalPcmFeed>),
}

impl DeckDecoder {
    pub fn open_symphonia(
        source: Box<dyn MediaSource>,
        extension_hint: &str,
    ) -> Result<Self, String> {
        match SymphoniaDeckDecoder::open(source, extension_hint) {
            CodecOpenOutcome::Ready(dec) => Ok(Self::Symphonia(dec)),
            CodecOpenOutcome::NeedsExternalFallback(reason) => Err(reason),
        }
    }

    pub fn from_external(feed: std::sync::Arc<ExternalPcmFeed>) -> Self {
        Self::ExternalPcm(feed)
    }

    pub fn sample_rate_hz(&self) -> u32 {
        match self {
            DeckDecoder::Symphonia(d) => d.info().sample_rate_hz,
            DeckDecoder::ExternalPcm(f) => f
                .state
                .0
                .lock()
                .map(|s| s.sample_rate_hz)
                .unwrap_or(48_000),
        }
    }

    pub fn duration_ms(&self) -> Option<u64> {
        match self {
            DeckDecoder::Symphonia(d) => d.info().duration_ms,
            DeckDecoder::ExternalPcm(_) => None,
        }
    }

    pub fn decode_next(&mut self, out_stereo_f32: &mut Vec<f32>) -> DecodePacketResult {
        match self {
            DeckDecoder::Symphonia(d) => d.decode_next_packet(out_stereo_f32),
            DeckDecoder::ExternalPcm(feed) => match feed.pop_stereo_f32(out_stereo_f32) {
                ExternalPopResult::Frames {
                    sample_rate_hz,
                    frames,
                } => DecodePacketResult::DecodedFrames {
                    sample_rate_hz,
                    frames,
                },
                ExternalPopResult::EndOfStream => DecodePacketResult::EndOfStream,
            },
        }
    }

    pub fn seek_ms(&mut self, pos_ms: u64) -> Result<u64, String> {
        match self {
            DeckDecoder::Symphonia(d) => d.seek_ms(pos_ms),
            DeckDecoder::ExternalPcm(feed) => {
                feed.clear();
                Err("External PCM deck requires Kotlin MediaCodec seek".to_string())
            }
        }
    }
}
