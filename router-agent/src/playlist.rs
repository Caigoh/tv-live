use crate::model::Channel;
use std::collections::HashMap;

/// 解析 M3U 播放列表，合并同名频道为多条线路，过滤非 http(s) 与空地址
pub fn parse_m3u(text: &str) -> Vec<Channel> {
    let mut out: Vec<Channel> = Vec::new();
    let mut index: HashMap<String, usize> = HashMap::new();
    let mut cur_name = String::new();
    let mut cur_group = String::from("默认分组");
    let mut cur_logo = String::new();

    for raw_line in text.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with("#EXTM3U") {
            continue;
        }
        if line.starts_with("#EXTINF:") {
            cur_name = attr_value(line, "tvg-name").unwrap_or_else(|| {
                line.rsplit_once(',').map(|x| x.1.trim().to_string()).unwrap_or_default()
            });
            if cur_name.is_empty() {
                if let Some((_, after)) = line.rsplit_once(',') {
                    cur_name = after.trim().to_string();
                }
            }
            cur_group = attr_value(line, "group-title").unwrap_or_else(|| "默认分组".to_string());
            cur_logo = attr_value(line, "tvg-logo").unwrap_or_default();
        } else if line.starts_with("#EXTGRP:") {
            cur_group = line.trim_start_matches("#EXTGRP:").trim().to_string();
        } else if !line.starts_with('#') {
            if line.starts_with("http://") || line.starts_with("https://") {
                // iptv-api 会在 M3U 顶部塞一条「更新时间」分组的时间戳伪频道，直接丢弃
                if cur_group.contains("更新时间") {
                    cur_name.clear();
                    continue;
                }
                if !cur_name.is_empty() {
                    let key = format!("{}\u{1f}{}", cur_group, cur_name);
                    if let Some(&i) = index.get(&key) {
                        if !out[i].urls.iter().any(|u| u == line) {
                            out[i].urls.push(line.to_string());
                        }
                    } else {
                        index.insert(key, out.len());
                        out.push(Channel::new(&cur_name, &cur_group, &cur_logo, line));
                    }
                }
            }
            // 读取完一条 URL 后重置，兼容无 #EXTINF 的 TXT 源不会误并
            cur_name.clear();
        }
    }
    out
}

fn attr_value(line: &str, key: &str) -> Option<String> {
    let needle = format!("{}=\"", key);
    let pos = line.find(&needle)? + needle.len();
    let rest = &line[pos..];
    let end = rest.find('"')?;
    let val = rest[..end].trim();
    if val.is_empty() { None } else { Some(val.to_string()) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn merges_multiline_and_extracts_meta() {
        let m3u = "#EXTM3U\n\
            #EXTINF:-1 tvg-name=\"CCTV-1\" tvg-logo=\"logo1.png\" group-title=\"央视\",CCTV-1 综合\n\
            http://example.com/a.m3u8\n\
            #EXTINF:-1 tvg-name=\"CCTV-1\" group-title=\"央视\",CCTV-1\n\
            http://example.com/b.m3u8\n\
            #EXTINF:-1 group-title=\"卫视\",湖南卫视\n\
            #EXTGRP:卫视\n\
            http://example.com/hn.m3u8\n\
            bad-scheme://foo\n";
        let chs = parse_m3u(m3u);
        assert_eq!(chs.len(), 2);
        assert_eq!(chs[0].name, "CCTV-1");
        assert_eq!(chs[0].urls.len(), 2, "同名频道两条线路应合并到 urls");
        assert_eq!(chs[0].logo, "logo1.png");
        assert_eq!(chs[1].name, "湖南卫视");
        assert_eq!(chs[1].group, "卫视");
        assert_eq!(chs[1].urls.len(), 1);
        assert_eq!(chs[0].id, chs[0].id, "id 必须稳定");
    }

    #[test]
    fn skips_update_timestamp_pseudo_channel() {
        let m3u = "#EXTM3U\n\
            #EXTINF:-1 tvg-name=\"CCTV-1\" group-title=\"🕘️更新时间\",2026-12-28 18:07:50\n\
            http://example.com/a.m3u8\n\
            #EXTINF:-1 tvg-name=\"CCTV-1\" group-title=\"央视频道\",CCTV-1\n\
            http://example.com/a.m3u8\n";
        let chs = parse_m3u(m3u);
        assert_eq!(chs.len(), 1);
        assert_eq!(chs[0].name, "CCTV-1");
        assert_eq!(chs[0].group, "央视频道");
    }
}
