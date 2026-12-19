use std::cell::UnsafeCell;
use std::io::{self, Read, Seek, SeekFrom};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

const DEFAULT_MAX_BUFFER_BYTES: usize = 8 * 1024 * 1024; // 8 MiB sliding cap
const RETAIN_BEHIND_BYTES: usize = 2 * 1024 * 1024; // keep up to 2 MiB behind cursor for quick back-seeks
const WAIT_POLL_INTERVAL: Duration = Duration::from_millis(50);
const DEFAULT_READ_STALL_TIMEOUT: Duration = Duration::from_secs(12);
const DEFAULT_APPEND_WAIT_TIMEOUT: Duration = Duration::from_secs(8);

/// Lock-free single-producer single-consumer (SPSC) ring buffer for wait-free audio callback I/O.
pub struct SpscRingBuffer<T: Copy + Default> {
    buf: Box<[UnsafeCell<T>]>,
    mask: usize,
    head: AtomicUsize, // write index
    tail: AtomicUsize, // read index
}

// SAFETY: Enforced by SPSC protocol: only producer mutates `head` slot, only consumer mutates `tail` slot.
unsafe impl<T: Copy + Default + Send> Send for SpscRingBuffer<T> {}
unsafe impl<T: Copy + Default + Send> Sync for SpscRingBuffer<T> {}

impl<T: Copy + Default> SpscRingBuffer<T> {
    pub fn with_capacity_pow2(min_capacity: usize) -> Self {
        let cap = min_capacity.max(16).next_power_of_two();
        let mut v = Vec::with_capacity(cap);
        for _ in 0..cap {
            v.push(UnsafeCell::new(T::default()));
        }
        Self {
            buf: v.into_boxed_slice(),
            mask: cap - 1,
            head: AtomicUsize::new(0),
            tail: AtomicUsize::new(0),
        }
    }

    pub fn capacity(&self) -> usize {
        self.mask + 1
    }

    pub fn usable_capacity(&self) -> usize {
        self.mask
    }

    pub fn available_read(&self) -> usize {
        let head = self.head.load(Ordering::Acquire);
        let tail = self.tail.load(Ordering::Acquire);
        head.wrapping_sub(tail) & self.mask
    }

    pub fn available_write(&self) -> usize {
        self.mask - self.available_read()
    }

    pub fn clear(&self) {
        let head = self.head.load(Ordering::Acquire);
        self.tail.store(head, Ordering::Release);
    }

    pub fn push_slice(&self, src: &[T]) -> usize {
        let head = self.head.load(Ordering::Relaxed);
        let tail = self.tail.load(Ordering::Acquire);
        let used = head.wrapping_sub(tail) & self.mask;
        let free = self.mask - used;
        let to_write = src.len().min(free);
        if to_write == 0 {
            return 0;
        }
        for (i, &val) in src[..to_write].iter().enumerate() {
            let idx = (head + i) & self.mask;
            // SAFETY: slot `idx` is outside `[tail, head)` so consumer will not read it before `head` release.
            unsafe {
                *self.buf[idx].get() = val;
            }
        }
        self.head
            .store((head + to_write) & self.mask, Ordering::Release);
        to_write
    }

    pub fn pop_slice(&self, dst: &mut [T]) -> usize {
        let tail = self.tail.load(Ordering::Relaxed);
        let head = self.head.load(Ordering::Acquire);
        let avail = head.wrapping_sub(tail) & self.mask;
        let to_read = dst.len().min(avail);
        if to_read == 0 {
            return 0;
        }
        for (i, slot) in dst[..to_read].iter_mut().enumerate() {
            let idx = (tail + i) & self.mask;
            // SAFETY: slot `idx` is within `[tail, head)` so producer will not overwrite it before `tail` release.
            *slot = unsafe { *self.buf[idx].get() };
        }
        self.tail
            .store((tail + to_read) & self.mask, Ordering::Release);
        to_read
    }
}

#[derive(Debug)]
struct StreamBufferState {
    data: Vec<u8>,
    base_offset: u64,
    finished: bool,
    cancelled: bool,
    total_len: Option<u64>,
    max_buffer_bytes: usize,
    retain_behind_bytes: usize,
}

impl StreamBufferState {
    fn end_offset(&self) -> u64 {
        self.base_offset + self.data.len() as u64
    }

    fn trim_consumed_prefix(&mut self, reader_cursor: u64) {
        if self.data.is_empty() {
            return;
        }
        let safe_keep_from = reader_cursor.saturating_sub(self.retain_behind_bytes as u64);
        if safe_keep_from <= self.base_offset {
            return;
        }
        let drop_bytes = (safe_keep_from - self.base_offset)
            .min(self.data.len() as u64) as usize;
        if drop_bytes > 0 {
            self.data.drain(0..drop_bytes);
            self.base_offset += drop_bytes as u64;
        }
    }
}

/// Thread-safe bounded sliding-window byte stream buffer shared between the Kotlin
/// OkHttp/Telegram/SAF chunk feeder and the Rust decode thread (`MediaSource` + timed `Read`).
#[derive(Clone)]
pub struct SharedStreamBuffer {
    inner: Arc<(Mutex<StreamBufferState>, Condvar)>,
    read_pos: Arc<AtomicU64>,
    closed: Arc<AtomicBool>,
    read_stall_timeout: Duration,
}

impl SharedStreamBuffer {
    pub fn new(total_len: Option<u64>) -> Self {
        Self::with_limits(
            total_len,
            DEFAULT_MAX_BUFFER_BYTES,
            RETAIN_BEHIND_BYTES,
            DEFAULT_READ_STALL_TIMEOUT,
        )
    }

    pub fn with_limits(
        total_len: Option<u64>,
        max_buffer_bytes: usize,
        retain_behind_bytes: usize,
        read_stall_timeout: Duration,
    ) -> Self {
        let cap = max_buffer_bytes.max(1024);
        let retain = retain_behind_bytes.min(cap / 2);
        Self {
            inner: Arc::new((
                Mutex::new(StreamBufferState {
                    data: Vec::with_capacity(cap.min(256 * 1024)),
                    base_offset: 0,
                    finished: false,
                    cancelled: false,
                    total_len,
                    max_buffer_bytes: cap,
                    retain_behind_bytes: retain,
                }),
                Condvar::new(),
            )),
            read_pos: Arc::new(AtomicU64::new(0)),
            closed: Arc::new(AtomicBool::new(false)),
            read_stall_timeout,
        }
    }

    /// Appends bytes with bounded sliding-window trimming and timeout-guarded backpressure.
    /// Returns `false` if the stream was cancelled/closed or timed out waiting for reader progress.
    pub fn append_bytes(&self, bytes: &[u8]) -> bool {
        if bytes.is_empty() {
            return !self.closed.load(Ordering::Acquire);
        }
        if self.closed.load(Ordering::Acquire) {
            return false;
        }
        let (lock, cv) = &*self.inner;
        let Ok(mut state) = lock.lock() else {
            return false;
        };

        let mut offset = 0usize;
        let deadline = Instant::now() + DEFAULT_APPEND_WAIT_TIMEOUT;
        while offset < bytes.len() {
            if state.cancelled || self.closed.load(Ordering::Acquire) {
                return false;
            }
            let cursor = self.read_pos.load(Ordering::Acquire);
            if state.data.len() >= state.max_buffer_bytes {
                state.trim_consumed_prefix(cursor);
            }
            let avail_space = state.max_buffer_bytes.saturating_sub(state.data.len());
            if avail_space > 0 {
                let to_copy = (bytes.len() - offset).min(avail_space);
                state.data.extend_from_slice(&bytes[offset..offset + to_copy]);
                offset += to_copy;
                cv.notify_all();
                continue;
            }
            let now = Instant::now();
            if now >= deadline {
                return false;
            }
            let wait_for = WAIT_POLL_INTERVAL.min(deadline.saturating_duration_since(now));
            match cv.wait_timeout(state, wait_for) {
                Ok((next, _)) => state = next,
                Err(_) => return false,
            }
        }
        true
    }

    pub fn mark_eof(&self) {
        let (lock, cv) = &*self.inner;
        if let Ok(mut state) = lock.lock() {
            state.finished = true;
            if state.total_len.is_none() {
                state.total_len = Some(state.end_offset());
            }
            cv.notify_all();
        }
    }

    pub fn cancel(&self) {
        self.closed.store(true, Ordering::Release);
        let (lock, cv) = &*self.inner;
        if let Ok(mut state) = lock.lock() {
            state.cancelled = true;
            cv.notify_all();
        }
    }

    pub fn is_cancelled(&self) -> bool {
        self.closed.load(Ordering::Acquire)
    }

    #[allow(dead_code)]
    pub fn buffered_bytes(&self) -> usize {
        let (lock, _) = &*self.inner;
        lock.lock().map(|s| s.data.len()).unwrap_or(0)
    }

    pub fn total_len(&self) -> Option<u64> {
        let (lock, _) = &*self.inner;
        lock.lock().ok().and_then(|s| s.total_len)
    }

    pub fn base_offset(&self) -> u64 {
        let (lock, _) = &*self.inner;
        lock.lock().map(|s| s.base_offset).unwrap_or(0)
    }
}

pub struct SharedStreamReader {
    buf: SharedStreamBuffer,
    cursor: u64,
}

impl SharedStreamReader {
    pub fn new(buf: SharedStreamBuffer) -> Self {
        Self { buf, cursor: 0 }
    }
}

impl Read for SharedStreamReader {
    fn read(&mut self, dst: &mut [u8]) -> io::Result<usize> {
        if dst.is_empty() {
            return Ok(0);
        }
        let (lock, cv) = &*self.buf.inner;
        let mut guard = lock
            .lock()
            .map_err(|_| io::Error::other("stream lock poisoned"))?;
        let deadline = Instant::now() + self.buf.read_stall_timeout;

        loop {
            if guard.cancelled || self.buf.closed.load(Ordering::Acquire) {
                return Err(io::Error::new(io::ErrorKind::BrokenPipe, "stream cancelled"));
            }
            let end_offset = guard.end_offset();
            if self.cursor < guard.base_offset {
                return Err(io::Error::new(
                    io::ErrorKind::UnexpectedEof,
                    "stream cursor fell behind trimmed window",
                ));
            }
            if self.cursor < end_offset {
                let local_pos = (self.cursor - guard.base_offset) as usize;
                let avail = guard.data.len() - local_pos;
                let n = dst.len().min(avail);
                dst[..n].copy_from_slice(&guard.data[local_pos..local_pos + n]);
                self.cursor += n as u64;
                self.buf.read_pos.store(self.cursor, Ordering::Release);
                if guard.data.len() >= guard.max_buffer_bytes / 2 {
                    guard.trim_consumed_prefix(self.cursor);
                }
                cv.notify_all();
                return Ok(n);
            }
            if guard.finished {
                return Ok(0);
            }
            let now = Instant::now();
            if now >= deadline {
                return Err(io::Error::new(
                    io::ErrorKind::TimedOut,
                    "stream read timed out waiting for data",
                ));
            }
            let wait_for = WAIT_POLL_INTERVAL.min(deadline.saturating_duration_since(now));
            let (next, _) = cv
                .wait_timeout(guard, wait_for)
                .map_err(|_| io::Error::other("stream condvar poisoned"))?;
            guard = next;
        }
    }
}

impl Seek for SharedStreamReader {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        let (lock, cv) = &*self.buf.inner;
        let guard = lock
            .lock()
            .map_err(|_| io::Error::other("stream lock poisoned"))?;
        let end_offset = guard.end_offset();
        let current_len = guard.total_len.unwrap_or(end_offset) as i64;
        let next = match pos {
            SeekFrom::Start(off) => off as i64,
            SeekFrom::Current(delta) => self.cursor as i64 + delta,
            SeekFrom::End(delta) => current_len + delta,
        };
        if next < 0 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "negative seek position",
            ));
        }
        let next_u64 = next as u64;
        if next_u64 < guard.base_offset {
            return Err(io::Error::new(
                io::ErrorKind::WouldBlock,
                "seek target evicted from sliding window",
            ));
        }
        if next_u64 <= end_offset || (guard.finished && next_u64 >= guard.base_offset) {
            self.cursor = next_u64.min(end_offset);
            self.buf.read_pos.store(self.cursor, Ordering::Release);
            cv.notify_all();
            return Ok(self.cursor);
        }
        Err(io::Error::new(
            io::ErrorKind::WouldBlock,
            "seek target not yet buffered",
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::thread;

    #[test]
    fn spsc_ring_buffer_preserves_order_across_wrap() {
        let ring = SpscRingBuffer::<i16>::with_capacity_pow2(16);
        assert_eq!(ring.capacity(), 16);
        assert_eq!(ring.usable_capacity(), 15);

        let batch1: [i16; 10] = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10];
        assert_eq!(ring.push_slice(&batch1), 10);
        let mut out1 = [0i16; 6];
        assert_eq!(ring.pop_slice(&mut out1), 6);
        assert_eq!(out1, [1, 2, 3, 4, 5, 6]);

        let batch2: [i16; 12] = [11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22];
        assert_eq!(ring.push_slice(&batch2), 11);
        let mut out2 = [0i16; 15];
        assert_eq!(ring.pop_slice(&mut out2), 15);
        assert_eq!(
            out2,
            [7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21]
        );
        assert_eq!(ring.available_read(), 0);
    }

    #[test]
    fn shared_stream_buffer_streams_and_seeks() {
        let buf = SharedStreamBuffer::new(Some(10));
        let mut reader = SharedStreamReader::new(buf.clone());
        assert!(buf.append_bytes(b"hello"));
        assert!(buf.append_bytes(b"world"));
        buf.mark_eof();

        let mut dst = [0u8; 5];
        assert_eq!(reader.read(&mut dst).unwrap(), 5);
        assert_eq!(&dst, b"hello");

        reader.seek(SeekFrom::Start(3)).unwrap();
        let mut rem = Vec::new();
        reader.read_to_end(&mut rem).unwrap();
        assert_eq!(rem, b"loworld");
    }

    #[test]
    fn shared_stream_buffer_cancel_unblocks_blocked_reader() {
        let buf = SharedStreamBuffer::with_limits(None, 4096, 1024, Duration::from_secs(5));
        let mut reader = SharedStreamReader::new(buf.clone());
        let handle = thread::spawn(move || {
            let mut dst = [0u8; 16];
            reader.read(&mut dst)
        });
        thread::sleep(Duration::from_millis(25));
        buf.cancel();
        let err = handle.join().unwrap().unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::BrokenPipe);
    }

    #[test]
    fn shared_stream_buffer_times_out_when_stalled() {
        let buf = SharedStreamBuffer::with_limits(None, 4096, 1024, Duration::from_millis(120));
        let mut reader = SharedStreamReader::new(buf);
        let mut dst = [0u8; 16];
        let err = reader.read(&mut dst).unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::TimedOut);
    }

    #[test]
    fn shared_stream_buffer_trims_consumed_prefix_under_cap() {
        let buf = SharedStreamBuffer::with_limits(Some(8192), 1024, 256, Duration::from_secs(2));
        let mut reader = SharedStreamReader::new(buf.clone());
        let chunk = vec![0xABu8; 512];
        assert!(buf.append_bytes(&chunk));
        let mut out = vec![0u8; 512];
        assert_eq!(reader.read(&mut out).unwrap(), 512);
        assert!(buf.append_bytes(&chunk));
        assert_eq!(reader.read(&mut out).unwrap(), 512);
        assert!(buf.append_bytes(&chunk));
        assert_eq!(reader.read(&mut out).unwrap(), 512);
        assert!(buf.buffered_bytes() <= 1024);
        assert!(buf.base_offset() > 0);
    }
}
