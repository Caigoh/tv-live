use std::path::PathBuf;

#[derive(Clone, Debug)]
pub struct Config {
    pub listen: String,
    pub upstream_m3u: String,
    pub upstream_epg: String,
    /// 频道列表内存快照后台刷新周期（秒）
    pub channel_refresh_secs: u64,
    /// EPG 缓存 TTL（秒）；同步 force 时会忽略
    pub epg_ttl_secs: u64,
    pub native_config_path: PathBuf,
    pub native_state_dir: PathBuf,
    /// 写入电视 epg.db 的 HLS 代理地址前缀（电视本机回环）
    pub lan_proxy_base: String,
}

impl Config {
    pub fn from_env() -> Self {
        Self {
            listen: env_or("MH_LISTEN", "127.0.0.1:21088"),
            upstream_m3u: env_or("MH_UPSTREAM_M3U", "http://192.168.2.1:21029/m3u"),
            upstream_epg: env_or("MH_UPSTREAM_EPG", "http://192.168.2.1:21029/epg/epg.gz"),
            channel_refresh_secs: env_u64("MH_CHANNEL_REFRESH_SECS", 600),
            epg_ttl_secs: env_u64("MH_EPG_TTL_SECS", 1800),
            native_config_path: PathBuf::from(env_or("MH_NATIVE_CONFIG", "/data/local/mytv_native_switch/control/config")),
            native_state_dir: PathBuf::from(env_or("MH_NATIVE_STATE_DIR", "/data/local/mytv_native_switch/state")),
            lan_proxy_base: env_or("MH_LAN_BASE", "http://127.0.0.1:21088"),
        }
    }
}

fn env_or(key: &str, default: &str) -> String {
    std::env::var(key).ok().filter(|s| !s.trim().is_empty()).unwrap_or_else(|| default.to_string())
}

fn env_u64(key: &str, default: u64) -> u64 {
    std::env::var(key).ok().and_then(|v| v.parse().ok()).filter(|&n| n > 0).unwrap_or(default)
}
