// 线路探测：起播时并行测速选最快线路，自动切线路时只挑当前线路之外最快的一条。
// 避免顺序轮询切到同样慢的源，也避免频繁来回切换导致播放器反复缓冲。

use crate::hls_fetch::{fetch_media_playlist, fetch_segment};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

const PROBE_CANDIDATES: usize = 3;
const PROBE_DEADLINE_MS: u64 = 1800;
const PROBE_GRACE_MS: u64 = 150;

/// 并行探测前几条候选源：各自拉 m3u8 + 最后一片，总耗时最低者作为起播主源。
pub(crate) fn race_best_source(candidates: &[String]) -> usize {
    let indices: Vec<usize> = (0..candidates.len().min(PROBE_CANDIDATES)).collect();
    best_of(candidates, &indices).unwrap_or(0)
}

/// 当前线路失败/持续偏慢时，从它后面的候选里并行测速，返回最快的一条。
/// 如果全部探测失败，退回到下一条候选，交给下一轮继续探测，不原地卡死。
pub(crate) fn race_best_alternative(candidates: &[String], current: usize) -> usize {
    let count = candidates.len();
    if count <= 1 {
        return current;
    }
    let indices: Vec<usize> = (1..count)
        .map(|offset| (current + offset) % count)
        .take(PROBE_CANDIDATES)
        .collect();
    best_of(candidates, &indices).unwrap_or_else(|| indices[0])
}

fn best_of(candidates: &[String], indices: &[usize]) -> Option<usize> {
    if indices.is_empty() {
        return None;
    }
    let (tx, rx) = mpsc::channel::<(usize, f64)>();
    for &idx in indices {
        let Some(url) = candidates.get(idx).cloned() else { continue };
        let tx = tx.clone();
        thread::spawn(move || {
            let _ = tx.send((idx, probe_candidate(&url)));
        });
    }
    drop(tx);
    let deadline = Instant::now() + Duration::from_millis(PROBE_DEADLINE_MS);
    let mut first_success: Option<Instant> = None;
    let mut best: Option<(usize, f64)> = None;
    for _ in 0..indices.len() {
        let now = Instant::now();
        let wait_until = match first_success {
            Some(t) => (t + Duration::from_millis(PROBE_GRACE_MS)).min(deadline),
            None => deadline,
        };
        if now >= wait_until {
            break;
        }
        match rx.recv_timeout(wait_until - now) {
            Ok((idx, score)) => {
                if score < 90.0 {
                    if best.as_ref().map(|(_, b)| score < *b).unwrap_or(true) {
                        best = Some((idx, score));
                    }
                    if first_success.is_none() {
                        first_success = Some(Instant::now());
                    }
                }
            }
            Err(_) => break,
        }
    }
    best.map(|(idx, _)| idx)
}

fn probe_candidate(url: &str) -> f64 {
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(3))
        .timeout_read(Duration::from_secs(6))
        .timeout_write(Duration::from_secs(2))
        .timeout(Duration::from_secs(8))
        .build();
    let t0 = Instant::now();
    match fetch_media_playlist(&agent, url, "hd") {
        Ok(segs) => match segs.last() {
            Some(last) if fetch_segment(&agent, &last.url).is_ok() => t0.elapsed().as_secs_f64(),
            _ => 99.0,
        },
        Err(_) => 99.0,
    }
}
