use crate::cache::{self, ChannelCache, EpgCache};
use crate::config::Config;
use crate::guard;
use crate::hls_proxy::HlsProxy;
use crate::native_config::{NativeConfig, NativeConfigPatch, MAX_LINES};
use crate::native_epg;
use crate::sync;
use crate::util;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::fs;
use std::io::Read;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};
use tiny_http::{Header, Method, Request, Response, Server, StatusCode};

struct State {
    cfg: Config,
    chans: Arc<ChannelCache>,
    epg_cache: Arc<EpgCache>,
    proxy: HlsProxy,
    overrides: Mutex<HashMap<String, usize>>,
}

impl State {
    fn overrides_snapshot(&self) -> HashMap<String, usize> {
        let mut map = parse_overrides(&fs::read_to_string(self.cfg.native_state_dir.join("channel_lines.txt")).unwrap_or_default());
        if let Ok(g) = self.overrides.lock() {
            for (k, v) in g.iter() { map.insert(k.clone(), *v); }
        }
        map
    }
}

pub fn run(cfg: Config) -> Result<(), String> {
    fs::create_dir_all(&cfg.native_state_dir).map_err(|e| format!("创建状态目录失败: {e}"))?;
    let server = Server::http(&cfg.listen).map_err(|e| format!("bind {} failed: {e}", cfg.listen))?;
    let chans = Arc::new(ChannelCache::new(Some(cfg.native_state_dir.join("channels_cache.json"))));
    let epg_cache = Arc::new(EpgCache::new());
    cache::start_channel_refresher(cfg.clone(), chans.clone());
    sync::start_local_sync(cfg.clone(), chans.clone(), epg_cache.clone());
    guard::start_app_guard(cfg.clone());
    let proxy = HlsProxy::new(cfg.native_config_path.clone());
    proxy.load_overrides(&cfg.native_state_dir.join("channel_lines.txt"));
    let state = Arc::new(State { cfg, chans, epg_cache, proxy, overrides: Mutex::new(HashMap::new()) });
    start_boot_prewarm(state.clone());
    for req in server.incoming_requests() {
        let st = state.clone();
        thread::spawn(move || handle_request(req, st));
    }
    Ok(())
}

fn handle_request(mut req: Request, state: Arc<State>) {
    let method = req.method().clone();
    let url = req.url().to_string();
    let (path, query) = url.split_once('?').unwrap_or((url.as_str(), ""));
    if method == Method::Options {
        let resp = Response::from_string("").with_status_code(StatusCode(204));
        let _ = req.respond(add_cors(resp));
        return;
    }
    if method == Method::Get && path.starts_with("/live/") {
        if path.ends_with(".m3u8") {
            remember_playback(&state, path, query);
        }
        match state.chans.snapshot_or_refresh(&state.cfg) {
            Ok(chs) => state.proxy.handle(req, path, query, &chs, &state.cfg.lan_proxy_base),
            Err(e) => respond_json(req, 502, json!({"ok": false, "error": e})),
        }
        return;
    }
    match (&method, path) {
        (Method::Get, "/health") => {
            let count = state.chans.snapshot().map(|c| c.len()).unwrap_or(0);
            respond_json(req, 200, json!({
                "ok": true,
                "service": "mytv-agent",
                "version": env!("CARGO_PKG_VERSION"),
                "channels_cached": count,
                "tls": true
            }));
        }
        (Method::Get, "/api/channels") => {
            let q = parse_query(query);
            if q.get("refresh").map(|v| v == "1" || v == "true").unwrap_or(false) {
                let st = state.clone();
                thread::spawn(move || { let _ = st.chans.refresh(&st.cfg); });
            }
            match state.chans.snapshot_or_refresh(&state.cfg) {
                Ok(chs) => {
                    let enriched = cache::enrich_channels(&chs, &state.epg_cache, util::now_unix());
                    let count = enriched.len();
                    respond_json(req, 200, json!({"ok": true, "total": count, "count": count, "channels": enriched}));
                }
                Err(e) => respond_json(req, 502, json!({"ok": false, "error": e})),
            }
        }
        (Method::Get, "/api/native/config") => respond_config(req, &state, false),
        (Method::Get, "/api/native/status") => respond_config(req, &state, true),
        (Method::Post, "/api/native/config") => {
            let body = read_body(&mut req, 256 * 1024);
            let mut nc = NativeConfig::load(&state.cfg.native_config_path);
            let res = serde_json::from_slice::<Value>(&body)
                .map_err(|e| format!("请求 JSON 格式错误: {e}"))
                .and_then(|v| serde_json::from_value::<NativeConfigPatch>(v).map_err(|e| format!("配置字段不合法: {e}")))
                .and_then(|patch| nc.apply_patch(patch))
                .and_then(|_| nc.save(&state.cfg.native_config_path));
            match res {
                Ok(()) => respond_config(req, &state, false),
                Err(e) => respond_json(req, 400, json!({"ok": false, "error": e})),
            }
        }
        (Method::Post, "/api/native/trigger") => {
            let q = parse_query(query);
            let body = read_body(&mut req, 16 * 1024);
            let jv: Value = serde_json::from_slice(&body).unwrap_or(json!({}));
            let reason = q.get("reason").cloned()
                .or_else(|| jv.get("reason").and_then(|v| v.as_str()).map(|s| s.to_string()))
                .unwrap_or_else(|| "manual".to_string());
            let force = q.get("force").map(|v| v != "0" && v != "false")
                .or_else(|| jv.get("force").and_then(|v| v.as_bool()))
                .unwrap_or(true);
            let _ = fs::create_dir_all(&state.cfg.native_state_dir);
            let _ = fs::write(
                state.cfg.native_state_dir.join("sync.request"),
                format!("time={}\nforce={}\nreason={}\nreload=1\n", util::now_unix(), if force { 1 } else { 0 }, reason),
            );
            respond_json(req, 200, json!({"ok": true, "queued": true, "reason": reason}));
        }
        (Method::Post, "/api/native/reload") => {
            // 已停用 CH+/CH- 模拟切台重载：会跳台且老电视按键时序容易错位。
            respond_json(req, 200, json!({"ok": true, "reload": false, "message": "已停用按键重载"}));
        }
        (Method::Get, "/api/native/resolve") => {
            let q = parse_query(query);
            let channel_id = q.get("channel_id").cloned().unwrap_or_default();
            if channel_id.is_empty() {
                respond_json(req, 400, json!({"ok": false, "error": "缺少 channel_id"}));
                return;
            }
            // 只有插件/用户明确切台（prewarm）才记录“直播助手上次频道”，
            // 避免开机 TV 自己请求默认频道把用户的上次频道覆盖掉。
            let _ = fs::write(
                state.cfg.native_state_dir.join("last_channel.json"),
                json!({"channel_id": channel_id, "updated_at": util::now_unix()}).to_string(),
            );
            let nc = NativeConfig::load(&state.cfg.native_config_path);
            match state.chans.snapshot_or_refresh(&state.cfg) {
                Ok(chs) => {
                    let Some(ch) = chs.iter().find(|c| c.id == channel_id) else {
                        respond_json(req, 404, json!({"ok": false, "error": "频道不存在"}));
                        return;
                    };
                    match native_epg::resolve_uhd(&chs, ch, &nc.uhd_policy) {
                        Ok(eff) if eff.id == ch.id => respond_json(req, 200, json!({
                            "ok": true, "action": "play", "channel_id": ch.id, "name": ch.name,
                            "policy": nc.uhd_policy
                        })),
                        Ok(eff) => respond_json(req, 200, json!({
                            "ok": true, "action": "redirect", "channel_id": ch.id, "name": ch.name,
                            "to_id": eff.id, "to_name": eff.name, "policy": nc.uhd_policy,
                            "reason": format!("老电视不支持 4K/8K，已自动改用 {}", eff.name)
                        })),
                        Err(e) => respond_json(req, 200, json!({
                            "ok": true, "action": "block", "channel_id": ch.id, "name": ch.name,
                            "policy": nc.uhd_policy, "reason": e
                        })),
                    }
                }
                Err(e) => respond_json(req, 502, json!({"ok": false, "error": e})),
            }
        }
        (Method::Get, "/api/native/prewarm") | (Method::Post, "/api/native/prewarm") => {
            let q = parse_query(query);
            let body = if method == Method::Post { read_body(&mut req, 8 * 1024) } else { Vec::new() };
            let jv: Value = serde_json::from_slice(&body).unwrap_or(json!({}));
            let channel_id = q.get("channel_id").cloned()
                .or_else(|| jv.get("channel_id").and_then(|v| v.as_str()).map(|s| s.to_string()))
                .unwrap_or_default();
            if channel_id.is_empty() {
                respond_json(req, 400, json!({"ok": false, "error": "缺少 channel_id"}));
                return;
            }
            // 只有插件/用户明确切台（prewarm）才记录“直播助手上次频道”，
            // 避免开机 TV 自己请求默认频道把用户的上次频道覆盖掉。
            let _ = fs::write(
                state.cfg.native_state_dir.join("last_channel.json"),
                json!({"channel_id": channel_id, "updated_at": util::now_unix()}).to_string(),
            );
            let nc = NativeConfig::load(&state.cfg.native_config_path);
            if nc.anti_nosignal == "off" {
                respond_json(req, 200, json!({"ok": true, "skipped": true, "mode": "off"}));
                return;
            }
            let steady = nc.anti_nosignal == "steady";
            match state.chans.snapshot_or_refresh(&state.cfg) {
                Ok(chs) => match state.proxy.prewarm(&channel_id, &chs, steady) {
                    Ok((ready, waited_ms)) => respond_json(req, 200, json!({
                        "ok": true, "channel_id": channel_id, "mode": nc.anti_nosignal,
                        "ready": ready, "waited_ms": waited_ms
                    })),
                    Err(e) => respond_json(req, 200, json!({"ok": false, "error": e})),
                },
                Err(e) => respond_json(req, 502, json!({"ok": false, "error": e})),
            }
        }
        (Method::Get, "/api/proxy/status") => {
            let v: Value = serde_json::from_str(&state.proxy.status_json()).unwrap_or_else(|_| json!({"ok": false}));
            respond_json(req, 200, v);
        }
        (Method::Get, "/api/native/lines") => {
            let nc = NativeConfig::load(&state.cfg.native_config_path);
            match state.chans.snapshot_or_refresh(&state.cfg) {
                Ok(chs) => {
                    let meta = native_epg::line_meta(&chs, &nc.quality);
                    let lines: Vec<Value> = meta.iter().map(|m| json!({
                        "line": m.index,
                        "label": format!("线路{}", m.index + 1),
                        "coverage": m.coverage,
                        "total": m.total,
                        "sampleChannel": m.sample_channel,
                        "sampleHost": m.sample_host,
                        "hd": m.sample_hd,
                    })).collect();
                    respond_json(req, 200, json!({"ok": true, "selected": nc.line, "quality": nc.quality, "maxLines": MAX_LINES, "lines": lines}));
                }
                Err(e) => respond_json(req, 502, json!({"ok": false, "error": e})),
            }
        }
        (Method::Get, "/api/native/channel_lines") => {
            let q = parse_query(query);
            match channel_lines(&state, &q) {
                Ok(v) => respond_json(req, 200, v),
                Err(e) => respond_json(req, 400, json!({"ok": false, "error": e})),
            }
        }
        (Method::Post, "/api/native/channel_line") => {
            let body = read_body(&mut req, 64 * 1024);
            match channel_line(&state, &body) {
                Ok(v) => respond_json(req, 200, v),
                Err(e) => respond_json(req, 400, json!({"ok": false, "error": e})),
            }
        }
        _ => respond_json(req, 404, json!({"ok": false, "error": "接口不存在"})),
    }
}

fn remember_playback(state: &State, path: &str, query: &str) {
    let cid = path.trim_start_matches("/live/").trim_end_matches(".m3u8");
    if cid.is_empty() || cid.contains('/') { return; }
    let q = parse_query(query);
    let quality = q.get("q").cloned().unwrap_or_else(|| "hd".to_string());
    let _ = fs::write(
        state.cfg.native_state_dir.join("playback.json"),
        json!({"channel_id": cid, "quality": quality, "updated_at": util::now_unix()}).to_string(),
    );
}

fn config_value(state: &State, with_status: bool) -> Value {
    let nc = NativeConfig::load(&state.cfg.native_config_path);
    let mut v = serde_json::to_value(&nc).unwrap_or_else(|_| json!({}));
    if let Some(obj) = v.as_object_mut() {
        obj.insert("ok".into(), json!(true));
        obj.insert("agent_version".into(), json!(fs::read_to_string(state.cfg.native_state_dir.join("agent.version")).unwrap_or_default().trim()));
        obj.insert("max_lines".into(), json!(MAX_LINES));
        if with_status {
            let queued = state.cfg.native_state_dir.join("sync.request").exists();
            let last = fs::read_to_string(state.cfg.native_state_dir.join("last_result")).unwrap_or_default();
            let message = last.lines().find_map(|l| l.strip_prefix("message=")).unwrap_or("").to_string();
            let rc = last.lines().find_map(|l| l.strip_prefix("rc=")).unwrap_or("").to_string();
            let reason = last.lines().find_map(|l| l.strip_prefix("reason=")).unwrap_or("").to_string();
            obj.insert("status".into(), json!({"queued": queued, "message": message, "rc": rc, "reason": reason}));
        }
    }
    v
}

fn respond_config(req: Request, state: &State, with_status: bool) {
    respond_json(req, 200, config_value(state, with_status));
}

fn current_channel_quality(state: &State) -> (String, String) {
    if let Some((cid, q)) = state.proxy.current_playback() {
        return (cid, q);
    }
    if let Ok(text) = fs::read_to_string(state.cfg.native_state_dir.join("playback.json")) {
        if let Ok(v) = serde_json::from_str::<Value>(&text) {
            let cid = v.get("channel_id").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let q = v.get("quality").and_then(|x| x.as_str()).unwrap_or("hd").to_string();
            if !cid.is_empty() { return (cid, q); }
        }
    }
    (String::new(), NativeConfig::load(&state.cfg.native_config_path).quality)
}

fn channel_lines(state: &State, q: &HashMap<String, String>) -> Result<Value, String> {
    let (cur_id, cur_q) = current_channel_quality(state);
    let channel_id = q.get("channel_id").cloned().filter(|s| !s.is_empty()).unwrap_or(cur_id);
    if channel_id.is_empty() { return Err("尚未开始播放，请先返回直播再打开线路切换".into()); }
    let chs = state.chans.snapshot_or_refresh(&state.cfg)?;
    let Some(ch) = chs.iter().find(|c| c.id == channel_id) else { return Err("频道不存在".into()); };
    let quality = q.get("quality").cloned().filter(|s| !s.is_empty()).unwrap_or(cur_q);
    let http = native_epg::proxy_urls(&ch.urls, &quality);
    let overrides = state.overrides_snapshot();
    let cfg = NativeConfig::load(&state.cfg.native_config_path);
    let saved_line = overrides.get(&channel_id).copied().unwrap_or(cfg.line);
    let effective = if http.is_empty() { 0 } else { saved_line.min(http.len() - 1) };
    let lines: Vec<Value> = http.iter().enumerate().take(MAX_LINES).map(|(i, u)| json!({
        "index": i,
        "label": format!("线路{}", i + 1),
        "host": native_epg::url_host(u),
        "active": i == effective,
    })).collect();
    let message = if lines.is_empty() { "当前节目没有可切换的线路" } else { "" };
    Ok(json!({
        "ok": true,
        "channel_id": channel_id,
        "channel_name": ch.name,
        "quality": quality,
        "effective_line": effective,
        "saved_line": saved_line,
        "overridden": overrides.contains_key(&channel_id),
        "proxy_supported": !lines.is_empty(),
        "lines": lines,
        "message": message,
    }))
}

fn channel_line(state: &State, body: &[u8]) -> Result<Value, String> {
    let req: Value = serde_json::from_slice(body).map_err(|e| format!("请求 JSON 格式错误: {e}"))?;
    let channel_id = req.get("channel_id").and_then(|v| v.as_str()).unwrap_or("").to_string();
    let line = req.get("line").and_then(|v| v.as_u64()).map(|v| v as usize).ok_or_else(|| "缺少 line".to_string())?;
    if channel_id.is_empty() { return Err("缺少 channel_id".into()); }
    if line >= MAX_LINES { return Err(format!("line 只能是 0-{}", MAX_LINES - 1)); }
    let chs = state.chans.snapshot_or_refresh(&state.cfg)?;
    let Some(ch) = chs.iter().find(|c| c.id == channel_id) else { return Err("频道不存在".into()); };
    let quality = req.get("quality").and_then(|v| v.as_str()).filter(|s| !s.is_empty())
        .map(|s| s.to_string())
        .unwrap_or_else(|| NativeConfig::load(&state.cfg.native_config_path).quality);
    let http = native_epg::proxy_urls(&ch.urls, &quality);
    if http.is_empty() { return Err("当前节目没有可切换的线路".into()); }
    if line >= http.len() { return Err(format!("当前节目没有这条可用线路（共 {} 条）", http.len().min(MAX_LINES))); }
    state.proxy.set_override(&channel_id, line);
    {
        let mut g = state.overrides.lock().unwrap_or_else(|e| e.into_inner());
        g.insert(channel_id.clone(), line);
        let mut text = String::new();
        for (k, v) in g.iter() { text.push_str(&format!("{}={}\n", k, v)); }
        let _ = fs::write(state.cfg.native_state_dir.join("channel_lines.txt"), text);
    }
    // 只保存单频道线路记忆；重载当前频道由插件直接调用原生 switchChannel 完成，
    // 不再发送 CH+ / CH-，避免老电视时序错位时切到相邻频道。
    let apply = req.get("apply").and_then(|v| v.as_bool()).unwrap_or(false);
    Ok(json!({
        "ok": true,
        "channel_id": channel_id,
        "line": line,
        "url": http[line],
        "saved": true,
        "apply": apply,
        "reload": false,
        "note": "已记住该节目线路，由插件直接重载当前频道"
    }))
}

fn playback_channel_id(state: &State) -> Option<String> {
    let text = fs::read_to_string(state.cfg.native_state_dir.join("playback.json")).ok()?;
    let v: Value = serde_json::from_str(&text).ok()?;
    let cid = v.get("channel_id")?.as_str()?.trim().to_string();
    if cid.is_empty() { None } else { Some(cid) }
}

/// 开机预加载：本机服务一启动就读上次播放频道并预热，解决开机 WiFi/服务晚就绪导致的首屏无信号。
fn start_boot_prewarm(state: Arc<State>) {
    thread::spawn(move || {
        let started = Instant::now();
        while started.elapsed() < Duration::from_secs(120) {
            let nc = NativeConfig::load(&state.cfg.native_config_path);
            if nc.boot_guard == "off" {
                return;
            }
            let Some(chs) = state.chans.snapshot() else {
                thread::sleep(Duration::from_secs(1));
                continue;
            };
            let Some(cid) = playback_channel_id(&state) else { return; };
            if !chs.iter().any(|c| c.id == cid) {
                thread::sleep(Duration::from_secs(1));
                continue;
            }
            let _ = state.proxy.prewarm(&cid, &chs, false);
            return;
        }
    });
}

fn read_body(req: &mut Request, limit: usize) -> Vec<u8> {
    let n = req.body_length().unwrap_or(0).min(limit);
    let mut body = Vec::new();
    let _ = req.as_reader().take(n as u64).read_to_end(&mut body);
    body.truncate(limit);
    body
}

fn respond_json(req: Request, code: u16, v: Value) {
    let ct = Header::from_bytes(&b"Content-Type"[..], &b"application/json; charset=utf-8"[..]).unwrap();
    let resp = Response::from_string(v.to_string()).with_status_code(StatusCode(code)).with_header(ct);
    let _ = req.respond(add_cors(resp));
}

fn parse_query(qs: &str) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for pair in qs.split('&') {
        if pair.is_empty() { continue; }
        let (k, v) = pair.split_once('=').unwrap_or((pair, ""));
        out.insert(url_decode(k), url_decode(v));
    }
    out
}

fn url_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'+' => { out.push(b' '); i += 1; }
            b'%' if i + 2 < b.len() => {
                if let Ok(v) = u8::from_str_radix(&s[i + 1..i + 3], 16) { out.push(v); i += 3; } else { out.push(b[i]); i += 1; }
            }
            c => { out.push(c); i += 1; }
        }
    }
    String::from_utf8_lossy(&out).to_string()
}

fn parse_overrides(data: &str) -> HashMap<String, usize> {
    let mut map = HashMap::new();
    for line in data.lines() {
        let line = line.trim();
        if line.is_empty() || line.starts_with('#') { continue; }
        let Some((k, v)) = line.split_once('=') else { continue };
        let k = k.trim();
        if k.is_empty() { continue; }
        if let Ok(n) = v.trim().parse::<usize>() {
            if n < MAX_LINES { map.insert(k.to_string(), n); }
        }
    }
    map
}

fn add_cors<R: Read>(resp: Response<R>) -> Response<R> {
    let origin = Header::from_bytes(&b"Access-Control-Allow-Origin"[..], &b"*"[..]).unwrap();
    let methods = Header::from_bytes(&b"Access-Control-Allow-Methods"[..], &b"GET, POST, OPTIONS"[..]).unwrap();
    let headers = Header::from_bytes(&b"Access-Control-Allow-Headers"[..], &b"Content-Type"[..]).unwrap();
    resp.with_header(origin).with_header(methods).with_header(headers)
}
