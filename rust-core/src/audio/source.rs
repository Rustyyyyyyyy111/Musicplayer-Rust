use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};

use symphonia::core::io::MediaSource;

use crate::audio::buffering::{SharedStreamBuffer, SharedStreamReader};

/// Unified Symphonia `MediaSource` backed either by a seekable local `File`
/// or a non-blocking/blocking progressive `SharedStreamBuffer` fed from Kotlin.
pub enum DeckMediaSource {
    File {
        file: File,
        len: Option<u64>,
    },
    Stream {
        reader: SharedStreamReader,
        buffer: SharedStreamBuffer,
    },
}

impl DeckMediaSource {
    pub fn from_file(file: File) -> Self {
        let len = file.metadata().ok().map(|m| m.len());
        Self::File { file, len }
    }

    pub fn from_stream(buffer: SharedStreamBuffer) -> Self {
        let reader = SharedStreamReader::new(buffer.clone());
        Self::Stream { reader, buffer }
    }
}

impl Read for DeckMediaSource {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        match self {
            DeckMediaSource::File { file, .. } => file.read(buf),
            DeckMediaSource::Stream { reader, .. } => reader.read(buf),
        }
    }
}

impl Seek for DeckMediaSource {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        match self {
            DeckMediaSource::File { file, .. } => file.seek(pos),
            DeckMediaSource::Stream { reader, .. } => reader.seek(pos),
        }
    }
}

impl MediaSource for DeckMediaSource {
    fn is_seekable(&self) -> bool {
        match self {
            DeckMediaSource::File { .. } => true,
            // Progressive streams stay forward-only while downloading so Symphonia does not stall probing trailing tags.
            DeckMediaSource::Stream { .. } => false,
        }
    }

    fn byte_len(&self) -> Option<u64> {
        match self {
            DeckMediaSource::File { len, .. } => *len,
            DeckMediaSource::Stream { buffer, .. } => buffer.total_len(),
        }
    }
}
