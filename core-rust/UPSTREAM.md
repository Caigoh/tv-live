# core-rust 来源说明

本目录业务源码与测试夹具（`crates/`、`fixtures/`）完整复用自上游开源项目：

- 上游仓库：https://github.com/mytv-android/mytv-android
- 参考快照路径：`rust-core/`
- 参考快照提交：`288aacf3d5196e4c501ab8b88ac6a7b05e3c15d5`（2026-12-28）
- 许可证：AGPL-3.0（详见仓库根目录 `LICENSE` 与 `NOTICE`，含上游历史 MIT 版权归属说明）

本仓库未修改上述 `crates/` 与 `fixtures/` 中的业务代码，仅新增 `.cargo/config.toml`
用于 Android 32 位 ARM（`armv7-linux-androideabi`）交叉编译（配置 SysV `--hash-style=sysv`），
以便编译出可被 Android 4.2（API 17）动态链接器加载的原生库。
