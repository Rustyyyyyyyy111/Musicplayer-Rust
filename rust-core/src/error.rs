use std::fmt;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RustCoreError {
    InvalidHandle(i64),
    InvalidBuffer(String),
    InvalidPayload(String),
    IoError(String),
    InternalPanic(String),
}

impl fmt::Display for RustCoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            RustCoreError::InvalidHandle(id) => write!(f, "Invalid native processor handle: {id}"),
            RustCoreError::InvalidBuffer(msg) => write!(f, "Invalid DirectByteBuffer: {msg}"),
            RustCoreError::InvalidPayload(msg) => write!(f, "Invalid binary payload: {msg}"),
            RustCoreError::IoError(msg) => write!(f, "I/O error: {msg}"),
            RustCoreError::InternalPanic(msg) => write!(f, "Native panic recovered: {msg}"),
        }
    }
}

impl std::error::Error for RustCoreError {}
