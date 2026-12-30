use std::io::Read;
use std::time::{SystemTime, UNIX_EPOCH};

pub fn now_unix() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

/// 解析 query 字符串为键值对（支持 UTF-8 百分号编码）
pub fn parse_query(query: &str) -> Vec<(String, String)> {
    query.split('&').filter(|s| !s.is_empty()).filter_map(|pair| {
        let (k, v) = pair.split_once('=').unwrap_or((pair, ""));
        Some((percent_decode(k), percent_decode(v)))
    }).collect()
}

pub fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(h), Some(l)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((h << 4) | l);
                i += 3;
                continue;
            }
        }
        out.push(if bytes[i] == b'+' { b' ' } else { bytes[i] });
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

/// 读取字节流并限制最大长度，防止超大响应耗尽软路由内存
pub fn read_limited<R: Read>(reader: R, max_bytes: usize) -> std::io::Result<Vec<u8>> {
    let mut limited = reader.take(max_bytes as u64);
    let mut buf = Vec::new();
    limited.read_to_end(&mut buf)?;
    Ok(buf)
}

/// 上游内容可能是 gzip（0x1f 0x8b），自动解压；解压后同样限制最大解压体积防 zip bomb
pub fn maybe_gunzip(raw: &[u8], max_plain: usize) -> Result<Vec<u8>, String> {
    if raw.len() >= 2 && raw[0] == 0x1f && raw[1] == 0x8b {
        let gz = flate2::read::GzDecoder::new(&raw[..]);
        read_limited(gz, max_plain).map_err(|e| format!("gzip decode failed: {e}"))
    } else {
        Ok(raw.to_vec())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decode_utf8_query() {
        assert_eq!(percent_decode("%E5%A4%AE%E8%A7%86+CCTV"), "央视 CCTV");
    }

    #[test]
    fn gunzip_roundtrip() {
        use std::io::Write;
        let mut enc = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
        enc.write_all(b"hello epg").unwrap();
        let compressed = enc.finish().unwrap();
        assert_eq!(maybe_gunzip(&compressed, 1024).unwrap(), b"hello epg");
        assert_eq!(maybe_gunzip(b"plain", 1024).unwrap(), b"plain");
    }
}
