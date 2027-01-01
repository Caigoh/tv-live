# AGENTS.md

本文件给后续接手的 AI / 开发者使用：先读本文件，再读 `README.md` 和 `docs/`。

## 项目是什么

`tv-live` 是面向老款酷开 / 创维 Android 4.2 电视（Android 4.2.2 / API 17 / armv7，代表机型 E660C）的本地 IPTV 直播助手。不刷机、不改系统，通过单个 APK 接管酷开原生 IPLive 槽位，把 IPTV-API 的频道 / EPG 注入原生列表，并在电视本机运行 Rust HLS 缓冲代理。

- 主交付 APK：`native-switch`，应用名「原生直播开关」，包名 `com.tianci.tv.openepg.caigoh`，versionName `2.0.2` / versionCode `4`。
- 最新 Release：<https://github.com/Caigoh/tv-live/releases/latest>，附件 `native-switch-debug.apk`。
- 日常使用说明：`docs/USAGE.md`。
- 架构：`docs/ARCHITECTURE.md`；路线图：`docs/ROADMAP.md`；UI 规范：`docs/UI-SPEC.md`。

## 目录速查

- `native-switch/`：电视端管理 APK。负责「开启原生 IP直播 / 一键还原原厂」、开机守护 `BootWatchService`、启动打包的 Rust 代理、注入原生插件与频道库。
- `openepg-plugin/`：注入 OpenEPG 的设置页、频道列表、线路切换、切台预热逻辑。
- `router-agent/`：Rust 本机代理 `mytv-agent`，监听 `127.0.0.1:21088`，同步频道 / EPG、HLS 代理、切片去重、4K/8K 降级、配置 API。
- `app/`：配套 GeckoView 69 + Web UI 客户端（0.1.4），不是电视直播主交付。
- `core-rust/`：EPG 解析 / JNI 核心（`mytv-core`、`mytv-jni`）。
- `scripts/`：打包、签名、APK 校验与构建辅助脚本。
- `deploy/router-docker/`：软路由辅助服务模板（可选）。
- `docs/`：使用、架构、路线图、界面规范。

## 构建

环境：JDK 17、Android SDK（platform 35 / build-tools 35）；构建 Rust 代理需 Rust `armv7-linux-androideabi` 目标与 Android NDK。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk

# 主交付：直播助手 APK
./gradlew :native-switch:assembleDebug --offline
# 产物：native-switch/build/outputs/apk/debug/native-switch-debug.apk

# 可选：配套主应用
./gradlew :app:assembleDebug --offline

# Rust 代理单测
cd router-agent && cargo test
```

注意：`native-switch/src/main/assets/mytv-agent`、`NTVplugin.patched.jar`、`openepg-plugin/libs/openepg-stubs.jar`、`app/libs/snakeyaml-1.24-android.jar` 等生成文件不入库，Gradle 构建时会自动还原或编译。不要删除本地已生成的忽略文件；需要重新生成时代码里已有对应 task。

## 真机安装与验证（有电视时）

```bash
adb connect <电视IP>:5555
adb install -r native-switch/build/outputs/apk/debug/native-switch-debug.apk
# 覆盖安装后重启 OpenEPG 宿主，避免旧插件缓存
adb shell am force-stop com.tianci.openepg
# 查看代理
adb forward tcp:12188 tcp:21088
curl http://127.0.0.1:12188/health
curl http://127.0.0.1:12188/api/native/status
```

远程调试期间让电视保持有信号频道播放，避免自动休眠导致 adb 离线。验证完把电视留在正常播放状态。

## 关键路径与接口

- 配置文件：`/data/local/mytv_native_switch/control/config`（KV 文本）。
- 运行状态：`/data/local/mytv_native_switch/state/`（`last_channel.json`、`playback.json`、缓存等）。
- 代理只监听电视本机 `127.0.0.1:21088`。
- 常用接口：`GET /health`、`GET /api/channels`、`GET /api/native/status`、`GET/POST /api/native/config`、`GET/POST /api/native/prewarm?channel_id=...`、`GET /api/proxy/status`、`GET /api/native/lines`、`GET /api/native/channel_lines`、`POST /api/native/channel_line`。
- 默认上游：`MH_UPSTREAM_M3U=http://192.168.2.1:21029/m3u`、`MH_UPSTREAM_EPG=http://192.168.2.1:21029/epg/epg.gz`（在 `native-switch` 启动代理处设置，默认值也在 `router-agent/src/config.rs`）。
- 主要配置项：`SYNC_ENABLED`、`ANTI_NOSIGNAL`（`off/warm/steady`）、`UHD_POLICY`（`auto/block/allow`）、`BOOT_GUARD`（`auto/warm/off`）、`BUFFER_ENABLED`、`BUFFER_DELAY`、`AUTO_LINE`、`QUALITY`、`LINE`。

## 必须遵守的设计约束

1. **单 APK 交付**：电视端由 `native-switch` 一个 APK 管好原生接管、插件与开机守护，不拆成多个电视 APK 或多个外部脚本。
2. **开机守护只在 IP直播 源内工作**：每次开机只处理一次；`auto` 最多做一次 `CH+ → CH-` 唤醒，禁止循环重试、禁止用 CH+/CH- 逐个走到“上次频道”，也禁止切换到模拟电视、AV 等其他信号源。
3. **可逆**：开启前保留原厂备份；「一键还原原厂」恢复原厂配置、频道库、插件、白名单与开机源并保留备份；随时可再点「开启原生 IP直播」切回。
4. **Android 4.2 兼容**：设备 shell 没有 `printf`，执行 shell 用 `echo` 等基础命令；不要依赖 Android 4.2 不支持的 API。
5. **代理不落盘视频切片**：HLS 会话只放内存（`MAX_SESSIONS = 2`），避免磨损电视 eMMC。
6. **切片去重按稳定身份**：忽略 `wsTime / wsSecret / token / expires` 等签名参数；修复进度类问题时不要改回按完整 URL 去重。
7. **换线路不切台**：`/api/native/channel_line` 只保存单频道线路，不再调用 `spawn_reload` 发 `CH+ / CH-`；插件用 `ChannelListNativeApi.reloadCurrentChannel` 直接重切当前频道。同步（开机 / 定时 / 手动 / 配置触发）完成后同样不再发 `CH+ / CH-` 重载，`/api/native/reload` 为兼容保留但返回 `reload:false`。
8. **4K/8K 不做软解**：老电视硬件风险大，保持 `auto` 降级 / `block` 拦截 / `allow` 直出保护；`allow` 可能触发死机重启，需在 UI 明确提示。
9. **不往电视塞额外本地补丁**：倒带/快进等问题优先在本机代理内修；不要为了开机播放把电视改到其他信号源。
10. **包名与 applicationId 不改**：`com.tianci.tv.openepg.caigoh` 关系到原生插件注入与覆盖升级；仓库名变化时只改展示文案和仓库链接。
11. **真实设备优先**：改动涉及切台/开机/播放时尽量真机验证，并确认回到有画面的频道。

## 发布流程

1. 本地构建并验证 `:native-switch:assembleDebug`。
2. 更新版本号（`native-switch/build.gradle`）、README 和必要的 `docs/`。
3. 创建 GitHub Release（标签如 `v2.0.1`），上传 `native-switch-debug.apk` 作为附件，Release 说明写清版本、变更与 `docs/USAGE.md` 链接。
4. 不要把 APK 提交进 Git 历史；仓库只保存源码与文档。

## 真机测试注意

- 换线路验证优先用线路2（`192.168.2.1:8768`）和线路3等短切片源；CCTV-1 的线路1（`shangyan-livod-cdn.cmsrict.com`）是 10 秒长切片源，实测会让老电视慢动作甚至重启，不要长时间停留在这类线路上。
- 老电视性能弱，远程调试时避免在播放中连续执行 `screencap`、大量 `input` 或高负载命令，容易拖慢画面或触发系统异常。
