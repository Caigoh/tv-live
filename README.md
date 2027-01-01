# tv-live

面向老款酷开 / 创维 Android 4.2 电视（如 E660C，Android 4.2.2 / API 17 / armv7）的本地 IPTV 直播助手项目：不刷机、不换系统，通过单个 APK 接管电视原生 IPLive 播放，提供现代频道列表、EPG、直播设置、开机守护与本机 HLS 缓冲代理，并可随时一键还原原厂。

## 下载与快速使用

- **最新 APK**：[Releases · Caigoh/tv-live](https://github.com/Caigoh/tv-live/releases/latest) → 下载 `native-switch-debug.apk`（v2.0.2，约 1.3 MB）。
- **适用设备**：酷开 / 创维老款 Android 4.2 电视（如 E660C，Android 4.2.2 / API 17 / armv7）。
- **完整使用说明**：[docs/USAGE.md](docs/USAGE.md)
- **给后续 AI / 开发者的项目说明**：[AGENTS.md](AGENTS.md)

## 当前能力

- **单 APK 接管原生直播**：电视端直播助手（`com.tianci.tv.openepg.caigoh`，应用名「原生直播开关」）写入酷开原生 IPLive 槽位，替换频道与节目单数据源，保留原厂备份。
- **原生频道列表与 EPG**：注入 IPTV-API 同步得到的频道库与 `epg.db`，支持频道列表、节目单和线路切换；所有设置页集成在原生 OpenEPG 框架内。
- **切台防无信号**：切台前先调用 `/api/native/prewarm` 预加载目标频道，可配置 `off / warm / steady` 三档（默认 `warm`）。
- **4K / 8K 兼容保护**：`auto / block / allow` 三档（默认 `auto`），老电视遇到 4K/8K 源自动降级到普通频道，避免硬解崩溃重启。
- **开机守护**：`BootWatchService` 开机后只在 IP直播 源内工作，绝不切换模拟电视或其他信号源；每次开机只处理一次，只有仍无画面时才做一次 `CH+ → CH-` 唤醒，不逐个跳台、不循环重试；开机频道跟随电视自己记住的上次频道。
- **本机 HLS 缓冲代理**：Rust 编写的 `router-agent`（`127.0.0.1:21088`）提供多线路切换、缓冲延迟、自动切线路、4K 降级与切片缓存；切片去重忽略 `wsTime/wsSecret` 等签名参数变化，避免旧切片被重复拉取造成倒带 / 快进。
- **一键切换**：管理应用提供「一键还原原厂」恢复原厂配置、频道库、插件与开机源；原厂备份永久保留，之后可随时点「开启原生 IP直播」切回直播助手。
- **换线路不切台**：线路切换只保存当前频道的首选线路，并直接重切当前频道重载画面，不再通过 `CH+ / CH-` 刷新，避免切到相邻频道。
- **配套多端主应用**：`app/` 保留 GeckoView 69 + Web UI 的 Android 客户端与 `core-rust` EPG 核心，版本 0.1.4。

## 目录结构

```text
native-switch/                 电视端直播助手 APK（单 APK 交付主体）
  src/main/java/...            管理页、开机守护、原生插件安装/还原、本机代理启动
  src/main/assets/             构建时生成 / 还原的二进制资源（b64 与 Rust 源码入库）
  b64/                         原生补丁 jar 与图标的 base64 文本
openepg-plugin/                OpenEPG 设置页、频道列表、线路切换插件源码
router-agent/                  本机 Rust HLS 代理（频道/EPG 缓存、配置 API、切片代理）
app/                           配套 Android 多端主应用（GeckoView 69 Web 前端，0.1.4）
core-rust/                     Rust EPG 解析核心（mytv-core / mytv-jni）
scripts/                       打包签名、APK 校验、构建辅助脚本
docs/                          架构、路线图与界面规范
deploy/                        软路由 Docker 部署模板（可选）
```

## 构建

依赖：JDK 17、Android SDK（platform 35 / build-tools 35）；构建 `router-agent` 二进制还需 Rust `armv7-linux-androideabi` 目标与 Android NDK。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk

# 直播助手 APK（主要交付）
./gradlew :native-switch:assembleDebug --offline
# 产物：native-switch/build/outputs/apk/debug/native-switch-debug.apk

# 配套主应用（可选）
./gradlew :app:assembleDebug --offline
```

二进制资源处理：

- `native-switch/b64/` 中的原生插件补丁与图标会在首次构建时由 Gradle 自动还原为 `NTVplugin.patched.jar` 与 `ic_launcher.png`；`openepg-plugin/libs/openepg-stubs.jar` 同样由 `.b64` 自动还原。
- `native-switch/src/main/assets/mytv-agent` 是 Rust 代理二进制，默认不入库；缺失时 `:native-switch:buildAgentBinary` 会自动调用 `router-agent/build-android.sh` 构建并复制到 assets。也可以手动执行：

```bash
cd router-agent
export PATH="$HOME/.cargo/bin:$PATH"
export ANDROID_NDK_HOME=/path/to/android-ndk
sh build-android.sh
cp target/armv7-linux-androideabi/release/mytv-router-agent \
   ../native-switch/src/main/assets/mytv-agent
```

- `app/libs/snakeyaml-1.24-android.jar` 由 `:app:prepareSnakeyamlAndroidJar` 在首次构建时从 Maven 下载官方 snakeyaml 1.24 并用 `scripts/build-snakeyaml-android.sh` 打补丁生成。
- 本地测试：`cd router-agent && cargo test`（依赖 Rust 工具链）。

## 使用说明

详细步骤（含安装、首次开启、日常设置、还原与故障排查）见 [docs/USAGE.md](docs/USAGE.md)。

1. 下载并安装 [最新 Release](https://github.com/Caigoh/tv-live/releases/latest) 里的 `native-switch-debug.apk`（也可用 `adb install -r native-switch-debug.apk`），打开「原生直播开关」。
2. 点「开启原生 IP直播」，按提示重启电视；之后可在原生「直播设置」中调整频道、EPG、清晰度、缓冲加速、切台防无信号、4K/8K 兼容保护与开机防无信号。
3. 以后接回正常 IPTV 或机顶盒时，点「一键还原原厂」即可恢复原厂配置和开机源；原厂备份永久保留，随时可再点「开启原生 IP直播」切回。
4. 本机代理接口（仅电视本机 `127.0.0.1:21088` 监听）：
   - `GET /health`
   - `GET /api/channels`
   - `GET /api/native/status`
   - `GET/POST /api/native/config`
   - `GET/POST /api/native/prewarm?channel_id=...`
   - `GET /api/proxy/status`
   - 配置文件：`/data/local/mytv_native_switch/control/config`
   - 运行状态：`/data/local/mytv_native_switch/state/`

## 开源与版权

- 采用 **AGPL-3.0**（见 `LICENSE`）。
- 复用的第三方代码、组件与参考项目许可见 `NOTICE`。
