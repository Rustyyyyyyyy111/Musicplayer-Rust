use std::cell::UnsafeCell;
use std::io::{self, Read, Seek, SeekFrom};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex};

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
    finished: bool,
    cancelled: bool,
    total_len: Option<u64>,
}

/// Thread-safe growable/bounded byte stream buffer shared between Kotlin HTTP/Telegram/SAF chunk feeder
/// and the Rust decode thread (`MediaSource` + blocking `Read`).
#[derive(Clone)]
pub struct SharedStreamBuffer {
    inner: Arc<(Mutex<StreamBufferState>, Condvar)>,
    read_pos: Arc<AtomicU64>,
    closed: Arc<AtomicBool>,
}

impl SharedStreamBuffer {
    pub fn new(total_len: Option<u64>) -> Self {
        Self {
            inner: Arc::new((
                Mutex::new(StreamBufferState {
                    data: Vec::with_capacity(256 * 1024),
                    finished: false,
                    cancelled: false,
                    total_len,
                }),
                Condvar::new(),
            )),
            read_pos: Arc::new(AtomicU64::new(0)),
            closed: Arc::new(AtomicBool::new(false)),
        }
    }

    pub fn append_bytes(&self, bytes: &[u8]) {
        if bytes.is_empty() || self.closed.load(Ordering::Acquire) {
            return;
        }
        let (lock, cv) = &*self.inner;
        if let Ok(mut state) = lock.lock() {
            if !state.cancelled {
                state.data.extend_from_slice(bytes);
                cv.notify_all();
            }
        }
    }

    pub fn mark_eof(&self) {
        let (lock, cv) = &*self.inner;
        if let Ok(mut state) = lock.lock() {
            state.finished = true;
            if state.total_len.is_none() {
                state.total_len = Some(state.data.len() as u64);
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

    #[allow(dead_code)]
    pub fn buffered_bytes(&self) -> usize {
        let (lock, _) = &*self.inner;
        lock.lock().map(|s| s.data.len()).unwrap_or(0)
    }

    pub fn total_len(&self) -> Option<u64> {
        let (lock, _) = &*self.inner;
        lock.lock().ok().and_then(|s| s.total_len)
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
        loop {
            if guard.cancelled {
                return Err(io::Error::new(io::ErrorKind::BrokenPipe, "stream cancelled"));
            }
            let pos = self.cursor as usize;
            if pos < guard.data.len() {
                let avail = guard.data.len() - pos;
                let n = dst.len().min(avail);
                dst[..n].copy_from_slice(&guard.data[pos..pos + n]);
                self.cursor += n as u64;
                self.buf.read_pos.store(self.cursor, Ordering::Relaxed);
                return Ok(n);
            }
            if guard.finished {
                return Ok(0);
            }
            guard = cv
                .wait(guard)
                .map_err(|_| io::Error::other("stream condvar poisoned"))?;
        }
    }
}

impl Seek for SharedStreamReader {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        let (lock, _) = &*self.buf.inner;
        let guard = lock
            .lock()
            .map_err(|_| io::Error::other("stream lock poisoned"))?;
        let current_len = guard.total_len.unwrap_or(guard.data.len() as u64) as i64;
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
        if next_u64 <= guard.data.len() as u64 || guard.finished {
            self.cursor = next_u64.min(guard.data.len() as u64);
            self.buf.read_pos.store(self.cursor, Ordering::Relaxed);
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
        // Usable = 15, currently 4 elements inside => 11 free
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
        buf.append_bytes(b"hello");
        buf.append_bytes(b"world");
        buf.mark_eof();

        let mut dst = [0u8; 5];
        assert_eq!(reader.read(&mut dst).unwrap(), 5);
        assert_eq!(&dst, b"hello");

        reader.seek(SeekFrom::Start(3)).unwrap();
        let mut rem = Vec::new();
        reader.read_to_end(&mut rem).unwrap();
        assert_eq!(rem, b"loworld");
    }
}
