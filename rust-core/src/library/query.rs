use crate::error::RustCoreError;
use crate::library::duplicate::{write_u32, BinReader};
use crate::library::vietnamese_normalize;

#[derive(Debug, Clone)]
pub struct QueryTrackEntry {
    pub index: u32,
    pub source_ordinal: i32,
    pub genre_ordinal: i32,
    pub search_blob: String,
}

pub struct LibraryQueryRequest {
    pub filter_source: i32, // -1 = all
    pub filter_genre: i32,  // -1 = all
    pub query: String,
    pub tracks: Vec<QueryTrackEntry>,
}

/// Evaluates batched Vietnamese-normalized search & source/genre filtering, returning matching indices.
pub fn query_tracks(req: &LibraryQueryRequest) -> Vec<u32> {
    let norm_query = vietnamese_normalize(&req.query);
    let mut matched = Vec::with_capacity(req.tracks.len().min(512));

    for entry in &req.tracks {
        if req.filter_source >= 0 && entry.source_ordinal != req.filter_source {
            continue;
        }
        if req.filter_genre >= 0 && entry.genre_ordinal != req.filter_genre {
            continue;
        }
        if !norm_query.is_empty() {
            let norm_blob = vietnamese_normalize(&entry.search_blob);
            if !norm_blob.contains(&norm_query) {
                continue;
            }
        }
        matched.push(entry.index);
    }
    matched
}

pub fn decode_query_request(bytes: &[u8]) -> Result<LibraryQueryRequest, RustCoreError> {
    let mut r = BinReader::new(bytes);
    let filter_source = r.read_i32()?;
    let filter_genre = r.read_i32()?;
    let query = r.read_str()?;
    let count = r.read_u32()? as usize;
    if count > 200_000 {
        return Err(RustCoreError::InvalidPayload(format!(
            "Track count too large: {count}"
        )));
    }
    let mut tracks = Vec::with_capacity(count);
    for _ in 0..count {
        let index = r.read_u32()?;
        let source_ordinal = r.read_i32()?;
        let genre_ordinal = r.read_i32()?;
        let search_blob = r.read_str()?;
        tracks.push(QueryTrackEntry {
            index,
            source_ordinal,
            genre_ordinal,
            search_blob,
        });
    }
    Ok(LibraryQueryRequest {
        filter_source,
        filter_genre,
        query,
        tracks,
    })
}

pub fn encode_query_response(indices: &[u32]) -> Vec<u8> {
    let mut out = Vec::with_capacity(indices.len() * 4 + 4);
    write_u32(&mut out, indices.len() as u32);
    for &idx in indices {
        write_u32(&mut out, idx);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vietnamese_batch_query_filters_by_source_genre_and_diacritics() {
        let req = LibraryQueryRequest {
            filter_source: 2,
            filter_genre: -1,
            query: "cho em".to_string(),
            tracks: vec![
                QueryTrackEntry {
                    index: 0,
                    source_ordinal: 2,
                    genre_ordinal: 1,
                    search_blob: "Chờ Em Trong Đêm Sơn Tùng".to_string(),
                },
                QueryTrackEntry {
                    index: 1,
                    source_ordinal: 0,
                    genre_ordinal: 1,
                    search_blob: "Chờ Em".to_string(),
                },
            ],
        };
        assert_eq!(query_tracks(&req), vec![0]);
    }
}
