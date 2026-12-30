// 软路由侧 HLS 缓冲代理：把上游 m3u8 缓存到内存，按需延迟输出；可选自动切换线路。
//
// 电视原生播放器直接拉上游源时没有缓冲调节能力，源站抖动/慢源就会卡顿。
// 这里由软路由提前拉取切片并保存在内存（不落 eMMC），电视只从局域网读，
// 源站失败或持续跟不上时把该频道的源切到下一条线路。

use crate::hls_fetch::{fetch_media_playlist, fetch_segment, fetch_segments_parallel, segment_identity, PlaylistSeg};
use crate::hls_probe;
use crate::model::Channel;
use crate::native_config::{NativeConfig, MAX_LINES};
use crate::native_epg;
use crate::util;
use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};
use tiny_http::{Header, Request, Response, StatusCode};

const MAX_SEGMENTS: usize = 12;
const SESSION_IDLE_SECS: u64 = 240;
/// 切台后旧会话如果超过这个秒数没被电视访问，再切回来时重建会话，避免先播旧缓存。
/// 不能设太短：老电视会一次缓冲多片、隔几秒甚至十几秒才再拉 m3u8，阈值太小会反复重启会话导致一直缓冲。
const STALE_SESSION_SECS: u64 = 30;
/// 播放器切台后旧会话不再收到 m3u8 请求，最多再拉 20 秒就停掉，避免旧频道继续占带宽/内存/CPU。
const ACTIVE_IDLE_SECS: u64 = 20;
const MAX_SESSIONS: usize = 2;
const MAX_RESERVE_SEGMENTS: usize = 6;
/// 至少垫一片（约 10 秒），起播更快，避免超过原生 3 秒无信号判定。
const MIN_RESERVE_SEGMENTS: usize = 1;
/// 延迟缓冲设置之外再多垫一片，抵消上游刷新 m3u8/拉片偶尔超时造成的断流。
const EXTRA_BUFFER_SEGS: usize = 1;
/// 自动切线路冷却时间：刚切过线即使仍有慢片也先给新线路一点时间，避免来回抖动。
const SWITCH_COOLDOWN_SECS: u64 = 12;
/// 单次拉片超过切片时长的 55% 就算慢片，连续两片偏慢切到测速更快的备用线路。
const SLOW_SEGMENT_RATIO: f64 = 0.55;

pub struct HlsProxy {
    config_path: std::path::PathBuf,
    sessions: Mutex<HashMap<String, Arc<Session>>>,
    /// 单频道线路记忆：channel_id -> line。只影响该频道，未设置的频道继续用全局线路。
    overrides: Mutex<HashMap<String, usize>>,
}

struct ProxyParams {
    quality: String,
    line: usize,
    delay: u64,
    auto_line: bool,
}

impl ProxyParams {
    fn from_query(query: &str) -> Self {
        let q = util::parse_query(query);
        let get = |k: &str| q.iter().find(|(kk, _)| kk == k).map(|(_, v)| v.clone());
        let quality = match get("q").as_deref() {
            Some("sd") => "sd".to_string(),
            Some("uhd") => "uhd".to_string(),
            _ => "hd".to_string(),
        };
        let line = get("l").and_then(|v| v.parse::<usize>().ok()).unwrap_or(0).min(MAX_LINES - 1);
        let delay = get("d").and_then(|v| v.parse::<u64>().ok()).unwrap_or(0).min(30);
        let auto_line = matches!(get("a").as_deref(), Some("1") | Some("true"));
        Self { quality, line, delay, auto_line }
    }

    fn query_string(&self, query: &str) -> String {
        if query.is_empty() {
            format!("q={}&l={}&d={}&a={}", self.quality, self.line, self.delay, if self.auto_line { 1 } else { 0 })
        } else {
            query.to_string()
        }
    }
}

struct Segment {
    seq: u64,
    duration: f64,
    data: Arc<Vec<u8>>,
    arrived: Instant,
}

struct Inner {
    next_seq: u64,
    /// 已经暴露给播放器的最大切片序号（exclusive），只能单调递增。
    published_end: u64,
    segments: VecDeque<Segment>,
    last_access: Instant,
    /// 真实播放器最近一次访问（m3u8/切片），用于区分后台预热与电视实际起播。
    last_client_access: Option<Instant>,
    last_new_segment: Instant,
    stopped: bool,
    source_idx: usize,
    source_host: String,
    switches: u32,
    fetched_segments: u64,
    last_fetch_ms: u64,
    last_error: String,
}

struct Session {
    key: String,
    channel_id: String,
    quality: String,
    query: String,
    delay_secs: u64,
    auto_line: bool,
    /// 用户在“线路切换”里手动指定了当前频道的线路：优先固定这条，只有它失败时才回退其他源。
    pinned: bool,
    candidates: Vec<String>,
    // 播放器会直接起播播放列表里的最后一片，因此始终把最新 N 片留作内存垫片，N 约等于 delay 秒。
    reserve_segs: AtomicUsize,
    inner: Mutex<Inner>,
}

impl HlsProxy {
    pub fn new(config_path: std::path::PathBuf) -> Self {
        Self { config_path, sessions: Mutex::new(HashMap::new()), overrides: Mutex::new(HashMap::new()) }
    }

    /// 从 state/channel_lines.txt 恢复单频道线路记忆（每行 channel_id=line）。
    pub fn load_overrides(&self, path: &std::path::Path) {
        let Ok(text) = std::fs::read_to_string(path) else { return };
        let Ok(mut map) = self.overrides.lock() else { return };
        for line in text.lines() {
            let Some((k, v)) = line.trim().split_once('=') else { continue };
            let k = k.trim();
            if let Ok(n) = v.trim().parse::<usize>() {
                if !k.is_empty() && n < MAX_LINES {
                    map.insert(k.to_string(), n);
                }
            }
        }
    }

    pub fn set_override(&self, channel_id: &str, line: usize) {
        if let Ok(mut map) = self.overrides.lock() {
            map.insert(channel_id.to_string(), line.min(MAX_LINES - 1));
        }
    }

    pub fn get_override(&self, channel_id: &str) -> Option<usize> {
        self.overrides.lock().ok().and_then(|m| m.get(channel_id).copied())
    }

    /// 最近仍在访问的代理会话（频道 + 清晰度），用于“线路切换”按当前节目和实际排序列线路。
    pub fn current_playback(&self) -> Option<(String, String)> {
        let map = self.sessions.lock().ok()?;
        let mut best: Option<(Instant, String, String)> = None;
        for s in map.values() {
            if let Ok(inner) = s.inner.lock() {
                if inner.stopped {
                    continue;
                }
                let t = inner.last_access;
                if best.as_ref().map(|(bt, _, _)| t > *bt).unwrap_or(true) {
                    let q = s
                        .query
                        .split('&')
                        .find_map(|kv| kv.strip_prefix("q="))
                        .unwrap_or("hd")
                        .to_string();
                    best = Some((t, s.channel_id.clone(), q));
                }
            }
        }
        best.map(|(_, id, q)| (id, q))
    }

    pub fn current_channel_id(&self) -> Option<String> {
        self.current_playback().map(|(id, _)| id)
    }

    /// 仅内存诊断接口：查看当前代理会话、选中的源、切换次数与最近拉片耗时。
    pub fn status_json(&self) -> String {
        let Ok(map) = self.sessions.lock() else {
            return "{\"ok\":false,\"error\":\"lock\"}".to_string();
        };
        let mut sessions = Vec::new();
        for s in map.values() {
            if let Ok(inner) = s.inner.lock() {
                sessions.push(serde_json::json!({
                    "channel_id": s.channel_id,
                    "query": s.query,
                    "candidates": s.candidates.len(),
                    "source_index": inner.source_idx,
                    "source_host": inner.source_host,
                    "switches": inner.switches,
                    "segments": inner.segments.len(),
                    "reserve_segments": s.reserve_segs.load(Ordering::Relaxed),
                    "next_seq": inner.next_seq,
                    "fetched_segments": inner.fetched_segments,
                    "last_fetch_ms": inner.last_fetch_ms,
                    "last_new_segment_age_s": inner.last_new_segment.elapsed().as_secs(),
                    "idle_s": inner.last_access.elapsed().as_secs(),
                    "client_idle_s": inner.last_client_access.map(|t| t.elapsed().as_secs()).unwrap_or(9999),
                    "stopped": inner.stopped,
                    "last_error": inner.last_error,
                }));
            }
        }
        serde_json::json!({"ok": true, "session_count": sessions.len(), "sessions": sessions}).to_string()
    }

    pub fn handle(&self, req: Request, path: &str, query: &str, channels: &[Channel], proxy_base: &str) {
        let Some(rest) = path.strip_prefix("/live/") else {
            respond_text(req, 404, "not found");
            return;
        };

        if let Some((channel_id, seq_part)) = rest.split_once("/seg/") {
            let Ok(seq) = seq_part.trim_end_matches(".ts").parse::<u64>() else {
                respond_text(req, 400, "bad seq");
                return;
            };
            let params = ProxyParams::from_query(query);
            let key = session_key(channel_id, &params);
            let session = self.sessions.lock().ok().and_then(|m| m.get(&key).cloned());
            let Some(session) = session else {
                respond_text(req, 404, "session expired");
                return;
            };
            let data = {
                let Ok(mut inner) = session.inner.lock() else {
                    respond_text(req, 500, "lock error");
                    return;
                };
                inner.last_access = Instant::now();
                inner.last_client_access = Some(Instant::now());
                inner.segments.iter().find(|s| s.seq == seq).map(|s| s.data.clone())
            };
            match data {
                Some(bytes) => {
                    let headers = vec![
                        header("Content-Type", "video/mp2t"),
                        header("Cache-Control", "no-store"),
                    ];
                    let len = bytes.len();
                    let resp = Response::new(StatusCode(200), headers, std::io::Cursor::new((*bytes).clone()), Some(len), None);
                    let _ = req.respond(resp);
                }
                None => respond_text(req, 404, "segment not cached"),
            }
            return;
        }

        if let Some(channel_id) = rest.strip_suffix(".m3u8") {
            let channel = channels.iter().find(|c| c.id == channel_id);
            let Some(channel) = channel else {
                respond_text(req, 404, "channel not found");
                return;
            };
            // 播放参数以当前设置文件为准：改延迟缓冲/自动切线路/清晰度后，电视无需重启或重读数据库，
            // 下一次拉 m3u8 就会按新参数重建会话（旧会话保留给已缓冲切片请求收尾）。
            let mut params = ProxyParams::from_query(query);
            let nc = NativeConfig::load(&self.config_path);
            // 4K/8K 兼容保护：即使遥控器 CH+/- 或开机上次频道落到 4K 源，也在代理层统一降级/拦截。
            let channel = match native_epg::resolve_uhd(channels, channel, &nc.uhd_policy) {
                Ok(c) => c,
                Err(e) => {
                    respond_text(req, 503, &e);
                    return;
                }
            };
            params.quality = nc.quality.clone();
            params.delay = if nc.buffer_enabled { nc.buffer_delay.min(30) as u64 } else { 0 };
            params.auto_line = nc.auto_line;
            let mut overridden = false;
            if let Some(ov) = self.get_override(channel_id) {
                params.line = ov;
                overridden = true;
            } else {
                params.line = nc.line.min(MAX_LINES - 1);
            }
            let qs = format!(
                "q={}&l={}&d={}&a={}",
                params.quality,
                params.line,
                params.delay,
                if params.auto_line { 1 } else { 0 }
            );
            let candidates = candidates_for(channel, &params);
            if candidates.is_empty() {
                respond_text(req, 502, "no source for proxy");
                return;
            }
            let session = self.get_or_create(channel_id, &params, &qs, candidates, overridden);
            if let Ok(mut inner) = session.inner.lock() {
                inner.last_access = Instant::now();
                inner.last_client_access = Some(Instant::now());
            }
            // 首次进入稍等上游切片到达；延迟缓冲的初始切片已按延迟回填，不会额外卡启动。
            let deadline = Instant::now() + Duration::from_secs(22);
            loop {
                if let Some(body) = build_playlist(&session, proxy_base) {
                    respond_text(req, 200, &body);
                    return;
                }
                if Instant::now() >= deadline {
                    respond_text(req, 503, "buffering");
                    return;
                }
                thread::sleep(Duration::from_millis(200));
            }
        }

        respond_text(req, 404, "not found");
    }

    /// 切台前预热：按当前配置创建/复用目标频道的代理会话并等待首片（或缓冲）就绪。
    /// 返回 (ready, waited_ms)；超时也保留会话继续后台拉流。
    pub fn prewarm(&self, channel_id: &str, channels: &[Channel], steady: bool) -> Result<(bool, u64), String> {
        let channel = channels.iter().find(|c| c.id == channel_id).ok_or_else(|| "频道不存在".to_string())?;
        let mut params = ProxyParams::from_query("");
        let nc = NativeConfig::load(&self.config_path);
        let channel = native_epg::resolve_uhd(channels, channel, &nc.uhd_policy)?;
        params.quality = nc.quality.clone();
        params.delay = if nc.buffer_enabled { nc.buffer_delay.min(30) as u64 } else { 0 };
        params.auto_line = nc.auto_line;
        let mut overridden = false;
        if let Some(ov) = self.get_override(channel_id) {
            params.line = ov;
            overridden = true;
        } else {
            params.line = nc.line.min(MAX_LINES - 1);
        }
        let qs = format!(
            "q={}&l={}&d={}&a={}",
            params.quality, params.line, params.delay, if params.auto_line { 1 } else { 0 }
        );
        let candidates = candidates_for(channel, &params);
        if candidates.is_empty() {
            return Err("当前节目没有可代理的线路".into());
        }
        let session = self.get_or_create(channel_id, &params, &qs, candidates, overridden);
        if let Ok(mut inner) = session.inner.lock() {
            inner.last_access = Instant::now();
        }
        let started = Instant::now();
        let deadline = started + Duration::from_millis(if steady { 7000 } else { 4500 });
        loop {
            let ready = {
                let enough = session
                    .inner
                    .lock()
                    .map(|i| {
                        if i.stopped { false }
                        else if steady { i.next_seq >= 3 } else { true }
                    })
                    .unwrap_or(false);
                enough && build_playlist(&session, "http://127.0.0.1:21088").is_some()
            };
            if ready {
                return Ok((true, started.elapsed().as_millis() as u64));
            }
            if Instant::now() >= deadline {
                return Ok((false, started.elapsed().as_millis() as u64));
            }
            thread::sleep(Duration::from_millis(80));
        }
    }

    fn get_or_create(&self, channel_id: &str, params: &ProxyParams, qs: &str, candidates: Vec<String>, pinned: bool) -> Arc<Session> {
        let key = session_key(channel_id, params);
        let mut map = match self.sessions.lock() {
            Ok(m) => m,
            Err(_) => return self.new_session(key, channel_id, qs, params, candidates, pinned),
        };
        if let Some(existing) = map.get(&key) {
            let expired = existing
                .inner
                .lock()
                .map(|i| {
                    i.stopped
                        || (i.next_seq > 0
                            && i.last_access.elapsed() > Duration::from_secs(STALE_SESSION_SECS))
                })
                .unwrap_or(true);
            if !expired {
                return existing.clone();
            }
            if let Some(old) = map.remove(&key) {
                if let Ok(mut inner) = old.inner.lock() { inner.stopped = true; }
            }
        }
        // 清理已停止/超时会话，并最多保留 MAX_SESSIONS 个活跃会话，防止内存随切台持续累积。
        map.retain(|k, s| {
            if k == &key {
                return false;
            }
            s.inner
                .lock()
                .map(|i| !i.stopped && i.last_access.elapsed() <= Duration::from_secs(SESSION_IDLE_SECS))
                .unwrap_or(false)
        });
        while map.len() >= MAX_SESSIONS {
            let victim = map
                .iter()
                .filter_map(|(k, s)| s.inner.lock().ok().map(|i| (k.clone(), i.last_access)))
                .min_by_key(|(_, t)| *t)
                .map(|(k, _)| k);
            let Some(victim) = victim else { break };
            if let Some(old) = map.remove(&victim) {
                if let Ok(mut inner) = old.inner.lock() {
                    inner.stopped = true;
                }
            }
        }
        let s = self.new_session(key.clone(), channel_id, qs, params, candidates, pinned);
        map.insert(key, s.clone());
        s
    }

    fn new_session(&self, key: String, channel_id: &str, qs: &str, params: &ProxyParams, candidates: Vec<String>, pinned: bool) -> Arc<Session> {
        let now = Instant::now();
        let session = Arc::new(Session {
            key,
            channel_id: channel_id.to_string(),
            quality: params.quality.clone(),
            query: qs.to_string(),
            delay_secs: params.delay,
            auto_line: params.auto_line,
            pinned,
            candidates,
            reserve_segs: AtomicUsize::new(1),
            inner: Mutex::new(Inner {
                next_seq: 0,
                published_end: 0,
                segments: VecDeque::new(),
                last_access: now,
                last_client_access: None,
                last_new_segment: now,
                stopped: false,
                source_idx: 0,
                source_host: String::new(),
                switches: 0,
                fetched_segments: 0,
                last_fetch_ms: 0,
                last_error: String::new(),
            }),
        });
        let s2 = session.clone();
        thread::spawn(move || session_loop(s2));
        session
    }
}

fn session_key(channel_id: &str, p: &ProxyParams) -> String {
    format!("{}|{}|{}|{}|{}", channel_id, p.quality, p.line, p.delay, if p.auto_line { 1 } else { 0 })
}

/// 按所选清晰度/线路排序候选源（HTTP/HTTPS 都由 ureq + rustls 代理）。
fn candidates_for(channel: &Channel, p: &ProxyParams) -> Vec<String> {
    let http = native_epg::proxy_urls(&channel.urls, &p.quality);
    if http.is_empty() {
        return Vec::new();
    }
    let first_idx = p.line.min(http.len().saturating_sub(1));
    let mut out = vec![http[first_idx].clone()];
    if p.auto_line {
        for offset in 1..http.len() {
            let idx = (first_idx + offset) % http.len();
            let u = http[idx].clone();
            if !out.contains(&u) { out.push(u); }
        }
    }
    out
}

fn session_loop(s: Arc<Session>) {
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(4))
        .timeout_read(Duration::from_secs(12))
        .timeout_write(Duration::from_secs(4))
        // 总时限：上游若持续低速滴流，单次读取超时不会触发，必须限制整次请求时长。
        // 老电视 CPU 做 TLS 握手较慢，给足 16 秒，避免 HTTPS 源被 5 秒读超时误判。
        .timeout(Duration::from_secs(16))
        .build();
    let mut seen: HashSet<String> = HashSet::new();
    // 多源加速：开启自动切线路且有多条源时，开场并行探测候选源，直接选最快能出片的一条。
    // 用户手动指定线路时（pinned）不参与起播竞速，固定使用所选线路；仅在该线路失败时回退。
    let mut source_idx = if s.auto_line && !s.pinned && s.candidates.len() > 1 {
        hls_probe::race_best_source(&s.candidates)
    } else {
        0
    };
    if let Ok(mut inner) = s.inner.lock() {
        inner.source_idx = source_idx;
        inner.source_host = s.candidates.get(source_idx).map(|u| native_epg::url_host(u)).unwrap_or_default();
    }
    let mut fresh_source = true;
    let mut failures = 0u32;
    let mut slow_streak = 0u32;
    let mut last_switch = Instant::now() - Duration::from_secs(SWITCH_COOLDOWN_SECS);

    loop {
        {
            let Ok(inner) = s.inner.lock() else { break };
            if inner.stopped {
                break;
            }
            // 切台后旧会话只暂停拉流（保留已缓存切片），避免继续占用带宽/内存/CPU；
            // 若用户切回原频道，服务端仍保留会话与序号，恢复请求到来后无需重新起播。
            if inner.last_access.elapsed() > Duration::from_secs(ACTIVE_IDLE_SECS) {
                drop(inner);
                thread::sleep(Duration::from_secs(1));
                continue;
            }
        }

        let Some(src) = s.candidates.get(source_idx).cloned() else { break };
        let mut rotate = false;
        match fetch_media_playlist(&agent, &src, &s.quality) {
            Ok(segs) => {
                let initial = fresh_source || seen.is_empty();
                let to_fetch: Vec<PlaylistSeg> = if initial {
                    // 初次进入/换线：按缓冲延迟决定保留几片垫片，再多拉一片给播放器起播。
                    let dur = segs.last().map(|x| x.duration).filter(|d| *d > 0.0).unwrap_or(10.0);
                    let reserve = reserve_for_delay(s.delay_secs, dur);
                    s.reserve_segs.store(reserve, Ordering::Relaxed);
                    let want = (reserve + 1).min(8).min(segs.len());
                    let skip = segs.len().saturating_sub(want);
                    segs[skip..].to_vec()
                } else {
                    // 切片身份去签名/时间戳，避免 IPTV-API 每次刷新都给旧切片换 wsTime 后被重复拉取。
                    if seen.len() > 256 {
                        let live: HashSet<String> = segs.iter().map(|sg| segment_identity(&sg.url)).collect();
                        seen.retain(|id| live.contains(id));
                    }
                    let new_segs: Vec<PlaylistSeg> = segs
                        .into_iter()
                        .filter(|sg| !seen.contains(&segment_identity(&sg.url)))
                        .collect();
                    let skip = new_segs.len().saturating_sub(6);
                    new_segs[skip..].to_vec()
                };
                // 冷启动的几片并行拉取，避免串行等待把起播拖过原生 3 秒无信号判定。
                let fetched: Vec<(PlaylistSeg, Result<(Vec<u8>, f64), String>)> = if initial {
                    fetch_segments_parallel(&agent, &to_fetch)
                } else {
                    to_fetch
                        .into_iter()
                        .map(|sg| {
                            let t0 = Instant::now();
                            let res = fetch_segment(&agent, &sg.url).map(|data| (data, t0.elapsed().as_secs_f64()));
                            (sg, res)
                        })
                        .collect()
                };
                let mut fetched_any = false;
                let mut had_failure = false;
                for (sg, res) in fetched {
                    match res {
                        Ok((data, cost)) => {
                            seen.insert(segment_identity(&sg.url));
                            append_segment(&s, sg.duration, data);
                            if let Ok(mut inner) = s.inner.lock() {
                                inner.fetched_segments += 1;
                                inner.last_fetch_ms = (cost * 1000.0) as u64;
                                inner.last_error.clear();
                            }
                            fetched_any = true;
                            if sg.duration > 0.0 && cost > sg.duration * SLOW_SEGMENT_RATIO {
                                slow_streak += 1;
                            } else {
                                slow_streak = 0;
                            }
                            if slow_streak >= 2 && s.auto_line && !s.pinned {
                                rotate = true;
                            }
                        }
                        Err(e) => {
                            had_failure = true;
                            if let Ok(mut inner) = s.inner.lock() {
                                inner.last_error = e;
                            }
                        }
                    }
                }
                // 一次批量里只要还有成功的切片就继续用当前线路，不因其中一片偶发超时就整批作废重切；
                // 整批全失败或稳态单片的拉取失败才立即切到测速更快的备用线路。
                if had_failure && !fetched_any && s.auto_line {
                    rotate = true;
                }
                if fetched_any {
                    failures = 0;
                    fresh_source = false;
                }
                if !fetched_any && failures == 0 {
                    // 上游 m3u8 一直不更新（源冻结）超过 35 秒，自动换线
                    let stale = s
                        .inner
                        .lock()
                        .map(|i| i.last_new_segment.elapsed() > Duration::from_secs(35))
                        .unwrap_or(false);
                    if stale && s.auto_line {
                        rotate = true;
                    }
                }
            }
            Err(e) => {
                failures += 1;
                if let Ok(mut inner) = s.inner.lock() {
                    inner.last_error = e;
                }
                // 连 m3u8 都拿不到说明该源已失效，立即换下一路，不浪费两个周期。
                if s.auto_line {
                    rotate = true;
                }
            }
        }

        let can_switch = s.auto_line && s.candidates.len() > 1;
        let cooldown_ok = last_switch.elapsed() >= Duration::from_secs(SWITCH_COOLDOWN_SECS);
        if rotate && can_switch && cooldown_ok {
            // 切到当前线路之外最快的一条，而不是按序号撞运气；探测最多 1.8 秒，期间播放器吃已有缓冲。
            source_idx = hls_probe::race_best_alternative(&s.candidates, source_idx);
            seen.clear();
            fresh_source = true;
            failures = 0;
            slow_streak = 0;
            last_switch = Instant::now();
            if let Ok(mut inner) = s.inner.lock() {
                inner.source_idx = source_idx;
                inner.source_host = s.candidates.get(source_idx).map(|u| native_epg::url_host(u)).unwrap_or_default();
                inner.switches += 1;
                inner.last_new_segment = Instant::now();
            }
        } else if rotate {
            // 冷却期内不反复切：只清计数，继续观察当前线路。
            failures = 0;
            slow_streak = 0;
        }
        thread::sleep(Duration::from_millis(if rotate { 500 } else { 1500 }));
    }
}

/// 计算隐藏在前置缓冲里不暴露给播放器的切片数：设置延迟换算成切片数后额外多垫一片。
fn reserve_for_delay(delay_secs: u64, segment_duration: f64) -> usize {
    let dur = if segment_duration > 0.0 { segment_duration } else { 10.0 };
    let base = if delay_secs > 0 {
        (delay_secs as f64 / dur).ceil() as usize + EXTRA_BUFFER_SEGS
    } else {
        MIN_RESERVE_SEGMENTS
    };
    base.max(MIN_RESERVE_SEGMENTS).clamp(1, MAX_RESERVE_SEGMENTS)
}

fn append_segment(s: &Session, duration: f64, data: Vec<u8>) {
    let Ok(mut inner) = s.inner.lock() else { return };
    let seq = inner.next_seq;
    inner.next_seq += 1;
    inner.segments.push_back(Segment {
        seq,
        duration: if duration > 0.0 { duration } else { 10.0 },
        data: Arc::new(data),
        arrived: Instant::now(),
    });
    while inner.segments.len() > MAX_SEGMENTS {
        inner.segments.pop_front();
    }
    inner.last_new_segment = Instant::now();
}

fn build_playlist(s: &Session, proxy_base: &str) -> Option<String> {
    let mut inner = s.inner.lock().ok()?;
    if inner.segments.is_empty() {
        return None;
    }
    let last_dur = inner.segments.back().map(|sg| sg.duration).unwrap_or(10.0);
    let steady = reserve_for_delay(s.delay_secs, last_dur).clamp(1, MAX_RESERVE_SEGMENTS);
    // 起播只垫 1 片；攒够缓冲后再提高延迟目标，但已下发给播放器的 media sequence 绝不回退。
    let want_reserve = if inner.next_seq as usize >= steady + 2 { steady } else { MIN_RESERVE_SEGMENTS };
    s.reserve_segs.store(want_reserve, Ordering::Relaxed);
    let front_seq = inner.segments.front().map(|sg| sg.seq).unwrap_or(0);
    let target_end = inner.next_seq.saturating_sub(want_reserve as u64);
    let mut visible_end = inner.published_end.max(target_end);
    if visible_end >= inner.next_seq {
        visible_end = inner.next_seq.saturating_sub(1);
    }
    if visible_end <= front_seq {
        return None;
    }
    let visible_start = visible_end.saturating_sub(4).max(front_seq);
    let items: Vec<(u64, f64)> = inner
        .segments
        .iter()
        .filter(|sg| sg.seq >= visible_start && sg.seq < visible_end)
        .map(|sg| (sg.seq, sg.duration))
        .collect();
    if items.is_empty() {
        return None;
    }
    if visible_end > inner.published_end {
        inner.published_end = visible_end;
    }
    drop(inner);
    let max_dur = items.iter().map(|(_, d)| *d).fold(1.0f64, f64::max);
    let target = max_dur.ceil() as u64;
    let mut body = format!(
        "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:{}\n#EXT-X-MEDIA-SEQUENCE:{}\n",
        target, items[0].0
    );
    for (seq, dur) in items {
        body.push_str(&format!(
            "#EXTINF:{:.3},\n{}/live/{}/seg/{}.ts?{}\n",
            dur,
            proxy_base.trim_end_matches('/'),
            s.channel_id,
            seq,
            s.query
        ));
    }
    Some(body)
}

fn header(k: &str, v: &str) -> Header {
    Header::from_bytes(k.as_bytes(), v.as_bytes()).unwrap()
}

fn respond_text(req: Request, code: u16, body: &str) {
    let ct = header("Content-Type", "text/plain; charset=utf-8");
    let resp = Response::from_string(body).with_status_code(StatusCode(code)).with_header(ct);
    let _ = req.respond(resp);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn media_sequence_never_rewinds_when_reserve_grows() {
        let mut s = test_session(1);
        s.delay_secs = 15; // steady = 4
        let mut last_seq = 0u64;
        for i in 0..10 {
            append_segment(&s, 5.0, vec![i as u8]);
            if let Some(body) = build_playlist(&s, "http://lan") {
                let seq: u64 = body.lines().find_map(|l| l.strip_prefix("#EXT-X-MEDIA-SEQUENCE:")).unwrap().parse().unwrap();
                assert!(seq >= last_seq, "media sequence rewind: {} -> {}", last_seq, seq);
                last_seq = seq;
            }
        }
        assert!(last_seq >= 1, "media sequence should advance after warm-up");
    }

    fn test_session(reserve: usize) -> Session {
        let now = Instant::now();
        Session {
            key: "test".into(),
            channel_id: "ch_test".into(),
            quality: "hd".into(),
            query: "q=hd&l=0&d=5&a=1".into(),
            delay_secs: 5,
            auto_line: true,
            pinned: false,
            candidates: vec!["http://a/1.m3u8".into()],
            reserve_segs: AtomicUsize::new(reserve),
            inner: Mutex::new(Inner {
                next_seq: 0,
                published_end: 0,
                segments: VecDeque::new(),
                last_access: now,
                last_client_access: None,
                last_new_segment: now,
                stopped: false,
                source_idx: 0,
                source_host: String::new(),
                switches: 0,
                fetched_segments: 0,
                last_fetch_ms: 0,
                last_error: String::new(),
            }),
        }
    }

    #[test]
    fn playlist_hides_newest_segment_as_buffer() {
        let s = test_session(1);
        for i in 0..3 {
            append_segment(&s, 9.0, vec![i as u8]);
        }
        let body = build_playlist(&s, "http://lan").unwrap();
        assert!(body.contains("/live/ch_test/seg/0.ts"));
        assert!(body.contains("/live/ch_test/seg/1.ts"));
        assert!(!body.contains("/live/ch_test/seg/2.ts"), "最新一片必须留作缓冲，不能直接暴露给起播");
        assert!(body.contains("#EXT-X-MEDIA-SEQUENCE:0"));
    }

    #[test]
    fn playlist_respects_multi_segment_delay_reserve() {
        let s = test_session(2);
        for i in 0..4 {
            append_segment(&s, 9.0, vec![i as u8]);
        }
        let body = build_playlist(&s, "http://lan").unwrap();
        assert!(body.contains("/seg/0.ts"));
        assert!(body.contains("/seg/1.ts"));
        assert!(!body.contains("/seg/2.ts"));
        assert!(!body.contains("/seg/3.ts"));
        assert_eq!(s.reserve_segs.load(Ordering::Relaxed), 2);
    }

    #[test]
    fn delay_reserve_keeps_one_extra_safety_segment() {
        assert_eq!(reserve_for_delay(0, 5.0), 1);
        assert_eq!(reserve_for_delay(5, 5.0), 2);
        assert_eq!(reserve_for_delay(10, 5.0), 3);
        assert_eq!(reserve_for_delay(15, 5.0), 4);
        assert_eq!(reserve_for_delay(5, 10.0), 2);
    }

    #[test]
    fn playlist_warms_up_before_extra_safety_reserve() {
        let mut s = test_session(1);
        s.delay_secs = 5;
        for i in 0..2 {
            append_segment(&s, 5.0, vec![i as u8]);
        }
        let start = build_playlist(&s, "http://lan").unwrap();
        assert!(start.contains("/seg/0.ts"), "起播时只垫一片，先让电视有画面");
        assert!(!start.contains("/seg/1.ts"));
        for i in 2..4 {
            append_segment(&s, 5.0, vec![i as u8]);
        }
        let steady = build_playlist(&s, "http://lan").unwrap();
        assert!(steady.contains("/seg/1.ts"));
        assert!(!steady.contains("/seg/2.ts"), "攒够缓冲后自动提高到两片安全垫");
        assert!(!steady.contains("/seg/3.ts"));
    }
}
