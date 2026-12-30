mod cache;
mod config;
mod epg;
mod guard;
mod hls_fetch;
mod hls_probe;
mod hls_proxy;
mod model;
mod native_config;
mod native_epg;
mod playlist;
mod server;
mod sync;
mod util;

fn main() {
    let cfg = config::Config::from_env();
    eprintln!(
        "mytv-agent {} listening on {} (local HLS proxy + channel/EPG cache)",
        env!("CARGO_PKG_VERSION"),
        cfg.listen
    );
    if let Err(e) = server::run(cfg) {
        eprintln!("server exited: {e}");
        std::process::exit(1);
    }
}
