# 架构设计说明

## 1. 总体分层

```text
┌──────────────────────── 酷开电视（Android 4.2.2 / API 17）────────────────────────┐
│  原生 OpenEPG / IPLive 宿主                                                         │
│    ├─ 直播设置 / 频道列表 / 线路切换插件（openepg-plugin 源码打入 native-switch APK） │
│    └─ 原生 IPLive 播放器（硬解，请求本机代理 HLS）                                   │
│                                                                                     │
│  原生直播开关 APK（native-switch）                                                   │
│    ├─ 安装/还原原生插件、频道库、配置与开机源，保留原厂备份                           │
│    ├─ BootWatchService：开机守护、IP直播 源内 CH+/CH- 重试、开机续播频道             │
│    └─ AgentManager：启动随 APK 打包的 Rust 代理（127.0.0.1:21088）                   │
└──────────────────────────────────────┬──────────────────────────────────────────────┘
                                       │ 本机 HTTP / JSON + HLS
┌──────────────────────────────────────┴──────────────────────────────────────────────┐
│  本机 Rust 代理 mytv-agent（router-agent 模块）                                      │
│    ├─ /api/channels：同步 IPTV-API 频道列表与 EPG 缓存                               │
│    ├─ /api/native/*：配置读写、切台预热、线路信息                                    │
│    ├─ /api/proxy/*：代理状态（含 client_idle_s，用于区分真实播放与后台预热）          │
│    └─ /live/<channel_id>.m3u8：HLS 缓冲代理、切片去重、多线路切换、4K/8K 降级        │
└──────────────────────────────────────┬──────────────────────────────────────────────┘
                                       │ 局域网 / 公网
                               IPTV-API / 上游直播源
```

## 2. 关键设计

### 2.1 原生 IPLive 接管与还原

- 直播助手 APK 的包名满足宿主的插件包名规则，将原生频道列表替换为 IPTV-API 同步的频道库和 `epg.db`。
- 首次开启前把原厂频道库、配置、原生插件和开机源备份到 `/data/local/mytv_native_switch/` 同级的备份目录；「一键还原原厂」只从备份恢复，不删除备份。
- 以后接正常 IPTV/机顶盒时无需额外模式：直接「一键还原原厂」即可取消全部修改；需要直播助手时再点「开启原生 IP直播」。

### 2.2 切台防无信号

- 切台前由插件调用 `/api/native/prewarm`，让代理提前建立目标频道会话并拉取首片/缓冲。
- 「切台防无信号」提供 `off / warm / steady` 三档，默认 `warm`：先预热首片再切台，避免老电视在无信号提示上停留。
- 代理 `/api/proxy/status` 输出 `client_idle_s`，开机守护据此区分「电视真实请求并播放」与「后台预热」。

### 2.3 4K / 8K 兼容保护

- 设置项 `uhd_policy`：`auto`（默认，自动降级到普通频道）、`block`（直接拦截）、`allow`（直出）。
- 在代理 `/live/<channel_id>.m3u8` 入口统一执行 `resolve_uhd`，即使通过遥控器或开机续播选到 4K/8K 频道也会被保护，不需要改电视系统或软解。

### 2.4 HLS 代理与切片去重

- 代理按频道维护内存会话（`MAX_SESSIONS = 2`），不把视频切片落盘，避免磨损电视存储。
- 每次刷新上游 m3u8 时按**切片稳定身份**去重：忽略 `wsTime / wsSecret / token / expires` 等会变化的签名参数，并解析 IPTV-API 的 `proxy.ts?=base64(原始URL)` 包装，避免同一批旧切片因签名刷新被重复当成新切片拉取，导致播放倒带/快进。
- 可选缓冲延迟（`buffer_enabled`、`buffer_delay`）与自动切线路（`auto_line`）：开启后代理在内存中多留安全切片，按延迟隐藏最新切片，并在源站失败或持续偏慢时切换到更快的候选线路。

### 2.5 开机守护与续播频道

- `BootWatchService` 只在 IP直播 源内工作，使用 `com.android.sky.SendHotKey` 广播（166=CH+，167=CH-）或 `input keyevent` 重试，绝不切到模拟电视或其他信号源。
- 频道列表首尾可循环，续播时按最短环绕步数从默认首频道切到目标频道。
- `boot_channel`：`native`（默认，跟随电视原频道）或 `last`（跟随直播助手上次频道）；插件每次预热切台时写入 `state/last_channel.json`，不会被开机默认频道请求覆盖。
- 配置写入 `/data/local/mytv_native_switch/control/config`（KV 文本），接口为 `GET/POST /api/native/config`。

### 2.6 配置与状态文件

- 配置：`/data/local/mytv_native_switch/control/config`（`SYNC_ENABLED`、`ANTI_NOSIGNAL`、`UHD_POLICY`、`BOOT_GUARD`、`BOOT_CHANNEL`、`BUFFER_ENABLED`、`BUFFER_DELAY`、`AUTO_LINE` 等）。
- 状态：`/data/local/mytv_native_switch/state/`（频道缓存、EPG、`playback.json`、`last_channel.json`、代理版本等）。
- 代理只监听 `127.0.0.1:21088`，不对外暴露端口。

### 2.7 配套主应用与 Rust EPG 核心

- `app/` 保留 GeckoView 69 + Web UI 的 Android 多端客户端，以及 `core-rust` 的 JNI 打包（EPG 解析/转换）。
- 该应用与电视端直播助手独立安装；电视直播助手的主交付为 `native-switch` APK。
