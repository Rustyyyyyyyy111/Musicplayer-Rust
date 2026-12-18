use sha2::{Digest, Sha256};
use std::fs::File;
use std::io::{BufReader, Read};
use std::path::Path;

use crate::error::RustCoreError;

const HEX_CHARS: &[u8; 16] = b"0123456789abcdef";

pub fn compute_sha256_file<P: AsRef<Path>>(path: P) -> Result<String, RustCoreError> {
    let file = File::open(path.as_ref()).map_err(|e| RustCoreError::IoError(e.to_string()))?;
    let mut reader = BufReader::with_capacity(64 * 1024, file);
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = reader
            .read(&mut buf)
            .map_err(|e| RustCoreError::IoError(e.to_string()))?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    let digest = hasher.finalize();
    let mut hex = String::with_capacity(64);
    for b in digest {
        hex.push(HEX_CHARS[(b >> 4) as usize] as char);
        hex.push(HEX_CHARS[(b & 0x0F) as usize] as char);
    }
    Ok(hex)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn sha256_matches_known_vector() {
        let tmp = std::env::temp_dir().join("musicplayer_rust_sha256_test.bin");
        {
            let mut f = File::create(&tmp).unwrap();
            f.write_all(b"abc").unwrap();
        }
        let got = compute_sha256_file(&tmp).unwrap();
        let _ = std::fs::remove_file(&tmp);
        assert_eq!(
            got,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }
}
