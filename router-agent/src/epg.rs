use crate::model::Program;
use std::collections::HashMap;

/// 从 XMLTV 文本中提取 [min_ts, max_ts] 窗口内的节目并按归一化频道名分组
pub fn program_map_in_window(xml: &str, min_ts: i64, max_ts: i64) -> HashMap<String, Vec<Program>> {
    let mut map: HashMap<String, Vec<Program>> = HashMap::new();
    for p in scan_programmes(xml) {
        if p.stop_ts >= min_ts && p.start_ts <= max_ts {
            map.entry(normalize_key(&p.channel)).or_default().push(p);
        }
    }
    for list in map.values_mut() {
        dedupe_overlapping(list);
    }
    map
}

/// 多个 EPG 源（如 51zmt + fanmingming）会给出同一节目、时间相差几十秒的重复条目；
/// 原生节目单里会显示两条几乎相同的节目，这里按标题和重叠区间去重。
fn dedupe_overlapping(list: &mut Vec<Program>) {
    list.retain(|p| !p.title.trim().is_empty() && p.stop_ts > p.start_ts);
    list.sort_by_key(|p| (p.start_ts, -p.stop_ts));
    let mut out: Vec<Program> = Vec::with_capacity(list.len());
    for p in list.drain(..) {
        if let Some(last) = out.last() {
            let same_title = normalize_key(&p.title) == normalize_key(&last.title);
            let overlaps = p.start_ts < last.stop_ts;
            let near_duplicate = same_title && p.start_ts <= last.start_ts + 600 && overlaps;
            let contained = p.start_ts >= last.start_ts && p.stop_ts <= last.stop_ts;
            if near_duplicate || contained {
                continue;
            }
        }
        out.push(p);
    }
    *list = out;
}

/// 从节目列表挑出当前正在播与下一档标题
pub fn current_next_from_list(list: &[Program], now_ts: i64) -> (String, String) {
    let mut now_title = String::new();
    let mut next_title = String::new();
    for p in list {
        if p.start_ts <= now_ts && now_ts < p.stop_ts {
            now_title = p.title.clone();
            if !next_title.is_empty() {
                break;
            }
        } else if p.start_ts > now_ts && next_title.is_empty() {
            next_title = p.title.clone();
            if !now_title.is_empty() {
                break;
            }
        }
    }
    (now_title, next_title)
}

/// 从 XMLTV 文本中提取节目，仅保留 [now-2h, now+3h] 窗口内的数据避免撑大软路由内存
pub fn current_program_map(xml: &str, now_ts: i64) -> HashMap<String, (String, String)> {
    let map = program_map_in_window(xml, now_ts - 7200, now_ts + 10800);
    map.into_iter()
        .map(|(k, list)| (k, current_next_from_list(&list, now_ts)))
        .collect()
}

pub fn normalize_key(name: &str) -> String {
    name.chars().filter(|c| !c.is_whitespace() && *c != '-' && *c != '_').collect::<String>().to_lowercase()
}

fn scan_programmes(xml: &str) -> Vec<Program> {
    let mut result = Vec::new();
    let mut pos = 0;
    while let Some(start_rel) = xml[pos..].find("<programme") {
        let start = pos + start_rel;
        let tag_end = match xml[start..].find('>') {
            Some(e) => start + e,
            None => break,
        };
        let open_tag = &xml[start..=tag_end];
        let close_rel = match xml[tag_end..].find("</programme>") {
            Some(e) => tag_end + e,
            None => break,
        };
        let body = &xml[tag_end + 1..close_rel];
        if let (Some(ch), Some(st), Some(sp)) = (
            xml_attr(open_tag, "channel"),
            xml_attr(open_tag, "start").and_then(|s| parse_xmltv_time(&s)),
            xml_attr(open_tag, "stop").and_then(|s| parse_xmltv_time(&s)),
        ) {
            result.push(Program { channel: ch, title: extract_title(body), start_ts: st, stop_ts: sp });
        }
        pos = close_rel + "</programme>".len();
    }
    result
}

fn xml_attr(tag: &str, key: &str) -> Option<String> {
    let needle = format!("{}=\"", key);
    let pos = tag.find(&needle)? + needle.len();
    let end = tag[pos..].find('"')?;
    Some(tag[pos..pos + end].to_string())
}

fn extract_title(body: &str) -> String {
    if let Some(s) = body.find("<title") {
        if let Some(gt) = body[s..].find('>') {
            let t_start = s + gt + 1;
            if let Some(et) = body[t_start..].find("</title>") {
                return unescape_xml(body[t_start..t_start + et].trim());
            }
        }
    }
    String::new()
}

fn unescape_xml(s: &str) -> String {
    s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
}

/// XMLTV 时间格式: YYYYMMDDHHMMSS +0800，缺省时区按 UTC 处理
pub fn parse_xmltv_time(s: &str) -> Option<i64> {
    let s = s.trim();
    if s.len() < 14 { return None; }
    let year: i64 = s.get(0..4)?.parse().ok()?;
    let month: i64 = s.get(4..6)?.parse().ok()?;
    let day: i64 = s.get(6..8)?.parse().ok()?;
    let hour: i64 = s.get(8..10)?.parse().ok()?;
    let minute: i64 = s.get(10..12)?.parse().ok()?;
    let second: i64 = s.get(12..14)?.parse().ok()?;
    if !(1..=12).contains(&month) || !(1..=31).contains(&day) { return None; }

    let mut tz_offset = 0i64;
    let rest = s[14..].trim();
    if rest.len() >= 5 {
        let sign = match rest.as_bytes()[0] {
            b'+' => 1i64,
            b'-' => -1i64,
            _ => 1i64,
        };
        let th: i64 = rest.get(1..3).and_then(|v| v.parse().ok()).unwrap_or(0);
        let tm: i64 = rest.get(3..5).and_then(|v| v.parse().ok()).unwrap_or(0);
        tz_offset = sign * (th * 3600 + tm * 60);
    }

    let days = days_from_civil(year, month, day);
    Some(days * 86400 + hour * 3600 + minute * 60 + second - tz_offset)
}

/// Howard Hinnant 公历转 1970-01-01 起天数（纯整数精确算法，不依赖系统时区库）
fn days_from_civil(mut y: i64, m: i64, d: i64) -> i64 {
    if m <= 2 { y -= 1; }
    let era = (if y >= 0 { y } else { y - 399 }) / 400;
    let yoe = y - era * 400;
    let mp = m + if m > 2 { -3 } else { 9 };
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146097 + doe - 719468
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dedupes_same_program_from_two_epg_sources() {
        let xml = "<tv>\
            <programme channel=\"CCTV-1\" start=\"20261229190000 +0800\" stop=\"20261229200000 +0800\"><title>晚间新闻</title></programme>\
            <programme channel=\"CCTV-1\" start=\"20261229190045 +0800\" stop=\"20261229200045 +0800\"><title>晚间新闻</title></programme>\
            <programme channel=\"CCTV-1\" start=\"20261229200000 +0800\" stop=\"20261229210000 +0800\"><title>焦点访谈</title></programme></tv>";
        let min = parse_xmltv_time("20261229000000 +0800").unwrap();
        let max = parse_xmltv_time("20261230000000 +0800").unwrap();
        let map = program_map_in_window(xml, min, max);
        let list = map.get(&normalize_key("CCTV-1")).unwrap();
        assert_eq!(list.len(), 2);
        assert_eq!(list[0].title, "晚间新闻");
        assert_eq!(list[1].title, "焦点访谈");
    }

    #[test]
    fn civil_epoch_known_dates() {
        assert_eq!(days_from_civil(1970, 1, 1), 0);
        assert_eq!(days_from_civil(2000, 1, 1) * 86400, 946_684_800);
        // 北京时间 2026-12-29 08:00:00 (+0800) == 2026-12-29 00:00:00 UTC
        let t_cn = parse_xmltv_time("20261229080000 +0800").unwrap();
        let t_utc = parse_xmltv_time("20261229000000 +0000").unwrap();
        assert_eq!(t_cn, t_utc);
    }

    #[test]
    fn slices_current_and_next_program() {
        let xml = "<tv><programme channel=\"CCTV-1\" start=\"20261229000000 +0800\" stop=\"20261229020000 +0800\">\
            <title>新闻联播</title></programme>\
            <programme channel=\"CCTV-1\" start=\"20261229020000 +0800\" stop=\"20261229040000 +0800\">\
            <title>焦点访谈</title></programme></tv>";
        let now = parse_xmltv_time("20261229003000 +0800").unwrap();
        let map = current_program_map(xml, now);
        let (now_t, next_t) = map.get(&normalize_key("cctv1")).unwrap();
        assert_eq!(now_t, "新闻联播");
        assert_eq!(next_t, "焦点访谈");
    }
}
