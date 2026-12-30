use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Channel {
    pub id: String,
    pub name: String,
    pub group: String,
    pub logo: String,
    pub urls: Vec<String>,
    #[serde(rename = "epgNow")]
    pub epg_now: String,
    #[serde(rename = "epgNext")]
    pub epg_next: String,
}

impl Channel {
    pub fn new(name: &str, group: &str, logo: &str, url: &str) -> Self {
        Self {
            id: format!("ch_{:016x}", fnv1a64(name.as_bytes())),
            name: name.to_string(),
            group: group.to_string(),
            logo: logo.to_string(),
            urls: vec![url.to_string()],
            epg_now: String::new(),
            epg_next: String::new(),
        }
    }
}

#[derive(Clone, Debug, Serialize)]
pub struct ChannelsResponse {
    pub total: usize,
    pub channels: Vec<Channel>,
}

#[derive(Clone, Debug, Serialize)]
pub struct HealthResponse {
    pub ok: bool,
    pub service: &'static str,
    pub version: &'static str,
}

#[derive(Clone, Debug)]
pub struct Program {
    pub channel: String,
    pub title: String,
    pub start_ts: i64,
    pub stop_ts: i64,
}

/// 稳定非加密哈希：同名频道跨次刷新 id 不变，用于收藏夹与节目单匹配
pub fn fnv1a64(bytes: &[u8]) -> u64 {
    let mut h: u64 = 0xcbf29ce484222325;
    for &b in bytes {
        h ^= b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    h
}
