# 软路由 Docker 辅助服务说明（当前仅提供部署模板，仓库代码本身不会自动部署）

## 职责边界
- **负责**：M3U 聚合清洗（同名多线路合并）、EPG `.gz` 自动解压与时段切片、PHP/Python/JS 脚本源执行网关（隔离参数传递、防 Shell 注入、防路径穿越、超时强杀）。
- **不负责**：不保存用户收藏/观看记录（全在电视本地 `filesDir` 存储）；不写缓存文件到磁盘（全部走内存 TTL 缓存 + `/tmp` tmpfs）；不监听公网暴露端口以外的管理后台。
- **当前起点未包含**：ffmpeg 实时转流管道（接口预留，规划在 M2 里程碑接入独立 `stream-proxy` 模块与设备节点权限控制）。

## 手动部署方式（二选一）

方式 A：在软路由本地构建（适合路由器能访问 crates.io）
```bash
docker compose -f deploy/router-docker/docker-compose.yml build
docker compose -f deploy/router-docker/docker-compose.yml up -d
```

方式 B：在 x86 电脑交叉构建 arm64 静态二进制后上传（推荐，编译快、不在路由器上跑 Rust 编译器）
```bash
rustup target add aarch64-unknown-linux-musl
# 需要 musl 交叉工具链，或使用 cargo-zigbuild：
cargo install cargo-zigbuild
cd router-agent
cargo zigbuild --release --target aarch64-unknown-linux-musl
```
然后把二进制和 `deploy/router-docker/` 下的 Dockerfile 放到软路由目录手动构建 Alpine 运行镜像。

## 自测命令
```bash
curl http://127.0.0.1:21088/health
curl http://127.0.0.1:21088/api/channels | head -c 500

# 测试脚本执行网关（模板脚本 example_info.py）
curl -X POST http://127.0.0.1:21088/api/scripts/run \
  -H "Content-Type: application/json" \
  -d '{"script":"example_info.py","args":["hello"]}'

# 安全负向用例：以下请求应返回 HTTP 403，且不执行任何文件
curl -i -X POST http://127.0.0.1:21088/api/scripts/run \
  -H "Content-Type: application/json" \
  -d '{"script":"../etc/passwd"}'
```

## eMMC 保护约定
- 所有运行缓存均在内存（受 TTL 淘汰），日志只输出到 stderr。
- `docker-compose.yml` 已将 Docker 容器日志限制为 512KB 单文件滚动（`max-file: 1`）。
- 脚本目录以 `:ro` 只读方式挂载，容器以非 root `10001` 用户运行。
