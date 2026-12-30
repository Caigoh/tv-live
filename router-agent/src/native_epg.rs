use crate::epg::normalize_key;
use crate::model::{Channel, Program};
use crate::native_config::MAX_LINES;
use std::collections::{BTreeMap, HashMap};

const CHANNEL_TYPE_IPLIVE: i64 = 5180001;

/// 生成酷开原生 IPLive 使用的 epg.db 初始化 SQL。
pub fn build_sql(
    channels: &[Channel],
    programs: &HashMap<String, Vec<Program>>,
    now_ts: i64,
) -> Result<String, String> {
    build_sql_with_prefs(channels, programs, now_ts, "hd", 0)
}

pub fn build_sql_with_prefs(
    channels: &[Channel],
    programs: &HashMap<String, Vec<Program>>,
    now_ts: i64,
    quality: &str,
    line: usize,
) -> Result<String, String> {
    build_sql_with_options(
        channels,
        programs,
        now_ts,
        quality,
        line,
        false,
        0,
        false,
        "http://127.0.0.1:21088",
    )
}

/// 完整选项：可代理的频道一律写入本机 HLS 代理 URL（缓冲/线路选择/自动切线路都走同一管道）；
/// 只有纯 HTTPS、代理无法拉取的频道保留直连源。
#[allow(clippy::too_many_arguments)]
pub fn build_sql_with_options(
    channels: &[Channel],
    programs: &HashMap<String, Vec<Program>>,
    now_ts: i64,
    quality: &str,
    line: usize,
    buffer_enabled: bool,
    buffer_delay: usize,
    auto_line: bool,
    proxy_base: &str,
) -> Result<String, String> {
    if channels.is_empty() {
        return Err("频道列表为空".into());
    }
    let mut sql = String::with_capacity(512 * 1024);
    sql.push_str("PRAGMA journal_mode=DELETE;\nPRAGMA synchronous=OFF;\nBEGIN;\n");
    sql.push_str("CREATE TABLE android_metadata (locale TEXT);\n");
    sql.push_str("CREATE TABLE category (cg_id integer primary key,cg_name text);\n");
    sql.push_str("CREATE TABLE channel (idx integer primary key AUTOINCREMENT,ch_id NUMERIC,ch_name TEXT,ch_url TEXT,ch_urls TEXT,seek_urls TEXT,ch_icon TEXT,ch_type NUMERIC,first_chars TEXT,parent_id INTEGER);\n");
    sql.push_str("CREATE TABLE program (pg_id integer primary key AUTOINCREMENT,ch_id NUMERIC,pg_name TEXT, pg_url TEXT, pg_thumb TEXT, start_time NUMERIC,end_time NUMERIC,cg_id NUMERIC);\n");
    sql.push_str("CREATE TABLE epgbase (ch_id INTEGER,ch_name TEXT primary key);\n");
    sql.push_str("INSERT INTO android_metadata(locale) VALUES('zh_CN');\n");

    let mut group_ids: BTreeMap<String, i64> = BTreeMap::new();
    let mut group_order: Vec<(i64, String)> = Vec::new();
    for c in channels {
        let g = clean_group(&c.group);
        if !group_ids.contains_key(&g) {
            let id = 100 + group_order.len() as i64 + 1;
            group_ids.insert(g.clone(), id);
            group_order.push((id, g));
        }
    }
    for (cg_id, name) in &group_order {
        sql.push_str(&format!("INSERT INTO category(cg_id,cg_name) VALUES({},{});\n", cg_id, sql_str(name)));
    }

    let day_start = (now_ts + 8 * 3600).div_euclid(86400) * 86400 - 8 * 3600;
    let min_ts = day_start - 3 * 86400;
    let max_ts = day_start + 4 * 86400;

    let mut seq = 0i64;
    let mut program_count = 0usize;
    for c in channels {
        let ordered = ordered_urls(&c.urls, quality);
        let pick = if !ordered.is_empty() {
            let delay = if buffer_enabled { buffer_delay.min(30) } else { 0 };
            format!(
                "{}/live/{}.m3u8?q={}&l={}&d={}&a={}",
                proxy_base.trim_end_matches('/'),
                c.id,
                normalize_quality(quality),
                line.min(MAX_LINES - 1),
                delay,
                if auto_line { 1 } else { 0 }
            )
        } else {
            String::new()
        };
        if pick.is_empty() {
            continue;
        }
        seq += 1;
        let name = c.name.trim();
        if name.is_empty() {
            continue;
        }
        let g = clean_group(&c.group);
        let cg_id = *group_ids.get(&g).unwrap_or(&101);
        let key = normalize_key(name);
        let mut rows: Vec<&Program> = programs
            .get(&key)
            .map(|v| v.iter().filter(|p| p.stop_ts >= min_ts && p.start_ts <= max_ts).collect())
            .unwrap_or_default();
        rows.sort_by_key(|p| p.start_ts);

        sql.push_str(&format!(
            "INSERT INTO channel(ch_id,ch_name,ch_url,ch_urls,seek_urls,ch_icon,ch_type,first_chars,parent_id) VALUES({},{},{},{},'[]',{},{},{},{});\n",
            seq,
            sql_str(name),
            sql_str(&pick),
            sql_str(&format!("{}#", pick)),
            sql_str(c.logo.trim()),
            CHANNEL_TYPE_IPLIVE,
            sql_str(name),
            cg_id
        ));
        sql.push_str(&format!("INSERT INTO epgbase(ch_id,ch_name) VALUES({},{});\n", seq, sql_str(name)));

        if rows.is_empty() {
            // 兜底节目单按 4 小时时间块锚定：任意时刻都在当前节目区间内，
            // 时间戳 4 小时才变化一次，减少 eMMC 写入。
            let now_t = if c.epg_now.trim().is_empty() { "精彩节目".to_string() } else { c.epg_now.trim().to_string() };
            let next_t = if c.epg_next.trim().is_empty() { "精彩节目".to_string() } else { c.epg_next.trim().to_string() };
            let block = (now_ts + 8 * 3600).div_euclid(4 * 3600) * 4 * 3600 - 8 * 3600;
            sql.push_str(&program_sql(seq, &now_t, "", block, block + 4 * 3600, cg_id));
            sql.push_str(&program_sql(seq, &next_t, "", block + 4 * 3600, block + 8 * 3600, cg_id));
            program_count += 2;
        } else {
            for p in rows {
                if p.stop_ts <= p.start_ts {
                    continue;
                }
                let title = if p.title.trim().is_empty() { "精彩节目".to_string() } else { p.title.trim().to_string() };
                sql.push_str(&program_sql(seq, &title, "", p.start_ts, p.stop_ts, cg_id));
                program_count += 1;
            }
        }
    }
    if seq == 0 {
        return Err("没有可用的频道播放地址".into());
    }
    sql.push_str("CREATE INDEX idx_ch_id ON channel(ch_id);\n");
    sql.push_str("CREATE INDEX idx_pg_ch ON program(ch_id);\n");
    sql.push_str("COMMIT;\n");
    if program_count == 0 {
        return Err("没有生成任何节目数据".into());
    }
    Ok(sql)
}

fn program_sql(ch_id: i64, title: &str, url: &str, start: i64, stop: i64, cg_id: i64) -> String {
    format!(
        "INSERT INTO program(ch_id,pg_name,pg_url,pg_thumb,start_time,end_time,cg_id) VALUES({},{},{},'',{},{},{});\n",
        ch_id,
        sql_str(title),
        sql_str(url),
        start,
        stop,
        cg_id
    )
}

fn is_http_url(u: &str) -> bool {
    u.starts_with("http://") || u.starts_with("https://")
}

fn normalize_quality(quality: &str) -> &'static str {
    if quality.eq_ignore_ascii_case("sd") {
        "sd"
    } else if quality.eq_ignore_ascii_case("uhd") {
        "uhd"
    } else {
        "hd"
    }
}

fn is_uhd_url(u: &str) -> bool {
    let lower = u.to_ascii_lowercase();
    ["4k", "8k", "uhd", "2160", "4320"].iter().any(|k| lower.contains(k))
}

fn is_hd_url(u: &str) -> bool {
    let lower = u.to_ascii_lowercase();
    ["hq", "hd", "1080", "720p", "4k", "8k", "uhd", "2160", "4320"].iter().any(|k| lower.contains(k))
}

/// 去重并按清晰度偏好分组，组内 http 在前；完整候选（含 https）用于直连与展示。
pub(crate) fn ordered_urls(urls: &[String], quality: &str) -> Vec<String> {
    let mut seen: Vec<&str> = Vec::new();
    for raw in urls {
        let u = raw.trim();
        if u.is_empty() || !is_http_url(u) || seen.contains(&u) {
            continue;
        }
        seen.push(u);
    }
    let quality = normalize_quality(quality);
    let mut preferred: Vec<&str> = Vec::new();
    let mut fallback: Vec<&str> = Vec::new();
    for u in &seen {
        let is_preferred = match quality {
            "uhd" => is_uhd_url(u),
            "sd" => !is_hd_url(u),
            _ => is_hd_url(u),
        };
        if is_preferred { preferred.push(*u); } else { fallback.push(*u); }
    }
    if quality == "uhd" {
        fallback.sort_by_key(|u| if is_hd_url(u) { 0 } else { 1 });
    }
    if preferred.is_empty() {
        preferred = std::mem::take(&mut fallback);
    }
    let mut ordered: Vec<&str> = preferred.iter().copied().filter(|u| u.starts_with("http://")).collect();
    ordered.extend(preferred.iter().copied().filter(|u| u.starts_with("https://")));
    ordered.extend(fallback.iter().copied().filter(|u| u.starts_with("http://")));
    ordered.extend(fallback.iter().copied().filter(|u| u.starts_with("https://")));
    ordered.into_iter().map(|u| u.to_string()).collect()
}

/// 代理候选源（HTTP/HTTPS 都支持，线路序号按这个列表解释，0..MAX_LINES）。
pub(crate) fn proxy_urls(urls: &[String], quality: &str) -> Vec<String> {
    ordered_urls(urls, quality)
}

pub(crate) fn pick_url(urls: &[String], quality: &str, line: usize) -> String {
    let ordered = ordered_urls(urls, quality);
    ordered
        .get(line.min(MAX_LINES - 1))
        .or_else(|| ordered.first())
        .cloned()
        .unwrap_or_default()
}

pub(crate) fn is_hd_quality_url(u: &str) -> bool {
    is_hd_url(u)
}

pub(crate) fn url_host(u: &str) -> String {
    let rest = u.split_once("://").map(|(_, r)| r).unwrap_or(u);
    rest.split('/').next().unwrap_or(rest).to_string()
}

#[derive(Clone, Debug)]
pub struct LineMeta {
    pub index: usize,
    pub coverage: usize,
    pub total: usize,
    pub sample_channel: String,
    pub sample_host: String,
    pub sample_hd: bool,
}

pub fn line_meta(channels: &[Channel], quality: &str) -> Vec<LineMeta> {
    let total = channels.len();
    let mut out = Vec::new();
    for line in 0..MAX_LINES {
        let mut coverage = 0;
        let mut sample_channel = String::new();
        let mut sample_url = String::new();
        for c in channels {
            let http = proxy_urls(&c.urls, quality);
            if http.len() > line {
                coverage += 1;
                if sample_url.is_empty() {
                    sample_channel = c.name.clone();
                    sample_url = http[line].clone();
                }
            }
        }
        out.push(LineMeta {
            index: line,
            coverage,
            total,
            sample_channel,
            sample_host: url_host(&sample_url),
            sample_hd: is_hd_url(&sample_url),
        });
    }
    out
}

fn clean_group(group: &str) -> String {
    let cleaned: String = group
        .chars()
        .filter(|c| {
            let n = *c as u32;
            !(0x2600..=0x27BF).contains(&n)
                && !(0xFE00..=0xFE0F).contains(&n)
                && n < 0x1F000
                && n != 0x200D
        })
        .collect();
    let cleaned = cleaned.trim().trim_matches('️').trim();
    if cleaned.is_empty() { "其他频道".to_string() } else { cleaned.to_string() }
}

fn sql_str(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('\'');
    for ch in s.chars() {
        if ch == '\0' { continue; }
        if ch == '\'' { out.push_str("''"); } else { out.push(ch); }
    }
    out.push('\'');
    out
}


/// 老酷开电视（Android 4.2/API17）硬解 4K/8K 码流容易过载重启：识别所有 4K/8K/UHD 频道。
pub fn is_uhd_channel(c: &Channel) -> bool {
    let mut hay = format!("{} {}", c.name, c.group).to_uppercase();
    for u in &c.urls {
        hay.push(' ');
        hay.push_str(&u.to_uppercase());
    }
    hay.contains("4K") || hay.contains("8K") || hay.contains("2160") || hay.contains("UHD")
}

fn norm_uhd_name(s: &str) -> String {
    s.chars()
        .filter(|ch| !ch.is_whitespace() && *ch != '-' && *ch != '_')
        .collect::<String>()
        .to_uppercase()
}

/// 把 4K/8K 频道映射到同名的普通频道（CCTV-16 4K→CCTV-16、浙江卫视4K→浙江卫视等）。
pub fn uhd_fallback<'a>(channels: &'a [Channel], uhd: &Channel) -> Option<&'a Channel> {
    let norm = norm_uhd_name(&uhd.name);
    let mut base = norm.as_str();
    if base == "CCTV4K" {
        base = "CCTV4";
    } else if base == "CCTV8K" {
        base = "CCTV8";
    } else {
        for suffix in ["超高清", "2160P", "UHD", "4K", "8K"] {
            if let Some(stripped) = base.strip_suffix(suffix) {
                base = stripped;
                break;
            }
        }
    }
    let base = base.trim_matches(|ch| ch == '-' || ch == '_');
    if base.is_empty() {
        return None;
    }
    let mut prefix_match: Option<&Channel> = None;
    for c in channels {
        if c.id == uhd.id || is_uhd_channel(c) {
            continue;
        }
        let cn = norm_uhd_name(&c.name);
        if cn == base {
            return Some(c);
        }
        if prefix_match.is_none() && base.chars().count() >= 2 && cn.starts_with(base) {
            prefix_match = Some(c);
        }
    }
    prefix_match
}

/// 解析要实际代理播放的频道：非 4K/8K 或 allow 原样返回；auto 自动降级；block 拒绝。
pub fn resolve_uhd<'a>(
    channels: &'a [Channel],
    channel: &'a Channel,
    policy: &str,
) -> Result<&'a Channel, String> {
    if !is_uhd_channel(channel) || policy.eq_ignore_ascii_case("allow") {
        return Ok(channel);
    }
    if policy.eq_ignore_ascii_case("block") {
        return Err(format!("{} 为 4K/8K 频道，已按兼容保护设置禁止播放", channel.name));
    }
    match uhd_fallback(channels, channel) {
        Some(c) => Ok(c),
        None => Err(format!("{} 仅有 4K/8K 源，老电视无法安全播放", channel.name)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::Program;

    #[test]
    fn builds_valid_sql_for_channel_and_programme() {
        let mut ch = Channel::new("CCTV-1", "📺央视频道", "http://logo/1.png", "https://a/x.m3u8");
        ch.urls.push("http://b/live.m3u8".into());
        ch.epg_now = "新闻".into();
        let now = 1798600000i64;
        let mut progs = HashMap::new();
        progs.insert(normalize_key("CCTV-1"), vec![Program {
            channel: "CCTV-1".into(),
            title: "新闻联播".into(),
            start_ts: now - 600,
            stop_ts: now + 600,
        }]);
        let sql = build_sql(&[ch], &progs, now).unwrap();
        assert!(sql.contains("INSERT INTO category(cg_id,cg_name) VALUES(101,'央视频道');"));
        assert!(sql.contains("/live/ch_"));
        assert!(sql.contains("?q=hd&l=0&d=0&a=0#'"));
        assert!(sql.contains("'新闻联播'"));
        assert!(sql.contains("COMMIT;"));
    }

    #[test]
    fn https_channel_also_uses_proxy() {
        let mut ch = Channel::new("HTTPS-ONLY", "测试", "", "https://a/live.m3u8");
        ch.epg_now = "测试".into();
        let now = 1798600000i64;
        let mut progs = HashMap::new();
        progs.insert(normalize_key("HTTPS-ONLY"), vec![Program {
            channel: "HTTPS-ONLY".into(),
            title: "测试节目".into(),
            start_ts: now - 600,
            stop_ts: now + 600,
        }]);
        let sql = build_sql_with_options(&[ch], &progs, now, "hd", 0, false, 0, false, "http://127.0.0.1:21088").unwrap();
        assert!(sql.contains("/live/ch_"));
        assert!(!sql.contains("'https://a/live.m3u8#'"));
    }

    #[test]
    fn fallback_programme_covers_now_in_four_hour_block() {
        let ch = Channel::new("FALLBACK", "测试", "", "http://a/live.m3u8");
        let now = 1798600000i64;
        let sql = build_sql_with_options(&[ch], &HashMap::new(), now, "hd", 0, false, 0, false, "http://127.0.0.1:21088");
        // build_sql requires non-empty programs? It fails only when program_count==0; fallback still generates programs.
        let sql = sql.unwrap();
        let block = (now + 8 * 3600).div_euclid(4 * 3600) * 4 * 3600 - 8 * 3600;
        assert!(block <= now && now < block + 8 * 3600);
        assert!(sql.contains(&format!(",{},{}", block, block + 4 * 3600)));
    }

    #[test]
    fn escapes_quotes() {
        assert_eq!(sql_str("a'b"), "'a''b'");
        assert_eq!(clean_group("📡卫视频道"), "卫视频道");
        assert_eq!(clean_group("⚽体育频道"), "体育频道");
    }

    #[test]
    fn quality_and_line_pick_urls() {
        let urls = vec![
            "http://a/plain.m3u8".into(),
            "https://b/G_CCTV-1-HQ/index.m3u8".into(),
            "http://c/G_CCTV-1-HQ/index.m3u8".into(),
            "http://d/backup.m3u8".into(),
        ];
        assert!(pick_url(&urls, "hd", 0).starts_with("http://c/"));
        assert!(pick_url(&urls, "hd", 1).starts_with("https://b/"));
        assert!(pick_url(&urls, "hd", 4).starts_with("http://c/"));
        assert!(pick_url(&urls, "sd", 0).starts_with("http://a/"));
        assert!(pick_url(&urls, "sd", 1).starts_with("http://d/"));
        let ordered = proxy_urls(&urls, "hd");
        assert_eq!(ordered.len(), 4);
        assert!(ordered[0].starts_with("http://c/"));
    }

    #[test]
    fn line_meta_has_ten_entries() {
        let ch = Channel::new("X", "组", "", "http://a/1.m3u8");
        let meta = line_meta(&[ch], "hd");
        assert_eq!(meta.len(), MAX_LINES);
        assert_eq!(meta[0].coverage, 1);
        assert_eq!(meta[9].coverage, 0);
    }

    #[test]
    fn uhd_resolve_maps_to_normal_channels() {
        let chans = vec![
            Channel::new("CCTV-16", "央视频道", "", "http://a/c16.m3u8"),
            Channel::new("CCTV-16 4K", "4K/8K专区", "", "http://a/c164k.m3u8"),
            Channel::new("CCTV-4", "央视频道", "", "http://a/c4.m3u8"),
            Channel::new("CCTV-4K", "4K/8K专区", "", "http://a/c4k.m3u8"),
            Channel::new("河北卫视", "卫视频道", "", "http://a/hb.m3u8"),
            Channel::new("河北4K", "4K/8K专区", "", "http://a/hb4k.m3u8"),
            Channel::new("苏州新闻综合", "地方频道", "", "http://a/sz.m3u8"),
            Channel::new("苏州4K", "4K/8K专区", "", "https://a/sz4k.m3u8"),
        ];
        let find = |n: &str| chans.iter().find(|c| c.name == n).unwrap();
        let c16 = resolve_uhd(&chans, find("CCTV-16 4K"), "auto").unwrap();
        assert_eq!(c16.name, "CCTV-16");
        let c4 = resolve_uhd(&chans, find("CCTV-4K"), "auto").unwrap();
        assert_eq!(c4.name, "CCTV-4");
        let hb = resolve_uhd(&chans, find("河北4K"), "auto").unwrap();
        assert_eq!(hb.name, "河北卫视");
        let sz = resolve_uhd(&chans, find("苏州4K"), "auto").unwrap();
        assert_eq!(sz.name, "苏州新闻综合");
        assert!(resolve_uhd(&chans, find("CCTV-16 4K"), "block").is_err());
        assert_eq!(resolve_uhd(&chans, find("CCTV-16 4K"), "allow").unwrap().name, "CCTV-16 4K");
        assert_eq!(resolve_uhd(&chans, find("CCTV-16"), "auto").unwrap().name, "CCTV-16");
    }
}
