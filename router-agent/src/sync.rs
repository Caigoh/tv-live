use crate::cache::{self, ChannelCache, EpgCache};
use crate::config::Config;
use crate::native_config::NativeConfig;
use crate::native_epg;
use crate::util;
use std::fs;
use std::path::Path;
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

const BOOT_MARKER: &str = "/data/local/tmp/mytv_boot_sync_done";
const EPG_DB_TARGET: &str = "/data/data/com.tianci.tv/app_epg/epg.db";

/// 电视本机同步循环：开机自动拉取、cron、手动/配置触发的 sync.request。
pub fn start_local_sync(cfg: Config, chans: Arc<ChannelCache>, epg_cache: Arc<EpgCache>) {
    thread::spawn(move || {
        let mut last_minute_key: i64 = -1;
        let mut boot_attempts = 0u32;
        let mut next_boot_at = Instant::now() + Duration::from_secs(2);
        loop {
            let now = util::now_unix();
            let req_path = cfg.native_state_dir.join("sync.request");
            let mut handled = false;
            if req_path.exists() {
                let body = fs::read_to_string(&req_path).unwrap_or_default();
                let _ = fs::remove_file(&req_path);
                let force = body.lines().any(|l| l.trim() == "force=1" || l.trim() == "force=true");
                let reason = body
                    .lines()
                    .find_map(|l| l.trim().strip_prefix("reason="))
                    .unwrap_or("manual")
                    .to_string();
                let reload = body
                    .lines()
                    .find_map(|l| l.trim().strip_prefix("reload="))
                    .map(|v| v != "0" && !v.eq_ignore_ascii_case("false"))
                    .unwrap_or(reason != "cron");
                let _ = do_local_sync(&cfg, &chans, &epg_cache, force, &reason, reload);
                handled = true;
            }
            // 开机同步：每个系统启动周期最多尝试若干次，成功后用 tmpfs 标记避免重启/循环重复拉取。
            if boot_attempts < 8 && Instant::now() >= next_boot_at && !Path::new(BOOT_MARKER).exists() {
                let nc = NativeConfig::load(&cfg.native_config_path);
                if !nc.boot_sync {
                    let _ = fs::write(BOOT_MARKER, "disabled\n");
                } else {
                    match do_local_sync(&cfg, &chans, &epg_cache, true, "boot", true) {
                        Ok(_) => { let _ = fs::write(BOOT_MARKER, "ok\n"); }
                        Err(_) => {
                            boot_attempts += 1;
                            next_boot_at = Instant::now() + Duration::from_secs(20);
                        }
                    }
                }
                handled = true;
            }
            let minute_key = (now + 8 * 3600).div_euclid(60);
            if !handled && minute_key != last_minute_key {
                last_minute_key = minute_key;
                let nc = NativeConfig::load(&cfg.native_config_path);
                if nc.sync_enabled && cron_matches_now(&nc.cron, now) {
                    let _ = do_local_sync(&cfg, &chans, &epg_cache, false, "cron", false);
                }
            }
            thread::sleep(Duration::from_secs(2));
        }
    });
}

fn cron_matches_now(cron: &str, now_ts: i64) -> bool {
    let fields: Vec<&str> = cron.split_whitespace().collect();
    if fields.len() != 5 { return false; }
    let local = now_ts + 8 * 3600;
    let minute = (local.div_euclid(60) % 60) as u32;
    let hour = (local.div_euclid(3600) % 24) as u32;
    field_matches(fields[0], minute)
        && field_matches(fields[1], hour)
        && fields[2] == "*"
        && fields[3] == "*"
        && fields[4] == "*"
}

fn field_matches(spec: &str, value: u32) -> bool {
    for part in spec.split(',') {
        let part = part.trim();
        if part == "*" { return true; }
        if let Some(step) = part.strip_prefix("*/") {
            if let Ok(n) = step.parse::<u32>() {
                if n > 0 && value % n == 0 { return true; }
            }
        } else if let Ok(n) = part.parse::<u32>() {
            if n == value { return true; }
        }
    }
    false
}

fn local_now_string() -> String {
    if let Ok(out) = std::process::Command::new("/system/bin/date").arg("+%Y-%m-%d %H:%M:%S").output() {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout).trim().to_string();
            if !s.is_empty() { return s; }
        }
    }
    util::now_unix().to_string()
}

pub fn do_local_sync(
    cfg: &Config,
    chans: &ChannelCache,
    epg_cache: &EpgCache,
    force: bool,
    reason: &str,
    reload: bool,
) -> Result<(), String> {
    let _ = fs::create_dir_all(&cfg.native_state_dir);
    let log_path = cfg.native_state_dir.join("last.log");
    let mut logs: Vec<String> = Vec::new();
    let mut say = |line: String| { logs.push(format!("{} {}", local_now_string(), line)); };
    let result = (|| -> Result<String, String> {
        let nc = NativeConfig::load(&cfg.native_config_path);
        say(format!(
            "开始同步：reason={} force={} quality={} line={} buffer={}/{} auto={} reload={}",
            reason, force, nc.quality, nc.line, if nc.buffer_enabled { 1 } else { 0 }, nc.buffer_delay,
            if nc.auto_line { 1 } else { 0 }, if reload { 1 } else { 0 }
        ));
        let now_ts = util::now_unix();
        if force || chans.snapshot().is_none() {
            chans.refresh(cfg)?;
        }
        let base_channels = chans.snapshot_or_refresh(cfg)?;
        let epg = epg_cache.refresh(cfg, force, now_ts)?;
        let enriched = cache::enrich_channels(&base_channels, epg_cache, now_ts);
        let sql = native_epg::build_sql_with_options(
            &enriched,
            &epg.programs,
            now_ts,
            &nc.quality,
            nc.line,
            nc.buffer_enabled,
            nc.buffer_delay,
            nc.auto_line,
            &cfg.lan_proxy_base,
        )?;
        let channel_count = sql.matches("INSERT INTO channel(").count();
        let program_count = sql.matches("INSERT INTO program(").count();
        if channel_count == 0 { return Err("生成的 SQL 中没有频道".into()); }
        let hash = format!("{:016x}", fnv1a64(sql.as_bytes()));
        let sha_path = cfg.native_state_dir.join("pushed.sha");
        let prev = fs::read_to_string(&sha_path).unwrap_or_default();
        if !force && prev.trim() == hash && Path::new(EPG_DB_TARGET).exists() {
            let msg = format!("源未变化，跳过推送（频道 {}）", channel_count);
            say(msg.clone());
            return Ok(msg);
        }
        let sql_path = cfg.native_state_dir.join("epg.sql");
        fs::write(&sql_path, sql.as_bytes()).map_err(|e| format!("写入 epg.sql 失败: {e}"))?;
        let script = format!(
            "set -e\n\
             D={state}\n\
             T={target}\n\
             rm -f \"$D/epg.db.tmp\" \"$D/epg.db.tmp-journal\"\n\
             /system/xbin/sqlite3 -bail \"$D/epg.db.tmp\" < \"$D/epg.sql\"\n\
             chk=$(/system/xbin/sqlite3 \"$D/epg.db.tmp\" 'select count(*) from channel;')\n\
             [ \"$chk\" = \"{count}\" ]\n\
             if [ -f \"$T\" ]; then\n\
               cat \"$D/epg.db.tmp\" > \"$T\"\n\
               chown system.system \"$T\"\n\
               chmod 600 \"$T\"\n\
             else\n\
               cp \"$D/epg.db.tmp\" \"$T.tmp\"\n\
               chown system.system \"$T.tmp\"\n\
               chmod 600 \"$T.tmp\"\n\
               mv \"$T.tmp\" \"$T\"\n\
             fi\n\
             rm -f \"$T-journal\"\n",
            state = cfg.native_state_dir.display(),
            target = EPG_DB_TARGET,
            count = channel_count,
        );
        let out = std::process::Command::new("/system/bin/sh")
            .arg("-c")
            .arg(&script)
            .output()
            .map_err(|e| format!("执行电视端 sqlite3 失败: {e}"))?;
        if !out.status.success() {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            let err = if err.is_empty() { String::from_utf8_lossy(&out.stdout).trim().to_string() } else { err };
            return Err(format!("生成或替换 epg.db 失败: {err}"));
        }
        let _ = fs::write(&sha_path, format!("{}\n", hash));
        let msg = format!("推送成功：频道 {}，节目 {}", channel_count, program_count);
        say(msg.clone());
        if reload {
            spawn_reload(1);
        }
        Ok(msg)
    })();
    let (rc, message) = match &result {
        Ok(msg) => (0, msg.clone()),
        Err(e) => {
            say(format!("失败：{}", e));
            (1, e.clone())
        }
    };
    let mut log_text = logs.join("\n");
    log_text.push('\n');
    let _ = fs::write(&log_path, log_text);
    let _ = fs::write(
        cfg.native_state_dir.join("last_result"),
        format!(
            "time={}\nrc={}\nmessage={}\nreason={}\nforce={}\n",
            local_now_string(),
            rc,
            message.replace('\n', " "),
            reason,
            if force { 1 } else { 0 }
        ),
    );
    result.map(|_| ())
}

/// 让原生播放器重新读取频道库/线路：先等浮层收起，再 CH+ / CH- 各一次。
pub fn spawn_reload(delay_secs: u64) {
    let delay = delay_secs.max(1);
    let cmd = format!(
        "( sleep {}; /system/bin/input keyevent 166; sleep 1; /system/bin/input keyevent 167 ) >/dev/null 2>&1 &",
        delay
    );
    let _ = std::process::Command::new("/system/bin/sh").arg("-c").arg(cmd).spawn();
}

fn fnv1a64(data: &[u8]) -> u64 {
    let mut h: u64 = 0xcbf29ce484222325;
    for &b in data {
        h ^= b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    h
}
