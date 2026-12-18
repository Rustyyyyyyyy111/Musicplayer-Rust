pub mod duplicate;
pub mod hash;
pub mod metadata;
pub mod query;

use unicode_normalization::UnicodeNormalization;

/// Normalizes Vietnamese text identically to `VietnameseTextNormalizer.normalize`:
/// NFD decompose -> strip combining diacritical marks (U+0300..=U+036F) ->
/// map đ/Đ -> d -> lowercase -> trim.
pub fn vietnamese_normalize(input: &str) -> String {
    if input.trim().is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(input.len());
    for ch in input.nfd() {
        let code = ch as u32;
        if (0x0300..=0x036F).contains(&code) {
            continue;
        }
        match ch {
            'đ' | 'Đ' => out.push('d'),
            _ => {
                for lc in ch.to_lowercase() {
                    out.push(lc);
                }
            }
        }
    }
    out.trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vietnamese_normalize_matches_kotlin_rules() {
        assert_eq!(
            vietnamese_normalize("Đêm Trăng Tình Yêu - Lệ Quyên"),
            "dem trang tinh yeu - le quyen"
        );
        assert_eq!(vietnamese_normalize("  Sơn Tùng M-TP  "), "son tung m-tp");
        assert_eq!(vietnamese_normalize("   "), "");
    }
}
