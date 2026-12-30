use crate::config::Config;
use std::path::PathBuf;
use std::process::Command;
use std::thread;
use std::time::{Duration, Instant};

const PACKAGE: &str = "com.tianci.tv.openepg.caigoh";

/// 应用内 3 次确认卸载前会写入 uninstall.allow；否则只要应用被系统卸载并持续缺失 30 秒，本机服务就自动重装。
/// 30 秒宽限期用来避开正常升级安装时 PackageManager 短暂移除旧包的窗口。
pub fn start_app_guard(cfg: Config) {
    let base: PathBuf = cfg
        .native_state_dir
        .parent()
        .map(|p| p.to_path_buf())
        .unwrap_or_else(|| PathBuf::from("/data/local/mytv_native_switch"));
    thread::spawn(move || {
        thread::sleep(Duration::from_secs(15));
        let mut missing_since: Option<Instant> = None;
        loop {
            let allow = base.join("uninstall.allow");
            let apk = base.join("app.apk");
            if allow.exists() || !apk.exists() || is_installed() {
                missing_since = None;
            } else {
                let since = *missing_since.get_or_insert_with(Instant::now);
                if since.elapsed() >= Duration::from_secs(30) {
                    eprintln!("guard: app missing for 30s, reinstalling from {}", apk.display());
                    let _ = Command::new("/system/bin/pm").arg("install").arg("-r").arg(&apk).output();
                    missing_since = None;
                    thread::sleep(Duration::from_secs(60));
                    continue;
                }
            }
            thread::sleep(Duration::from_secs(15));
        }
    });
}

fn is_installed() -> bool {
    match Command::new("/system/bin/pm").arg("path").arg(PACKAGE).output() {
        Ok(out) if out.status.success() => {
            let s = String::from_utf8_lossy(&out.stdout);
            s.lines().any(|l| l.trim().starts_with("package:"))
        }
        _ => false,
    }
}
