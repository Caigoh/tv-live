use crate::util;
use std::sync::mpsc;
use std::thread;
use std::time::Instant;

const MAX_SEG_BYTES: usize = 24 * 1024 * 1024;

#[derive(Clone)]
pub(crate) struct PlaylistSeg {
    pub(crate) url: String,
    pub(crate) duration: f64,
}

pub(crate) fn fetch_media_playlist(agent: &ureq::Agent, url: &str, quality: &str) -> Result<Vec<PlaylistSeg>, String> {
    let mut current = url.to_string();
    for _ in 0..3 {
        let resp = agent.get(&current).call().map_err(|e| format!("m3u8: {e}"))?;
        let final_url = resp.get_url().to_string();
        let raw = util::read_limited(resp.into_reader(), 2 * 1024 * 1024).map_err(|e| e.to_string())?;
        let text = String::from_utf8_lossy(&raw);
        if text.contains("#EXT-X-STREAM-INF") {
            current = choose_variant(&text, &final_url, quality)?;
            continue;
        }
        if text.contains("#EXT-X-KEY") && text.contains("METHOD=AES-128") {
            return Err("encrypted stream".into());
        }
        let segs = parse_media_playlist(&text, &final_url);
        if segs.is_empty() {
            return Err("empty playlist".into());
        }
        return Ok(segs);
    }
    Err("too many playlist redirects".into())
}

/// 主播放列表按清晰度偏好选流：uhd 选最高 BANDWIDTH，hd/sd 选最低（老电视硬解更稳）。
fn choose_variant(text: &str, base: &str, quality: &str) -> Result<String, String> {
    let lines: Vec<&str> = text.lines().map(|l| l.trim()).collect();
    let want_max = quality.eq_ignore_ascii_case("uhd");
    let mut best: Option<(u64, String)> = None;
    for (i, line) in lines.iter().enumerate() {
        if !line.starts_with("#EXT-X-STREAM-INF") { continue; }
        let bw = line
            .split(',')
            .find_map(|part| part.trim().split_once("BANDWIDTH=").map(|(_, v)| v))
            .and_then(|v| v.trim().parse::<u64>().ok())
            .unwrap_or(0);
        if let Some(uri) = lines.get(i + 1).filter(|l| !l.starts_with('#')) {
            let full = resolve_url(base, uri);
            let better = best.as_ref().map(|(b, _)| if want_max { bw > *b } else { bw < *b }).unwrap_or(true);
            if better { best = Some((bw, full)); }
        }
    }
    best.map(|(_, u)| u).ok_or_else(|| "no variant".to_string())
}

fn parse_media_playlist(text: &str, base: &str) -> Vec<PlaylistSeg> {
    let mut out = Vec::new();
    let mut pending: Option<f64> = None;
    for raw in text.lines() {
        let line = raw.trim();
        if line.is_empty() {
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXTINF:") {
            let dur = rest.split(',').next().unwrap_or("").trim().parse::<f64>().unwrap_or(0.0);
            pending = Some(dur);
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if let Some(dur) = pending.take() {
            out.push(PlaylistSeg { url: resolve_url(base, line), duration: dur });
        }
    }
    out
}

pub(crate) fn fetch_segment(agent: &ureq::Agent, url: &str) -> Result<Vec<u8>, String> {
    let resp = agent.get(url).call().map_err(|e| format!("seg: {e}"))?;
    let data = util::read_limited(resp.into_reader(), MAX_SEG_BYTES).map_err(|e| e.to_string())?;
    if data.is_empty() {
        return Err("empty segment".into());
    }
    Ok(data)
}

fn resolve_url(base: &str, rel: &str) -> String {
    if rel.starts_with("http://") || rel.starts_with("https://") {
        return rel.to_string();
    }
    if let Some(rest) = rel.strip_prefix("//") {
        let scheme = base.split_once("://").map(|(s, _)| s).unwrap_or("http");
        return format!("{}://{}", scheme, rest);
    }
    let scheme_end = base.find("://").map(|i| i + 3).unwrap_or(0);
    let host_end = base[scheme_end..].find('/').map(|i| scheme_end + i).unwrap_or(base.len());
    if rel.starts_with('/') {
        return format!("{}{}", &base[..host_end], rel);
    }
    let base_no_q = base.split('?').next().unwrap_or(base);
    let dir = base_no_q.rfind('/').map(|i| &base_no_q[..=i]).unwrap_or(base_no_q);
    format!("{}{}", dir, rel)
}

/// 冷启动首批切片并行拉取，返回结果保持播放列表原顺序。
pub(crate) fn fetch_segments_parallel(agent: &ureq::Agent, segs: &[PlaylistSeg]) -> Vec<(PlaylistSeg, Result<(Vec<u8>, f64), String>)> {
    if segs.len() <= 1 {
        return segs
            .iter()
            .cloned()
            .map(|sg| {
                let t0 = Instant::now();
                let res = fetch_segment(agent, &sg.url).map(|data| (data, t0.elapsed().as_secs_f64()));
                (sg, res)
            })
            .collect();
    }
    let (tx, rx) = mpsc::channel::<(usize, Result<(Vec<u8>, f64), String>)>();
    for (idx, sg) in segs.iter().enumerate() {
        let tx = tx.clone();
        let agent = agent.clone();
        let url = sg.url.clone();
        thread::spawn(move || {
            let t0 = Instant::now();
            let res = fetch_segment(&agent, &url).map(|data| (data, t0.elapsed().as_secs_f64()));
            let _ = tx.send((idx, res));
        });
    }
    drop(tx);
    let mut ordered: Vec<Option<Result<(Vec<u8>, f64), String>>> = (0..segs.len()).map(|_| None).collect();
    for _ in 0..segs.len() {
        match rx.recv() {
            Ok((idx, res)) => ordered[idx] = Some(res),
            Err(_) => break,
        }
    }
    segs.iter()
        .cloned()
        .zip(ordered.into_iter().map(|r| r.unwrap_or_else(|| Err("parallel fetch cancelled".into()))))
        .collect()
}




/// 切片的稳定身份：去掉签名/时间戳等每次都变的参数，避免同一个切片因 wsTime 刷新被当成新片重复拉取。
pub(crate) fn segment_identity(url: &str) -> String {
    let unwrapped = unwrap_proxy_url(url).unwrap_or_else(|| url.to_string());
    let (base, query) = unwrapped.split_once('?').unwrap_or((unwrapped.as_str(), ""));
    if query.is_empty() {
        return base.to_string();
    }
    let kept: Vec<&str> = query
        .split('&')
        .filter(|kv| {
            if kv.is_empty() {
                return false;
            }
            let k = kv.split_once('=').map(|(k, _)| k).unwrap_or(kv).trim().to_ascii_lowercase();
            !is_volatile_query_key(&k)
        })
        .collect();
    if kept.is_empty() {
        base.to_string()
    } else {
        format!("{}?{}", base, kept.join("&"))
    }
}

fn is_volatile_query_key(k: &str) -> bool {
    matches!(
        k,
        "wssecret"
            | "wstime"
            | "wsid"
            | "token"
            | "sign"
            | "signature"
            | "sig"
            | "expires"
            | "expire"
            | "exp"
            | "txsecret"
            | "txtime"
            | "auth_key"
            | "authkey"
            | "access_token"
    )
}

/// IPTV-API 等中间层会把真实切片 URL base64 后塞进空 key 的 query（如 /proxy.ts?=aHR0...）。
fn unwrap_proxy_url(url: &str) -> Option<String> {
    let (_, query) = url.split_once('?')?;
    for kv in query.split('&') {
        let (k, v) = kv.split_once('=')?;
        if !k.is_empty() || v.is_empty() {
            continue;
        }
        let cleaned = v.replace("%3D", "=").replace("%3d", "=").replace("%2B", "+").replace("%2F", "/").replace("%5F", "_");
        if let Some(bytes) = b64url_decode(&cleaned) {
            if let Ok(text) = String::from_utf8(bytes) {
                if text.starts_with("http://") || text.starts_with("https://") {
                    return Some(text);
                }
            }
        }
    }
    None
}

fn b64url_decode(s: &str) -> Option<Vec<u8>> {
    let mut vals = Vec::with_capacity(s.len());
    for ch in s.chars() {
        let v = match ch {
            'A'..='Z' => ch as u8 - b'A',
            'a'..='z' => ch as u8 - b'a' + 26,
            '0'..='9' => ch as u8 - b'0' + 52,
            '-' | '+' => 62,
            '_' | '/' => 63,
            '=' => continue,
            _ => return None,
        };
        vals.push(v);
    }
    let mut out = Vec::with_capacity(vals.len() * 3 / 4);
    for chunk in vals.chunks(4) {
        if chunk.len() < 2 {
            return None;
        }
        out.push((chunk[0] << 2) | (chunk[1] >> 4));
        if chunk.len() >= 3 {
            out.push((chunk[1] << 4) | (chunk[2] >> 2));
            if chunk.len() == 4 {
                out.push((chunk[2] << 6) | chunk[3]);
            }
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolves_relative_urls() {
        assert_eq!(resolve_url("http://a.com/x/y/live.m3u8", "seg1.ts"), "http://a.com/x/y/seg1.ts");
        assert_eq!(resolve_url("http://a.com/x/y/live.m3u8", "/z/seg1.ts"), "http://a.com/z/seg1.ts");
        assert_eq!(resolve_url("https://a.com/x/live.m3u8", "//b.com/s.ts"), "https://b.com/s.ts");
    }

    #[test]
    fn parses_media_playlist() {
        let m = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg1.ts\n#EXTINF:6.5,\nhttp://b/seg2.ts\n";
        let segs = parse_media_playlist(m, "http://a/x/live.m3u8");
        assert_eq!(segs.len(), 2);
        assert_eq!(segs[0].url, "http://a/x/seg1.ts");
        assert_eq!(segs[1].duration, 6.5);
    }

    #[test]
    fn segment_identity_ignores_refreshed_signature_and_timestamp() {
        let a = "http://192.168.2.1:8768/proxy.ts?=aHR0cDovL2xpdmV3cy10cGdxLmNjdHYuY24vbGl2ZS9hXzE0Mzk4LnRzP3dzU2VjcmV0PWFhYSZ3c1RpbWU9MTAw";
        let b = "http://192.168.2.1:8768/proxy.ts?=aHR0cDovL2xpdmV3cy10cGdxLmNjdHYuY24vbGl2ZS9hXzE0Mzk4LnRzP3dzU2VjcmV0PWJiYiZ3c1RpbWU9MjAw";
        let c = "http://192.168.2.1:8768/proxy.ts?=aHR0cDovL2xpdmV3cy10cGdxLmNjdHYuY24vbGl2ZS9hXzE0Mzk5LnRzP3dzU2VjcmV0PWNjYyZ3c1RpbWU9MjAw";
        assert_eq!(segment_identity(a), segment_identity(b));
        assert_ne!(segment_identity(b), segment_identity(c));
        assert_eq!(segment_identity("http://a/seg1.ts?token=x&id=7"), segment_identity("http://a/seg1.ts?token=y&id=7"));
        assert_ne!(segment_identity("http://a/seg.php?id=1"), segment_identity("http://a/seg.php?id=2"));
    }

    #[test]
    fn choose_variant_by_quality() {
        let m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000\nhi.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=1200000\nlo.m3u8\n";
        assert_eq!(choose_variant(m, "http://a/x/master.m3u8", "hd").unwrap(), "http://a/x/lo.m3u8");
        assert_eq!(choose_variant(m, "http://a/x/master.m3u8", "uhd").unwrap(), "http://a/x/hi.m3u8");
    }
}
