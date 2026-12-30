use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;

pub const MAX_LINES: usize = 10;

/// 电视端原生菜单/独立 APP 共用的直播同步配置。
///
/// 文件同时被软路由上的 shell 调度器 source，因此使用纯 `KEY='value'` 形式，
/// 且所有写入字段在落盘前都做了字符白名单校验，避免 shell 注入。
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct NativeConfig {
    pub sync_enabled: bool,
    pub cron: String,
    pub boot_sync: bool,
    pub quality: String,
    pub line: usize,
    pub output_res: String,
    /// 缓冲加速（经软路由 HLS 缓存代理，缓解源站抖动）
    pub buffer_enabled: bool,
    /// 延迟缓冲秒数（0/5/10/15；仅 buffer_enabled 时生效）
    pub buffer_delay: usize,
    /// 线路自动切换（代理检测卡顿/失败后自动换下一线路）
    pub auto_line: bool,
    /// 切台防无信号：off 关闭 / warm 预热首片后切 / steady 预热缓冲后切
    pub anti_nosignal: String,
    /// 4K/8K 兼容保护：auto 自动降级普通频道 / block 禁止播放 / allow 允许直出
    pub uhd_policy: String,
    /// 开机防无信号：off 关闭 / warm 只预加载上次频道 / auto 预加载并自动重试起播
    pub boot_guard: String,
    /// 开机续播频道：native 电视原生记住的频道 / last 直播助手上次播放的频道
    pub boot_channel: String,
}

impl Default for NativeConfig {
    fn default() -> Self {
        Self {
            sync_enabled: true,
            cron: "7 * * * *".to_string(),
            boot_sync: true,
            quality: "hd".to_string(),
            line: 0,
            output_res: "1080p".to_string(),
            buffer_enabled: false,
            buffer_delay: 0,
            auto_line: false,
            anti_nosignal: "warm".to_string(),
            uhd_policy: "auto".to_string(),
            boot_guard: "auto".to_string(),
            boot_channel: "native".to_string(),
        }
    }
}

/// POST /api/native/config 的局部更新请求。
#[derive(Clone, Debug, Default, Deserialize)]
pub struct NativeConfigPatch {
    pub sync_enabled: Option<bool>,
    pub cron: Option<String>,
    pub boot_sync: Option<bool>,
    pub quality: Option<String>,
    pub line: Option<usize>,
    pub output_res: Option<String>,
    pub buffer_enabled: Option<bool>,
    pub buffer_delay: Option<usize>,
    pub auto_line: Option<bool>,
    pub anti_nosignal: Option<String>,
    pub uhd_policy: Option<String>,
    pub boot_guard: Option<String>,
    pub boot_channel: Option<String>,
}

impl NativeConfig {
    pub fn load(path: &Path) -> Self {
        match fs::read_to_string(path) {
            Ok(text) => Self::from_kv(&text),
            Err(_) => Self::default(),
        }
    }

    pub fn apply_patch(&mut self, patch: NativeConfigPatch) -> Result<(), String> {
        if let Some(v) = patch.sync_enabled {
            self.sync_enabled = v;
        }
        if let Some(v) = patch.boot_sync {
            self.boot_sync = v;
        }
        if let Some(v) = patch.cron {
            self.cron = validate_cron(&v)?;
        }
        if let Some(v) = patch.quality {
            let q = v.trim().to_ascii_lowercase();
            if q != "hd" && q != "sd" && q != "uhd" {
                return Err("quality 只能是 uhd、hd 或 sd".into());
            }
            self.quality = q;
        }
        if let Some(v) = patch.line {
            if v >= MAX_LINES {
                return Err(format!("line 只能是 0-{}", MAX_LINES - 1));
            }
            self.line = v;
        }
        if let Some(v) = patch.output_res {
            let r = v.trim().to_ascii_lowercase();
            if r != "1080p" && r != "720p" {
                return Err("output_res 只能是 1080p 或 720p".into());
            }
            self.output_res = r;
        }
        if let Some(v) = patch.buffer_enabled {
            self.buffer_enabled = v;
        }
        if let Some(v) = patch.buffer_delay {
            if v > 30 {
                return Err("buffer_delay 只能是 0-30 秒".into());
            }
            self.buffer_delay = v;
        }
        if let Some(v) = patch.auto_line {
            self.auto_line = v;
        }
        if let Some(v) = patch.anti_nosignal {
            let m = v.trim().to_ascii_lowercase();
            if m != "off" && m != "warm" && m != "steady" {
                return Err("anti_nosignal 只能是 off、warm 或 steady".into());
            }
            self.anti_nosignal = m;
        }
        if let Some(v) = patch.uhd_policy {
            let m = v.trim().to_ascii_lowercase();
            if m != "auto" && m != "block" && m != "allow" {
                return Err("uhd_policy 只能是 auto、block 或 allow".into());
            }
            self.uhd_policy = m;
        }
        if let Some(v) = patch.boot_guard {
            let m = v.trim().to_ascii_lowercase();
            if m != "off" && m != "warm" && m != "auto" {
                return Err("boot_guard 只能是 off、warm 或 auto".into());
            }
            self.boot_guard = m;
        }
        if let Some(v) = patch.boot_channel {
            let m = v.trim().to_ascii_lowercase();
            if m != "native" && m != "last" {
                return Err("boot_channel 只能是 native 或 last".into());
            }
            self.boot_channel = m;
        }
        Ok(())
    }

    /// 写入既供 API 读取、又供软路由 shell 直接 source 的配置文件。
    pub fn save(&self, path: &Path) -> Result<(), String> {
        let text = self.to_kv();
        if let Some(parent) = path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let tmp = path.with_extension("tmp");
        fs::write(&tmp, text).map_err(|e| format!("写入配置失败: {e}"))?;
        fs::rename(&tmp, path).map_err(|e| format!("保存配置失败: {e}"))
    }

    /// 输出给 shell source 的格式；所有值均在前面校验过字符范围。
    pub fn to_kv(&self) -> String {
        format!(
            "SYNC_ENABLED={}\nSYNC_CRON='{}'\nBOOT_SYNC={}\nQUALITY='{}'\nLINE={}\nOUTPUT_RES='{}'\nBUFFER_ENABLED={}\nBUFFER_DELAY={}\nAUTO_LINE={}\nANTI_NOSIGNAL='{}'\nUHD_POLICY='{}'\nBOOT_GUARD='{}'\nBOOT_CHANNEL='{}'\n",
            if self.sync_enabled { 1 } else { 0 },
            self.cron,
            if self.boot_sync { 1 } else { 0 },
            self.quality,
            self.line,
            self.output_res,
            if self.buffer_enabled { 1 } else { 0 },
            self.buffer_delay,
            if self.auto_line { 1 } else { 0 },
            self.anti_nosignal,
            self.uhd_policy,
            self.boot_guard,
            self.boot_channel,
        )
    }

    fn from_kv(text: &str) -> Self {
        let mut out = Self::default();
        for raw in text.lines() {
            let line = raw.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let Some((k, v)) = line.split_once('=') else { continue };
            let v = v.trim().trim_matches('\'').trim_matches('"');
            match k.trim() {
                "SYNC_ENABLED" => out.sync_enabled = v == "1" || v.eq_ignore_ascii_case("true"),
                "BOOT_SYNC" => out.boot_sync = v == "1" || v.eq_ignore_ascii_case("true"),
                "SYNC_CRON" => {
                    if validate_cron(v).is_ok() {
                        out.cron = v.to_string();
                    }
                }
                "QUALITY" => {
                    if v.eq_ignore_ascii_case("hd")
                        || v.eq_ignore_ascii_case("sd")
                        || v.eq_ignore_ascii_case("uhd")
                    {
                        out.quality = v.to_ascii_lowercase();
                    }
                }
                "LINE" => {
                    if let Ok(n) = v.parse::<usize>() {
                        if n < MAX_LINES {
                            out.line = n;
                        }
                    }
                }
                "OUTPUT_RES" => {
                    if v.eq_ignore_ascii_case("1080p") || v.eq_ignore_ascii_case("720p") {
                        out.output_res = v.to_ascii_lowercase();
                    }
                }
                "BUFFER_ENABLED" => out.buffer_enabled = v == "1" || v.eq_ignore_ascii_case("true"),
                "AUTO_LINE" => out.auto_line = v == "1" || v.eq_ignore_ascii_case("true"),
                "BUFFER_DELAY" => {
                    if let Ok(n) = v.parse::<usize>() {
                        if n <= 30 { out.buffer_delay = n; }
                    }
                }
                "ANTI_NOSIGNAL" => {
                    let m = v.to_ascii_lowercase();
                    if m == "off" || m == "warm" || m == "steady" { out.anti_nosignal = m; }
                }
                "UHD_POLICY" => {
                    let m = v.to_ascii_lowercase();
                    if m == "auto" || m == "block" || m == "allow" { out.uhd_policy = m; }
                }
                "BOOT_GUARD" => {
                    let m = v.to_ascii_lowercase();
                    if m == "off" || m == "warm" || m == "auto" { out.boot_guard = m; }
                }
                "BOOT_CHANNEL" => {
                    let m = v.to_ascii_lowercase();
                    if m == "native" || m == "last" { out.boot_channel = m; }
                }
                _ => {}
            }
        }
        out
    }
}

/// 校验 5 段 cron：只允许数字和 * / , -，并确保每段语法基本合法。
pub fn validate_cron(input: &str) -> Result<String, String> {
    let parts: Vec<&str> = input.split_whitespace().collect();
    if parts.len() != 5 {
        return Err("cron 必须是 5 段（分 时 日 月 周）".into());
    }
    for (idx, p) in parts.iter().enumerate() {
        if p.is_empty() || p.len() > 32 {
            return Err(format!("cron 第 {} 段为空或过长", idx + 1));
        }
        if !p
            .chars()
            .all(|c| c.is_ascii_digit() || matches!(c, '*' | '/' | ',' | '-'))
        {
            return Err(format!("cron 第 {} 段含非法字符", idx + 1));
        }
        let (max, min) = match idx {
            0 => (59, 0),
            1 => (23, 0),
            2 => (31, 1),
            3 => (12, 1),
            _ => (7, 0),
        };
        validate_cron_field(p, min, max).map_err(|e| format!("cron 第 {} 段无效: {e}", idx + 1))?;
    }
    Ok(parts.join(" "))
}

fn validate_cron_field(field: &str, min: usize, max: usize) -> Result<(), String> {
    for part in field.split(',') {
        if part.is_empty() {
            return Err("存在空的逗号项".into());
        }
        let (range, step) = match part.split_once('/') {
            Some((r, s)) => {
                let step: usize = s.parse().map_err(|_| "步长不是数字")?;
                if step == 0 || step > max + 1 {
                    return Err("步长超出范围".into());
                }
                (r, Some(step))
            }
            None => (part, None),
        };
        let _ = step;
        if range == "*" {
            continue;
        }
        if let Some((a, b)) = range.split_once('-') {
            let a: usize = a.parse().map_err(|_| "范围下界不是数字")?;
            let b: usize = b.parse().map_err(|_| "范围上界不是数字")?;
            if a < min || b > max || a > b {
                return Err("范围超出取值范围".into());
            }
            continue;
        }
        let n: usize = range.parse().map_err(|_| "数字无效")?;
        if n < min || n > max {
            return Err("数值超出范围".into());
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cron_accepts_common_forms() {
        assert_eq!(validate_cron("7 * * * *").unwrap(), "7 * * * *");
        assert_eq!(validate_cron("7   */6 * * *").unwrap(), "7 */6 * * *");
        assert_eq!(validate_cron("0,30 8-22 * * 1-5").unwrap(), "0,30 8-22 * * 1-5");
    }

    #[test]
    fn cron_rejects_bad_input() {
        assert!(validate_cron("7 * * *").is_err());
        assert!(validate_cron("61 * * * *").is_err());
        assert!(validate_cron("7 * * * *;rm -rf /").is_err());
        assert!(validate_cron("*/0 * * * *").is_err());
    }

    #[test]
    fn kv_roundtrip() {
        let mut c = NativeConfig::default();
        c.apply_patch(NativeConfigPatch {
            cron: Some("5 4 * * *".into()),
            quality: Some("sd".into()),
            line: Some(2),
            ..Default::default()
        })
        .unwrap();
        let kv = c.to_kv();
        let back = NativeConfig::from_kv(&kv);
        assert_eq!(back.cron, "5 4 * * *");
        assert_eq!(back.quality, "sd");
        assert_eq!(back.line, 2);
        assert!(back.sync_enabled);
        assert_eq!(back.uhd_policy, "auto");
        assert_eq!(back.boot_guard, "auto");
    }

    #[test]
    fn uhd_and_boot_guard_validation() {
        let mut c = NativeConfig::default();
        c.apply_patch(NativeConfigPatch { uhd_policy: Some("BLOCK".into()), boot_guard: Some("warm".into()), ..Default::default() }).unwrap();
        assert_eq!(c.uhd_policy, "block");
        assert_eq!(c.boot_guard, "warm");
        assert!(c.apply_patch(NativeConfigPatch { uhd_policy: Some("x".into()), ..Default::default() }).is_err());
        assert!(c.apply_patch(NativeConfigPatch { boot_guard: Some("x".into()), ..Default::default() }).is_err());
    }
}