use crate::config::Config;
use crate::epg;
use crate::model::{Channel, Program};
use crate::playlist;
use crate::util;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};
use std::thread;
use std::time::{Duration, Instant};

/// 频道列表只缓存 M3U 解析结果；HLS 热路径只读这个快照，绝不拉 XMLTV。
pub struct ChannelCache {
    inner: RwLock<Option<Arc<Vec<Channel>>>>,
    refreshing: Mutex<()>,
    fetched_at: RwLock<Option<Instant>>,
    /// 最近一次成功频道快照的落盘位置；开机网络未就绪时先用旧快照起流，
    /// 只有内容变化才写盘，避免频繁磨损 eMMC。
    cache_path: Option<PathBuf>,
}

impl ChannelCache {
    pub fn new(cache_path: Option<PathBuf>) -> Self {
        let loaded = cache_path
            .as_ref()
            .and_then(|p| std::fs::read(p).ok())
            .and_then(|b| serde_json::from_slice::<Vec<Channel>>(&b).ok())
            .filter(|v| !v.is_empty())
            .map(|v| Arc::new(v));
        Self {
            inner: RwLock::new(loaded),
            refreshing: Mutex::new(()),
            fetched_at: RwLock::new(None),
            cache_path,
        }
    }

    pub fn snapshot(&self) -> Option<Arc<Vec<Channel>>> {
        self.inner.read().ok().and_then(|g| g.clone())
    }

    pub fn age(&self) -> Option<Duration> {
        self.fetched_at.read().ok().and_then(|g| *g).map(|t| t.elapsed())
    }

    /// 拉取并替换频道快照；失败时保留旧快照并返回错误。
    pub fn refresh(&self, cfg: &Config) -> Result<usize, String> {
        let _guard = self.refreshing.lock().map_err(|_| "频道刷新锁异常")?;
        let channels = fetch_m3u(cfg)?;
        let n = channels.len();
        // 内容未变化不写盘；变化时先写临时文件再原子替换。
        if let Some(path) = &self.cache_path {
            if let Ok(json) = serde_json::to_vec(&channels) {
                let unchanged = std::fs::read(path).ok().map(|old| old == json).unwrap_or(false);
                if !unchanged {
                    if let Some(parent) = path.parent() {
                        let _ = std::fs::create_dir_all(parent);
                    }
                    let tmp = path.with_extension("json.tmp");
                    if std::fs::write(&tmp, &json).is_ok() {
                        let _ = std::fs::rename(&tmp, path);
                    }
                }
            }
        }
        if let Ok(mut w) = self.inner.write() {
            *w = Some(Arc::new(channels));
        }
        if let Ok(mut w) = self.fetched_at.write() {
            *w = Some(Instant::now());
        }
        Ok(n)
    }

    /// 快照为空时同步拉一次；已有快照立即返回，不阻塞请求。
    pub fn snapshot_or_refresh(&self, cfg: &Config) -> Result<Arc<Vec<Channel>>, String> {
        if let Some(s) = self.snapshot() {
            return Ok(s);
        }
        self.refresh(cfg)?;
        self.snapshot().ok_or_else(|| "频道缓存为空".to_string())
    }
}

pub fn fetch_m3u(cfg: &Config) -> Result<Vec<Channel>, String> {
    let agent = ureq::AgentBuilder::new().timeout(Duration::from_secs(15)).build();
    let resp = agent.get(&cfg.upstream_m3u).call().map_err(|e| format!("拉取上游 M3U 失败: {e}"))?;
    let raw = util::read_limited(resp.into_reader(), 16 * 1024 * 1024).map_err(|e| e.to_string())?;
    let plain = util::maybe_gunzip(&raw, 64 * 1024 * 1024)?;
    let text = String::from_utf8_lossy(&plain);
    let chs = playlist::parse_m3u(&text);
    if chs.is_empty() {
        return Err("上游 M3U 未解析到任何有效频道".into());
    }
    Ok(chs)
}

/// EPG 节目单缓存：只由后台同步/页面刷新触发，不参与 HLS 请求路径。
pub struct EpgCache {
    inner: RwLock<Option<Arc<EpgSnapshot>>>,
    refreshing: Mutex<()>,
}

pub struct EpgSnapshot {
    pub programs: HashMap<String, Vec<Program>>,
    pub fetched_at: Instant,
}

impl EpgCache {
    pub fn new() -> Self {
        Self { inner: RwLock::new(None), refreshing: Mutex::new(()) }
    }

    pub fn snapshot(&self) -> Option<Arc<EpgSnapshot>> {
        self.inner.read().ok().and_then(|g| g.clone())
    }

    pub fn refresh(&self, cfg: &Config, force: bool, now_ts: i64) -> Result<Arc<EpgSnapshot>, String> {
        if !force {
            if let Some(s) = self.snapshot() {
                if s.fetched_at.elapsed() < Duration::from_secs(cfg.epg_ttl_secs) {
                    return Ok(s);
                }
            }
        }
        let _guard = self.refreshing.lock().map_err(|_| "EPG 刷新锁异常")?;
        if !force {
            if let Some(s) = self.snapshot() {
                if s.fetched_at.elapsed() < Duration::from_secs(cfg.epg_ttl_secs) {
                    return Ok(s);
                }
            }
        }
        match fetch_epg(cfg, now_ts) {
            Ok(programs) if !programs.is_empty() => {
                let snap = Arc::new(EpgSnapshot { programs, fetched_at: Instant::now() });
                if let Ok(mut w) = self.inner.write() {
                    *w = Some(snap.clone());
                }
                Ok(snap)
            }
            Ok(_) => self.fallback_or_err("上游 EPG 为空"),
            Err(e) => self.fallback_or_err(&e),
        }
    }

    fn fallback_or_err(&self, err: &str) -> Result<Arc<EpgSnapshot>, String> {
        if let Some(old) = self.snapshot() {
            eprintln!("EPG 刷新失败，继续使用旧缓存: {err}");
            Ok(old)
        } else {
            Err(format!("上游 EPG 拉取或解析失败: {err}"))
        }
    }

    pub fn current_next(&self, name: &str, now_ts: i64) -> (String, String) {
        let Some(snap) = self.snapshot() else { return (String::new(), String::new()); };
        let key = epg::normalize_key(name);
        match snap.programs.get(&key) {
            Some(list) => epg::current_next_from_list(list, now_ts),
            None => (String::new(), String::new()),
        }
    }
}

fn fetch_epg(cfg: &Config, now_ts: i64) -> Result<HashMap<String, Vec<Program>>, String> {
    if cfg.upstream_epg.trim().is_empty() {
        return Err("未配置上游 EPG".into());
    }
    let agent = ureq::AgentBuilder::new().timeout(Duration::from_secs(25)).build();
    let resp = agent.get(&cfg.upstream_epg).call().map_err(|e| format!("拉取上游 EPG 失败: {e}"))?;
    let raw = util::read_limited(resp.into_reader(), 64 * 1024 * 1024).map_err(|e| e.to_string())?;
    let plain = util::maybe_gunzip(&raw, 256 * 1024 * 1024)?;
    let xml = String::from_utf8_lossy(&plain);
    Ok(epg::program_map_in_window(&xml, now_ts - 2 * 86400, now_ts + 3 * 86400))
}

/// 后台低频刷新 M3U 内存快照；不写盘、不碰 EPG。
pub fn start_channel_refresher(cfg: Config, cache: Arc<ChannelCache>) {
    thread::spawn(move || loop {
        let interval = Duration::from_secs(cfg.channel_refresh_secs.max(60));
        if cache.snapshot().is_none() || cache.age().map(|a| a >= interval).unwrap_or(true) {
            if let Err(e) = cache.refresh(&cfg) {
                eprintln!("频道后台刷新失败（保留旧快照）: {e}");
            }
        }
        thread::sleep(Duration::from_secs(30));
    });
}

pub fn enrich_channels(channels: &[Channel], epg_cache: &EpgCache, now_ts: i64) -> Vec<Channel> {
    let mut out = channels.to_vec();
    for c in &mut out {
        let (now_t, next_t) = epg_cache.current_next(&c.name, now_ts);
        c.epg_now = now_t;
        c.epg_next = next_t;
    }
    out
}
