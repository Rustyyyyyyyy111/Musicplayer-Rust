use std::fmt;
use std::io::ErrorKind;

use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{CodecType, Decoder, DecoderOptions, CODEC_TYPE_NULL, CODEC_TYPE_OPUS};
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::Time;

use crate::audio::format::normalize_to_stereo_f32;

#[derive(Debug, Clone)]
pub struct SymphoniaStreamInfo {
    pub sample_rate_hz: u32,
    pub channels: usize,
    pub duration_ms: Option<u64>,
    #[allow(dead_code)]
    pub codec_type: CodecType,
}

pub enum CodecOpenOutcome {
    Ready(Box<SymphoniaDeckDecoder>),
    NeedsExternalFallback(String),
}

impl fmt::Debug for CodecOpenOutcome {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CodecOpenOutcome::Ready(decoder) => f.debug_tuple("Ready").field(decoder).finish(),
            CodecOpenOutcome::NeedsExternalFallback(reason) => {
                f.debug_tuple("NeedsExternalFallback").field(reason).finish()
            }
        }
    }
}

pub enum DecodePacketResult {
    DecodedFrames {
        sample_rate_hz: u32,
        frames: usize,
    },
    EndOfStream,
    NeedsExternalFallback(String),
}

pub struct SymphoniaDeckDecoder {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    sample_buf: Option<SampleBuffer<f32>>,
    last_cap: usize,
    last_rate: u32,
    last_ch: usize,
    info: SymphoniaStreamInfo,
    is_seekable: bool,
}

impl fmt::Debug for SymphoniaDeckDecoder {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("SymphoniaDeckDecoder")
            .field("track_id", &self.track_id)
            .field("info", &self.info)
            .field("is_seekable", &self.is_seekable)
            .finish_non_exhaustive()
    }
}

impl SymphoniaDeckDecoder {
    pub fn open(source: Box<dyn MediaSource>, extension_hint: &str) -> CodecOpenOutcome {
        let seekable = source.is_seekable();
        let mss = MediaSourceStream::new(source, Default::default());
        let mut hint = Hint::new();
        let trimmed = extension_hint.trim().trim_start_matches('.');
        if !trimmed.is_empty() {
            hint.with_extension(trimmed);
        }

        let probed = match symphonia::default::get_probe().format(
            &hint,
            mss,
            &FormatOptions {
                enable_gapless: true,
                ..Default::default()
            },
            &MetadataOptions::default(),
        ) {
            Ok(p) => p,
            Err(err) => {
                return CodecOpenOutcome::NeedsExternalFallback(format!(
                    "Probe unsupported or incomplete: {err}"
                ));
            }
        };

        let format = probed.format;
        let selected_track = format
            .default_track()
            .filter(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .or_else(|| {
                format
                    .tracks()
                    .iter()
                    .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            });

        let Some(track) = selected_track else {
            return CodecOpenOutcome::NeedsExternalFallback(
                "No decodable audio track found".to_string(),
            );
        };

        let track_id = track.id;
        let codec_type = track.codec_params.codec;
        if codec_type == CODEC_TYPE_OPUS {
            return CodecOpenOutcome::NeedsExternalFallback(
                "Opus routed to Android MediaCodec fallback".to_string(),
            );
        }

        let sample_rate_hz = track.codec_params.sample_rate.unwrap_or(44_100).max(8_000);
        let channels = track
            .codec_params
            .channels
            .map(|c| c.count())
            .unwrap_or(2)
            .max(1);

        let duration_ms = match (track.codec_params.n_frames, track.codec_params.time_base) {
            (Some(frames), Some(tb)) => {
                let t = tb.calc_time(frames);
                Some(t.seconds.saturating_mul(1000) + (t.frac * 1000.0).round() as u64)
            }
            (Some(frames), None) => Some(frames.saturating_mul(1000) / (sample_rate_hz as u64)),
            _ => None,
        };

        let decoder = match symphonia::default::get_codecs()
            .make(&track.codec_params, &DecoderOptions::default())
        {
            Ok(dec) => dec,
            Err(err) => {
                return CodecOpenOutcome::NeedsExternalFallback(format!(
                    "Codec requires MediaCodec fallback: {err}"
                ));
            }
        };

        CodecOpenOutcome::Ready(Box::new(Self {
            format,
            decoder,
            track_id,
            sample_buf: None,
            last_cap: 0,
            last_rate: sample_rate_hz,
            last_ch: channels,
            info: SymphoniaStreamInfo {
                sample_rate_hz,
                channels,
                duration_ms,
                codec_type,
            },
            is_seekable: seekable,
        }))
    }

    pub fn info(&self) -> &SymphoniaStreamInfo {
        &self.info
    }

    pub fn is_seekable(&self) -> bool {
        self.is_seekable
    }

    pub fn seek_ms(&mut self, position_ms: u64) -> Result<u64, String> {
        if !self.is_seekable {
            return Err("Stream source is not seekable".to_string());
        }
        let secs = position_ms / 1000;
        let frac = (position_ms % 1000) as f64 / 1000.0;
        let target = SeekTo::Time {
            time: Time::new(secs, frac),
            track_id: Some(self.track_id),
        };
        let seeked = self
            .format
            .seek(SeekMode::Accurate, target)
            .map_err(|e| format!("Seek failed: {e}"))?;
        self.decoder.reset();
        if let Some(tb) = self
            .format
            .tracks()
            .iter()
            .find(|t| t.id == self.track_id)
            .and_then(|t| t.codec_params.time_base)
        {
            let t = tb.calc_time(seeked.actual_ts);
            Ok(t.seconds.saturating_mul(1000) + (t.frac * 1000.0).round() as u64)
        } else {
            Ok(position_ms)
        }
    }

    /// Decodes the next audio packet into `out_stereo_f32`.
    pub fn decode_next_packet(&mut self, out_stereo_f32: &mut Vec<f32>) -> DecodePacketResult {
        out_stereo_f32.clear();
        loop {
            let packet = match self.format.next_packet() {
                Ok(pkt) => pkt,
                Err(SymphoniaError::IoError(err)) if err.kind() == ErrorKind::UnexpectedEof => {
                    return DecodePacketResult::EndOfStream;
                }
                Err(SymphoniaError::ResetRequired) => {
                    self.decoder.reset();
                    continue;
                }
                Err(err) => {
                    return DecodePacketResult::NeedsExternalFallback(format!(
                        "Packet read failed: {err}"
                    ));
                }
            };

            if packet.track_id() != self.track_id {
                continue;
            }

            match self.decoder.decode(&packet) {
                Ok(decoded) => {
                    let frames = decoded.frames();
                    if frames == 0 {
                        continue;
                    }
                    let spec = *decoded.spec();
                    let cap = decoded.capacity();
                    let ch = spec.channels.count().max(1);
                    let sr = spec.rate.max(8_000);

                    let needs_realloc = self.sample_buf.is_none()
                        || self.last_cap < cap
                        || self.last_rate != sr
                        || self.last_ch != ch;
                    if needs_realloc {
                        self.sample_buf = Some(SampleBuffer::<f32>::new(cap as u64, spec));
                        self.last_cap = cap;
                        self.last_rate = sr;
                        self.last_ch = ch;
                        self.info.sample_rate_hz = sr;
                        self.info.channels = ch;
                    }

                    if let Some(ref mut sb) = self.sample_buf {
                        sb.copy_interleaved_ref(decoded);
                        normalize_to_stereo_f32(sb.samples(), ch, out_stereo_f32);
                        return DecodePacketResult::DecodedFrames {
                            sample_rate_hz: sr,
                            frames: out_stereo_f32.len() / 2,
                        };
                    }
                }
                Err(SymphoniaError::DecodeError(_)) => {
                    // Skip corrupt frame in stream cleanly rather than aborting playback
                    continue;
                }
                Err(SymphoniaError::ResetRequired) => {
                    self.decoder.reset();
                    continue;
                }
                Err(SymphoniaError::IoError(err)) if err.kind() == ErrorKind::UnexpectedEof => {
                    return DecodePacketResult::EndOfStream;
                }
                Err(err) => {
                    return DecodePacketResult::NeedsExternalFallback(format!(
                        "Decode error: {err}"
                    ));
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn make_pcm16_wav(sample_rate: u32, channels: u16, frames: usize) -> Vec<u8> {
        let data_bytes = (frames * (channels as usize) * 2) as u32;
        let byte_rate = sample_rate * (channels as u32) * 2;
        let block_align = channels * 2;
        let mut out = Vec::with_capacity(44 + data_bytes as usize);
        out.extend_from_slice(b"RIFF");
        out.extend_from_slice(&(36 + data_bytes).to_le_bytes());
        out.extend_from_slice(b"WAVE");
        out.extend_from_slice(b"fmt ");
        out.extend_from_slice(&16u32.to_le_bytes());
        out.extend_from_slice(&1u16.to_le_bytes()); // PCM
        out.extend_from_slice(&channels.to_le_bytes());
        out.extend_from_slice(&sample_rate.to_le_bytes());
        out.extend_from_slice(&byte_rate.to_le_bytes());
        out.extend_from_slice(&block_align.to_le_bytes());
        out.extend_from_slice(&16u16.to_le_bytes());
        out.extend_from_slice(b"data");
        out.extend_from_slice(&data_bytes.to_le_bytes());
        for i in 0..frames {
            let s = ((i as f32 * 0.05).sin() * 12000.0) as i16;
            for _ in 0..channels {
                out.extend_from_slice(&s.to_le_bytes());
            }
        }
        out
    }

    struct CursorMediaSource(Cursor<Vec<u8>>);

    impl std::io::Read for CursorMediaSource {
        fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
            self.0.read(buf)
        }
    }

    impl std::io::Seek for CursorMediaSource {
        fn seek(&mut self, pos: std::io::SeekFrom) -> std::io::Result<u64> {
            self.0.seek(pos)
        }
    }

    impl MediaSource for CursorMediaSource {
        fn is_seekable(&self) -> bool {
            true
        }
        fn byte_len(&self) -> Option<u64> {
            Some(self.0.get_ref().len() as u64)
        }
    }

    #[test]
    fn decodes_wav_round_trip_to_stereo_f32() {
        let wav = make_pcm16_wav(44_100, 2, 2048);
        let outcome = SymphoniaDeckDecoder::open(Box::new(CursorMediaSource(Cursor::new(wav))), "wav");
        let mut dec = match outcome {
            CodecOpenOutcome::Ready(d) => d,
            CodecOpenOutcome::NeedsExternalFallback(msg) => panic!("unexpected fallback: {msg}"),
        };
        assert_eq!(dec.info().sample_rate_hz, 44_100);
        let mut total_frames = 0usize;
        let mut buf = Vec::new();
        loop {
            match dec.decode_next_packet(&mut buf) {
                DecodePacketResult::DecodedFrames { frames, .. } => {
                    assert_eq!(buf.len(), frames * 2);
                    total_frames += frames;
                }
                DecodePacketResult::EndOfStream => break,
                DecodePacketResult::NeedsExternalFallback(e) => panic!("decode failed: {e}"),
            }
        }
        assert_eq!(total_frames, 2048);
    }
}
